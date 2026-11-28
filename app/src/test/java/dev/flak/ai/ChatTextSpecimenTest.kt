package dev.flak.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.ui.chat.Markdown
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Reference-sized visual QA for the text renderer; no chat chrome or bubble styling is copied. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatTextSpecimenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun mixedUkrainianDocumentRendersAtMobileWidth() {
        compose.setContent {
            FlakTheme(mode = "Dark", palette = "Default") {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                        .verticalScroll(rememberScrollState()).padding(16.dp)) {
                    Markdown("""# Аналіз системи

Це звичайний абзац. Тут є **жирний текст**, *курсив*, ~~закреслення~~ та `inline code`.

## Основні можливості

- Підтримка кількох моделей
- Потокова генерація
  - вкладений пункт із довшим текстом, який природно переноситься на наступний рядок

### Послідовність роботи

1. Користувач вводить повідомлення.
2. FlaK передає запит моделі.
   Продовження цього пункту лишається з його номером.

> Хороший інтерфейс майже непомітний. Користувач думає про свою задачу.

| Модель | Провайдер | Streaming |
| --- | --- | --- |
| GPT | OpenAI | ✓ |
| Claude | Anthropic | ✓ |

```kotlin
fun main() {
    println("Привіт, FlaK 🙂")
}
```
""".trimIndent())
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/chat-text-specimen-dark.png")
    }
}
