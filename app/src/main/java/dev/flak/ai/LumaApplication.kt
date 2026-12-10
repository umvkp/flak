package dev.flak.ai

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.work.Configuration
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.flak.ai.data.*
import dev.flak.ai.domain.CatalogRefreshWorker
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@HiltAndroidApp
class LumaApplication : Application(), Configuration.Provider {
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var dao: dev.flak.ai.data.LumaDao
    @Inject lateinit var characters: dev.flak.ai.data.CharacterDao
    @Inject lateinit var jobs: dev.flak.ai.data.GenerationJobDao
    @Inject lateinit var http: okhttp3.OkHttpClient
    override val workManagerConfiguration: Configuration = Configuration.Builder().build()

    override fun onCreate() {
        // What this process writes is newer than this (less a margin for file systems that keep whole seconds): cleanup at start
        // never deletes it.
        val startedAt = System.currentTimeMillis() - 2_000
        super.onCreate()
        // After mobile data ↔ Wi-Fi, new requests open on the new network (NetworkSwitch).
        dev.flak.ai.network.NetworkSwitch.follow(this, http)
        val appScope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
                android.util.Log.e("FlaK", "Startup background task failed", e)
            },
        )
        // «Метадані файлів»: the switches are read on every file, so a change applies at once. Until they are read, everything is
        // cleaned (the default). Cleaned copies a share of an earlier process left behind are wiped.
        dev.flak.ai.ui.chat.MediaFocus.audio = getSystemService(android.media.AudioManager::class.java)
        // DAT-10 (the owner, 2026-12-08): with the app lock on, notifications show no character's name, photo or words.
        appScope.launch { preferences.values.collect { dev.flak.ai.domain.background.Notifications.mirrorLock(this@LumaApplication, it["appLockEnabled"] == "true") } }
        appScope.launch {
            java.io.File(cacheDir, "exports/clean").listFiles()?.filter { it.lastModified() < startedAt }?.forEach { dir ->
                dir.walkBottomUp().forEach { if (it.isFile) dev.flak.ai.domain.privacy.wipeFile(it) else it.delete() }
            }
            preferences.values.collect { dev.flak.ai.domain.privacy.MetadataPolicy.apply(it) }
        }
        appScope.launch {
            val enabled = preferences.values.first()["catalogAutoRefresh"] != "false"
            CatalogRefreshWorker.schedule(this@LumaApplication, enabled)
        }
        // «Ініціативні повідомлення»: after a restart or reboot the next look is scheduled again
        // (WorkManager also keeps it); deleted characters leave the list.
        appScope.launch {
            val existing = characters.characters().first().map { it.id }.toSet()
            dev.flak.ai.domain.proactive.ProactiveSettings.prune(preferences, existing)
            dev.flak.ai.domain.proactive.ProactiveScheduler.sync(this@LumaApplication, dev.flak.ai.domain.proactive.ProactiveSettings.of(preferences.values.first()))
        }
        // Scheduled agent tasks: every live schedule has its next run queued again after a restart,
        // update or reboot; schedules of deleted agents are dropped.
        appScope.launch {
            val agents = dao.agents().first().map { it.id }.toSet()
            dev.flak.ai.domain.agent.AgentTaskScheduler.sync(this@LumaApplication, dev.flak.ai.domain.agent.AgentSchedules.prune(preferences, agents))
        }
        // Housekeeping: settled generation jobs older than 30 days, agent runs of deleted chats.
        appScope.launch {
            jobs.pruneSettled(System.currentTimeMillis() - 30L * 24 * 3_600_000)
            dao.deleteOrphanRuns()
        }
        // Summaries of chats deleted with their character, agent or project (and by older
        // versions) are removed; nothing of a deleted conversation stays stored.
        appScope.launch {
            val live = dao.conversations().first().map { it.id }.toSet()
            preferences.pruneConversations(live)
            // An agent chat's tables (dataset_import) go with the chat.
            dev.flak.ai.domain.agent.AgentDatasets.prune(this@LumaApplication, live, before = startedAt)
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object StorageModule {
    @Provides
    @Singleton
    fun http(): okhttp3.OkHttpClient =
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(180, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(15, java.util.concurrent.TimeUnit.MINUTES)
            .followRedirects(false)
            .build()

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): LumaDatabase =
        Room.databaseBuilder(context, LumaDatabase::class.java, "luma.db").addMigrations(*ALL_MIGRATIONS).addCallback(CharacterRowSize.callback).build()

    @Provides fun dao(db: LumaDatabase): LumaDao = db.dao()

    @Provides fun characters(db: LumaDatabase): CharacterDao = db.characters()

    @Provides fun memory(db: LumaDatabase): MemoryDao = db.memory()

    @Provides fun runs(db: LumaDatabase): RunDao = db.runs()

    @Provides fun research(db: LumaDatabase): dev.flak.ai.domain.research.ResearchDao = db.research()

    @Provides fun visual(db: LumaDatabase): dev.flak.ai.data.VisualDao = db.visual()

    @Provides fun jobs(db: LumaDatabase): dev.flak.ai.data.GenerationJobDao = db.jobs()

    @Provides fun agentReferences(db: LumaDatabase): dev.flak.ai.data.AgentReferenceDao = db.agentReferences()
}
