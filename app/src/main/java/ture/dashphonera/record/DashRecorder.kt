package ture.dashphonera.record

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.os.PowerManager
import android.util.Log
import android.util.Size
import androidx.core.content.ContextCompat
import ture.dashphonera.Mount
import ture.dashphonera.Resolution
import ture.dashphonera.Settings
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * The dash cam itself: one pipeline per camera (camera → GL → H.264 → 1-minute MP4 segments) plus one microphone
 * shared by both. The segments form a rolling buffer of the last [Settings.bufferMinutes] minutes.
 */
class DashRecorder(private val context: Context, private val settings: Settings) {

    private class Pipeline(
        val cam: Cam,
        val writer: SegmentWriter,
        val encoder: VideoEncoder,
        val renderer: CameraRenderer,
        val camera: CameraSource,
        @Volatile var targetFps: Int,
        /** The camera's fastest frame rate. */
        val targetFpsCap: Int,
    ) {
        fun stop() {
            camera.close()
            renderer.release()
            encoder.stop()
            writer.close()
        }
    }

    /** While true (a manual recording is running) nothing is deleted from the buffer, however old. */
    @Volatile var holdBuffer = false

    private val pipelines = mutableListOf<Pipeline>()
    private var audio: AudioEncoder? = null
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private val thermalExecutor = Executors.newSingleThreadExecutor()
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null

    /** [aspects]: width / height of each camera's recorded picture (portrait recordings are below 1). */
    data class Started(val cams: List<Cam>, val notice: String?, val aspects: Map<Cam, Float>)
    private val aspects = mutableMapOf<Cam, Float>()

    /**
     * Starts recording. [onProblem] reports camera trouble (null = fine again), [onHeat] says when frame rates are
     * lowered because the phone is hot (null = back to normal).
     */
    fun start(onProblem: (String?) -> Unit, onHeat: (String?) -> Unit): Started {
        val manager = context.getSystemService(CameraManager::class.java)
        val choice = CameraSelection.choose(manager, settings.recordCabin, settings.roadLens)
        val notices = mutableListOf<String>()
        if (settings.recordCabin && choice.cabinId == null) notices += "This phone can't run both cameras at once: recording the road only."
        choice.lensNote?.let { notices += it }

        val mount = settings.mount
        val degrees = if (mount == Mount.AUTO) {
            MountDetector.detectDegrees(context) ?: Mount.LANDSCAPE_LEFT.displayDegrees.also {
                notices += "Couldn't tell how the phone is mounted (lying flat?): recording in landscape."
            }
        } else mount.displayDegrees

        val micOk = settings.recordAudio &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        audio = if (micOk) runCatching { AudioEncoder() }.onFailure { Log.w(TAG, "audio", it) }.getOrNull() else null
        if (settings.recordAudio && audio == null) notices += "Recording without sound (microphone not available)."

        val keepMs = { if (holdBuffer) Long.MAX_VALUE / 4 else TimeUnit.MINUTES.toMillis(settings.bufferMinutes + 2L) }
        val both = choice.roadId != null && choice.cabinId != null
        fun limit(r: Resolution, cam: Cam): Resolution {
            val max = Resolution.MAX_WITH_BOTH_CAMERAS
            if (!both || r.ordinal <= max.ordinal) return r
            notices += "${cam.label} camera: ${r.label} needs the cabin camera off; recording at ${max.label}."
            return max
        }
        val plan = listOfNotNull(
            choice.roadId?.let { Spec(Cam.ROAD, it, limit(settings.roadResolution, Cam.ROAD)) },
            choice.cabinId?.let { Spec(Cam.CABIN, it, limit(settings.cabinResolution, Cam.CABIN)) },
        )
        for (spec in plan) {
            try {
                val chars = manager.getCameraCharacteristics(spec.cameraId)
                val stream = CameraSelection.pickSize(chars, Size(spec.resolution.width, spec.resolution.height)) { w, h ->
                    VideoEncoder.supports(w, h)
                }
                if (abs(stream.height - spec.resolution.height) > spec.resolution.height / 10)
                    notices += "${spec.cam.label} camera: no ${spec.resolution.label} on this phone; recording at ${stream.width}x${stream.height}."
                val upright = CameraSelection.uprightSize(chars, stream)
                val rotation = CameraSelection.extraRotation(chars, degrees)
                val sideways = rotation % 180 != 0
                val outW = (if (sideways) upright.height else upright.width) and 1.inv()
                val outH = (if (sideways) upright.width else upright.height) and 1.inv()
                val wantedFps = if (spec.cam == Cam.ROAD) settings.roadFps else settings.cabinFps
                val maxFps = CameraSelection.maxFps(chars)
                if (wantedFps > maxFps) notices += "${spec.cam.label} camera: $wantedFps fps isn't possible here; recording at up to $maxFps fps."
                val fps = minOf(fpsFor(spec.cam, ThermalLevel.NORMAL), maxFps)
                val bitrate = Resolution.bitrate(outW, outH, minOf(wantedFps, maxFps))
                val writer = SegmentWriter(Storage.bufferDir(context, spec.cam), SEGMENT_US, keepMs, audio != null)
                val encoder = VideoEncoder(outW, outH, bitrate, fps, writer)
                val renderer = CameraRenderer(
                    spec.cam, stream.width, stream.height, rotation, CameraSelection.texturesMirrored(chars),
                    encoder.inputSurface, outW, outH, CameraSelection.timestampConverter(chars),
                )
                val camSurface = renderer.start()
                val source = CameraSource(manager, spec.cameraId, camSurface, fps, if (spec.cam == Cam.ROAD) choice.roadZoom else null) { p -> onProblem(p?.let { "${spec.cam.label}: $it" }) }
                pipelines += Pipeline(spec.cam, writer, encoder, renderer, source, fps, maxFps)
                aspects[spec.cam] = outW.toFloat() / outH
                audio?.sinks?.add(writer)
                source.open()
            } catch (e: Exception) {
                Log.e(TAG, "pipeline ${spec.cam.key}", e)
                notices += "${spec.cam.label} camera failed to start: ${e.message}"
            }
        }
        if (pipelines.isEmpty()) {
            stop()
            error(notices.lastOrNull() ?: "No camera found")
        }
        audio?.start()
        watchHeat(onHeat)
        return Started(pipelines.map { it.cam }, notices.joinToString("\n").ifEmpty { null }, aspects.toMap())
    }

    private data class Spec(val cam: Cam, val cameraId: String, val resolution: Resolution)

    private enum class ThermalLevel { NORMAL, WARM, HOT }

    /** The frame rates from Settings; about 3/4 of them when the phone is warm and half when it is hot. */
    private fun fpsFor(cam: Cam, level: ThermalLevel): Int {
        val chosen = if (cam == Cam.ROAD) settings.roadFps else settings.cabinFps
        if (!settings.coolDownWhenHot) return chosen
        return when (level) {
            ThermalLevel.NORMAL -> chosen
            ThermalLevel.WARM -> maxOf(5, chosen * 3 / 4)
            ThermalLevel.HOT -> maxOf(5, chosen / 2)
        }
    }

    private fun watchHeat(onHeat: (String?) -> Unit) {
        val l = PowerManager.OnThermalStatusChangedListener { status ->
            val level = when {
                status >= PowerManager.THERMAL_STATUS_SEVERE -> ThermalLevel.HOT
                status >= PowerManager.THERMAL_STATUS_MODERATE -> ThermalLevel.WARM
                else -> ThermalLevel.NORMAL
            }
            Log.i(TAG, "thermal status $status -> $level")
            pipelines.forEach { p ->
                val f = minOf(fpsFor(p.cam, level), p.targetFpsCap)
                p.targetFps = f
                p.camera.setFps(f)
            }
            onHeat(when {
                !settings.coolDownWhenHot -> if (level == ThermalLevel.NORMAL) null else "Phone is hot. Lower frame rates (Settings) would help it cool down."
                level == ThermalLevel.NORMAL -> null
                level == ThermalLevel.WARM -> "Phone is warm: recording at a lower frame rate to cool down."
                else -> "Phone is hot: recording at a much lower frame rate. Keep it out of the sun and away from vents."
            })
        }
        thermalListener = l
        powerManager.addThermalStatusListener(thermalExecutor, l)   // also reports the current status right away
    }

    /** Counters for the performance readout: frames drawn, time spent drawing, current target frame rate. */
    data class CamStats(val cam: Cam, val frames: Long, val drawNanos: Long, val targetFps: Int)

    fun stats(): List<CamStats> = pipelines.toList().map { CamStats(it.cam, it.renderer.framesDrawn, it.renderer.drawNanos, it.targetFps) }

    /** Finishes the current segment of every camera so a save includes the very latest footage. */
    fun finishCurrentSegments(timeoutMs: Long) {
        val latches = pipelines.map { it.writer.requestRotation() }
        val deadline = System.currentTimeMillis() + timeoutMs
        latches.forEach { it.await(maxOf(0, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS) }
    }

    fun stop() {
        thermalListener?.let { runCatching { powerManager.removeThermalStatusListener(it) } }
        thermalListener = null
        thermalExecutor.shutdown()
        pipelines.forEach { runCatching { it.stop() }.onFailure { e -> Log.w(TAG, "stop", e) } }
        pipelines.clear()
        audio?.let { runCatching { it.stop() } }
        audio = null
    }

    companion object {
        private const val TAG = "DashRecorder"
        val SEGMENT_US: Long = TimeUnit.SECONDS.toMicros(60)
    }
}
