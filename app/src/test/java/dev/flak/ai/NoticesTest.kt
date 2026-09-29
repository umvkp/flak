package dev.flak.ai

import dev.flak.ai.data.Notices
import org.junit.Assert.*
import org.junit.Test

class NoticesTest {
    @Test fun shortInformationIsTransientWhileActionableErrorsStayActionable() {
        assertTrue(Notices.Notice("Чат видалено").transient)
        assertTrue(Notices.Notice("Seedream 5.0", icon = Notices.Icon.IMAGE).transient)
        assertFalse(Notices.Notice("Потрібна модель", actionLabel = "Обрати", action = {}).transient)
        assertFalse(Notices.Notice("Помилка", details = "Provider rejected request").transient)
    }
}
