package dev.flak.ai

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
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

    /** VEN-02: the open lock only on a model Venice (or its name) confirms uncensored; its meaning is read out with the row. */
    @Test
    fun theUncensoredMarkIsOnlyOnAConfirmedModel() {
        fun venice(id: String, uncensored: Boolean): CatalogEntry {
            val raw = JSONObject().put("id", id).put("name", id).put("_api", "chat")
                .put("venice", JSONObject().put("uncensored", uncensored).put("traits", JSONArray()))
            return CatalogEntry(ModelEntity("venice", id, id, raw.toString(), true), ModelInfo.parse(raw), "Venice")
        }
        compose.setContent {
            FlakTheme {
                androidx.compose.foundation.layout.Column {
                    listOf(venice("deepseek-v4-1-flash-1017-uncensored", true), venice("grok-4-7", false), venice("kimi-k3", false))
                        .forEach { ModelRow(it, ModelAvailability.Available, local = false, selected = false, onClick = {}, onFavorite = {}, onInfo = {}) }
                }
            }
        }
        compose.onAllNodesWithTag("model-uncensored-badge", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithText("Uncensored", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithContentDescription("A model with minimal restrictions on its replies", substring = true).assertCountEquals(1)
    }

    /**
     * IMG-135 (the user, 2026-11-14: «поставити позначки в списку моделей що вони чи інші не можуть читати референси»): an image model whose
     * catalog says it takes no picture is marked «No references» before it is chosen; an editor and a model that publishes nothing are not.
     */
    @Test
    fun anImageModelThatTakesNoPictureIsMarkedNoReferences() {
        fun venice(id: String, type: String): CatalogEntry {
            val raw = dev.flak.ai.network.VeniceImages.catalogEntry(JSONObject().put("id", id).put("type", type)
                .put("model_spec", JSONObject().put("name", id).put("constraints", JSONObject().put("promptCharacterLimit", 1500))))
            return CatalogEntry(ModelEntity("venice", id, id, raw.toString(), true), ModelInfo.parse(raw, true), "Venice")
        }
        val unknown = JSONObject().put("id", "vendor/some-image").put("name", "vendor/some-image").put("_api", "images")
        compose.setContent {
            FlakTheme {
                androidx.compose.foundation.layout.Column {
                    listOf(venice("lustify-v8", "image"), venice("qwen-edit-uncensored", "inpaint"),
                        CatalogEntry(ModelEntity("x", "vendor/some-image", "vendor/some-image", unknown.toString(), true), ModelInfo.parse(unknown, true), "X"))
                        .forEach { ModelRow(it, ModelAvailability.Available, local = false, selected = false, onClick = {}, onFavorite = {}, onInfo = {}) }
                }
            }
        }
        compose.onAllNodesWithTag("model-no-references-badge", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithText("No references", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithContentDescription("Takes no pictures", substring = true).assertCountEquals(1)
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
        val chat = Conversation(type = ConversationType.CHARACTER.name, ownerId = "c1", title = "Character 2")
        compose.setContent {
            FlakTheme {
                ActiveContextPill(ChatUiState(conversation = chat, ownerType = ConversationType.CHARACTER, ownerAvatar = "avatar:${file.absolutePath}"), onClick = {})
            }
        }
        compose.onAllNodesWithText("Ю", useUnmergedTree = true).assertCountEquals(0)
    }
}
