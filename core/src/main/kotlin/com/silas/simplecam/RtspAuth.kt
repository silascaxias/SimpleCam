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

    /** Bloqueante; chame fora da UI thread. */
    fun check(ip: String, port: Int, user: String, pass: String, path: String): Result {
        val uri = "rtsp://$ip:$port/$path"
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(ip, port), 3000); s.soTimeout = 4000
                val out = s.getOutputStream(); val inp = s.getInputStream().bufferedReader()
                fun request(cseq: Int, auth: String?): Pair<Int, String> {
                    val req = "DESCRIBE $uri RTSP/1.0\r\nCSeq: $cseq\r\nAccept: application/sdp\r\n" +
                        (if (auth != null) "Authorization: $auth\r\n" else "") + "\r\n"
                    out.write(req.toByteArray()); out.flush()
                    val status = inp.readLine() ?: return 0 to ""
                    val code = status.split(" ").getOrNull(1)?.toIntOrNull() ?: 0
                    val hdr = StringBuilder()
                    while (true) { val l = inp.readLine() ?: break; if (l.isEmpty()) break; hdr.append(l).append('\n') }
                    return code to hdr.toString()
                }
                val (c1, h1) = request(1, null)
                if (c1 == 200) return Result.Ok
                if (c1 != 401) return Result.Error("resposta $c1")
                val www = h1.lines().firstOrNull { it.startsWith("WWW-Authenticate", true) }
                    ?: return Result.Error("sem desafio de autenticacao")
                fun p(k: String) = Regex("""$k="?([^",]+)"?""", RegexOption.IGNORE_CASE).find(www)?.groupValues?.get(1)
                val auth = if (www.contains("Digest", true)) {
                    val realm = p("realm") ?: ""; val nonce = p("nonce") ?: ""
                    val qop = p("qop")?.split(",")?.firstOrNull()?.trim()
                    val cn = "0a1b2c3d"
                    val r = digestResponse(user, realm, pass, nonce, "DESCRIBE", uri, qop, "00000001", cn)
                    "Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$uri\", response=\"$r\"" +
                        (if (qop != null) ", qop=$qop, nc=00000001, cnonce=\"$cn\"" else "")
                } else "Basic " + Base64Lite.encode("$user:$pass".toByteArray())
                val (c2, _) = request(2, auth)
                when (c2) { 200 -> Result.Ok; 401, 403 -> Result.BadCredentials; else -> Result.Error("resposta $c2") }
            }
        } catch (e: Exception) {
            Result.Error(e.javaClass.simpleName)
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
