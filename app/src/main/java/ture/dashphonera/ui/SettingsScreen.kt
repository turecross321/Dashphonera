package ture.dashphonera.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import ture.dashphonera.Mount
import ture.dashphonera.Resolution
import ture.dashphonera.Settings
import ture.dashphonera.record.CameraSelection
import kotlin.math.roundToInt

fun hasPermissions(c: Context, perms: Array<String>) =
    perms.all { ContextCompat.checkSelfPermission(c, it) == PackageManager.PERMISSION_GRANTED }

@Composable
fun SettingsScreen(activity: MainActivity) {
    val settings = remember { Settings(activity) }
    val recordingMode by ture.dashphonera.DashState.mode.collectAsStateWithLifecycle()
    // A change that alters the picture (orientation, resolution, cameras, sound) can't be joined with what is already
    // in the buffer, so while recording it restarts the recording with an empty buffer, after asking.
    var pendingChange by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun clearing(apply: () -> Unit) {
        if (recordingMode == ture.dashphonera.DashState.Mode.RECORDING) pendingChange = apply else apply()
    }
    // frame rate changes keep the buffer (same picture size): just restart with the new rate
    fun keeping(apply: () -> Unit) {
        apply()
        ture.dashphonera.service.DashcamService.restart(activity, clearBuffer = false)
    }
    @Suppress("UNUSED_VARIABLE") val refresh = activity.permissionsVersion.value   // recompose after permission changes

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Section("Setup") {
            val perms = hasPermissions(activity, MainActivity.PERMISSIONS)
            Check("Camera, microphone, location, notifications, Bluetooth", perms, "Grant") { activity.requestPermissions() }
            val both = remember {
                runCatching { CameraSelection.choose(activity.getSystemService(CameraManager::class.java), true).bothSupported }.getOrDefault(false)
            }
            Text(
                if (both) "✓ This phone can record the road and cabin cameras at the same time."
                else "This phone can't run both cameras at once: Dashphonera will record the road camera only.",
                fontSize = 13.sp, color = if (both) MaterialTheme.colorScheme.secondary else Color(0xFFF5A524),
            )
        }

        Section("Starting and stopping") {
            var auto by remember { mutableStateOf(settings.autoStart) }
            Toggle("Offer to start when the car connects (notification)", auto) { auto = it; settings.autoStart = it }
            Text("Your car (Bluetooth). With none ticked, any car kit / hands-free device counts.", fontSize = 13.sp,
                color = MaterialTheme.colorScheme.secondary)
            CarDevices(activity, settings)
            Stepper("Stop after Android Auto is gone for", settings.autoStopMinutes, 1..60, "min") { settings.autoStopMinutes = it }
            Stepper("…unless the car goes faster than", settings.fastSpeedKmh, 5..80, "km/h") { settings.fastSpeedKmh = it }
        }

        Section("Recording") {
            var bufferMin by remember { mutableStateOf(settings.bufferMinutes) }
            BufferChoice(bufferMin) { bufferMin = it; settings.bufferMinutes = it }
            Text("The Save button keeps the length you saved last time; shorter lengths are one tap away next to it.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary)
            var roadRes by remember { mutableStateOf(settings.roadResolution) }
            var roadFps by remember { mutableStateOf(settings.roadFps) }
            var cabin by remember { mutableStateOf(settings.recordCabin) }
            var cabinRes by remember { mutableStateOf(settings.cabinResolution) }
            var cabinFps by remember { mutableStateOf(settings.cabinFps) }

            Text("Road camera", fontWeight = FontWeight.Medium)
            val lenses = remember {
                runCatching { CameraSelection.rearLenses(activity.getSystemService(CameraManager::class.java)) }.getOrDefault(emptyList())
            }
            if (lenses.size > 1) {
                var lens by remember { mutableStateOf(settings.roadLens) }
                Choice("Lens", lenses.map { it.key }, lens, { key -> lenses.first { it.key == key }.label }) { v ->
                    keeping { lens = v; settings.roadLens = v }
                }
            }
            Choice("Resolution", Settings.ROAD_RESOLUTIONS, roadRes, { it.label }) { v -> clearing { roadRes = v; settings.roadResolution = v } }
            Choice("Frame rate", Settings.ROAD_FPS_CHOICES, roadFps, { "$it fps" }) { v -> keeping { roadFps = v; settings.roadFps = v } }
            if (cabin && roadRes.ordinal > Resolution.MAX_WITH_BOTH_CAMERAS.ordinal) {
                Text("${roadRes.label} only works with the cabin camera off. With both cameras on, the road is recorded at " +
                    "${Resolution.MAX_WITH_BOTH_CAMERAS.label}.", fontSize = 13.sp, color = Color(0xFFF5A524))
            }

            Text("Cabin camera", fontWeight = FontWeight.Medium)
            Toggle("Record the cabin (selfie) camera too", cabin) { v -> clearing { cabin = v; settings.recordCabin = v } }
            if (cabin) {
                Choice("Resolution", Settings.CABIN_RESOLUTIONS, cabinRes, { it.label }) { v -> clearing { cabinRes = v; settings.cabinResolution = v } }
                Choice("Frame rate", Settings.CABIN_FPS_CHOICES, cabinFps, { "$it fps" }) { v -> keeping { cabinFps = v; settings.cabinFps = v } }
            }

            // what these choices cost in storage (video bitrate follows resolution and frame rate)
            val effectiveRoad = if (cabin && roadRes.ordinal > Resolution.MAX_WITH_BOTH_CAMERAS.ordinal) Resolution.MAX_WITH_BOTH_CAMERAS else roadRes
            val bitsPerSecond = Resolution.bitrate(effectiveRoad.width, effectiveRoad.height, roadFps).toLong() + 96_000 +
                (if (cabin) Resolution.bitrate(cabinRes.width, cabinRes.height, cabinFps) + 96_000L else 0L)
            PerformancePanel(effectiveRoad, roadFps, if (cabin) cabinRes else null, cabinFps)
            val bufferGb = bitsPerSecond * 60 * (bufferMin + 2) / 8 / 1e9
            val minuteMb = bitsPerSecond * 60 / 8 / 1e6
            Text("The $bufferMin-minute buffer takes about ${"%.1f".format(bufferGb)} GB; " +
                "each saved minute about ${"%.0f".format(minuteMb)} MB.", fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary)

            var cool by remember { mutableStateOf(settings.coolDownWhenHot) }
            Toggle("Lower the frame rates when the phone gets hot", cool) { cool = it; settings.coolDownWhenHot = it }
            Text("Higher resolutions and frame rates look better but make the phone warmer and the files bigger.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary)
            var audio by remember { mutableStateOf(settings.recordAudio) }
            Toggle("Record sound", audio) { v -> clearing { audio = v; settings.recordAudio = v } }
            Text("How the phone is mounted", fontWeight = FontWeight.Medium)
            var mount by remember { mutableStateOf(settings.mount) }
            Mount.entries.forEach { m ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = mount == m, onClick = { if (mount != m) clearing { mount = m; settings.mount = m } })
                    Text(m.label, fontSize = 14.sp)
                }
            }
            Text("Changes apply right away. Orientation, resolution, cameras and sound restart the recording with an empty buffer (you are asked first); frame rate and lens keep it.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary)
        }
    }

    pendingChange?.let { apply ->
        val minutes = settings.bufferMinutes
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingChange = null },
            title = { Text("Restart recording?") },
            text = {
                Text("This change applies right away, but recording has to start over and the buffer is emptied: " +
                    "the last $minutes minutes can't be saved after this. Save them first if something worth keeping happened.")
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    androidx.compose.material3.TextButton(onClick = {
                        pendingChange = null
                        val job = ture.dashphonera.record.ClipSaver.start(activity, minutes, remember = false)
                        ture.dashphonera.DashphoneraApp.scope.launch {
                            job?.join()
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                apply(); ture.dashphonera.service.DashcamService.restart(activity, clearBuffer = true)
                            }
                        }
                    }) { Text("Save buffer first, then apply") }
                    androidx.compose.material3.TextButton(onClick = {
                        pendingChange = null
                        apply(); ture.dashphonera.service.DashcamService.restart(activity, clearBuffer = true)
                    }) { Text("Apply and clear buffer") }
                    androidx.compose.material3.TextButton(onClick = { pendingChange = null }) { Text("Cancel") }
                }
            },
        )
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun CarDevices(c: Context, settings: Settings) {
    val ok = ContextCompat.checkSelfPermission(c, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    if (!ok) { Text("Grant the Bluetooth permission to pick your car.", fontSize = 13.sp); return }
    val devices = remember {
        runCatching { c.getSystemService(BluetoothManager::class.java).adapter.bondedDevices.toList() }.getOrDefault(emptyList())
            .sortedBy { displayName(it) }
    }
    var chosen by remember { mutableStateOf(settings.carDevices) }
    if (devices.isEmpty()) Text("No paired Bluetooth devices.", fontSize = 13.sp)
    devices.forEach { d ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = d.address in chosen, onCheckedChange = { on ->
                chosen = if (on) chosen + d.address else chosen - d.address
                settings.carDevices = chosen
            })
            Text(displayName(d), fontSize = 14.sp)
        }
    }
}

/** The name the user gave the device in Bluetooth settings, else its own name. */
@SuppressLint("MissingPermission")   // only called once BLUETOOTH_CONNECT is granted
private fun displayName(d: android.bluetooth.BluetoothDevice): String =
    runCatching { d.alias }.getOrNull()?.takeIf { it.isNotBlank() } ?: d.name ?: d.address

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun Check(text: String, done: Boolean, button: String, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (done) "✓" else "•", color = if (done) Color(0xFF46A758) else Color(0xFFF5A524), fontSize = 18.sp,
            modifier = Modifier.padding(end = 10.dp))
        Text(text, fontSize = 14.sp, modifier = Modifier.weight(1f))
        if (!done) OutlinedButton(onClick = onClick, modifier = Modifier.padding(start = 8.dp)) { Text(button) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choice(label: String, options: List<T>, value: T, text: (T) -> String, onSet: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, fontSize = 14.sp)
        // wraps onto more lines instead of squeezing the labels
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { o ->
                FilterChip(selected = value == o, onClick = { onSet(o) }, label = { Text(text(o), maxLines = 1, softWrap = false) })
            }
        }
    }
}

@Composable
private fun Toggle(text: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = onChange)
    }
}

@Composable
private fun Stepper(label: String, initial: Int, range: IntRange, unit: String, onSet: (Int) -> Unit) {
    var v by remember { mutableFloatStateOf(initial.toFloat()) }
    Column {
        Text("$label: ${v.roundToInt()} $unit", fontSize = 14.sp)
        Slider(
            value = v,
            onValueChange = { v = it },
            onValueChangeFinished = { onSet(v.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = range.last - range.first - 1,
        )
    }
}
