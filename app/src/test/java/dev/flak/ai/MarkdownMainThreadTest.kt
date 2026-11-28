package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.ui.chat.MarkdownRenderer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Concurrency audit: the main thread read the Markdown cache under the same lock every background
 * parse held for a whole Markwon render, so each streamed token's re-parse (worst with highlighted
 * code) stalled the UI. With a parse in progress on another thread, the cache read and the first-frame
 * parse return at once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MarkdownMainThreadTest {
    private val renderer = MarkdownRenderer(ApplicationProvider.getApplicationContext(), false, 40f)

    private fun parsingLock() = MarkdownRenderer::class.java.getDeclaredField("parsing").let { it.isAccessible = true; it.get(renderer) as ReentrantLock }

    @Test fun theMainThreadNeverWaitsBehindABackgroundParse() {
        val done = renderer.parse("**ready**")
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val busy = Thread { parsingLock().lock(); held.countDown(); release.await(5, TimeUnit.SECONDS); parsingLock().unlock() }.apply { start() }
        assertTrue(held.await(5, TimeUnit.SECONDS))
        val started = System.nanoTime()
        assertSame("a cached block comes back while another parse runs", done, renderer.cached("**ready**"))
        assertNull("the first frame does not wait for Markwon; it parses off the main thread instead", renderer.parseNow("*new text*"))
        assertTrue("no wait", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 200)
        release.countDown(); busy.join()
        assertNotNull(renderer.parseNow("*new text*"))
    }

    @Test fun aSupersededStreamPrefixLeavesTheCache() {
        renderer.parse("Привіт, як")
        renderer.parse("Привіт, як справи?")
        renderer.forget("Привіт, як")
        assertNull(renderer.cached("Привіт, як"))
        assertNotNull(renderer.cached("Привіт, як справи?"))
    }
}
