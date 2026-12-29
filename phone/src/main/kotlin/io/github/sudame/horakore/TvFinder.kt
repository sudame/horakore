package io.github.sudame.horakore

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import java.net.Inet4Address
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** 同じ Wi-Fi で「ほらこれ」を開いている TV を探す。集めるのをやめると探すのもやめる。 */
fun findTvs(context: Context): Flow<Tv> = callbackFlow {
    val nsd = context.getSystemService(NsdManager::class.java)
    val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(info: NsdServiceInfo) = resolve(info, retries = 3)

        // Android 13 までは住所の問い合わせを同時に 1 つしかできず、重なると失敗するのでやり直す。
        @Suppress("DEPRECATION")
        private fun resolve(info: NsdServiceInfo, retries: Int) {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val addresses = if (Build.VERSION.SDK_INT >= 34) resolved.hostAddresses else listOf(resolved.host)
                    val host = addresses.firstNotNullOfOrNull { (it as? Inet4Address)?.hostAddress }
                    if (host != null) trySend(Tv(host, resolved.port))
                }

                override fun onResolveFailed(failed: NsdServiceInfo, code: Int) {
                    if (retries > 0) resolve(info, retries - 1)
                }
            })
        }

        override fun onServiceLost(info: NsdServiceInfo) = Unit
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        override fun onStartDiscoveryFailed(type: String, code: Int) {
            Log.w("TvFinder", "TV を探し始められない: $code")
            close()
        }
    }
    nsd.discoverServices("_horakore._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
    awaitClose {
        try {
            nsd.stopServiceDiscovery(listener)
        } catch (_: IllegalArgumentException) {
            // 探し始めるのに失敗していた。
        }
    }
}
