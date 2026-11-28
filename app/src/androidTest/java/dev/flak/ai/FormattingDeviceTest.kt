package dev.flak.ai

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import dev.flak.ai.data.Message
import dev.flak.ai.ui.chat.AssistantMessage
import dev.flak.ai.ui.chat.ChatItem
import dev.flak.ai.ui.chat.LocalComposeProse
import dev.flak.ai.ui.chat.LocalSmoothStreaming
import dev.flak.ai.ui.theme.FlakTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/**
 * MD-01 on Android itself: the user's formatting fixture (`/data/local/tmp/fixture.md`, pushed by the audit script) as one
 * main-chat reply, drawn by the real TextView, Markwon and fonts, screen by screen into `files/formatting-check/`; and the
 * same text streamed into the reply without a crash.
 */
class FormattingDeviceTest {
    /** MD-09: the main chat draws its prose on Compose (ExperimentalFeature.COMPOSE_TEXT, on by default); `-e compose false` draws the Markwon view. */
    private val compose_ by lazy { androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("compose") != "false" }

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val fixture by lazy {
        val file = File("/data/local/tmp/fixture.md")
        if (file.isFile && file.canRead()) file.readText() else builtInFixture()
    }

    private fun builtInFixture(): String = buildString {
        appendLine("# Огляд форматування та типографіки FlaK")
        appendLine()
        appendLine("Цей документ перевіряє рендеринг **жирного тексту**, *курсиву*, `вбудованого коду`, блоків коду, широких таблиць та вкладених списків.")
        appendLine()
        for (i in 1..20) {
            appendLine("## Розділ $i: Архітектура обробки контексту та виводу")
            appendLine()
            appendLine("> Важлива примітка щодо стабільності потокового рендерингу на розділі $i без стрибків висоти.")
            appendLine()
            appendLine("- Перший пункт рівня 1 у секції $i з додатковим поясненням деталей форматування")
            appendLine("  - Вкладений підпункт рівня 2 для перевірки відступів та переносів")
            appendLine("- Другий пункт із `inline_symbol_$i` та посиланням на конфігурацію")
            appendLine()
            if (i % 3 == 0) {
                appendLine("```kotlin")
                appendLine("fun processSection$i(input: List<String>, threshold: Int = 48): Map<String, Int> {")
                appendLine("    return input.filter { it.length >= threshold }.groupingBy { it.take(12) }.eachCount()")
                appendLine("}")
                appendLine("```")
                appendLine()
            }
            if (i % 4 == 0) {
                appendLine("| Компонент | Мінімальна висота | Поведінка переповнення | Токен оформлення | Статус |")
                appendLine("| :--- | :--- | :--- | :--- | :--- |")
                appendLine("| FlakSearchBar | 48.dp | Ellipsis в одному рядку | Tokens.Sizes.touchMin | Готово |")
                appendLine("| FlakSwitchRow | 48.dp | Багаторядковий підзаголовок | LocalThemeShapes.card | Готово |")
                appendLine("| CodeBlockCard | Автовисота | Єдиний горизонтальний скрол | surfaceContainerHigh | Готово |")
                appendLine()
            }
        }
    }

    private fun reply(text: String, status: String) = Message(id = "r", conversationId = "c", role = "assistant", status = status, created = 1, text = text)

    @Test fun theWholeFixtureIsDrawnScreenByScreen() {
        val context = compose.activity
        val out = File(context.filesDir, "formatting-check").apply { deleteRecursively(); mkdirs() }
        lateinit var scroll: ScrollState
        compose.setContent {
            scroll = rememberScrollState()
            FlakTheme {
                Surface(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalSmoothStreaming provides true, LocalComposeProse provides compose_) {
                        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                            AssistantMessage(ChatItem.Assistant(reply(fixture, "Completed"), emptyList(), true), false, {}, {}, {}, {}, {})
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val viewport = compose.onRoot().fetchSemanticsNode().size.height
        assertTrue("the reply is long: ${scroll.maxValue}", scroll.maxValue > viewport * 10)
        var page = 0
        while (true) {
            compose.waitForIdle()
            val image: Bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
            File(out, "page-%03d.png".format(page)).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (scroll.value >= scroll.maxValue) break
            val next = minOf(scroll.maxValue, scroll.value + viewport * 9 / 10)
            compose.runOnIdle { runBlocking { scroll.scrollTo(next) } }
            page++
        }
        File(out, "pages.txt").writeText("${page + 1} pages, viewport $viewport px, content ${scroll.maxValue + viewport} px")
    }

    @Test fun theFixtureStreamsIntoTheReplyWithoutACrash() {
        var text by mutableStateOf("")
        var status by mutableStateOf("Streaming")
        compose.setContent {
            FlakTheme {
                Surface(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalSmoothStreaming provides true, LocalComposeProse provides compose_) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            AssistantMessage(ChatItem.Assistant(reply(text, status), emptyList(), true), status == "Streaming", {}, {}, {}, {}, {})
                        }
                    }
                }
            }
        }
        // `-e limit N` streams only the first N characters.
        val source = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("limit")?.toInt()?.let { fixture.take(it) } ?: fixture
        var at = 0
        while (at < source.length) {
            at = minOf(source.length, at + 211)
            compose.runOnIdle { text = source.substring(0, at) }
            compose.mainClock.advanceTimeBy(48)
        }
        compose.runOnIdle { status = "Completed" }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }
}
