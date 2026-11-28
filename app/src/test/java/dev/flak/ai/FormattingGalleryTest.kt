package dev.flak.ai

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.data.Message
import dev.flak.ai.ui.chat.AssistantMessage
import dev.flak.ai.ui.chat.ChatItem
import dev.flak.ai.ui.chat.LocalSmoothStreaming
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A gallery of finished replies of different shapes at the reference viewport (UI-10): pictures to look at, and the rules they broke. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FormattingGalleryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun shot(name: String, text: String, dark: Boolean = false) {
        compose.setContent {
            FlakTheme(mode = if (dark) "Dark" else "Light") {
                CompositionLocalProvider(LocalSmoothStreaming provides true) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(8.dp)) {
                        AssistantMessage(ChatItem.Assistant(Message(id = name, conversationId = "g", role = "assistant", text = text, status = "Completed", created = 1), emptyList(), false), false, {}, {}, {}, {}, {})
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/gallery/$name.png")
    }

    @Test fun headingsListsQuotes() = shot("headings", """
        # Заголовок першого рівня
        ## Другий рівень
        ### Третій рівень
        Звичайний абзац із **жирним**, *курсивом*, ~~закресленим~~ і `inline code` та [посиланням](https://flak.dev).

        - Пункт списку
          - Вкладений пункт
            - Ще глибше
        - Другий пункт з дуже довгим текстом, що переноситься на кілька рядків, щоб побачити відступ
        1. Перший
        2. Другий
           1. Вкладений нумерований
        10. Десятий

        > Цитата: важлива думка, яка теж може бути довгою й переноситися на кілька рядків.
        > > Вкладена цитата

        ---
        - [x] Виконано
        - [ ] Не виконано
    """.trimIndent()).also {
        // A rule spans the reply (it was a dot), and a task list shows checkboxes, not raw brackets.
        compose.onAllNodesWithTag("markdown-rule", useUnmergedTree = true).fetchSemanticsNodes().single().let { rule ->
            org.junit.Assert.assertTrue("the rule spans the reply: ${rule.size.width}", rule.size.width > 600)
        }
        val shown = buildString {
            fun walk(v: android.view.View) { if (v is android.widget.TextView) append(v.text); if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
            walk(compose.activity.window.decorView)
        }
        org.junit.Assert.assertFalse("no raw task brackets: $shown", shown.contains("[x]") || shown.contains("[ ]"))
    }

    /** A reply laid out as REPLY_LAYOUT asks, dark, with a shell script: the gaps and the code colours (the user, 2026-10-30). */
    @Test fun aStructuredReplyWithAScript() = shot("structured_dark", """
        Обидві вразливості виправлені 21 жовтня; оновіть PHP і перезапустіть воркери.

        ## 1. Що сталося

        Помилка виникає під час обробки нестачі пам'яті.

        Наступний запит у тому самому процесі може прочитати застарілий стан.

        ## 2. Як перевірити сервер

        1. Подивіться версію PHP.
        2. Порівняйте її з виправленими.
        3. Перезапустіть **усі** робочі процеси.

        ```bash
        #!/usr/bin/env bash
        # перевірка версії
        if [ "${'$'}(php -r 'echo PHP_VERSION;')" \< "8.2.35" ]; then
          echo "потрібне оновлення"
        fi
        ```

        ---

        **Що далі:** можу зробити з цього чек-лист.
    """.trimIndent(), dark = true)

    @Test fun codeAndTable() = shot("code_table", """
        Ось приклад:

        ```kotlin
        fun factorial(n: Int): Long = if (n <= 1) 1 else n * factorial(n - 1) // дуже довгий рядок коментаря, що виходить за межі екрана
        ```

        | Мова | Типізація | Пам'ять | Швидкість | Де найкраще |
        |---|---|---|---|---|
        | Kotlin | статична | GC | висока | Android, сервери |
        | Rust | статична | власність | дуже висока | системи |

        ```
        без мови
        ```
        Кінець.
    """.trimIndent())

    @Test fun mixedLanguagesAndEmoji() = shot("mixed", """
        **Підсумок 🙂**: English words, кирилиця, עברית і 数字 123 разом.

        Формула: E = mc², а також H₂O; дроби ½ і ¾.

        Дуже_довге_слово_без_пробілів_https://example.com/a/very/long/path/that/should/wrap/somewhere/without/breaking/layout
    """.trimIndent())

    @Test fun darkTheme() = shot("dark", """
        ## Темна тема
        Текст з `кодом`, **жирним** і [посиланням](https://flak.dev).

        ```python
        print("hello")
        ```
        > Цитата
    """.trimIndent(), dark = true)
}
