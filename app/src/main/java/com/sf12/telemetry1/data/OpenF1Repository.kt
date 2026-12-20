package com.sf12.telemetry1.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class Meeting(
    val key: Int,
    val name: String,
    val location: String
)

data class F1Session(
    val key: Int,
    val name: String,
    val type: String,
    val dateStart: String
)

data class F1Driver(
    val number: Int,
    val acronym: String,
    val fullName: String,
    val teamName: String,
    val teamColour: String
)

data class F1Lap(
    val number: Int,
    val durationSeconds: Double,
    val dateStart: Instant,
    val sector1: Double?,
    val sector2: Double?,
    val sector3: Double?,
    val isPitOutLap: Boolean
)

data class TelemetryPoint(
    val date: Instant,
    val speed: Double,
    val rpm: Int,
    val gear: Int,
    val throttle: Double,
    val brake: Boolean,
    val drs: Int
)

class OpenF1Repository {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    private val cache = ConcurrentHashMap<String, String>()
    private val baseUrl = "https://api.openf1.org/v1"

    suspend fun getMeetings(year: Int): List<Meeting> {
        val json = getArray("meetings", listOf("year" to year.toString()))
        return json.toObjects { item ->
            Meeting(
                key = item.optInt("meeting_key", -1),
                name = item.text("meeting_name") ?: "Unknown meeting",
                location = item.text("location") ?: item.text("country_name") ?: ""
            )
        }.filter { it.key > 0 }
    }

    suspend fun getSessions(meetingKey: Int): List<F1Session> {
        val json = getArray("sessions", listOf("meeting_key" to meetingKey.toString()))
        return json.toObjects { item ->
            F1Session(
                key = item.optInt("session_key", -1),
                name = item.text("session_name") ?: "Session",
                type = item.text("session_type") ?: "",
                dateStart = item.text("date_start") ?: ""
            )
        }.filter { it.key > 0 }
            .sortedBy { it.dateStart }
    }

    suspend fun getDrivers(sessionKey: Int): List<F1Driver> {
        val json = getArray("drivers", listOf("session_key" to sessionKey.toString()))
        return json.toObjects { item ->
            F1Driver(
                number = item.optInt("driver_number", -1),
                acronym = item.text("name_acronym") ?: item.text("full_name")?.take(3)?.uppercase() ?: "—",
                fullName = item.text("full_name") ?: "Driver",
                teamName = item.text("team_name") ?: "",
                teamColour = item.text("team_colour") ?: "E53935"
            )
        }.filter { it.number > 0 }
            .distinctBy { it.number }
            .sortedBy { it.acronym }
    }

    suspend fun getLaps(sessionKey: Int, driverNumber: Int): List<F1Lap> {
        val json = getArray(
            "laps",
            listOf(
                "session_key" to sessionKey.toString(),
                "driver_number" to driverNumber.toString()
            )
        )

        return json.toObjectsNotNull { item ->
            val duration = item.optDouble("lap_duration", Double.NaN)
            val start = item.text("date_start")?.let(::parseInstant)
            if (!duration.isFinite() || duration <= 0.0 || start == null) {
                null
            } else {
                F1Lap(
                    number = item.optInt("lap_number", -1),
                    durationSeconds = duration,
                    dateStart = start,
                    sector1 = item.optNullableDouble("duration_sector_1"),
                    sector2 = item.optNullableDouble("duration_sector_2"),
                    sector3 = item.optNullableDouble("duration_sector_3"),
                    isPitOutLap = item.optBoolean("is_pit_out_lap", false)
                )
            }
        }.filter { it.number > 0 && !it.isPitOutLap }
            .sortedBy { it.number }
    }

    suspend fun getTelemetry(
        sessionKey: Int,
        driverNumber: Int,
        lap: F1Lap
    ): List<TelemetryPoint> {
        // A small margin on each side keeps boundary samples available without
        // downloading the entire session's car-data stream.
        val from = lap.dateStart.minusMillis(500).toString()
        val to = lap.dateStart.plusMillis((lap.durationSeconds * 1000.0).toLong() + 700).toString()
        val json = getArray(
            "car_data",
            listOf(
                "session_key" to sessionKey.toString(),
                "driver_number" to driverNumber.toString(),
                "date>=" to from,
                "date<=" to to
            )
        )

        return json.toObjectsNotNull { item ->
            val date = item.text("date")?.let(::parseInstant)
            if (date == null) {
                null
            } else {
                TelemetryPoint(
                    date = date,
                    speed = item.optDouble("speed", 0.0),
                    rpm = item.optInt("rpm", 0),
                    gear = item.optInt("n_gear", 0),
                    throttle = item.optDouble("throttle", 0.0),
                    brake = item.optInt("brake", 0) != 0,
                    drs = item.optInt("drs", 0)
                )
            }
        }.sortedBy { it.date }
    }

    private suspend fun getArray(
        endpoint: String,
        parameters: List<Pair<String, String>>
    ): JSONArray = withContext(Dispatchers.IO) {
        val builder = "$baseUrl/$endpoint".toHttpUrl().newBuilder()
        parameters.forEach { (name, value) -> builder.addQueryParameter(name, value) }
        val url = builder.build()
        val cacheKey = url.toString()

        cache[cacheKey]?.let { return@withContext JSONArray(it) }

        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Telemetry1-Android/0.1.1")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = when (response.code) {
                    429 -> "OpenF1 rate limit reached. Please wait a little before trying again."
                    404 -> "OpenF1 returned 404 for $endpoint. Request: $url. Response: ${body.take(180)}"
                    else -> "OpenF1 returned HTTP ${response.code} for $endpoint. Request: $url. Response: ${body.take(180)}"
                }
                throw IOException(detail)
            }
            cache[cacheKey] = body
            JSONArray(body)
        }
    }

    private fun parseInstant(value: String): Instant? {
        return try {
            Instant.parse(value)
        } catch (_: Exception) {
            try {
                OffsetDateTime.parse(value).toInstant()
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun JSONObject.text(key: String): String? {
        val value = optString(key, "").trim()
        return value.takeIf { it.isNotEmpty() && it != "null" }
    }

    private fun JSONObject.optNullableDouble(key: String): Double? {
        if (isNull(key) || !has(key)) return null
        val value = optDouble(key, Double.NaN)
        return value.takeIf { it.isFinite() }
    }

    private inline fun <T> JSONArray.toObjects(transform: (JSONObject) -> T): List<T> {
        return buildList {
            for (index in 0 until length()) {
                val item = optJSONObject(index) ?: continue
                add(transform(item))
            }
        }
    }

    private inline fun <T : Any> JSONArray.toObjectsNotNull(
        transform: (JSONObject) -> T?
    ): List<T> {
        return buildList {
            for (index in 0 until length()) {
                val item = optJSONObject(index) ?: continue
                transform(item)?.let(::add)
            }
        }
    }
}
