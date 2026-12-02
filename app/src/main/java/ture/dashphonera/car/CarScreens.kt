package ture.dashphonera.car

import androidx.annotation.DrawableRes
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import ture.dashphonera.DashState
import ture.dashphonera.DashState.Mode
import ture.dashphonera.DashphoneraApp
import ture.dashphonera.R
import ture.dashphonera.Settings
import ture.dashphonera.record.Cam
import ture.dashphonera.record.ClipSaver
import ture.dashphonera.record.ClipStore
import ture.dashphonera.record.formatDuration
import ture.dashphonera.record.formatSize
import ture.dashphonera.service.DashcamService
import ture.dashphonera.service.Notifications
import java.text.DateFormat

private fun CarContext.icon(@DrawableRes id: Int) = CarIcon.Builder(IconCompat.createWithResource(this, id)).build()

private fun CarContext.action(title: String, @DrawableRes icon: Int, primary: Boolean = false, onClick: () -> Unit) =
    Action.Builder().setTitle(title).setIcon(icon(icon)).setOnClickListener(onClick)
        .apply { if (primary) setFlags(Action.FLAG_PRIMARY) }
        .build()

/**
 * Main car screen: is it recording, and big Save / Start / Stop buttons. Only redrawn when something changes
 * (not a running clock), as Android Auto asks of non-navigation apps.
 */
class StatusScreen(carContext: CarContext) : Screen(carContext) {
    init {
        lifecycleScope.launch {
            combine(DashState.mode, DashState.activeCams, DashState.saving, DashState.autoStopArmed, DashState.autoStopInMs) {
                    m, c, s, armed, stop -> listOf(m, c, s, armed, stop == null)
            }.distinctUntilChanged().collect { invalidate() }
        }
        lifecycleScope.launch { DashState.manualSince.collect { invalidate() } }
        lifecycleScope.launch {
            DashState.messages.collect { CarToast.makeText(carContext, it, CarToast.LENGTH_LONG).show() }
        }
        // The user opened Dashphonera in the car (from the launcher or the "start the dash cam?" notification):
        // that is the request to record.
        if (DashState.mode.value == Mode.IDLE) start()
    }

    private fun start(action: String = DashcamService.ACTION_START) {
        val ok = runCatching { DashcamService.send(carContext, action) }.isSuccess
        if (!ok) {
            Notifications.tapToStart(carContext, "Android only lets the dash cam start while Dashphonera is open.")
            CarToast.makeText(carContext, "Couldn't start from the car screen. Start it on the phone before you drive.",
                CarToast.LENGTH_LONG).show()
        }
    }

    override fun onGetTemplate(): Template = safeTemplate(carContext) { statusTemplate() }

    @Suppress("DEPRECATION")
    private fun statusTemplate(): Template {
        val max = Settings(carContext).bufferMinutes
        val pane = Pane.Builder()
        val strip = ActionStrip.Builder()
            // Android Auto allows only one titled action here: Clips is an icon, Stop (when shown) has the title
            .addAction(Action.Builder().setIcon(carContext.icon(R.drawable.ic_list)).setOnClickListener { screenManager.push(ClipsScreen(carContext)) }.build())
        if (DashState.mode.value == Mode.RECORDING) return recordingGrid(strip)
        pane.addRow(Row.Builder().setTitle("Not recording").addText("Start buffers the last $max minutes, ready to save")
            .setImage(carContext.icon(R.drawable.ic_stop)).build())
        pane.addRow(Row.Builder().setTitle("Saved clips").addText("${ClipStore.clips.value.size} on the phone").build())
        pane.addAction(carContext.action("Start", R.drawable.ic_record, primary = true) { start() })
        pane.addAction(carContext.action("Record", R.drawable.ic_record) { start(DashcamService.ACTION_MANUAL_START) })
        return PaneTemplate.Builder(pane.build())
            .setTitle("Dashphonera")
            .setHeaderAction(Action.APP_ICON)
            .setActionStrip(strip.build())
            .build()
    }
}

/**
 * Builds a template, and if Android Auto's rules reject it (an IllegalArgumentException from the builders), shows
 * a plain message instead of letting the whole app crash on the car screen.
 */
/**
 * While recording: a grid with one big tile per save length (the same lengths as the phone app, the one used last
 * marked), or a Cancel tile while a clip is being saved. Clips and Stop sit in the corner.
 */
private fun Screen.recordingGrid(strip: ActionStrip.Builder): Template {
    val settings = Settings(carContext)
    val last = settings.defaultSaveMinutes
    val items = ItemList.Builder()
    if (DashState.saving.value) {
        items.addItem(
            GridItem.Builder().setTitle("Saving…").setText("Tap to cancel")
                .setImage(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_stop)).build(), GridItem.IMAGE_TYPE_ICON)
                .setOnClickListener { ClipSaver.cancel() }.build()
        )
    } else {
        for (m in settings.saveChoices) {
            items.addItem(
                GridItem.Builder().setTitle("Save $m min")
                    .apply { if (m == last) setText("Last used") else if (m == settings.bufferMinutes) setText("Whole buffer") }
                    .setImage(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_save)).build(), GridItem.IMAGE_TYPE_ICON)
                    .setOnClickListener { ClipSaver.start(carContext, m) }.build()
            )
        }
    }
    val manual = DashState.manualSince.value != null
    items.addItem(
        GridItem.Builder()
            .setTitle(if (manual) "Stop recording" else "Start recording")
            .setText(if (manual) "Saves a clip" else "Until you stop")
            .setImage(CarIcon.Builder(IconCompat.createWithResource(carContext,
                if (manual) R.drawable.ic_stop else R.drawable.ic_record)).build(), GridItem.IMAGE_TYPE_ICON)
            .setOnClickListener {
                runCatching { DashcamService.send(carContext,
                    if (manual) DashcamService.ACTION_MANUAL_STOP else DashcamService.ACTION_MANUAL_START) }
            }.build()
    )
    strip.addAction(Action.Builder().setTitle("Stop").setOnClickListener {
        runCatching { DashcamService.send(carContext, DashcamService.ACTION_STOP) }
    }.build())
    val since = DateFormat.getTimeInstance(DateFormat.SHORT).format(DashState.recordingSince.value)
    val stopping = when {
        DashState.autoStopInMs.value != null -> " · stopping soon"
        DashState.autoStopArmed.value -> ""
        else -> " · runs until Stop"
    }
    @Suppress("DEPRECATION")
    return GridTemplate.Builder()
        .setTitle(if (manual) "Recording since $since" else "Buffering since $since$stopping")
        .setHeaderAction(Action.APP_ICON)
        .setSingleList(items.build())
        .setActionStrip(strip.build())
        .build()
}

internal fun safeTemplate(carContext: CarContext, build: () -> Template): Template = try {
    build()
} catch (e: IllegalArgumentException) {
    android.util.Log.e("CarScreens", "template rejected", e)
    androidx.car.app.model.MessageTemplate.Builder("Something on this screen couldn\u2019t be shown. Use Dashphonera on the phone.")
        .setTitle("Dashphonera")
        .setHeaderAction(Action.APP_ICON)
        .build()
}

/** The saved clips, as a list. They're watched on the phone (no video in the car). */
class ClipsScreen(carContext: CarContext) : Screen(carContext) {
    init {
        ClipStore.refresh(carContext)
        lifecycleScope.launch { ClipStore.clips.collect { invalidate() } }
    }

    @Suppress("DEPRECATION")
    override fun onGetTemplate(): Template {
        val limit = runCatching {
            carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(6)
        val list = ItemList.Builder().setNoItemsMessage("No saved clips yet")
        for (clip in ClipStore.clips.value.take(limit)) {
            val main = clip.files[Cam.ROAD] ?: clip.files.values.first()
            list.addItem(
                Row.Builder()
                    .setTitle(clip.title)
                    .addText("${formatDuration(ClipStore.durationMs(main))} · " +
                        "${clip.files.keys.joinToString(" + ") { it.label }} · ${formatSize(clip.sizeBytes)}")
                    .build()
            )
        }
        return ListTemplate.Builder()
            .setTitle("Saved clips · watch on the phone")
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}
