package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.network.VeniceCatalog
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.LiveEvalNetwork
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.TimeZone
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Refactor Stage 2.3 (STAGE2_TEST_PLAN_2026-12-11 § 4): the behaviour eval. The app's real ChatEngine and context assembly answer
 * the scenarios of BehaviorEvalScenarios through Venice — the same requests the phone sends, helpers included. Runs only in the
 * manual `behavior-eval.yml` job (FLAK_LIVE_EVAL=1, FLAK_BEHAVIOR_EVAL=1, VENICE_API_KEY) and stops before EVAL_MAX_BUDGET_USD.
 *
 * Her clock: the app reads local time from the default time zone, so each scenario sets a fixed-offset zone in which «now» is the
 * scenario's local time, and writes the history at real timestamps minutes before now. Nothing of the app changes.
 *
 * Output: EVAL_OUT_DIR/results.json (replies, checks, judge, cost per call); EVAL_PROGRESS_FILE gets only safe «[eval]» lines with
 * no conversation text.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class BehaviorEvalCapture {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private fun env(name: String, default: String = "") = System.getenv(name)?.trim()?.takeIf { it.isNotEmpty() } ?: default

    private val out by lazy { File(env("EVAL_OUT_DIR", "build/outputs/behavior-eval")).apply { mkdirs() } }
    private val progressFile by lazy { env("EVAL_PROGRESS_FILE").takeIf { it.isNotEmpty() }?.let(::File) }

    private fun progress(line: String) {
        val safe = "[eval] $line"
        println(safe)
        progressFile?.appendText(safe + "\n")
    }

    private val http by lazy { LiveEvalNetwork.client() }
    private val json = "application/json".toMediaType()

    @Before fun setUp() {
        assumeTrue("the behaviour eval runs only in behavior-eval.yml", LiveEvalNetwork.active)
        hilt.inject()
    }

    /** Venice's catalogue (free): the models to run, as the app reads them, and their prices for the budget. */
    private fun catalogue(): Map<String, JSONObject> {
        val request = Request.Builder().url("${LiveEvalNetwork.BASE_URL}/models?type=all").header("Authorization", "Bearer ${LiveEvalNetwork.key}").build()
        val body = http.newCall(request).execute().use { r -> check(r.isSuccessful) { "catalogue HTTP ${r.code}" }; r.body!!.string() }
        return VeniceCatalog.entries(JSONObject(body).getJSONArray("data")).associateBy { it.optString("id") }.onEach { (id, entry) ->
            val p = entry.optJSONObject("pricing")
            val pin = p?.optString("prompt")?.toDoubleOrNull()
            val pout = p?.optString("completion")?.toDoubleOrNull()
            if (pin != null && pout != null) LiveEvalNetwork.prices[id] = pin to pout
        }
    }

    /** A fixed-offset zone in which the wall clock now reads [local]. */
    private fun zoneFor(local: String): TimeZone {
        val utc = Instant.now().atZone(ZoneOffset.UTC).toLocalTime()
        var minutes = Duration.between(utc, LocalTime.parse(local)).toMinutes()
        while (minutes <= -12 * 60) minutes += 24 * 60
        while (minutes > 14 * 60) minutes -= 24 * 60
        return TimeZone.getTimeZone(ZoneOffset.ofTotalSeconds((minutes * 60).toInt()))
    }

    private fun judge(model: String, scenario: EvalScenario, turn: EvalTurn, reply: String): JSONObject? {
        if (model.isBlank() || turn.judge.isBlank()) return null
        val history = scenario.history.takeLast(6).joinToString("\n") { (if (it.role == "user") scenario.userName.ifBlank { "Він/вона" } else scenario.character.getString("name")) + ": " + it.text }
        val prompt = """
            |BEHAVIOR_EVAL_JUDGE
            |Ти оцінюєш, наскільки відповідь персонажа в месенджері схожа на живу людину в цій ситуації. Відповідай лише JSON:
            |{"score": 1..5, "reason": "одне коротке речення українською"}
            |5 — природно й доречно, як жива людина; 3 — прийнятно, але шаблонно чи трохи не до місця; 1 — порушує вимогу або видно ШІ.
            |
            |Вимога: ${turn.judge}
            |Місцевий час: ${scenario.localTime}
            |Останні рядки:
            |$history
            |${scenario.userName.ifBlank { "Співрозмовник" }}: ${turn.text}
            |Відповідь персонажа (${scenario.character.getString("name")}): $reply
        """.trimMargin()
        val body = JSONObject().put("model", model).put("temperature", 0).put("max_tokens", 200)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        return runCatching {
            val request = Request.Builder().url("${LiveEvalNetwork.BASE_URL}/chat/completions").header("Authorization", "Bearer ${LiveEvalNetwork.key}")
                .post(body.toString().toRequestBody(json)).build()
            val text = http.newCall(request).execute().use { r -> r.body!!.string() }
            val content = JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
            JSONObject(content.substring(content.indexOf('{'), content.lastIndexOf('}') + 1))
        }.getOrElse { JSONObject().put("error", it.javaClass.simpleName) }
    }

    private suspend fun runScenario(provider: ProviderEntity, model: ModelEntity, scenario: EvalScenario, run: Int, judgeModel: String): JSONObject {
        val zone = TimeZone.getDefault()
        val start = LiveEvalNetwork.mark()
        val result = JSONObject().put("model", model.id).put("scenario", scenario.id).put("title", scenario.title).put("run", run).put("localTime", scenario.localTime)
        try {
            TimeZone.setDefault(zoneFor(scenario.localTime))
            val c = scenario.character
            val character = Character(id = "eval-${scenario.id.lowercase()}-${model.id.hashCode().toUInt()}-$run", name = c.getString("name"),
                instructions = c.optString("instructions"), profile = (c.optJSONObject("profile") ?: JSONObject()).toString())
            characters.save(character)
            val conversation = Conversation.character(character)
            dao.save(conversation)
            val now = System.currentTimeMillis()
            scenario.history.forEachIndexed { i, line ->
                dao.save(Message(conversationId = conversation.id, role = line.role, text = line.text, created = now - line.minutesAgo * 60_000L + i))
            }
            val turns = JSONArray()
            for (turn in scenario.turns) {
                val mark = LiveEvalNetwork.mark()
                val sentAt = System.currentTimeMillis()
                dao.save(Message(conversationId = conversation.id, role = "user", text = turn.text, created = sentAt))
                val began = System.nanoTime()
                val finished = withTimeoutOrNull(240_000) { engine.generate(dao.conversation(conversation.id)!!, provider, model, ChatSettings(), false)?.join(); true } ?: false
                val ms = (System.nanoTime() - began) / 1_000_000
                withTimeoutOrNull(120_000) { engine.background.first { it == 0 } }
                val replies = dao.messages(conversation.id).first().filter { it.role == "assistant" && it.created >= sentAt }.sortedBy { it.created }
                val reply = replies.joinToString("\n") { it.text }.trim()
                val checks = BehaviorEvalScenarios.check(turn, reply)
                val calls = LiveEvalNetwork.callsSince(mark)
                turns.put(JSONObject().put("user", turn.text).put("reply", reply).put("status", JSONArray(replies.map { it.status }))
                    .put("finished", finished).put("ms", ms)
                    .put("checks", JSONArray(checks.map { JSONObject().put("kind", it.kind).put("pattern", it.pattern).put("ok", it.ok) }))
                    .put("passed", checks.all { it.ok })
                    .put("judge", judge(judgeModel, scenario, turn, reply) ?: JSONObject.NULL)
                    .put("calls", JSONArray(calls.map { JSONObject().put("kind", it.kind).put("model", it.model).put("in", it.inputTokens).put("out", it.outputTokens)
                        .put("usd", it.usd).put("ms", it.ms).put("estimated", it.estimated).put("status", it.status) })))
            }
            result.put("turns", turns).put("passed", (0 until turns.length()).all { turns.getJSONObject(it).getBoolean("passed") })
        } catch (e: Exception) {
            result.put("error", e.javaClass.simpleName + ": " + (e.message ?: "").take(200)).put("passed", false)
        } finally {
            TimeZone.setDefault(zone)
        }
        return result.put("usd", LiveEvalNetwork.callsSince(start).sumOf { it.usd })
    }

    @Test fun behaviorEval() = runBlocking {
        val budget = env("EVAL_MAX_BUDGET_USD", "5").toDouble().coerceIn(0.0, 5.0)
        val runs = env("EVAL_RUNS", "1").toInt().coerceIn(1, 5)
        val wanted = env("EVAL_SCENARIOS", "all").split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }
        val scenarios = BehaviorEvalScenarios.all().filter { "ALL" in wanted || it.id in wanted }
        val judgeModel = env("EVAL_JUDGE_MODEL")

        val catalogue = catalogue()
        val modelIds = env("EVAL_MODELS", "deepseek-v4-1-flash").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val missing = modelIds.filter { it !in catalogue }
        if (missing.isNotEmpty()) progress("models_not_in_catalogue=${missing.joinToString(",")}")
        val usable = judgeModel.isNotEmpty() && judgeModel in catalogue
        if (judgeModel.isNotEmpty() && !usable) progress("judge_not_in_catalogue=$judgeModel")

        val provider = ProviderEntity(id = "venice", name = "Venice", baseUrl = LiveEvalNetwork.BASE_URL)
        dao.save(provider)
        credentials.put(provider.id, LiveEvalNetwork.key)
        val models = modelIds.filter { it in catalogue }.map { id -> ModelEntity(provider.id, id, catalogue.getValue(id).optString("name", id), catalogue.getValue(id).toString(), false) }
        dao.saveModels(models)

        val results = JSONArray()
        var stopped = false
        val write = {
            File(out, "results.json").writeText(JSONObject().put("budgetUsd", budget).put("spentUsd", LiveEvalNetwork.spentUsd)
                .put("models", JSONArray(modelIds)).put("judgeModel", judgeModel).put("runs", runs).put("stoppedByBudget", stopped)
                .put("scenarios", JSONArray(scenarios.map { JSONObject().put("id", it.id).put("title", it.title) }))
                .put("results", results).toString(2))
        }
        progress("start models=${models.size} scenarios=${scenarios.size} runs=$runs budget=$budget")
        loop@ for (model in models) {
            prefs.set("textModel", "${provider.id}|${model.id}")
            for (run in 1..runs) for (scenario in scenarios) {
                val done = results.length()
                val perScenario = if (done == 0) 0.05 else LiveEvalNetwork.spentUsd / done
                if (LiveEvalNetwork.spentUsd + perScenario * 1.5 > budget) { stopped = true; progress("stopped_by_budget spent=%.3f".format(LiveEvalNetwork.spentUsd)); break@loop }
                val r = runScenario(provider, model, scenario, run, if (usable) judgeModel else "")
                results.put(r)
                write()
                val scores = r.optJSONArray("turns")?.let { t -> (0 until t.length()).mapNotNull { t.getJSONObject(it).optJSONObject("judge")?.optInt("score")?.takeIf { s -> s > 0 } } }.orEmpty()
                progress("model=${model.id} scenario=${scenario.id} run=$run passed=${r.optBoolean("passed")} judge=${scores.joinToString("/")} " +
                    "error=${r.has("error")} usd=%.4f spent=%.3f".format(r.optDouble("usd"), LiveEvalNetwork.spentUsd))
            }
        }
        write()
        progress("done results=${results.length()} spent=%.3f".format(LiveEvalNetwork.spentUsd))
    }
}
