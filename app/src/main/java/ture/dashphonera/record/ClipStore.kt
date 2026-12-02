package ture.dashphonera.record

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/**
 * A saved clip: a folder with one MP4 per camera (road.mp4, cabin.mp4). [startMs] is when each file's first frame
 * was filmed (wall clock), to line the cameras up; older clips may not have it.
 */
data class Clip(val dir: File, val savedAt: Long, val files: Map<Cam, File>, val startMs: Map<Cam, Long> = emptyMap()) {
    /** How far [cam]'s video is ahead of [ref]'s: [cam] position = [ref] position + this (ms). */
    fun offsetMs(cam: Cam, ref: Cam): Long {
        val a = startMs[ref] ?: return 0
        val b = startMs[cam] ?: return 0
        return a - b
    }

    val id: String get() = dir.name
    val sizeBytes: Long get() = files.values.sumOf { it.length() }
    val title: String get() = SimpleDateFormat("EEE d MMM yyyy, HH:mm:ss", Locale.getDefault()).format(savedAt)
}

object ClipStore {
    val clips = MutableStateFlow<List<Clip>>(emptyList())
    private val durations = ConcurrentHashMap<String, Long>()
    private val nameFormat = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)

    fun refresh(context: Context) {
        val dirs = Storage.clipsDir(context).listFiles { f -> f.isDirectory && !f.name.startsWith(".") }.orEmpty()
        clips.value = dirs.mapNotNull { d ->
            val files = Cam.entries.mapNotNull { c -> File(d, "${c.key}.mp4").takeIf { it.exists() }?.let { c to it } }.toMap()
            if (files.isEmpty()) return@mapNotNull null
            val at = runCatching { nameFormat.parse(d.name)!!.time }.getOrDefault(d.lastModified())
            Clip(d, at, files, readStarts(d))
        }.sortedByDescending { it.savedAt }
    }

    fun delete(context: Context, clip: Clip) = delete(context, listOf(clip))

    fun delete(context: Context, toDelete: Collection<Clip>) {
        toDelete.forEach { it.dir.deleteRecursively() }
        refresh(context)
    }

    private const val STARTS = "sync.properties"

    fun writeStarts(dir: File, starts: Map<Cam, Long>) {
        val p = Properties()
        starts.forEach { (cam, ms) -> p.setProperty(cam.key, ms.toString()) }
        runCatching { File(dir, STARTS).outputStream().use { p.store(it, "first-frame wall clock (ms) per camera") } }
    }

    private fun readStarts(dir: File): Map<Cam, Long> = runCatching {
        val p = Properties().apply { File(dir, STARTS).inputStream().use { load(it) } }
        Cam.entries.mapNotNull { c -> p.getProperty(c.key)?.toLongOrNull()?.let { c to it } }.toMap()
    }.getOrDefault(emptyMap())

    /** Length of a video in ms (cached; reads the file the first time). */
    fun durationMs(file: File): Long = durations.getOrPut(file.path) {
        runCatching {
            MediaMetadataRetriever().use { it.setDataSource(file.path); it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() }
        }.getOrDefault(0L)
    }

    /** Copies one video into the phone's gallery (Movies/Dashphonera). */
    fun exportFileToGallery(context: Context, file: File, name: String): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Dashphonera")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return false
        resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        return true
    }

    /** Copies the clip's videos into the phone's gallery (Movies/Dashphonera). Returns how many were copied. */
    fun exportToGallery(context: Context, clip: Clip): Int {
        var n = 0
        for ((cam, file) in clip.files) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "Dashphonera_${clip.id}_${cam.key}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Dashphonera")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: continue
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            n++
        }
        return n
    }
}

fun formatDuration(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    else -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
}
