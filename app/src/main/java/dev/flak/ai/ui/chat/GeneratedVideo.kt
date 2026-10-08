package dev.flak.ai.ui.chat

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import dev.flak.ai.R
import dev.flak.ai.ui.components.shareFile
import dev.flak.ai.ui.components.LocalNotices
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun clock(ms: Int): String = "%d:%02d".format(ms.coerceAtLeast(0) / 60_000, (ms.coerceAtLeast(0) / 1_000) % 60)

/** A fixed-size inline player for the durable local MP4. Playback starts only after a tap. */
@Composable
internal fun GeneratedVideo(value: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val notices = LocalNotices.current
    val savedText = stringResource(R.string.video_saved)
    val saveFailedText = stringResource(R.string.video_save_failed)
    // No app could open the video: not a save failure.
    val openFailedText = stringResource(R.string.video_open_failed)
    val file = remember(value) { File(value.substringAfter('|')) }
    val valid = remember(file) {
        runCatching { file.isFile && file.canonicalFile.parentFile == File(context.filesDir, "media").canonicalFile }.getOrDefault(false)
    }
    var view by remember(value) { mutableStateOf<VideoView?>(null) }
    var prepared by remember(value) { mutableStateOf(false) }
    var playing by remember(value) { mutableStateOf(false) }
    var started by remember(value) { mutableStateOf(false) }
    var failed by remember(value) { mutableStateOf(false) }
    var position by remember(value) { mutableIntStateOf(0) }
    var duration by remember(value) { mutableIntStateOf(0) }
    var seekTo by remember(value) { mutableFloatStateOf(0f) }
    var seeking by remember(value) { mutableStateOf(false) }
    var thumbnail by remember(value) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(file, valid) {
        if (valid) thumbnail = withContext(Dispatchers.IO) {
            runCatching { MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(file.absolutePath)
                retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } }.getOrNull()
        }
    }
    LaunchedEffect(playing, view) {
        while (playing) {
            val player = view
            if (player != null) {
                position = runCatching { player.currentPosition }.getOrDefault(position)
                if (!runCatching { player.isPlaying }.getOrDefault(false)) playing = false
            }
            delay(250)
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { uri ->
        if (uri != null && valid) scope.launch(Dispatchers.IO) {
            val saved = runCatching { context.contentResolver.openOutputStream(uri)?.use { output -> file.inputStream().use { it.copyTo(output) } }
                ?: error("Cannot open destination") }.isSuccess
            notices?.post(if (saved) savedText else saveFailedText)
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp).testTag("generated-video")) {
        Surface(Modifier.fillMaxWidth().aspectRatio(16f / 9f), shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Box {
                if (valid) AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
                    VideoView(ctx).also { player ->
                        view = player
                        player.setVideoPath(file.absolutePath)
                        player.setOnPreparedListener { media ->
                            duration = media.duration.coerceAtLeast(0)
                            prepared = true
                        }
                        player.setOnCompletionListener {
                            playing = false
                            position = duration
                        }
                        player.setOnErrorListener { _, _, _ -> failed = true; playing = false; true }
                    }
                }, onRelease = { player ->
                    player.stopPlayback()
                    if (view === player) view = null
                })
                if (!started) {
                    thumbnail?.let { frame -> Image(frame.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = if (thumbnail == null) 0.3f else 0.18f)),
                        contentAlignment = Alignment.Center) {
                        if (valid && !failed) FilledIconButton(onClick = {
                            if (prepared) { view?.start(); playing = true; started = true }
                        }, enabled = prepared) { Icon(Icons.Filled.PlayArrow, stringResource(R.string.video_play)) }
                        else Text(stringResource(R.string.video_playback_failed), color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
        if (valid) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                    val player = view ?: return@IconButton
                    if (playing) { player.pause(); playing = false }
                    else if (prepared) { if (position >= duration && duration > 0) player.seekTo(0); player.start(); playing = true; started = true }
                }, enabled = prepared && !failed) {
                    Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        stringResource(if (playing) R.string.video_pause else R.string.video_play))
                }
                Text("${clock(position)} / ${clock(duration)}", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Slider(
                    value = if (seeking) seekTo else if (duration > 0) position.toFloat() / duration else 0f,
                    onValueChange = { seekTo = it; seeking = true },
                    onValueChangeFinished = { view?.seekTo((seekTo * duration).toInt()); position = (seekTo * duration).toInt(); seeking = false },
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp), enabled = prepared && duration > 0,
                )
                IconButton(onClick = {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.onFailure { notices?.post(openFailedText) }
                }) { Icon(Icons.Outlined.Fullscreen, stringResource(R.string.video_fullscreen)) }
                IconButton(onClick = { save.launch("FLAK-${file.name}") }) {
                    Icon(Icons.Outlined.SaveAlt, stringResource(R.string.video_save))
                }
                IconButton(onClick = { scope.launch { shareFile(context, file, "video/mp4") } }) {
                    Icon(Icons.Outlined.Share, stringResource(R.string.common_share))
                }
            }
        }
    }
}
