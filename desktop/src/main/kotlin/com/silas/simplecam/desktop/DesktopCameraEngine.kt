package com.silas.simplecam.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import com.silas.simplecam.CameraCfg
import com.silas.simplecam.CameraEngine
import com.silas.simplecam.EngineUi
import com.silas.simplecam.Platform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.Frame
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

/**
 * Uma camera no PC: o FFmpeg (JavaCV) faz RTSP, decodificacao e audio. Cada quadro vira um ImageBitmap com as 2 lentes
 * empilhadas; a tela desenha a metade de cima e a de baixo. Reconecta sozinho; troca UDP<->TCP se os pacotes nao chegam.
 *
 * A linha que le a rede nunca espera a tela: o quadro FHD e copiado e entregue a outra linha, que monta a imagem.
 * Se ela ainda esta ocupada com o anterior, o quadro e pulado. Sem isso a leitura atrasava, a fila de rede do PC
 * transbordava (pacotes perdidos = quadros cinza) e o audio chegava em rajadas (sem som).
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
    @Volatile private var muted = System.getProperty("simplecam.diag.unmute") != "true"
    @Volatile private var quality = platform.pref("qual_${cfg.ip}") ?: "hd" // o PC aguenta o FHD
    @Volatile private var tcp = platform.pref("tcp_${cfg.ip}") == "1"
    private var thread: Thread? = null
    private var line: SourceDataLine? = null // so a linha de leitura mexe (abrir, escrever, fechar)

    // entrega dos quadros para a tela: 1 em montagem por vez; 3 bitmaps se revezam (a tela pode estar desenhando o anterior)
    // a linha de montagem acaba junto com a de leitura (fim do loop); no PC cada motor roda uma vez so
    private val painter = Executors.newSingleThreadExecutor { r -> Thread(r, "tela-${cfg.ip}").apply { isDaemon = true } }
    private val painting = AtomicBoolean(false)
    private var pixels = ByteArray(0)
    private val bitmaps = arrayOfNulls<Bitmap>(3)
    private var nextBitmap = 0

    private fun curCfg() = cfg.copy(quality = quality)
    private fun badge() = if (curCfg().isSd(total)) "SD" else "FHD"
    private fun setUi(label: String, rendered: Boolean = _ui.value.rendered) { _ui.value = EngineUi(label, badge(), cfg.audio, rendered) }

    override fun start() {
        if (running || painter.isShutdown) return
        running = true; restart = false
        thread = Thread(::loop, "camera-${cfg.ip}").also { it.isDaemon = true; it.start() }
    }

    override fun stop() { running = false; restart = true }

    override fun setMuted(muted: Boolean) { this.muted = muted } // a linha de leitura abre/fecha o som

    override fun cycleQuality() {
        quality = if (curCfg().isSd(total)) "hd" else "sd"
        platform.setPref("qual_${cfg.ip}", quality)
        restart = true
        setUi("trocando para ${badge()}…", rendered = false)
    }

    private fun loop() {
        var wait = 3000L
        var transportFails = 0
        try {
            while (running) {
                restart = false
                var gotFrame = false
                try {
                    val c = curCfg()
                    val g = FFmpegFrameGrabber(c.url(total))
                    val skip = (System.getProperty("simplecam.ff.skip") ?: "").split(',')
                    fun opt(k: String, v: String) { if (k !in skip) g.setOption(k, System.getProperty("simplecam.ff.$k") ?: v) }
                    opt("rtsp_transport", if (tcp) "tcp" else "udp")
                    opt("fflags", "nobuffer+discardcorrupt")
                    opt("flags", "low_delay")
                    opt("timeout", "5000000")
                    opt("probesize", "32768")
                    opt("analyzeduration", "0")
                    opt("buffer_size", "16777216")
                    opt("reorder_queue_size", "64")
                    opt("max_delay", "200000")
                    g.pixelFormat = avutil.AV_PIX_FMT_BGRA // igual ao bitmap da tela: so uma copia por quadro
                    if (cfg.audio) { g.audioChannels = 1; g.sampleRate = 16000; g.sampleFormat = avutil.AV_SAMPLE_FMT_S16 }
                    setUi("${cfg.name}\nconectando…", rendered = false)
                    g.start()
                    var needKey = true
                    val st = Stats()
                    try {
                        while (running && !restart) {
                            val t1 = System.nanoTime()
                            val f = g.grab() ?: break
                            val t2 = System.nanoTime()
                            if (f.image != null) {
                                val shown = video(f, needKey)
                                needKey = shown == null
                                if (shown == true && !gotFrame) { gotFrame = true; wait = 3000L; transportFails = 0; setUi("", rendered = true) }
                                if (DIAG) st.video(t2 - t1, System.nanoTime() - t2, shown != null)
                            } else if (f.samples != null) {
                                if (DIAG) st.audio++
                                audio(f)
                            }
                            if (DIAG) st.maybeLog()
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
                closeAudio()
                if (!running) break
                if (!restart) {
                    var left = wait
                    while (left > 0 && running && !restart) { Thread.sleep(200); left -= 200 }
                    wait = minOf(wait + 3000, 15000)
                }
            }
        } finally { closeAudio(); painter.shutdown() }
    }

    /**
     * Um quadro de video. Retorna null = descartado, aguardando quadro-chave; true = foi para a tela;
     * false = valido, mas pulado (a tela ainda monta o anterior).
     */
    private fun video(f: Frame, needKey: Boolean): Boolean? {
        // sem o quadro-chave de referencia o decodificador mostra cinza com so o que se mexeu: espera o proximo
        if (needKey && !f.keyFrame) return null
        val buf = f.image[0] as? ByteBuffer ?: return null
        val w = f.imageWidth; val h = f.imageHeight; val stride = f.imageStride
        // perda de pacote: o decoder perde a referencia e mostra cinza so com o que se mexeu.
        // Descarta, segura a ultima imagem boa e espera o proximo quadro-chave.
        val gray = grayPercent(buf, w, h, stride)
        if (gray > 85) {
            if (!needKey) log("[${cfg.ip}] quadro cinza descartado ($gray% cinza); aguardando quadro-chave")
            return null
        }
        if (!painting.compareAndSet(false, true)) return false
        val size = stride * h
        if (pixels.size != size) pixels = ByteArray(size)
        buf.position(0); buf.get(pixels, 0, size); buf.position(0)
        painter.execute {
            try {
                val info = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
                val bmp = bitmaps[nextBitmap] ?: Bitmap().also { bitmaps[nextBitmap] = it }
                nextBitmap = (nextBitmap + 1) % bitmaps.size
                bmp.installPixels(info, pixels, stride)
                bmp.notifyPixelsChanged()
                frame.value = bmp.asComposeImageBitmap()
            } catch (e: Throwable) {
                log("[${cfg.ip}] erro ao montar a imagem: ${e.message}")
            } finally { painting.set(false) }
        }
        return true
    }

    private fun audio(f: Frame) {
        if (!cfg.audio || muted) { closeAudio(); return }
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

    /** % de pontos cinza-medio (~128): quadro decodificado sem referencia fica quase todo assim. Amostra ~2000 pontos. */
    private fun grayPercent(buf: ByteBuffer, w: Int, h: Int, stride: Int): Int {
        if (w <= 0 || h <= 0 || buf.capacity() < stride * (h - 1) + w * 4) return 0
        val stepX = maxOf(1, w / 48); val stepY = maxOf(1, h / 40)
        var n = 0; var near = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val i = y * stride + x * 4
                val b = buf.get(i).toInt() and 0xff; val g = buf.get(i + 1).toInt() and 0xff; val r = buf.get(i + 2).toInt() and 0xff
                n++
                if (Math.abs(b - 128) < 14 && Math.abs(g - 128) < 14 && Math.abs(r - 128) < 14) near++
                x += stepX
            }
            y += stepY
        }
        return if (n > 0) near * 100 / n else 0
    }

    /** Diagnostico (-Dsimplecam.diag=true): a cada 5 s, quadros lidos/mostrados, tempos e audio no log. */
    private inner class Stats {
        var read = 0; var shown = 0; var grabNs = 0L; var workNs = 0L; var audio = 0
        var since = System.currentTimeMillis()
        fun video(grab: Long, work: Long, ok: Boolean) { read++; if (ok) shown++; grabNs += grab; workNs += work }
        fun maybeLog() {
            if (System.currentTimeMillis() - since < 5000) return
            log("[${cfg.ip}] diag: 5s: $read quadros lidos, $shown validos, leitura ${grabNs / maxOf(1, read) / 1_000_000} ms, " +
                "copia ${workNs / maxOf(1, read) / 1_000_000} ms por quadro; $audio pacotes de audio (som ${if (line != null) "tocando" else "desligado"})")
            read = 0; shown = 0; grabNs = 0; workNs = 0; audio = 0; since = System.currentTimeMillis()
        }
    }

    private fun log(msg: String) {
        runCatching {
            val f = java.io.File(System.getProperty("user.home"), ".simplecam/log.txt")
            if (f.exists() && f.length() > 512 * 1024) f.delete()
            f.appendText(java.time.LocalTime.now().withNano(0).toString() + " " + msg + "\n")
        }
    }

    private companion object { val DIAG = System.getProperty("simplecam.diag") == "true" }
}
