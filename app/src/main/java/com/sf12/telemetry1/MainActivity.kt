package com.sf12.telemetry1

import android.os.Bundle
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.sf12.telemetry1.data.OpenF1Repository
import com.sf12.telemetry1.data.TelemetryPoint
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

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
    val repository = remember { OpenF1Repository() }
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
    var isPlaying by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableStateOf(1.0f) }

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
            selectedMeeting = meetings.lastOrNull()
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
            selectedSession = sessions.firstOrNull { it.name.equals("Race", ignoreCase = true) }
                ?: sessions.lastOrNull()
            if (sessions.isEmpty()) error = "No sessions are available for this meeting."
        } catch (exception: Exception) {
            error = exception.message ?: "Could not load sessions."
        } finally {
            loading = false
        }
    }

    LaunchedEffect(selectedSession?.key) {
        val session = selectedSession ?: return@LaunchedEffect
        loading = true
        loadingLabel = "Loading driver list…"
        error = null
        drivers = emptyList()
        selectedDriver = null
        laps = emptyList()
        selectedLap = null
        telemetry = emptyList()
        try {
            drivers = repository.getDrivers(session.key)
            selectedDriver = drivers.firstOrNull()
            if (drivers.isEmpty()) error = "No driver data is available for this session."
        } catch (exception: Exception) {
            error = exception.message ?: "Could not load drivers."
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

    LaunchedEffect(telemetry) {
        playbackIndex = 0
        isPlaying = false
    }

    LaunchedEffect(isPlaying, telemetry, playbackIndex, playbackSpeed) {
        if (!isPlaying || telemetry.size < 2) return@LaunchedEffect
        if (playbackIndex >= telemetry.lastIndex) {
            isPlaying = false
            return@LaunchedEffect
        }
        val current = telemetry[playbackIndex].date
        val next = telemetry[playbackIndex + 1].date
        val recordedInterval = (next.toEpochMilli() - current.toEpochMilli()).coerceIn(20L, 500L)
        delay((recordedInterval / playbackSpeed).toLong().coerceAtLeast(16L))
        playbackIndex = (playbackIndex + 1).coerceAtMost(telemetry.lastIndex)
    }

    LaunchedEffect(selectedSession?.key, selectedDriver?.number, selectedLap?.number) {
        val session = selectedSession ?: return@LaunchedEffect
        val driver = selectedDriver ?: return@LaunchedEffect
        val lap = selectedLap ?: return@LaunchedEffect
        loading = true
        loadingLabel = "Loading lap telemetry…"
        error = null
        telemetry = emptyList()
        try {
            telemetry = repository.getTelemetry(session.key, driver.number, lap)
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
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 18.dp,
                top = 22.dp,
                end = 18.dp,
                bottom = 36.dp
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Header()
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeading("SESSION SELECTOR", "Choose a season, weekend and session")
                    ChoiceField(
                        label = "Season",
                        value = selectedYear.toString(),
                        options = (2023..2026).toList().reversed(),
                        optionLabel = { it.toString() },
                        onSelected = { selectedYear = it }
                    )
                    ChoiceField(
                        label = "Grand Prix",
                        value = selectedMeeting?.let { "${it.name} · ${it.location}" } ?: "Loading meetings…",
                        options = meetings,
                        optionLabel = { "${it.name} · ${it.location}" },
                        onSelected = { selectedMeeting = it }
                    )
                    ChoiceField(
                        label = "Session",
                        value = selectedSession?.let { it.name } ?: "Select a session",
                        options = sessions,
                        optionLabel = { it.name },
                        onSelected = { selectedSession = it }
                    )
                }
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(modifier = Modifier.weight(1f)) {
                        ChoiceField(
                            label = "Driver",
                            value = selectedDriver?.let { "${it.acronym} · ${it.teamName}" } ?: "Select driver",
                            options = drivers,
                            optionLabel = { "${it.acronym} · ${it.teamName}" },
                            onSelected = { selectedDriver = it }
                        )
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        ChoiceField(
                            label = "Lap",
                            value = selectedLap?.let { formatLap(it) } ?: "Select lap",
                            options = laps,
                            optionLabel = { formatLap(it) },
                            onSelected = { selectedLap = it }
                        )
                    }
                }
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
                        index = playbackIndex,
                        playing = isPlaying,
                        speed = playbackSpeed,
                        onIndexChange = { playbackIndex = it; isPlaying = false },
                        onPlayPause = {
                            if (playbackIndex >= telemetry.lastIndex) playbackIndex = 0
                            isPlaying = !isPlaying
                        },
                        onRestart = { playbackIndex = 0; isPlaying = false },
                        onSpeedChange = { playbackSpeed = it }
                    )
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
                        MetricChart(points = telemetry, metric = selectedMetric, playheadIndex = playbackIndex)
                    }
                }

                item {
                    TelemetryReadout(points = telemetry, currentPoint = telemetry.getOrNull(playbackIndex))
                }
            }

            item {
                Text(
                    "DATA SOURCE  ·  OpenF1 historical API",
                    color = TextMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp
                )
                Text(
                    "Independent, unofficial app. Historical telemetry availability currently starts in 2023.",
                    color = TextMuted,
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun Header() {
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
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .background(Color(0xFF27171C))
                .padding(horizontal = 9.dp, vertical = 6.dp)
        ) {
            Text("BETA 0.1", color = Color(0xFFFF9298), fontSize = 9.sp, fontWeight = FontWeight.Bold)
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
private fun MetricChart(points: List<TelemetryPoint>, metric: TelemetryMetric, playheadIndex: Int) {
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
                    val cursorIndex = playheadIndex.coerceIn(0, values.lastIndex)
                    val cursorX = chartWidth * cursorIndex / (values.size - 1).toFloat()
                    val cursorValue = values[cursorIndex]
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
    index: Int,
    playing: Boolean,
    speed: Float,
    onIndexChange: (Int) -> Unit,
    onPlayPause: () -> Unit,
    onRestart: () -> Unit,
    onSpeedChange: (Float) -> Unit
) {
    val current = points.getOrNull(index) ?: return
    val elapsed = (current.date.toEpochMilli() - points.first().date.toEpochMilli()).coerceAtLeast(0L) / 1000.0
    val total = (points.last().date.toEpochMilli() - points.first().date.toEpochMilli()).coerceAtLeast(0L) / 1000.0
    val speedOptions = listOf(0.5f, 1.0f, 2.0f, 4.0f)
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("LAP PLAYBACK", color = RacingRed, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.4.sp)
                    Text("Synchronised telemetry timeline", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
                Text("${index + 1} / ${points.size}", color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            Slider(value = index.toFloat(), onValueChange = { onIndexChange(it.roundToInt().coerceIn(0, points.lastIndex)) }, valueRange = 0f..points.lastIndex.toFloat(), modifier = Modifier.fillMaxWidth())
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
        }
    }
}

@Composable
private fun TelemetryReadout(points: List<TelemetryPoint>, currentPoint: TelemetryPoint?) {
    val brakePercent = if (points.isEmpty()) 0 else (points.count { it.brake } * 100 / points.size)
    val fullThrottlePercent = if (points.isEmpty()) 0 else (points.count { it.throttle >= 98.0 } * 100 / points.size)
    val gears = points.map { it.gear }.filter { it in 1..8 }
    val highestGear = gears.maxOrNull() ?: 0
    val drsActive = points.count { it.drs in listOf(10, 12, 14) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SectionHeading("LAP READOUT", "Lap-wide statistics and live playback values")
            if (currentPoint != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatTile("SPEED", "${currentPoint.speed.roundToInt()} km/h", Modifier.weight(1f))
                    StatTile("THROTTLE", "${currentPoint.throttle.roundToInt()}%", Modifier.weight(1f))
                    StatTile("GEAR", if (currentPoint.gear > 0) "${currentPoint.gear}" else "—", Modifier.weight(1f))
                    StatTile("RPM", compactNumber(currentPoint.rpm), Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatTile("BRAKE", if (currentPoint.brake) "ON" else "OFF", Modifier.weight(1f))
                    StatTile("DRS", if (currentPoint.drs in listOf(10, 12, 14)) "ACTIVE" else "—", Modifier.weight(1f))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile("BRAKE SAMPLES", "$brakePercent%", Modifier.weight(1f))
                StatTile("FULL THROTTLE", "$fullThrottlePercent%", Modifier.weight(1f))
                StatTile("TOP GEAR", if (highestGear > 0) "$highestGear" else "—", Modifier.weight(1f))
                StatTile("DRS ACTIVE", "$drsActive", Modifier.weight(1f))
            }
            Text(
                "Brake is shown as on/off. DRS values are preserved from the source stream; only known active codes are counted here.",
                color = TextMuted,
                fontSize = 10.sp
            )
        }
    }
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
