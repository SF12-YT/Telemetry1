package com.sf12.telemetry1

import android.os.Bundle
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.offset
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import com.sf12.telemetry1.data.BrakeCalibration
import com.sf12.telemetry1.data.BrakingPostLoadPipelineV398
import com.sf12.telemetry1.data.CachedCalibrationEntryV398
import com.sf12.telemetry1.data.CalibrationScopeKeyV398
import com.sf12.telemetry1.data.LapTelemetryInputV398
import com.sf12.telemetry1.data.Telemetry1BrakingEstimator
import com.sf12.telemetry1.data.F1Driver
import com.sf12.telemetry1.R
import com.sf12.telemetry1.data.GridDriverTelemetry
import com.sf12.telemetry1.data.DriverPositionSeries
import com.sf12.telemetry1.data.F1Lap
import com.sf12.telemetry1.data.F1Session
import com.sf12.telemetry1.data.Meeting
import com.sf12.telemetry1.data.CircuitInfo
import com.sf12.telemetry1.data.SessionSectorTime
import com.sf12.telemetry1.data.TelemetryRepository
import com.sf12.telemetry1.data.TelemetryPoint
import com.sf12.telemetry1.data.SteeringAngleEstimator
import com.sf12.telemetry1.data.RaceControlEvent
import com.sf12.telemetry1.data.TeamRadioEvent
import com.sf12.telemetry1.data.mapTeamRadioEventsToLaps
import com.sf12.telemetry1.data.activeRaceControlFlag
import java.security.KeyStore
import java.time.Instant
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import androidx.compose.runtime.withFrameNanos

private val AppBackground = Color(0xFF090B0F)
private val Panel = Color(0xFF141820)
private val PanelRaised = Color(0xFF1B212B)
private val TextPrimary = Color(0xFFF4F6F8)
private val TextMuted = Color(0xFF9AA4B2)
private val RacingRed = Color(0xFFFF3038)
private val GridLine = Color(0xFF303744)

private val TelemetryColors = darkColorScheme(
    primary = RacingRed,
    onPrimary = Color.White,
    secondary = Color(0xFF9BA8B8),
    background = AppBackground,
    surface = Panel,
    onSurface = TextPrimary,
    onBackground = TextPrimary
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        clearLegacyBlacktopCredentials()
        setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(
                    density = baseDensity.density * 0.90f,
                    fontScale = baseDensity.fontScale * 0.90f
                )
            ) {
                MaterialTheme(colorScheme = TelemetryColors) {
                    Telemetry1App()
                }
            }
        }
    }

    private fun clearLegacyBlacktopCredentials() {
        // Remove the encrypted API key left by pre-multi-signal builds.
        getSharedPreferences("telemetry1_private_keys", MODE_PRIVATE).edit().clear().apply()
        try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (keyStore.containsAlias("telemetry1_blacktop_aes")) {
                keyStore.deleteEntry("telemetry1_blacktop_aes")
            }
        } catch (_: Exception) {
            // Credential cleanup must never prevent the telemetry app from opening.
        }
    }
}

private data class SectorBenchmarks(
    val personalBest: List<Double?> = listOf(null, null, null),
    val sessionBest: List<Double?> = listOf(null, null, null),
    val driverBest: Map<Int, List<Double?>> = emptyMap()
)

private enum class TelemetryMetric(
    val label: String,
    val unit: String,
    val colour: Color
) {
    SPEED("Speed", "km/h", Color(0xFF55A7FF)),
    THROTTLE("Throttle", "%", Color(0xFF42C98F)),
    BRAKE_STATE("Brake state", "state", Color(0xFFFF4D55)),
    RESIDUAL_DECELERATION("Residual G", "G", Color(0xFFFF9B55)),
    BRAKING_UTILISATION("Braking util.", "%", Color(0xFFFFD166)),
    RPM("RPM", "rpm", Color(0xFFB58BFF)),
    LONGITUDINAL_G("Long G", "G", Color(0xFFFF9B55)),
    LATERAL_G("Lat G", "G", Color(0xFF62C4FF)),
    BRAKING_CONFIDENCE("Confidence", "%", Color(0xFFFFD166)),
    BRAKING_UNCERTAINTY("RTS σ", "G", Color(0xFF9B8CFF))
}

private data class MetricSeries(
    val metric: TelemetryMetric,
    val values: List<Double>,
    val minimum: Double,
    val maximum: Double
)

private enum class AppPage(val label: String) { GRAPHS("GRAPHS"), TRACK("TRACK"), TIMING("TIMING"), RACE_CONTROL("RACE CONTROL"), STEERING_WHEEL("STEERING WHEEL") }
private enum class GraphViewMode { STILL, PLAYBACK }
private enum class CircuitDotMode { COMPARISON, LIVE }
private enum class SessionAnalysisGraph { DRIVER_COMPARISON, ALL_DRIVER_POSITIONS }

private data class MapDot(
    val driver: F1Driver,
    val x: Double,
    val y: Double
)

private fun teamDotColor(value: String): Color = try {
    val normalized = value.removePrefix("#").let { if (it.length == 6) "#$it" else it }
    Color(android.graphics.Color.parseColor(normalized))
} catch (_: Exception) {
    Color(0xFFE53935)
}

private fun driverDotColor(driver: F1Driver): Color {
    val team = driver.teamName.lowercase(Locale.ROOT)
    val historical = when {
        "red bull" in team -> "3671C6"
        "ferrari" in team -> "E8002D"
        "mclaren" in team -> "FF8000"
        "mercedes" in team -> "27F4D2"
        "aston martin" in team -> "229971"
        "alpine" in team -> "0093CC"
        "williams" in team -> "64C4FF"
        team == "rb" || "visa cash app rb" in team || "alphatauri" in team -> "6692FF"
        "haas" in team -> "B6BABD"
        "sauber" in team -> "52E252"
        else -> null
    }
    return teamDotColor(historical ?: driver.teamColour)
}

private fun tCamDotColor(value: String): Color {
    val normalized = value.lowercase()
    return if (normalized.contains("yellow") || normalized.removePrefix("#") in setOf("ffff00", "fff200", "ffea00", "fce903")) {
        Color(0xFFFFE500)
    } else {
        Color.White
    }
}

@Composable
private fun Telemetry1App() {
    val repository = remember { TelemetryRepository() }
    val brakeEstimator = remember { Telemetry1BrakingEstimator() }
    val postLoadBrakingPipeline = remember { BrakingPostLoadPipelineV398(brakeEstimator) }
    var brakeCalibrationEntry by remember { mutableStateOf<CachedCalibrationEntryV398?>(null) }
    var brakeCalibration by remember { mutableStateOf(BrakeCalibration.fallback()) }
    var brakeCalibrationBusy by remember { mutableStateOf(false) }
    var sessionMaxSpeed by remember { mutableStateOf(0.0) }
    var selectedYear by remember { mutableIntStateOf(2025) }

    var meetings by remember { mutableStateOf(emptyList<Meeting>()) }
    var selectedMeeting by remember { mutableStateOf<Meeting?>(null) }
    var sessions by remember { mutableStateOf(emptyList<F1Session>()) }
    var selectedSession by remember { mutableStateOf<F1Session?>(null) }
    var drivers by remember { mutableStateOf(emptyList<F1Driver>()) }
    var selectedDriver by remember { mutableStateOf<F1Driver?>(null) }
    var laps by remember { mutableStateOf(emptyList<F1Lap>()) }
    var selectedLap by remember { mutableStateOf<F1Lap?>(null) }
    var telemetry by remember { mutableStateOf(emptyList<TelemetryPoint>()) }
    var raceControlEvents by remember { mutableStateOf(emptyList<RaceControlEvent>()) }
    var teamRadioEvents by remember { mutableStateOf(emptyList<TeamRadioEvent>()) }
    val radioLapCounts = remember(laps, teamRadioEvents, selectedDriver?.number) {
        mapTeamRadioEventsToLaps(
            teamRadioEvents.filter { it.driverNumber == selectedDriver?.number },
            laps
        ).groupingBy { it.lapNumber }.eachCount()
    }
    var selectedMetrics by remember { mutableStateOf(setOf(TelemetryMetric.SPEED)) }
    var gridTelemetry by remember { mutableStateOf(emptyList<GridDriverTelemetry>()) }
    var sessionPositions by remember { mutableStateOf(emptyList<DriverPositionSeries>()) }
    var gridLoading by remember { mutableStateOf(false) }
    var showGrid by remember { mutableStateOf(false) }
    var gridSelection by remember { mutableStateOf<Set<Int>?>(null) }
    var followCloseUp by remember { mutableStateOf(false) }
    var followDriverNumber by remember { mutableIntStateOf(-1) }
    var circuitDotMode by remember { mutableStateOf(CircuitDotMode.COMPARISON) }
    var graphViewMode by remember { mutableStateOf(GraphViewMode.STILL) }
    var sessionAnalysisGraph by remember { mutableStateOf(SessionAnalysisGraph.DRIVER_COMPARISON) }
    var comparisonMetric by remember { mutableStateOf(TelemetryMetric.SPEED) }

    val isPracticeOrQualifying = selectedSession?.name?.uppercase()?.let {
        it.contains("PRACTICE") || it.contains("QUALIFY") || it.contains("SHOOTOUT")
    } == true
    var playbackIndex by remember { mutableIntStateOf(0) }
    var playbackPosition by remember { mutableFloatStateOf(0f) }
    val selectedGridEntries = gridTelemetry.filter { gridSelection == null || it.driver.number in gridSelection.orEmpty() }
    val activeFollowDriverNumber = selectedGridEntries.firstOrNull { it.driver.number == followDriverNumber }?.driver?.number
        ?: selectedGridEntries.firstOrNull()?.driver?.number
        ?: selectedDriver?.number ?: -1
    val followedGridEntry = selectedGridEntries.firstOrNull { it.driver.number == activeFollowDriverNumber }
        ?: selectedGridEntries.firstOrNull()
    val comparisonGridEntry = selectedGridEntries.firstOrNull { it.driver.number != followedGridEntry?.driver?.number }
    val graphPlayheadPoint = telemetry.getOrNull(playbackPosition.roundToInt().coerceIn(0, (telemetry.size - 1).coerceAtLeast(0)))
    var playbackOffsets by remember { mutableStateOf(emptyList<Long>()) }
    var isPlaying by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableStateOf(1.0f) }
    val context = LocalContext.current
    val radioPlayer = remember { MediaPlayer() }
    var radioPrepared by remember { mutableStateOf(false) }
    var previousRadioPlaybackTime by remember { mutableStateOf<Instant?>(null) }
    val radioPlaybackActive by rememberUpdatedState(isPlaying)
    val radioPlaybackSpeed by rememberUpdatedState(playbackSpeed)
    val latestRadioPlaybackTime by rememberUpdatedState(telemetry.getOrNull(playbackIndex)?.date)
    DisposableEffect(radioPlayer) {
        radioPlayer.setOnCompletionListener { player ->
            radioPrepared = false
            try { player.reset() } catch (_: Exception) { }
        }
        radioPlayer.setOnErrorListener { player, _, _ ->
            radioPrepared = false
            try { player.reset() } catch (_: Exception) { }
            true
        }
        onDispose {
            try { radioPlayer.release() } catch (_: Exception) { }
        }
    }
    var autoplayNextLap by remember { mutableStateOf(false) }
    var prefetchedLapNumber by remember { mutableIntStateOf(-1) }
    var prefetchedTelemetry by remember { mutableStateOf(emptyList<TelemetryPoint>()) }
    var prefetchedPlaybackOffsets by remember { mutableStateOf(emptyList<Long>()) }
    var timelineLapNumber by remember { mutableIntStateOf(-1) }
    var circuitInfo by remember { mutableStateOf<CircuitInfo?>(null) }
    var sessionSectorTimes by remember { mutableStateOf(emptyList<SessionSectorTime>()) }
    var sectorBenchmarks by remember { mutableStateOf(SectorBenchmarks()) }
    var drawerOpen by remember { mutableStateOf(false) }
    var selectedPage by remember { mutableStateOf(AppPage.GRAPHS) }

    // Keep the running animation loop connected to current selections and preload state
    // without cancelling it when the next lap is installed.
    val latestPlaybackOffsets by rememberUpdatedState(playbackOffsets)
    val latestPlaybackPosition by rememberUpdatedState(playbackPosition)
    val latestAutoplayNextLap by rememberUpdatedState(autoplayNextLap)
    val latestLaps by rememberUpdatedState(laps)
    val latestSelectedLapNumber by rememberUpdatedState(selectedLap?.number)
    val latestPrefetchedLapNumber by rememberUpdatedState(prefetchedLapNumber)
    val latestPrefetchedTelemetry by rememberUpdatedState(prefetchedTelemetry)
    val latestPrefetchedPlaybackOffsets by rememberUpdatedState(prefetchedPlaybackOffsets)

    var lapTelemetryRequestToken by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var loadingLabel by remember { mutableStateOf("Loading season…") }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedYear) {
        loading = true
        loadingLabel = "Loading ${selectedYear} meetings…"
        error = null
        meetings = emptyList()
        selectedMeeting = null
        sessions = emptyList()
        selectedSession = null
        drivers = emptyList()
        selectedDriver = null
        laps = emptyList()
        selectedLap = null
        telemetry = emptyList()
        try {
            meetings = repository.getMeetings(selectedYear)
            selectedMeeting = meetings.firstOrNull { it.name == "Australian Grand Prix" } ?: meetings.firstOrNull()
            if (meetings.isEmpty()) error = "No meetings were returned for $selectedYear."
        } catch (exception: Exception) {
            error = exception.message ?: "Could not load the season."
        } finally {
            loading = false
        }
    }

    LaunchedEffect(selectedMeeting?.key) {
        val meeting = selectedMeeting ?: return@LaunchedEffect
        loading = true
        val circuitDeferred = async { repository.getCircuitInfo(meeting.circuitInfoUrl) }

        loadingLabel = "Loading sessions…"
        error = null
        sessions = emptyList()
        selectedSession = null
        drivers = emptyList()
        selectedDriver = null
        laps = emptyList()
        selectedLap = null
        telemetry = emptyList()
        try {
            sessions = repository.getSessions(meeting.key)
            circuitInfo = circuitDeferred.await()
            selectedSession = sessions.firstOrNull { it.name.equals("Race", ignoreCase = true) }
                ?: sessions.lastOrNull()
            if (sessions.isEmpty()) error = "No sessions are available for this meeting."
        } catch (exception: Exception) {
            error = exception.message ?: "Could not load sessions."
        } finally {
            loading = false
        }
    }

    LaunchedEffect(selectedMeeting?.key, selectedSession?.key) {
        raceControlEvents = emptyList()
        teamRadioEvents = emptyList()
        val meeting = selectedMeeting ?: return@LaunchedEffect
        val session = selectedSession ?: return@LaunchedEffect
        try {
            coroutineScope {
                val flagsRequest = async { repository.getRaceControlEvents(meeting, session) }
                val radioRequest = async {
                    try { repository.getTeamRadioEvents(meeting, session) } catch (_: Exception) { emptyList() }
                }
                raceControlEvents = flagsRequest.await()
                teamRadioEvents = radioRequest.await()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Both feeds are supplementary; telemetry playback remains usable if either is unavailable.
            teamRadioEvents = emptyList()
        }
    }

    LaunchedEffect(selectedSession?.key, selectedDriver?.number, sessionSectorTimes) {
        val driverNumber = selectedDriver?.number ?: -1
        sectorBenchmarks = withContext(Dispatchers.Default) {
            val perDriver = sessionSectorTimes.groupBy { it.driverNumber }.mapValues { (_, rows) ->
                (0..2).map { sector ->
                    rows.mapNotNull { row ->
                        when (sector) { 0 -> row.sector1; 1 -> row.sector2; else -> row.sector3 }
                    }.minOrNull()
                }
            }
            val sessionBest = (0..2).map { sector ->
                perDriver.values.mapNotNull { it.getOrNull(sector) }.minOrNull()
            }
            SectorBenchmarks(
                personalBest = perDriver[driverNumber] ?: listOf(null, null, null),
                sessionBest = sessionBest,
                driverBest = perDriver
            )
        }
    }

    LaunchedEffect(selectedSession?.key) {
        sessionSectorTimes = emptyList()
        val session = selectedSession ?: return@LaunchedEffect
        loading = true
        loadingLabel = "Preparing session data…"
        error = null
        drivers = emptyList()
        selectedDriver = null
        laps = emptyList()
        selectedLap = null
        telemetry = emptyList()
        try {
            // These datasets are independent; fetch them together rather than
            // making the driver list wait for every lap comparison record.
            coroutineScope {
                val driversRequest = async { repository.getDrivers(session.key) }
                val sectorsRequest = async { repository.getSessionSectorTimes(session.key) }
                drivers = driversRequest.await()
                sessionSectorTimes = sectorsRequest.await()
            }
            selectedDriver = drivers.firstOrNull()
            if (drivers.isEmpty()) error = "No driver data is available for this session."
        } catch (exception: Exception) {
            error = exception.message ?: "Could not load session data."
        } finally {
            loading = false
        }
    }

    LaunchedEffect(selectedSession?.key, selectedDriver?.number) {
        val session = selectedSession ?: return@LaunchedEffect
        val driver = selectedDriver ?: return@LaunchedEffect
        loading = true
        loadingLabel = "Loading laps for ${driver.acronym}…"
        error = null
        laps = emptyList()
        selectedLap = null
        telemetry = emptyList()
        try {
            laps = repository.getLaps(session.key, driver.number)
            selectedLap = laps.minByOrNull { it.durationSeconds }
            if (laps.isEmpty()) error = "No completed lap timings were found for this driver."
        } catch (exception: Exception) {
            error = exception.message ?: "Could not load laps."
        } finally {
            loading = false
        }
    }

    LaunchedEffect(selectedSession?.key, selectedDriver?.number, selectedLap?.number, laps, prefetchedLapNumber) {
        val session = selectedSession ?: return@LaunchedEffect
        val driver = selectedDriver ?: return@LaunchedEffect
        val currentLap = selectedLap ?: return@LaunchedEffect
        val nextLap = laps.firstOrNull { it.number > currentLap.number }
        val previousLap = laps.lastOrNull { it.number < currentLap.number }

        // Warm the adjacent-lap telemetry cache even when autoplay is off.
        // Keep the next lap in memory for an instant autoplay hand-off; the
        // previous lap is warmed in the repository's response cache.
        if (nextLap != null && !(prefetchedLapNumber == nextLap.number && prefetchedTelemetry.isNotEmpty())) {
            try {
                val prepared = repository.getTelemetry(session.key, driver.number, nextLap)
                val preparedOffsets = withContext(Dispatchers.Default) { buildPlaybackOffsets(prepared) }
                if (selectedLap?.number == currentLap.number) {
                    prefetchedTelemetry = prepared
                    prefetchedPlaybackOffsets = preparedOffsets
                    prefetchedLapNumber = nextLap.number
                }
            } catch (_: Exception) { }
        }
        if (previousLap != null) {
            try { repository.getTelemetry(session.key, driver.number, previousLap) } catch (_: Exception) { }
        }
    }


    // Build a per-driver coastdown baseline from evenly spaced laps across
    // this session. A bounded sample avoids downloading every lap on mobile.
    LaunchedEffect(selectedSession?.key, selectedDriver?.number, laps.map { it.number }) {
        val session = selectedSession
        val driver = selectedDriver
        if (session == null || driver == null || laps.isEmpty()) {
            brakeCalibrationEntry = null
            brakeCalibration = BrakeCalibration.fallback()
            sessionMaxSpeed = 0.0
            brakeCalibrationBusy = false
            return@LaunchedEffect
        }

        brakeCalibrationEntry = null
        sessionMaxSpeed = 0.0
        brakeCalibration = BrakeCalibration.fallback()
        brakeCalibrationBusy = true
        try {
            // Use every completed lap for this driver's session-wide lift-off baseline.
            // Sampling only ten laps can miss changing fuel, tyre and track conditions.
            val calibrationLaps = laps.sortedBy { it.number }
            val sessionSamples = coroutineScope {
                val semaphore = Semaphore(3)
                calibrationLaps.map { calibrationLap ->
                    async {
                        semaphore.withPermit {
                            repository.getTelemetry(session.key, driver.number, calibrationLap)
                        }
                    }
                }.awaitAll()
            }
            sessionMaxSpeed = sessionSamples.asSequence().flatten().maxOfOrNull { it.speed } ?: 0.0
            val resolvedEntry = withContext(Dispatchers.Default) {
                postLoadBrakingPipeline.resolveCalibration(
                    scope = CalibrationScopeKeyV398(
                        driverId = driver.number.toString(),
                        sessionId = session.key.toString(),
                        stintId = "SESSION_ALL",
                        coastInputsDigest = ""
                    ),
                    coastInputs = sessionSamples
                ) {
                    brakeEstimator.fitSessionCoastdownRts(sessionSamples)
                }
            }
            brakeCalibrationEntry = resolvedEntry
            brakeCalibration = resolvedEntry.calibration
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            brakeCalibrationEntry = null
            brakeCalibration = BrakeCalibration.fallback()
        } finally {
            brakeCalibrationBusy = false
        }
    }

    // Resolve calibration first, then use the provenance-aware post-load cache.
    // Raw provider samples remain untouched and playback never runs estimation.
    LaunchedEffect(
        telemetry,
        selectedSession?.key,
        selectedDriver?.number,
        selectedLap?.number,
        brakeCalibrationEntry,
        brakeCalibration
    ) {
        val session = selectedSession
        val driver = selectedDriver
        val lap = selectedLap
        if (telemetry.isNotEmpty() && session != null && driver != null && lap != null) {
            val sourceTelemetry = telemetry
            val cached = withContext(Dispatchers.Default) {
                val calibrationEntry = brakeCalibrationEntry
                    ?: postLoadBrakingPipeline.resolveCalibration(
                        scope = CalibrationScopeKeyV398(
                            driverId = driver.number.toString(),
                            sessionId = session.key.toString(),
                            stintId = "SESSION_ALL",
                            coastInputsDigest = ""
                        ),
                        coastInputs = emptyList()
                    ) {
                        brakeCalibration
                    }
                postLoadBrakingPipeline.estimateLap(
                    LapTelemetryInputV398(
                        driverId = driver.number.toString(),
                        sessionId = session.key.toString(),
                        lapId = lap.number.toString(),
                        samples = sourceTelemetry
                    ),
                    calibrationEntry
                )
            }
            currentCoroutineContext().ensureActive()
            if (selectedSession?.key == session.key &&
                selectedDriver?.number == driver.number &&
                selectedLap?.number == lap.number &&
                telemetry === sourceTelemetry
            ) {
                telemetry = cached.samples
            }
        }
    }

    LaunchedEffect(selectedSession?.key) {
        gridSelection = null
        followDriverNumber = -1
        circuitDotMode = CircuitDotMode.COMPARISON
        sessionAnalysisGraph = SessionAnalysisGraph.DRIVER_COMPARISON
    }

    LaunchedEffect(selectedSession?.key, selectedLap?.number, showGrid, isPracticeOrQualifying) {
        val session = selectedSession
        val lap = selectedLap
        if ((!showGrid && !isPracticeOrQualifying) || session == null || lap == null) {
            gridTelemetry = emptyList()
            sessionPositions = emptyList()
            return@LaunchedEffect
        }
        gridLoading = true
        try {
            val referenceTime = lap.dateStart.plusMillis((lap.durationSeconds * 500.0).toLong())
            coroutineScope {
                val gridRequest = async { repository.getGridTelemetry(session.key, referenceTime) }
                val positionsRequest = async {
                    if (isPracticeOrQualifying) repository.getAllDriverPositions(session.key) else emptyList()
                }
                gridTelemetry = gridRequest.await()
                sessionPositions = positionsRequest.await()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            gridTelemetry = emptyList()
            sessionPositions = emptyList()
        } finally {
            gridLoading = false
        }
    }

    // The single-driver chart receives post-load braking estimates, but the
    // comparison chart uses grid telemetry. Estimate the two compared drivers
    // with their own full-session coastdown calibration before plotting.
    LaunchedEffect(
        selectedSession?.key,
        selectedLap?.number,
        followedGridEntry?.driver?.number,
        comparisonGridEntry?.driver?.number,
        isPracticeOrQualifying
    ) {
        val session = selectedSession
        val lap = selectedLap
        val pair = listOfNotNull(followedGridEntry, comparisonGridEntry)
        if (!isPracticeOrQualifying || session == null || lap == null || pair.isEmpty()) {
            return@LaunchedEffect
        }
        try {
            val estimatedPair = coroutineScope {
                pair.map { entry ->
                    async {
                        try {
                            val driverLaps = repository.getLaps(session.key, entry.driver.number)
                                .sortedBy { it.number }
                            val sessionSamples = driverLaps.map { driverLap ->
                                repository.getTelemetry(session.key, entry.driver.number, driverLap)
                            }
                            val calibration = withContext(Dispatchers.Default) {
                                brakeEstimator.fitSessionCoastdownRts(sessionSamples)
                            }
                            val estimated = withContext(Dispatchers.Default) {
                                brakeEstimator.estimateLapRts(entry.points, calibration)
                            }
                            entry.driver.number to entry.copy(points = estimated)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    }
                }.awaitAll().filterNotNull().associate { it }
            }
            currentCoroutineContext().ensureActive()
            gridTelemetry = gridTelemetry.map { current ->
                estimatedPair[current.driver.number] ?: current
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep raw comparison telemetry available if an estimate cannot be built.
        }
    }

    LaunchedEffect(telemetry) {
        if (telemetry.isEmpty()) {
            playbackOffsets = emptyList()
            timelineLapNumber = -1
            playbackPosition = 0f
            playbackIndex = 0
            isPlaying = false
        } else if (timelineLapNumber != selectedLap?.number || playbackOffsets.size != telemetry.size) {
            // Initial/manual lap loads prepare their timeline off the UI thread.
            // Autoplay handoffs arrive with the next lap's timeline already cached.
            playbackOffsets = withContext(Dispatchers.Default) { buildPlaybackOffsets(telemetry) }
            timelineLapNumber = selectedLap?.number ?: -1
            playbackPosition = 0f
            playbackIndex = 0
            isPlaying = false
        }
    }

    // Team radio follows the absolute session timestamps of the selected lap.
    // A clip starts automatically when playback crosses its recorded timestamp.
    LaunchedEffect(selectedSession?.key, selectedDriver?.number, selectedLap?.number, telemetry) {
        previousRadioPlaybackTime = telemetry.firstOrNull()?.date
        radioPrepared = false
        try { radioPlayer.reset() } catch (_: Exception) { }
    }

    LaunchedEffect(isPlaying, playbackIndex, telemetry, teamRadioEvents, selectedDriver?.number, playbackSpeed) {
        if (telemetry.isEmpty() || playbackIndex !in telemetry.indices) return@LaunchedEffect
        val currentTime = telemetry[playbackIndex].date
        val previousTime = previousRadioPlaybackTime
        if (!isPlaying) {
            previousRadioPlaybackTime = currentTime
            if (radioPlayer.isPlaying) {
                try { radioPlayer.pause() } catch (_: Exception) { }
            }
            return@LaunchedEffect
        }

        if (previousTime != null && currentTime.isAfter(previousTime)) {
            val nextRadio = teamRadioEvents
                .asSequence()
                .filter { it.driverNumber == selectedDriver?.number }
                .filter { it.date.isAfter(previousTime) && !it.date.isAfter(currentTime) }
                .firstOrNull()
            if (nextRadio != null) {
                radioPrepared = false
                try {
                    radioPlayer.reset()
                    radioPlayer.setDataSource(context, Uri.parse(nextRadio.recordingUrl))
                    radioPlayer.setOnPreparedListener { player ->
                        radioPrepared = true
                        try {
                            player.playbackParams = PlaybackParams().setSpeed(radioPlaybackSpeed.coerceIn(0.5f, 4f))
                            // Preparing a remote MP3 takes time. Seek into the clip by the
                            // telemetry time elapsed since its event timestamp so audio
                            // remains aligned instead of starting late.
                            val now = latestRadioPlaybackTime
                            val elapsedMs = now?.let {
                                java.time.Duration.between(nextRadio.date, it).toMillis().coerceAtLeast(0L)
                            } ?: 0L
                            if (elapsedMs >= player.duration.toLong()) {
                                radioPrepared = false
                                player.reset()
                            } else {
                                if (elapsedMs > 0L) player.seekTo(elapsedMs.toInt())
                                if (radioPlaybackActive) player.start()
                            }
                        } catch (_: Exception) { }
                    }
                    radioPlayer.prepareAsync()
                } catch (_: Exception) {
                    radioPrepared = false
                    try { radioPlayer.reset() } catch (_: Exception) { }
                }
            }
        }
        previousRadioPlaybackTime = currentTime
        // Resume a clip that was paused, or finished preparing while playback
        // was paused, even when the telemetry sample itself has not advanced.
        if (isPlaying && radioPrepared && !radioPlayer.isPlaying) {
            try { radioPlayer.start() } catch (_: Exception) { }
        }
        if (radioPrepared && radioPlayer.isPlaying) {
            try { radioPlayer.playbackParams = PlaybackParams().setSpeed(playbackSpeed.coerceIn(0.5f, 4f)) } catch (_: Exception) { }
        }
    }

    LaunchedEffect(isPlaying, playbackSpeed) {
        if (!isPlaying || latestPlaybackOffsets.size < 2) return@LaunchedEffect

        var offsets = latestPlaybackOffsets
        val startPosition = latestPlaybackPosition.coerceIn(0f, offsets.lastIndex.toFloat())
        val startLower = startPosition.toInt().coerceIn(0, offsets.lastIndex)
        val startUpper = (startLower + 1).coerceAtMost(offsets.lastIndex)
        val startFraction = startPosition - startLower
        var baseElapsed = offsets[startLower] +
            ((offsets[startUpper] - offsets[startLower]) * startFraction).toLong()
        var startFrame = withFrameNanos { it }
        var lastUiFrame = startFrame

        while (true) {
            val frameTime = withFrameNanos { it }
            if (frameTime - lastUiFrame < 33_000_000L) continue
            lastUiFrame = frameTime
            val frameDelta = (frameTime - startFrame).coerceAtLeast(0L)
            val elapsed = (baseElapsed + (frameDelta.toDouble() * playbackSpeed.toDouble()).toLong())
                .coerceAtMost(offsets.last().coerceAtLeast(1L))

            // This search is tiny (one lap of samples), so keep it on the
            // animation frame instead of paying for a dispatcher hop every frame.
            var low = 0
            var high = offsets.lastIndex
            while (low < high) {
                val middle = (low + high + 1) ushr 1
                if (offsets[middle] <= elapsed) low = middle else high = middle - 1
            }
            val position = if (low >= offsets.lastIndex) low.toFloat()
            else {
                val interval = (offsets[low + 1] - offsets[low]).coerceAtLeast(1L)
                low + ((elapsed - offsets[low]).toFloat() / interval).coerceIn(0f, 1f)
            }
            playbackPosition = position
            val nearestIndex = position.roundToInt().coerceIn(0, offsets.lastIndex)
            if (nearestIndex != playbackIndex) playbackIndex = nearestIndex

            if (elapsed >= offsets.last().coerceAtLeast(1L)) {
                val currentLapNumber = latestSelectedLapNumber ?: Int.MAX_VALUE
                val nextLap = if (latestAutoplayNextLap) latestLaps.firstOrNull { it.number > currentLapNumber } else null
                val nextTelemetry = latestPrefetchedTelemetry
                val nextOffsets = latestPrefetchedPlaybackOffsets
                if (
                    nextLap != null &&
                    latestPrefetchedLapNumber == nextLap.number &&
                    nextTelemetry.size >= 2 &&
                    nextOffsets.size == nextTelemetry.size
                ) {
                    // Install the preloaded lap and continue this same frame loop.
                    // No coroutine restart or extra frame is needed at the boundary.
                    timelineLapNumber = nextLap.number
                    playbackOffsets = nextOffsets
                    playbackPosition = 0f
                    playbackIndex = 0
                    telemetry = nextTelemetry
                    selectedLap = nextLap
                    prefetchedLapNumber = -1
                    prefetchedTelemetry = emptyList()
                    prefetchedPlaybackOffsets = emptyList()

                    offsets = nextOffsets
                    baseElapsed = 0L
                    startFrame = frameTime
                } else {
                    isPlaying = false
                    playbackPosition = offsets.lastIndex.toFloat()
                    playbackIndex = offsets.lastIndex
                    break
                }
            }
        }
    }

    LaunchedEffect(selectedSession?.key, selectedDriver?.number, selectedLap?.number) {
        val requestToken = ++lapTelemetryRequestToken
        val session = selectedSession ?: return@LaunchedEffect
        val driver = selectedDriver ?: return@LaunchedEffect
        val lap = selectedLap ?: return@LaunchedEffect
        if (timelineLapNumber == lap.number && telemetry.isNotEmpty()) return@LaunchedEffect
        loading = true
        loadingLabel = "Loading lap telemetry…"
        error = null
        val readyTelemetry = if (prefetchedLapNumber == lap.number) prefetchedTelemetry else emptyList()
        telemetry = readyTelemetry
        if (readyTelemetry.isNotEmpty()) {
            prefetchedTelemetry = emptyList()
            prefetchedPlaybackOffsets = emptyList()
            prefetchedLapNumber = -1
        }
        try {
            val loaded = if (readyTelemetry.isNotEmpty()) readyTelemetry
                else repository.getTelemetry(session.key, driver.number, lap)
            currentCoroutineContext().ensureActive()
            if (requestToken == lapTelemetryRequestToken &&
                selectedSession?.key == session.key &&
                selectedDriver?.number == driver.number &&
                selectedLap?.number == lap.number
            ) {
                telemetry = loaded
                if (loaded.isEmpty()) error = "No car telemetry samples were returned for this lap."
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exception: Exception) {
            if (requestToken == lapTelemetryRequestToken) {
                error = exception.message ?: "Could not load lap telemetry."
            }
        } finally {
            if (requestToken == lapTelemetryRequestToken) loading = false
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = AppBackground
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 18.dp,
                top = 22.dp,
                end = 18.dp,
                bottom = 176.dp
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Header(onMenuClick = { drawerOpen = true })
            }

            if (loading) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = RacingRed,
                            strokeWidth = 2.dp
                        )
                        Text(loadingLabel, color = TextMuted, fontSize = 13.sp)
                    }
                }
            }

            if (error != null) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF321A20)),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(
                            text = error.orEmpty(),
                            modifier = Modifier.padding(14.dp),
                            color = Color(0xFFFFA8AE),
                            fontSize = 13.sp
                        )
                    }
                }
            }

            if (telemetry.isNotEmpty() && selectedLap != null) {
                when (selectedPage) {
                    AppPage.GRAPHS -> item {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SectionHeading("GRAPHS", "${selectedDriver?.acronym ?: "Driver"} · Lap ${selectedLap?.number ?: "—"}")
                            SectionHeading("TELEMETRY TRACE", "${telemetry.size} samples · relative lap profile")
                            GraphViewModeControls(graphViewMode) { graphViewMode = it }
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                TelemetryMetric.entries.forEach { metric ->
                                    FilterChip(
                                        selected = metric in selectedMetrics,
                                        onClick = {
                                            selectedMetrics = when {
                                                metric in selectedMetrics && selectedMetrics.size > 1 -> selectedMetrics - metric
                                                metric !in selectedMetrics -> selectedMetrics + metric
                                                else -> selectedMetrics
                                            }
                                        },
                                        label = { Text(metric.label, fontSize = 10.sp) },
                                        colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = metric.colour.copy(alpha = 0.22f),
                                            selectedLabelColor = metric.colour,
                                            labelColor = TextMuted
                                        )
                                    )
                                }
                            }
                            MetricChart(
                                points = telemetry,
                                metrics = selectedMetrics,
                                playheadPosition = playbackPosition,
                                viewMode = graphViewMode,
                                calibration = brakeCalibration,
                                calibrating = brakeCalibrationBusy
                            )
                            if (isPracticeOrQualifying) {
                                SectionHeading("SESSION ANALYSIS", "FP / Qualifying · ${selectedGridEntries.size} drivers selected")
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    FilterChip(
                                        selected = sessionAnalysisGraph == SessionAnalysisGraph.DRIVER_COMPARISON,
                                        onClick = { sessionAnalysisGraph = SessionAnalysisGraph.DRIVER_COMPARISON },
                                        label = { Text("DRIVER COMPARISON", fontSize = 9.sp) }
                                    )
                                    FilterChip(
                                        selected = sessionAnalysisGraph == SessionAnalysisGraph.ALL_DRIVER_POSITIONS,
                                        onClick = { sessionAnalysisGraph = SessionAnalysisGraph.ALL_DRIVER_POSITIONS },
                                        label = { Text("ALL-DRIVER POSITIONS", fontSize = 9.sp) }
                                    )
                                }
                                if (sessionAnalysisGraph == SessionAnalysisGraph.DRIVER_COMPARISON) {
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        TelemetryMetric.entries.forEach { metric ->
                                            FilterChip(
                                                selected = comparisonMetric == metric,
                                                onClick = { comparisonMetric = metric },
                                                label = { Text(metric.label, fontSize = 10.sp) },
                                                colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                                                    selectedContainerColor = metric.colour.copy(alpha = 0.22f),
                                                    selectedLabelColor = metric.colour,
                                                    labelColor = TextMuted
                                                )
                                            )
                                        }
                                    }
                                    DriverComparisonChart(
                                        first = followedGridEntry,
                                        second = comparisonGridEntry,
                                        metric = comparisonMetric,
                                        playheadRelativeDistance = graphPlayheadPoint?.relativeDistance ?: 0.5,
                                        viewMode = graphViewMode
                                    )
                                } else {
                                    AllDriverPositionChart(
                                        drivers = sessionPositions,
                                        playheadTimeMillis = graphPlayheadPoint?.date?.toEpochMilli()
                                            ?: telemetry.firstOrNull()?.date?.toEpochMilli(),
                                        viewMode = graphViewMode
                                    )
                                }
                            }
                        }
                    }
                    AppPage.TRACK -> item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            SectionHeading("TRACK", "${selectedMeeting?.name.orEmpty()} · ${selectedSession?.name.orEmpty()}")
                            CircuitMapPanel(
                                info = circuitInfo,
                                points = telemetry,
                                position = playbackPosition,
                                selectedDriver = selectedDriver,
                                gridDrivers = gridTelemetry,
                                gridLoading = gridLoading,
                                showGrid = showGrid,
                                onShowGridChange = { showGrid = it },
                                gridSelection = gridSelection,
                                onGridSelectionChange = { gridSelection = it },
                                followCloseUp = followCloseUp,
                                onFollowChange = { followCloseUp = it },
                                dotMode = circuitDotMode,
                                onDotModeChange = { circuitDotMode = it },
                                followDriverNumber = activeFollowDriverNumber,
                                onFollowDriverChange = { followDriverNumber = it },
                                showSessionModes = isPracticeOrQualifying
                            )
                        }
                    }
                    AppPage.TIMING -> {
                        item {
                            SectionHeading("TIMING", "${selectedMeeting?.name.orEmpty()} · ${selectedSession?.name.orEmpty()}")
                            LapOverview(
                                driver = selectedDriver,
                                meeting = selectedMeeting,
                                session = selectedSession,
                                lap = selectedLap!!,
                                points = telemetry
                            )
                        }
                        item {
                            BottomTelemetryDock(
                                points = telemetry,
                                position = playbackPosition,
                                driver = selectedDriver,
                                lap = selectedLap,
                                sessionMaxSpeed = sessionMaxSpeed,
                                benchmarks = sectorBenchmarks,
                                raceControlEvents = raceControlEvents,
                                isRaceSession = selectedSession?.name?.uppercase() == "RACE" ||
                                    selectedSession?.name?.uppercase() == "SPRINT",
                                elapsedSeconds = run {
                                    val p = playbackPosition.coerceIn(0f, telemetry.lastIndex.toFloat())
                                    val lo = p.toInt()
                                    val hi = (lo + 1).coerceAtMost(telemetry.lastIndex)
                                    val fraction = p - lo
                                    val a = telemetry[lo].date.toEpochMilli()
                                    val b = telemetry[hi].date.toEpochMilli()
                                    (a + ((b - a) * fraction).toLong() - telemetry.first().date.toEpochMilli()).coerceAtLeast(0L) / 1000.0
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        item {
                            PlaybackPanel(
                                points = telemetry,
                                position = playbackPosition,
                                playing = isPlaying,
                                speed = playbackSpeed,
                                autoplayNextLap = autoplayNextLap,
                                onAutoplayChange = { autoplayNextLap = it },
                                onIndexChange = { newPosition ->
                                    playbackPosition = newPosition.coerceIn(0f, telemetry.lastIndex.toFloat())
                                    playbackIndex = newPosition.roundToInt().coerceIn(0, telemetry.lastIndex)
                                },
                                onScrubStart = { isPlaying = false },
                                onScrubFinished = { resumePlayback -> if (resumePlayback) isPlaying = true },
                                onPlayPause = {
                                    if (playbackPosition >= telemetry.lastIndex) {
                                        playbackPosition = 0f
                                        playbackIndex = 0
                                    }
                                    isPlaying = !isPlaying
                                },
                                onRestart = {
                                    playbackPosition = 0f
                                    playbackIndex = 0
                                    isPlaying = false
                                },
                                onSpeedChange = { playbackSpeed = it }
                            )
                        }
                        item {
                            SectionHeading("SECTOR BENCHMARKS", "Purple = session best · green = personal best")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                (0..2).forEach { index ->
                                    val best = sectorBenchmarks.personalBest.getOrNull(index)
                                    StatTile("SECTOR ${index + 1}", best?.let(::formatLapTime) ?: "—", Modifier.weight(1f))
                                }
                            }
                        }
                    }
                    AppPage.RACE_CONTROL -> Unit
                    AppPage.STEERING_WHEEL -> item {
                        RedBullSteeringWheelPanel(
                            points = telemetry,
                            position = playbackPosition,
                            driver = selectedDriver,
                            lap = selectedLap,
                            year = selectedYear,
                            raceControlEvents = raceControlEvents,
                            isRaceSession = selectedSession?.name?.uppercase() == "RACE" ||
                                selectedSession?.name?.uppercase() == "SPRINT"
                        )
                    }
                }
            }

            if (selectedPage == AppPage.RACE_CONTROL) {
                item {
                    RaceControlPage(
                        events = raceControlEvents,
                        radioEvents = teamRadioEvents,
                        selectedDriver = selectedDriver
                    )
                }
            }

            if (selectedPage == AppPage.TIMING) item {
                Text(
                    "DATA SOURCE  ·  TracingInsights historical archive",
                    color = TextMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp
                )
                Text(
                    "Independent, unofficial app. Historical telemetry archive covers 2018 onward; published sessions are available after processing.",
                    color = TextMuted,
                    fontSize = 11.sp
                )
                Text(
                    "BRAKING MODEL  ·  MULTI-SIGNAL ESTIMATE",
                    color = TextMuted,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "Uses speed-derived longitudinal G, path-derived lateral G, RPM, gear, throttle and DRS. Brake ON/OFF is reference evidence, not an estimator gate.",
                    color = TextMuted,
                    fontSize = 9.sp
                )
            }
        }
        Column(modifier = Modifier.align(Alignment.BottomCenter)) {
            if (telemetry.isNotEmpty() && selectedLap != null) {
                SharedPlaybackBar(
                    points = telemetry,
                    position = playbackPosition,
                    playing = isPlaying,
                    onPositionChange = { value ->
                        isPlaying = false
                        playbackPosition = value.coerceIn(0f, telemetry.lastIndex.toFloat())
                        playbackIndex = playbackPosition.roundToInt().coerceIn(0, telemetry.lastIndex)
                    },
                    onPlayPause = {
                        if (playbackPosition >= telemetry.lastIndex) {
                            playbackPosition = 0f
                            playbackIndex = 0
                        }
                        isPlaying = !isPlaying
                    },
                    onRestart = {
                        playbackPosition = 0f
                        playbackIndex = 0
                        isPlaying = false
                    }
                )
            }
            AppBottomNavigation(selectedPage = selectedPage, onSelect = { selectedPage = it })
        }
        if (drawerOpen) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f)).clickable { drawerOpen = false })
        }
        Box(
            modifier = Modifier.align(Alignment.CenterStart)
                .offset { IntOffset(if (drawerOpen) 0 else -1000, 0) }
                .fillMaxHeight().width(310.dp)
                .background(Color(0xFF10151D)).padding(18.dp)
        ) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(13.dp)) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("SELECT SESSION", color = RacingRed, fontSize = 12.sp, fontWeight = FontWeight.Black, letterSpacing = 1.2.sp)
                        Text("✕", color = TextPrimary, modifier = Modifier.clickable { drawerOpen = false }.padding(6.dp))
                    }
                }
                item { ChoiceField("Season", selectedYear.toString(), (2018..2026).toList().reversed(), { it.toString() }) { selectedYear = it } }
                item { ChoiceField("Grand Prix", selectedMeeting?.name ?: "Loading…", meetings, { it.name }) { selectedMeeting = it } }
                item { ChoiceField("Session", selectedSession?.name ?: "Select session", sessions, { it.name }) { selectedSession = it } }
                item { ChoiceField("Driver", selectedDriver?.let { "${it.acronym} · ${it.teamName}" } ?: "Select driver", drivers, { "${it.acronym} · ${it.teamName}" }) { selectedDriver = it; drawerOpen = false } }
                item { ChoiceField("Lap", selectedLap?.let { formatLap(it, radioLapCounts[it.number] ?: 0) } ?: "Select lap", laps, { formatLap(it, radioLapCounts[it.number] ?: 0) }) { selectedLap = it; drawerOpen = false } }

            }
        }
        }
    }
}

@Composable
private fun SharedPlaybackBar(
    points: List<TelemetryPoint>,
    position: Float,
    playing: Boolean,
    onPositionChange: (Float) -> Unit,
    onPlayPause: () -> Unit,
    onRestart: () -> Unit
) {
    if (points.isEmpty()) return
    val bounded = position.coerceIn(0f, points.lastIndex.toFloat())
    val elapsed = points[bounded.roundToInt().coerceIn(0, points.lastIndex)].date
        .toEpochMilli() - points.first().date.toEpochMilli()
    val total = (points.last().date.toEpochMilli() - points.first().date.toEpochMilli()).coerceAtLeast(1L)
    Surface(color = Color(0xFF10151D), tonalElevation = 5.dp) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            Slider(
                value = bounded,
                onValueChange = onPositionChange,
                valueRange = 0f..points.lastIndex.toFloat(),
                modifier = Modifier.fillMaxWidth().height(20.dp)
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(String.format(Locale.US, "%.1fs", elapsed / 1000.0), color = TextMuted, fontSize = 8.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("↺", color = TextPrimary, fontSize = 15.sp, modifier = Modifier.clickable(onClick = onRestart).padding(horizontal = 3.dp))
                    Text(if (playing) "Ⅱ" else "▶", color = RacingRed, fontSize = 16.sp, fontWeight = FontWeight.Black, modifier = Modifier.clickable(onClick = onPlayPause).padding(horizontal = 5.dp))
                }
                Text(String.format(Locale.US, "%.1fs", total / 1000.0), color = TextMuted, fontSize = 9.sp)
            }
        }
    }
}


@Composable
private fun WheelDisplayCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueSize: Float = 6.5f,
    valueColor: Color = Color(0xFFF1F3F5),
    labelColor: Color = Color(0xFFB9C2CC),
    boldValue: Boolean = true
) {
    Column(
        modifier = modifier.fillMaxSize()
            .border(0.25.dp, Color(0xFFBEC7D2).copy(alpha = 0.58f))
            .padding(horizontal = 0.5.dp, vertical = 0.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (label.isNotBlank()) {
            Text(
                label,
                color = labelColor,
                fontSize = if (label.length <= 3) 3.8.sp else 3.2.sp,
                lineHeight = if (label.length <= 3) 3.7.sp else 3.1.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
        }
        Text(
            value,
            color = valueColor,
            fontSize = valueSize.sp,
            lineHeight = valueSize.sp,
            fontWeight = if (boldValue) FontWeight.Black else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip
        )
    }
}

@Composable
private fun RedBullRevLights(rpm: Int, lapPeakRpm: Int, modifier: Modifier = Modifier) {
    val peak = lapPeakRpm.coerceAtLeast(1)
    // The left bank is reserved for ERS (not inferred from RPM).
    // Red and blue are cumulative RPM thresholds, so both banks stay lit at shift threshold.
    val ersOn = false // ERS deployment is not present in the current telemetry feed.
    val redOn = rpm >= (peak * 0.87f).roundToInt()
    val blueOn = rpm >= (peak * 0.94f).roundToInt()
    val green = Color(0xFF35E879)
    val red = Color(0xFFFF3038)
    val blue = Color(0xFF278CFF)

    Canvas(modifier = modifier) {
        val radius = size.height * 0.17f
        val step = size.width / 15f
        repeat(15) { index ->
            val isActive = when (index) {
                in 0..4 -> ersOn
                in 5..9 -> redOn
                else -> blueOn
            }
            val activeColor = when (index) {
                in 0..4 -> if (ersOn) green else Color(0xFF777777)
                in 5..9 -> if (redOn) red else Color(0xFF777777)
                else -> if (blueOn) blue else Color(0xFF777777)
            }
            val center = androidx.compose.ui.geometry.Offset(
                x = step * (index + 0.5f),
                y = size.height / 2f
            )
            if (isActive) {
                drawCircle(
                    color = activeColor.copy(alpha = 0.42f),
                    radius = radius * 1.8f,
                    center = center
                )
            }
            drawCircle(color = activeColor, radius = radius, center = center)
        }
    }
}

private fun wheelSectorTime(seconds: Double?): String =
    seconds?.takeIf { it.isFinite() && it > 0.0 }
        ?.let { String.format(Locale.US, "%.3f", it) }
        ?: "--.---"

private fun wheelLapTime(seconds: Double?): String =
    seconds?.takeIf { it.isFinite() && it > 0.0 }?.let {
        val minutes = (it / 60.0).toInt()
        String.format(Locale.US, "%d:%06.3f", minutes, it - minutes * 60.0)
    } ?: "--:--.---"

@Composable
private fun RedBullSteeringWheelPanel(
    points: List<TelemetryPoint>,
    position: Float,
    driver: F1Driver?,
    lap: F1Lap?,
    year: Int,
    raceControlEvents: List<RaceControlEvent>,
    isRaceSession: Boolean
) {
    val isRedBull = driver?.teamName?.contains("Red Bull", ignoreCase = true) == true
    val isFerrari = driver?.teamName?.contains("Ferrari", ignoreCase = true) == true
    if (!isRedBull && !isFerrari) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF10151D)),
            shape = RoundedCornerShape(14.dp)
        ) {
            Text(
                "Steering-wheel artwork is currently available for Red Bull and Ferrari drivers.",
                modifier = Modifier.padding(16.dp),
                color = TextMuted,
                fontSize = 12.sp
            )
        }
        return
    }
    if (points.isEmpty()) return

    val bounded = position.coerceIn(0f, points.lastIndex.toFloat())
    val lower = bounded.toInt()
    val upper = (lower + 1).coerceAtMost(points.lastIndex)
    val fraction = bounded - lower
    val a = points[lower]
    val b = points[upper]
    val speed = a.speed + (b.speed - a.speed) * fraction
    val rpm = (a.rpm + (b.rpm - a.rpm) * fraction).roundToInt()
    val lapPeakRpm = remember(points) { points.maxOfOrNull { it.rpm } ?: rpm }
    val interpolatedTimeMillis = a.date.toEpochMilli() +
        ((b.date.toEpochMilli() - a.date.toEpochMilli()) * fraction).toLong()
    val lapElapsedSeconds = (
        interpolatedTimeMillis - points.first().date.toEpochMilli()
    ).coerceAtLeast(0L) / 1000.0
    val sector1End = lap?.sector1 ?: 0.0
    val sector2End = sector1End + (lap?.sector2 ?: 0.0)
    val activeSector = when {
        lapElapsedSeconds < sector1End -> 1
        lapElapsedSeconds < sector2End -> 2
        else -> 3
    }
    val wheelRaceFlag = activeRaceControlFlag(
        events = raceControlEvents,
        playbackTime = Instant.ofEpochMilli(interpolatedTimeMillis),
        driverNumber = driver.number,
        currentSector = activeSector,
        defaultGreen = isRaceSession
    )
    val gear = if (fraction < 0.5f) a.gear else b.gear
    val drs = if (fraction < 0.5f) a.drs else b.drs
    val recordedSteering = when {
        a.steeringAngle != null && b.steeringAngle != null ->
            (a.steeringAngle + (b.steeringAngle - a.steeringAngle) * fraction).toFloat()
        fraction < 0.5f -> a.steeringAngle?.toFloat()
        else -> b.steeringAngle?.toFloat()
    }
    val steeringEstimate = remember(points, position, year) {
        SteeringAngleEstimator.estimateAtPosition(points, position.toDouble(), year)
    }
    val estimatedWheelAngle = steeringEstimate?.steeringWheelAngleDegrees
    val displayedWheelAngle = recordedSteering?.toDouble() ?: estimatedWheelAngle
    val wheelVisualRotation = (
        recordedSteering?.toDouble() ?: -(estimatedWheelAngle ?: 0.0)
    ).toFloat().coerceIn(-90f, 90f)
    val drsActive = drs in listOf(10, 12, 14)
    val context = LocalContext.current
    val wheelAssetName = if (isFerrari) "SCUDERIA-FERRARI-SW.png" else "RED-BULL-SW.png"
    val wheelImage = remember(context, wheelAssetName) {
        runCatching {
            context.assets.open(wheelAssetName).use { input ->
                BitmapFactory.decodeStream(input)?.asImageBitmap()
            }
        }.getOrNull()
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeading(
            "STEERING WHEEL",
            (if (isFerrari) "Ferrari · pre-2024 placeholder" else "Red Bull 2022") +
                " · $year · ${driver.acronym}"
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF10151D)),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val imageAspect = wheelImage?.let { it.width.toFloat() / it.height.toFloat() } ?: (1914f / 842f)
                val imageScale = 0.60f
                // Keep the viewport a fixed square-plus-margin at every steering angle.
                // This reserves the full 90° rotated width once, without angle-driven reflow.
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val wheelImageWidth = maxWidth * imageScale
                    val wheelImageHeight = wheelImageWidth / imageAspect
                    val wheelViewportHeight = maxWidth * imageScale + 16.dp
                    Box(
                        modifier = Modifier.fillMaxWidth()
                            .height(wheelViewportHeight)
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth(imageScale)
                                .aspectRatio(imageAspect)
                                .align(Alignment.Center)
                                .graphicsLayer {
                                    rotationZ = wheelVisualRotation
                                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin.Center
                                }
                        ) {
                            if (wheelImage != null) {
                                Image(
                                    bitmap = wheelImage,
                                    contentDescription = "2022 Red Bull steering wheel",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                                    filterQuality = FilterQuality.High
                                )
                                if (isRedBull) {
                                    RedBullRevLights(
                                        rpm = rpm,
                                        lapPeakRpm = lapPeakRpm,
                                        modifier = Modifier
                                            .offset(
                                                x = wheelImageWidth * 0.389f,
                                                y = wheelImageHeight * 0.0683f
                                            )
                                            .width(wheelImageWidth * 0.222f)
                                            .height(wheelImageHeight * 0.043f)
                                    )
                                    RedBullRaceControlLeds(
                                        flag = wheelRaceFlag?.flag,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            } else {
                                Text(
                                    "Steering-wheel image could not be loaded.",
                                    color = Color.White,
                                    fontSize = 10.sp
                                )
                            }

                            if (isRedBull) {
                                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                                    Column(
                                    // Match the actual pale LCD panel in RED-BULL-SW.png:
                                    // source image 1914x842, panel bounds x=766..1147, y=116..343.
                                    modifier = Modifier.offset(
                                        x = maxWidth * (766f / 1914f),
                                        y = maxHeight * (116f / 842f)
                                    )
                                        .width(maxWidth * (382f / 1914f))
                                        .height(maxHeight * (228f / 842f))
                                        .clip(RoundedCornerShape(1.5.dp))
                                        .background(Color(0xF20A0E14))
                                        .border(0.45.dp, Color(0xFFCFD5DC))
                                ) {
                                    Row(modifier = Modifier.weight(0.27f)) {
                                        WheelDisplayCell(
                                            "",
                                            wheelSectorTime(lap?.sector1),
                                            Modifier.weight(1f),
                                            valueSize = 6.2f,
                                            valueColor = Color(0xFFDAE7F4)
                                        )
                                        WheelDisplayCell(
                                            "",
                                            rpm.toString(),
                                            Modifier.weight(1f),
                                            valueSize = 6.2f,
                                            valueColor = Color(0xFFFFD08A)
                                        )
                                        WheelDisplayCell(
                                            "",
                                            wheelSectorTime(lap?.sector2),
                                            Modifier.weight(1f),
                                            valueSize = 6.2f,
                                            valueColor = Color(0xFFDAE7F4)
                                        )
                                    }

                                    Row(modifier = Modifier.weight(0.48f)) {
                                        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                            WheelDisplayCell(
                                                "SPEED",
                                                speed.roundToInt().toString(),
                                                Modifier.weight(1f),
                                                valueSize = 5.7f,
                                                valueColor = Color(0xFF8FC7FF)
                                            )
                                            WheelDisplayCell(
                                                "LAP",
                                                lap?.number?.toString() ?: "--",
                                                Modifier.weight(1f),
                                                valueSize = 5.7f
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                            WheelDisplayCell(
                                                "",
                                                "--.-°",
                                                Modifier.weight(1f),
                                                valueSize = 5.2f,
                                                valueColor = Color(0xFFFFD08A)
                                            )
                                            WheelDisplayCell(
                                                "",
                                                "--.-°",
                                                Modifier.weight(1f),
                                                valueSize = 5.2f,
                                                valueColor = Color(0xFFFFD08A)
                                            )
                                        }
                                        WheelDisplayCell(
                                            "GEAR",
                                            if (gear > 0) gear.toString() else "N",
                                            Modifier.weight(1f).fillMaxHeight(),
                                            valueSize = 8.0f,
                                            valueColor = Color.White
                                        )
                                        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                            WheelDisplayCell(
                                                "",
                                                "--.-°",
                                                Modifier.weight(1f),
                                                valueSize = 5.2f,
                                                valueColor = Color(0xFFFFD08A)
                                            )
                                            WheelDisplayCell(
                                                "",
                                                "--.-°",
                                                Modifier.weight(1f),
                                                valueSize = 5.2f,
                                                valueColor = Color(0xFFFFD08A)
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                            WheelDisplayCell(
                                                "BB",
                                                "--.-%",
                                                Modifier.weight(1f),
                                                valueSize = 5.4f
                                            )
                                            WheelDisplayCell(
                                                "",
                                                "--.- kg",
                                                Modifier.weight(1f),
                                                valueSize = 4.0f
                                            )
                                        }
                                    }

                                    Row(modifier = Modifier.weight(0.25f)) {
                                        WheelDisplayCell(
                                            "DRS",
                                            if (drsActive) "OPEN" else "OFF",
                                            Modifier.weight(1f),
                                            valueSize = 5.3f,
                                            valueColor = if (drsActive) Color(0xFF63E6A2) else Color(0xFFCED5DE)
                                        )
                                        WheelDisplayCell(
                                            "",
                                            wheelLapTime(lapElapsedSeconds),
                                            Modifier.weight(1.2f),
                                            valueSize = 5.1f,
                                            valueColor = Color(0xFFFFD08A)
                                        )
                                        WheelDisplayCell(
                                            "ERS",
                                            "--%",
                                            Modifier.weight(1f),
                                            valueSize = 5.3f
                                        )
                                    }
                                    }
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (recordedSteering != null) "RECORDED STEERING" else "EST. STEERING-WHEEL ANGLE",
                        color = TextMuted,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        displayedWheelAngle?.let { String.format(Locale.US, "%+.1f°", it) }
                            ?: "UNAVAILABLE",
                        color = if (displayedWheelAngle != null) Color(0xFF78B4FF) else Color(0xFFFFC46B),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (steeringEstimate != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("EST. FRONT-WHEEL ANGLE", color = TextMuted, fontSize = 8.sp)
                        Text(
                            String.format(Locale.US, "%+.2f°", steeringEstimate.frontWheelAngleDegrees),
                            color = Color(0xFFB7C8DC),
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Text(
                    when {
                        recordedSteering != null ->
                            "Recorded steering is shown when present; otherwise rotation uses the geometric estimate."
                        steeringEstimate != null ->
                            "Geometry-based estimate. Wheelbase and steering ratio remain provisional calibration values."
                        else ->
                            "Estimate unavailable here: continuous X/Y and distance data are required across the 50 m window."
                    },
                    color = TextMuted,
                    fontSize = 8.sp
                )
            }
        }
        Text(
            "LIVE STEERING TELEMETRY · FIXED LAYOUT DURING ROTATION",
            color = Color(0xFF8DADE0),
            fontSize = 8.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.4.sp
        )
    }
}

@Composable
private fun AppBottomNavigation(
    selectedPage: AppPage,
    onSelect: (AppPage) -> Unit
) {
    Surface(color = Color(0xFF0E131B), shadowElevation = 12.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppPage.entries.forEach { page ->
                FilterChip(
                    selected = selectedPage == page,
                    onClick = { onSelect(page) },
                    modifier = Modifier.weight(1f),
                    label = {
                        Text(
                            when (page) {
                                AppPage.GRAPHS -> "GRAPH"
                                AppPage.TRACK -> "TRACK"
                                AppPage.TIMING -> "TIMING"
                                AppPage.RACE_CONTROL -> "RACE"
                                AppPage.STEERING_WHEEL -> "WHEEL"
                            },
                            fontSize = 7.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                )
            }
        }
    }
}

@Composable
private fun RaceControlPage(
    events: List<RaceControlEvent>,
    radioEvents: List<TeamRadioEvent>,
    selectedDriver: F1Driver?
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionHeading("RACE CONTROL", "Flags, messages and session-wide events")
        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("RACE CONTROL MESSAGES", color = RacingRed, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                if (events.isEmpty()) {
                    Text("No race-control messages are available for this session.", color = TextMuted, fontSize = 11.sp)
                } else {
                    events.sortedBy { it.date }.forEach { event ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "${event.date.toString().replace('T', ' ').take(19)}  ·  ${event.flag.orEmpty()}",
                                color = Color(0xFFFFD166),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(event.message.orEmpty(), color = TextPrimary, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("TEAM RADIO", color = RacingRed, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                Text(
                    "Radio for the selected driver plays automatically when playback crosses its recorded timestamp.",
                    color = TextMuted,
                    fontSize = 9.sp
                )
                val visibleRadio = radioEvents.sortedBy { it.date }
                if (visibleRadio.isEmpty()) {
                    Text("No radio recordings are listed for this session.", color = TextMuted, fontSize = 11.sp)
                } else {
                    visibleRadio.forEach { radio ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("#${radio.driverNumber}", color = if (radio.driverNumber == selectedDriver?.number) Color(0xFF70DDBE) else TextPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Text(radio.date.toString().replace('T', ' ').take(19), color = TextMuted, fontSize = 9.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(onMenuClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(11.dp)).background(Color(0xFF090B0F)),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_t1_foreground),
                    contentDescription = "Telemetry1 app logo",
                    modifier = Modifier.size(44.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                Text(
                    "TELEMETRY",
                    color = TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.5.sp
                )
                Text(
                    "HISTORICAL F1 DATA",
                    color = TextMuted,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onMenuClick, shape = RoundedCornerShape(9.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                Text("☰", color = TextPrimary, fontSize = 17.sp)
            }
            Box(
                modifier = Modifier.clip(RoundedCornerShape(7.dp)).background(Color(0xFF27171C))
                    .padding(horizontal = 9.dp, vertical = 6.dp)
            ) {
                Text("BETA 0.1", color = Color(0xFFFF9298), fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun SectionHeading(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            title,
            color = RacingRed,
            fontSize = 10.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 1.4.sp
        )
        Text(subtitle, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun <T> ChoiceField(
    label: String,
    value: String,
    options: List<T>,
    optionLabel: (T) -> String,
    onSelected: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            label.uppercase(Locale.getDefault()),
            color = TextMuted,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.1.sp
        )
        Box {
            OutlinedButton(
                onClick = { if (options.isNotEmpty()) expanded = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 49.dp),
                shape = RoundedCornerShape(11.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = TextPrimary,
                    disabledContentColor = TextMuted
                ),
                enabled = options.isNotEmpty()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        value,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 12.sp
                    )
                    Text("⌄", color = RacingRed, fontSize = 18.sp)
                }
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier
                    .background(PanelRaised)
                    .heightIn(max = 360.dp)
            ) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                optionLabel(option),
                                color = TextPrimary,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        onClick = {
                            expanded = false
                            onSelected(option)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun LapOverview(
    driver: F1Driver?,
    meeting: Meeting?,
    session: F1Session?,
    lap: F1Lap,
    points: List<TelemetryPoint>
) {
    val peakSpeed = points.maxOfOrNull { it.speed } ?: 0.0
    val peakRpm = points.maxOfOrNull { it.rpm } ?: 0
    val highestGear = points.maxOfOrNull { it.gear } ?: 0

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "${driver?.fullName ?: "Driver"}  ·  ${driver?.teamName.orEmpty()}",
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "${meeting?.name.orEmpty()}  /  ${session?.name.orEmpty()}  /  LAP ${lap.number}",
                    color = TextMuted,
                    fontSize = 10.sp,
                    letterSpacing = 0.5.sp
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile("LAP TIME", formatLapTime(lap.durationSeconds), Modifier.weight(1f))
                StatTile("TOP SPEED", "${peakSpeed.roundToInt()} km/h", Modifier.weight(1f))
                StatTile("MAX RPM", compactNumber(peakRpm), Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(PanelRaised)
            .padding(horizontal = 10.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(label, color = TextMuted, fontSize = 8.sp, fontWeight = FontWeight.Bold)
        Text(
            value,
            color = TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MetricChart(
    points: List<TelemetryPoint>,
    metrics: Set<TelemetryMetric>,
    playheadPosition: Float,
    viewMode: GraphViewMode,
    calibration: BrakeCalibration,
    calibrating: Boolean
) {
    val windowSize = ((points.size * 0.22f).roundToInt()).coerceAtLeast(24).coerceAtMost(points.size)
    val windowStartIndex = if (viewMode == GraphViewMode.PLAYBACK && points.size > windowSize) {
        (playheadPosition.roundToInt() - windowSize / 2).coerceIn(0, points.size - windowSize)
    } else 0
    val windowEndExclusive = if (viewMode == GraphViewMode.PLAYBACK && points.size > windowSize) {
        windowStartIndex + windowSize
    } else points.size
    val series = remember(points, metrics, windowStartIndex, windowEndExclusive) {
        metrics.sortedBy { it.ordinal }.map { metric ->
            val stride = (((windowEndExclusive - windowStartIndex) + 599) / 600).coerceAtLeast(1)
            val indices = (windowStartIndex until windowEndExclusive step stride).toMutableList().apply {
                if (isNotEmpty() && last() != windowEndExclusive - 1) add(windowEndExclusive - 1)
            }
            val values = indices.map { index ->
                val point = points[index]
                when (metric) {
                    TelemetryMetric.SPEED -> point.speed
                    TelemetryMetric.THROTTLE -> point.throttle
                    TelemetryMetric.BRAKE_STATE -> if (point.brake) 1.0 else 0.0
                    TelemetryMetric.RESIDUAL_DECELERATION -> point.residualDecelerationG ?: 0.0
                    TelemetryMetric.BRAKING_UTILISATION -> point.brakingUtilisationPct ?: 0.0
                    TelemetryMetric.RPM -> point.rpm.toDouble()
                    TelemetryMetric.LONGITUDINAL_G -> point.accelerationX?.div(9.80665) ?: 0.0
                    TelemetryMetric.LATERAL_G -> point.accelerationY?.div(9.80665) ?: 0.0
                    TelemetryMetric.BRAKING_CONFIDENCE -> point.brakingConfidencePct ?: 0.0
                    TelemetryMetric.BRAKING_UNCERTAINTY -> point.brakingContributionUncertaintyG ?: 0.0
                }
            }
            val maximum = when (metric) {
                TelemetryMetric.BRAKE_STATE -> 1.0
                TelemetryMetric.BRAKING_UTILISATION,
                TelemetryMetric.BRAKING_CONFIDENCE -> 100.0
                else -> values.maxOrNull() ?: 1.0
            }
            val fixedZeroMinimum = metric in setOf(
                TelemetryMetric.BRAKE_STATE,
                TelemetryMetric.RESIDUAL_DECELERATION,
                TelemetryMetric.BRAKING_UTILISATION,
                TelemetryMetric.BRAKING_CONFIDENCE,
                TelemetryMetric.BRAKING_UNCERTAINTY
            )
            MetricSeries(
                metric,
                values,
                if (fixedZeroMinimum) 0.0 else values.minOrNull() ?: 0.0,
                maximum.takeIf { it > 0.0 } ?: 1.0
            )
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(if (viewMode == GraphViewMode.STILL) "CHANNEL OVERLAY · FULL LAP" else "CHANNEL OVERLAY · MOVING WINDOW", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text("${if (viewMode == GraphViewMode.STILL) points.size else windowEndExclusive - windowStartIndex} samples", color = TextMuted, fontSize = 10.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                series.forEach { item ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(item.metric.colour))
                        Text(item.metric.label, color = item.metric.colour, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Canvas(modifier = Modifier.fillMaxWidth().height(168.dp)) {
                val chartHeight = size.height
                val chartWidth = size.width
                for (line in 0..4) {
                    val y = chartHeight * line / 4f
                    drawLine(
                        color = GridLine,
                        start = androidx.compose.ui.geometry.Offset(0f, y),
                        end = androidx.compose.ui.geometry.Offset(chartWidth, y),
                        strokeWidth = 1.dp.toPx()
                    )
                }
                series.forEach { item ->
                    if (item.values.size > 1) {
                        val span = (item.maximum - item.minimum).takeIf { it > 0.0 } ?: 1.0
                        val path = Path()
                        item.values.forEachIndexed { index, value ->
                            val x = chartWidth * index / (item.values.size - 1).toFloat()
                            val normalized = ((value - item.minimum) / span).toFloat().coerceIn(0f, 1f)
                            val y = chartHeight - normalized * (chartHeight - 8.dp.toPx()) - 4.dp.toPx()
                            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(path, item.metric.colour, style = Stroke(width = 2.1.dp.toPx(), cap = StrokeCap.Round))
                    }
                }
                val cursor = playheadPosition.coerceIn(windowStartIndex.toFloat(), (windowEndExclusive - 1).toFloat())
                val cursorX = chartWidth * (cursor - windowStartIndex) /
                    (windowEndExclusive - windowStartIndex - 1).coerceAtLeast(1)
                drawLine(
                    color = Color.White.copy(alpha = 0.72f),
                    start = androidx.compose.ui.geometry.Offset(cursorX, 0f),
                    end = androidx.compose.ui.geometry.Offset(cursorX, chartHeight),
                    strokeWidth = 1.dp.toPx()
                )
            }
            Text(
                when {
                    calibrating -> "MULTI-SIGNAL MODEL · CALIBRATING SESSION SAMPLES…"
                    calibration.isCalibrated -> "MULTI-SIGNAL MODEL · ${calibration.contributingLapCount} laps · ${calibration.coastSampleCount} lift-off samples"
                    else -> "MULTI-SIGNAL MODEL · FALLBACK BASELINE · insufficient lift-off samples for calibration"
                },
                color = if (calibration.isCalibrated) Color(0xFFFFD166) else TextMuted,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                "The lift-off baseline adapts to speed, RPM, gear and DRS. Longitudinal G is speed-derived and smoothed by the archive; lateral G is path-curvature-derived and adjusts the combined-grip envelope. Residual G can still include MGU-K harvesting and model error, so utilisation is NOT measured pedal position.",
                color = TextMuted,
                fontSize = 9.sp
            )
        }
    }
}


@Composable
private fun GraphViewModeControls(mode: GraphViewMode, onChange: (GraphViewMode) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(
            selected = mode == GraphViewMode.STILL,
            onClick = { onChange(GraphViewMode.STILL) },
            label = { Text("STILL · FULL VIEW", fontSize = 9.sp) }
        )
        FilterChip(
            selected = mode == GraphViewMode.PLAYBACK,
            onClick = { onChange(GraphViewMode.PLAYBACK) },
            label = { Text("PLAYBACK · ZOOMED", fontSize = 9.sp) }
        )
    }
}

private fun metricValue(point: TelemetryPoint, metric: TelemetryMetric): Double = when (metric) {
    TelemetryMetric.SPEED -> point.speed
    TelemetryMetric.THROTTLE -> point.throttle
    TelemetryMetric.BRAKE_STATE -> if (point.brake) 1.0 else 0.0
    TelemetryMetric.RPM -> point.rpm.toDouble()
    TelemetryMetric.RESIDUAL_DECELERATION -> point.residualDecelerationG ?: 0.0
    TelemetryMetric.BRAKING_UTILISATION -> point.brakingUtilisationPct ?: 0.0
    TelemetryMetric.LONGITUDINAL_G -> point.accelerationX?.div(9.80665) ?: 0.0
    TelemetryMetric.LATERAL_G -> point.accelerationY?.div(9.80665) ?: 0.0
    TelemetryMetric.BRAKING_CONFIDENCE -> point.brakingConfidencePct ?: 0.0
    TelemetryMetric.BRAKING_UNCERTAINTY -> point.brakingContributionUncertaintyG ?: 0.0
}

@Composable
private fun DriverComparisonChart(
    first: GridDriverTelemetry?,
    second: GridDriverTelemetry?,
    metric: TelemetryMetric,
    playheadRelativeDistance: Double,
    viewMode: GraphViewMode
) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("TWO-DRIVER COMPARISON · ${metric.label.uppercase()}", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            if (first == null || second == null) {
                Text("Select at least two drivers in the circuit selector. The followed driver is compared with the next selected driver.", color = TextMuted, fontSize = 10.sp)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf(first, second).forEach { entry ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.size(7.dp).clip(RoundedCornerShape(4.dp)).background(driverDotColor(entry.driver)))
                            Text(entry.driver.acronym, color = driverDotColor(entry.driver), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                val firstValues = first.points.mapNotNull { point -> point.relativeDistance?.let { it to metricValue(point, metric) } }
                val secondValues = second.points.mapNotNull { point -> point.relativeDistance?.let { it to metricValue(point, metric) } }
                val allValues = firstValues + secondValues
                val minValue = allValues.minOfOrNull { it.second } ?: 0.0
                val maxValue = allValues.maxOfOrNull { it.second } ?: 1.0
                val valueSpan = (maxValue - minValue).takeIf { it > 0.0 } ?: 1.0
                val windowHalf = 0.12
                val xMin = if (viewMode == GraphViewMode.STILL) 0.0 else (playheadRelativeDistance - windowHalf).coerceIn(0.0, 1.0 - windowHalf * 2)
                val xMax = if (viewMode == GraphViewMode.STILL) 1.0 else xMin + windowHalf * 2
                Canvas(Modifier.fillMaxWidth().height(164.dp)) {
                    for (line in 0..4) {
                        val y = size.height * line / 4f
                        drawLine(GridLine, androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), 1.dp.toPx())
                    }
                    listOf(first to firstValues, second to secondValues).forEach { (entry, values) ->
                        val visible = values.filter { it.first in xMin..xMax }
                        if (visible.size > 1) {
                            val path = Path()
                            visible.forEachIndexed { index, pair ->
                                val x = ((pair.first - xMin) / (xMax - xMin)).toFloat() * size.width
                                val y = size.height - ((pair.second - minValue) / valueSpan).toFloat().coerceIn(0f, 1f) * (size.height - 8.dp.toPx()) - 4.dp.toPx()
                                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                            }
                            drawPath(path, driverDotColor(entry.driver), style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round))
                        }
                    }
                    if (viewMode == GraphViewMode.PLAYBACK) {
                        val cursorX = ((playheadRelativeDistance - xMin) / (xMax - xMin)).toFloat().coerceIn(0f, 1f) * size.width
                        drawLine(Color.White.copy(alpha = 0.75f), androidx.compose.ui.geometry.Offset(cursorX, 0f), androidx.compose.ui.geometry.Offset(cursorX, size.height), 1.dp.toPx())
                    }
                }
                Text(if (viewMode == GraphViewMode.STILL) "Full lap · aligned by track distance" else "Moving close-up · aligned to the current track position", color = TextMuted, fontSize = 9.sp)
            }
        }
    }
}

@Composable
private fun AllDriverPositionChart(
    drivers: List<DriverPositionSeries>,
    playheadTimeMillis: Long?,
    viewMode: GraphViewMode
) {
    val dated = drivers.map { entry -> entry to entry.points }
        .filter { it.second.isNotEmpty() }
    val minTime = dated.flatMap { it.second }.minOfOrNull { it.timestampMillis }
    val maxTime = dated.flatMap { it.second }.maxOfOrNull { it.timestampMillis }
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("ALL-DRIVER TRACK POSITIONS", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            if (dated.isEmpty() || minTime == null || maxTime == null || maxTime <= minTime) {
                Text("Position samples are not available for this session window.", color = TextMuted, fontSize = 10.sp)
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    dated.forEach { (entry, _) ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(driverDotColor(entry.driver)))
                            Text(entry.driver.acronym, color = driverDotColor(entry.driver), fontSize = 8.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                val totalSpan = (maxTime - minTime).toDouble()
                // Lap classifications are sparse (usually one point per completed lap),
                // so keep enough time to show several adjacent position changes while
                // still behaving as a close-up against a full practice/qualifying session.
                val windowSpan = minOf(totalSpan, 180_000.0)
                val xMin = if (viewMode == GraphViewMode.STILL) minTime.toDouble()
                    else ((playheadTimeMillis ?: minTime).toDouble() - windowSpan / 2).coerceIn(minTime.toDouble(), maxTime.toDouble() - windowSpan)
                val xMax = if (viewMode == GraphViewMode.STILL) maxTime.toDouble() else xMin + windowSpan
                val maxPosition = dated.flatMap { it.second }.maxOfOrNull { it.position }?.coerceAtLeast(2) ?: 20
                Canvas(Modifier.fillMaxWidth().height(190.dp)) {
                    for (line in 0..4) {
                        val y = size.height * line / 4f
                        drawLine(GridLine, androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), 1.dp.toPx())
                    }
                    dated.forEach { (entry, samples) ->
                        val visible = samples.filter { it.timestampMillis.toDouble() in xMin..xMax }
                        if (visible.size > 1) {
                            val path = Path()
                            var previousY: Float? = null
                            visible.forEach { point ->
                                val x = ((point.timestampMillis.toDouble() - xMin) / (xMax - xMin).coerceAtLeast(1.0)).toFloat() * size.width
                                val y = ((point.position - 1).toFloat() / (maxPosition - 1).toFloat()).coerceIn(0f, 1f) * (size.height - 8.dp.toPx()) + 4.dp.toPx()
                                val priorY = previousY
                                if (priorY == null) path.moveTo(x, y) else {
                                    path.lineTo(x, priorY)
                                    path.lineTo(x, y)
                                }
                                previousY = y
                            }
                            drawPath(path, driverDotColor(entry.driver), style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round))
                        }
                    }
                    if (viewMode == GraphViewMode.PLAYBACK && playheadTimeMillis != null) {
                        val cursorX = ((playheadTimeMillis.toDouble() - xMin) / (xMax - xMin).coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f) * size.width
                        drawLine(Color.White.copy(alpha = 0.75f), androidx.compose.ui.geometry.Offset(cursorX, 0f), androidx.compose.ui.geometry.Offset(cursorX, size.height), 1.dp.toPx())
                    }
                }
                Text(if (viewMode == GraphViewMode.STILL) "Full session timeline · P1 at the top; archived lap classifications" else "Moving session-time window · follows the selected telemetry playhead", color = TextMuted, fontSize = 9.sp)
            }
        }
    }
}

@Composable
private fun PlaybackPanel(
    points: List<TelemetryPoint>,
    position: Float,
    playing: Boolean,
    speed: Float,
    autoplayNextLap: Boolean,
    onAutoplayChange: (Boolean) -> Unit,
    onIndexChange: (Float) -> Unit,
    onScrubStart: () -> Unit,
    onScrubFinished: (Boolean) -> Unit,
    onPlayPause: () -> Unit,
    onRestart: () -> Unit,
    onSpeedChange: (Float) -> Unit
) {
    val index = position.roundToInt().coerceIn(0, points.lastIndex)
    var isScrubbing by remember { mutableStateOf(false) }
    var wasPlayingBeforeScrub by remember { mutableStateOf(false) }
    val current = points.getOrNull(index) ?: return
    val elapsed = (current.date.toEpochMilli() - points.first().date.toEpochMilli()).coerceAtLeast(0L) / 1000.0
    val total = (points.last().date.toEpochMilli() - points.first().date.toEpochMilli()).coerceAtLeast(0L) / 1000.0
    val speedOptions = listOf(0.5f, 1.0f, 2.0f, 4.0f)
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("LAP PLAYBACK", color = RacingRed, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.4.sp)
                    Text("Smooth, synchronised timeline", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
                Text("${index + 1} / ${points.size}", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            Slider(
                value = position.coerceIn(0f, points.lastIndex.toFloat()),
                onValueChange = { newPosition ->
                    if (!isScrubbing) {
                        isScrubbing = true
                        wasPlayingBeforeScrub = playing
                        onScrubStart()
                    }
                    onIndexChange(newPosition)
                },
                onValueChangeFinished = {
                    if (isScrubbing) {
                        isScrubbing = false
                        val resumePlayback = wasPlayingBeforeScrub
                        wasPlayingBeforeScrub = false
                        onScrubFinished(resumePlayback)
                    }
                },
                valueRange = 0f..points.lastIndex.toFloat(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(String.format(Locale.US, "%.2f s", elapsed), color = TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(String.format(Locale.US, "%.2f s", total), color = TextMuted, fontSize = 11.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onRestart, modifier = Modifier.weight(0.8f), shape = RoundedCornerShape(10.dp)) { Text("↺", fontSize = 18.sp) }
                androidx.compose.material3.Button(onClick = onPlayPause, modifier = Modifier.weight(1.5f), colors = ButtonDefaults.buttonColors(containerColor = RacingRed, contentColor = Color.White), shape = RoundedCornerShape(10.dp)) {
                    Text(if (playing) "PAUSE" else "PLAY", fontWeight = FontWeight.Bold)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("SPEED", color = TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                speedOptions.forEach { option ->
                    FilterChip(selected = speed == option, onClick = { onSpeedChange(option) }, label = { Text("${option}x", fontSize = 10.sp) }, colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF4A2027), selectedLabelColor = Color.White, labelColor = TextMuted))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("AUTOPLAY NEXT LAP", color = TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text("Continue through the driver's next completed lap", color = TextMuted, fontSize = 9.sp)
                }
                androidx.compose.material3.Switch(checked = autoplayNextLap, onCheckedChange = onAutoplayChange)
            }
        }
    }
}

@Composable
private fun CircuitMapPanel(
    info: CircuitInfo?,
    points: List<TelemetryPoint>,
    position: Float,
    selectedDriver: F1Driver?,
    gridDrivers: List<GridDriverTelemetry>,
    gridLoading: Boolean,
    showGrid: Boolean,
    onShowGridChange: (Boolean) -> Unit,
    gridSelection: Set<Int>?,
    onGridSelectionChange: (Set<Int>?) -> Unit,
    followCloseUp: Boolean,
    onFollowChange: (Boolean) -> Unit,
    dotMode: CircuitDotMode,
    onDotModeChange: (CircuitDotMode) -> Unit,
    followDriverNumber: Int,
    onFollowDriverChange: (Int) -> Unit,
    showSessionModes: Boolean
) {
    val valid = remember(points, info) {
        val located = points.filter { it.x != null && it.y != null }
        if (located.all { it.relativeDistance != null }) located.sortedBy { it.relativeDistance } else located
    }
    if (info == null || valid.size < 2) return
    val xs = remember(valid, info) { valid.mapNotNull { it.x } + info.corners.map { it.x } }
    val ys = remember(valid, info) { valid.mapNotNull { it.y } + info.corners.map { it.y } }
    val minX = xs.minOrNull() ?: return
    val maxX = xs.maxOrNull() ?: return
    val minY = ys.minOrNull() ?: return
    val maxY = ys.maxOrNull() ?: return
    val spanX = (maxX - minX).takeIf { it > 0.0 } ?: 1.0
    val spanY = (maxY - minY).takeIf { it > 0.0 } ?: 1.0

    val bounded = position.coerceIn(0f, points.lastIndex.toFloat())
    val lower = bounded.toInt()
    val upper = (lower + 1).coerceAtMost(points.lastIndex)
    val fraction = bounded - lower
    val a = points[lower]
    val b = points[upper]
    val selectedRelativeDistance = if (a.relativeDistance != null && b.relativeDistance != null) {
        a.relativeDistance + (b.relativeDistance - a.relativeDistance) * fraction
    } else a.relativeDistance ?: b.relativeDistance
    val targetTimeMillis = a.date.toEpochMilli() +
        ((b.date.toEpochMilli() - a.date.toEpochMilli()) * fraction).toLong()
    val followEntry = gridDrivers.firstOrNull { it.driver.number == followDriverNumber }
    val focusPosition = when (dotMode) {
        CircuitDotMode.LIVE -> positionAtTimestamp(followEntry?.points ?: points, targetTimeMillis)
        CircuitDotMode.COMPARISON -> selectedRelativeDistance?.let { distance ->
            positionAtRelativeDistance(followEntry?.points ?: points, distance)
        }
    }
    val currentX = focusPosition?.first ?: (if (a.x != null && b.x != null) a.x + (b.x - a.x) * fraction else a.x ?: b.x)
    val currentY = focusPosition?.second ?: (if (a.y != null && b.y != null) a.y + (b.y - a.y) * fraction else a.y ?: b.y)
    val nearest = if (currentX != null && currentY != null) info.corners.minByOrNull { corner ->
        val dx = (corner.x - currentX) / spanX
        val dy = (corner.y - currentY) / spanY
        dx * dx + dy * dy
    } else null
    val gridDots = remember(gridDrivers, targetTimeMillis, gridSelection, dotMode, selectedRelativeDistance) {
        gridDrivers.filter { gridSelection == null || it.driver.number in gridSelection }.mapNotNull { entry ->
            val positionForDot = when (dotMode) {
                CircuitDotMode.LIVE -> positionAtTimestamp(entry.points, targetTimeMillis)
                CircuitDotMode.COMPARISON -> selectedRelativeDistance?.let { positionAtRelativeDistance(entry.points, it) }
            } ?: return@mapNotNull null
            MapDot(entry.driver, positionForDot.first, positionForDot.second)
        }
    }

    val pulse = rememberInfiniteTransition(label = "car-marker-pulse")
    val pulseScale by pulse.animateFloat(
        initialValue = 0.9f,
        targetValue = 1.28f,
        animationSpec = infiniteRepeatable(animation = tween(durationMillis = 2200), repeatMode = RepeatMode.Restart),
        label = "car-marker-scale"
    )
    val pulseAlpha by pulse.animateFloat(
        initialValue = 0.48f,
        targetValue = 0.06f,
        animationSpec = infiniteRepeatable(animation = tween(durationMillis = 2200), repeatMode = RepeatMode.Restart),
        label = "car-marker-alpha"
    )
    val elapsed = (a.date.toEpochMilli() +
        ((b.date.toEpochMilli() - a.date.toEpochMilli()) * fraction).toLong() -
        points.first().date.toEpochMilli()).coerceAtLeast(0L) / 1000.0

    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("CIRCUIT POSITION", color = RacingRed, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.3.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(nearest?.let { "Near turn ${it.number}" } ?: "Circuit position", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text("LAP ${String.format(Locale.US, "%.1f", elapsed)}s", color = TextMuted, fontSize = 10.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                FilterChip(
                    selected = showGrid,
                    onClick = { onShowGridChange(!showGrid) },
                    label = { Text(if (showGrid) "DOTS ON" else "DOTS OFF", fontSize = 9.sp) },
                    colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF263D52), selectedLabelColor = Color.White, labelColor = TextMuted)
                )
                FilterChip(
                    selected = followCloseUp,
                    onClick = { onFollowChange(!followCloseUp) },
                    label = { Text(if (followCloseUp) "FOLLOW ZOOM" else "FULL CIRCUIT", fontSize = 9.sp) },
                    colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF263D52), selectedLabelColor = Color.White, labelColor = TextMuted)
                )
                if (showSessionModes) {
                    FilterChip(
                        selected = dotMode == CircuitDotMode.COMPARISON,
                        onClick = { onDotModeChange(CircuitDotMode.COMPARISON) },
                        label = { Text("COMPARISON", fontSize = 8.sp) }
                    )
                    FilterChip(
                        selected = dotMode == CircuitDotMode.LIVE,
                        onClick = { onDotModeChange(CircuitDotMode.LIVE) },
                        label = { Text("LIVE", fontSize = 8.sp) }
                    )
                }
                if (gridLoading) {
                    Text("LOADING…", color = TextMuted, fontSize = 8.sp, modifier = Modifier.align(Alignment.CenterVertically))
                } else if (showGrid) {
                    Text("${gridDots.size} cars", color = TextMuted, fontSize = 9.sp, modifier = Modifier.align(Alignment.CenterVertically))
                }
            }
            if ((showGrid || showSessionModes) && gridDrivers.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    gridDrivers.forEach { entry ->
                        val selected = gridSelection == null || entry.driver.number in gridSelection.orEmpty()
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val current = gridSelection ?: gridDrivers.map { it.driver.number }.toSet()
                                    val next = if (entry.driver.number in current) current - entry.driver.number else current + entry.driver.number
                                    onGridSelectionChange(if (next.size == gridDrivers.size) null else next)
                                },
                                label = { Text(entry.driver.acronym, fontSize = 8.sp) },
                                colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = driverDotColor(entry.driver).copy(alpha = 0.24f),
                                    selectedLabelColor = driverDotColor(entry.driver),
                                    labelColor = TextMuted
                                )
                            )
                            Text(
                                if (entry.driver.number == followDriverNumber) "FOLLOWING" else "FOLLOW",
                                color = if (entry.driver.number == followDriverNumber) driverDotColor(entry.driver) else TextMuted,
                                fontSize = 7.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.clickable { onFollowDriverChange(entry.driver.number) }.padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
            Canvas(Modifier.fillMaxWidth().height(if (followCloseUp) 220.dp else 190.dp)) {
                val pad = 20.dp.toPx()
                fun basePx(x: Double) = pad + ((x - minX) / spanX).toFloat() * (size.width - 2 * pad)
                fun basePy(y: Double) = size.height - pad - ((y - minY) / spanY).toFloat() * (size.height - 2 * pad)
                val focusX = currentX?.let(::basePx) ?: size.width / 2f
                val focusY = currentY?.let(::basePy) ?: size.height / 2f
                val zoom = if (followCloseUp) 2.35f else 1f
                fun px(x: Double) = if (followCloseUp) size.width / 2f + (basePx(x) - focusX) * zoom else basePx(x)
                fun py(y: Double) = if (followCloseUp) size.height / 2f + (basePy(y) - focusY) * zoom else basePy(y)

                val path = Path()
                valid.forEachIndexed { index, point ->
                    val x = px(point.x!!)
                    val y = py(point.y!!)
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                // The circuit is a closed loop; joining the final sample back to
                // the first prevents a visible break at the start/finish straight.
                path.close()
                drawPath(path, Color(0xFF657386), style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round))

                if (!followCloseUp) {
                    info.corners.forEach { corner ->
                        drawCircle(Color(0xFFB9C2CF), 3.dp.toPx(), androidx.compose.ui.geometry.Offset(px(corner.x), py(corner.y)))
                    }
                }

                if (showGrid || showSessionModes) {
                    gridDots.forEach { dot ->
                        val center = androidx.compose.ui.geometry.Offset(px(dot.x), py(dot.y))
                        drawCircle(driverDotColor(dot.driver), 4.2.dp.toPx(), center)
                        drawCircle(tCamDotColor(dot.driver.tCamColour), 1.9.dp.toPx(), center)
                    }
                }

                if (currentX != null && currentY != null) {
                    val followedDriver = followEntry?.driver ?: selectedDriver
                    val center = androidx.compose.ui.geometry.Offset(px(currentX), py(currentY))
                    val radius = 5.6.dp.toPx()
                    drawCircle(
                        (followedDriver?.let(::driverDotColor) ?: teamDotColor("E53935")).copy(alpha = pulseAlpha),
                        radius * pulseScale,
                        center,
                        style = Stroke(width = 1.5.dp.toPx())
                    )
                    drawCircle(followedDriver?.let(::driverDotColor) ?: teamDotColor("E53935"), radius, center)
                    drawCircle(tCamDotColor(followedDriver?.tCamColour ?: "FFFFFF"), 2.5.dp.toPx(), center)
                }
            }
            Text(
                if (showGrid || showSessionModes) {
                    if (dotMode == CircuitDotMode.LIVE) "LIVE: dots use each driver's recorded position at the same session timestamp."
                    else "COMPARISON: dots align by lap distance. Tap FOLLOW beneath a driver to move the map focus independently."
                } else "Selected car marker follows the telemetry position.",
                color = TextMuted,
                fontSize = 8.sp
            )
        }
    }
}

@Composable
private fun BottomTelemetryDock(
    points: List<TelemetryPoint>,
    position: Float,
    driver: F1Driver?,
    lap: F1Lap?,
    sessionMaxSpeed: Double,
    benchmarks: SectorBenchmarks,
    raceControlEvents: List<RaceControlEvent>,
    isRaceSession: Boolean,
    elapsedSeconds: Double,
    modifier: Modifier = Modifier
) {
    if (points.isEmpty()) return
    val bounded = position.coerceIn(0f, points.lastIndex.toFloat())
    val lower = bounded.toInt()
    val upper = (lower + 1).coerceAtMost(points.lastIndex)
    val fraction = bounded - lower
    val a = points[lower]
    val b = points[upper]
    val speed = a.speed + (b.speed - a.speed) * fraction
    val throttle = a.throttle + (b.throttle - a.throttle) * fraction
    val rpm = (a.rpm + (b.rpm - a.rpm) * fraction).roundToInt()
    val gear = if (fraction < 0.5f) a.gear else b.gear
    val residualDeceleration = if (fraction < 0.5f) a.residualDecelerationG ?: 0.0 else b.residualDecelerationG ?: 0.0
    val brakeA = a.brakingUtilisationPct
    val brakeB = b.brakingUtilisationPct
    val brakingUtilisation = when {
        brakeA != null && brakeB != null -> brakeA + (brakeB - brakeA) * fraction
        brakeA != null -> brakeA
        brakeB != null -> brakeB
        else -> 0.0
    }
    val hasBrakeEstimate = a.residualDecelerationG != null || b.residualDecelerationG != null
    val brakeUtilisationAvailable = a.brakingUtilisationPct != null || b.brakingUtilisationPct != null
    val brakeUtilisationFraction = (brakingUtilisation / 100.0).toFloat().coerceIn(0f, 1f)
    val brakingConfidence = if (fraction < 0.5f) a.brakingConfidencePct else b.brakingConfidencePct
    val drs = if (fraction < 0.5f) a.drs else b.drs
    val drsActive = drs in listOf(10, 12, 14)
    val sectorValues = listOf(lap?.sector1, lap?.sector2, lap?.sector3)
    val personalBest = benchmarks.personalBest
    val sessionBest = benchmarks.sessionBest
    val sector1 = lap?.sector1 ?: 0.0
    val sector2 = lap?.sector2 ?: 0.0
    val sector3 = lap?.sector3 ?: 0.0
    val activeSector = when {
        elapsedSeconds < sector1 -> 0
        elapsedSeconds < sector1 + sector2 -> 1
        else -> 2
    }
    val sectorEnd = listOf(sector1, sector1 + sector2, sector1 + sector2 + sector3)
    val sectorStart = listOf(0.0, sector1, sector1 + sector2)
    val sectorLabel = (0..2).map { index ->
        val value = sectorValues[index]
        when {
            value != null && elapsedSeconds >= sectorEnd[index] -> String.format(Locale.US, "%.3f", value)
            index == activeSector -> String.format(Locale.US, "%.3f", (elapsedSeconds - sectorStart[index]).coerceAtLeast(0.0))
            else -> "—"
        }
    }
    val playbackInstant = a.date.plusMillis(
        ((b.date.toEpochMilli() - a.date.toEpochMilli()) * fraction).toLong()
    )
    val activeFlag = activeRaceControlFlag(
        events = raceControlEvents,
        playbackTime = playbackInstant,
        driverNumber = driver?.number ?: -1,
        currentSector = activeSector + 1,
        defaultGreen = isRaceSession
    )
    val sectorColour = (0..2).map { index ->
        val value = sectorValues[index]
        when {
            value == null || elapsedSeconds < sectorEnd[index] -> if (index == activeSector) Color.White else TextMuted
            sessionBest[index] != null && value <= sessionBest[index]!! + 0.001 -> Color(0xFFB66CFF)
            personalBest[index] != null && value <= personalBest[index]!! + 0.001 -> Color(0xFF45D483)
            else -> Color(0xFFFFD34E)
        }
    }

    Card(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF10151D)),
        shape = RoundedCornerShape(13.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 12.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            TimingTelemetryGauge(
                speed = speed,
                sessionMaximumSpeed = sessionMaxSpeed,
                brakingUtilisation = brakingUtilisation,
                brakeAvailable = brakeUtilisationAvailable
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp), modifier = Modifier.weight(1.15f)) {
                    Text(driver?.acronym ?: "DRIVER", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp)
                    Text("LAP ${lap?.number ?: "—"}  ·  ${driver?.teamName.orEmpty()}", color = TextMuted, fontSize = 8.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                RaceFlagBadge(
                    flag = activeFlag?.flag,
                    vscEnding = activeFlag?.flag.equals("VSC", ignoreCase = true) &&
                        activeFlag?.message?.contains("ENDING", ignoreCase = true) == true
                )
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp), modifier = Modifier.weight(0.8f)) {
                    Text("${speed.roundToInt()}", color = Color(0xFFFF5A60), fontSize = 27.sp, fontWeight = FontWeight.Black)
                    Text("KM/H", color = TextMuted, fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp), modifier = Modifier.weight(0.65f)) {
                    Text(if (gear > 0) "$gear" else "N", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Black)
                    Text("GEAR", color = TextMuted, fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp), modifier = Modifier.weight(0.9f)) {
                    Text(compactNumber(rpm), color = Color(0xFF78B4FF), fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                    Text("RPM", color = TextMuted, fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("THROTTLE", color = Color(0xFF70DDBE), fontSize = 9.sp, fontWeight = FontWeight.ExtraBold)
                        Text("${throttle.roundToInt()}%", color = Color(0xFF70DDBE), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp)).background(PanelRaised)) {
                        Box(modifier = Modifier.fillMaxWidth((throttle / 100.0).toFloat().coerceIn(0f, 1f)).height(5.dp).background(Color(0xFF42C98F)))
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("BRAKE", color = Color(0xFFFF5961), fontSize = 9.sp, fontWeight = FontWeight.ExtraBold)
                        Text(
                            if (brakeUtilisationAvailable) String.format(Locale.US, "%.0f%%", brakingUtilisation) else "—",
                            color = Color(0xFFFF5961),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Box(modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp)).background(PanelRaised)) {
                        Box(modifier = Modifier.fillMaxWidth(if (brakeUtilisationAvailable) brakeUtilisationFraction else 0f).height(5.dp).background(Color(0xFFFF454D)))
                    }
                }
                if (hasBrakeEstimate) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("RESIDUAL DECEL", color = Color(0xFFFFB06F), fontSize = 8.sp, fontWeight = FontWeight.Bold)
                        Text(
                            String.format(Locale.US, "%.2f G  ·  UTIL. %.0f%%", residualDeceleration, brakingUtilisation),
                            color = Color(0xFFFFB06F),
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                if (brakingConfidence != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("ESTIMATE CONFIDENCE", color = TextMuted, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                        Text(
                            String.format(Locale.US, "%.0f%%", brakingConfidence),
                            color = TextMuted,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Text(if (drsActive) "DRS ACTIVE" else "DRS —", color = if (drsActive) Color(0xFF70DDBE) else TextMuted, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp)).background(PanelRaised).padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("S1  ${sectorLabel[0]}", color = sectorColour[0], fontSize = 9.sp, fontWeight = FontWeight.Bold)
                Text("S2  ${sectorLabel[1]}", color = sectorColour[1], fontSize = 9.sp, fontWeight = FontWeight.Bold)
                Text("S3  ${sectorLabel[2]}", color = sectorColour[2], fontSize = 9.sp, fontWeight = FontWeight.Bold)
                Text(lap?.let { formatLapTime(it.durationSeconds) } ?: "—", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Black)
            }
            }
        }
    }
}

@Composable
private fun TimingTelemetryGauge(
    speed: Double,
    sessionMaximumSpeed: Double,
    brakingUtilisation: Double,
    brakeAvailable: Boolean
) {
    val speedProgress = if (sessionMaximumSpeed > 0.0) {
        (speed / sessionMaximumSpeed).toFloat().coerceIn(0f, 1f)
    } else 0f
    val brakeProgress = if (brakeAvailable) (brakingUtilisation / 100.0).toFloat().coerceIn(0f, 1f) else 0f
    Box(
        modifier = Modifier.size(174.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val outerInset = 8.dp.toPx()
            val outerSize = androidx.compose.ui.geometry.Size(size.width - outerInset * 2f, size.height - outerInset * 2f)
            drawArc(
                color = Color(0xFF26352F), startAngle = 135f, sweepAngle = 270f,
                useCenter = false,
                topLeft = androidx.compose.ui.geometry.Offset(outerInset, outerInset),
                size = outerSize,
                style = Stroke(width = 11.dp.toPx(), cap = StrokeCap.Round)
            )
            drawArc(
                color = Color(0xFF35D98A), startAngle = 135f, sweepAngle = 270f * speedProgress,
                useCenter = false,
                topLeft = androidx.compose.ui.geometry.Offset(outerInset, outerInset),
                size = outerSize,
                style = Stroke(width = 11.dp.toPx(), cap = StrokeCap.Round)
            )
            val innerInset = 37.dp.toPx()
            val innerSize = androidx.compose.ui.geometry.Size(size.width - innerInset * 2f, size.height - innerInset * 2f)
            drawArc(
                color = Color(0xFF45272B), startAngle = 135f, sweepAngle = 270f,
                useCenter = false,
                topLeft = androidx.compose.ui.geometry.Offset(innerInset, innerInset),
                size = innerSize,
                style = Stroke(width = 8.dp.toPx(), cap = StrokeCap.Round)
            )
            if (brakeAvailable) {
                drawArc(
                    color = Color(0xFFFF454D), startAngle = 135f, sweepAngle = 270f * brakeProgress,
                    useCenter = false,
                    topLeft = androidx.compose.ui.geometry.Offset(innerInset, innerInset),
                    size = innerSize,
                    style = Stroke(width = 8.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(speed.roundToInt().toString(), color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black)
            Text("KM/H", color = TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            Spacer(Modifier.height(7.dp))
            Text(
                if (brakeAvailable) String.format(Locale.US, "BRAKE %.0f%%", brakingUtilisation) else "BRAKE —",
                color = Color(0xFFFF656C), fontSize = 9.sp, fontWeight = FontWeight.ExtraBold
            )
        }
    }
}

@Composable
private fun RedBullRaceControlLeds(flag: String?, modifier: Modifier = Modifier) {
    val normalized = flag?.uppercase()?.trim()
    val supported = normalized in setOf("RED", "YELLOW", "DOUBLE YELLOW", "BLUE", "SC", "VSC")
    if (!supported) return

    val pulseTransition = rememberInfiniteTransition(label = "wheel-race-flag-pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.58f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_600),
            repeatMode = RepeatMode.Reverse
        ),
        label = "wheel-race-flag-alpha"
    )
    val isYellowWarning = normalized in setOf("YELLOW", "DOUBLE YELLOW")
    val ledColour = when (normalized) {
        "RED" -> Color(0xFFD92D20)
        "BLUE" -> Color(0xFF2563EB)
        else -> Color(0xFFFACC15)
    }

    // Coordinates are measured against the 1914 × 842 steering-wheel artwork.
    // Three physical indicator apertures sit vertically on each side of the LCD.
    Canvas(modifier = modifier.graphicsLayer {
        alpha = if (isYellowWarning) pulseAlpha else 1f
    }) {
        val radius = size.height * 0.0085f
        val xPositions = listOf(704f / 1914f, 1209f / 1914f)
        val yPositions = listOf(117f / 842f, 145f / 842f, 173f / 842f)
        xPositions.forEachIndexed { side, x ->
            yPositions.forEachIndexed { row, y ->
                val colour = if (normalized == "DOUBLE YELLOW") {
                    if ((side + row) % 2 == 0) Color(0xFFFFD84D) else Color(0xFFE8B923)
                } else ledColour
                val center = androidx.compose.ui.geometry.Offset(size.width * x, size.height * y)
                drawCircle(Color(0xFF17191D), radius * 1.42f, center)
                drawCircle(colour, radius, center)
                drawCircle(Color.White.copy(alpha = 0.16f), radius * 0.28f,
                    androidx.compose.ui.geometry.Offset(center.x - radius * 0.25f, center.y - radius * 0.25f))
            }
        }
    }
}

@Composable
private fun RaceFlagBadge(flag: String?, vscEnding: Boolean = false) {
    val normalized = flag?.uppercase()?.trim()
    if (normalized !in setOf("RED", "YELLOW", "DOUBLE YELLOW", "GREEN", "CHEQUERED", "CHECKERED", "BLACK AND WHITE", "BLUE", "SC", "VSC")) return

    val pulseTransition = rememberInfiniteTransition(label = "yellow-flag-pulse")
    val yellowPulseAlpha by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.58f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_600),
            repeatMode = RepeatMode.Reverse
        ),
        label = "yellow-flag-alpha"
    )
    val isSafetyCar = normalized == "SC" || normalized == "VSC"
    val shouldPulse = normalized == "YELLOW" || normalized == "DOUBLE YELLOW"
    Box(
        modifier = Modifier
            .size(width = if (isSafetyCar) 36.dp else 27.dp, height = 22.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(Color(0xFF202631))
            .then(if (shouldPulse) Modifier.graphicsLayer { alpha = yellowPulseAlpha } else Modifier),
        contentAlignment = Alignment.Center
    ) {
        when (normalized) {
            "RED" -> Box(Modifier.fillMaxSize().background(Color(0xFFD92D20)))
            "YELLOW" -> Box(Modifier.fillMaxSize().background(Color(0xFFFACC15)))
            "SC", "VSC" -> Box(
                Modifier.fillMaxSize().background(Color(0xFFFACC15)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(normalized, color = Color(0xFF302600), fontSize = 8.sp, fontWeight = FontWeight.Black)
                    if (normalized == "VSC" && vscEnding) {
                        Text(
                            "ENDING",
                            color = Color(0xFF302600),
                            fontSize = 7.sp,
                            lineHeight = 7.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }
            "DOUBLE YELLOW" -> Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxSize().background(Color(0xFFFFD84D)))
                Box(Modifier.weight(1f).fillMaxSize().background(Color(0xFFE8B923)))
            }
            "GREEN" -> Box(Modifier.fillMaxSize().background(Color(0xFF16A34A)))
            "BLUE" -> Box(Modifier.fillMaxSize().background(Color(0xFF2563EB)))
            "BLACK AND WHITE" -> Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth().background(Color.White))
                Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF111827)))
            }
            "CHEQUERED", "CHECKERED" -> Canvas(Modifier.fillMaxSize()) {
                val cell = size.width / 4f
                for (row in 0 until 4) {
                    for (column in 0 until 4) {
                        drawRect(
                            color = if ((row + column) % 2 == 0) Color.White else Color(0xFF111827),
                            topLeft = androidx.compose.ui.geometry.Offset(column * cell, row * cell),
                            size = androidx.compose.ui.geometry.Size(cell, cell)
                        )
                    }
                }
            }
        }
    }
}
private fun positionAtRelativeDistance(points: List<TelemetryPoint>, relativeDistance: Double): Pair<Double, Double>? {
    val candidates = points.filter { it.relativeDistance != null && it.x != null && it.y != null }
        .sortedBy { it.relativeDistance }
    if (candidates.isEmpty()) return null
    val target = relativeDistance.coerceIn(0.0, 1.0)
    val upperIndex = candidates.indexOfFirst { (it.relativeDistance ?: 0.0) >= target }
    if (upperIndex < 0) {
        val point = candidates.last()
        return point.x!! to point.y!!
    }
    if (upperIndex == 0) {
        val point = candidates.first()
        return point.x!! to point.y!!
    }
    val before = candidates[upperIndex - 1]
    val after = candidates[upperIndex]
    val start = before.relativeDistance ?: return null
    val end = after.relativeDistance ?: return null
    val span = (end - start).takeIf { it > 0.0 } ?: return null
    val fraction = ((target - start) / span).coerceIn(0.0, 1.0)
    return (before.x!! + (after.x!! - before.x!!) * fraction) to
        (before.y!! + (after.y!! - before.y!!) * fraction)
}

private fun positionAtTimestamp(points: List<TelemetryPoint>, timestampMillis: Long): Pair<Double, Double>? {
    if (points.isEmpty()) return null
    val search = points.binarySearch { it.date.toEpochMilli().compareTo(timestampMillis) }
    if (search >= 0) {
        val point = points[search]
        val x = point.x ?: return null
        val y = point.y ?: return null
        return x to y
    }

    val upper = -search - 1
    if (upper == 0 || upper >= points.size) {
        val nearest = points[if (upper == 0) 0 else points.lastIndex]
        if (kotlin.math.abs(nearest.date.toEpochMilli() - timestampMillis) > 1_500L) return null
        val x = nearest.x ?: return null
        val y = nearest.y ?: return null
        return x to y
    }

    val before = points[upper - 1]
    val after = points[upper]
    val beforeTime = before.date.toEpochMilli()
    val afterTime = after.date.toEpochMilli()
    val interval = (afterTime - beforeTime).coerceAtLeast(1L)
    val fraction = ((timestampMillis - beforeTime).toDouble() / interval).coerceIn(0.0, 1.0)
    val x0 = before.x
    val x1 = after.x
    val y0 = before.y
    val y1 = after.y
    val x = if (x0 != null && x1 != null) x0 + (x1 - x0) * fraction else x0 ?: x1
    val y = if (y0 != null && y1 != null) y0 + (y1 - y0) * fraction else y0 ?: y1
    return if (x == null || y == null) null else x to y
}

private fun selectCalibrationLaps(laps: List<F1Lap>, maximumSamples: Int): List<F1Lap> {
    val ordered = laps.sortedBy { it.number }
    if (ordered.size <= maximumSamples || maximumSamples < 2) return ordered
    return (0 until maximumSamples).map { sample ->
        val index = (sample.toDouble() * ordered.lastIndex / (maximumSamples - 1)).roundToInt()
        ordered[index]
    }.distinctBy { it.number }
}

private fun buildPlaybackOffsets(points: List<TelemetryPoint>): List<Long> {
    if (points.isEmpty()) return emptyList()
    val origin = points.first().date.toEpochMilli()
    return points.map { ((it.date.toEpochMilli() - origin).coerceAtLeast(0L)) * 1_000_000L }
}

private fun formatLap(lap: F1Lap, radioCount: Int = 0): String {
    val radioLabel = if (radioCount > 0) " · RADIO $radioCount" else ""
    return "Lap ${lap.number} · ${formatLapTime(lap.durationSeconds)}$radioLabel"
}

private fun formatLapTime(seconds: Double): String {
    val minutes = (seconds / 60.0).toInt()
    val remainder = seconds - minutes * 60.0
    return String.format(Locale.US, "%d:%06.3f", minutes, remainder)
}

private fun compactNumber(value: Int): String {
    return if (value >= 1000) String.format(Locale.US, "%.1fk", value / 1000.0) else value.toString()
}

private fun formatMetric(value: Double, metric: TelemetryMetric): String {
    return when (metric) {
        TelemetryMetric.SPEED -> "${value.roundToInt()} ${metric.unit}"
        TelemetryMetric.THROTTLE -> "${value.roundToInt()}${metric.unit}"
        TelemetryMetric.BRAKE_STATE -> if (value > 0.5) "ON" else "OFF"
        TelemetryMetric.RESIDUAL_DECELERATION -> String.format(Locale.US, "%.2f G", value)
        TelemetryMetric.BRAKING_UTILISATION -> String.format(Locale.US, "%.0f%%", value)
        TelemetryMetric.RPM -> "${compactNumber(value.roundToInt())} ${metric.unit}"
        TelemetryMetric.LONGITUDINAL_G, TelemetryMetric.LATERAL_G -> String.format(Locale.US, "%.2f G", value)
        TelemetryMetric.BRAKING_CONFIDENCE -> String.format(Locale.US, "%.0f%%", value)
        TelemetryMetric.BRAKING_UNCERTAINTY -> String.format(Locale.US, "%.2f G", value)
    }
}
