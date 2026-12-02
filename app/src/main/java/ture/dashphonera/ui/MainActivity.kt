package ture.dashphonera.ui

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ture.dashphonera.DashState
import ture.dashphonera.R
import ture.dashphonera.record.Clip
import ture.dashphonera.record.ClipStore
import ture.dashphonera.service.DashcamService

class MainActivity : ComponentActivity() {
    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionsVersion.value++
    }
    /** Bumped whenever permissions may have changed, so the setup checklist refreshes. */
    val permissionsVersion = mutableStateOf(0)

    fun requestPermissions() = permissionRequest.launch(PERMISSIONS)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && !hasPermissions(this, PERMISSIONS)) requestPermissions()
        if (savedInstanceState == null) handleStartRequest(intent)
        setContent {
            MaterialTheme(colorScheme = Colors) { App(this) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleStartRequest(intent)
    }

    /** "Start recording" tapped in a notification: start now, while Dashphonera is open, as Android requires. */
    private fun handleStartRequest(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_START_RECORDING, false) != true) return
        intent.removeExtra(EXTRA_START_RECORDING)
        if (DashState.mode.value == DashState.Mode.IDLE) DashcamService.send(this, DashcamService.ACTION_START)
    }

    override fun onResume() {
        super.onResume()
        permissionsVersion.value++
        ClipStore.refresh(this)
    }

    companion object {
        const val EXTRA_START_RECORDING = "start_recording"
        val PERMISSIONS = arrayOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
    }
}

private val Colors = darkColorScheme(
    primary = Color(0xFFE5484D),
    onPrimary = Color.White,
    secondary = Color(0xFF8B93A7),
    background = Color(0xFF0F1115),
    surface = Color(0xFF0F1115),
    surfaceVariant = Color(0xFF1B1F27),
    surfaceContainer = Color(0xFF161A21),
)

private enum class Tab(val label: String, val icon: Int) {
    LIVE("Dash cam", R.drawable.ic_record),
    CLIPS("Clips", R.drawable.ic_list),
    SETUP("Settings", R.drawable.ic_switch),
}

@Composable
private fun App(activity: MainActivity) {
    var tab by rememberSaveable { mutableStateOf(Tab.LIVE) }
    var openClipId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        DashState.messages.collect { Toast.makeText(activity, it, Toast.LENGTH_SHORT).show() }
    }

    val clips by ClipStore.clips.collectAsStateWithLifecycle()
    val openClip: Clip? = openClipId?.let { id -> clips.firstOrNull { it.id == id } }
    if (openClip != null) {
        BackHandler { openClipId = null }
        ClipPlayerScreen(openClip, onClose = { openClipId = null })
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t },
                        icon = { Icon(painterResource(t.icon), contentDescription = null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            when (tab) {
                Tab.LIVE -> LiveScreen()
                Tab.CLIPS -> ClipsScreen(onOpen = { openClipId = it.id })
                Tab.SETUP -> SettingsScreen(activity)
            }
        }
    }
}
