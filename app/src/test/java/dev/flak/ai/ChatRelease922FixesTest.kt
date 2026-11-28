package dev.flak.ai

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import dev.flak.ai.data.Message
import dev.flak.ai.domain.Turn
import dev.flak.ai.domain.character.AudioInput
import dev.flak.ai.domain.character.VoicePayload
import dev.flak.ai.domain.theme.BuiltinThemes
import dev.flak.ai.domain.turnsJson
import dev.flak.ai.domain.visual.AnatomyConsistency
import dev.flak.ai.ui.chat.AssistantMessage
import dev.flak.ai.ui.chat.ChatItem
import dev.flak.ai.ui.chat.ChatUiState
import dev.flak.ai.ui.chat.ChatViewModel
import dev.flak.ai.ui.chat.ComposerActions
import dev.flak.ai.ui.chat.ComposerMode
import dev.flak.ai.ui.chat.GeneratedGrid
import dev.flak.ai.ui.chat.LocalPhotoActions
import dev.flak.ai.ui.chat.PhotoActions
import dev.flak.ai.ui.chat.ToolsSheet
import dev.flak.ai.ui.chat.UserBubble
import dev.flak.ai.ui.chat.chatItems
import dev.flak.ai.ui.images.ViewerTransform
import dev.flak.ai.ui.images.ZoomableImage
import dev.flak.ai.ui.theme.FlakTheme
import dev.flak.ai.ui.theme.LocalThemeSemanticColors
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
class ChatRelease922FixesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun builtinThemesAlignSuccessColorWithThemeAccent() {
        val observed = mutableMapOf<String, Color>()
        val palette = mutableStateOf(BuiltinThemes.MINT)
        compose.setContent {
            FlakTheme(mode = "Dark", palette = palette.value) {
                observed[palette.value] = LocalThemeSemanticColors.current.success
            }
        }
        compose.waitForIdle()
        assertEquals(Color(0xFF4FB393), observed[BuiltinThemes.MINT])

        palette.value = BuiltinThemes.ANTIGRAVITY
        compose.waitForIdle()
        assertEquals(Color(0xFF1882DC), observed[BuiltinThemes.ANTIGRAVITY])
    }

    @Test
    fun userAttachedPdfCardExposesDownloadSaveAndShareMenu() {
        val ctx = compose.activity
        val pdfFile = File(ctx.cacheDir, "sample-user-upload.pdf").apply { writeText("%PDF-1.4\n%test\n") }
        val textFile = File(ctx.cacheDir, "sample-user-upload.txt").apply { writeText("extracted pdf text") }
        val filesJson = JSONArray().put(
            JSONObject()
                .put("name", "sample-user-upload.pdf")
                .put("path", textFile.absolutePath)
                .put("originalPath", pdfFile.absolutePath)
                .put("mime", "application/pdf")
                .put("size", pdfFile.length())
        )
        val msg = Message(
            id = "u-pdf",
            conversationId = "c1",
            role = "user",
            text = "зроби такий же",
            meta = JSONObject().put("files", filesJson).toString(),
        )
        compose.setContent {
            FlakTheme {
                UserBubble(msg, onEdit = {}, onBranch = {}, onOpenImage = {}, onDelete = {})
            }
        }
        compose.onNodeWithTag("user-file").assertIsDisplayed()
        compose.onNodeWithTag("file-menu-button", useUnmergedTree = true).assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Зберегти як…").assertIsDisplayed()
        compose.onNodeWithText("Поділитися").assertIsDisplayed()
    }

    @Test
    fun contextResetClearsPreviousLastAssistantFlag() {
        val m1 = Message(id = "u1", conversationId = "c", role = "user", text = "hi")
        val a1 = Message(id = "a1", conversationId = "c", role = "assistant", text = "old reply", status = "Completed")
        val reset = Message(id = "r1", conversationId = "c", role = Message.CONTEXT_RESET, text = "")
        val itemsBeforeNewReply = chatItems(listOf(m1, a1, reset))
        val oldAssistant = itemsBeforeNewReply.filterIsInstance<ChatItem.Assistant>().single()
        assertFalse("Assistant reply before /clear must not be marked last", oldAssistant.last)
    }

    @Test
    fun audioAttachmentsSniffFormatsAndSerializeCorrectInputAudioFormat() {
        assertEquals("audio/mpeg", ChatViewModel.mimeFor("track.mp3"))
        assertEquals("audio/mp4", ChatViewModel.mimeFor("voice.m4a"))
        assertEquals("audio/flac", ChatViewModel.mimeFor("lossless.flac"))
        assertEquals("audio/ogg", ChatViewModel.mimeFor("note.ogg"))
        assertEquals("audio/opus", ChatViewModel.mimeFor("clip.opus"))
        assertEquals("audio/aac", ChatViewModel.mimeFor("song.aac"))

        val mp3Bytes = "ID3\u0003\u0000".toByteArray() + ByteArray(140)
        val flacBytes = "fLaC".toByteArray() + ByteArray(140)
        val oggBytes = "OggS".toByteArray() + ByteArray(140)
        val opusBytes = ("OggS" + "\u0000".repeat(24) + "OpusHead").toByteArray() + ByteArray(120)
        val m4aBytes = byteArrayOf(0, 0, 0, 24) + "ftypM4A ".toByteArray() + ByteArray(120)

        assertEquals("audio/mpeg", AudioInput.sniff(mp3Bytes, null, "song.mp3"))
        assertEquals("audio/flac", AudioInput.sniff(flacBytes, null, "song.flac"))
        assertEquals("audio/ogg", AudioInput.sniff(oggBytes, null, "song.ogg"))
        assertEquals("audio/opus", AudioInput.sniff(opusBytes, null, "song.opus"))
        assertEquals("audio/mp4", AudioInput.sniff(m4aBytes, null, "song.m4a"))

        assertTrue(VoicePayload.playable(mp3Bytes))
        assertTrue(VoicePayload.playable(flacBytes))
        assertTrue(VoicePayload.playable(oggBytes))
        assertTrue(VoicePayload.playable(m4aBytes))

        val payload = turnsJson(
            listOf(
                Turn(
                    "user",
                    "Listen",
                    audios = listOf("data:audio/mpeg;base64,SUQz", "data:audio/mp4;base64,bTRh"),
                )
            ),
            anthropic = false,
        )
        val parts = payload.getJSONObject(0).getJSONArray("content")
        val formats = (0 until parts.length())
            .map { parts.getJSONObject(it) }
            .filter { it.getString("type") == "input_audio" }
            .map { it.getJSONObject("input_audio").getString("format") }
        assertEquals(listOf("mp3", "m4a"), formats)
    }

    @Test
    fun portraitLandscapeAndUltrawideImagesFitWithoutCroppingInPreviewAndFullscreen() {
        val ctx = compose.activity
        val specs = listOf(
            "portrait" to (900 to 1600),
            "landscape" to (1600 to 900),
            "ultrawide" to (2100 to 900),
            "tall_strip" to (400 to 1000),
        )
        for ((name, dims) in specs) {
            val (w, h) = dims
            val fitted = ViewerTransform.fittedSize(411f, 891f, w.toFloat(), h.toFloat())
            assertEquals("Aspect ratio must be preserved in fullscreen for $name", w.toFloat() / h.toFloat(), fitted.width / fitted.height, 0.01f)
            assertTrue("Width must fit viewport without clipping for $name", fitted.width <= 411.01f)
            assertTrue("Height must fit viewport without clipping for $name", fitted.height <= 891.01f)
        }

        val imgFile = File(ctx.cacheDir, "tall-portrait-check.png")
        val bmp = Bitmap.createBitmap(90, 160, Bitmap.Config.ARGB_8888).apply { eraseColor(AndroidColor.BLUE) }
        imgFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

        compose.setContent {
            FlakTheme {
                Box(Modifier.size(320.dp)) {
                    GeneratedGrid(listOf("image/png|${imgFile.absolutePath}"), onOpen = {})
                    ZoomableImage(imgFile, "full frame")
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("zoomable-image").assertIsDisplayed()
        compose.onAllNodesWithText("Повтор", substring = true).assertCountEquals(0)
    }

    @Test
    fun toolsSheetVideoRadioExitsBackToChatMode() {
        var modeSet: ComposerMode? = null
        compose.setContent {
            FlakTheme {
                ToolsSheet(
                    ChatUiState(mode = ComposerMode.VIDEO, videoModuleEnabled = true),
                    ComposerActions(
                        onDraft = {},
                        onSend = {},
                        onStop = {},
                        onAttachCamera = {},
                        onAttachGallery = {},
                        onAttachFile = {},
                        onPaste = {},
                        onRemoveAttachment = {},
                        onMode = { modeSet = it },
                        onReasoning = {},
                        onVoice = null,
                        onPickModel = {},
                    ),
                ) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("tool-radio-video").assertIsDisplayed().performClick()
        assertEquals(ComposerMode.CHAT, modeSet)
    }

    @Test
    fun croppedPhotoBannerShowsWiderFramingButtonAndTriggersAction() {
        val imgFile = java.io.File.createTempFile("cropped-photo-", ".png").apply { deleteOnExit() }
        val bmp = Bitmap.createBitmap(100, 150, Bitmap.Config.ARGB_8888).apply { eraseColor(AndroidColor.GRAY) }
        imgFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

        val msg = Message(
            id = "m-crop-1",
            conversationId = "c-crop",
            role = "assistant",
            text = "Ось кадр.",
            images = JSONArray(listOf("image/png|${imgFile.absolutePath}")).toString(),
            meta = JSONObject().put(
                "visual",
                JSONObject()
                    .put("framingStatus", AnatomyConsistency.FRAMING_CROPPED)
                    .put("outOfFrame", JSONArray(listOf("hands", "feet")))
                    .put("rawRequest", "біля вікна"),
            ).toString(),
        )
        var widerTriggeredFor: String? = null
        compose.setContent {
            FlakTheme {
                CompositionLocalProvider(
                    LocalPhotoActions provides PhotoActions(
                        retry = {},
                        regenerate = {},
                        changeModel = {},
                        widerFraming = { widerTriggeredFor = it.id },
                    ),
                ) {
                    AssistantMessage(
                        item = ChatItem.Assistant(msg, tools = emptyList(), last = true),
                        running = false,
                        onRetry = {},
                        onContinue = {},
                        onBranch = {},
                        onOpenImage = {},
                        onDelete = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("cropped-frame-banner").assertIsDisplayed()
        compose.onNodeWithTag("wider-framing-action").assertIsDisplayed().performClick()
        assertEquals("m-crop-1", widerTriggeredFor)
        val adjusted = AnatomyConsistency.widerFramingPromptAdjustment("Standing by the window", listOf("hands", "feet"))
        assertTrue(adjusted.contains("Standing by the window"))
        assertTrue(adjusted.contains("hands") && adjusted.contains("feet"))
    }
}
