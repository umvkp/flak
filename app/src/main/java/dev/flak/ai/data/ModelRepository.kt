package dev.flak.ai.data

import dev.flak.ai.domain.ModelApi
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.network.ConnectionResult
import dev.flak.ai.network.ConnectionStatus
import dev.flak.ai.network.ProviderClient
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.*
import org.json.JSONObject

/** Which global selection a model picker edits. */
enum class ModelSlot(val key: String, val label: String) {
    TEXT("textModel", "Текст"),
    IMAGE("imageModel", "Зображення"),
    VIDEO("videoModel", "Відео"),
    RESEARCH("researchModel", "Дослідження"),
    /**
     * IMG-67 (the user, 2026-10-24: the model that describes a character photo's scene): set, it writes every character photo's
     * scene brief in place of the chat's model; unset, the chat's model does, as before. A slow or reasoning chat model failed the
     * photo before any generator (12:28, Aion 3.5 Mini: «no answer in 45 s»).
     */
    PHOTO_BRIEF("photoBriefModel", "Опис фото"),
    /**
     * PHOTO-QC-01 (the user, 2026-11-14): the vision model that checks her delivered photo beside her face reference; set, a photo
     * with a hard defect it names is made once more; unset, nothing is checked (no paid call the user did not choose).
     */
    PHOTO_CHECK("photoCheckModel", "Перевірка фото"),
    EMBEDDING("embeddingModel", "Embeddings");

    fun enabled(values: Map<String, String>): Boolean = when (this) {
        IMAGE, PHOTO_BRIEF, PHOTO_CHECK -> MediaModule.PHOTO.enabled(values)
        VIDEO -> MediaModule.VIDEO.enabled(values)
        else -> true
    }

    fun accepts(info: ModelInfo): Boolean =
        when (this) {
            TEXT,
            RESEARCH,
            PHOTO_BRIEF -> info.api == ModelApi.CHAT && info.capabilities.text
            PHOTO_CHECK -> info.api == ModelApi.CHAT && info.capabilities.text && info.capabilities.vision
            IMAGE -> info.capabilities.images
            VIDEO -> info.executableVideo
            EMBEDDING -> info.api == ModelApi.EMBEDDINGS || info.capabilities.embeddings
        }

    companion object {
        fun of(kind: String) =
            when (kind) {
                "image" -> IMAGE
                "video" -> VIDEO
                "research" -> RESEARCH
                "photo_brief" -> PHOTO_BRIEF
                "photo_check" -> PHOTO_CHECK
                "embedding" -> EMBEDDING
                else -> TEXT
            }
    }
}

/** A catalog row with its parsed metadata (parsed once per raw payload). */
data class CatalogEntry(val entity: ModelEntity, val info: ModelInfo, val providerName: String) {
    val ref
        get() = "${entity.providerId}|${entity.id}"
}

@Singleton
class ModelRepository
@Inject
constructor(
    private val dao: LumaDao,
    private val preferences: Preferences,
    private val client: ProviderClient,
) {
    private val cache = HashMap<String, Pair<Int, ModelInfo>>()

    @Synchronized
    fun info(entity: ModelEntity): ModelInfo {
        val key = entity.providerId + "|" + entity.id
        val hash = entity.raw.hashCode()
        cache[key]?.takeIf { it.first == hash }?.let {
            return it.second
        }
        return ModelInfo.parse(entity.raw, entity.image).also { cache[key] = hash to it }
    }

    val catalog: Flow<List<CatalogEntry>> =
        combine(dao.models(), dao.providers()) { models, providers ->
            val names = providers.associate { it.id to it.name }
            models.filter { it.providerId in names }.map { CatalogEntry(it, info(it), names.getValue(it.providerId)) }
        }

    fun selectionRef(slot: ModelSlot): Flow<String> = preferences.values.map { it[slot.key].orEmpty() }

    suspend fun resolve(ref: String?): Pair<ProviderEntity, ModelEntity>? {
        if (ref.isNullOrBlank() || !ref.contains('|')) return null
        val providerId = ref.substringBefore('|')
        val provider = dao.provider(providerId) ?: return null
        val model = dao.catalog(providerId).find { it.id == ref.substringAfter('|') } ?: return null
        return provider to model
    }

    suspend fun selected(slot: ModelSlot): Pair<ProviderEntity, ModelEntity>? =
        resolve(preferences.values.first()[slot.key])

    suspend fun select(slot: ModelSlot, model: ModelEntity) {
        preferences.set(slot.key, "${model.providerId}|${model.id}")
        dao.touchModel(model.providerId, model.id, System.currentTimeMillis())
    }

    suspend fun clear(slot: ModelSlot) = preferences.set(slot.key, "")

    suspend fun favorite(model: ModelEntity, value: Boolean) = dao.favorite(model.providerId, model.id, value)

    /** Refreshes one provider's catalog, keeping favorites, recents and user-declared models. */
    suspend fun refresh(p: ProviderEntity): Int {
        val read = client.catalog(p)
        val catalog = read.models
        var syncedCount = 0
        val written = dao.updateCatalogIfProviderExists(p.id) { previous ->
            syncedCount = catalog.size
            catalog.map {
                previous[it.id]?.takeIf { old ->
                    runCatching { JSONObject(old.raw).optBoolean("_userConfigured") }.getOrDefault(false)
                }
                    ?: ModelEntity(
                        p.id,
                        it.id,
                        it.name,
                        it.raw,
                        it.capabilities.images,
                        previous[it.id]?.favorite ?: false,
                        previous[it.id]?.lastUsed ?: 0,
                    )
            } +
                previous.values.filter { old ->
                    (runCatching { JSONObject(old.raw).optBoolean("_userConfigured") }.getOrDefault(false) || old.api() in read.missing) &&
                        catalog.none { it.id == old.id }
                }
        }
        if (written >= 0) {
            preferences.set("catalogRefreshed.${p.id}", System.currentTimeMillis().toString())
        }
        return syncedCount
    }

    suspend fun test(p: ProviderEntity): ConnectionResult {
        // Generation is proved with a text model the user already has for this provider (one added
        // by hand included); without one the provider's own catalog supplies it.
        val probe = dao.catalog(p.id).firstOrNull { !it.image && info(it).api == dev.flak.ai.domain.ModelApi.CHAT }?.id
        val result = client.testConnection(p, probe)
        // A catalog that could not be read leaves the stored models (and hand-added ones) as they are.
        if (result.status == ConnectionStatus.Connected && result.catalogAvailable) refresh(p)
        return result
    }
}

/** The kind of list a stored model came from (`_api`), "" when its provider has only one. */
internal fun ModelEntity.api(): String = runCatching { JSONObject(raw).optString("_api") }.getOrDefault("")
