package dev.flak.ai

import android.text.TextUtils
import android.view.inputmethod.EditorInfo
import dev.flak.ai.ui.components.initialCaps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SentenceCapsTest {
    private val composer = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES or
        EditorInfo.TYPE_TEXT_FLAG_AUTO_CORRECT or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE

    private fun caps(text: String, type: Int = composer) = initialCaps(type) { TextUtils.getCapsMode(text, text.length, it) }

    @Test fun anEmptyComposerStartsWithACapital() = assertNotEquals(0, caps(""))

    @Test fun aSentenceAfterAFullStopStartsWithACapital() = assertNotEquals(0, caps("Привіт. "))

    @Test fun theMiddleOfASentenceHasNone() = assertEquals(0, caps("Привіт, як"))

    @Test fun aFieldThatAsksForNoCapitalsGetsNone() = assertEquals(0, caps("", EditorInfo.TYPE_CLASS_TEXT))

    @Test fun aNumberFieldGetsNone() =
        assertEquals(0, caps("", EditorInfo.TYPE_CLASS_NUMBER or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES))

    @Test fun aConnectionThatFailsGivesNone() =
        assertEquals(0, initialCaps(composer) { error("closed") })
}
