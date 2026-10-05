package dev.flak.ai

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import dev.flak.ai.data.CatalogEntry
import dev.flak.ai.data.Conversation
import dev.flak.ai.data.ConversationType
import dev.flak.ai.data.ModelEntity
import dev.flak.ai.domain.ModelAvailability
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.ui.chat.ActiveContextPill
import dev.flak.ai.ui.chat.ChatUiState
import dev.flak.ai.ui.models.ModelRow
import dev.flak.ai.ui.theme.FlakTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** UI regressions found during the Pixel 10 device audit (FlaK 2.0 RC1). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class AuditUiTest {
    @get:Rule val compose = createComposeRule()

    private fun imageModel(raw: JSONObject): CatalogEntry {
        raw.put("_api", "images").put("architecture", JSONObject().put("input_modalities", JSONArray().put("text")).put("output_modalities", JSONArray().put("image")))
        val entity = ModelEntity("or", raw.getString("id"), raw.getString("name"), raw.toString(), true)
        return CatalogEntry(entity, ModelInfo.parse(raw), "OpenRouter")
    }

    @Test
    fun anImageModelShowsTheAdultBadgeOnlyWhenItsMetadataDeclaresIt() {
        val declared = imageModel(JSONObject().put("id", "vendor/declared").put("name", "Declared").put("content_rating", "adult"))
        val tagged = imageModel(JSONObject().put("id", "vendor/tagged").put("name", "Tagged").put("tags", JSONArray().put("nsfw")))
        // A name or an unmoderated route is not a declaration: no badge.
        val plain = imageModel(JSONObject().put("id", "vendor/nsfw-uncensored-18plus").put("name", "Uncensored NSFW 18+")
            .put("top_provider", JSONObject().put("is_moderated", false)))
        compose.setContent {
            FlakTheme {
                androidx.compose.foundation.layout.Column {
                    listOf(declared, tagged, plain).forEach { ModelRow(it, ModelAvailability.Available, local = false, selected = false, onClick = {}, onFavorite = {}, onInfo = {}) }
                }
            }
        }
        compose.onAllNodesWithTag("model-adult-badge", useUnmergedTree = true).assertCountEquals(2)
    }

    @Test
    fun aProjectChatPillShowsTheProjectIconNotItsInitial() {
        val chat = Conversation.project("p1")
        compose.setContent {
            FlakTheme {
                ActiveContextPill(ChatUiState(conversation = chat, ownerType = ConversationType.PROJECT, projectName = "Аудит FlaK", ownerAvatar = "📁"), onClick = {})
            }
        }
        compose.onAllNodesWithText("📁", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithText("А", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun aCharacterChatPillShowsThePhotoAvatarNotTheInitial() {
        val file = java.io.File(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "avatar-test.png").apply {
            android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888).let { b -> outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
        }
        val chat = Conversation(type = ConversationType.CHARACTER.name, ownerId = "c1", title = "Юлія")
        compose.setContent {
            FlakTheme {
                ActiveContextPill(ChatUiState(conversation = chat, ownerType = ConversationType.CHARACTER, ownerAvatar = "avatar:${file.absolutePath}"), onClick = {})
            }
        }
        compose.onAllNodesWithText("Ю", useUnmergedTree = true).assertCountEquals(0)
    }
}
