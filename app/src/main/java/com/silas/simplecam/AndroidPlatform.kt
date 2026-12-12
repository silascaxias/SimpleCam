package com.silas.simplecam

import android.app.Activity
import android.content.Context
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.File

/** O que o codigo compartilhado precisa do Android. */
class AndroidPlatform(private val activity: Activity) : Platform {
    private val prefs = activity.getSharedPreferences("simplecam", Context.MODE_PRIVATE)
    fun sharedPrefs() = prefs

    override val name = "Android"
    override val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    override val defaultPassword: String get() = BuildConfig.DEFAULT_PASSWORD
    override val version: String get() = "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.BUILD_NUMBER})"

    /** cameras.json externo (adb) tem prioridade; senao o salvo pela tela de configuracao. */
    override fun loadConfig(): String? {
        val ext = File(activity.getExternalFilesDir(null), "cameras.json")
        if (ext.exists()) return ext.readText()
        val int = File(activity.filesDir, "cameras.json")
        return if (int.exists()) int.readText() else null
    }

    override fun saveConfig(json: String) {
        File(activity.filesDir, "cameras.json").writeText(json)
        File(activity.getExternalFilesDir(null), "cameras.json").delete()
        // ao salvar de novo, esquece a queda automatica para SD/software (tenta tudo outra vez)
        prefs.edit().apply { prefs.all.keys.filter { it.startsWith("soft_") || it.startsWith("forceSd_") }.forEach { remove(it) } }.apply()
    }

    // versoes antigas guardavam alguns valores como Int/Boolean: le qualquer tipo (getString lancaria ClassCastException)
    override fun pref(key: String): String? = prefs.all[key]?.toString()
    override fun setPref(key: String, value: String) { prefs.edit().putString(key, value).apply() }

    override fun scan(onFound: (String) -> Unit, onProgress: (Int) -> Unit, cancelled: () -> Boolean) =
        Scanner.scan(onFound = onFound, onProgress = onProgress, cancelled = cancelled)

    override fun networks(): List<String> = runCatching { Scanner.networks() }.getOrDefault(emptyList())

    override fun auth(ip: String, password: String): AuthResult =
        when (val r = RtspAuth.check(ip, 554, Config.DEFAULT_USER, password, "onvif2")) {
            is RtspAuth.Result.Ok -> AuthResult(Auth.OK)
            is RtspAuth.Result.BadCredentials -> AuthResult(Auth.BAD_PASSWORD)
            is RtspAuth.Result.Error -> AuthResult(Auth.ERROR, r.msg)
        }

    override fun exit() { activity.finishAffinity() }

    override fun diagnostics(): String {
        val sb = StringBuilder()
        sb.append("SimpleCam $version\n")
        sb.append("${Build.MANUFACTURER} ${Build.MODEL}\nAndroid ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
        sb.append("CPU: ${Build.SUPPORTED_ABIS.joinToString()}\n")
        val dm = activity.resources.displayMetrics
        sb.append("Tela: ${dm.widthPixels}x${dm.heightPixels}\n\n")
        sb.append("Camera dupla HD = 1920x2160 (HEVC), 2 decoders\nCamera dupla SD = 640x720\n")
        for ((mime, label) in listOf(MediaFormat.MIMETYPE_VIDEO_HEVC to "H.265 (HEVC)", MediaFormat.MIMETYPE_VIDEO_AVC to "H.264")) {
            sb.append("\n== $label ==\n")
            val infos = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { !it.isEncoder && mime in it.supportedTypes }
            if (infos.isEmpty()) { sb.append("NENHUM decodificador\n"); continue }
            for (i in infos) {
                val caps = i.getCapabilitiesForType(mime)
                val v = caps.videoCapabilities
                val hw = if (Build.VERSION.SDK_INT >= 29) (if (i.isHardwareAccelerated) "hardware" else "software") else "?"
                sb.append("${i.name}\n  $hw, instancias: ${caps.maxSupportedInstances}\n")
                sb.append("  largura ${v.supportedWidths}  altura ${v.supportedHeights}\n")
                val hd = runCatching { v.isSizeSupported(1920, 2160) }.getOrDefault(false)
                val hd20 = runCatching { v.areSizeAndRateSupported(1920, 2160, 20.0) }.getOrDefault(false)
                val sd = runCatching { v.isSizeSupported(640, 720) }.getOrDefault(false)
                sb.append("  1920x2160: ${if (hd) "sim" else "NAO"} (20 fps: ${if (hd20) "sim" else "NAO"}), 640x720: ${if (sd) "sim" else "NAO"}\n")
            }
        }
        return sb.toString()
    }
}
