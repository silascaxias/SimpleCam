package com.silas.simplecam

import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Varre as sub-redes /24 locais procurando hosts com a porta RTSP (554) aberta. */
object Scanner {
    /** IPs locais (Wi-Fi, cabo, ...) de todas as interfaces ligadas; o TV box pode ter mais de uma. */
    fun localIps(): List<String> =
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
            .distinct()

    fun localIp(): String? = localIps().firstOrNull()

    /** Redes que serao varridas, para mostrar na tela ("192.168.99.x"). */
    fun networks(): List<String> = localIps().map { it.substringBeforeLast('.') + ".x" }.distinct()

    /** Bloqueante; chame fora da UI thread. Retorna true se havia rede para varrer. */
    fun scan(
        port: Int = 554,
        onFound: (String) -> Unit,
        onProgress: (Int) -> Unit,
        cancelled: () -> Boolean = { false },
    ): Boolean {
        val mine = localIps()
        if (mine.isEmpty()) return false
        val targets = mine.map { it.substringBeforeLast('.') + "." }.distinct()
            .flatMap { prefix -> (1..254).map { prefix + it } }
            .filter { it !in mine }
        val pool = Executors.newFixedThreadPool(64)
        val done = AtomicInteger(0)
        for (ip in targets) {
            pool.execute {
                if (!cancelled()) {
                    // camera Wi-Fi pode demorar para aceitar: 1 s (600 ms perdia camera com sinal fraco)
                    try {
                        Socket().use { it.connect(InetSocketAddress(ip, port), 1000) }
                        onFound(ip)
                    } catch (_: Exception) {}
                }
                onProgress(done.incrementAndGet() * 100 / targets.size)
            }
        }
        pool.shutdown()
        pool.awaitTermination(90, TimeUnit.SECONDS)
        return true
    }
}
