package dev.flak.ai.ui.chat

import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.flak.ai.R

/** Local durable MP4; playback is explicit and released when its message leaves composition. */
@Composable
internal fun GeneratedVideo(value: String) {
    var playing by remember(value) { mutableStateOf(false) }
    var failed by remember(value) { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth().padding(top = 10.dp).aspectRatio(16f / 9f).testTag("generated-video"),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        if (!playing || failed) {
            TextButton(onClick = { failed = false; playing = true }) {
                Icon(Icons.Default.PlayArrow, null)
                Text(stringResource(if (failed) R.string.video_playback_failed else R.string.video_play))
            }
        } else {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
                VideoView(context).apply {
                    setMediaController(MediaController(context).also { it.setAnchorView(this) })
                    setVideoPath(value.substringAfter('|'))
                    setOnPreparedListener { start() }
                    setOnCompletionListener { playing = false }
                    setOnErrorListener { _, _, _ -> failed = true; true }
                }
            }, onRelease = { it.stopPlayback() })
        }
    }
}
