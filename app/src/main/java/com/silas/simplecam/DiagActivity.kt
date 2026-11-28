package com.silas.simplecam

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Diagnostico do aparelho: lista os decodificadores H.264/H.265 e diz se o stream HD da camera dupla
 * (1920x2160) cabe neles. Serve para entender por que um TV box nao mostra imagem.
 */
class DiagActivity : Activity() {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(28), dp(16), dp(28), dp(16)) }
        col.addView(TextView(this).apply { text = "Diagnóstico do aparelho"; textSize = 26f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD })
        val body = TextView(this).apply {
            text = report(); textSize = 14f; setTextColor(0xFFD5DAE5.toInt()); typeface = Typeface.MONOSPACE
            setPadding(0, dp(12), 0, dp(12))
        }
        col.addView(body)
        val back = TextView(this).apply {
            text = "Voltar"; textSize = 20f; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE); minHeight = dp(64); isFocusable = true; isClickable = true
            background = GradientDrawable().apply { setColor(0xFF3B82F6.toInt()); cornerRadius = dp(14).toFloat() }
            setOnClickListener { close() }
        }
        col.addView(back, LinearLayout.LayoutParams(-1, -2))
        setContentView(ScrollView(this).apply { setBackgroundColor(0xFF0E1116.toInt()); isFillViewport = true; addView(col) })
        back.requestFocus()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = close()

    private fun close() { startActivity(Intent(this, SetupActivity::class.java)); finish() }

    private fun report(): String {
        val sb = StringBuilder()
        sb.append("${Build.MANUFACTURER} ${Build.MODEL}\nAndroid ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
        sb.append("CPU: ${Build.SUPPORTED_ABIS.joinToString()}\n")
        val dm = resources.displayMetrics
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
                val hd30 = runCatching { v.areSizeAndRateSupported(1920, 2160, 20.0) }.getOrDefault(false)
                val sd = runCatching { v.isSizeSupported(640, 720) }.getOrDefault(false)
                sb.append("  1920x2160: ${if (hd) "sim" else "NAO"} (20 fps: ${if (hd30) "sim" else "NAO"}), 640x720: ${if (sd) "sim" else "NAO"}\n")
            }
        }
        return sb.toString()
    }
}
