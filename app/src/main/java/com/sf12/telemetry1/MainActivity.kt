package com.sf12.telemetry1

import android.os.Bundle
import android.graphics.Paint as NativePaint
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sf12.telemetry1.data.F1Driver
import com.sf12.telemetry1.data.F1Lap
import com.sf12.telemetry1.data.F1Session
import com.sf12.telemetry1.data.Meeting
import com.sf12.telemetry1.data.CircuitInfo
import com.sf12.telemetry1.data.SessionSectorTime
import com.sf12.telemetry1.data.TelemetryRepository
import com.sf12.telemetry1.data.TelemetryPoint
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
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
        setContent {
            MaterialTheme(colorScheme = TelemetryColors) {
                Telemetry1App()
            }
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
    SPEED("Speed", "km/h", Color(0xFFFF454D)),
    THROTTLE("Throttle", "%", Color(0xFF41C6A3)),
    RPM("RPM", "rpm", Color(0xFF65A8FF))
}

@Composable
private fun Telemetry1App() {
    val repository = remember { TelemetryRepository() }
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
    var selectedMetric by remember { mutableStateOf(TelemetryMetric.SPEED) }
    var playbackIndex by remember { mutableIntStateOf(0) }
    var playbackPosition by remember { mutableFloatStateOf(0f) }
    var playbackOffsets by remember { mutableStateOf(emptyList<Long>()) }
    var isPlaying by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableStateOf(1.0f) }
    var autoplayNextLap by remember { mutableStateOf(false) }
    var prefetchedLapNumber by remember { mutableIntStateOf(-1) }
    var prefetchedTelemetry by remember { mutableStateOf(emptyList<TelemetryPoint>()) }
    var prefetchedPlaybackOffsets by remember { mutableStateOf(emptyList<Long>()) }
    var timelineLapNumber by remember { mutableIntStateOf(-1) }
    var circuitInfo by remember { mutableStateOf<CircuitInfo?>(null) }
    var sessionSectorTimes by remember { mutableStateOf(emptyList<SessionSectorTime>()) }
    var sectorBenchmarks by remember { mutableStateOf(SectorBenchmarks()) }
    var drawerOpen by remember { mutableStateOf(false) }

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

    LaunchedEffect(isPlaying, playbackSpeed) {
        if (!isPlaying || latestPlaybackOffsets.size < 2) return@LaunchedEffect

        var offsets = latestPlaybackOffsets
        var startPosition = latestPlaybackPosition.coerceIn(0f, offsets.lastIndex.toFloat())
        var startLower = startPosition.toInt().coerceIn(0, offsets.lastIndex)
        var startUpper = (startLower + 1).coerceAtMost(offsets.lastIndex)
        var startFraction = startPosition - startLower
        var baseElapsed = offsets[startLower] +
            ((offsets[startUpper] - offsets[startLower]) * startFraction).toLong()
        var startFrame = withFrameNanos { it }

        while (true) {
            val frameTime = withFrameNanos { it }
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
                    startPosition = 0f
                    startLower = 0
                    startUpper = minOf(1, offsets.lastIndex)
                    startFraction = 0f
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
        val session = selectedSession ?: return@LaunchedEffect
        val driver = selectedDriver ?: return@LaunchedEffect
        val lap = selectedLap ?: return@LaunchedEffect
        // An autoplay handoff has already installed this lap's samples and timeline.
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
            if (telemetry.isEmpty()) telemetry = repository.getTelemetry(session.key, driver.number, lap)
            if (telemetry.isEmpty()) {
                error = "No car telemetry samples were returned for this lap."
            }
        } catch (exception: Exception) {
            error = exception.message ?: "Could not load lap telemetry."
        } finally {
            loading = false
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
                bottom = 160.dp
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
                item {
                    LapOverview(
                        driver = selectedDriver,
                        meeting = selectedMeeting,
                        session = selectedSession,
                        lap = selectedLap!!,
                        points = telemetry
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
                    CircuitMapPanel(circuitInfo, telemetry, playbackPosition)
                }

                item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionHeading("TELEMETRY TRACE", "${telemetry.size} samples · relative lap profile")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TelemetryMetric.entries.forEach { metric ->
                                FilterChip(
                                    selected = selectedMetric == metric,
                                    onClick = { selectedMetric = metric },
                                    label = { Text(metric.label) },
                                    colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = Color(0xFF4A2027),
                                        selectedLabelColor = Color.White,
                                        labelColor = TextMuted
                                    )
                                )
                            }
                        }
                        MetricChart(points = telemetry, metric = selectedMetric, playheadPosition = playbackPosition)
                    }
                }

            }

            item {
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
            }
        }
        if (telemetry.isNotEmpty() && selectedLap != null) {
            BottomTelemetryDock(
                points = telemetry,
                position = playbackPosition,
                driver = selectedDriver,
                lap = selectedLap,
                benchmarks = sectorBenchmarks,
                elapsedSeconds = run {
                    val p = playbackPosition.coerceIn(0f, telemetry.lastIndex.toFloat())
                    val lo = p.toInt()
                    val hi = (lo + 1).coerceAtMost(telemetry.lastIndex)
                    val fraction = p - lo
                    val a = telemetry[lo].date.toEpochMilli()
                    val b = telemetry[hi].date.toEpochMilli()
                    (a + ((b - a) * fraction).toLong() - telemetry.first().date.toEpochMilli()).coerceAtLeast(0L) / 1000.0
                },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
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
                item { ChoiceField("Lap", selectedLap?.let { formatLap(it) } ?: "Select lap", laps, { formatLap(it) }) { selectedLap = it; drawerOpen = false } }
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
            Text(
                "T",
                color = TextPrimary,
                fontSize = 37.sp,
                fontWeight = FontWeight.Black,
                fontStyle = FontStyle.Italic,
                letterSpacing = (-3).sp
            )
            Text(
                "1",
                color = RacingRed,
                fontSize = 37.sp,
                fontWeight = FontWeight.Black,
                fontStyle = FontStyle.Italic
            )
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
private fun MetricChart(points: List<TelemetryPoint>, metric: TelemetryMetric, playheadPosition: Float) {
    val values = points.map { point ->
        when (metric) {
            TelemetryMetric.SPEED -> point.speed
            TelemetryMetric.THROTTLE -> point.throttle
            TelemetryMetric.RPM -> point.rpm.toDouble()
        }
    }
    val minimum = values.minOrNull() ?: 0.0
    val maximum = values.maxOrNull() ?: 1.0
    val span = (maximum - minimum).takeIf { it > 0.0 } ?: 1.0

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
                Text(metric.label, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    "${formatMetric(maximum, metric)} max",
                    color = metric.colour,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
            Canvas(
                modifier = Modifier.fillMaxWidth().height(168.dp)
            ) {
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

                if (values.size > 1) {
                    val path = Path()
                    values.forEachIndexed { index, value ->
                        val x = chartWidth * index / (values.size - 1).toFloat()
                        val normalized = ((value - minimum) / span).toFloat().coerceIn(0f, 1f)
                        val y = chartHeight - normalized * (chartHeight - 8.dp.toPx()) - 4.dp.toPx()
                        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(
                        path = path,
                        color = metric.colour,
                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                    )
                    val cursorIndex = playheadPosition.coerceIn(0f, values.lastIndex.toFloat())
                    val cursorX = chartWidth * cursorIndex / (values.size - 1).toFloat()
                    val lowerIndex = cursorIndex.toInt().coerceIn(0, values.lastIndex)
                    val upperIndex = (lowerIndex + 1).coerceAtMost(values.lastIndex)
                    val fraction = cursorIndex - lowerIndex
                    val cursorValue = values[lowerIndex] + (values[upperIndex] - values[lowerIndex]) * fraction
                    val cursorY = chartHeight - (((cursorValue - minimum) / span).toFloat().coerceIn(0f, 1f)) * (chartHeight - 8.dp.toPx()) - 4.dp.toPx()
                    drawLine(color = Color.White.copy(alpha = 0.75f), start = androidx.compose.ui.geometry.Offset(cursorX, 0f), end = androidx.compose.ui.geometry.Offset(cursorX, chartHeight), strokeWidth = 1.dp.toPx())
                    drawCircle(color = Color.White, radius = 4.dp.toPx(), center = androidx.compose.ui.geometry.Offset(cursorX, cursorY))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(formatMetric(minimum, metric), color = TextMuted, fontSize = 10.sp)
                Text("START", color = TextMuted, fontSize = 9.sp, letterSpacing = 1.sp)
                Text("END", color = TextMuted, fontSize = 9.sp, letterSpacing = 1.sp)
                Text(formatMetric(maximum, metric), color = TextMuted, fontSize = 10.sp)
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
private fun CircuitMapPanel(info: CircuitInfo?, points: List<TelemetryPoint>, position: Float) {
    val valid = points.filter { it.x != null && it.y != null }
    if (info == null || valid.size < 2) return
    val xs = valid.mapNotNull { it.x } + info.corners.map { it.x }
    val ys = valid.mapNotNull { it.y } + info.corners.map { it.y }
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
    val currentX = if (a.x != null && b.x != null) a.x + (b.x - a.x) * fraction else a.x ?: b.x
    val currentY = if (a.y != null && b.y != null) a.y + (b.y - a.y) * fraction else a.y ?: b.y
    val nearest = if (currentX != null && currentY != null) info.corners.minByOrNull { corner ->
        val dx = (corner.x - currentX) / spanX
        val dy = (corner.y - currentY) / spanY
        dx * dx + dy * dy
    } else null
    val elapsed = (a.date.toEpochMilli() +
        ((b.date.toEpochMilli() - a.date.toEpochMilli()) * fraction).toLong() -
        points.first().date.toEpochMilli()).coerceAtLeast(0L) / 1000.0

    val pulse = rememberInfiniteTransition(label = "car-marker-pulse")
    val pulseScale by pulse.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900),
            repeatMode = RepeatMode.Restart
        ),
        label = "car-marker-scale"
    )
    val pulseAlpha by pulse.animateFloat(
        initialValue = 0.75f,
        targetValue = 0.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900),
            repeatMode = RepeatMode.Restart
        ),
        label = "car-marker-alpha"
    )

    val title = nearest?.let { "Near turn ${it.number}" } ?: "Circuit position"
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("CIRCUIT POSITION", color = RacingRed, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.3.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text("LAP ${String.format(Locale.US, "%.1f", elapsed)}s", color = TextMuted, fontSize = 10.sp)
            }
            Canvas(Modifier.fillMaxWidth().height(190.dp)) {
                val pad = 20.dp.toPx()
                fun px(x: Double) = pad + ((x - minX) / spanX).toFloat() * (size.width - 2 * pad)
                fun py(y: Double) = size.height - pad - ((y - minY) / spanY).toFloat() * (size.height - 2 * pad)
                val path = Path()
                valid.forEachIndexed { index, point ->
                    val x = px(point.x!!)
                    val y = py(point.y!!)
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, Color(0xFF657386), style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round))
                val markerPositions = info.corners.map { corner ->
                    androidx.compose.ui.geometry.Offset(px(corner.x), py(corner.y))
                }
                markerPositions.forEach { center ->
                    drawCircle(Color(0xFFB9C2CF), 4.dp.toPx(), center)
                }

                // Place each turn label in the first free slot around its marker.
                // This keeps tightly grouped corners readable instead of stacking text.
                val nativeCanvas = drawContext.canvas.nativeCanvas
                val labelPaint = NativePaint(NativePaint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.WHITE
                    textSize = 10.sp.toPx()
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                }
                val labelBackground = NativePaint(NativePaint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.argb(218, 20, 27, 37)
                    style = NativePaint.Style.FILL
                }
                val labelPadding = 3.dp.toPx()
                val labelHeight = labelPaint.fontMetrics.descent - labelPaint.fontMetrics.ascent + labelPadding * 2
                val margin = 3.dp.toPx()
                val directions = listOf(
                    1f to -1f, -1f to -1f, 1f to 1f, -1f to 1f,
                    0f to -1f, 0f to 1f, 1f to 0f, -1f to 0f
                )
                val placedLabels = mutableListOf<android.graphics.RectF>()

                info.corners.forEachIndexed { cornerIndex, corner ->
                    val center = markerPositions[cornerIndex]
                    val label = corner.number.toString()
                    val labelWidth = labelPaint.measureText(label) + labelPadding * 2
                    val candidates = buildList {
                        for (ring in 0..5) {
                            val radius = (8f + ring * 7f).dp.toPx()
                            directions.forEach { (dx, dy) ->
                                val horizontalOffset = when {
                                    dx < 0f -> -labelWidth
                                    dx > 0f -> 0f
                                    else -> -labelWidth / 2f
                                }
                                val verticalOffset = when {
                                    dy < 0f -> -labelHeight
                                    dy > 0f -> 0f
                                    else -> -labelHeight / 2f
                                }
                                val left = (center.x + dx * radius + horizontalOffset)
                                    .coerceIn(margin, (size.width - labelWidth - margin).coerceAtLeast(margin))
                                val top = (center.y + dy * radius + verticalOffset)
                                    .coerceIn(margin, (size.height - labelHeight - margin).coerceAtLeast(margin))
                                add(android.graphics.RectF(left, top, left + labelWidth, top + labelHeight))
                            }
                        }
                    }
                    val labelRect = candidates.firstOrNull { candidate ->
                        placedLabels.none { android.graphics.RectF.intersects(it, candidate) } &&
                            markerPositions.withIndex().none { (otherIndex, marker) ->
                                otherIndex != cornerIndex && candidate.contains(marker.x, marker.y)
                            }
                    } ?: candidates.first()
                    placedLabels.add(labelRect)
                    nativeCanvas.drawRoundRect(labelRect, 4.dp.toPx(), 4.dp.toPx(), labelBackground)
                    nativeCanvas.drawText(
                        label,
                        labelRect.left + labelPadding,
                        labelRect.top + labelPadding - labelPaint.fontMetrics.ascent,
                        labelPaint
                    )
                }
                if (currentX != null && currentY != null) {
                    val center = androidx.compose.ui.geometry.Offset(px(currentX), py(currentY))
                    val radius = 9.dp.toPx()
                    drawCircle(
                        color = Color(0xFF70DFFF).copy(alpha = pulseAlpha),
                        radius = radius * pulseScale,
                        center = center,
                        style = Stroke(width = 2.dp.toPx())
                    )
                    drawCircle(Color(0xFF70DFFF), radius, center)
                    drawCircle(Color.White.copy(alpha = 0.9f), 2.8.dp.toPx(), center)
                }
            }
            Text("Light-blue pulsing marker = car · numbered markers = circuit turns", color = TextMuted, fontSize = 9.sp)
        }
    }
}

@Composable
private fun BottomTelemetryDock(
    points: List<TelemetryPoint>,
    position: Float,
    driver: F1Driver?,
    lap: F1Lap?,
    benchmarks: SectorBenchmarks,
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
    val brake = if (fraction < 0.5f) a.brake else b.brake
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
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(driver?.acronym ?: "DRIVER", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp)
                    Text("LAP ${lap?.number ?: "—"}  ·  ${driver?.teamName.orEmpty()}", color = TextMuted, fontSize = 8.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text("${speed.roundToInt()}", color = Color(0xFFFF5A60), fontSize = 27.sp, fontWeight = FontWeight.Black)
                    Text("KM/H", color = TextMuted, fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(if (gear > 0) "$gear" else "N", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Black)
                    Text("GEAR", color = TextMuted, fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(compactNumber(rpm), color = Color(0xFF78B4FF), fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                    Text("RPM", color = TextMuted, fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(modifier = Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(4.dp)).background(PanelRaised)) {
                    Box(modifier = Modifier.fillMaxWidth((throttle / 100.0).toFloat().coerceIn(0f, 1f)).height(5.dp).background(Color(0xFF42C9A5)))
                }
                Text("THR ${throttle.roundToInt()}%", color = Color(0xFF70DDBE), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                Text(if (brake) "BRAKE" else "COAST", color = if (brake) Color(0xFFFF7379) else TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                Text(if (drsActive) "DRS" else "DRS —", color = if (drsActive) Color(0xFF70DDBE) else TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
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

private fun buildPlaybackOffsets(points: List<TelemetryPoint>): List<Long> {
    if (points.isEmpty()) return emptyList()
    val origin = points.first().date.toEpochMilli()
    return points.map { ((it.date.toEpochMilli() - origin).coerceAtLeast(0L)) * 1_000_000L }
}

private fun formatLap(lap: F1Lap): String {
    return "Lap ${lap.number} · ${formatLapTime(lap.durationSeconds)}"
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
        TelemetryMetric.RPM -> "${compactNumber(value.roundToInt())} ${metric.unit}"
    }
}
