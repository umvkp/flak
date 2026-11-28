package dev.flak.ai

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ModelAvailabilityService
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.ui.models.ModelPickerSheet
import dev.flak.ai.ui.models.ModelsViewModel
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * MODEL-01 on the screen: the check is beside the model the chat uses, the app's default has its own label. Before, a chat's
 * picker checked Settings' default (MiniMax M3) whatever the chat had chosen.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ModelPickerChoiceUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var models: ModelRepository
    @Inject lateinit var notices: Notices
    @Inject lateinit var availability: ModelAvailabilityService

    @Test fun theCheckIsBesideTheChatsModelAndTheDefaultIsLabelled() {
        hilt.inject()
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val raw = JSONObject(Fixtures.openRouterModels().first { it.getString("id") == "deepseek/deepseek-v4.1-flash" }.toString())
                .put("id", "minimax/minimax-m3").put("name", "MiniMax: MiniMax M3")
            dao.saveModels(listOf(ModelEntity("or", "minimax/minimax-m3", "MiniMax: MiniMax M3", raw.toString(), false)))
            prefs.set(ModelSlot.TEXT.key, "or|minimax/minimax-m3")
        }
        val vm = ModelsViewModel(models, dao, prefs, notices, availability, context)
        compose.setContent {
            ModelPickerSheet(vm, ModelSlot.TEXT, onPicked = {}, selectedRef = "or|deepseek/deepseek-v4.1-flash", onManageProviders = {}) {}
        }
        val selected = context.getString(R.string.model_picker_selected)
        val default = context.getString(R.string.model_picker_default)
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("model-search")).fetchSemanticsNodes().isNotEmpty() }
        fun row(name: String): SemanticsNodeInteraction {
            compose.onNode(hasTestTag("model-search")).performTextClearance()
            compose.onNode(hasTestTag("model-search")).performTextInput(name)
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("model-row") and hasText(name, substring = true)).fetchSemanticsNodes().isNotEmpty() }
            return compose.onAllNodes(hasTestTag("model-row") and hasText(name, substring = true)).onFirst()
        }
        row("DeepSeek V4.1 Flash").assert(hasContentDescription(selected))
        val minimax = row("MiniMax M3")
        minimax.assert(hasText(default, substring = true))
        minimax.assert(hasContentDescription(selected).not())
    }

    /** The user, 2026-10-23 (two screenshots, Seedream 4.5 checked in «Нещодавні» and again in its group): the checked model is listed once. */
    @Test fun theCheckedModelIsListedOnceAtTheTop() {
        hilt.inject()
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val ref = "or|deepseek/deepseek-v4.1-flash"
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            dao.touchModel("or", "deepseek/deepseek-v4.1-flash", System.currentTimeMillis())
        }
        val vm = ModelsViewModel(models, dao, prefs, notices, availability, context)
        compose.setContent { ModelPickerSheet(vm, ModelSlot.TEXT, onPicked = {}, selectedRef = ref, onManageProviders = {}) {} }
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("model-list")).fetchSemanticsNodes().isNotEmpty() }
        val recent = context.getString(R.string.model_recent_title)
        // First in Recent, checked.
        compose.onNode(hasTestTag("model-list")).performScrollToKey("$recent:$ref")
        compose.onAllNodes(hasTestTag("model-row") and hasText("DeepSeek V4.1 Flash", substring = true)).onFirst().assert(hasContentDescription(context.getString(R.string.model_picker_selected)))
        // Not again in its provider's group.
        compose.onNode(hasTestTag("model-list")).performScrollToKey("h:OpenRouter · deepseek")
        org.junit.Assert.assertTrue("its group lists it no more", runCatching { compose.onNode(hasTestTag("model-list")).performScrollToKey("OpenRouter · deepseek:$ref") }.isFailure)
    }
}
