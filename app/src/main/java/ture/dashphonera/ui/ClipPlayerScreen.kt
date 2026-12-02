package ture.dashphonera.ui
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.runtime.produceState
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import ture.dashphonera.record.AudioPeaks
import ture.dashphonera.record.ClipLayout
import ture.dashphonera.record.Minimap
import androidx.compose.runtime.mutableIntStateOf
import ture.dashphonera.record.SpeedLog
import ture.dashphonera.record.SpeedSample
import ture.dashphonera.record.Speedo
import kotlin.math.roundToInt
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.positionChanged

import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ture.dashphonera.R
import ture.dashphonera.record.Cam
import ture.dashphonera.record.Clip
import ture.dashphonera.record.ClipExporter
import ture.dashphonera.record.ClipStore
import ture.dashphonera.record.formatDuration
import kotlin.math.abs

/**
 * Both cameras of a clip, playing together and kept in sync. The first camera (road) is the clock and the sound;
 * the other follows it. Switching what is shown never restarts playback.
 */
private class DualPlayer(val clip: Clip) {
    val master: Cam = if (Cam.ROAD in clip.files) Cam.ROAD else clip.files.keys.first()
    val players: Map<Cam, MediaPlayer> = clip.files.mapValues { MediaPlayer() }
    val videoSize = mutableStateMapOf<Cam, Pair<Int, Int>>()
    var durationMs by mutableLongStateOf(0L)
    var positionMs by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
    private val prepared = mutableSetOf<Cam>()
    private val offset = clip.files.keys.associateWith { clip.offsetMs(it, master) }

    init {
        for ((cam, p) in players) {
            p.setDataSource(clip.files.getValue(cam).path)
            if (cam != master) p.setVolume(0f, 0f)   // one soundtrack (both files carry the same microphone)
            p.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) videoSize[cam] = w to h }
            p.setOnPreparedListener {
                prepared += cam
                if (cam == master) durationMs = it.duration.toLong()
                if (prepared.size == players.size) play()
            }
            if (cam == master) p.setOnCompletionListener { pauseAll(); positionMs = durationMs }
            p.prepareAsync()
        }
    }

    fun setSurface(cam: Cam, s: Surface?) = runCatching { players[cam]?.setSurface(s) }

    private fun expected(cam: Cam, masterPos: Long) = masterPos + (offset[cam] ?: 0)

    fun play() {
        if (prepared.size < players.size) return
        if (positionMs >= durationMs - 100) seekTo(0)
        val pos = players.getValue(master).currentPosition.toLong()
        for ((cam, p) in players) {
            if (cam != master) p.seekTo(expected(cam, pos).coerceAtLeast(0), MediaPlayer.SEEK_CLOSEST)
            p.start()
        }
        playing = true
    }

    fun pauseAll() {
        players.values.forEach { runCatching { if (it.isPlaying) it.pause() } }
        playing = false
    }

    fun seekTo(ms: Long) {
        if (prepared.size < players.size) return
        for ((cam, p) in players) p.seekTo(expected(cam, ms).coerceAtLeast(0), MediaPlayer.SEEK_CLOSEST)
        positionMs = ms
    }

    /** Called a few times a second: updates the position and pulls the other camera back in line if it drifted. */
    fun tick() {
        if (prepared.size < players.size) return
        val pos = players.getValue(master).currentPosition.toLong()
        positionMs = pos
        if (!playing) return
        for ((cam, p) in players) {
            if (cam == master) continue
            val want = expected(cam, pos)
            if (want < 0 || want > p.duration) continue
            if (abs(p.currentPosition - want) > 200) p.seekTo(want, MediaPlayer.SEEK_CLOSEST)
            if (!p.isPlaying) p.start()
        }
    }

    fun release() = players.values.forEach { runCatching { it.release() } }
}

/**
 * The player shows exactly what Export will make (same layout maths: ClipLayout). Set it up while watching:
 * layout buttons, drag the face cam / speedometer to a corner, tap a picture to swap cameras, trim on the timeline.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ClipPlayerScreen(clip: Clip, onClose: () -> Unit) {
    val context = LocalContext.current
    val player = remember(clip.id) { DualPlayer(clip) }
    DisposableEffect(player) { onDispose { player.release() } }
    LaunchedEffect(player) { while (true) { player.tick(); delay(200) } }

    val both = clip.files.size > 1
    // the layout carries over from the last clip you watched (PlayerLook); trimming is per clip
    val look = remember { PlayerLook(context) }
    var layout by rememberSaveable(clip.id) { mutableStateOf(if (both) look.layout else ClipExporter.Layout.SINGLE) }
    var split by rememberSaveable(clip.id) { mutableStateOf(look.split) }
    var splitAspect by rememberSaveable(clip.id) { mutableStateOf(look.splitAspect) }
    var big by rememberSaveable(clip.id) { mutableStateOf(look.big.takeIf { it in clip.files } ?: player.master) }
    var corner by rememberSaveable(clip.id) { mutableStateOf(look.faceCorner) }
    var speedoCorner by rememberSaveable(clip.id) { mutableStateOf(look.speedoCorner) }
    var showExport by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    fun swap() { if (both) big = clip.files.keys.first { it != big } }

    // GPS: speed track, speedometer, route map
    val track = remember(clip.id) { SpeedLog.forClip(clip) }
    val t0 = clip.startMs[player.master]
    val hasSpeed = track.isNotEmpty() && t0 != null
    val hasRoute = hasSpeed && track.count { it.lat != null } >= 2
    var speedo by rememberSaveable(clip.id) { mutableStateOf(hasSpeed && look.speedo) }
    // minimap: on by default when the clip has a route; tap it to switch follow / whole route
    var minimap by rememberSaveable(clip.id) { mutableStateOf(hasRoute && look.minimap) }
    var minimapCorner by rememberSaveable(clip.id) { mutableStateOf(look.minimapCorner) }
    var minimapFollow by rememberSaveable(clip.id) { mutableStateOf(look.minimapFollow) }
    // pinch to resize: relative to the normal size
    var faceScale by rememberSaveable(clip.id) { mutableStateOf(look.faceScale) }
    var speedoScale by rememberSaveable(clip.id) { mutableStateOf(look.speedoScale) }
    var minimapScale by rememberSaveable(clip.id) { mutableStateOf(look.minimapScale) }
    fun resized(v: Float, by: Float) = (v * by).coerceIn(0.5f, 2.2f)
    // tap a face cam / speedometer / minimap to select it: resize handle + actions
    var selected by remember { mutableStateOf<Int?>(null) }
    fun scaleOf(i: Int) = when (i) { 0 -> faceScale; 1 -> speedoScale; else -> minimapScale }
    fun setScale(i: Int, v: Float) { val c = v.coerceIn(0.5f, 2.2f); when (i) { 0 -> faceScale = c; 1 -> speedoScale = c; else -> minimapScale = c } }
    // Back deselects a selected item first; otherwise it leaves the clip (the timeline and the floating items
    // keep the edge swipe for themselves, so dragging near the edge doesn't trigger it).
    BackHandler(enabled = selected != null) { selected = null }
    val route = remember(track) { track.mapNotNull { s -> s.lat?.let { la -> s.lon?.let { lo -> la to lo } } } }

    // the part to export (player time, ms); null = from the start / to the end
    var inMs by rememberSaveable(clip.id) { mutableStateOf<Long?>(null) }
    var outMs by rememberSaveable(clip.id) { mutableStateOf<Long?>(null) }

    // Face cam, speedometer and minimap each take a corner; dropping one on a taken corner swaps the two.
    fun setCorner(item: Int, c: ClipExporter.Corner) = when (item) { 0 -> corner = c; 1 -> speedoCorner = c; else -> minimapCorner = c }
    fun place(item: Int, c: ClipExporter.Corner) {
        val shown = buildMap {
            if (layout == ClipExporter.Layout.PIP && both) put(0, corner)
            if (speedo && hasSpeed) put(1, speedoCorner)
            if (minimap && hasRoute) put(2, minimapCorner)
        }
        val old = shown[item] ?: return
        shown.entries.firstOrNull { it.key != item && it.value == c }?.let { setCorner(it.key, old) }
        setCorner(item, c)
    }
    fun placeFaceCam(c: ClipExporter.Corner) = place(0, c)
    fun placeSpeedo(c: ClipExporter.Corner) = place(1, c)
    val options = ClipExporter.Options(
        if (both) layout else ClipExporter.Layout.SINGLE, big, corner, speedo && hasSpeed, inMs, outMs, speedoCorner, split, splitAspect,
        minimap && hasRoute, minimapCorner, minimapFollow, faceScale, speedoScale, minimapScale,
    )
    val density = LocalDensity.current
    LaunchedEffect(layout, split, splitAspect, big, corner, speedoCorner, minimapCorner, minimapFollow, faceScale, speedoScale, minimapScale, speedo, minimap) {
        if (both) { look.layout = layout; look.big = big }
        look.split = split; look.splitAspect = splitAspect
        look.faceCorner = corner; look.speedoCorner = speedoCorner; look.minimapCorner = minimapCorner
        look.minimapFollow = minimapFollow
        look.faceScale = faceScale; look.speedoScale = speedoScale; look.minimapScale = minimapScale
        if (hasSpeed) look.speedo = speedo
        if (hasRoute) look.minimap = minimap
    }

    // timeline material: thumbnails of the big camera, the sound's waveform
    val bigFile = clip.files[big] ?: clip.files.values.first()
    val thumbs by produceState<List<ImageBitmap>>(emptyList(), bigFile) {
        value = withContext(Dispatchers.IO) { filmstrip(bigFile, 12) }
    }
    val peaks by produceState<FloatArray?>(null, clip.id) {
        value = withContext(Dispatchers.IO) { AudioPeaks.compute(clip.files.getValue(player.master)) }
    }

    // stays inside the status bar / camera cutout / navigation bar
    Column(Modifier.fillMaxSize().background(Color(0xFF0B0D11)).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose) { Text("‹ Back") }
            Text(clip.title, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground, maxLines = 1, modifier = Modifier.weight(1f))
            TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
        }

        // ---- the picture, laid out exactly like the export ----
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).pointerInput(Unit) { detectTapGestures { selected = null } }) {
            val boxW = maxWidth
            val boxH = maxHeight
            // where each floating item is right now (for the selection handle and actions)
            val floating = mutableMapOf<Int, FloatBox>()
            val sizes = clip.files.keys.associateWith { player.videoSize[it] ?: (16 to 9) }
            val plan = ClipLayout.compute(options, sizes, options.speedo, options.minimap)
            val (cw, ch) = fit(boxW, boxH, plan.aspect)
            val cx = (boxW - cw) / 2
            val cy = (boxH - ch) / 2
            val tiles = plan.tiles.associateBy { it.cam }
            fun cornerAt(midX: Dp, midY: Dp): ClipExporter.Corner {
                val left = midX < cx + cw / 2
                val top = midY < cy + ch / 2
                return when {
                    top && left -> ClipExporter.Corner.TOP_LEFT
                    top -> ClipExporter.Corner.TOP_RIGHT
                    left -> ClipExporter.Corner.BOTTOM_LEFT
                    else -> ClipExporter.Corner.BOTTOM_RIGHT
                }
            }
            for (cam in clip.files.keys) {   // fixed order: each camera keeps its video view
                val t = tiles[cam]
                val drag = remember(cam) { mutableStateOf(Offset.Zero) }
                val outer = if (t == null) {
                    Modifier.size(2.dp).alpha(0f)   // not shown: keeps playing (in sync), invisible
                } else {
                    val tx = cx + cw * t.x; val ty = cy + ch * t.y; val w = cw * t.w; val h = ch * t.h
                    val glideX by animateDpAsState(tx, spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow), label = "faceX")
                    val glideY by animateDpAsState(ty, spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow), label = "faceY")
                    val x = if (t.floating) glideX else tx
                    val y = if (t.floating) glideY else ty
                    val shape = if (t.floating) RoundedCornerShape(cw * t.radius) else RectangleShape
                    var m = Modifier.offset(x, y)
                        .offset { IntOffset(drag.value.x.roundToInt(), drag.value.y.roundToInt()) }
                        .size(w, h).zIndex(if (t.floating) 1f else 0f)
                    m = if (t.floating) {
                        floating[0] = FloatBox(x, y, w, h, corner, drag)
                        m.systemGestureExclusion().shadow(10.dp, shape).clip(shape)
                            .border(if (selected == 0) 2.5.dp else 1.5.dp, if (selected == 0) Color(0xFFE5484D) else Color.White.copy(alpha = 0.85f), shape)
                            .dragToCorner(drag, onScale = { faceScale = resized(faceScale, it) }) { d ->
                                placeFaceCam(cornerAt(x + w / 2 + with(density) { d.x.toDp() }, y + h / 2 + with(density) { d.y.toDp() }))
                            }
                            .clickable { selected = 0 }
                    } else {
                        m.clipToBounds().then(if (layout == ClipExporter.Layout.SPLIT) Modifier.clickable { swap() } else Modifier)
                    }
                    m
                }
                val inner = t?.let { Modifier.requiredSize(cw * it.w / it.cropW, ch * it.h / it.cropH) } ?: Modifier.fillMaxSize()
                Box(outer, contentAlignment = Alignment.Center) { VideoSurface(player, cam, inner) }
            }
            plan.minimap?.let { b ->
                val x by animateDpAsState(cx + cw * b.x, spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow), label = "mapX")
                val y by animateDpAsState(cy + ch * b.y, spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow), label = "mapY")
                val size = ch * b.h
                val drag = remember { mutableStateOf(Offset.Zero) }
                val at = SpeedLog.positionAt(track, t0!! + player.positionMs)
                floating[2] = FloatBox(x, y, size, size, minimapCorner, drag)
                Canvas(
                    Modifier.offset(x, y)
                        .offset { IntOffset(drag.value.x.roundToInt(), drag.value.y.roundToInt()) }
                        .size(size).zIndex(2f)
                        .systemGestureExclusion()
                        .shadow(10.dp, RoundedCornerShape(size * 0.14f))
                        .then(if (selected == 2) Modifier.border(2.5.dp, Color(0xFFE5484D), RoundedCornerShape(size * 0.14f)) else Modifier)
                        .dragToCorner(drag, onScale = { minimapScale = resized(minimapScale, it) }) { d ->
                            place(2, cornerAt(x + size / 2 + with(density) { d.x.toDp() }, y + size / 2 + with(density) { d.y.toDp() }))
                        }
                        .clickable { selected = 2 },
                ) {
                    drawIntoCanvas { Minimap.draw(it.nativeCanvas, this.size.minDimension, route, at, minimapFollow) }
                }
            }
            plan.speedo?.let { s ->
                if (!hasSpeed) return@let
                val x by animateDpAsState(cx + cw * s.x, spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow), label = "speedoX")
                val y by animateDpAsState(cy + ch * s.y, spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow), label = "speedoY")
                val size = ch * s.h
                val drag = remember { mutableStateOf(Offset.Zero) }
                val kmh = SpeedLog.speedAt(track, t0!! + player.positionMs)
                floating[1] = FloatBox(x, y, size, size, speedoCorner, drag)
                Canvas(
                    Modifier.offset(x, y)
                        .offset { IntOffset(drag.value.x.roundToInt(), drag.value.y.roundToInt()) }
                        .size(size).zIndex(2f)
                        .systemGestureExclusion()
                        .then(if (selected == 1) Modifier.border(2.5.dp, Color(0xFFE5484D), CircleShape) else Modifier)
                        .dragToCorner(drag, onScale = { speedoScale = resized(speedoScale, it) }) { d ->
                            placeSpeedo(cornerAt(x + size / 2 + with(density) { d.x.toDp() }, y + size / 2 + with(density) { d.y.toDp() }))
                        }
                        .clickable { selected = 1 },
                ) { drawIntoCanvas { Speedo.draw(it.nativeCanvas, 0f, 0f, this.size.minDimension, kmh) } }
            }

            // ---- the selected item: a resize handle on its inner corner, and its actions ----
            val sel = selected
            val box = sel?.let { floating[it] }
            LaunchedEffect(sel, box == null) { if (sel != null && box == null) selected = null }   // it was hidden
            if (sel != null && box != null) {
                ResizeHandle(box, scale = scaleOf(sel), onScale = { setScale(sel, it) })
                val below = box.y + box.h / 2 < boxH / 2
                val px = box.x.coerceIn(4.dp, (boxW - 240.dp).coerceAtLeast(4.dp))
                Row(
                    Modifier.offset(px, if (below) box.y + box.h + 8.dp else (box.y - 48.dp).coerceAtLeast(0.dp)).zIndex(5f)
                        .shadow(8.dp, RoundedCornerShape(20.dp)).background(Color(0xF01B1F27), RoundedCornerShape(20.dp))
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    when (sel) {
                        0 -> TextButton(onClick = { swap() }) { Text("Swap cameras") }
                        2 -> TextButton(onClick = { minimapFollow = !minimapFollow }) { Text(if (minimapFollow) "Whole route" else "Follow car") }
                    }
                    TextButton(onClick = {
                        when (sel) { 0 -> layout = ClipExporter.Layout.SINGLE; 1 -> speedo = false; else -> minimap = false }
                        selected = null
                    }) { Text("Hide") }
                }
            }
        }


        // ---- transport + layout tools ----
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (player.playing) player.pauseAll() else player.play() }) {
                Icon(painterResource(if (player.playing) R.drawable.ic_pause else R.drawable.ic_play), if (player.playing) "Pause" else "Play", tint = Color.White)
            }
            Text("${formatDuration(player.positionMs)} / ${formatDuration(player.durationMs)}", fontSize = 13.sp, color = Color.White)
            Spacer(Modifier.weight(1f))
            val from = inMs ?: 0L
            val to = outMs ?: player.durationMs
            Text(
                if (inMs == null && outMs == null) "Whole clip" else "${formatDuration(to - from)} selected",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(end = 8.dp),
            )
        }
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (both) {
                ToolToggle(R.drawable.ic_layout_single, "One camera", layout == ClipExporter.Layout.SINGLE) { layout = ClipExporter.Layout.SINGLE }
                ToolToggle(R.drawable.ic_layout_pip, "Face cam", layout == ClipExporter.Layout.PIP) { layout = ClipExporter.Layout.PIP }
                ToolToggle(R.drawable.ic_layout_stacked, "Split, stacked",
                    layout == ClipExporter.Layout.SPLIT && split == ClipExporter.SplitArrangement.STACKED) {
                    layout = ClipExporter.Layout.SPLIT; split = ClipExporter.SplitArrangement.STACKED
                }
                ToolToggle(R.drawable.ic_layout_side, "Split, side by side",
                    layout == ClipExporter.Layout.SPLIT && split == ClipExporter.SplitArrangement.SIDE_BY_SIDE) {
                    layout = ClipExporter.Layout.SPLIT; split = ClipExporter.SplitArrangement.SIDE_BY_SIDE
                }
                ToolToggle(R.drawable.ic_switch, "Swap cameras", false) { swap() }
            }
            if (hasSpeed) ToolToggle(R.drawable.ic_speedo, "Speedometer", speedo) { speedo = !speedo }
            if (hasRoute) ToolToggle(R.drawable.ic_map, "Minimap", minimap) { minimap = !minimap }
        }
        if (both && layout == ClipExporter.Layout.SPLIT) {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Frame:", fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.align(Alignment.CenterVertically))
                ClipExporter.SplitAspect.entries.forEach { a -> LayoutChip(a.label, splitAspect == a) { splitAspect = a } }
            }
        }

        // ---- timeline: video, speed and audio tracks; drag [ ] to trim ----
        EditorTimeline(
            durationMs = player.durationMs,
            positionMs = player.positionMs,
            inMs = inMs, outMs = outMs,
            thumbs = thumbs,
            speed = if (hasSpeed) track to t0!! else null,
            audio = peaks,
            onSeek = { player.seekTo(it) },
            onIn = { inMs = it },
            onOut = { outMs = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        )
        if (!hasSpeed) Text("No GPS recorded for this clip.", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.padding(horizontal = 16.dp))

        Button(
            onClick = { player.pauseAll(); showExport = true },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        ) { Text("Export this…") }
    }

    if (showExport) {
        ModalBottomSheet(onDismissRequest = { showExport = false }) {
            ExportSheet(clip, options, onDone = { showExport = false })
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this clip?") },
            text = { Text("Both camera videos of ${clip.title} are deleted. Copies in the gallery stay.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; ClipStore.delete(context, clip); onClose() }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/** The player's layout choices, remembered from one clip to the next. */
private class PlayerLook(context: android.content.Context) {
    private val p = context.getSharedPreferences("player_look", android.content.Context.MODE_PRIVATE)
    private inline fun <reified T : Enum<T>> enumOf(key: String, default: T): T =
        runCatching { java.lang.Enum.valueOf(T::class.java, p.getString(key, null)!!) }.getOrDefault(default)
    private fun put(key: String, v: Any) = p.edit().apply {
        when (v) { is Boolean -> putBoolean(key, v); is Float -> putFloat(key, v); else -> putString(key, v.toString()) }
    }.apply()

    var layout: ClipExporter.Layout
        get() = enumOf("layout", ClipExporter.Layout.PIP); set(v) = put("layout", v.name)
    var split: ClipExporter.SplitArrangement
        get() = enumOf("split", ClipExporter.SplitArrangement.STACKED); set(v) = put("split", v.name)
    var splitAspect: ClipExporter.SplitAspect
        get() = enumOf("split_aspect", ClipExporter.SplitAspect.ORIGINAL); set(v) = put("split_aspect", v.name)
    var big: Cam
        get() = enumOf("big", Cam.ROAD); set(v) = put("big", v.name)
    var faceCorner: ClipExporter.Corner
        get() = enumOf("face_corner", ClipExporter.Corner.TOP_RIGHT); set(v) = put("face_corner", v.name)
    var speedoCorner: ClipExporter.Corner
        get() = enumOf("speedo_corner", ClipExporter.Corner.BOTTOM_LEFT); set(v) = put("speedo_corner", v.name)
    var minimapCorner: ClipExporter.Corner
        get() = enumOf("minimap_corner", ClipExporter.Corner.BOTTOM_RIGHT); set(v) = put("minimap_corner", v.name)
    var minimapFollow: Boolean
        get() = p.getBoolean("minimap_follow", true); set(v) = put("minimap_follow", v)
    var speedo: Boolean
        get() = p.getBoolean("speedo", true); set(v) = put("speedo", v)
    var minimap: Boolean
        get() = p.getBoolean("minimap", true); set(v) = put("minimap", v)
    var faceScale: Float
        get() = p.getFloat("face_scale", 1f); set(v) = put("face_scale", v)
    var speedoScale: Float
        get() = p.getFloat("speedo_scale", 1f); set(v) = put("speedo_scale", v)
    var minimapScale: Float
        get() = p.getFloat("minimap_scale", 1f); set(v) = put("minimap_scale", v)
}

/** Where a floating item (face cam, speedometer, minimap) is, and the corner it's anchored to. */
private class FloatBox(val x: Dp, val y: Dp, val w: Dp, val h: Dp, val corner: ClipExporter.Corner, val drag: MutableState<Offset>)

/**
 * A round handle on the selected item's inner corner (the one facing the middle of the picture): drag it outwards
 * to make the item bigger, inwards to make it smaller. The item stays anchored to its own corner.
 */
@Composable
private fun ResizeHandle(box: FloatBox, scale: Float, onScale: (Float) -> Unit) {
    val left = box.corner == ClipExporter.Corner.TOP_LEFT || box.corner == ClipExporter.Corner.BOTTOM_LEFT
    val top = box.corner == ClipExporter.Corner.TOP_LEFT || box.corner == ClipExporter.Corner.TOP_RIGHT
    val hx = if (left) box.x + box.w else box.x
    val hy = if (top) box.y + box.h else box.y
    val latestScale by rememberUpdatedState(scale)
    val latestW by rememberUpdatedState(box.w)
    val density = LocalDensity.current
    Box(
        Modifier.offset(hx - 24.dp, hy - 24.dp).size(48.dp).zIndex(6f)   // a big touch area around a small knob
            .offset { IntOffset(box.drag.value.x.roundToInt(), box.drag.value.y.roundToInt()) }
            .systemGestureExclusion()
            .pointerInput(left, top) {
                var startScale = 1f
                var startPx = 1f
                var grown = 0f
                detectDragGestures(onDragStart = {
                    startScale = latestScale
                    startPx = with(density) { latestW.toPx() }.coerceAtLeast(1f)
                    grown = 0f
                }) { change, d ->
                    change.consume()
                    // outwards = away from the anchored corner
                    grown += ((if (left) d.x else -d.x) + (if (top) d.y else -d.y)) / 2f
                    onScale(startScale * (startPx + grown) / startPx)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(26.dp)) {
            drawCircle(Color.White)
            drawCircle(Color(0xFFE5484D), style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()))
            // a diagonal double arrow ↘↖ along the resize direction
            val r = size.minDimension / 2
            val k = r * 0.42f
            val dirX = if (left) 1f else -1f
            val dirY = if (top) 1f else -1f
            val a = Offset(center.x - dirX * k, center.y - dirY * k)
            val b = Offset(center.x + dirX * k, center.y + dirY * k)
            val stroke = 2.dp.toPx()
            val dark = Color(0xFF0F1115)
            drawLine(dark, a, b, stroke, cap = StrokeCap.Round)
            val h = k * 0.6f
            drawLine(dark, b, Offset(b.x - dirX * h, b.y), stroke, cap = StrokeCap.Round)
            drawLine(dark, b, Offset(b.x, b.y - dirY * h), stroke, cap = StrokeCap.Round)
            drawLine(dark, a, Offset(a.x + dirX * h, a.y), stroke, cap = StrokeCap.Round)
            drawLine(dark, a, Offset(a.x, a.y + dirY * h), stroke, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun ToolToggle(icon: Int, label: String, checked: Boolean, onClick: () -> Unit) {
    FilledTonalIconToggleButton(checked = checked, onCheckedChange = { onClick() }) {
        Icon(painterResource(icon), contentDescription = label)
    }
}

@Composable
private fun LayoutChip(label: String, selected: Boolean, onClick: () -> Unit) =
    FilterChip(selected = selected, onClick = onClick, label = { Text(label, maxLines = 1, softWrap = false) })

/** [count] small frames spread over the video, for the timeline's video track. */
private fun filmstrip(file: java.io.File, count: Int): List<ImageBitmap> = runCatching {
    android.media.MediaMetadataRetriever().use { r ->
        r.setDataSource(file.path)
        val durationUs = (r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L) * 1000
        (0 until count).mapNotNull { i ->
            val t = durationUs * (2 * i + 1) / (2 * count)
            r.getScaledFrameAtTime(t, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 192, 108)?.asImageBitmap()
        }
    }
}.getOrDefault(emptyList())

/** Drag with a finger; when let go, [onDrop] gets how far it moved (px) and the offset springs back. */
/**
 * Drag with a finger, or throw: on release, [onDrop] gets where it would land if it kept going a moment longer
 * (finger speed projected ahead), so a flick towards a corner is enough. Then it springs smoothly into place.
 */
private fun Modifier.dragToCorner(
    drag: MutableState<Offset>,
    onScale: (Float) -> Unit = {},
    onDrop: (Offset) -> Unit,
): Modifier = composed {
    // the gesture outlives recompositions: always use the latest callbacks
    val latestDrop by rememberUpdatedState(onDrop)
    val latestScale by rememberUpdatedState(onScale)
    val scope = rememberCoroutineScope()
    pointerInput(Unit) {
        val tracker = VelocityTracker()
        fun settle() {
            // from where it was let go, glide (with a little bounce) to its new spot
            val from = drag.value
            scope.launch {
                androidx.compose.animation.core.animate(
                    typeConverter = Offset.VectorConverter, initialValue = from, targetValue = Offset.Zero,
                    animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
                ) { v, _ -> drag.value = v }
            }
        }
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            tracker.resetTracking()
            var dragging = false
            var pinched = false
            var travelled = Offset.Zero
            while (true) {
                val event = awaitPointerEvent()
                if (event.changes.none { it.pressed }) break
                val pan = event.calculatePan()
                if (event.changes.count { it.pressed } >= 2) {
                    // two fingers: resize (and keep following the fingers)
                    val zoom = event.calculateZoom()
                    if (zoom != 1f) { pinched = true; latestScale(zoom) }
                }
                if (!dragging) {
                    travelled += pan
                    if (travelled.getDistance() > viewConfiguration.touchSlop || pinched) dragging = true
                }
                if (dragging) {
                    drag.value += pan
                    tracker.addPosition(event.changes.first().uptimeMillis, drag.value)
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
            }
            if (dragging) {
                // a pinch shouldn't throw it; a one-finger release carries on in the direction it was going
                val v = if (pinched) androidx.compose.ui.unit.Velocity.Zero else tracker.calculateVelocity()
                val cap = 1200.dp.toPx()
                val throwPx = Offset((v.x * 0.22f).coerceIn(-cap, cap), (v.y * 0.22f).coerceIn(-cap, cap))
                latestDrop(drag.value + throwPx)
                settle()
            }
        }
    }
}

private enum class TimelineGrab { PLAYHEAD, IN, OUT }

/**
 * Editor-style timeline: a video track (frames), a speed track and an audio track (waveform) under one playhead.
 * Drag anywhere to scrub; drag the big [ ] handles (with arrows) to choose the part to export.
 */
@Composable
private fun EditorTimeline(
    durationMs: Long,
    positionMs: Long,
    inMs: Long?,
    outMs: Long?,
    thumbs: List<ImageBitmap>,
    speed: Pair<List<SpeedSample>, Long>?,
    audio: FloatArray?,
    onSeek: (Long) -> Unit,
    onIn: (Long?) -> Unit,
    onOut: (Long?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val duration = durationMs.coerceAtLeast(1)
    val speedShape = remember(speed, duration) {
        speed?.let { (trk, start) ->
            val pts = trk.mapNotNull { s ->
                val f = (s.wallMs - start).toFloat() / duration
                if (f in -0.01f..1.01f) f.coerceIn(0f, 1f) to s.kmh else null
            }
            val top = pts.maxOfOrNull { it.second }?.coerceAtLeast(10f) ?: 10f
            pts.map { it.first to it.second / top }
        }
    }
    val latestIn by rememberUpdatedState(inMs)
    val latestOut by rememberUpdatedState(outMs)
    val latestDuration by rememberUpdatedState(duration)
    var scrub by remember { mutableStateOf<Long?>(null) }
    val accent = Color(0xFFE5484D)
    val label = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(220, 255, 255, 255)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
    }

    Canvas(
        modifier.height(122.dp)
            // the handles sit near the screen edges: switch off the back swipe over the timeline (Android allows ~200 dp)
            .systemGestureExclusion()
            .pointerInput(Unit) {
                val tab = 22.dp.toPx()
                detectTapGestures { o ->
                    val f = ((o.x - tab) / (size.width - 2 * tab)).coerceIn(0f, 1f)
                    onSeek((f * latestDuration).toLong())
                }
            }
            .pointerInput(Unit) {
                val tab = 22.dp.toPx()
                var grab = TimelineGrab.PLAYHEAD
                var lastSeek = 0L
                fun trackW() = size.width - 2 * tab
                fun timeAt(x: Float) = (((x - tab) / trackW()).coerceIn(0f, 1f) * latestDuration).toLong()
                fun xOf(t: Long) = tab + t.toFloat() / latestDuration * trackW()
                fun seekSoon(t: Long) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastSeek > 120) { lastSeek = now; onSeek(t) }
                }
                detectDragGestures(
                    onDragStart = { o ->
                        // generous touch areas around the handles (they sit just outside the chosen part)
                        val inC = xOf(latestIn ?: 0L) - tab / 2
                        val outC = xOf(latestOut ?: latestDuration) + tab / 2
                        val reach = 30.dp.toPx()
                        val dIn = abs(o.x - inC); val dOut = abs(o.x - outC)
                        grab = when {
                            dIn < reach && dIn <= dOut -> TimelineGrab.IN
                            dOut < reach -> TimelineGrab.OUT
                            else -> TimelineGrab.PLAYHEAD
                        }
                    },
                    onDragEnd = { scrub?.let(onSeek); scrub = null },
                    onDragCancel = { scrub = null },
                ) { change, _ ->
                    change.consume()
                    val gap = 1000L
                    when (grab) {
                        TimelineGrab.PLAYHEAD -> { val t = timeAt(change.position.x); scrub = t; seekSoon(t) }
                        TimelineGrab.IN -> {
                            val t = timeAt(change.position.x + tab / 2)
                            val v = t.coerceAtMost((latestOut ?: latestDuration) - gap).coerceAtLeast(0)
                            onIn(if (v < 250) null else v); scrub = v; seekSoon(v)
                        }
                        TimelineGrab.OUT -> {
                            val t = timeAt(change.position.x - tab / 2)
                            val v = t.coerceAtLeast((latestIn ?: 0L) + gap).coerceAtMost(latestDuration)
                            onOut(if (v > latestDuration - 250) null else v); scrub = v; seekSoon(v)
                        }
                    }
                }
            },
    ) {
        val tab = 22.dp.toPx()
        val left = tab
        val w = size.width - 2 * tab
        val top = 10.dp.toPx()
        val gap = 4.dp.toPx()
        val videoH = 46.dp.toPx(); val speedH = 26.dp.toPx(); val audioH = 26.dp.toPx()
        val yVideo = top; val ySpeed = yVideo + videoH + gap; val yAudio = ySpeed + speedH + gap
        val bottom = yAudio + audioH
        val r = androidx.compose.ui.geometry.CornerRadius(5.dp.toPx())
        fun track(y: Float, h: Float, color: Color) =
            drawRoundRect(color, topLeft = Offset(left, y), size = androidx.compose.ui.geometry.Size(w, h), cornerRadius = r)

        // video track: a strip of frames
        track(yVideo, videoH, Color(0xFF1E2430))
        if (thumbs.isNotEmpty()) {
            val cell = w / thumbs.size
            thumbs.forEachIndexed { i, img ->
                // centre-crop each frame into its cell
                val srcAspect = img.width.toFloat() / img.height
                val dstAspect = cell / videoH
                val (sw, sh) = if (srcAspect > dstAspect) (img.height * dstAspect).toInt() to img.height else img.width to (img.width / dstAspect).toInt()
                drawImage(
                    img,
                    srcOffset = IntOffset((img.width - sw) / 2, (img.height - sh) / 2), srcSize = IntSize(sw, sh),
                    dstOffset = IntOffset((left + i * cell).toInt(), yVideo.toInt()), dstSize = IntSize(cell.toInt() + 1, videoH.toInt()),
                )
            }
        }
        // speed track: a soft shape, no numbers
        track(ySpeed, speedH, Color(0xFF2A2215))
        speedShape?.takeIf { it.size >= 2 }?.let { pts ->
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(left + pts.first().first * w, ySpeed + speedH)
                pts.forEach { (f, v) -> lineTo(left + f * w, ySpeed + speedH - v * speedH * 0.9f) }
                lineTo(left + pts.last().first * w, ySpeed + speedH)
                close()
            }
            drawPath(path, Color(0xCCF5A524))
        }
        // audio track: waveform
        track(yAudio, audioH, Color(0xFF16261B))
        audio?.let { peaks ->
            val mid = yAudio + audioH / 2
            val step = w / peaks.size
            peaks.forEachIndexed { i, p ->
                val hh = maxOf(1f, p * audioH * 0.45f)
                drawRect(Color(0xFF46A758), topLeft = Offset(left + i * step, mid - hh), size = androidx.compose.ui.geometry.Size(maxOf(1f, step * 0.7f), hh * 2))
            }
        }
        // track names
        drawIntoCanvas { c ->
            label.textSize = 9.sp.toPx()
            fun name(text: String, y: Float) {
                val tw = label.measureText(text)
                c.nativeCanvas.drawRoundRect(left + 4.dp.toPx(), y + 3.dp.toPx(), left + 10.dp.toPx() + tw, y + 3.dp.toPx() + label.textSize + 5.dp.toPx(),
                    6f, 6f, android.graphics.Paint().apply { color = android.graphics.Color.argb(150, 0, 0, 0) })
                c.nativeCanvas.drawText(text, left + 7.dp.toPx(), y + 3.dp.toPx() + label.textSize + 1.dp.toPx(), label)
            }
            name("VIDEO", yVideo); name("SPEED", ySpeed); name("AUDIO", yAudio)
        }

        // the chosen part
        val inX = left + (inMs ?: 0L).toFloat() / duration * w
        val outX = left + (outMs ?: duration).toFloat() / duration * w
        val dim = Color(0xB3000000)
        if (inX > left) drawRect(dim, topLeft = Offset(left, yVideo), size = androidx.compose.ui.geometry.Size(inX - left, bottom - yVideo))
        if (outX < left + w) drawRect(dim, topLeft = Offset(outX, yVideo), size = androidx.compose.ui.geometry.Size(left + w - outX, bottom - yVideo))
        val edge = 3.dp.toPx()
        drawRect(accent, topLeft = Offset(inX, yVideo - edge), size = androidx.compose.ui.geometry.Size(outX - inX, edge))
        drawRect(accent, topLeft = Offset(inX, bottom), size = androidx.compose.ui.geometry.Size(outX - inX, edge))
        // big handles with arrows, just outside the chosen part
        fun handle(x: Float) {
            drawRoundRect(accent, topLeft = Offset(x, yVideo - edge), size = androidx.compose.ui.geometry.Size(tab, bottom - yVideo + 2 * edge),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(6.dp.toPx()))
            val cxh = x + tab / 2
            val cyh = (yVideo + bottom) / 2
            val a = 5.dp.toPx()
            val stroke = 2.dp.toPx()
            // ‹ ›  : it can be dragged both ways
            drawLine(Color.White, Offset(cxh - 1.5f * stroke, cyh - a), Offset(cxh - a - 1.5f * stroke, cyh), stroke, cap = StrokeCap.Round)
            drawLine(Color.White, Offset(cxh - a - 1.5f * stroke, cyh), Offset(cxh - 1.5f * stroke, cyh + a), stroke, cap = StrokeCap.Round)
            drawLine(Color.White, Offset(cxh + 1.5f * stroke, cyh - a), Offset(cxh + a + 1.5f * stroke, cyh), stroke, cap = StrokeCap.Round)
            drawLine(Color.White, Offset(cxh + a + 1.5f * stroke, cyh), Offset(cxh + 1.5f * stroke, cyh + a), stroke, cap = StrokeCap.Round)
            // grip lines
            drawLine(Color.White.copy(alpha = 0.6f), Offset(cxh, yVideo + 6.dp.toPx()), Offset(cxh, yVideo + 14.dp.toPx()), stroke / 1.5f)
            drawLine(Color.White.copy(alpha = 0.6f), Offset(cxh, bottom - 14.dp.toPx()), Offset(cxh, bottom - 6.dp.toPx()), stroke / 1.5f)
        }
        handle(inX - tab)
        handle(outX)

        // playhead over all tracks
        val px = left + ((scrub ?: positionMs).toFloat() / duration).coerceIn(0f, 1f) * w
        drawRect(Color.White, topLeft = Offset(px - 1.dp.toPx(), 2.dp.toPx()), size = androidx.compose.ui.geometry.Size(2.dp.toPx(), bottom - 2.dp.toPx()))
        drawCircle(Color.White, radius = 5.dp.toPx(), center = Offset(px, 5.dp.toPx()))
    }
}

/** Largest size with [aspect] that fits in w x h. */
private fun fit(w: Dp, h: Dp, aspect: Float): Pair<Dp, Dp> =
    if (w / h > aspect) (h * aspect) to h else w to (w / aspect)

@Composable
private fun VideoSurface(player: DualPlayer, cam: Cam, modifier: Modifier) {
    AndroidView(
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    var surface: Surface? = null
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        surface = Surface(st).also { player.setSurface(cam, it) }
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        player.setSurface(cam, null)
                        surface?.release()
                        return true
                    }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
            }
        },
        modifier = modifier,
    )
}

/** Export what the player shows; then save to the gallery or share. */
@Composable
private fun ExportSheet(clip: Clip, options: ClipExporter.Options, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableFloatStateOf(-1f) }   // < 0: not exporting
    var job by remember { mutableStateOf<Job?>(null) }
    val copyOnly = options.layout == ClipExporter.Layout.SINGLE && !options.speedo && !options.trimmed

    fun run(action: (java.io.File) -> Unit) {
        progress = 0f
        job = scope.launch {
            try {
                val file = ClipExporter.export(context, clip, options) { p -> scope.launch { progress = p } }
                action(file)
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(context, "Export failed: ${e.message}")
            } finally {
                progress = -1f
            }
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Export", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        val what = when (options.layout) {
            ClipExporter.Layout.SINGLE -> "${options.main.label} camera"
            ClipExporter.Layout.PIP -> "${options.main.label} with face cam"
            ClipExporter.Layout.SPLIT -> "Split screen (${if (options.split == ClipExporter.SplitArrangement.STACKED) "stacked" else "side by side"}, ${options.splitAspect.label})"
        }
        val part = if (options.trimmed) "${formatDuration(options.inMs ?: 0)} – ${options.outMs?.let { formatDuration(it) } ?: "end"}" else "whole clip"
        Text("$what · $part" + (if (options.speedo) " · speedometer" else "") + (if (options.minimap) " · minimap" else ""),
            color = MaterialTheme.colorScheme.secondary)
        if (progress >= 0f) {
            Text(if (copyOnly) "Preparing…" else "Rendering… ${(progress * 100).toInt()}%")
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { job?.cancel() }) { Text("Cancel") }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    run { file ->
                        scope.launch {
                            val name = if (file.name.startsWith("Dashphonera")) file.name else "Dashphonera_${clip.id}_${options.main.key}.mp4"
                            val ok = withContext(Dispatchers.IO) {
                                runCatching { ClipStore.exportFileToGallery(context, file, name) }.getOrDefault(false)
                            }
                            toast(context, if (ok) "Saved to Movies/Dashphonera" else "Couldn't save to the gallery")
                        }
                    }
                }) { Text("Save to gallery") }
                OutlinedButton(onClick = { run { shareVideo(context, it) } }) { Text("Share") }
            }
        }
    }
}
