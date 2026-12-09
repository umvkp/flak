package dev.flak.ai

import dev.flak.ai.network.awaitReading
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

/** NET-05 (audit 9.5.0): Stop ends a page or file download at once, not when its slow body is finally read. */
class BodyReadCancelTest {
    @Test fun stopDuringASlowBodyEndsTheReadAtOnce() = runBlocking {
        val server = MockWebServer()
        // Headers at once, then one byte every ten seconds.
        server.enqueue(MockResponse().setBody("x".repeat(1000)).throttleBody(1, 10, TimeUnit.SECONDS))
        server.start()
        try {
            val client = OkHttpClient.Builder().callTimeout(180, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS).build()
            var headers = false
            val reading = launch(Dispatchers.IO) {
                client.newCall(Request.Builder().url(server.url("/file")).build()).awaitReading { res ->
                    headers = true
                    res.body!!.bytes()
                }
            }
            withTimeoutOrNull(5_000) { while (!headers) delay(10) }
            assertTrue("the headers came", headers)
            val started = System.currentTimeMillis()
            val stopped = withContext(Dispatchers.Default) { withTimeoutOrNull(1_000) { reading.cancelAndJoin(); true } }
            assertNotNull("the read ended within a second of Stop, not after ${System.currentTimeMillis() - started} ms", stopped)
        } finally {
            // The throttled body is still being sent: the server's own shutdown would wait for it.
            runCatching { server.shutdown() }
        }
    }
}
