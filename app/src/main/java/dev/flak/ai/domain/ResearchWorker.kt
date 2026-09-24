package dev.flak.ai.domain

import android.app.*
import android.content.Context
import androidx.core.app.NotificationCompat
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
) : SearchBackend {
    private val http =
        OkHttpClient.Builder().callTimeout(45, TimeUnit.SECONDS).followRedirects(false).build()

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
                val raw = res.body!!.string()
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
                // Foreground promotion can be refused (background-start limits, notification
                // permission); the work then continues within WorkManager's execution window.
                try {
                    setForeground(getForegroundInfo())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {}
                deps.research().engine(task).run(taskId)
                Result.success()
            } catch (e: CancellationException) {
                // Pause/cancel/stop: progress is already checkpointed; the user's status stays.
                withContext(NonCancellable) {
                    dao.research(taskId)?.let { latest ->
                        val s = dev.flak.ai.domain.research.ResearchStatus.of(latest.state)
                        if (s.active) dao.save(latest.copy(state = dev.flak.ai.domain.research.ResearchStatus.PAUSED.name, progress = "Зупинено системою · натисніть «Продовжити»"))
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

    override suspend fun getForegroundInfo(): ForegroundInfo {
        dev.flak.ai.domain.background.Notifications.channels(applicationContext)
        val notification =
            NotificationCompat.Builder(applicationContext, dev.flak.ai.domain.background.Notifications.TASKS)
                .setSmallIcon(dev.flak.ai.R.drawable.ic_luma)
                .setContentTitle("FlaK · Deep Research")
                .setContentText("Дослідження виконується")
                .setOngoing(true)
                .addAction(
                    0,
                    "Скасувати",
                    WorkManager.getInstance(applicationContext).createCancelPendingIntent(id),
                )
                .build()
        return ForegroundInfo(
            id.hashCode(),
            notification,
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }
}

object ResearchScheduler {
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
