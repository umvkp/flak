package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.context.*
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ImageRoutingPolicyTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var resolver: ConversationResolver
    @Inject lateinit var models: ModelResolver
    private lateinit var provider: ProviderEntity

    @Before fun setUp() = runBlocking {
        hilt.inject()
        provider = Fixtures.seedProvider(dao, prefs)
        val multimodal = JSONObject().put("id", "assistant-multimodal").put("_api", "chat")
            .put("architecture", JSONObject().put("input_modalities", JSONArray(listOf("text", "image"))).put("output_modalities", JSONArray(listOf("text", "image"))))
            .put("supported_parameters", JSONObject().put("input_references", JSONObject().put("type", "range").put("min", 0).put("max", 4)))
        dao.saveModels(listOf(ModelEntity(provider.id, "assistant-multimodal", "Multimodal", multimodal.toString(), true)))
    }

    @Test fun primaryModeUsesTheConversationalModelAndSwitchesOnTheNextTurn() = runBlocking {
        prefs.set("imageModel", "")
        prefs.set(ImageRoutingMode.KEY, ImageRoutingMode.PRIMARY_MODEL.name)
        prefs.set("textModel", "or|assistant-multimodal")
        val chat = Conversation().also { dao.save(it) }
        val first = models.imageResolution(resolver.resolve(chat.id))
        assertEquals(ImageRoutingMode.PRIMARY_MODEL, first.mode)
        assertEquals(ModelResolver.ImageAvailability.AVAILABLE, first.availability)
        assertEquals("assistant-multimodal", first.target?.model?.id)
        dao.modelOverride(chat.id, "or|anthropic/claude-opus-5.5")
        val next = models.imageResolution(resolver.resolve(chat.id))
        assertEquals(ModelResolver.ImageAvailability.NO_MODEL, next.availability)
        assertNull(next.target)
        assertEquals("assistant-multimodal", first.target?.model?.id) // running turn's snapshot is immutable
    }

    @Test fun legacySeparateGeneratorSurvivesSwitchAndCanBeDisabledWithoutDeletingItsSelection() = runBlocking {
        prefs.set("textModel", "or|assistant-multimodal")
        val chat = Conversation(chatConfig = ChatConfig(imageModel = "or|openai/gpt-image-2.5-flare").toJson()).also { dao.save(it) }
        var scope = resolver.resolve(chat.id)
        assertEquals(ImageRoutingMode.SEPARATE_GENERATOR, models.imageResolution(scope).mode)
        assertEquals("openai/gpt-image-2.5-flare", models.imageResolution(scope).target?.model?.id)
        dao.modelOverride(chat.id, "or|anthropic/claude-opus-5.5")
        scope = resolver.resolve(chat.id)
        assertEquals("openai/gpt-image-2.5-flare", models.imageResolution(scope).target?.model?.id)
        dao.save(dao.conversation(chat.id)!!.copy(chatConfig = ChatConfig(imageModel = "or|openai/gpt-image-2.5-flare", imageRoutingMode = ImageRoutingMode.PRIMARY_MODEL.name).toJson()))
        scope = resolver.resolve(chat.id)
        assertEquals("openai/gpt-image-2.5-flare", models.imageResolution(scope).target?.model?.id)
        dao.save(dao.conversation(chat.id)!!.copy(chatConfig = ChatConfig(imageModel = "or|openai/gpt-image-2.5-flare", imageRoutingMode = ImageRoutingMode.NONE.name).toJson()))
        scope = resolver.resolve(chat.id)
        assertEquals(ModelResolver.ImageAvailability.DISABLED, models.imageResolution(scope).availability)
        assertNull(models.imageResolution(scope).target)
        dao.save(dao.conversation(chat.id)!!.copy(chatConfig = ChatConfig(imageModel = "or|openai/gpt-image-2.5-flare", imageRoutingMode = ImageRoutingMode.SEPARATE_GENERATOR.name).toJson()))
        assertEquals("openai/gpt-image-2.5-flare", models.imageResolution(resolver.resolve(chat.id)).target?.model?.id)
    }

    @Test fun photoModuleBlocksResolutionWithoutErasingGeneratorAndRestoresAfterEnable() = runBlocking {
        prefs.set("textModel", "or|anthropic/claude-opus-5.5")
        prefs.set("imageModel", "or|openai/gpt-image-2.5-flare")
        val chat = Conversation().also { dao.save(it) }
        val scope = resolver.resolve(chat.id)
        assertEquals("openai/gpt-image-2.5-flare", models.imageResolution(scope).target?.model?.id)
        prefs.set(MediaModule.PHOTO.key, "false")
        assertEquals(ModelResolver.ImageAvailability.DISABLED, models.imageResolution(scope).availability)
        assertNull(models.imageResolution(scope).target)
        prefs.set(MediaModule.PHOTO.key, "true")
        assertEquals("openai/gpt-image-2.5-flare", models.imageResolution(scope).target?.model?.id)
    }
}
