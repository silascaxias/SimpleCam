package com.silas.simplecam.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.silas.simplecam.CameraCfg
import com.silas.simplecam.CameraEngine
import com.silas.simplecam.EngineUi
import com.silas.simplecam.Platform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.Frame
import org.bytedeco.javacv.Java2DFrameConverter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

/**
 * Uma camera no PC: o FFmpeg (JavaCV) faz RTSP, decodificacao e audio. Cada quadro vira um ImageBitmap com as 2 lentes
 * empilhadas; a tela desenha a metade de cima e a de baixo. Reconecta sozinho; troca UDP<->TCP se os pacotes nao chegam.
 */
class DesktopCameraEngine(
    private val cfg: CameraCfg,
    private val total: Int,
    private val platform: Platform,
) : CameraEngine {
    private val _ui = MutableStateFlow(EngineUi())
    override val ui: StateFlow<EngineUi> = _ui
    val frame = MutableStateFlow<ImageBitmap?>(null)

    @Volatile private var running = false
    @Volatile private var restart = false
    @Volatile private var muted = true
    @Volatile private var quality = platform.pref("qual_${cfg.ip}") ?: "hd" // o PC aguenta o HD (o camcanto usava HD)
    @Volatile private var tcp = platform.pref("tcp_${cfg.ip}") == "1"
    private var thread: Thread? = null
    private var line: SourceDataLine? = null

    private fun curCfg() = cfg.copy(quality = quality)
    private fun badge() = if (curCfg().isSd(total)) "SD" else "FHD"
    private fun setUi(label: String, rendered: Boolean = _ui.value.rendered) { _ui.value = EngineUi(label, badge(), cfg.audio, rendered) }

    override fun start() {
        if (running) return
        running = true; restart = false
        thread = Thread(::loop, "camera-${cfg.ip}").also { it.isDaemon = true; it.start() }
    }

    override fun stop() { running = false; restart = true; closeAudio() }

    override fun setMuted(muted: Boolean) { this.muted = muted; if (muted) closeAudio() }

    override fun cycleQuality() {
        quality = if (curCfg().isSd(total)) "hd" else "sd"
        platform.setPref("qual_${cfg.ip}", quality)
        restart = true
        setUi("trocando para ${badge()}…", rendered = false)
    }

    private fun loop() {
        var wait = 3000L
        var transportFails = 0
        while (running) {
            restart = false
            var gotFrame = false
            try {
                val c = curCfg()
                val g = FFmpegFrameGrabber(c.url(total))
                g.setOption("rtsp_transport", if (tcp) "tcp" else "udp")
                g.setOption("fflags", "nobuffer+discardcorrupt")
                g.setOption("flags", "low_delay")
                g.setOption("timeout", "5000000")
                g.setOption("probesize", "32768")
                g.setOption("analyzeduration", "0")
                g.setOption("buffer_size", "16777216")
                g.setOption("reorder_queue_size", "64")
                g.setOption("max_delay", "200000")
                g.pixelFormat = avutil.AV_PIX_FMT_BGR24
                if (cfg.audio) { g.audioChannels = 1; g.sampleRate = 16000; g.sampleFormat = avutil.AV_SAMPLE_FMT_S16 }
                setUi("${cfg.name}\nconectando…", rendered = false)
                g.start()
                val conv = Java2DFrameConverter()
                var needKey = true
                var lastKey = 0L; var frozenSince = 0L
                try {
                    while (running && !restart) {
                        val f = g.grab() ?: break
                        if (f.image != null) {
                            if (f.keyFrame) {
                                val now = System.currentTimeMillis()
                                if (DIAG && lastKey > 0) log("[${cfg.ip}] diag: quadro-chave apos ${now - lastKey} ms")
                                lastKey = now
                            }
                            // sem o quadro-chave de referencia o decodificador mostra cinza com so o que se mexeu: espera o 1o
                            if (needKey) { if (!f.keyFrame) continue; needKey = false }
                            val img = conv.convert(f) ?: continue
                            // perda de pacote: o decoder perde a referencia e mostra cinza so com o que se mexeu.
                            // Descarta, segura a ultima imagem boa e espera o proximo quadro-chave.
                            val gray = grayPercent(img)
                            if (gray > 85) {
                                if (!needKey) log("[${cfg.ip}] quadro cinza descartado ($gray% cinza, chave=${f.keyFrame}); aguardando quadro-chave")
                                if (DIAG) saveDiag(img, gray)
                                if (frozenSince == 0L) frozenSince = System.currentTimeMillis()
                                needKey = true
                                continue
                            }
                            if (frozenSince > 0) {
                                if (DIAG) log("[${cfg.ip}] diag: imagem parada por ${System.currentTimeMillis() - frozenSince} ms")
                                frozenSince = 0L
                            }
                            frame.value = img.toComposeImageBitmap()
                            if (!gotFrame) { gotFrame = true; wait = 3000L; transportFails = 0; setUi("", rendered = true) }
                        } else if (f.samples != null && cfg.audio && !muted) playAudio(f)
                    }
                } finally { runCatching { g.stop() }; runCatching { g.release() } }
            } catch (e: Throwable) {
                val msg = cfg.mask(e.message ?: e.javaClass.simpleName).lineSequence().firstOrNull().orEmpty()
                if (!gotFrame && ++transportFails >= 2) { // os pacotes nao chegam: tenta o outro transporte
                    transportFails = 0; tcp = !tcp
                    platform.setPref("tcp_${cfg.ip}", if (tcp) "1" else "0")
                }
                log("[${cfg.ip}] reconectando: $msg")
                setUi(if (cfg.showReason) "reconectando…\n$msg" else "reconectando…")
            }
            if (!running) break
            if (!restart) {
                var left = wait
                while (left > 0 && running && !restart) { Thread.sleep(200); left -= 200 }
                wait = minOf(wait + 3000, 15000)
            }
        }
    }

    /** Diagnostico (-Dsimplecam.diag=true): guarda os quadros descartados em ~/.simplecam/gray/. */
    private fun saveDiag(img: java.awt.image.BufferedImage, gray: Int) {
        runCatching {
            val dir = java.io.File(System.getProperty("user.home"), ".simplecam/gray").also { it.mkdirs() }
            val small = java.awt.image.BufferedImage(img.width / 3, img.height / 3, java.awt.image.BufferedImage.TYPE_3BYTE_BGR)
            small.createGraphics().apply { drawImage(img, 0, 0, small.width, small.height, null); dispose() }
            val name = java.time.LocalTime.now().toString().replace(":", "").replace(".", "_")
            javax.imageio.ImageIO.write(small, "jpg", java.io.File(dir, "${name}_$gray.jpg"))
        }
    }

    /** % de pontos cinza-medio (~128): quadro decodificado sem referencia fica quase todo assim. Amostra ~2000 pontos. */
    private fun grayPercent(img: java.awt.image.BufferedImage): Int {
        val w = img.width; val h = img.height
        val data = (img.raster.dataBuffer as? java.awt.image.DataBufferByte)?.data ?: return 0
        if (data.size < w * h * 3) return 0
        val stepX = maxOf(1, w / 48); val stepY = maxOf(1, h / 40)
        var n = 0; var near = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val i = (y * w + x) * 3
                val b = data[i].toInt() and 0xff; val g = data[i + 1].toInt() and 0xff; val r = data[i + 2].toInt() and 0xff
                n++
                if (Math.abs(b - 128) < 14 && Math.abs(g - 128) < 14 && Math.abs(r - 128) < 14) near++
                x += stepX
            }
            y += stepY
        }
        return if (n > 0) near * 100 / n else 0
    }

    private companion object { val DIAG = System.getProperty("simplecam.diag") == "true" }

    private fun log(msg: String) {
        runCatching {
            val f = java.io.File(System.getProperty("user.home"), ".simplecam/log.txt")
            if (f.exists() && f.length() > 512 * 1024) f.delete()
            f.appendText(java.time.LocalTime.now().withNano(0).toString() + " " + msg + "\n")
        }
    }

    private fun playAudio(f: Frame) {
        val sb = f.samples?.firstOrNull() as? ShortBuffer ?: return
        val l = line ?: run {
            val fmt = AudioFormat(16000f, 16, 1, true, false)
            AudioSystem.getSourceDataLine(fmt).also { it.open(fmt, 16000); it.start(); line = it }
        }
        sb.rewind()
        val bytes = ByteArray(sb.remaining() * 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(sb)
        if (l.available() >= bytes.size) l.write(bytes, 0, bytes.size) // buffer cheio: descarta para nao acumular atraso
    }

    private fun closeAudio() {
        val l = line; line = null
        if (l != null) runCatching { l.stop(); l.close() }
    }
}
