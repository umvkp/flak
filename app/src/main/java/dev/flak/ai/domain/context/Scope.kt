package dev.flak.ai.domain.context

import dev.flak.ai.data.*
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * What a conversation is allowed to see, resolved strictly from [Conversation.type] and
 * [Conversation.ownerId]. Nothing else (nullable columns, UI state, global selection) can widen it.
 */
sealed interface ConversationScope {
    val conversation: Conversation

    /** Workspace whose instructions/knowledge this scope may use, if any. */
    val project: Project?

    data class Main(override val conversation: Conversation) : ConversationScope {
        override val project: Project? = null
    }

    data class ProjectChat(override val conversation: Conversation, override val project: Project) : ConversationScope

    data class AgentChat(override val conversation: Conversation, val agent: Agent, override val project: Project?) : ConversationScope

    data class CharacterChat(
        override val conversation: Conversation,
        val character: Character,
        val state: CharacterState?,
        /** Project of the character, only when its profile allows project context. */
        override val project: Project?,
    ) : ConversationScope

    /** Owner was deleted: behave like a main chat, never borrow another owner's context. */
    data class Orphaned(override val conversation: Conversation) : ConversationScope {
        override val project: Project? = null
    }

    val label: String
        get() =
            when (this) {
                is Main -> "Chat"
                is ProjectChat -> "Project"
                is AgentChat -> "Agent"
                is CharacterChat -> "Character"
                is Orphaned -> "Chat (owner deleted)"
            }
}

@Singleton
class ConversationResolver
@Inject
constructor(private val dao: LumaDao, private val characters: CharacterDao) {
    suspend fun resolve(conversationId: String): ConversationScope {
        val c = dao.conversation(conversationId) ?: error("Conversation not found")
        return resolve(c)
    }

    suspend fun resolve(c: Conversation): ConversationScope =
        when (c.kind) {
            ConversationType.MAIN -> ConversationScope.Main(c)
            ConversationType.PROJECT -> c.ownerId?.let { dao.project(it) }?.let { ConversationScope.ProjectChat(c, it) } ?: ConversationScope.Orphaned(c)
            ConversationType.AGENT ->
                c.ownerId?.let { dao.agent(it) }?.let { agent ->
                    // The agent's own project is authoritative; the conversation's projectId is grouping only.
                    ConversationScope.AgentChat(c, agent, agent.projectId?.let { dao.project(it) })
                } ?: ConversationScope.Orphaned(c)
            ConversationType.CHARACTER ->
                c.ownerId?.let { characters.character(it) }?.let { ch ->
                    val profile = dev.flak.ai.domain.character.CharacterProfile.parse(ch.profile)
                    ConversationScope.CharacterChat(c, ch, characters.state(ch.id), ch.projectId?.takeIf { profile.useProjectContext }?.let { dao.project(it) })
                } ?: ConversationScope.Orphaned(c)
        }
}

/**
 * Effective model: conversation override → owner default (agent/character/project) → application
 * default. Image models follow the same chain independently of the text model.
 */
@Singleton
class ModelResolver @Inject constructor(private val models: ModelRepository, private val prefs: Preferences) {
    data class Resolved(val provider: ProviderEntity, val model: ModelEntity, val source: String)

    suspend fun text(scope: ConversationScope): Resolved? {
        val chain =
            listOfNotNull(
                scope.conversation.modelOverride.takeIf { it.isNotBlank() }?.let { it to "conversation" },
                when (scope) {
                    is ConversationScope.AgentChat -> scope.agent.model.takeIf { it.isNotBlank() }?.let { it to "agent" } ?: scope.project?.textModel?.takeIf { it.isNotBlank() }?.let { it to "project" }
                    is ConversationScope.CharacterChat -> scope.character.textModel.takeIf { it.isNotBlank() }?.let { it to "character" } ?: scope.project?.textModel?.takeIf { it.isNotBlank() }?.let { it to "project" }
                    is ConversationScope.ProjectChat -> scope.project.textModel.takeIf { it.isNotBlank() }?.let { it to "project" }
                    else -> null
                },
                prefs.values.first()[ModelSlot.TEXT.key]?.takeIf { it.isNotBlank() }?.let { it to "global" },
            )
        return first(chain)
    }

    suspend fun image(scope: ConversationScope?): Resolved? {
        val chain =
            listOfNotNull(
                scope?.conversation?.let { dev.flak.ai.data.ChatConfig.of(it).imageModel }?.let { it to "conversation" },
                (scope as? ConversationScope.CharacterChat)?.character?.imageModel?.takeIf { it.isNotBlank() }?.let { it to "character" },
                scope?.project?.imageModel?.takeIf { it.isNotBlank() }?.let { it to "project" },
                prefs.values.first()[ModelSlot.IMAGE.key]?.takeIf { it.isNotBlank() }?.let { it to "global" },
            )
        return first(chain)
    }

    suspend fun research(scope: ConversationScope?): Resolved? {
        val chain =
            listOfNotNull(
                scope?.project?.researchModel?.takeIf { it.isNotBlank() }?.let { it to "project" },
                prefs.values.first()[ModelSlot.RESEARCH.key]?.takeIf { it.isNotBlank() }?.let { it to "global" },
            )
        return first(chain) ?: text(scope ?: return null)
    }

    private suspend fun first(chain: List<Pair<String, String>>): Resolved? {
        for ((ref, source) in chain) models.resolve(ref)?.let { return Resolved(it.first, it.second, source) }
        return null
    }
}
