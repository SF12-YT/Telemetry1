package com.sf12.telemetry1.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.Normalizer
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class Meeting(
    val key: Int,
    val name: String,
    val location: String,
    val circuitInfoUrl: String? = null,
    val archivePath: String = "",
    val year: Int = 2026
)

data class CircuitCorner(val number: Int, val x: Double, val y: Double)

data class CircuitInfo(val corners: List<CircuitCorner>, val rotation: Double)

data class SessionSectorTime(val driverNumber: Int, val sector1: Double?, val sector2: Double?, val sector3: Double?)

data class RaceControlEvent(
    val date: Instant,
    val flag: String,
    val scope: String,
    val sector: Int?,
    val driverNumber: Int?,
    val category: String,
    val message: String
)

data class TeamRadioEvent(
    val date: Instant,
    val driverNumber: Int,
    val recordingUrl: String
)

data class TeamRadioLapMatch(
    val event: TeamRadioEvent,
    val lapNumber: Int,
    val elapsedSeconds: Double
)

/**
 * Maps absolute OpenF1 radio timestamps to the driver's archived lap timeline.
 * A lap owns the interval from its start up to the next recorded lap start;
 * the final lap uses its recorded duration as the interval boundary.
 */
internal fun mapTeamRadioEventsToLaps(
    events: List<TeamRadioEvent>,
    laps: List<F1Lap>
): List<TeamRadioLapMatch> {
    if (events.isEmpty() || laps.isEmpty()) return emptyList()
    val orderedLaps = laps.sortedBy { it.dateStart }
    return events.mapNotNull { event ->
        val index = orderedLaps.indexOfLast { !it.dateStart.isAfter(event.date) }
        if (index < 0) return@mapNotNull null
        val lap = orderedLaps[index]
        val startMillis = lap.dateStart.toEpochMilli()
        val eventMillis = event.date.toEpochMilli()
        val endMillis = orderedLaps.getOrNull(index + 1)?.dateStart?.toEpochMilli()
            ?: startMillis + (lap.durationSeconds * 1000.0).toLong()
        if (eventMillis >= endMillis || eventMillis < startMillis) return@mapNotNull null
        TeamRadioLapMatch(
            event = event,
            lapNumber = lap.number,
            elapsedSeconds = (eventMillis - startMillis) / 1000.0
        )
    }.sortedBy { it.event.date }
}

private data class OpenF1SessionMatch(
    val sessionKey: Int,
    val meetingName: String,
    val sessionName: String
)

fun activeRaceControlFlag(
    events: List<RaceControlEvent>,
    playbackTime: Instant,
    driverNumber: Int,
    currentSector: Int,
    defaultGreen: Boolean = false
): RaceControlEvent? {
    data class ScopeKey(val scope: String, val sector: Int? = null, val driver: Int? = null)
    val states = LinkedHashMap<ScopeKey, RaceControlEvent>()
    // Blue flags and black-and-white warnings are notifications, not persistent flag states.
    val transientNotifications = ArrayList<RaceControlEvent>()
    for (event in events.asSequence().filter { !it.date.isAfter(playbackTime) }.sortedBy { it.date }) {
        val scope = event.scope.trim().uppercase()
        val key = when (scope) {
            "TRACK" -> ScopeKey("TRACK")
            "SECTOR" -> ScopeKey("SECTOR", sector = event.sector)
            "DRIVER" -> ScopeKey("DRIVER", driver = event.driverNumber)
            else -> continue
        }
        if (event.flag.equals("BLUE", ignoreCase = true) ||
            event.flag.equals("BLACK AND WHITE", ignoreCase = true)
        ) {
            transientNotifications += event
            continue
        }
        if (event.flag.equals("CLEAR", ignoreCase = true)) {
            when (scope) {
                "TRACK" -> states.remove(ScopeKey("TRACK"))
                "SECTOR" -> if (event.sector == null) {
                    states.keys.filter { it.scope == "SECTOR" }.forEach { states.remove(it) }
                } else states.remove(key)
                "DRIVER" -> if (event.driverNumber == null) {
                    states.keys.filter { it.scope == "DRIVER" }.forEach { states.remove(it) }
                } else states.remove(key)
            }
        } else if (event.flag.isNotBlank()) {
            states[key] = event
        }
    }

    // Driver-scoped notifications only apply to the named driver. A track-scoped
    // black-and-white warning is briefly visible to everyone, never latched as state.
    val transientForPlayback = transientNotifications.lastOrNull { event ->
        val visible = java.time.Duration.between(event.date, playbackTime).seconds in 0..BLUE_FLAG_VISIBLE_SECONDS
        visible && when (event.scope.uppercase()) {
            "DRIVER" -> event.driverNumber == driverNumber
            "TRACK" -> event.flag.equals("BLACK AND WHITE", ignoreCase = true)
            else -> false
        }
    }

    fun priority(flag: String): Int = when (flag.uppercase()) {
        "RED" -> 100
        "DOUBLE YELLOW" -> 90
        "SC", "VSC" -> 85
        "YELLOW" -> 80
        "BLACK AND WHITE" -> 70
        "CHEQUERED", "CHECKERED" -> 110
        "GREEN" -> 10
        else -> 0
    }
    val applicable = states.values.filter { event ->
        when (event.scope.uppercase()) {
            "TRACK" -> true
            // OpenF1's sector field is a marshal-sector ID (e.g. 7, 8, 9),
            // not the lap timing sector (1, 2, 3). Until marshal-sector geometry
            // is mapped to car position, show any active marshal-sector caution.
            "SECTOR" -> true
            "DRIVER" -> event.driverNumber == driverNumber
            else -> false
        }
    }
    val highestPriority = applicable.maxWithOrNull(
        compareBy<RaceControlEvent> { priority(it.flag) }
            .thenBy { when (it.scope.uppercase()) { "DRIVER" -> 3; "SECTOR" -> 2; else -> 1 } }
            .thenBy { it.date }
    )
    // Notifications take precedence over green, but never over an active caution.
    if (highestPriority != null && priority(highestPriority.flag) > priority("GREEN")) return highestPriority
    if (transientForPlayback != null) return transientForPlayback
    if (highestPriority != null) return highestPriority
    return if (defaultGreen) RaceControlEvent(
        date = playbackTime,
        flag = "GREEN",
        scope = "TRACK",
        sector = null,
        driverNumber = null,
        category = "Default",
        message = "Green flag (default while race is active)"
    ) else highestPriority
}

private const val BLUE_FLAG_VISIBLE_SECONDS = 15L

internal fun telemetrySampleDate(lapStart: Instant, lapElapsedSeconds: Double): Instant =
    lapStart.plusMillis((lapElapsedSeconds * 1000.0).toLong())

data class F1Session(
    val key: Int,
    val name: String,
    val type: String,
    val dateStart: String,
    val archivePath: String = "",
    val year: Int = 2026
)

data class F1Driver(
    val number: Int,
    val acronym: String,
    val fullName: String,
    val teamName: String,
    val teamColour: String,
    val tCamColour: String = "FFFFFF"
)

data class F1Lap(
    val number: Int,
    val durationSeconds: Double,
    val dateStart: Instant,
    val sessionStartSeconds: Double = 0.0,
    val sector1: Double?,
    val sector2: Double?,
    val sector3: Double?,
    val isPitOutLap: Boolean,
    val compound: String? = null,
    val tyreLife: Int? = null,
    val stint: Int? = null,
    val position: Int? = null
)

data class GridDriverTelemetry(val driver: F1Driver, val points: List<TelemetryPoint>)

data class DriverPositionSample(val timestampMillis: Long, val position: Int)
data class DriverPositionSeries(val driver: F1Driver, val points: List<DriverPositionSample>)

data class TelemetryPoint(
    val date: Instant,
    val speed: Double,
    val rpm: Int,
    val gear: Int,
    val throttle: Double,
    val brake: Boolean,
    val drs: Int,
    val steeringAngle: Double? = null,
    val x: Double? = null,
    val y: Double? = null,
    val distance: Double? = null,
    val relativeDistance: Double? = null,
    val accelerationX: Double? = null,
    val accelerationY: Double? = null,
    val accelerationZ: Double? = null,
    val driverAhead: String? = null,
    val distanceToDriverAhead: Double? = null,
    // Residual longitudinal deceleration after the multi-signal lift-off baseline.
    // It can still include engine braking, MGU-K regeneration and hydraulic braking.
    val residualDecelerationG: Double? = null,
    // Experimental grip-envelope proxy; this is not measured pedal position.
    val brakingUtilisationPct: Double? = null,
    // Telemetry/model quality score, not a probability that the hydraulic pedal is pressed.
    val brakingConfidencePct: Double? = null,
    // One-sigma speed-derived acceleration uncertainty in G; excludes coast-model and MGU-K uncertainty.
    val brakingContributionUncertaintyG: Double? = null
)

/**
 * Historical session data is read from the TracingInsights year repositories.
 * Directory metadata comes from GitHub's Contents API; larger session files are
 * fetched from jsDelivr with raw.githubusercontent.com as a fallback.
 */
class TelemetryRepository {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()

    private val textCache = object : LinkedHashMap<String, String>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > TEXT_CACHE_MAX_ENTRIES
    }

    private fun cachedText(url: String): String? = synchronized(textCache) { textCache[url] }

    private fun cacheText(url: String, body: String) {
        synchronized(textCache) { textCache[url] = body }
    }
    private val meetingsByKey = ConcurrentHashMap<Int, Meeting>()
    private val sessionsByKey = ConcurrentHashMap<Int, F1Session>()
    private val driversBySession = ConcurrentHashMap<Int, List<F1Driver>>()
    private val driverCodesBySession = ConcurrentHashMap<Int, Map<Int, String>>()

    suspend fun getMeetings(year: Int): List<Meeting> {
        val url = "https://api.github.com/repos/TracingInsights/$year/contents?ref=main"
        val entries = JSONArray(fetchText(url))
        val meetings = buildList {
            for (i in 0 until entries.length()) {
                val item = entries.optJSONObject(i) ?: continue
                if (item.optString("type") != "dir") continue
                val name = item.optString("name")
                if (name.isBlank() || name.startsWith(".")) continue
                val path = item.optString("path", name)
                val key = stableKey("$year/$path")
                val raceCorners = rawUrl(year, "$path/Race/corners.json")
                add(Meeting(key, name, "", raceCorners, path, year))
            }
        }.sortedBy { it.name }
        meetings.forEach { meetingsByKey[it.key] = it }
        return meetings
    }

    suspend fun getSessions(meetingKey: Int): List<F1Session> {
        val meeting = meetingsByKey[meetingKey] ?: throw IOException("Grand Prix selection expired. Please select the season again.")
        val url = "https://api.github.com/repos/TracingInsights/${meeting.year}/contents/${encodePath(meeting.archivePath)}?ref=main"
        val entries = JSONArray(fetchText(url))
        val sessions = buildList {
            for (i in 0 until entries.length()) {
                val item = entries.optJSONObject(i) ?: continue
                if (item.optString("type") != "dir") continue
                val name = item.optString("name")
                if (!isSessionFolder(name)) continue
                val path = "${meeting.archivePath}/$name"
                val key = stableKey("${meeting.year}/$path")
                add(F1Session(key, name, name, "", path, meeting.year))
            }
        }.sortedBy { sessionOrder(it.name) }
        sessions.forEach { sessionsByKey[it.key] = it }
        return sessions
    }

    suspend fun getDrivers(sessionKey: Int): List<F1Driver> {
        val session = sessionFor(sessionKey)
        val root = JSONObject(fetchText(rawUrl(session.year, "${session.archivePath}/drivers.json")))
        val rows = root.optJSONArray("drivers") ?: JSONArray()
        // Older seasons (notably 2018) omit driver numbers from drivers.json.
        // The combined lap table still carries the code-to-car-number mapping.
        val lapTable = JSONObject(fetchText(rawUrl(session.year, "${session.archivePath}/session_laptimes.json")))
        val codes = lapTable.optJSONArray("drv") ?: JSONArray()
        val numbers = lapTable.optJSONArray("dNum") ?: JSONArray()
        val numberByCode = buildMap {
            for (i in 0 until minOf(codes.length(), numbers.length())) {
                val code = codes.optString(i)
                val number = numbers.optString(i).toIntOrNull()
                if (code.isNotBlank() && number != null) put(code, number)
            }
        }
        val drivers = buildList {
            for (i in 0 until rows.length()) {
                val item = rows.optJSONObject(i) ?: continue
                val code = item.text("driver") ?: continue
                val number = item.text("dn")?.toIntOrNull() ?: numberByCode[code] ?: continue
                val first = item.text("fn").orEmpty()
                val last = item.text("ln").orEmpty()
                add(
                    F1Driver(
                        number = number,
                        acronym = code,
                        fullName = listOf(first, last).filter { it.isNotBlank() }.joinToString(" ").ifBlank { code },
                        teamName = item.text("team").orEmpty(),
                        teamColour = item.text("tc")?.removePrefix("#") ?: "E53935",
                        tCamColour = (item.text("tcam") ?: item.text("tcamColour") ?: item.text("camColour") ?: item.text("cam"))?.removePrefix("#") ?: "FFFFFF"
                    )
                )
            }
        }.distinctBy { it.number }.sortedBy { it.acronym }
        driversBySession[sessionKey] = drivers
        driverCodesBySession[sessionKey] = drivers.associate { it.number to it.acronym }
        return drivers
    }

    suspend fun getLaps(sessionKey: Int, driverNumber: Int): List<F1Lap> {
        val session = sessionFor(sessionKey)
        val code = driverCode(sessionKey, driverNumber)
        val root = JSONObject(fetchText(rawUrl(session.year, "${session.archivePath}/$code/laptimes.json")))
        val times = root.optJSONArray("time") ?: JSONArray()
        val numbers = root.optJSONArray("lap") ?: JSONArray()
        val dates = root.optJSONArray("lSD")
        val sessionTimes = root.optJSONArray("lST")
        val s1 = root.optJSONArray("s1")
        val s2 = root.optJSONArray("s2")
        val s3 = root.optJSONArray("s3")
        val compounds = root.optJSONArray("compound")
        val lives = root.optJSONArray("life")
        val stints = root.optJSONArray("stint")
        val positions = root.optJSONArray("pos")

        return buildList {
            for (i in 0 until times.length()) {
                val duration = times.numberAt(i) ?: continue
                if (duration <= 0.0) continue
                val number = numbers.optInt(i, -1)
                if (number <= 0) continue
                val date = dates?.stringAt(i)?.let(::parseInstant)
                    ?: Instant.EPOCH.plusMillis(((sessionTimes?.numberAt(i) ?: 0.0) * 1000.0).toLong())
                val pitOut = false
                add(
                    F1Lap(
                        number = number,
                        durationSeconds = duration,
                        dateStart = date,
                        sessionStartSeconds = sessionTimes?.numberAt(i) ?: 0.0,
                        sector1 = s1?.numberAt(i),
                        sector2 = s2?.numberAt(i),
                        sector3 = s3?.numberAt(i),
                        isPitOutLap = pitOut,
                        compound = compounds?.stringAt(i)?.takeUnless { it == "None" },
                        tyreLife = lives?.numberAt(i)?.toInt(),
                        stint = stints?.numberAt(i)?.toInt(),
                        position = positions?.numberAt(i)?.toInt()
                    )
                )
            }
        }.filterNot { it.isPitOutLap }.sortedBy { it.number }
    }

    suspend fun getSessionSectorTimes(sessionKey: Int): List<SessionSectorTime> {
        val session = sessionFor(sessionKey)
        val root = JSONObject(fetchText(rawUrl(session.year, "${session.archivePath}/session_laptimes.json")))
        val drivers = root.optJSONArray("drv") ?: JSONArray()
        val numbers = root.optJSONArray("dNum") ?: JSONArray()
        val s1 = root.optJSONArray("s1")
        val s2 = root.optJSONArray("s2")
        val s3 = root.optJSONArray("s3")
        return buildList {
            for (i in 0 until drivers.length()) {
                val driverNumber = numbers.optString(i).toIntOrNull() ?: continue
                add(
                    SessionSectorTime(
                        driverNumber = driverNumber,
                        sector1 = s1?.numberAt(i),
                        sector2 = s2?.numberAt(i),
                        sector3 = s3?.numberAt(i)
                    )
                )
            }
        }
    }

    suspend fun getRaceControlEvents(meeting: Meeting, session: F1Session): List<RaceControlEvent> {
        if (session.year < 2023) return emptyList()

        val sessionName = session.name.trim()
        val expectedMeeting = normaliseMeetingName(meeting.name)

        // OpenF1 /sessions rows expose meeting_key, not meeting_name.
        // Resolve the meeting name through /meetings first, then select its session by key.
        val meetingsUrl = "https://api.openf1.org/v1/meetings?year=${session.year}"
        val meetingRows = JSONArray(fetchText(meetingsUrl))
        var apiMeetingKey: Int? = null
        for (i in 0 until meetingRows.length()) {
            val row = meetingRows.optJSONObject(i) ?: continue
            val apiMeetingName = normaliseMeetingName(row.optString("meeting_name", ""))
            if (apiMeetingName.isBlank() ||
                !(apiMeetingName == expectedMeeting ||
                    apiMeetingName.contains(expectedMeeting) ||
                    expectedMeeting.contains(apiMeetingName))
            ) continue
            val key = row.optInt("meeting_key", -1)
            if (key > 0) {
                apiMeetingKey = key
                break
            }
        }
        val resolvedMeetingKey = apiMeetingKey ?: return emptyList()

        val sessionsUrl = "https://api.openf1.org/v1/sessions?meeting_key=${resolvedMeetingKey}&session_name=${URLEncoder.encode(sessionName, StandardCharsets.UTF_8.name())}"
        val sessionRows = JSONArray(fetchText(sessionsUrl))
        val sessionKey = buildList {
            for (i in 0 until sessionRows.length()) {
                val row = sessionRows.optJSONObject(i) ?: continue
                if (!row.optString("session_name", "").equals(sessionName, ignoreCase = true)) continue
                val key = row.optInt("session_key", -1)
                if (key > 0) add(key)
            }
        }.firstOrNull() ?: return emptyList()

        val eventsUrl = "https://api.openf1.org/v1/race_control?session_key=${sessionKey}"
        val rows = JSONArray(fetchText(eventsUrl))
        return buildList {
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val date = row.text("date")?.let(::parseInstant) ?: continue
                val rawFlag = row.text("flag").orEmpty().uppercase().trim()
                val category = row.text("category").orEmpty().trim()
                val message = row.text("message").orEmpty().trim()
                val rawScope = row.text("scope").orEmpty().uppercase().trim()
                val inferredFlag = inferRaceControlFlag(rawFlag, category, message) ?: continue
                val scope = rawScope.takeIf { it in setOf("TRACK", "SECTOR", "DRIVER") }
                    ?: if (inferredFlag != "BLUE") "TRACK" else continue
                val driver = row.optInt("driver_number", -1).takeIf { it > 0 }
                val sector = parseRaceControlSector(row.optInt("sector", -1))
                if (scope == "DRIVER" && driver == null) continue
                if (scope == "SECTOR" && sector == null) continue
                add(
                    RaceControlEvent(
                        date = date,
                        flag = inferredFlag,
                        scope = scope,
                        sector = sector,
                        driverNumber = driver,
                        category = category,
                        message = message
                    )
                )
            }
        }.sortedBy { it.date }
    }

    suspend fun getTeamRadioEvents(meeting: Meeting, session: F1Session): List<TeamRadioEvent> {
        if (session.year < 2023) return emptyList()

        val expectedMeeting = normaliseMeetingName(meeting.name)
        val meetingRows = JSONArray(fetchText("https://api.openf1.org/v1/meetings?year=${session.year}"))
        val apiMeetingKey = (0 until meetingRows.length()).mapNotNull { index ->
            val row = meetingRows.optJSONObject(index) ?: return@mapNotNull null
            val name = normaliseMeetingName(row.optString("meeting_name", ""))
            if (name.isBlank() || !(name == expectedMeeting || name.contains(expectedMeeting) || expectedMeeting.contains(name))) null
            else row.optInt("meeting_key", -1).takeIf { it > 0 }
        }.firstOrNull() ?: return emptyList()

        val sessionName = URLEncoder.encode(session.name.trim(), StandardCharsets.UTF_8.name())
        val sessionRows = JSONArray(fetchText("https://api.openf1.org/v1/sessions?meeting_key=$apiMeetingKey&session_name=$sessionName"))
        val apiSessionKey = (0 until sessionRows.length()).mapNotNull { index ->
            val row = sessionRows.optJSONObject(index) ?: return@mapNotNull null
            if (!row.optString("session_name", "").equals(session.name.trim(), ignoreCase = true)) null
            else row.optInt("session_key", -1).takeIf { it > 0 }
        }.firstOrNull() ?: return emptyList()

        val rows = JSONArray(fetchText("https://api.openf1.org/v1/team_radio?session_key=$apiSessionKey"))
        return buildList {
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val date = row.text("date")?.let(::parseInstant) ?: continue
                val driverNumber = row.optInt("driver_number", -1).takeIf { it > 0 } ?: continue
                val recordingUrl = row.text("recording_url") ?: continue
                if (!recordingUrl.startsWith("https://")) continue
                add(TeamRadioEvent(date, driverNumber, recordingUrl))
            }
        }.sortedBy { it.date }
    }

    internal fun parseRaceControlSector(value: Int): Int? = value.takeIf { it > 0 }

    internal fun inferRaceControlFlag(flag: String, category: String, message: String): String? {
        val rawFlag = flag.uppercase().trim()
        val categoryText = category.uppercase().replace(Regex("[^A-Z]"), "")
        val text = "$category $message".uppercase()
        // OpenF1 can provide a generic YELLOW flag alongside SafetyCar metadata,
        // or explicit SC/VSC values. Preserve the intervention type for the UI.
        when {
            "VIRTUAL SAFETY CAR" in text || Regex("\\bVSC\\b").containsMatchIn(text) ||
                rawFlag in setOf("VSC", "VIRTUAL SAFETY CAR") -> return "VSC"
            "SAFETY CAR" in text || rawFlag in setOf("SC", "SAFETY CAR") ||
                (categoryText == "SAFETYCAR" && "DEPLOY" in text) -> return "SC"
        }
        if (rawFlag.isNotBlank()) {
            return when (rawFlag) {
                "CHEQUERED", "CHECKERED" -> "CHEQUERED"
                "DOUBLE YELLOW" -> "DOUBLE YELLOW"
                "BLACK AND WHITE" -> "BLACK AND WHITE"
                else -> rawFlag
            }
        }
        return when {
            "CHEQUERED" in text || "CHECKERED" in text -> "CHEQUERED"
            "BLACK AND WHITE" in text -> "BLACK AND WHITE"
            "DOUBLE YELLOW" in text -> "DOUBLE YELLOW"
            "YELLOW FLAG" in text -> "YELLOW"
            "RED FLAG" in text -> "RED"
            "BLUE FLAG" in text -> "BLUE"
            "GREEN FLAG" in text || "TRACK CLEAR" in text -> "GREEN"
            else -> null
        }
    }

    private fun normaliseMeetingName(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .lowercase()
            .replace(Regex("[^a-z0-9]"), "")

    suspend fun getCircuitInfo(url: String?): CircuitInfo? = withContext(Dispatchers.IO) {
        if (url.isNullOrBlank()) return@withContext null
        try {
            val root = JSONObject(fetchTextBlocking(url))
            val numbers = root.optJSONArray("CornerNumber")
            val xs = root.optJSONArray("X")
            val ys = root.optJSONArray("Y")
            if (numbers != null && xs != null && ys != null) {
                val corners = buildList {
                    for (i in 0 until minOf(numbers.length(), xs.length(), ys.length())) {
                        val number = numbers.optInt(i, -1)
                        val x = xs.numberAt(i) ?: continue
                        val y = ys.numberAt(i) ?: continue
                        if (number > 0) add(CircuitCorner(number, x, y))
                    }
                }
                return@withContext CircuitInfo(corners, root.optDouble("Rotation", 0.0)).takeIf { it.corners.isNotEmpty() }
            }

            val legacy = root.optJSONArray("corners") ?: JSONArray()
            val corners = buildList {
                for (i in 0 until legacy.length()) {
                    val corner = legacy.optJSONObject(i) ?: continue
                    val position = corner.optJSONObject("trackPosition") ?: corner
                    val number = corner.optInt("number", -1)
                    val x = position.optDouble("x", Double.NaN)
                    val y = position.optDouble("y", Double.NaN)
                    if (number > 0 && x.isFinite() && y.isFinite()) add(CircuitCorner(number, x, y))
                }
            }
            CircuitInfo(corners, root.optDouble("rotation", 0.0)).takeIf { it.corners.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getGridTelemetry(sessionKey: Int, referenceTime: Instant): List<GridDriverTelemetry> = coroutineScope {
        val drivers = driversBySession[sessionKey] ?: getDrivers(sessionKey)
        val semaphore = Semaphore(4)
        drivers.map { driver ->
            async {
                semaphore.withPermit {
                    try {
                        val laps = getLaps(sessionKey, driver.number)
                        // Find the lap this driver was actually completing at the
                        // reference session timestamp. Lap numbers are not a clock:
                        // cars can be on different laps at the same instant.
                        val lap = laps.minByOrNull { candidate ->
                            val start = candidate.dateStart.toEpochMilli()
                            val end = start + (candidate.durationSeconds * 1000.0).toLong()
                            val target = referenceTime.toEpochMilli()
                            when {
                                target < start -> start - target
                                target > end -> target - end
                                else -> 0L
                            }
                        }
                        if (lap == null) null else {
                            val samples = getTelemetry(sessionKey, driver.number, lap)
                            if (samples.isEmpty()) null else GridDriverTelemetry(driver, samples)
                        }
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }

    suspend fun getAllDriverPositions(sessionKey: Int): List<DriverPositionSeries> = coroutineScope {
        val sessionDrivers = driversBySession[sessionKey] ?: getDrivers(sessionKey)
        val semaphore = Semaphore(4)
        sessionDrivers.map { driver ->
            async {
                semaphore.withPermit {
                    try {
                        val driverLaps = getLaps(sessionKey, driver.number)
                        val samples = driverLaps.mapNotNull { lap ->
                            lap.position?.let { position ->
                                DriverPositionSample(lap.dateStart.toEpochMilli(), position)
                            }
                        }.sortedBy { it.timestampMillis }
                        DriverPositionSeries(driver, samples).takeIf { it.points.isNotEmpty() }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }

    suspend fun getTelemetry(
        sessionKey: Int,
        driverNumber: Int,
        lap: F1Lap
    ): List<TelemetryPoint> {
        val session = sessionFor(sessionKey)
        val code = driverCode(sessionKey, driverNumber)
        val root = JSONObject(fetchText(rawUrl(session.year, "${session.archivePath}/$code/${lap.number}_tel.json")))
        val tel = root.optJSONObject("tel") ?: root
        val times = tel.optJSONArray("time") ?: JSONArray()
        val rpm = tel.optJSONArray("rpm")
        val speed = tel.optJSONArray("speed")
        val gear = tel.optJSONArray("gear")
        val throttle = tel.optJSONArray("throttle")
        val brake = tel.optJSONArray("brake")
        val drs = tel.optJSONArray("drs")
        val steering = tel.optJSONArray("steering")
        val x = tel.optJSONArray("x")
        val y = tel.optJSONArray("y")
        val distance = tel.optJSONArray("distance")
        val relativeDistance = tel.optJSONArray("rel_distance")
        val accX = tel.optJSONArray("acc_x")
        val accY = tel.optJSONArray("acc_y")
        val accZ = tel.optJSONArray("acc_z")
        val ahead = tel.optJSONArray("DriverAhead")
        val gapAhead = tel.optJSONArray("DistanceToDriverAhead")

        return buildList {
            for (i in 0 until times.length()) {
                val elapsed = times.numberAt(i) ?: continue
                add(
                    TelemetryPoint(
                        // Each per-lap telemetry file stores time relative to
                        // the start of that lap (0..lap duration). The separate
                        // laptimes table's sesT field is session-relative and must
                        // not be subtracted here; doing so shifts telemetry hours
                        // before the lap and prevents race-control events aligning.
                        date = telemetrySampleDate(lap.dateStart, elapsed),
                        speed = speed?.numberAt(i) ?: 0.0,
                        rpm = (rpm?.numberAt(i) ?: 0.0).toInt(),
                        gear = (gear?.numberAt(i) ?: 0.0).toInt(),
                        throttle = throttle?.numberAt(i) ?: 0.0,
                        brake = (brake?.numberAt(i) ?: 0.0) != 0.0,
                        drs = (drs?.numberAt(i) ?: 0.0).toInt(),
                        steeringAngle = steering?.numberAt(i),
                        x = x?.numberAt(i),
                        y = y?.numberAt(i),
                        distance = distance?.numberAt(i),
                        relativeDistance = relativeDistance?.numberAt(i),
                        accelerationX = accX?.numberAt(i),
                        accelerationY = accY?.numberAt(i),
                        accelerationZ = accZ?.numberAt(i),
                        driverAhead = ahead?.stringAt(i)?.takeUnless { it == "None" },
                        distanceToDriverAhead = gapAhead?.numberAt(i)
                    )
                )
            }
        }
    }

    private fun sessionFor(key: Int): F1Session =
        sessionsByKey[key] ?: throw IOException("Session selection expired. Please select the Grand Prix again.")

    private suspend fun driverCode(sessionKey: Int, number: Int): String {
        val existing = driverCodesBySession[sessionKey]?.get(number)
        if (existing != null) return existing
        return getDrivers(sessionKey).firstOrNull { it.number == number }?.acronym
            ?: throw IOException("Driver $number is not present in this session.")
    }

    private fun isSessionFolder(name: String): Boolean {
        val value = name.lowercase()
        return value.startsWith("practice") || value == "qualifying" || value == "race" ||
            value == "sprint" || value.contains("sprint qualifying") || value.contains("sprint shootout")
    }

    private fun sessionOrder(name: String): Int = when (name.lowercase()) {
        "practice 1" -> 0
        "practice 2" -> 1
        "practice 3" -> 2
        "sprint qualifying", "sprint shootout" -> 3
        "sprint" -> 4
        "qualifying" -> 5
        "race" -> 6
        else -> 7
    }

    private fun stableKey(value: String): Int = (value.hashCode() and Int.MAX_VALUE).coerceAtLeast(1)

    private fun rawUrl(year: Int, path: String): String =
        "https://cdn.jsdelivr.net/gh/TracingInsights/$year@main/${encodePath(path)}"

    private fun rawFallback(year: Int, path: String): String =
        "https://raw.githubusercontent.com/TracingInsights/$year/main/${encodePath(path)}"

    private fun encodePath(path: String): String = path.split("/")
        .joinToString("/") { URLEncoder.encode(it, StandardCharsets.UTF_8.name()).replace("+", "%20") }

    private suspend fun fetchText(url: String): String = withContext(Dispatchers.IO) {
        fetchTextBlocking(url)
    }

    private fun fetchTextBlocking(url: String): String {
        cachedText(url)?.let { return it }
        val candidates = if (url.startsWith("https://cdn.jsdelivr.net/gh/TracingInsights/")) {
            listOf(url, url.replace("https://cdn.jsdelivr.net/gh/TracingInsights/", "https://raw.githubusercontent.com/TracingInsights/").replace("@main/", "/main/"))
        } else listOf(url)

        var lastError: Exception? = null
        for (candidate in candidates) {
            try {
                val request = Request.Builder()
                    .url(candidate)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Telemetry1-Android/0.2.0")
                    .get()
                    .build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) throw IOException("Data source returned HTTP ${response.code}: ${candidate.substringBefore('?')}")
                    cacheText(url, body)
                    return body
                }
            } catch (exception: Exception) {
                lastError = exception
            }
        }
        throw IOException(lastError?.message ?: "Could not download historical session data.")
    }

    private companion object { const val TEXT_CACHE_MAX_ENTRIES = 128 }

    internal fun parseInstant(value: String): Instant? = try {
        Instant.parse(value)
    } catch (_: Exception) {
        try {
            OffsetDateTime.parse(value).toInstant()
        } catch (_: Exception) {
            // TracingInsights laptimes.json stores lSD as timezone-free ISO
            // timestamps. These are UTC (they align with OpenF1 race-control
            // dates), so interpret them as UTC rather than falling back to
            // session-relative seconds near the Unix epoch.
            try { LocalDateTime.parse(value).toInstant(ZoneOffset.UTC) } catch (_: Exception) { null }
        }
    }

    private fun JSONObject.text(key: String): String? {
        val value = optString(key, "").trim()
        return value.takeIf { it.isNotEmpty() && it != "null" }
    }

    private fun JSONArray.stringAt(index: Int): String? {
        if (index !in 0 until length() || isNull(index)) return null
        return optString(index, "").takeIf { it.isNotBlank() && it != "null" }
    }

    private fun JSONArray.numberAt(index: Int): Double? {
        if (index !in 0 until length() || isNull(index)) return null
        val value = opt(index)
        val number = when (value) {
            is Number -> value.toDouble()
            is String -> value.toDoubleOrNull()
            else -> null
        }
        return number?.takeIf { it.isFinite() }
    }
}
