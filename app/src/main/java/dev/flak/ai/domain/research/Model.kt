package dev.flak.ai.domain.research

import androidx.room.*
import dev.flak.ai.data.Research
import dev.flak.ai.data.uid
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

/** Research lifecycle. Stored in [Research.state]. */
enum class ResearchStatus {
    DRAFT, PLANNING, PLAN_READY, SEARCHING, READING, ANALYZING, VERIFYING, SYNTHESIZING, VALIDATING, COMPLETED, PAUSED, CANCELLED, FAILED;

    val active
        get() = this in setOf(PLANNING, SEARCHING, READING, ANALYZING, VERIFYING, SYNTHESIZING, VALIDATING)

    companion object {
        /** Maps legacy (v0.3) states too. */
        fun of(value: String?): ResearchStatus =
            entries.find { it.name == value }
                ?: when (value) {
                    "Draft" -> DRAFT
                    "Planning" -> PLANNING
                    "PlanReady" -> PLAN_READY
                    "Running" -> SEARCHING
                    "Synthesizing" -> SYNTHESIZING
                    "Completed" -> COMPLETED
                    "Cancelled" -> CANCELLED
                    "Failed" -> FAILED
                    else -> DRAFT
                }
    }
}

enum class ResearchDepth { QUICK, STANDARD, DEEP, EXHAUSTIVE, CUSTOM }

enum class ResearchProfile { GENERAL, ACADEMIC, TECHNICAL, CURRENT_EVENTS, OSINT, MARKET }

enum class SourceStatus { DISCOVERED, QUEUED, FETCHING, READ, FAILED, BLOCKED, DUPLICATE, IRRELEVANT, EXCLUDED }

enum class SourceType { PRIMARY, OFFICIAL_DOCUMENT, GOVERNMENT, ACADEMIC, PREPRINT, DOCUMENTATION, REPOSITORY, NEWS, COMPANY, BLOG, FORUM, SOCIAL, DATABASE, PROJECT_FILE, OTHER }

enum class ClaimStatus { UNVERIFIED, PARTIALLY_SUPPORTED, SUPPORTED, DISPUTED, CONTRADICTED, INSUFFICIENT_EVIDENCE }

enum class Stance { SUPPORTS, CONTRADICTS, CONTEXT }

/**
 * Limits are user-configurable; 0 means "no app limit" (the engine still stops on convergence).
 * Presets differ in strategy (waves, primary-source chasing, independence), not just in size.
 */
data class ResearchConfig(
    val depth: ResearchDepth = ResearchDepth.STANDARD,
    val profile: ResearchProfile = ResearchProfile.GENERAL,
    val maxWaves: Int = 3,
    val maxQueries: Int = 24,
    val maxSources: Int = 0,
    val maxPages: Int = 30,
    val maxTokens: Int = 0,
    val maxCostUsd: Double = 0.0,
    val maxRuntimeMinutes: Int = 0,
    val queriesPerTask: Int = 3,
    val resultsPerQuery: Int = 6,
    val parallelSearches: Int = 3,
    val parallelFetches: Int = 4,
    val minIndependentSources: Int = 2,
    val followPrimarySources: Boolean = true,
    val contradictionSearch: Boolean = true,
    val useWeb: Boolean = true,
    val useProjectFiles: Boolean = false,
    val autoStart: Boolean = false,
    val preferredDomains: List<String> = emptyList(),
    val excludedDomains: List<String> = emptyList(),
    val instructions: String = "",
    val plannerModel: String = "",
    val readerModel: String = "",
    val synthesisModel: String = "",
    val fallbackModel: String = "",
) {
    fun toJson(): JSONObject =
        JSONObject()
            .put("depth", depth.name).put("profile", profile.name).put("maxWaves", maxWaves).put("maxQueries", maxQueries)
            .put("maxSources", maxSources).put("maxPages", maxPages).put("maxTokens", maxTokens).put("maxCostUsd", maxCostUsd)
            .put("maxRuntimeMinutes", maxRuntimeMinutes).put("queriesPerTask", queriesPerTask).put("resultsPerQuery", resultsPerQuery)
            .put("parallelSearches", parallelSearches).put("parallelFetches", parallelFetches).put("minIndependentSources", minIndependentSources)
            .put("followPrimarySources", followPrimarySources).put("contradictionSearch", contradictionSearch).put("useWeb", useWeb)
            .put("useProjectFiles", useProjectFiles).put("autoStart", autoStart).put("preferredDomains", JSONArray(preferredDomains))
            .put("excludedDomains", JSONArray(excludedDomains)).put("instructions", instructions).put("plannerModel", plannerModel)
            .put("readerModel", readerModel).put("synthesisModel", synthesisModel).put("fallbackModel", fallbackModel)

    /**
     * The limits of Settings → Дослідження. They were shown with a «maximum cost» and read by nothing (SCR-06). A limit only lowers what the
     * depth allows; one the user never set changes nothing.
     */
    fun limitedBy(settings: Map<String, String>): ResearchConfig {
        fun limit(key: String, own: Int): Int = settings[key]?.toIntOrNull()?.takeIf { it > 0 }?.let { if (own > 0) minOf(own, it) else it } ?: own
        return copy(maxWaves = limit("researchSteps", maxWaves), maxSources = limit("maxSources", maxSources), maxTokens = limit("researchBudget", maxTokens),
            maxRuntimeMinutes = limit("researchTimeout", maxRuntimeMinutes), parallelFetches = limit("researchParallelism", parallelFetches).coerceIn(1, 12))
    }

    companion object {
        fun preset(depth: ResearchDepth, base: ResearchConfig = ResearchConfig()): ResearchConfig =
            when (depth) {
                ResearchDepth.QUICK -> base.copy(depth = depth, maxWaves = 1, maxQueries = 6, maxPages = 8, queriesPerTask = 2, minIndependentSources = 1, followPrimarySources = false, contradictionSearch = false)
                ResearchDepth.STANDARD -> base.copy(depth = depth, maxWaves = 3, maxQueries = 24, maxPages = 30, queriesPerTask = 3, minIndependentSources = 2)
                ResearchDepth.DEEP -> base.copy(depth = depth, maxWaves = 5, maxQueries = 60, maxPages = 80, queriesPerTask = 4, resultsPerQuery = 8, minIndependentSources = 2)
                ResearchDepth.EXHAUSTIVE -> base.copy(depth = depth, maxWaves = 8, maxQueries = 0, maxPages = 0, queriesPerTask = 5, resultsPerQuery = 10, minIndependentSources = 3, parallelFetches = 6)
                ResearchDepth.CUSTOM -> base.copy(depth = depth)
            }

        fun parse(raw: String?): ResearchConfig {
            val o = runCatching { JSONObject(raw?.ifBlank { "{}" } ?: "{}") }.getOrDefault(JSONObject())
            val d = ResearchConfig()
            fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            return ResearchConfig(
                depth = runCatching { ResearchDepth.valueOf(o.optString("depth", d.depth.name)) }.getOrDefault(d.depth),
                profile = runCatching { ResearchProfile.valueOf(o.optString("profile", d.profile.name)) }.getOrDefault(d.profile),
                maxWaves = o.optInt("maxWaves", d.maxWaves), maxQueries = o.optInt("maxQueries", d.maxQueries),
                maxSources = o.optInt("maxSources", d.maxSources), maxPages = o.optInt("maxPages", d.maxPages),
                maxTokens = o.optInt("maxTokens", d.maxTokens), maxCostUsd = o.optDouble("maxCostUsd", d.maxCostUsd),
                maxRuntimeMinutes = o.optInt("maxRuntimeMinutes", d.maxRuntimeMinutes), queriesPerTask = o.optInt("queriesPerTask", d.queriesPerTask),
                resultsPerQuery = o.optInt("resultsPerQuery", d.resultsPerQuery), parallelSearches = o.optInt("parallelSearches", d.parallelSearches),
                parallelFetches = o.optInt("parallelFetches", d.parallelFetches), minIndependentSources = o.optInt("minIndependentSources", d.minIndependentSources),
                followPrimarySources = o.optBoolean("followPrimarySources", d.followPrimarySources), contradictionSearch = o.optBoolean("contradictionSearch", d.contradictionSearch),
                useWeb = o.optBoolean("useWeb", d.useWeb), useProjectFiles = o.optBoolean("useProjectFiles", d.useProjectFiles), autoStart = o.optBoolean("autoStart", d.autoStart),
                preferredDomains = list("preferredDomains"), excludedDomains = list("excludedDomains"), instructions = o.optString("instructions"),
                plannerModel = o.optString("plannerModel"), readerModel = o.optString("readerModel"), synthesisModel = o.optString("synthesisModel"), fallbackModel = o.optString("fallbackModel"),
            )
        }
    }
}

/** Structured, user-editable plan (stored as JSON in [Research.plan]). */
data class ResearchPlan(
    val mainQuestion: String,
    val classification: String = "GENERAL",
    val scope: String = "",
    val assumptions: List<String> = emptyList(),
    val subQuestions: List<SubQuestion> = emptyList(),
    val sourceTypes: List<String> = emptyList(),
    val freshness: String = "",
    val timeSensitive: Boolean = false,
    val targetTime: String = "",
    val geography: String = "",
    val languages: List<String> = emptyList(),
    val expectedOutput: String = "",
    val ambiguities: List<String> = emptyList(),
) {
    data class SubQuestion(val id: String, val text: String, val evidence: String = "")

    fun toJson(): JSONObject =
        JSONObject()
            .put("mainQuestion", mainQuestion).put("classification", classification).put("scope", scope)
            .put("assumptions", JSONArray(assumptions))
            .put("subQuestions", JSONArray(subQuestions.map { JSONObject().put("id", it.id).put("text", it.text).put("evidence", it.evidence) }))
            .put("sourceTypes", JSONArray(sourceTypes)).put("freshness", freshness).put("timeSensitive", timeSensitive)
            .put("targetTime", targetTime).put("geography", geography).put("languages", JSONArray(languages))
            .put("expectedOutput", expectedOutput).put("ambiguities", JSONArray(ambiguities))

    companion object {
        fun parse(raw: String, question: String = ""): ResearchPlan? {
            val o = runCatching { JSONObject(extractJson(raw) ?: return null) }.getOrNull() ?: return null
            fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) } } ?: emptyList()
            val subs =
                o.optJSONArray("subQuestions")?.let { a ->
                    (0 until a.length()).mapNotNull { i ->
                        when (val v = a.get(i)) {
                            is JSONObject -> v.optString("text").takeIf { it.isNotBlank() }?.let { ResearchPlan.SubQuestion(v.optString("id").ifBlank { "q${i + 1}" }, it, v.optString("evidence")) }
                            is String -> v.takeIf { it.isNotBlank() }?.let { ResearchPlan.SubQuestion("q${i + 1}", it) }
                            else -> null
                        }
                    }
                } ?: emptyList()
            return ResearchPlan(
                mainQuestion = o.optString("mainQuestion").ifBlank { question },
                classification = o.optString("classification", "GENERAL").ifBlank { "GENERAL" },
                scope = o.optString("scope"),
                assumptions = list("assumptions"),
                subQuestions = subs.ifEmpty { listOf(SubQuestion("q1", question)) },
                sourceTypes = list("sourceTypes"),
                freshness = o.optString("freshness"),
                timeSensitive = o.optBoolean("timeSensitive"),
                targetTime = o.optString("targetTime"),
                geography = o.optString("geography"),
                languages = list("languages"),
                expectedOutput = o.optString("expectedOutput"),
                ambiguities = list("ambiguities"),
            )
        }
    }
}

/** First JSON object/array in a model response (models sometimes wrap JSON in prose or fences). */
fun extractJson(raw: String): String? {
    val start = raw.indexOfFirst { it == '{' || it == '[' }
    if (start < 0) return null
    val open = raw[start]
    val close = if (open == '{') '}' else ']'
    var depth = 0
    var inString = false
    var escape = false
    for (i in start until raw.length) {
        val c = raw[i]
        if (inString) {
            if (escape) escape = false else if (c == '\\') escape = true else if (c == '"') inString = false
            continue
        }
        when (c) {
            '"' -> inString = true
            open -> depth++
            close -> if (--depth == 0) return raw.substring(start, i + 1)
        }
    }
    return null
}

// ---------------------------------------------------------------- Room entities

@Entity(indices = [Index("researchId")], foreignKeys = [ForeignKey(entity = Research::class, parentColumns = ["id"], childColumns = ["researchId"], onDelete = ForeignKey.CASCADE)])
data class ResearchQuery(
    @PrimaryKey val id: String = uid(),
    val researchId: String,
    val wave: Int,
    val subQuestion: String = "",
    val query: String,
    /** broad | specific | primary | counter | date | followup | verify | instruction */
    val purpose: String = "broad",
    val provider: String = "",
    /** QUEUED | DONE | FAILED */
    val status: String = "QUEUED",
    val resultCount: Int = 0,
    val error: String = "",
    val created: Long = System.currentTimeMillis(),
)

@Entity(
    indices = [Index(value = ["researchId", "canonicalUrl"], unique = true), Index(value = ["researchId", "status"])],
    foreignKeys = [ForeignKey(entity = Research::class, parentColumns = ["id"], childColumns = ["researchId"], onDelete = ForeignKey.CASCADE)],
)
data class ResearchSource(
    @PrimaryKey val id: String = uid(),
    val researchId: String,
    val url: String,
    val canonicalUrl: String,
    val title: String = "",
    val domain: String = "",
    val sourceType: String = SourceType.OTHER.name,
    /** WEB | PROJECT_FILE | USER_PROVIDED | CITATION_FOLLOW */
    val origin: String = "WEB",
    val status: String = SourceStatus.DISCOVERED.name,
    val snippet: String = "",
    val publishedAt: Long? = null,
    /** KNOWN | ESTIMATED | UNKNOWN */
    val dateConfidence: String = "UNKNOWN",
    val retrievedAt: Long = 0,
    val contentHash: String = "",
    /** Root of the duplicate/syndication lineage (null = this source is its own root). */
    val lineageId: String? = null,
    /** Source whose outbound link led here (primary-source discovery). */
    val citedBy: String? = null,
    val discoveredBy: String? = null,
    val priority: Int = 0,
    /** Separate quality characteristics (no single truth score). */
    val quality: String = "{}",
    val error: String = "",
    val pages: Int = 0,
    /** Stable citation number used in the report, assigned at synthesis (0 = not cited). */
    val number: Int = 0,
    val created: Long = System.currentTimeMillis(),
)

@Entity(indices = [Index("sourceId"), Index("researchId")], foreignKeys = [ForeignKey(entity = ResearchSource::class, parentColumns = ["id"], childColumns = ["sourceId"], onDelete = ForeignKey.CASCADE)])
data class ResearchChunk(
    @PrimaryKey val id: String = uid(),
    val researchId: String,
    val sourceId: String,
    val ordinal: Int,
    /** PDF page (1-based) when known. */
    val page: Int? = null,
    val text: String,
)

@Entity(indices = [Index("researchId")], foreignKeys = [ForeignKey(entity = Research::class, parentColumns = ["id"], childColumns = ["researchId"], onDelete = ForeignKey.CASCADE)])
data class ResearchClaim(
    @PrimaryKey val id: String = uid(),
    val researchId: String,
    val subQuestion: String = "",
    val statement: String,
    val importance: Int = 3,
    val status: String = ClaimStatus.UNVERIFIED.name,
    /** JSON: {"value":…, "unit":…, "date":…, "scope":…} for numeric claims. */
    val numeric: String = "",
    val created: Long = System.currentTimeMillis(),
)

@Entity(indices = [Index("researchId"), Index("claimId"), Index("sourceId")], foreignKeys = [ForeignKey(entity = Research::class, parentColumns = ["id"], childColumns = ["researchId"], onDelete = ForeignKey.CASCADE)])
data class ResearchEvidence(
    @PrimaryKey val id: String = uid(),
    val researchId: String,
    val claimId: String,
    val sourceId: String,
    val chunkId: String? = null,
    /** Verbatim passage from the source (verified to exist in the chunk). */
    val passage: String,
    val stance: String = Stance.SUPPORTS.name,
    val page: Int? = null,
    /** Event/data date stated in the passage, if any. */
    val date: String = "",
    val created: Long = System.currentTimeMillis(),
)

@Entity(indices = [Index("researchId")], foreignKeys = [ForeignKey(entity = Research::class, parentColumns = ["id"], childColumns = ["researchId"], onDelete = ForeignKey.CASCADE)])
data class ResearchContradiction(
    @PrimaryKey val id: String = uid(),
    val researchId: String,
    val claimId: String,
    val sourceA: String,
    val sourceB: String,
    val nature: String = "",
    /** OPEN | FOLLOW_UP | RESOLVED | UNRESOLVED */
    val resolution: String = "OPEN",
    val created: Long = System.currentTimeMillis(),
)

@Entity(indices = [Index("researchId")], foreignKeys = [ForeignKey(entity = Research::class, parentColumns = ["id"], childColumns = ["researchId"], onDelete = ForeignKey.CASCADE)])
data class ResearchCitation(
    @PrimaryKey val id: String = uid(),
    val researchId: String,
    val number: Int,
    val sourceId: String? = null,
    val sentence: String,
    val valid: Boolean,
    val reason: String = "",
)

data class StatusCount(val status: String, val count: Int)

@Dao
interface ResearchDao {
    @Upsert suspend fun save(value: ResearchQuery)
    @Upsert suspend fun save(value: ResearchSource)
    @Upsert suspend fun save(value: ResearchClaim)
    @Upsert suspend fun save(value: ResearchEvidence)
    @Upsert suspend fun save(value: ResearchContradiction)
    @Insert suspend fun insertChunks(values: List<ResearchChunk>)
    @Insert suspend fun insertCitations(values: List<ResearchCitation>)
    @Query("DELETE FROM ResearchChunk WHERE sourceId=:id") suspend fun deleteChunks(id: String)

    @androidx.room.Transaction
    suspend fun saveReadSource(source: ResearchSource, chunks: List<ResearchChunk>) {
        deleteChunks(source.id)
        if (chunks.isNotEmpty()) insertChunks(chunks)
        save(source)
    }

    @Query("SELECT * FROM ResearchQuery WHERE researchId=:id ORDER BY wave, created") suspend fun queries(id: String): List<ResearchQuery>
    @Query("SELECT * FROM ResearchQuery WHERE researchId=:id ORDER BY wave, created") fun queriesFlow(id: String): Flow<List<ResearchQuery>>
    @Query("SELECT * FROM ResearchSource WHERE researchId=:id ORDER BY priority DESC, created") suspend fun sources(id: String): List<ResearchSource>
    @Query("SELECT * FROM ResearchSource WHERE researchId=:id ORDER BY (number = 0), number, priority DESC, created LIMIT :limit") fun sourcesFlow(id: String, limit: Int): Flow<List<ResearchSource>>
    @Query("SELECT * FROM ResearchSource WHERE id=:id") suspend fun source(id: String): ResearchSource?
    @Query("SELECT * FROM ResearchSource WHERE researchId=:research AND canonicalUrl=:url") suspend fun sourceByUrl(research: String, url: String): ResearchSource?
    @Query("SELECT status, COUNT(*) AS count FROM ResearchSource WHERE researchId=:id GROUP BY status") fun sourceCounts(id: String): Flow<List<StatusCount>>
    @Query("SELECT * FROM ResearchChunk WHERE sourceId=:id ORDER BY ordinal") suspend fun chunks(id: String): List<ResearchChunk>
    @Query("SELECT * FROM ResearchChunk WHERE id=:id") suspend fun chunk(id: String): ResearchChunk?
    @Query("SELECT COUNT(*) FROM ResearchChunk WHERE researchId=:id") suspend fun chunkCount(id: String): Int
    @Query("SELECT * FROM ResearchClaim WHERE researchId=:id ORDER BY importance DESC, created") suspend fun claims(id: String): List<ResearchClaim>
    @Query("SELECT * FROM ResearchClaim WHERE researchId=:id ORDER BY importance DESC, created") fun claimsFlow(id: String): Flow<List<ResearchClaim>>
    @Query("SELECT * FROM ResearchEvidence WHERE researchId=:id") suspend fun evidence(id: String): List<ResearchEvidence>
    @Query("SELECT * FROM ResearchEvidence WHERE sourceId=:id") suspend fun sourceEvidence(id: String): List<ResearchEvidence>
    @Query("SELECT * FROM ResearchContradiction WHERE researchId=:id") suspend fun contradictions(id: String): List<ResearchContradiction>
    @Query("SELECT * FROM ResearchContradiction WHERE researchId=:id") fun contradictionsFlow(id: String): Flow<List<ResearchContradiction>>
    @Query("SELECT * FROM ResearchCitation WHERE researchId=:id ORDER BY number") suspend fun citations(id: String): List<ResearchCitation>
    @Query("SELECT * FROM ResearchCitation WHERE researchId=:id ORDER BY number") fun citationsFlow(id: String): Flow<List<ResearchCitation>>
    @Query("DELETE FROM ResearchCitation WHERE researchId=:id") suspend fun clearCitations(id: String)
    @Query("UPDATE ResearchSource SET number=0 WHERE researchId=:id") suspend fun clearNumbers(id: String)
    @Query("UPDATE ResearchSource SET status='FETCHING' WHERE id=:id AND status IN ('DISCOVERED','QUEUED')") suspend fun claim(id: String): Int
    @Query("UPDATE ResearchSource SET status='QUEUED' WHERE researchId=:id AND status='FETCHING'") suspend fun requeueInterrupted(id: String)
}
