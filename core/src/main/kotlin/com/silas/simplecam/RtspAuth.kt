package com.silas.simplecam

import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest

/** Valida usuario/senha com um RTSP DESCRIBE (Basic ou Digest) no canal de controle TCP. */
object RtspAuth {
    sealed class Result {
        object Ok : Result()
        object BadCredentials : Result()
        data class Error(val msg: String) : Result()
    }

    fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }

    fun digestResponse(
        user: String, realm: String, pass: String, nonce: String,
        method: String, uri: String, qop: String? = null, nc: String = "00000001", cnonce: String = "",
    ): String {
        val ha1 = md5("$user:$realm:$pass")
        val ha2 = md5("$method:$uri")
        return if (qop == null) md5("$ha1:$nonce:$ha2") else md5("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
    }

    /** Monta o cabecalho Authorization (Digest ou Basic) a partir do desafio WWW-Authenticate. */
    fun authorization(www: String, user: String, pass: String, method: String, uri: String, nc: Int = 1): String {
        fun p(k: String) = Regex("""$k="?([^",]+)"?""", RegexOption.IGNORE_CASE).find(www)?.groupValues?.get(1)
        if (!www.contains("Digest", true))
            return "Basic " + Base64Lite.encode("$user:$pass".toByteArray())
        val realm = p("realm") ?: ""; val nonce = p("nonce") ?: ""
        val qop = p("qop")?.split(",")?.firstOrNull()?.trim()
        val cn = "0a1b2c3d"; val ncs = "%08x".format(nc)
        val r = digestResponse(user, realm, pass, nonce, method, uri, qop, ncs, cn)
        return "Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$uri\", response=\"$r\"" +
            (if (qop != null) ", qop=$qop, nc=$ncs, cnonce=\"$cn\"" else "")
    }

    /**
     * Bloqueante; chame fora da UI thread. Le a resposta inteira (cabecalhos + corpo, como o RtspClient) e, se a camera
     * fechar a conexao depois do 401, manda o pedido com a senha numa conexao nova.
     */
    fun check(ip: String, port: Int, user: String, pass: String, path: String): Result {
        val uri = "rtsp://$ip:$port/$path"
        var sock: Socket? = null
        fun open(): Socket = Socket().also { it.connect(InetSocketAddress(ip, port), 3000); it.soTimeout = 5000; sock = it }
        fun request(s: Socket, cseq: Int, auth: String?): Pair<Int, Map<String, String>> {
            val req = "DESCRIBE $uri RTSP/1.0\r\nCSeq: $cseq\r\nAccept: application/sdp\r\nUser-Agent: SimpleCam\r\n" +
                (if (auth != null) "Authorization: $auth\r\n" else "") + "\r\n"
            s.getOutputStream().write(req.toByteArray()); s.getOutputStream().flush()
            val i = s.getInputStream()
            var status = readLine(i) ?: return 0 to emptyMap()
            while (status.isBlank()) status = readLine(i) ?: return 0 to emptyMap()
            val code = status.split(" ").getOrNull(1)?.toIntOrNull() ?: 0
            val h = HashMap<String, String>()
            while (true) {
                val l = readLine(i) ?: break; if (l.isEmpty()) break
                val k = l.substringBefore(':').trim().lowercase()
                if (k !in h) h[k] = l.substringAfter(':', "").trim() // o 1o WWW-Authenticate (Digest costuma vir antes)
            }
            var left = h["content-length"]?.toIntOrNull() ?: 0 // descarta o corpo: senao o proximo pedido le lixo
            val buf = ByteArray(1024)
            while (left > 0) { val n = i.read(buf, 0, minOf(left, buf.size)); if (n < 0) break; left -= n }
            return code to h
        }
        return try {
            var s = open()
            val (c1, h1) = request(s, 1, null)
            if (c1 == 200) return Result.Ok
            if (c1 == 0) return Result.Error("sem resposta RTSP")
            if (c1 != 401) return Result.Error("resposta $c1")
            val www = h1["www-authenticate"] ?: return Result.Error("401 sem desafio")
            val auth = authorization(www, user, pass, "DESCRIBE", uri, 1)
            var (c2, _) = runCatching { request(s, 2, auth) }.getOrDefault(0 to emptyMap())
            if (c2 == 0) { // a camera fechou a conexao depois do 401: de novo numa conexao nova
                runCatching { s.close() }
                s = open()
                c2 = request(s, 2, auth).first
            }
            // algumas cameras (Yoosee) respondem 400 em vez de 401 quando a senha esta errada ou vazia
            when (c2) { 200 -> Result.Ok; 400, 401, 403 -> Result.BadCredentials; 0 -> Result.Error("sem resposta com senha"); else -> Result.Error("resposta $c2") }
        } catch (e: Exception) {
            Result.Error(e.javaClass.simpleName)
        } finally { runCatching { sock?.close() } }
    }

    private fun readLine(i: java.io.InputStream): String? {
        val b = java.io.ByteArrayOutputStream()
        while (true) {
            val c = i.read(); if (c < 0) return if (b.size() == 0) null else b.toString()
            if (c == '\n'.code) return b.toString().trimEnd('\r')
            b.write(c)
        }
    }
}


/** Base64 sem depender de android.util / java.util.Base64 (que so existe no Android 8+). */
object Base64Lite {
    private const val T = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    fun encode(b: ByteArray): String {
        val o = StringBuilder()
        var i = 0
        while (i < b.size) {
            val b0 = b[i].toInt() and 0xff
            val b1 = if (i + 1 < b.size) b[i + 1].toInt() and 0xff else 0
            val b2 = if (i + 2 < b.size) b[i + 2].toInt() and 0xff else 0
            o.append(T[b0 shr 2]).append(T[((b0 and 3) shl 4) or (b1 shr 4)])
            o.append(if (i + 1 < b.size) T[((b1 and 15) shl 2) or (b2 shr 6)] else '=')
            o.append(if (i + 2 < b.size) T[b2 and 63] else '=')
            i += 3
        }
        return o.toString()
    }
}
