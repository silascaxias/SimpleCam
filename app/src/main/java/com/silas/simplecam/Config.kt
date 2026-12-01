package com.silas.simplecam

import org.json.JSONObject
import java.net.URLEncoder

data class CameraCfg(
    val name: String,
    val ip: String,
    val port: Int,
    val user: String,
    val password: String,
    val pathHd: String,
    val pathSd: String,
    val quality: String, // "auto" | "hd" | "sd"
    val split: Boolean = false, // camera de duas lentes: 2 videos empilhados no mesmo quadro
    val tcp: Boolean = false, // opcao: midia por TCP em vez de UDP
    val soft: Boolean = false, // decodificador por software (so cabe no SD): plano B quando o de hardware nao entrega imagem
    val showInfo: Boolean = false, // opcao: mostra a qualidade em uso (HD/SD) num canto
    val showReason: Boolean = true, // opcao: mostra o motivo tecnico da falha na tela
    val audio: Boolean = false, // opcao: som ligado (icone de volume na tela e audio da camera); desligado = so video
) {
    fun isSd(total: Int) = when (quality.lowercase()) { "sd" -> true; "hd" -> false; else -> total > 1 }

    /** auto: HD com 1 camera, SD quando ha 2 ou mais. */
    fun url(total: Int): String {
        val useSd = isSd(total)
        val path = (if (useSd) pathSd else pathHd).trimStart('/')
        return "rtsp://${enc(user)}:${enc(password)}@$ip:$port/$path"
    }

    /** URL sem credenciais (usada no RTSP com autenticacao no cabecalho). */
    fun plainUrl(total: Int): String {
        val useSd = when (quality.lowercase()) { "sd" -> true; "hd" -> false; else -> total > 1 }
        return "rtsp://$ip:$port/" + (if (useSd) pathSd else pathHd).trimStart('/')
    }

    fun mask(s: String): String =
        if (password.isEmpty()) s else s.replace(password, "***").replace(enc(password), "***")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20").replace("*", "%2A")
}

object Config {
    /** "Modo paisagem" salvo na configuracao. Sem valor salvo: vertical se houver camera de 2 lentes, senao horizontal. */
    fun landscape(json: String): Boolean = try {
        val o = JSONObject(json)
        if (o.has("landscape")) o.getBoolean("landscape") else true
    } catch (e: Exception) { true }

    const val DEFAULT_USER = "admin"
    val DEFAULT_PASSWORD: String = BuildConfig.DEFAULT_PASSWORD // vem do local.properties (camera.password), fora do git
    fun parse(json: String): List<CameraCfg> {
        val root = JSONObject(json)
        val opt = root.optJSONObject("options")
        val arr = root.getJSONArray("cameras")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            CameraCfg(
                name = o.optString("name", "Camera ${i + 1}"),
                ip = o.getString("ip"),
                port = o.optInt("port", 554),
                user = o.optString("user", "admin"),
                password = o.optString("password", ""),
                pathHd = o.optString("pathHd", "onvif1"),
                pathSd = o.optString("pathSd", "onvif2"),
                quality = o.optString("quality", "auto"),
                split = o.optBoolean("split", true),
                showInfo = opt?.optBoolean("info", false) ?: false,
                showReason = opt?.optBoolean("reason", true) ?: true,
                audio = opt?.optBoolean("audio", false) ?: false,
            )
        }.take(4)
    }
}
