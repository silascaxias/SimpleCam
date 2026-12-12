package com.silas.simplecam.desktop

import com.silas.simplecam.Auth
import com.silas.simplecam.AuthResult
import com.silas.simplecam.Config
import com.silas.simplecam.Platform
import com.silas.simplecam.RtspAuth
import com.silas.simplecam.Scanner
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.util.Properties

/** O que o codigo compartilhado precisa do PC: arquivos em ~/.simplecam, rede e informacoes do sistema. */
class DesktopPlatform(private val onExit: () -> Unit) : Platform {
    private val dir = File(System.getProperty("user.home"), ".simplecam").apply { mkdirs() }
    private val cfgFile = File(dir, "cameras.json")
    private val prefsFile = File(dir, "prefs.properties")
    private val props = Properties().apply { if (prefsFile.exists()) prefsFile.inputStream().use { load(it) } }

    override val name = "PC"
    override val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    override val defaultPassword: String get() = System.getProperty("simplecam.password") ?: ""
    override val version: String get() = "v${System.getProperty("simplecam.version") ?: "?"} (build ${System.getProperty("simplecam.build") ?: "local"})"

    override fun loadConfig(): String? = if (cfgFile.exists()) cfgFile.readText() else null
    override fun saveConfig(json: String) { cfgFile.writeText(json) }

    @Synchronized override fun pref(key: String): String? = props.getProperty(key)
    @Synchronized override fun setPref(key: String, value: String) {
        props.setProperty(key, value)
        prefsFile.outputStream().use { props.store(it, "SimpleCam") }
    }

    override fun scan(onFound: (String) -> Unit, onProgress: (Int) -> Unit, cancelled: () -> Boolean) =
        Scanner.scan(onFound = onFound, onProgress = onProgress, cancelled = cancelled)

    override fun networks(): List<String> = runCatching { Scanner.networks() }.getOrDefault(emptyList())

    override fun auth(ip: String, password: String): AuthResult =
        when (val r = RtspAuth.check(ip, 554, Config.DEFAULT_USER, password, "onvif2")) {
            is RtspAuth.Result.Ok -> AuthResult(Auth.OK)
            is RtspAuth.Result.BadCredentials -> AuthResult(Auth.BAD_PASSWORD)
            is RtspAuth.Result.Error -> AuthResult(Auth.ERROR, r.msg)
        }

    override fun diagnostics(): String {
        val sb = StringBuilder()
        sb.append("SimpleCam $version\n")
        sb.append("${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")})\n")
        sb.append("Java ${System.getProperty("java.version")} · ${Runtime.getRuntime().availableProcessors()} núcleos\n")
        runCatching {
            val d = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.displayMode
            sb.append("Tela: ${d.width}x${d.height}\n")
        }
        runCatching {
            val v = org.bytedeco.ffmpeg.global.avcodec.avcodec_version()
            sb.append("FFmpeg libavcodec ${v shr 16}.${(v shr 8) and 0xff}.${v and 0xff}\n")
            val hevc = org.bytedeco.ffmpeg.global.avcodec.avcodec_find_decoder(org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_HEVC)
            sb.append("Decodificador HEVC: ${if (hevc != null) "sim (software)" else "NAO"}\n")
        }
        sb.append("\nCâmera dupla HD = 1920x2160 (HEVC), SD = 640x720. No PC o vídeo é decodificado por software (FFmpeg).\n")
        sb.append("Arquivos: ${dir.absolutePath}\n")
        return sb.toString()
    }

    override fun exit() { onExit() }
}
