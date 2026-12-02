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
        lifecycleScope.launch {
            DashState.messages.collect { CarToast.makeText(carContext, it, CarToast.LENGTH_LONG).show() }
        }
        // The user opened Dashphonera in the car (from the launcher or the "start the dash cam?" notification):
        // that is the request to record.
        if (DashState.mode.value == Mode.IDLE) start()
    }

    private fun start() {
        val ok = runCatching { DashcamService.send(carContext, DashcamService.ACTION_START) }.isSuccess
        if (!ok) {
            Notifications.tapToStart(carContext, "Android only lets the dash cam start while Dashphonera is open.")
            CarToast.makeText(carContext, "Couldn't start from the car screen. Start it on the phone before you drive.",
                CarToast.LENGTH_LONG).show()
        }
    }

    override fun onGetTemplate(): Template = safeTemplate(carContext) { statusTemplate() }

    @Suppress("DEPRECATION")
    private fun statusTemplate(): Template {
        val default = Settings(carContext).defaultSaveMinutes
        val max = Settings(carContext).bufferMinutes
        val saving = DashState.saving.value
        val pane = Pane.Builder()
        val strip = ActionStrip.Builder()
            // Android Auto allows only one titled action here: Clips is an icon, Stop (when shown) has the title
            .addAction(Action.Builder().setIcon(carContext.icon(R.drawable.ic_list)).setOnClickListener { screenManager.push(ClipsScreen(carContext)) }.build())
        if (DashState.mode.value == Mode.RECORDING) {
            val since = DateFormat.getTimeInstance(DateFormat.SHORT).format(DashState.recordingSince.value)
            val cams = DashState.activeCams.value.joinToString(" + ") { it.label }
            pane.addRow(Row.Builder().setTitle("Buffering since $since")
                .addText("$cams · nothing is kept until you Save (up to $max min back)")
                .setImage(carContext.icon(R.drawable.ic_record)).build())
            val stopping = when {
                DashState.autoStopInMs.value != null -> "Android Auto was gone: stopping soon unless you drive on"
                DashState.autoStopArmed.value -> "By itself after Android Auto disconnects"
                else -> "Started on the phone: runs until you press Stop"
            }
            pane.addRow(Row.Builder().setTitle("Stops").addText(stopping).build())
            if (saving) {
                pane.addAction(carContext.action("Cancel saving", R.drawable.ic_stop, primary = true) { ClipSaver.cancel() })
            } else {
                // one tap for the length used last time, one for the whole buffer
                pane.addAction(carContext.action("Save $default min", R.drawable.ic_save, primary = true) {
                    ClipSaver.start(carContext, default)
                })
                if (default < max) {
                    pane.addAction(carContext.action("Save $max min", R.drawable.ic_save) { ClipSaver.start(carContext, max) })
                }
            }
            strip.addAction(Action.Builder().setTitle("Stop").setOnClickListener {
                runCatching { DashcamService.send(carContext, DashcamService.ACTION_STOP) }
            }.build())
        } else {
            pane.addRow(Row.Builder().setTitle("Not recording").addText("Start buffers the last $max minutes, ready to save")
                .setImage(carContext.icon(R.drawable.ic_stop)).build())
            pane.addRow(Row.Builder().setTitle("Saved clips").addText("${ClipStore.clips.value.size} on the phone").build())
            pane.addAction(carContext.action("Start", R.drawable.ic_record, primary = true) { start() })
        }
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
