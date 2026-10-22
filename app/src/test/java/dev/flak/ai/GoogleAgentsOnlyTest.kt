package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.domain.connectors.Connector
import dev.flak.ai.domain.connectors.GoogleConnectorConfig
import dev.flak.ai.domain.connectors.GoogleSheetsTools
import dev.flak.ai.domain.context.ConversationScope
import dev.flak.ai.testing.FakeCredentials
import javax.inject.Inject
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FlaK 3.0, direction 6: Google Drive, Docs and Sheets were tools of agents only. OSINT-04 (the user, 2026-10-22: «довести до
 * надійного робочого стану інтеграцію головного чату Flak із Google Drive та Google Docs»): the main and project chats get them with
 * their analysis tools; a character's chat never does, and an agent only those it enabled.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class GoogleAgentsOnlyTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var localTools: LocalTools
    @Inject lateinit var connectors: ConnectorCredentials

    private val info = ModelInfo(
        id = "m", name = "m", description = "", context = 8000, maxOutput = 1000,
        inputModalities = listOf("text"), outputModalities = listOf("text"),
        capabilities = Capabilities(tools = true), params = emptyList(),
        reasoning = ReasoningInfo(false), pricing = Pricing(null, null), api = ModelApi.CHAT,
        userConfigured = false, raw = JSONObject(),
    )

    @Before fun setup() {
        hilt.inject()
        // Every Google scope granted: only the scope decides, never a missing grant.
        val scopes = GoogleConnectorConfig.serviceScopes.values.flatten()
        connectors.saveAccount(Connector.Google().id, StoredConnector(Connector.Google().id, null, scopes, System.currentTimeMillis()))
    }

    @After fun cleanup() { connectors.clearAccount(Connector.Google().id) }

    private fun names(scope: ConversationScope) = ToolRegistry.select(scope, info, localTools, webLocal = true, imageAvailable = true).tools.map { it.name }

    @Test
    fun googleToolsReachOnlyAnAgentThatEnabledThem() {
        val project = Project(id = "p", name = "P")
        val character = Character(id = "c", name = "Lia", assistantMode = true)
        val withGoogle = Agent(id = "a1", name = "Sheets", instruction = "", tools = GoogleSheetsTools.names.joinToString(","))
        val readOnly = Agent(id = "a2", name = "Reader", instruction = "", tools = "google_docs_read,calculator")
        val without = Agent(id = "a3", name = "Plain", instruction = "", tools = "calculator")

        for (scope in listOf(
            ConversationScope.Main(Conversation()),
            ConversationScope.ProjectChat(Conversation(projectId = "p"), project),
            ConversationScope.CharacterChat(Conversation.character(character), character, null, null),
            ConversationScope.AgentChat(Conversation.agent(without), without, null),
        )) assertTrue("$scope: ${names(scope)}", names(scope).none { it in GoogleSheetsTools.names })

        assertEquals(GoogleSheetsTools.names, names(ConversationScope.AgentChat(Conversation.agent(withGoogle), withGoogle, null)).filter { it in GoogleSheetsTools.names }.toSet())
        assertEquals(listOf("google_docs_read"), names(ConversationScope.AgentChat(Conversation.agent(readOnly), readOnly, null)).filter { it in GoogleSheetsTools.names })
    }

    @Test
    fun anAgentGetsNoGoogleToolWhoseScopeIsNotGranted() {
        connectors.saveAccount(Connector.Google().id, StoredConnector(Connector.Google().id, null, listOf(GoogleSheetsTools.DOCS_READ), System.currentTimeMillis()))
        val agent = Agent(id = "a1", name = "All", instruction = "", tools = GoogleSheetsTools.names.joinToString(","))
        assertEquals(listOf("google_docs_read"), names(ConversationScope.AgentChat(Conversation.agent(agent), agent, null)).filter { it in GoogleSheetsTools.names })
    }

    @Test
    fun everyGoogleToolCanBeEnabledInTheAgentEditor() {
        assertTrue(ToolCatalog.all.map { it.name }.containsAll(GoogleSheetsTools.names))
    }

    @Test fun googleToolsReachTheMainAndProjectChatsWithTheirAnalysisTools() {
        val main = ConversationScope.Main(Conversation())
        val project = ConversationScope.ProjectChat(Conversation(projectId = "p"), Project(id = "p", name = "P"))
        fun withAnalysis(scope: ConversationScope) = ToolRegistry.select(scope, info, localTools, webLocal = true, imageAvailable = true, analysis = true).tools.map { it.name }
        for (scope in listOf(main, project)) {
            assertEquals("$scope", GoogleSheetsTools.names + GoogleSheetsTools.DRIVE_IMPORT, withAnalysis(scope).filter { it in GoogleSheetsTools.names || it == GoogleSheetsTools.DRIVE_IMPORT }.toSet())
            assertTrue(withAnalysis(scope).containsAll(listOf("calculator", "current_datetime", "telegram_channel", "dataset_query")))
        }
        val character = Character(id = "c", name = "Lia", assistantMode = true)
        assertTrue("a character's chat never", withAnalysis(ConversationScope.CharacterChat(Conversation.character(character), character, null, null)).none { it in GoogleSheetsTools.names })
        // On by default in the main chat, off where the chat's settings say so, never for a character.
        assertTrue(ToolRegistry.analysis(main, emptyMap()))
        assertFalse(ToolRegistry.analysis(main, mapOf(ToolRegistry.ANALYSIS_KEY to "false")))
        assertFalse(ToolRegistry.analysis(ConversationScope.Main(Conversation(chatConfig = ChatConfig(analysis = false).toJson())), emptyMap()))
        assertFalse(ToolRegistry.analysis(ConversationScope.CharacterChat(Conversation.character(character), character, null, null), emptyMap()))
    }
}
