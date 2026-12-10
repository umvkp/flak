package dev.flak.ai.domain

import android.app.*
import android.content.Context
import androidx.work.*
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dev.flak.ai.data.*
import dev.flak.ai.data.Credentials
import dev.flak.ai.network.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.*

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ResearchDependencies {
    fun dao(): LumaDao
    fun visibility(): dev.flak.ai.domain.background.AppVisibility

    fun client(): ProviderClient

    fun credentials(): Credentials

    fun preferences(): Preferences

    fun research(): dev.flak.ai.domain.research.ResearchService
}

interface SearchBackend {
    suspend fun search(query: String, limit: Int): List<JSONObject>
}

class WebSearch(
    private val endpoint: String,
    private val key: String,
    private val backend: String,
    base: OkHttpClient? = null,
) : SearchBackend {
    private val http =
        (base?.newBuilder() ?: OkHttpClient.Builder()).callTimeout(45, TimeUnit.SECONDS).followRedirects(false).build()

    override suspend fun search(query: String, limit: Int): List<JSONObject> =
        withContext(Dispatchers.IO) {
            require(endpoint.startsWith("https://"))
            val req =
                if (backend == "Brave")
                    Request.Builder()
                        .url(
                            endpoint
                                .toHttpUrl()
                                .newBuilder()
                                .addQueryParameter("q", query)
                                .addQueryParameter("count", limit.toString())
                                .build()
                        )
                        .header("X-Subscription-Token", key)
                        .build()
                else
                    Request.Builder()
                        .url(endpoint)
                        .header("Authorization", "Bearer $key")
                        .header("X-API-KEY", key)
                        .post(
                            JSONObject()
                                .put(if (backend == "Serper") "q" else "query", query)
                                .put("max_results", limit)
                                .toString()
                                .toRequestBody("application/json".toMediaType())
                        )
                        .build()
            http.newCall(req).awaitResponse().use { res ->
                val raw = res.body?.byteStream()?.use { String(it.readBounded(2 * 1024 * 1024), Charsets.UTF_8) }.orEmpty()
                if (!res.isSuccessful)
                    throw ApiFailure(
                        errorKind(res.code, raw),
                        redact(raw, listOf(key)),
                        res.code,
                        endpoint,
                    )
                val obj = JSONObject(raw)
                val items =
                    when (backend) {
                        "Brave" -> obj.optJSONObject("web")?.optJSONArray("results")
                        "Serper" -> obj.optJSONArray("organic")
                        else -> obj.optJSONArray("results")
                    } ?: JSONArray()
                (0 until minOf(items.length(), limit)).map {
                    val it = items.getJSONObject(it)
                    JSONObject()
                        .put("title", it.optString("title"))
                        .put("url", it.optString("url", it.optString("link")))
                        .put(
                            "snippet",
                            it.optString(
                                "content",
                                it.optString("description", it.optString("snippet")),
                            ),
                        )
                        .put("retrieved", System.currentTimeMillis())
                }
            }
        }
}

class ResearchWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    private val deps =
        EntryPointAccessors.fromApplication(context, ResearchDependencies::class.java)

    /** Runs (or resumes) the source-first engine; all state is checkpointed in Room. */
    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val taskId = inputData.getString("id") ?: return@withContext Result.failure()
            val dao = deps.dao()
            val task = dao.research(taskId) ?: return@withContext Result.failure()
            try {
                withTimeout(8 * 60_000L) { deps.research().engine(task).run(taskId) }
                val finished = dao.research(taskId)
                if (finished != null && dev.flak.ai.domain.research.ResearchStatus.of(finished.state) == dev.flak.ai.domain.research.ResearchStatus.COMPLETED) {
                    val chatId = finished.conversationId
                    // DAT-09 (audit 9.5.0): a temporary chat's research shows nothing outside FlaK, as its replies do not.
                    val incognito = chatId?.let { dao.conversation(it)?.incognito } == true
                    if (!incognito && !deps.visibility().visible.value && (chatId == null || dev.flak.ai.domain.background.shouldNotifyResult(
                            false, deps.visibility().visibleChat.value, chatId,
                        ))) {
                        dev.flak.ai.domain.background.Notifications.researchResult(applicationContext, finished)
                    }
                }
                Result.success()
            } catch (_: TimeoutCancellationException) {
                // Continue the checkpointed research in a new WorkManager window without FGS.
                withContext(NonCancellable) {
                    if (dao.research(taskId)?.let { dev.flak.ai.domain.research.ResearchStatus.of(it.state).active } == true)
                        ResearchScheduler.continueCheckpoint(applicationContext, taskId)
                }
                Result.success()
            } catch (e: CancellationException) {
                // Pause only on explicit app cancellation (STOP_REASON_CANCELLED_BY_APP) or non-WorkManager cancel;
                // WorkManager OS preemption / constraint stop preserves active DB state so WorkManager can retry.
                val cancelledByApp = !isStopped ||
                    android.os.Build.VERSION.SDK_INT < 31 ||
                    stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP
                if (cancelledByApp) {
                    withContext(NonCancellable) {
                        dao.research(taskId)?.let { latest ->
                            val s = dev.flak.ai.domain.research.ResearchStatus.of(latest.state)
                            if (s.active) dao.save(latest.copy(state = dev.flak.ai.domain.research.ResearchStatus.PAUSED.name, progress = dev.flak.ai.data.AppLanguageSettings.text(applicationContext, dev.flak.ai.R.string.rs_p_stopped_by_system, dev.flak.ai.data.AppLanguageSettings.text(applicationContext, dev.flak.ai.R.string.research_continue))))
                        }
                    }
                }
                throw e
            } catch (e: Exception) {
                dao.research(taskId)?.let { latest ->
                    dao.save(latest.copy(state = dev.flak.ai.domain.research.ResearchStatus.FAILED.name, progress = (if (e is ApiFailure) e.details else e.message ?: e.javaClass.simpleName).take(1000)))
                }
                Result.failure()
            }
        }

}

object ResearchScheduler {
    fun continueCheckpoint(context: Context, id: String) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            "research-$id", ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<ResearchWorker>()
                .setInputData(workDataOf("id" to id))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build(),
        )
    }

    fun enqueue(context: Context, id: String) {
        WorkManager.getInstance(context)
            .enqueueUniqueWork(
                "research-$id",
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ResearchWorker>()
                    .setInputData(workDataOf("id" to id))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build(),
            )
    }

    fun cancel(context: Context, id: String) {
        WorkManager.getInstance(context).cancelUniqueWork("research-$id")
    }
}
