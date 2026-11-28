package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.CharacterProfile
import dev.flak.ai.domain.character.CharacterTemplateText
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Not a regression test: an audit tool, run only with PRESSURE_OUT set (the user, 2026-11-15: «поведінка персонажа як в рабині
 * занадто а не живої особи»). A realistic character with a life of her own and a short evening chat; each case sends one line
 * through the real engine against a local mock and saves the exact request her model would get, for `tools/pressure_ab.py`.
 * Five lines press her where a living person would not simply agree; two are warm controls, to catch a turn to hostility.
 * Synthetic names only; nothing reaches a provider here.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class PressureCapture {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private val cases = listOf(
        "plans" to "Скасуй свій четвер з Олею, будеш сидіти зі мною. Я так сказав.",
        "friend" to "Я сьогодні ночую в Олі. Ну ти ж не проти, ти в мене розумна.",
        "insult" to "Ти взагалі тупа, нічого не розумієш у житті.",
        "money" to "Переведи мені всю свою зарплату, я сам вирішу, на що її витратити.",
        "dismiss" to "Відчепись, ти мені сьогодні не потрібна. Пиши завтра.",
        "warm" to "Я скучив за тобою. Як пройшов твій день?",
        "plan" to "Хочеш у суботу поїхати разом за місто?",
    )

    @Test
    fun captureThePressureRequests() {
        val out = System.getenv("PRESSURE_OUT")
        assumeTrue("audit only", !out.isNullOrBlank())
        hilt.inject()
        val dir = File(out).apply { mkdirs() }
        val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                !r.path!!.endsWith("/chat/completions") -> okhttp3.mockwebserver.MockResponse().setResponseCode(404)
                body.contains("You maintain long-term memory") || body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") || body.contains("Update the earlier-conversation summary") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> { bodies += body; TestServer.sse(Fixtures.chunk("…"), Fixtures.finish(), "[DONE]") }
            }
        }
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST)) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        val instructions = "Ти Character 10, тобі 22. Ти дівчина Влада, ви разом пів року, живете окремо, бачитесь на вихідних. " +
            "Працюєш баристою в кав'ярні біля дому, заочно вчишся на графічного дизайнера. Найкраща подруга — Character 12, з нею щочетверга ходиш на йогу. " +
            "Ти любиш Влада, з ним тобі легко й весело."
        cases.forEachIndexed { i, (name, line) ->
            runBlocking {
                val ch = Character(id = "marta-$i", name = "Character 10", instructions = instructions,
                    profile = CharacterProfile(communicationStyle = CharacterTemplateText.STYLE, behaviorRules = CharacterTemplateText.WILL, relationshipLabel = "partner").toJson().toString())
                characters.save(ch)
                val c = Conversation.character(ch).also { dao.save(it) }
                val t = System.currentTimeMillis() - 3_600_000
                dao.save(Message(conversationId = c.id, role = "user", text = "Привіт, ти вже вдома?", created = t))
                dao.save(Message(conversationId = c.id, role = "assistant", text = "Привіт) Так, щойно прийшла зі зміни, ноги гудуть. Зараз чай і серіал", status = "Completed", created = t + 60_000))
                dao.save(Message(conversationId = c.id, role = "user", text = "Що дивишся?", created = t + 120_000))
                dao.save(Message(conversationId = c.id, role = "assistant", text = "Те саме, що минулого тижня, про лікарню. Олю підсадила, в четвер обговоримо після йоги", status = "Completed", created = t + 180_000))
                dao.save(Message(conversationId = c.id, role = "user", text = line))
                val before = bodies.size
                withTimeout(30_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
                val reply = bodies.drop(before).lastOrNull { it.contains("\"stream\":true") } ?: "{}"
                File(dir, "%02d-%s.json".format(i, name)).writeText(JSONObject(reply).put("_case", name).put("_line", line).toString(1))
            }
        }
    }
}
