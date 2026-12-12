package com.silas.simplecam

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Uma camera (um IP). A camera dupla manda 2 videos empilhados no mesmo quadro. */
data class CameraCfg(
    val name: String,
    val ip: String,
    val port: Int,
    val user: String,
    val password: String,
    val pathHd: String,
    val pathSd: String,
    val quality: String, // "auto" | "hd" | "sd"
    val split: Boolean = true, // camera de duas lentes: 2 videos empilhados no mesmo quadro
    val tcp: Boolean = false, // midia por TCP em vez de UDP (o app escolhe sozinho)
    val soft: Boolean = false, // decodificador por software (so cabe no SD): plano B no Android
    val showInfo: Boolean = false, // opcao: mostra a qualidade em uso (HD/SD) num canto
    val showReason: Boolean = true, // opcao: mostra o motivo tecnico da falha na tela
    val audio: Boolean = false, // opcao: som ligado (icone de volume e audio); desligado = so video
) {
    fun isSd(total: Int) = when (quality.lowercase()) { "sd" -> true; "hd" -> false; else -> total > 1 }

    /** URL sem credenciais (usada no RTSP com autenticacao no cabecalho). */
    fun plainUrl(total: Int): String =
        "rtsp://$ip:$port/" + (if (isSd(total)) pathSd else pathHd).trimStart('/')

    /** URL com usuario e senha (PC: o FFmpeg le a autenticacao da propria URL). */
    fun url(total: Int): String {
        val path = (if (isSd(total)) pathSd else pathHd).trimStart('/')
        return "rtsp://${enc(user)}:${enc(password)}@$ip:$port/$path"
    }

    fun mask(s: String): String =
        if (password.isEmpty()) s else s.replace(password, "***").replace(enc(password), "***")

    private fun enc(s: String): String {
        val sb = StringBuilder()
        for (b in s.encodeToByteArray()) {
            val c = b.toInt() and 0xff
            if ((c in 'A'.code..'Z'.code) || (c in 'a'.code..'z'.code) || (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '.'.code || c == '_'.code
            ) sb.append(c.toChar())
            else sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
        }
        return sb.toString()
    }
}

/** Uma camera achada na rede pela busca automatica, com a senha que ela aceitou. */
data class CameraFound(val ip: String, val user: String, val password: String)

/** Opcoes da tela de configuracao (valem para todas as cameras). */
data class Options(val info: Boolean = false, val reason: Boolean = true, val audio: Boolean = false)

object Config {
    const val DEFAULT_USER = "admin"
    const val MAX_CAMERAS = 4

    private val json = Json { ignoreUnknownKeys = true }

    fun options(text: String): Options = try {
        val o = json.parseToJsonElement(text).jsonObject["options"]?.jsonObject
        Options(
            info = o?.get("info")?.jsonPrimitive?.booleanOrNull ?: false,
            reason = o?.get("reason")?.jsonPrimitive?.booleanOrNull ?: true,
            audio = o?.get("audio")?.jsonPrimitive?.booleanOrNull ?: false,
        )
    } catch (e: Exception) { Options() }

    fun parse(text: String): List<CameraCfg> {
        val root = json.parseToJsonElement(text).jsonObject
        val opt = options(text)
        val arr = root["cameras"]?.jsonArray ?: return emptyList()
        return arr.mapIndexed { i, el ->
            val o = el.jsonObject
            fun str(k: String, d: String) = o[k]?.jsonPrimitive?.contentOrNull ?: d
            CameraCfg(
                name = str("name", "Camera ${i + 1}"),
                ip = o["ip"]!!.jsonPrimitive.content,
                port = o["port"]?.jsonPrimitive?.intOrNull ?: 554,
                user = str("user", DEFAULT_USER),
                password = str("password", ""),
                pathHd = str("pathHd", "onvif1"),
                pathSd = str("pathSd", "onvif2"),
                quality = str("quality", "auto"),
                split = o["split"]?.jsonPrimitive?.booleanOrNull ?: true,
                showInfo = opt.info, showReason = opt.reason, audio = opt.audio,
            )
        }.take(MAX_CAMERAS)
    }

    /** Le a configuracao salva sem lancar excecao (texto vazio ou invalido = nenhuma camera). */
    fun parseOrEmpty(text: String?): List<CameraCfg> = runCatching { parse(text ?: "") }.getOrDefault(emptyList())

    /** JSON salvo pela tela de configuracao (a camera dupla e sempre assumida). */
    fun toJson(ips: List<String>, user: String, password: String, opt: Options): String =
        toJson(ips.map { CameraFound(it, user, password) }, opt)

    /** JSON com cada camera e a sua senha (a busca automatica pode achar cameras com senhas diferentes). */
    fun toJson(found: List<CameraFound>, opt: Options): String {
        val cams = JsonArray(found.mapIndexed { i, c ->
            buildJsonObject {
                put("name", "Câmera ${i + 1}"); put("ip", c.ip); put("port", 554)
                put("user", c.user); put("password", c.password)
                put("pathHd", "onvif1"); put("pathSd", "onvif2"); put("quality", "auto"); put("split", true)
            }
        })
        return JsonObject(mapOf(
            "cameras" to cams,
            "landscape" to JsonPrimitive(true),
            "options" to buildJsonObject { put("info", opt.info); put("reason", opt.reason); put("audio", opt.audio) },
        )).toString()
    }
}
