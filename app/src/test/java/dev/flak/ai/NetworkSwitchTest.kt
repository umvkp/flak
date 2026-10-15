package dev.flak.ai

import android.app.Application
import android.net.ConnectivityManager
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.network.NetworkSwitch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork

/**
 * After the phone changes its default network (mobile data → Wi-Fi), new requests never reuse an idle connection of the old
 * one (NET-01). Pixel 10 rc.16 14:30: a Seedream request went over the old mobile connection and died when Android closed it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NetworkSwitchTest {
    @Test fun aNewDefaultNetworkDropsTheIdleConnectionsOfTheOldOne() {
        val server = MockWebServer().apply { repeat(3) { enqueue(MockResponse().setBody("ok")) }; start() }
        val client = OkHttpClient()
        fun call() = client.newCall(Request.Builder().url(server.url("/")).build()).execute().use { it.body!!.string() }
        val app = ApplicationProvider.getApplicationContext<Application>()
        NetworkSwitch.follow(app, client)
        val callbacks = shadowOf(app.getSystemService(ConnectivityManager::class.java)).networkCallbacks
        org.junit.Assert.assertTrue("the default-network callback is registered: ${callbacks.size}", callbacks.isNotEmpty())
        val mobile = ShadowNetwork.newInstance(107)
        val wifi = ShadowNetwork.newInstance(108)
        callbacks.forEach { it.onAvailable(mobile) }
        call()
        assertEquals("the connection stays pooled on the same network", 1, client.connectionPool.connectionCount())
        callbacks.forEach { it.onAvailable(mobile) }
        assertEquals(1, client.connectionPool.connectionCount())
        // OkHttp returns a finished connection to the pool a moment after the response is closed.
        val until = System.currentTimeMillis() + 2_000
        while (client.connectionPool.idleConnectionCount() < 1 && System.currentTimeMillis() < until) Thread.sleep(10)
        callbacks.forEach { it.onAvailable(wifi) }
        assertEquals("the old network's idle connection is gone", 0, client.connectionPool.connectionCount())
        assertEquals("ok", call())
        server.shutdown()
    }
}
