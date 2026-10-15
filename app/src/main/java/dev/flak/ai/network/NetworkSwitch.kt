package dev.flak.ai.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import okhttp3.OkHttpClient

/**
 * New requests go over the network the phone uses now. OkHttp keeps idle connections in its pool, each bound to the network
 * it was opened on; after the phone moved to another one (mobile data → Wi-Fi) a request reused a connection on the old
 * network, and Android closed that network when its linger ended (30 s) with the request in flight.
 *
 * Pixel 10, rc.16, 14:30: Wi-Fi «Valk 5» became the default at 14:30:24; a Seedream 5.0 Pro request sent at 14:30:32 went over
 * the old mobile connection; `handleLingerComplete for [107 CELLULAR]` at 14:30:55 cut it — «Статус фото на сервері невідомий».
 * When the default network changes, the idle connections are dropped (`evictAll`; a call in flight is not touched).
 */
object NetworkSwitch {
    fun follow(context: Context, client: OkHttpClient) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { cm.registerDefaultNetworkCallback(Follower(client)) }
    }

    /** One client's view of the default network: when it changes, that client's idle connections leave its pool. */
    internal class Follower(private val client: OkHttpClient) : ConnectivityManager.NetworkCallback() {
        @Volatile private var current: Network? = null

        override fun onAvailable(network: Network) {
            val previous = current
            current = network
            if (previous == null || previous == network) return
            client.connectionPool.evictAll()
            dev.flak.ai.domain.background.JobLog.event("NETWORK_DEFAULT_CHANGED", detail = "idle connections dropped")
        }
    }
}
