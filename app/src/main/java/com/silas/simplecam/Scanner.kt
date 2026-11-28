package com.silas.simplecam

import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Varre a sub-rede /24 local procurando hosts com a porta RTSP (554) aberta. */
object Scanner {
    fun localIp(): String? =
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }?.hostAddress

    /** Bloqueante; chame fora da UI thread. Retorna true se havia rede para varrer. */
    fun scan(
        port: Int = 554,
        onFound: (String) -> Unit,
        onProgress: (Int) -> Unit,
        cancelled: () -> Boolean = { false },
    ): Boolean {
        val me = localIp() ?: return false
        val prefix = me.substringBeforeLast('.') + "."
        val pool = Executors.newFixedThreadPool(48)
        val done = AtomicInteger(0)
        for (i in 1..254) {
            val ip = prefix + i
            pool.execute {
                if (!cancelled() && ip != me) {
                    try {
                        Socket().use { it.connect(InetSocketAddress(ip, port), 600) }
                        onFound(ip)
                    } catch (_: Exception) {}
                }
                onProgress(done.incrementAndGet() * 100 / 254)
            }
        }
        pool.shutdown()
        pool.awaitTermination(60, TimeUnit.SECONDS)
        return true
    }
}
