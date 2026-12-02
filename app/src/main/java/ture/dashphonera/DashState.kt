package ture.dashphonera

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import ture.dashphonera.record.Cam
import ture.dashphonera.record.DashRecorder

/** App-wide live state shared by the service, the phone UI and the Android Auto screens. */
object DashState {
    /** RECORDING always means the rolling buffer: only the last few minutes are kept until Save is pressed. */
    enum class Mode { IDLE, RECORDING }

    val mode = MutableStateFlow(Mode.IDLE)
    val recordingSince = MutableStateFlow(0L)
    val activeCams = MutableStateFlow<List<Cam>>(emptyList())
    /** Width / height of what each camera records, so live views can take the same shape. */
    val camAspects = MutableStateFlow<Map<Cam, Float>>(emptyMap())
    val carConnected = MutableStateFlow(false)
    /** Time left before the automatic stop, or null when no countdown is running. */
    val autoStopInMs = MutableStateFlow<Long?>(null)
    /** True when this recording stops by itself (it saw Android Auto); false = runs until Stop is pressed. */
    val autoStopArmed = MutableStateFlow(false)
    /** Set while frame rates are lowered because the phone is hot. */
    val heatNotice = MutableStateFlow<String?>(null)
    val speedKmh = MutableStateFlow<Float?>(null)
    val saving = MutableStateFlow(false)
    /** True while the clip being saved is a manual recording (not "the last N minutes"). */
    val savingManual = MutableStateFlow(false)
    /** When the user pressed "Start recording" (a manual clip that runs until they press Stop), else null. */
    val manualSince = MutableStateFlow<Long?>(null)
    /** 0..1 while a clip is being saved, null otherwise. */
    val saveProgress = MutableStateFlow<Float?>(null)
    /** Something the user should know about the current recording (e.g. only one camera supported). */
    val notice = MutableStateFlow<String?>(null)
    /** Short one-off messages ("Clip saved") for toasts on the phone and in the car. */
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    @Volatile var recorder: DashRecorder? = null
}
