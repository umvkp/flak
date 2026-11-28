package dev.flak.ai.domain.context

import dev.flak.ai.data.*
import dev.flak.ai.domain.Capability
import dev.flak.ai.domain.Support
import dev.flak.ai.domain.capabilityMatrix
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

    /**
     * A shared chat of several characters and the user (docs/CHARACTER_ROOM_DESIGN.md). It has no voice of its own: each turn
     * runs as one member's [CharacterChat] on this conversation ([dev.flak.ai.domain.ChatSettings.roomSpeaker]).
     */
    data class Room(override val conversation: Conversation, val members: List<Character>) : ConversationScope {
        override val project: Project? = null
    }

    /** Owner was deleted: retain history, but never silently execute as an ordinary chat. */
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
                is Room -> "Room"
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
        scopeOf(c, { dao.project(it) }, { dao.agent(it) }, { characters.character(it) }, { characters.state(it) })

    /** One member's turn in a room: that character's own chat scope on the room's conversation. */
    suspend fun member(room: ConversationScope.Room, characterId: String): ConversationScope.CharacterChat? =
        room.members.firstOrNull { it.id == characterId }?.let { ch ->
            val profile = dev.flak.ai.domain.character.CharacterProfile.parse(ch.profile)
            ConversationScope.CharacterChat(room.conversation, ch, characters.state(ch.id), ch.projectId?.takeIf { profile.useProjectContext }?.let { dao.project(it) })
        }

    companion object {
        /**
         * A conversation's scope from its owner's rows, however they are read: the requests read them from the database
         * ([resolve]), the chat's screen from the lists it already holds (MODEL-01). One rule for which owner and which project
         * count; [state] may give null where a character's state is not needed.
         */
        inline fun scopeOf(
            c: Conversation,
            project: (String) -> Project?,
            agent: (String) -> Agent?,
            character: (String) -> Character?,
            state: (String) -> CharacterState?,
        ): ConversationScope =
            when (c.kind) {
                ConversationType.MAIN -> ConversationScope.Main(c)
                ConversationType.PROJECT -> c.ownerId?.let { project(it) }?.let { ConversationScope.ProjectChat(c, it) } ?: ConversationScope.Orphaned(c)
                ConversationType.AGENT ->
                    c.ownerId?.let { agent(it) }?.let { a ->
                        // The agent's own project is authoritative; the conversation's projectId is grouping only.
                        ConversationScope.AgentChat(c, a, a.projectId?.let { project(it) })
                    } ?: ConversationScope.Orphaned(c)
                ConversationType.CHARACTER ->
                    c.ownerId?.let { character(it) }?.let { ch ->
                        val profile = dev.flak.ai.domain.character.CharacterProfile.parse(ch.profile)
                        ConversationScope.CharacterChat(c, ch, state(ch.id), ch.projectId?.takeIf { profile.useProjectContext }?.let { project(it) })
                    } ?: ConversationScope.Orphaned(c)
                // Members deleted since are left out; a room with fewer than two left cannot talk.
                ConversationType.ROOM ->
                    c.config.room?.members.orEmpty().mapNotNull { character(it) }
                        .takeIf { it.size >= 2 }?.let { ConversationScope.Room(c, it) } ?: ConversationScope.Orphaned(c)
            }
    }
}

/**
 * Effective model: conversation override → owner default (agent/character/project) → application
 * default. Image execution follows an explicit policy; a separate generator is optional.
 */
@Singleton
class ModelResolver @Inject constructor(private val models: ModelRepository, private val prefs: Preferences) {
    data class Resolved(val provider: ProviderEntity, val model: ModelEntity, val source: String)
    enum class ImageAvailability { AVAILABLE, DISABLED, NO_MODEL, UNSUPPORTED_GENERATION, UNSUPPORTED_EDIT }
    data class ImageResolution(val mode: ImageRoutingMode, val target: Resolved?, val availability: ImageAvailability)

    /**
     * MODEL-01: which model a chat uses for each slot is decided here once, for its requests (the suspend functions below read
     * the settings and the models from the database) and for its screen (`ChatViewModel` reads them from the catalog it holds).
     * [settings] are the app's; [find] reads a model ref; [info] its capabilities. Never a chain of the screen's own: it showed
     * one model while a request went to another.
     */
    companion object {
        fun imageCapability(info: dev.flak.ai.domain.ModelInfo, mode: ImageRoutingMode, edit: Boolean = false): ImageAvailability {
            if (mode == ImageRoutingMode.NONE) return ImageAvailability.DISABLED
            val capabilities = info.capabilityMatrix()
            val generation = capabilities[Capability.IMAGE_GENERATION] == Support.SUPPORTED &&
                (mode == ImageRoutingMode.SEPARATE_GENERATOR || info.modalitySource == "provider" || info.userConfigured || info.api == dev.flak.ai.domain.ModelApi.IMAGES)
            return when {
                !generation -> ImageAvailability.UNSUPPORTED_GENERATION
                edit && capabilities[Capability.IMAGE_EDITING] != Support.SUPPORTED -> ImageAvailability.UNSUPPORTED_EDIT
                else -> ImageAvailability.AVAILABLE
            }
        }

        /** The text model a chat names, and who named it; null when the chat names none. */
        fun textRef(scope: ConversationScope, settings: Map<String, String>): Pair<String, String>? =
            listOfNotNull(
                scope.conversation.modelOverride.takeIf { it.isNotBlank() }?.let { it to "conversation" },
                when (scope) {
                    is ConversationScope.AgentChat -> scope.agent.model.takeIf { it.isNotBlank() }?.let { it to "agent" } ?: scope.project?.textModel?.takeIf { it.isNotBlank() }?.let { it to "project" }
                    is ConversationScope.CharacterChat -> scope.character.textModel.takeIf { it.isNotBlank() }?.let { it to "character" } ?: scope.project?.textModel?.takeIf { it.isNotBlank() }?.let { it to "project" }
                    is ConversationScope.ProjectChat -> scope.project.textModel.takeIf { it.isNotBlank() }?.let { it to "project" }
                    else -> null
                },
                settings[ModelSlot.TEXT.key]?.takeIf { it.isNotBlank() }?.let { it to "global" },
            ).firstOrNull()

        inline fun textOf(scope: ConversationScope, settings: Map<String, String>, find: (String) -> Pair<ProviderEntity, ModelEntity>?, info: (ModelEntity) -> dev.flak.ai.domain.ModelInfo): Resolved? {
            if (scope is ConversationScope.Orphaned) return null
            // A chat whose model the user picks has only that one: nothing from the owner or the app is put in its place.
            val (ref, source) = if (scope.conversation.config.chooseModel == true)
                (scope.conversation.modelOverride.takeIf { it.isNotBlank() } ?: return null) to "conversation"
            else textRef(scope, settings) ?: return null
            // A configured owner/conversation model is authoritative. If it disappeared from the
            // catalog, fail visibly instead of silently billing the global default under another ID.
            return find(ref)?.takeIf { ModelSlot.TEXT.accepts(info(it.second)) }?.let { Resolved(it.first, it.second, source) }
        }

        fun imageModeOf(scope: ConversationScope?, settings: Map<String, String>): ImageRoutingMode {
            val ownerModel = when (scope) {
                is ConversationScope.CharacterChat -> scope.character.imageModel.ifBlank { scope.project?.imageModel.orEmpty() }
                else -> scope?.project?.imageModel
            }?.takeIf { it.isNotBlank() }
            return ImageRoutingMode.effective(scope?.conversation?.config, ownerModel, settings)
        }

        fun separateImageRef(scope: ConversationScope?, settings: Map<String, String>): Pair<String, String>? =
            listOfNotNull(
                scope?.conversation?.config?.imageModel?.let { it to "conversation" },
                (scope as? ConversationScope.CharacterChat)?.character?.imageModel?.takeIf { it.isNotBlank() }?.let { it to "character" },
                scope?.project?.imageModel?.takeIf { it.isNotBlank() }?.let { it to "project" },
                settings[ModelSlot.IMAGE.key]?.takeIf { it.isNotBlank() }?.let { it to "global" },
            ).firstOrNull()

        inline fun separateImageOf(scope: ConversationScope?, settings: Map<String, String>, find: (String) -> Pair<ProviderEntity, ModelEntity>?): Resolved? {
            val (ref, source) = separateImageRef(scope, settings) ?: return null
            return find(ref)?.let { Resolved(it.first, it.second, source) }
        }

        /** Resolve the actual provider request target; never cross modes as a fallback. */
        inline fun imageResolutionOf(
            scope: ConversationScope?,
            settings: Map<String, String>,
            edit: Boolean,
            primary: Pair<ProviderEntity, ModelEntity>?,
            find: (String) -> Pair<ProviderEntity, ModelEntity>?,
            info: (ModelEntity) -> dev.flak.ai.domain.ModelInfo,
        ): ImageResolution {
            if (scope is ConversationScope.Orphaned)
                return ImageResolution(ImageRoutingMode.NONE, null, ImageAvailability.NO_MODEL)
            if (!MediaModule.PHOTO.enabled(settings))
                return ImageResolution(ImageRoutingMode.NONE, null, ImageAvailability.DISABLED)
            val mode = imageModeOf(scope, settings)
            if (mode == ImageRoutingMode.NONE) return ImageResolution(mode, null, ImageAvailability.DISABLED)
            val target = when (mode) {
                ImageRoutingMode.PRIMARY_MODEL -> primary?.let { Resolved(it.first, it.second, "turn primary") }
                    ?: if (scope != null) textOf(scope, settings, find, info)
                    else settings[ModelSlot.TEXT.key]?.takeIf { it.isNotBlank() }?.let { ref -> find(ref)?.let { Resolved(it.first, it.second, "global") } }
                ImageRoutingMode.SEPARATE_GENERATOR -> separateImageOf(scope, settings, find)
                ImageRoutingMode.NONE -> null
            } ?: return separateImageOf(scope, settings, find)?.let { generator ->
                ImageResolution(ImageRoutingMode.SEPARATE_GENERATOR, generator,
                    imageCapability(info(generator.model), ImageRoutingMode.SEPARATE_GENERATOR, edit))
            } ?: ImageResolution(mode, null, ImageAvailability.NO_MODEL)
            val capability = imageCapability(info(target.model), mode, edit)
            if (mode == ImageRoutingMode.PRIMARY_MODEL && capability == ImageAvailability.UNSUPPORTED_GENERATION) {
                // CHAT and IMAGE are independent roles. Keep the selected chat model untouched; use
                // only an explicitly configured image generator, never choose an arbitrary paid model.
                val generator = separateImageOf(scope, settings, find)
                if (generator != null) return ImageResolution(ImageRoutingMode.SEPARATE_GENERATOR, generator,
                    imageCapability(info(generator.model), ImageRoutingMode.SEPARATE_GENERATOR, edit))
                return ImageResolution(ImageRoutingMode.SEPARATE_GENERATOR, null, ImageAvailability.NO_MODEL)
            }
            return ImageResolution(mode, target, capability)
        }

        inline fun researchOf(scope: ConversationScope?, settings: Map<String, String>, find: (String) -> Pair<ProviderEntity, ModelEntity>?, info: (ModelEntity) -> dev.flak.ai.domain.ModelInfo): Resolved? {
            val configured = listOfNotNull(
                // The chat's own research model (ChatViewModel.chooseResearchModel): shown in the chat since RC3, never used until
                // MODEL-01 — Deep Research went to the project's or the app's model under the one the chat named.
                scope?.conversation?.config?.researchModel?.takeIf { it.isNotBlank() }?.let { it to "conversation" },
                scope?.project?.researchModel?.takeIf { it.isNotBlank() }?.let { it to "project" },
                settings[ModelSlot.RESEARCH.key]?.takeIf { it.isNotBlank() }?.let { it to "global" },
            ).firstOrNull() ?: return textOf(scope ?: return null, settings, find, info)
            return find(configured.first)?.takeIf { ModelSlot.RESEARCH.accepts(info(it.second)) }?.let { Resolved(it.first, it.second, configured.second) }
        }

        /** Video model selection: chat → owner → app default; an invalid explicit choice never falls through. */
        inline fun videoOf(scope: ConversationScope?, settings: Map<String, String>, find: (String) -> Pair<ProviderEntity, ModelEntity>?, info: (ModelEntity) -> dev.flak.ai.domain.ModelInfo): Resolved? {
            if (scope is ConversationScope.Orphaned) return null
            val (ref, source) = listOfNotNull(
                scope?.conversation?.config?.videoModel?.let { it to "conversation" },
                (scope as? ConversationScope.CharacterChat)?.character?.videoModel?.takeIf { it.isNotBlank() }?.let { it to "character" },
                scope?.project?.videoModel?.takeIf { it.isNotBlank() }?.let { it to "project" },
                settings[ModelSlot.VIDEO.key]?.takeIf { it.isNotBlank() }?.let { it to "global" },
            ).firstOrNull() ?: return null
            return find(ref)?.takeIf { ModelSlot.VIDEO.accepts(info(it.second)) }?.let { Resolved(it.first, it.second, source) }
        }
    }

    private suspend fun settings() = prefs.values.first()

    suspend fun text(scope: ConversationScope): Resolved? = textOf(scope, settings(), { models.resolve(it) }, models::info)

    /** The model that writes a character photo's scene brief: her own, else the user's default (IMG-67, IMG-84); null: the chat's text model. */
    suspend fun photoBrief(character: Character? = null): Resolved? =
        listOf(character?.photoBriefModel.orEmpty() to "character", settings()[ModelSlot.PHOTO_BRIEF.key].orEmpty() to "global")
            .filter { it.first.isNotBlank() }.firstNotNullOfOrNull { (ref, source) ->
                models.resolve(ref)?.takeIf { ModelSlot.PHOTO_BRIEF.accepts(models.info(it.second)) }?.let { Resolved(it.first, it.second, source) }
            }

    /** PHOTO-QC-01: the vision model that checks her photo — hers, else the global one; null: no check. */
    suspend fun photoCheck(character: Character? = null): Resolved? =
        listOf(character?.photoCheckModel.orEmpty() to "character", settings()[ModelSlot.PHOTO_CHECK.key].orEmpty() to "global")
            .filter { it.first.isNotBlank() }.firstNotNullOfOrNull { (ref, source) ->
                models.resolve(ref)?.takeIf { ModelSlot.PHOTO_CHECK.accepts(models.info(it.second)) }?.let { Resolved(it.first, it.second, source) }
            }

    suspend fun imageMode(scope: ConversationScope?): ImageRoutingMode = imageModeOf(scope, settings())

    suspend fun imageResolution(scope: ConversationScope?, edit: Boolean = false, primary: Pair<ProviderEntity, ModelEntity>? = null): ImageResolution =
        imageResolutionOf(scope, settings(), edit, primary, { models.resolve(it) }, models::info)

    suspend fun image(scope: ConversationScope?): Resolved? = imageResolution(scope).takeIf { it.availability == ImageAvailability.AVAILABLE }?.target

    suspend fun requireImage(scope: ConversationScope?, edit: Boolean = false, frozen: ImageResolution? = null): Resolved {
        val resolution = frozen ?: imageResolution(scope, edit)
        val availability = if (edit && resolution.availability == ImageAvailability.AVAILABLE && resolution.target != null)
            imageCapability(models.info(resolution.target.model), resolution.mode, edit = true)
            else resolution.availability
        return resolution.target?.takeIf { availability == ImageAvailability.AVAILABLE }
            ?: throw ImageRouteUnavailable(resolution.mode, availability)
    }

    suspend fun research(scope: ConversationScope?): Resolved? = researchOf(scope, settings(), { models.resolve(it) }, models::info)

    suspend fun video(scope: ConversationScope?): Resolved? = videoOf(scope, settings(), { models.resolve(it) }, models::info)
}

class ImageRouteUnavailable(val mode: ImageRoutingMode, val availability: ModelResolver.ImageAvailability) : IllegalStateException(
    when (availability) {
        ModelResolver.ImageAvailability.DISABLED -> "Генерацію зображень вимкнено в налаштуваннях."
        ModelResolver.ImageAvailability.NO_MODEL -> "Генератор зображень не налаштовано або він недоступний. Оберіть модель у налаштуваннях зображень; модель чату змінювати не потрібно."
        ModelResolver.ImageAvailability.UNSUPPORTED_GENERATION -> "Обрана ${if (mode == ImageRoutingMode.PRIMARY_MODEL) "основна модель" else "модель зображень"} не має підтвердженої можливості генерації зображень."
        ModelResolver.ImageAvailability.UNSUPPORTED_EDIT -> "Обрана модель не підтримує редагування зображень."
        ModelResolver.ImageAvailability.AVAILABLE -> "Зображення недоступне."
    }
)
