package ture.dashphonera.ui

import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ture.dashphonera.record.Cam
import ture.dashphonera.record.Clip
import ture.dashphonera.record.ClipStore
import ture.dashphonera.record.ClipPlace
import ture.dashphonera.record.formatDuration
import ture.dashphonera.record.formatSize
import java.io.File

/** The saved clips. Tap to watch; long-press (or "Select") to pick several and delete them together. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ClipsScreen(onOpen: (Clip) -> Unit) {
    val context = LocalContext.current
    val clips by ClipStore.clips.collectAsStateWithLifecycle()
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(setOf<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }

    fun exitSelection() { selecting = false; selected = emptySet() }
    BackHandler(enabled = selecting) { exitSelection() }

    if (clips.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Text("No saved clips yet.\nPress Save while buffering, on the phone or in Android Auto.",
                color = MaterialTheme.colorScheme.secondary)
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selecting) {
                Text("${selected.size} selected", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                TextButton(onClick = { selected = if (selected.size == clips.size) emptySet() else clips.map { it.id }.toSet() }) {
                    Text(if (selected.size == clips.size) "None" else "All")
                }
                TextButton(onClick = { confirmDelete = true }, enabled = selected.isNotEmpty()) { Text("Delete") }
                TextButton(onClick = { exitSelection() }) { Text("Cancel") }
            } else {
                val total = formatSize(clips.sumOf { it.sizeBytes })
                Text("${clips.size} clips · $total", color = MaterialTheme.colorScheme.secondary, modifier = Modifier.weight(1f))
                TextButton(onClick = { selecting = true }) { Text("Select") }
            }
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(clips, key = { it.id }) { clip ->
                val isSelected = clip.id in selected
                fun toggle() { selected = if (isSelected) selected - clip.id else selected + clip.id }
                ClipCard(
                    clip, selecting, isSelected,
                    onClick = { if (selecting) toggle() else onOpen(clip) },
                    onLongClick = { if (!selecting) selecting = true; toggle() },
                )
            }
        }
    }

    if (confirmDelete) {
        val chosen = clips.filter { it.id in selected }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (chosen.size == 1) "Delete this clip?" else "Delete ${chosen.size} clips?") },
            text = { Text("${formatSize(chosen.sumOf { it.sizeBytes })} is freed. Copies saved to the gallery stay.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    ClipStore.delete(context, chosen)
                    exitSelection()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClipCard(clip: Clip, selecting: Boolean, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val main = clip.files[Cam.ROAD] ?: clip.files.values.first()
    val info by produceState<Pair<Bitmap?, Long>?>(null, main) {
        value = withContext(Dispatchers.IO) { thumbnail(main) to ClipStore.durationMs(main) }
    }
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surfaceVariant,
        ),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selecting) Checkbox(checked = selected, onCheckedChange = { onClick() })
            Box(Modifier.width(128.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Color.Black)) {
                info?.first?.let {
                    Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
            Spacer(Modifier.width(12.dp))
            Column {
                val context = LocalContext.current
                val place by produceState(ClipPlace.cached(clip)?.ifEmpty { null }, clip.id) { value = ClipPlace.lookup(context, clip) }
                Text(place ?: clip.title, fontWeight = FontWeight.SemiBold)
                if (place != null) Text(clip.title, fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary)
                val dur = info?.second?.let { formatDuration(it) } ?: "…"
                Text("$dur · ${clip.files.keys.joinToString(" + ") { it.label }} · ${formatSize(clip.sizeBytes)}",
                    color = MaterialTheme.colorScheme.secondary, fontSize = 13.sp)
            }
        }
    }
}

private val thumbs = LruCache<String, Bitmap>(40)

private fun thumbnail(file: File): Bitmap? {
    thumbs.get(file.path)?.let { return it }
    return runCatching {
        MediaMetadataRetriever().use { r ->
            r.setDataSource(file.path)
            r.getScaledFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 180)
        }
    }.getOrNull()?.also { thumbs.put(file.path, it) }
}

/** Shares a video file through the system share sheet. */
fun shareVideo(context: android.content.Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Share clip"))
}

fun toast(context: android.content.Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
