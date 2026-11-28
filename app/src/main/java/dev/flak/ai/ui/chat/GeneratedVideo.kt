package dev.flak.ai.ui.chat

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.flak.ai.R
import dev.flak.ai.ui.components.LocalNotices
import dev.flak.ai.ui.components.MediaSaver
import dev.flak.ai.ui.components.SavedMedia
import dev.flak.ai.ui.components.openVideo
import dev.flak.ai.ui.components.shareFile
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun clock(ms: Int): String = "%d:%02d".format(ms.coerceAtLeast(0) / 60_000, (ms.coerceAtLeast(0) / 1_000) % 60)

internal fun videoSpeedLabel(speed: Float): String = (if (speed == speed.toInt().toFloat()) speed.toInt().toString() else speed.toString()) + "×"

/** Shape of a stored video from its metadata: width/height after rotation, and a first frame. */
internal data class VideoInfo(val width: Int, val height: Int, val frame: android.graphics.Bitmap?) {
    val ratio get() = if (width > 0 && height > 0) width.toFloat() / height else 16f / 9f
}

/**
 * UI-46: the size of each video read once per file. A card that comes into view again — scrolled back to, its chat opened
 * again, the activity made anew after FlaK was away — is drawn at the clip's own height from its first frame; read only
 * from the file, it was 16:9 for a frame or more and then grew to a portrait clip's 440 dp, moving everything under it.
 * Only the size is kept: a first frame is a whole bitmap.
 */
internal object VideoShapes {
    private val sizes = android.util.LruCache<String, Pair<Int, Int>>(64)

    fun known(path: String): VideoInfo? = sizes.get(path)?.let { (w, h) -> VideoInfo(w, h, null) }

    fun remember(path: String, info: VideoInfo) { if (info.width > 0 && info.height > 0) sizes.put(path, info.width to info.height) }
}

private fun Context.activity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * A stored video in the chat: a compact card with the clip's own aspect ratio, and a full-screen view
 * that uses the same player (position, speed, sound and loop carry over). Download stays visible on
 * both, independent of the hidden controls.
 */
@Composable
internal fun GeneratedVideo(value: String) {
    val context = LocalContext.current
    val file = remember(value) { File(value.substringAfter('|')) }
    val valid by produceState<Boolean?>(null, value) {
        this.value = withContext(Dispatchers.IO) {
            runCatching { file.isFile && file.canonicalFile.parentFile == File(context.filesDir, "media").canonicalFile }.getOrDefault(false)
        }
    }
    if (valid == null) {
        Box(Modifier.fillMaxWidth().padding(top = 10.dp).aspectRatio(16f / 9f).testTag("generated-video"))
        return
    }
    if (valid == false) {
        Surface(Modifier.fillMaxWidth().padding(top = 10.dp).aspectRatio(16f / 9f).testTag("generated-video"),
            shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Box(contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.video_unavailable), Modifier.padding(16.dp).testTag("video-unavailable"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
        }
        return
    }
    val path = file.absolutePath
    val info by produceState(VideoShapes.known(path), path) {
        this.value = withContext(Dispatchers.IO) {
            runCatching {
                MediaMetadataRetriever().use { r ->
                    r.setDataSource(path)
                    val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val rotated = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0) % 180 != 0
                    VideoInfo(if (rotated) h else w, if (rotated) w else h, r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
                }
            }.getOrNull() ?: VideoInfo(0, 0, null)
        }.also { VideoShapes.remember(path, it) }
    }
    val controller = remember(path) { VideoController(path) }
    val activity = remember(context) { context.activity() }
    // Rotation recreates the activity: the position, settings and «playing» carry over to the new card.
    LaunchedEffect(controller) { VideoResumeStore.take(path)?.let(controller::restore) }
    DisposableEffect(controller) {
        onDispose {
            VideoResumeStore.put(path, controller.snapshot(playing = controller.playing && activity?.isChangingConfigurations == true))
            controller.release()
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, controller) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && activity?.isChangingConfigurations != true) controller.pause()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var fullscreen by rememberSaveable(value) { mutableStateOf(false) }
    val ratio = when {
        controller.videoWidth > 0 && controller.videoHeight > 0 -> controller.videoWidth.toFloat() / controller.videoHeight
        else -> info?.ratio ?: 16f / 9f
    }
    Box(Modifier.fillMaxWidth().padding(top = 10.dp).testTag("generated-video"), contentAlignment = Alignment.CenterStart) {
        VideoPlayerView(
            controller, file, ratio, info?.frame,
            fullscreen = false, surfaceActive = !fullscreen, onFullscreen = { fullscreen = true },
            modifier = Modifier.heightIn(max = 440.dp).aspectRatio(ratio.coerceIn(0.4f, 2.6f)).clip(MaterialTheme.shapes.large),
        )
    }
    if (fullscreen) {
        Dialog(
            onDismissRequest = { fullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Box(Modifier.fillMaxSize().testTag("video-fullscreen")) {
                VideoPlayerView(
                    controller, file, ratio, info?.frame,
                    fullscreen = true, surfaceActive = true, onFullscreen = { fullscreen = false },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@Composable
private fun VideoPlayerView(
    controller: VideoController,
    file: File,
    ratio: Float,
    frame: android.graphics.Bitmap?,
    fullscreen: Boolean,
    surfaceActive: Boolean = true,
    onFullscreen: () -> Unit,
    modifier: Modifier,
) {
    val state = controller.state
    var controlsVisible by remember { mutableStateOf(true) }
    var touched by remember { mutableLongStateOf(0L) }
    var position by remember { mutableIntStateOf(controller.positionMs()) }
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    var skip by remember { mutableStateOf<Pair<Int, Long>?>(null) }
    LaunchedEffect(state, controller.seeks) {
        position = controller.positionMs()
        while (isActive && state == VideoController.State.PLAYING) {
            delay(200)
            position = controller.positionMs()
        }
    }
    // Controls hide 3 s after the last touch while the video plays; paused or ended they stay.
    LaunchedEffect(controlsVisible, state, touched, scrubbing) {
        if (controlsVisible && state == VideoController.State.PLAYING && scrubbing == null) {
            delay(3_000)
            controlsVisible = false
        }
    }
    LaunchedEffect(skip) { if (skip != null) { delay(700); skip = null } }
    val showControls = controlsVisible || state != VideoController.State.PLAYING
    val back = stringResource(R.string.video_skip_back)
    val forward = stringResource(R.string.video_skip_forward)
    Box(
        modifier.background(Color.Black)
            .pointerInput(controller) {
                detectTapGestures(
                    onTap = { controlsVisible = !controlsVisible; touched = System.nanoTime() },
                    onDoubleTap = { offset ->
                        if (controller.state in setOf(VideoController.State.IDLE, VideoController.State.ERROR)) return@detectTapGestures
                        val sign = if (offset.x >= size.width / 2f) 1 else -1
                        controller.seekBy(sign * VideoController.SKIP_MS)
                        skip = sign to System.nanoTime()
                    },
                    onLongPress = { if (controller.playing) controller.holdFast(true) },
                    onPress = {
                        tryAwaitRelease()
                        if (controller.holdingFast) controller.holdFast(false)
                    },
                )
            }
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction(back) { controller.seekBy(-VideoController.SKIP_MS); true },
                    CustomAccessibilityAction(forward) { controller.seekBy(VideoController.SKIP_MS); true },
                )
            }
            .testTag(if (fullscreen) "video-surface-fullscreen" else "video-surface"),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.aspectRatio(ratio.coerceAtLeast(0.1f))) {
            if (surfaceActive) VideoTexture(controller, Modifier.matchParentSize())
            if ((state in setOf(VideoController.State.IDLE, VideoController.State.PREPARING, VideoController.State.ERROR) || !surfaceActive) && frame != null)
                Image(frame.asImageBitmap(), null, Modifier.matchParentSize(), contentScale = ContentScale.Fit)
        }
        // Centre: Play / Pause / Replay, a spinner while preparing or buffering.
        val motion = dev.flak.ai.ui.theme.LocalMotion.current
        AnimatedVisibility(showControls || state == VideoController.State.PREPARING || controller.buffering, enter = fadeIn(motion.quick()), exit = fadeOut(motion.quick())) {
            CenterControl(controller)
        }
        skip?.let { (sign, _) ->
            Box(Modifier.fillMaxSize().padding(horizontal = 24.dp), contentAlignment = if (sign > 0) Alignment.CenterEnd else Alignment.CenterStart) {
                Pill(if (sign > 0) forward else back, Modifier.testTag("video-skip"))
            }
        }
        if (controller.holdingFast) Box(Modifier.fillMaxSize().padding(top = 12.dp), contentAlignment = Alignment.TopCenter) {
            Pill("${videoSpeedLabel(VideoController.FAST)} ▸▸", Modifier.testTag("video-fast"))
        }
        if (state == VideoController.State.ERROR) VideoError(controller)
        // Download is always there, whether the other controls are shown or not.
        Box(Modifier.fillMaxSize().padding(if (fullscreen) 16.dp else 8.dp).let { if (fullscreen) it.systemBarsPadding() else it }, contentAlignment = Alignment.TopEnd) {
            DownloadButton(file)
        }
        AnimatedVisibility(showControls, Modifier.align(Alignment.BottomCenter), enter = fadeIn(motion.quick()), exit = fadeOut(motion.quick())) {
            BottomControls(controller, file, position, scrubbing, { scrubbing = it; touched = System.nanoTime() }, fullscreen, onFullscreen)
        }
    }
}

/** The video surface; when it goes (full screen closed, card scrolled away) the player is told. */
@Composable
private fun VideoTexture(controller: VideoController, modifier: Modifier) {
    val owner = remember { Any() }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    private var surface: Surface? = null
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        surface = Surface(texture).also { controller.attach(owner, it) }
                    }
                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        controller.detach(owner)
                        surface?.release()
                        surface = null
                        return true
                    }
                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        },
        onRelease = { controller.detach(owner) },
    )
}

@Composable
private fun CenterControl(controller: VideoController) {
    val state = controller.state
    val busy = state == VideoController.State.PREPARING || controller.buffering
    val label = stringResource(when (state) {
        VideoController.State.PLAYING -> R.string.video_pause
        VideoController.State.ENDED -> R.string.video_replay
        else -> R.string.video_play
    })
    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
        if (busy) CircularProgressIndicator(Modifier.size(48.dp).testTag("video-loading"), color = Color.White, strokeWidth = 3.dp)
        else if (state != VideoController.State.ERROR) FilledIconButton(
            { controller.toggle() },
            Modifier.size(56.dp).testTag("video-play"),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.Black.copy(alpha = 0.55f), contentColor = Color.White),
        ) {
            Icon(when (state) {
                VideoController.State.PLAYING -> Icons.Filled.Pause
                VideoController.State.ENDED -> Icons.Outlined.Replay
                else -> Icons.Filled.PlayArrow
            }, label, Modifier.size(32.dp))
        }
    }
}

@Composable
private fun VideoError(controller: VideoController) {
    Column(Modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(16.dp)).padding(16.dp).testTag("video-error"),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Outlined.ErrorOutline, null, tint = Color.White)
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.video_playback_error), color = Color.White, style = MaterialTheme.typography.bodyMedium)
        TextButton({ controller.retry() }, Modifier.testTag("video-retry")) { Text(stringResource(R.string.video_retry), color = Color.White) }
    }
}

@Composable
private fun Pill(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 6.dp),
        color = Color.White, style = MaterialTheme.typography.labelLarge)
}

/** One save of the original file at a time, with progress; a second tap while it runs does nothing. */
@Composable
private fun rememberVideoSave(file: File): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val notices = LocalNotices.current
    val saved = stringResource(R.string.video_saved_gallery)
    val failed = stringResource(R.string.video_save_error)
    return remember(file, notices, saved, failed) {
        {
            scope.launch {
                val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss"))
                when (MediaSaver.save(context, file, "video/mp4", SavedMedia.VIDEO, "FlaK_$stamp.mp4")) {
                    is MediaSaver.Result.Saved -> notices?.post(saved)
                    is MediaSaver.Result.Failed -> notices?.post(failed)
                    MediaSaver.Result.AlreadyRunning, MediaSaver.Result.Declined -> Unit
                }
            }
            Unit
        }
    }
}

@Composable
private fun DownloadButton(file: File) {
    val save = rememberVideoSave(file)
    val progress = MediaSaver.progress[file.absolutePath]
    val label = stringResource(R.string.video_download)
    FilledIconButton(
        save,
        Modifier.size(48.dp).testTag("video-download"),
        enabled = progress == null,
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.Black.copy(alpha = 0.55f), contentColor = Color.White,
            disabledContainerColor = Color.Black.copy(alpha = 0.55f), disabledContentColor = Color.White),
    ) {
        if (progress != null) CircularProgressIndicator({ progress ?: 0f }, Modifier.size(24.dp).testTag("video-download-progress"), color = Color.White, strokeWidth = 2.dp)
        else Icon(Icons.Outlined.FileDownload, label)
    }
}

@Composable
private fun BottomControls(
    controller: VideoController,
    file: File,
    position: Int,
    scrubbing: Float?,
    onScrub: (Float?) -> Unit,
    fullscreen: Boolean,
    onFullscreen: () -> Unit,
) {
    val duration = controller.durationMs
    val shown = scrubbing?.let { (it * duration).toInt() } ?: position
    Column(
        Modifier.fillMaxWidth()
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f))))
            .let { if (fullscreen) it.navigationBarsPadding() else it }
            .padding(horizontal = 8.dp)
            .testTag("video-controls"),
    ) {
        Slider(
            value = if (duration > 0) shown.toFloat() / duration else 0f,
            onValueChange = { onScrub(it) },
            onValueChangeFinished = { scrubbing?.let { controller.seekTo((it * duration).toInt()) }; onScrub(null) },
            enabled = duration > 0,
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(alpha = 0.3f)),
            modifier = Modifier.fillMaxWidth().height(28.dp).testTag("video-timeline"),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${clock(shown)} / ${clock(duration)}", color = Color.White, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(start = 8.dp).testTag("video-time"))
            if (controller.speed != 1f && !controller.holdingFast) Text(videoSpeedLabel(controller.speed), color = Color.White,
                style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 8.dp))
            Spacer(Modifier.weight(1f))
            IconButton({ controller.changeMuted(!controller.muted) }, Modifier.testTag("video-mute")) {
                Icon(if (controller.muted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                    stringResource(if (controller.muted) R.string.video_unmute else R.string.video_mute), tint = Color.White)
            }
            IconButton(onFullscreen, Modifier.testTag("video-fullscreen-toggle")) {
                Icon(if (fullscreen) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen,
                    stringResource(if (fullscreen) R.string.video_exit_fullscreen else R.string.video_fullscreen), tint = Color.White)
            }
            VideoMenu(controller, file)
        }
    }
}

@Composable
private fun VideoMenu(controller: VideoController, file: File) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val notices = LocalNotices.current
    val save = rememberVideoSave(file)
    val openFailed = stringResource(R.string.video_open_failed)
    var open by remember { mutableStateOf(false) }; val openMenu = rememberImeSafeOpener { open = true }
    var speeds by remember { mutableStateOf(false) }
    Box {
        IconButton(openMenu, Modifier.testTag("video-menu")) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.video_more), tint = Color.White) }
        dev.flak.ai.ui.components.FlakDropdownMenu(open, { open = false; speeds = false }) {
            if (!speeds) {
                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.common_share), {
                    open = false
                    scope.launch { runCatching { shareFile(context, file, "video/mp4") } }
                }, Icons.Outlined.Share, modifier = Modifier.testTag("video-menu-share"))
                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.video_download), { open = false; save() }, Icons.Outlined.FileDownload, modifier = Modifier.testTag("video-menu-download"), enabled = MediaSaver.progress[file.absolutePath] == null)
                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.video_replay), { open = false; controller.replay() }, Icons.Outlined.Replay, modifier = Modifier.testTag("video-menu-replay"))
                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.video_speed_value, videoSpeedLabel(controller.speed)), { speeds = true }, Icons.Outlined.Speed, modifier = Modifier.testTag("video-menu-speed"))
                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.video_loop), { controller.changeLoop(!controller.loop) }, Icons.Outlined.Repeat, modifier = Modifier.testTag("video-menu-loop"), selected = controller.loop)
                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.video_open_external), {
                    open = false
                    controller.pause()
                    if (!openVideo(context, file)) notices?.post(openFailed)
                }, Icons.AutoMirrored.Outlined.OpenInNew)
            } else VideoController.SPEEDS.forEach { value ->
                dev.flak.ai.ui.components.FlakMenuItem(videoSpeedLabel(value), { controller.changeSpeed(value); speeds = false; open = false }, modifier = Modifier.testTag("video-speed-${videoSpeedLabel(value)}"), selected = controller.speed == value)
            }
        }
    }
}
