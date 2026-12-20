package com.sf12.telemetry1.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.security.KeyStore
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.abs

/**
 * Stores a Blacktop API key encrypted with an Android Keystore AES-GCM key.
 * The API key is not packaged in the APK and is never written to plaintext prefs.
 */
class BlacktopKeyStore(context: Context) {
    private val preferences = context.getSharedPreferences("telemetry1_private_keys", Context.MODE_PRIVATE)

    fun hasKey(): Boolean = preferences.contains(CIPHER_TEXT)

    fun save(value: String) {
        require(value.isNotBlank()) { "Enter a Blacktop API key first." }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8))
        preferences.edit()
            .putString(CIPHER_TEXT, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString(IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    fun load(): String? {
        val encoded = preferences.getString(CIPHER_TEXT, null) ?: return null
        val ivEncoded = preferences.getString(IV, null) ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(128, Base64.decode(ivEncoded, Base64.NO_WRAP))
            )
            String(cipher.doFinal(Base64.decode(encoded, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (exception: Exception) {
            throw IOException("The saved Blacktop key could not be decrypted. Remove it and save the key again.", exception)
        }
    }

    fun remove() {
        preferences.edit().remove(CIPHER_TEXT).remove(IV).apply()
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
        } catch (_: Exception) {
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val KEY_ALIAS = "telemetry1_blacktop_aes"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val CIPHER_TEXT = "blacktop_key_cipher"
        const val IV = "blacktop_key_iv"
    }
}

data class BlacktopBrakeSample(
    val sessionTimeSeconds: Double,
    val value: Double
)

/**
 * Fetches only the Blacktop brake channel. Speed, throttle, RPM, gear, circuit
 * coordinates and all other telemetry continue to come from TracingInsights.
 */
class BlacktopRepository {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()

    private val eventsByYear = ConcurrentHashMap<Int, List<JSONObject>>()
    private val sessionsByEvent = ConcurrentHashMap<String, List<JSONObject>>()

    suspend fun getBrakeSamples(
        apiKey: String,
        year: Int,
        meetingName: String,
        sessionName: String,
        driverCode: String,
        lapNumber: Int
    ): List<BlacktopBrakeSample> = withContext(Dispatchers.IO) {
        val event = findEvent(apiKey, year, meetingName)
        val eventId = event.optString("id").takeIf { it.isNotBlank() }
            ?: throw IOException("Blacktop did not return an event ID for $meetingName.")

        val session = findSession(apiKey, eventId, sessionName)
        val sessionId = session.optString("id").takeIf { it.isNotBlank() }
            ?: throw IOException("Blacktop did not return a session ID for $sessionName.")

        val safeCode = driverCode.uppercase().filter { it.isLetterOrDigit() }
        if (safeCode.isBlank()) throw IOException("The selected driver code is invalid.")

        val url = "https://api.ocblacktop.com/v1/formula1/events/$eventId/sessions/$sessionId/telemetry/drivers/$safeCode/car?lap=$lapNumber"
        val root = JSONObject(apiGet(url, apiKey))
        val withheld = root.optJSONArray("withheldChannels")
        if (withheld != null && (0 until withheld.length()).any { withheld.optString(it).equals("brake", true) }) {
            throw IOException("Blacktop has withheld the brake channel for this session.")
        }

        val samples = root.optJSONObject("samples")
            ?: throw IOException("Blacktop returned no car telemetry samples.")
        val times = samples.optJSONArray("sessionTime")
            ?: throw IOException("Blacktop response is missing sessionTime.")
        val laps = samples.optJSONArray("lap")
        val brakes = samples.optJSONArray("brake")
            ?: throw IOException("Blacktop response is missing the brake channel.")

        buildList {
            for (index in 0 until minOf(times.length(), brakes.length())) {
                val sampleLap = laps?.optInt(index, lapNumber) ?: lapNumber
                if (sampleLap != lapNumber) continue
                val time = times.numberAt(index) ?: continue
                val brake = brakes.numberAt(index) ?: continue
                add(BlacktopBrakeSample(time, brake))
            }
        }.also { result ->
            if (result.isEmpty()) {
                throw IOException("Blacktop returned no brake samples for $driverCode on lap $lapNumber.")
            }
        }
    }

    /**
     * Uses Blacktop's sample times for the plotted brake trace, while
     * interpolating the other channels from the existing TracingInsights data.
     */
    fun overlayBrakeSamples(
        original: List<TelemetryPoint>,
        lap: F1Lap,
        samples: List<BlacktopBrakeSample>
    ): List<TelemetryPoint> {
        if (original.isEmpty() || samples.isEmpty()) return original
        val points = original.sortedBy { it.date }
        val overlaid = samples.mapNotNull { sample ->
            val date = lap.dateStart.plusMillis(
                ((sample.sessionTimeSeconds - lap.sessionStartSeconds) * 1000.0).toLong()
            )
            val base = interpolateAt(points, date) ?: return@mapNotNull null
            base.copy(
                date = date,
                brake = sample.value > 0.0,
                brakeValue = sample.value
            )
        }.distinctBy { it.date.toEpochMilli() }.sortedBy { it.date }

        return overlaid.ifEmpty { original }
    }

    private fun findEvent(apiKey: String, year: Int, meetingName: String): JSONObject {
        val events = eventsByYear[year] ?: run {
            val root = JSONTokener(
                apiGet("https://api.ocblacktop.com/v1/formula1/events?year=$year&page=1&limit=50", apiKey)
            ).nextValue()
            val data = when (root) {
                is JSONArray -> root
                is JSONObject -> root.optJSONArray("data")
                    ?: root.optJSONArray("events")
                    ?: JSONArray()
                else -> JSONArray()
            }
            val parsed = (0 until data.length()).mapNotNull { data.optJSONObject(it) }
            if (parsed.isEmpty()) throw IOException("Blacktop returned no F1 events for $year.")
            eventsByYear[year] = parsed
            parsed
        }

        val target = normaliseEventName(meetingName)
        val exact = events.firstOrNull { normaliseEventName(it.optString("name")) == target }
        if (exact != null) return exact

        val best = events.maxByOrNull { similarity(target, normaliseEventName(it.optString("name"))) }
        val score = best?.let { similarity(target, normaliseEventName(it.optString("name"))) } ?: 0.0
        if (best == null || score < 0.55) {
            throw IOException("Could not match '$meetingName' to a Blacktop event for $year.")
        }
        return best
    }

    private fun findSession(apiKey: String, eventId: String, sessionName: String): JSONObject {
        val sessions = sessionsByEvent[eventId] ?: run {
            val root = JSONTokener(
                apiGet("https://api.ocblacktop.com/v1/formula1/events/$eventId/sessions", apiKey)
            ).nextValue()
            val data = when (root) {
                is JSONArray -> root
                is JSONObject -> root.optJSONArray("data")
                    ?: root.optJSONArray("sessions")
                    ?: JSONArray()
                else -> JSONArray()
            }
            val parsed = (0 until data.length()).mapNotNull { data.optJSONObject(it) }
            if (parsed.isEmpty()) throw IOException("Blacktop returned no sessions for this event.")
            sessionsByEvent[eventId] = parsed
            parsed
        }

        val target = normaliseSession(sessionName)
        return sessions.firstOrNull { candidate ->
            normaliseSession(candidate.optString("name")) == target ||
                normaliseSession(candidate.optString("type")) == target ||
                normaliseSession(candidate.optString("sessionType")) == target
        } ?: throw IOException("Could not match the '$sessionName' session in Blacktop.")
    }

    private fun apiGet(url: String, apiKey: String): String {
        val request = Request.Builder()
            .url(url)
            .header("x-api-key", apiKey)
            .header("Accept", "application/json")
            .header("User-Agent", "Telemetry1-Android/0.3.0")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val reason = when (response.code) {
                    401 -> "Blacktop rejected the API key (HTTP 401). Check the saved key."
                    402 -> "Blacktop car telemetry requires a Hobby plan or higher (HTTP 402)."
                    403 -> "Blacktop denied access to this endpoint (HTTP 403)."
                    404 -> "Blacktop could not find this event, session or telemetry (HTTP 404)."
                    429 -> "Blacktop rate limit reached (HTTP 429)."
                    else -> "Blacktop returned HTTP ${response.code}."
                }
                throw IOException(reason)
            }
            return body
        }
    }

    private fun normaliseEventName(value: String): String {
        val cleaned = value.lowercase()
            .replace("grand prix", "")
            .replace("grand-prix", "")
            .replace(Regex("[^a-z0-9]"), "")
        return when (cleaned) {
            "australia" -> "australian"
            "netherlands" -> "dutch"
            "mexico" -> "mexicocity"
            "brazil" -> "saopaulo"
            "greatbritain" -> "british"
            else -> cleaned
        }
    }

    private fun normaliseSession(value: String): String {
        val raw = value.lowercase().replace("_", " ").replace("-", " ").trim()
        return when {
            raw.contains("practice 1") || raw == "fp1" -> "practice1"
            raw.contains("practice 2") || raw == "fp2" -> "practice2"
            raw.contains("practice 3") || raw == "fp3" -> "practice3"
            raw.contains("sprint qualifying") || raw.contains("sprint shootout") -> "sprintqualifying"
            raw == "sprint" || raw.contains("sprint race") -> "sprint"
            raw.contains("qualifying") || raw == "quali" -> "qualifying"
            raw == "race" || raw.contains("grand prix") -> "race"
            else -> raw.replace(Regex("[^a-z0-9]"), "")
        }
    }

    private fun similarity(first: String, second: String): Double {
        if (first == second) return 1.0
        if (first.isBlank() || second.isBlank()) return 0.0
        val a = first.toSet()
        val b = second.toSet()
        val union = (a + b).size
        return if (union == 0) 0.0 else a.intersect(b).size.toDouble() / union
    }

    private fun interpolateAt(points: List<TelemetryPoint>, date: Instant): TelemetryPoint? {
        if (points.isEmpty()) return null
        val target = date.toEpochMilli()
        val index = points.binarySearch { it.date.toEpochMilli().compareTo(target) }
        if (index >= 0) return points[index]
        val upper = -index - 1
        if (upper == 0) return points.first()
        if (upper >= points.size) return points.last()

        val before = points[upper - 1]
        val after = points[upper]
        val beforeMs = before.date.toEpochMilli()
        val afterMs = after.date.toEpochMilli()
        val span = (afterMs - beforeMs).coerceAtLeast(1L)
        val fraction = ((target - beforeMs).toDouble() / span).coerceIn(0.0, 1.0)
        fun blend(a: Double?, b: Double?): Double? =
            if (a != null && b != null) a + (b - a) * fraction else a ?: b

        return before.copy(
            date = date,
            speed = before.speed + (after.speed - before.speed) * fraction,
            rpm = (before.rpm + (after.rpm - before.rpm) * fraction).toInt(),
            gear = if (fraction < 0.5) before.gear else after.gear,
            throttle = before.throttle + (after.throttle - before.throttle) * fraction,
            drs = if (fraction < 0.5) before.drs else after.drs,
            x = blend(before.x, after.x),
            y = blend(before.y, after.y),
            distance = blend(before.distance, after.distance),
            relativeDistance = blend(before.relativeDistance, after.relativeDistance),
            accelerationX = blend(before.accelerationX, after.accelerationX),
            accelerationY = blend(before.accelerationY, after.accelerationY),
            accelerationZ = blend(before.accelerationZ, after.accelerationZ),
            distanceToDriverAhead = blend(before.distanceToDriverAhead, after.distanceToDriverAhead)
        )
    }

    private fun JSONArray.numberAt(index: Int): Double? {
        if (index !in 0 until length() || isNull(index)) return null
        val value = opt(index)
        val number = when (value) {
            is Number -> value.toDouble()
            is Boolean -> if (value) 1.0 else 0.0
            is String -> value.toDoubleOrNull()
            else -> null
        }
        return number?.takeIf { it.isFinite() }
    }
}
