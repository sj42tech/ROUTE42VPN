package io.github.sj42tech.route42

import android.net.NetworkCapabilities
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.sj42tech.route42.tunnel.TunnelRuntime
import java.net.Proxy
import java.net.URL
import javax.net.ssl.HttpsURLConnection

// Opt-in only. End-to-end samples include the server, radio, TLS and test process.
internal fun benchmarkVpn(stack: String) {
    val cm = Route42Application.connectivity
    val vpn = checkNotNull(cm.activeNetwork)
    check(cm.getNetworkCapabilities(vpn)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true)
    val state = TunnelRuntime.state.value
    check(state.stack?.label == stack)
    val size = 2_000_000
    val url = URL("https://speed.cloudflare.com/__down?bytes=$size")
    val buffer = ByteArray(32 * 1024)
    repeat(3) {
        val cpu = Process.getElapsedCpuTime()
        val start = SystemClock.elapsedRealtime()
        val connection = vpn.openConnection(url, Proxy.NO_PROXY) as HttpsURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 15_000
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Connection", "close")
            check(connection.responseCode == 200)
            var bytes = 0
            connection.inputStream.use { input ->
                while (bytes <= size) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    bytes += count
                }
            }
            check(bytes == size)
        } finally {
            connection.disconnect()
        }
        val elapsed = SystemClock.elapsedRealtime() - start
        val cpuMs = Process.getElapsedCpuTime() - cpu
        check(vpn == cm.activeNetwork && TunnelRuntime.state.value.checkId == state.checkId)
        Log.i("Route42Bench", "stack=$stack bytes=$size ms=$elapsed cpuMs=$cpuMs pssKiB=${Debug.getPss()}")
    }
}
