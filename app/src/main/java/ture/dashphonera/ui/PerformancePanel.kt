package ture.dashphonera.ui

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ture.dashphonera.DashState
import ture.dashphonera.Resolution
import ture.dashphonera.Settings
import ture.dashphonera.record.VideoEncoder
import kotlin.math.abs

/**
 * How hard the recording works this phone. Before recording: the share of this phone's own video encoder capacity
 * the chosen settings need (from the limits the encoder reports). While recording: measured numbers.
 */
@Composable
fun PerformancePanel(road: Resolution, roadFps: Int, cabin: Resolution?, cabinFps: Int) {
    val context = LocalContext.current
    val mode by DashState.mode.collectAsStateWithLifecycle()
    val encoderShare by produceState<Double?>(null, road, roadFps, cabin, cabinFps) {
        value = withContext(Dispatchers.Default) {
            fun share(r: Resolution, fps: Int) = VideoEncoder.maxFrameRate(r.width, r.height)?.let { fps / it }
            val a = share(road, roadFps) ?: return@withContext null
            val b = if (cabin != null) share(cabin, cabinFps) ?: return@withContext null else 0.0
            a + b   // both cameras share the one hardware encoder
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Performance", fontWeight = FontWeight.Medium)
        val e = encoderShare
        if (e != null) {
            Meter("Video encoder", e.toFloat(), "${(e * 100).toInt()}% of this phone's encoder capacity (estimate)")
        } else {
            Text("Couldn't read this phone's encoder limits.", fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary)
        }
        if (mode == DashState.Mode.RECORDING) LiveNumbers(context)
        else Text("Start buffering to see live, measured numbers here.", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
    }
}

@Composable
private fun Meter(label: String, fraction: Float, text: String) {
    val color = when {
        fraction < 0.5f -> Color(0xFF46A758)
        fraction < 0.75f -> Color(0xFFF5D90A)
        fraction < 0.95f -> Color(0xFFF5A524)
        else -> Color(0xFFE5484D)
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("$label: $text", fontSize = 13.sp)
        LinearProgressIndicator(progress = { fraction.coerceIn(0.02f, 1f) }, color = color, modifier = Modifier.fillMaxWidth())
    }
}

private class CamRate(val name: String, val fps: Float, val target: Int)

private class Live(
    val cpu: Float, val memMb: Float, val memShare: Float, val cams: List<CamRate>, val drawMs: Float,
    val headroom: Float?, val watts: Float?, val charging: Boolean, val batteryC: Float?,
)

/** Measured every 2 s while recording. */
@Composable
private fun LiveNumbers(context: Context) {
    var live by remember { mutableStateOf<Live?>(null) }
    val cores = Runtime.getRuntime().availableProcessors()
    LaunchedEffect(Unit) {
        val pm = context.getSystemService(PowerManager::class.java)
        val am = context.getSystemService(ActivityManager::class.java)
        val bm = context.getSystemService(BatteryManager::class.java)
        val totalRam = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem.toFloat()
        var lastCpu = Process.getElapsedCpuTime()
        var lastWall = SystemClock.elapsedRealtime()
        var lastStats = DashState.recorder?.stats().orEmpty()
        while (true) {
            delay(2000)   // also the minimum spacing Android wants between thermal headroom reads
            val cpu = Process.getElapsedCpuTime()
            val wall = SystemClock.elapsedRealtime()
            val dWall = (wall - lastWall).coerceAtLeast(1)
            val stats = DashState.recorder?.stats().orEmpty()
            fun before(cam: ture.dashphonera.record.Cam) = lastStats.firstOrNull { it.cam == cam }
            val cams = stats.map { s ->
                val frames = s.frames - (before(s.cam)?.frames ?: s.frames)
                CamRate(s.cam.label, frames * 1000f / dWall, s.targetFps)
            }
            val frames = stats.sumOf { s -> s.frames - (before(s.cam)?.frames ?: s.frames) }
            val nanos = stats.sumOf { s -> s.drawNanos - (before(s.cam)?.drawNanos ?: s.drawNanos) }
            val mem = withContext(Dispatchers.Default) { Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss * 1024f }
            val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val volts = battery?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }?.div(1000f)
            val amps = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                .takeIf { it != Int.MIN_VALUE && it != 0 }?.let { abs(it) / 1_000_000f }
            live = Live(
                cpu = (cpu - lastCpu).toFloat() / (dWall * cores),
                memMb = mem / 1e6f,
                memShare = mem / totalRam,
                cams = cams,
                drawMs = if (frames > 0) nanos / 1e6f / frames else 0f,
                headroom = pm.getThermalHeadroom(10).takeIf { !it.isNaN() },
                watts = if (volts != null && amps != null) volts * amps else null,
                charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0,
                batteryC = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                    ?.takeIf { it != Int.MIN_VALUE }?.div(10f),
            )
            lastCpu = cpu; lastWall = wall; lastStats = stats
        }
    }
    val l = live
    if (l == null) {
        Text("Measuring…", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
        return
    }
    Text("Live (measured)", fontSize = 13.sp, fontWeight = FontWeight.Medium)
    for (c in l.cams) {
        val keeping = c.fps >= c.target * 0.9f
        Text(
            "${c.name} camera: ${"%.1f".format(c.fps)} of ${c.target} fps" + if (keeping) "" else "  (phone isn't keeping up)",
            fontSize = 13.sp, color = if (keeping) Color.Unspecified else Color(0xFFF5A524),
        )
    }
    Meter("Dashphonera CPU", l.cpu, "${"%.0f".format(l.cpu * 100)}% of all $cores cores")
    Meter("Memory", l.memShare, "${"%.0f".format(l.memMb)} MB (${"%.1f".format(l.memShare * 100)}% of this phone's RAM)")
    Text("Drawing each frame: ${"%.1f".format(l.drawMs)} ms", fontSize = 13.sp)
    l.headroom?.let { Meter("Heat", it, "${(it * 100).toInt()}% of the way to the phone slowing down for heat") }
    val power = buildList {
        l.watts?.let { add("Phone uses ${"%.1f".format(it)} W" + if (l.charging) " (while charging)" else "") }
        l.batteryC?.let { add("battery ${"%.0f".format(it)} °C") }
    }.joinToString(" · ")
    if (power.isNotEmpty()) Text(power, fontSize = 13.sp)
    Text(
        "The camera and video encoder hardware run inside Android, outside Dashphonera, so the CPU figure doesn't " +
            "include them. Android doesn't let apps read GPU load; the drawing time above is the closest measure.",
        fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary,
    )
}

/** Buffer length: quick choices plus "Custom…" to type an exact number of minutes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BufferChoice(value: Int, onSet: (Int) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    val custom = value !in Settings.BUFFER_CHOICES
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Buffer length (longest clip you can save)", fontSize = 14.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Settings.BUFFER_CHOICES.forEach { m ->
                FilterChip(selected = value == m, onClick = { onSet(m) }, label = { Text("$m min", maxLines = 1, softWrap = false) })
            }
            FilterChip(
                selected = custom, onClick = { editing = true },
                label = { Text(if (custom) "$value min" else "Custom…", maxLines = 1, softWrap = false) },
            )
        }
    }
    if (editing) {
        var text by remember { mutableStateOf(value.toString()) }
        val number = text.toIntOrNull()
        val ok = number != null && number in 1..Settings.MAX_BUFFER_MINUTES
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Buffer length") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { t -> text = t.filter { it.isDigit() }.take(3) },
                        label = { Text("Minutes") },
                        singleLine = true,
                        isError = text.isNotEmpty() && !ok,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Text("1 to ${Settings.MAX_BUFFER_MINUTES} minutes. A longer buffer takes more storage.", fontSize = 13.sp)
                }
            },
            confirmButton = { TextButton(enabled = ok, onClick = { onSet(number!!); editing = false }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
        )
    }
}
