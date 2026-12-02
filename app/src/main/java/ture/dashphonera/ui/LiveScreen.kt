package ture.dashphonera.ui

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ture.dashphonera.DashState
import ture.dashphonera.DashState.Mode
import ture.dashphonera.DashphoneraApp
import ture.dashphonera.Settings
import ture.dashphonera.record.Cam
import ture.dashphonera.record.ClipSaver
import ture.dashphonera.record.PreviewHub
import ture.dashphonera.record.formatDuration
import ture.dashphonera.service.DashcamService

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveScreen() {
    val context = LocalContext.current
    val mode by DashState.mode.collectAsStateWithLifecycle()
    val cams by DashState.activeCams.collectAsStateWithLifecycle()
    val since by DashState.recordingSince.collectAsStateWithLifecycle()
    val saving by DashState.saving.collectAsStateWithLifecycle()
    val car by DashState.carConnected.collectAsStateWithLifecycle()
    val stopIn by DashState.autoStopInMs.collectAsStateWithLifecycle()
    val speed by DashState.speedKmh.collectAsStateWithLifecycle()
    val notice by DashState.notice.collectAsStateWithLifecycle()
    val manualSince by DashState.manualSince.collectAsStateWithLifecycle()
    val savingManual by DashState.savingManual.collectAsStateWithLifecycle()
    var lastMinutes by remember { mutableIntStateOf(Settings(context).defaultSaveMinutes) }
    val maxMinutes = remember { Settings(context).bufferMinutes }
    val saveChoices = remember { Settings(context).saveChoices }
    var cam by rememberSaveable { mutableStateOf(Cam.ROAD) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }

    val armed by DashState.autoStopArmed.collectAsStateWithLifecycle()
    val heat by DashState.heatNotice.collectAsStateWithLifecycle()
    val stopMinutes = remember { Settings(context).autoStopMinutes }

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // What is happening, in plain words: recording is always the rolling buffer.
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val dot = if (mode == Mode.RECORDING) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
                    Box(Modifier.size(12.dp).clip(CircleShape).background(dot))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        when {
                            mode != Mode.RECORDING -> "Not recording"
                            manualSince != null -> "Recording · ${formatDuration(now - manualSince!!)}"
                            else -> "Buffering · ${formatDuration(now - since)}"
                        },
                        fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
                if (mode == Mode.RECORDING && manualSince != null) {
                    Text("Everything since you pressed Start recording is kept. Press Stop recording to save it as a clip.",
                        fontSize = 14.sp)
                } else if (mode == Mode.RECORDING) {
                    Text("Holds the last $maxMinutes minutes and deletes anything older. Nothing is kept until you press Save.",
                        fontSize = 14.sp)
                    val stopping = when {
                        stopIn != null -> "Android Auto is gone: stops in ${formatDuration(stopIn!!)} unless you drive on."
                        armed -> "Stops by itself $stopMinutes min after Android Auto disconnects (if you're not driving)."
                        else -> "Started on the phone: runs until you press Stop."
                    }
                    Text(stopping, fontSize = 14.sp, color = if (stopIn != null) Color(0xFFF5A524) else MaterialTheme.colorScheme.secondary)
                } else {
                    Text("Nothing is being recorded. Start buffers the last $maxMinutes minutes, ready to save.",
                        fontSize = 14.sp, color = MaterialTheme.colorScheme.secondary)
                }
                val status = buildList {
                    add(if (car) "Android Auto connected" else "Android Auto not connected")
                    speed?.let { add("%.0f km/h".format(it)) }
                }.joinToString(" · ")
                Text(status, color = MaterialTheme.colorScheme.secondary, fontSize = 13.sp)
                heat?.let { Text(it, color = Color(0xFFF5A524), fontSize = 13.sp) }
                notice?.let { Text(it, color = Color(0xFFF5A524), fontSize = 13.sp) }
            }
        }

        // live view
        // Same shape as the recording (portrait looks portrait), never taller than 420 dp, so no black bars.
        val aspects by DashState.camAspects.collectAsStateWithLifecycle()
        val aspect = if (mode == Mode.RECORDING) aspects[cam] ?: (16f / 9f) else 16f / 9f
        Box(
            Modifier.fillMaxWidth()
                .wrapContentWidth(Alignment.CenterHorizontally)
                .heightIn(max = 420.dp)
                .aspectRatio(aspect, matchHeightConstraintsFirst = aspect < 1f)
                .clip(RoundedCornerShape(12.dp)).background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (mode == Mode.RECORDING && cam in cams) PreviewSurface(cam)
            else Text(if (mode == Mode.RECORDING) "" else "Live view appears while recording", color = Color.Gray)
        }
        LaunchedEffect(cams) { if (cams.isNotEmpty() && cam !in cams) cam = cams.first() }
        if (cams.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                cams.forEach { c -> FilterChip(selected = cam == c, onClick = { cam = c }, label = { Text(c.label) }) }
            }
        }

        val progress by DashState.saveProgress.collectAsStateWithLifecycle()
        if (saving) {
            // saving: how far along, and a way out
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        (if (savingManual) "Saving recording" else "Saving last ${minutesText(lastMinutes)}") +
                            "… ${((progress ?: 0f) * 100).toInt()}%",
                        fontWeight = FontWeight.SemiBold,
                    )
                    LinearProgressIndicator(progress = { progress ?: 0f }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = { ClipSaver.cancel() }) { Text("Cancel") }
                }
            }
        } else if (mode == Mode.RECORDING) {
            fun save(m: Int) { lastMinutes = m; ClipSaver.start(context, m) }
            Button(
                onClick = { save(lastMinutes) },
                modifier = Modifier.fillMaxWidth().height(64.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
            ) { Text("Save last ${minutesText(lastMinutes)}", fontSize = 18.sp) }
            // other lengths, also one tap each (the one used becomes the big button's length)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Or save:", color = MaterialTheme.colorScheme.secondary, fontSize = 14.sp, modifier = Modifier.align(Alignment.CenterVertically))
                saveChoices.filter { it != lastMinutes }.forEach { m ->
                    OutlinedButton(onClick = { save(m) }, contentPadding = PaddingValues(horizontal = 12.dp)) {
                        Text("$m min", maxLines = 1, softWrap = false)
                    }
                }
            }
        }

        if (mode == Mode.IDLE) {
            Button(
                onClick = { DashcamService.send(context, DashcamService.ACTION_MANUAL_START) },
                modifier = Modifier.fillMaxWidth().height(64.dp),
            ) { Text("Start recording", fontSize = 18.sp) }
            OutlinedButton(onClick = { DashcamService.send(context, DashcamService.ACTION_START) }, modifier = Modifier.fillMaxWidth()) {
                Text("Start buffering only")
            }
        } else {
            if (manualSince != null) {
                Button(
                    onClick = { DashcamService.send(context, DashcamService.ACTION_MANUAL_STOP) },
                    modifier = Modifier.fillMaxWidth().height(64.dp),
                ) { Text("Stop recording and save", fontSize = 18.sp) }
            } else {
                OutlinedButton(onClick = { DashcamService.send(context, DashcamService.ACTION_MANUAL_START) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Start recording a clip")
                }
            }
            OutlinedButton(onClick = { DashcamService.send(context, DashcamService.ACTION_STOP) }, modifier = Modifier.fillMaxWidth()) {
                Text("Stop")
            }
        }
        Text(
            "When your car connects, a notification (on the phone and in Android Auto) offers to start. " +
                "Recordings that saw Android Auto stop by themselves once it has been gone a while and the car isn't moving.",
            color = MaterialTheme.colorScheme.secondary, fontSize = 13.sp,
        )
    }
}

/** A SurfaceView that the chosen camera's renderer draws into. */
@Composable
private fun PreviewSurface(cam: Cam) {
    val holderState = remember { mutableStateOf<SurfaceHolder?>(null) }
    val size = remember { mutableStateOf(0 to 0) }
    AndroidView(
        factory = { ctx ->
            SurfaceView(ctx).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) = Unit
                    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hgt: Int) {
                        holderState.value = h
                        size.value = w to hgt
                    }
                    override fun surfaceDestroyed(h: SurfaceHolder) {
                        PreviewHub.remove(KEY)   // blocks until the renderer let go of the surface
                        holderState.value = null
                    }
                })
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
    val holder = holderState.value
    val (w, h) = size.value
    DisposableEffect(holder, w, h, cam) {
        if (holder != null && w > 0) PreviewHub.set(KEY, PreviewHub.Target(holder.surface, w, h, cam))
        onDispose { PreviewHub.remove(KEY) }
    }
}

private const val KEY = "phone"

private fun minutesText(m: Int) = if (m == 1) "minute" else "$m minutes"
