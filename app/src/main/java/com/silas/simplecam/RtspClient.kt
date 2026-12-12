package com.silas.simplecam

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** Um quadro (access unit) pronto para o decoder. */
private class Au(val data: ByteArray, val ptsUs: Long, val key: Boolean, val params: ByteArray?)

class RtspException(val kind: Kind, msg: String) : Exception(msg) {
    enum class Kind { AUTH, UNSUPPORTED, NETWORK }
}

/**
 * Cliente RTSP minimo (controle TCP, midia UDP) + decodificacao H.264/H.265 por MediaCodec direto na Surface.
 * Ignora a fmtp do SDP (a camera anuncia H265 sem sprop-vps) e usa os parametros em banda do proprio stream.
 */
class RtspClient(
    private val cfg: CameraCfg,
    private val total: Int,
    private val surfaces: List<Surface>,
    private val onFirstFrame: () -> Unit,
    private val onFrame: () -> Unit,
    private val onError: (Throwable) -> Unit,
    private val onStats: (String) -> Unit = {},
    private val audio: AudioPlayer? = null,
) {
    private companion object { const val MAX_QUEUE = 40 } // ~2 s de quadros a 20 fps

    // estatisticas da janela atual (mostradas no indicador de qualidade)
    private var statRecv = 0
    private var statLost = 0
    private var statDropped = 0

    @Volatile private var running = false
    private var control: Socket? = null
    private var rtp: DatagramSocket? = null
    private var audioRtp: DatagramSocket? = null
    private var audioInfo: SdpAudio? = null
    private var lastCh = 0 // canal do ultimo pacote lido no TCP intercalado (0 = video, 2 = audio)
    private var thread: Thread? = null

    fun start() {
        running = true
        thread = Thread({
            try { run() } catch (e: Throwable) { if (running) onError(e) } finally { teardown(); cleanup() }
        }, "rtsp-${cfg.name}").also { it.start() }
    }

    /** Pede para parar: o loop sai e envia TEARDOWN (a camera limita sessoes); fecha os sockets a forca depois. */
    fun stop() {
        running = false
        Thread { Thread.sleep(1500); cleanup() }.start()
    }

    private fun teardown() {
        val s = control ?: return
        val sess = session ?: return
        runCatching {
            val auth = challenge?.let { "Authorization: ${RtspAuth.authorization(it, cfg.user, cfg.password, "TEARDOWN", base, ++ncount)}" + CRLF } ?: ""
            s.getOutputStream().write(("TEARDOWN $base RTSP/1.0" + CRLF + "CSeq: ${++cseq}" + CRLF + "Session: $sess" + CRLF + auth + CRLF).toByteArray())
            s.getOutputStream().flush()
        }
    }
    private var base = ""
    private val CRLF = "\r\n"


    private fun cleanup() {
        runCatching { control?.close() }; runCatching { rtp?.close() }; runCatching { audioRtp?.close() }
    }

    // ---------------- RTSP control ----------------
    private class Resp(val code: Int, val headers: Map<String, String>, val body: String, val status: String = "")

    private val T = "SimpleCam"
    private var nfl = 0
    private var cseq = 0
    private var challenge: String? = null
    private var ncount = 0
    private var session: String? = null

    private fun readLine(i: InputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = i.read(); if (c < 0) return if (b.size() == 0) null else b.toString()
            if (c == '\n'.code) return b.toString().trimEnd('\r')
            b.write(c)
        }
    }

    /** Linha de status da resposta. Em TCP intercalado a camera pode mandar quadros '$' RTP antes dela: descarta. */
    private fun readStatus(i: InputStream): String? {
        while (true) {
            val c = i.read()
            if (c < 0) return null
            if (c == '\r'.code || c == '\n'.code) continue
            if (c == '$'.code) {
                i.read() // canal
                var skip = (i.read() shl 8) or i.read()
                if (skip < 0) return null
                val tmp = ByteArray(2048)
                while (skip > 0) { val r = i.read(tmp, 0, minOf(skip, tmp.size)); if (r < 0) return null; skip -= r }
                continue
            }
            return c.toChar() + (readLine(i) ?: "")
        }
    }

    private fun send(method: String, uri: String, vararg extra: String): Resp {
        val s = control ?: throw RtspException(RtspException.Kind.NETWORK, "sem conexao")
        var retried = false
        while (true) {
            val sb = StringBuilder("$method $uri RTSP/1.0\r\nCSeq: ${++cseq}\r\n")
            session?.let { sb.append("Session: $it\r\n") }
            challenge?.let { sb.append("Authorization: ${RtspAuth.authorization(it, cfg.user, cfg.password, method, uri, ++ncount)}\r\n") }
            extra.forEach { sb.append(it).append("\r\n") }
            sb.append("\r\n")
            s.getOutputStream().write(sb.toString().toByteArray()); s.getOutputStream().flush()

            val i = s.getInputStream()
            val status = readStatus(i) ?: throw RtspException(RtspException.Kind.NETWORK, "conexao encerrada pela camera")
            val code = status.split(" ").getOrNull(1)?.toIntOrNull() ?: 0
            val h = HashMap<String, String>()
            while (true) {
                val l = readLine(i) ?: break; if (l.isEmpty()) break
                h[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':', "").trim()
            }
            val len = h["content-length"]?.toIntOrNull() ?: 0
            val body = if (len > 0) { val buf = ByteArray(len); var r = 0; while (r < len) { val n = i.read(buf, r, len - r); if (n < 0) break; r += n }; String(buf, 0, r) } else ""
            if (code == 401 && !retried) {
                challenge = h["www-authenticate"] ?: throw RtspException(RtspException.Kind.AUTH, "401 sem desafio")
                retried = true; continue
            }
            if (code == 401 || code == 403) throw RtspException(RtspException.Kind.AUTH, "$method: $status")
            return Resp(code, h, body, status)
        }
    }

    // ---------------- principal ----------------
    private fun run() {
        base = cfg.plainUrl(total)
        control = Socket().also {
            it.connect(InetSocketAddress(cfg.ip, cfg.port), 4000); it.soTimeout = 5000; it.tcpNoDelay = true
        }
        Log.i(T, "conectando ${cfg.ip}")
        val d = send("DESCRIBE", base, "Accept: application/sdp")
        if (d.code != 200) throw RtspException(RtspException.Kind.NETWORK,
            "DESCRIBE respondeu ${d.code}" + if (d.code == 0) " ('${d.status.take(40)}': câmera ocupada?)" else "")
        val video = Sdp.parseVideo(d.body) ?: throw RtspException(RtspException.Kind.UNSUPPORTED, "sem video no SDP")
        if (video.codec != "H264" && video.codec != "H265" && video.codec != "HEVC")
            throw RtspException(RtspException.Kind.UNSUPPORTED, "codec ${video.codec}")
        Log.i(T, "SDP codec=${video.codec} control=${video.control}")
        val trackUrl = Sdp.resolve(d.headers["content-base"] ?: base, video.control)

        val tcp = cfg.tcp // midia intercalada no proprio TCP do controle (util quando o UDP e bloqueado)
        val sock = if (tcp) null else openRtpSocket().also { rtp = it }
        val port = sock?.localPort ?: 0
        val transport = if (tcp) "RTP/AVP/TCP;unicast;interleaved=0-1" else "RTP/AVP;unicast;client_port=$port-${port + 1}"
        val setup = send("SETUP", trackUrl, "Transport: $transport")
        if (setup.code != 200) throw RtspException(RtspException.Kind.NETWORK, "SETUP ${if (tcp) "(TCP) " else ""}respondeu ${setup.code}")
        Log.i(T, "SETUP ok transport=${setup.headers["transport"]}")
        session = setup.headers["session"]?.substringBefore(';')?.trim()
        setupAudio(d.headers["content-base"] ?: base, d.body, tcp)
        val play = send("PLAY", base, "Range: npt=0.000-")
        if (play.code != 200) throw RtspException(RtspException.Kind.NETWORK, "PLAY respondeu ${play.code}")

        Log.i(T, "PLAY ok, aguardando RTP (${if (tcp) "TCP" else "UDP porta $port"})")
        startAudioThread()
        receive(sock, video.h265, base)
    }

    /** Prepara a faixa de audio (se a camera tiver). Falha aqui nunca derruba o video. */
    private fun setupAudio(contentBase: String, sdp: String, tcp: Boolean) {
        val player = audio ?: return
        val info = Sdp.parseAudio(sdp) ?: return Unit.also { Log.i(T, "camera sem audio no SDP") }
        try {
            val url = Sdp.resolve(contentBase, info.control)
            val sock = if (tcp) null else openRtpSocket()
            val transport = if (tcp) "RTP/AVP/TCP;unicast;interleaved=2-3"
            else "RTP/AVP;unicast;client_port=${sock!!.localPort}-${sock.localPort + 1}"
            val r = send("SETUP", url, "Transport: $transport")
            if (r.code != 200) { runCatching { sock?.close() }; Log.w(T, "SETUP do audio respondeu ${r.code}: sem audio"); return }
            player.configure(info.rate)
            audioRtp = sock; audioInfo = info
            Log.i(T, "audio ${if (info.alaw) "PCMA" else "PCMU"} ${info.rate} Hz (${if (tcp) "TCP" else "UDP"})")
        } catch (e: RtspException) {
            if (e.kind == RtspException.Kind.AUTH) throw e
            Log.w(T, "audio indisponivel: ${e.message}")
        } catch (e: Exception) {
            Log.w(T, "audio indisponivel: ${e.message}")
        }
    }

    /** Pacote RTP de audio (G.711): tira o cabecalho e entrega ao player (descarta se estiver mudo). */
    private fun handleAudio(buf: ByteArray, len: Int) {
        val info = audioInfo ?: return
        if (len < 13 || ((buf[0].toInt() and 0xff) shr 6) != 2) return
        var off = 12 + (buf[0].toInt() and 0x0f) * 4
        if (buf[0].toInt() and 0x10 != 0 && off + 4 <= len) off += 4 + 4 * (((buf[off + 2].toInt() and 0xff) shl 8) or (buf[off + 3].toInt() and 0xff))
        val n = len - off
        if (n > 0) audio?.push(buf, off, n, info.alaw)
    }

    private fun startAudioThread() {
        val sock = audioRtp ?: return // em TCP o audio chega junto, pelo mesmo socket
        Thread({
            val b = ByteArray(2048); val p = DatagramPacket(b, b.size)
            while (running) {
                try { sock.receive(p) } catch (_: SocketTimeoutException) { continue } catch (_: Exception) { break }
                handleAudio(b, p.length)
            }
        }, "rtsp-audio").also { it.isDaemon = true; it.start() }
    }

    /** Le um pacote do TCP intercalado ('$' canal tamanho dados). Devolve o tamanho do RTP, ou 0 se nao for video. */
    private fun readInterleaved(i: InputStream, buf: ByteArray): Int {
        val b = i.read()
        if (b < 0) throw RtspException(RtspException.Kind.NETWORK, "conexao encerrada pela camera")
        if (b != '$'.code) return 0 // texto RTSP intercalado (resposta do keep-alive): ignora
        val ch = i.read()
        val l = (i.read() shl 8) or i.read()
        if (ch < 0 || l < 0) throw RtspException(RtspException.Kind.NETWORK, "conexao encerrada pela camera")
        val n = minOf(l, buf.size)
        var got = 0
        while (got < n) { val r = i.read(buf, got, n - got); if (r < 0) throw RtspException(RtspException.Kind.NETWORK, "conexao encerrada pela camera"); got += r }
        var skip = l - n
        while (skip > 0) { val r = i.read(buf, 0, minOf(skip, buf.size)); if (r < 0) break; skip -= r }
        lastCh = ch
        return if (ch == 0 || ch == 2) n else 0
    }

    private fun openRtpSocket(): DatagramSocket {
        var port = 40000 + (System.nanoTime() % 10000).toInt() / 2 * 2
        repeat(20) {
            try { return DatagramSocket(port).also { it.receiveBufferSize = 1 shl 20; it.soTimeout = 1000 } }
            catch (_: Exception) { port += 2 }
        }
        throw RtspException(RtspException.Kind.NETWORK, "sem porta UDP livre")
    }

    private fun receive(sock: DatagramSocket?, h265: Boolean, base: String) {
        val tcpIn = if (sock == null) java.io.BufferedInputStream(control!!.getInputStream(), 1 shl 16) else null
        if (sock == null) control?.soTimeout = 1000
        val dec = Decoder(h265)
        val depack = NalDepacketizer(h265)
        val buf = ByteArray(2048); val pkt = DatagramPacket(buf, buf.size)
        var npk = 0; val pending = ArrayList<ByteArray>(); val nals = ArrayList<ByteArray>(); var curTs = -1L; var lastSeq = -1; var broken = false; var needKey = true
        var lastPacket = System.currentTimeMillis(); var lastKeepAlive = lastPacket; var lastStats = lastPacket
        try {
            while (running) {
                val now = System.currentTimeMillis()
                if (now - lastStats >= 2000) { reportStats(); lastStats = now }
                if (now - lastKeepAlive > 20_000) { // mantem a sessao viva
                    runCatching {
                        val auth = challenge?.let { "Authorization: ${RtspAuth.authorization(it, cfg.user, cfg.password, "OPTIONS", base, ++ncount)}\r\n" } ?: ""
                        control?.getOutputStream()?.write(("OPTIONS $base RTSP/1.0\r\nCSeq: ${++cseq}\r\nSession: $session\r\n$auth\r\n").toByteArray())
                    }
                    lastKeepAlive = now
                    if (tcpIn == null) drainControl()
                }
                val len = try {
                    if (tcpIn != null) readInterleaved(tcpIn, buf) else { sock!!.receive(pkt); pkt.length }
                } catch (_: SocketTimeoutException) {
                    if (System.currentTimeMillis() - lastPacket > 8000)
                        throw RtspException(RtspException.Kind.NETWORK, "sem pacotes de video por 8s")
                    continue
                }
                if (len == 0) continue
                if (tcpIn != null && lastCh == 2) { handleAudio(buf, len); continue } // audio intercalado no TCP
                if (npk++ == 0) Log.i(T, "primeiro pacote RTP len=$len")
                lastPacket = System.currentTimeMillis()
                if (len < 13 || ((buf[0].toInt() and 0xff) shr 6) != 2) continue
                val seq = ((buf[2].toInt() and 0xff) shl 8) or (buf[3].toInt() and 0xff)
                val ts = ((buf[4].toLong() and 0xff) shl 24) or ((buf[5].toLong() and 0xff) shl 16) or
                    ((buf[6].toLong() and 0xff) shl 8) or (buf[7].toLong() and 0xff)
                val marker = buf[1].toInt() and 0x80 != 0
                var off = 12 + (buf[0].toInt() and 0x0f) * 4
                if (buf[0].toInt() and 0x10 != 0 && off + 4 <= len) off += 4 + 4 * (((buf[off + 2].toInt() and 0xff) shl 8) or (buf[off + 3].toInt() and 0xff))
                var payloadLen = len - off
                if (buf[0].toInt() and 0x20 != 0) payloadLen -= buf[len - 1].toInt() and 0xff
                if (payloadLen <= 0) continue

                statRecv++
                if (lastSeq >= 0 && seq != (lastSeq + 1) and 0xffff) {
                    statLost += minOf((seq - lastSeq - 1) and 0xffff, 1000) // pacote fora de ordem nao vira "65 mil perdidos"
                    broken = true; depack.reset()
                }
                lastSeq = seq
                if (curTs >= 0 && ts != curTs) { // novo quadro: entrega o anterior
                    needKey = flush(dec, nals, curTs, broken, needKey, h265); nals.clear(); broken = false
                }
                curTs = ts
                depack.push(buf, off, payloadLen, nals)
                if (marker) {
                    needKey = flushAu(dec, nals, pending, curTs, broken, needKey, h265); nals.clear(); broken = false; curTs = -1
                }
            }
        } finally { dec.release() }
    }

    private fun reportStats() {
        val total = statRecv + statLost
        val pct = if (total > 0) statLost * 100f / total else 0f
        val msg = "perda ${"%.1f".format(pct)}% · desc $statDropped"
        Log.i(T, "stats (2s): pacotes=$statRecv perdidos=$statLost quadros descartados=$statDropped")
        statRecv = 0; statLost = 0; statDropped = 0
        onStats(msg)
    }

    private fun drainControl() {
        val i = control?.getInputStream() ?: return
        runCatching { control?.soTimeout = 50; while (i.available() > 0) i.read() }
        runCatching { control?.soTimeout = 5000 }
    }

    /** VPS/SPS/PPS (e SEI) chegam com marker proprio: guarda e junta ao proximo quadro de video. */
    private fun flushAu(dec: Decoder, nals: List<ByteArray>, pending: MutableList<ByteArray>, ts: Long,
                        broken: Boolean, needKey: Boolean, h265: Boolean): Boolean {
        if (nals.isEmpty()) return needKey
        if (nals.all { val t = Nal.type(it, h265); Nal.isParam(t, h265) || (h265 && (t == 39 || t == 40)) || (!h265 && t == 6) }) {
            if (broken) pending.clear() else pending.addAll(nals)
            return needKey
        }
        val all = pending + nals
        pending.clear()
        return flush(dec, all, ts, broken, needKey, h265)
    }

    /** Entrega um quadro; devolve o novo estado de "aguardando keyframe". */
    private fun flush(dec: Decoder, nals: List<ByteArray>, ts: Long, broken: Boolean, needKey0: Boolean, h265: Boolean): Boolean {
        if (nals.isEmpty()) return needKey0
        val needKey = needKey0 || dec.takeResync() // o decoder pode ter perdido quadros: tambem exige keyframe
        if (nfl++ < 5) Log.i(T, "AU nals=${nals.map { Nal.type(it, h265) }} broken=$broken needKey=$needKey")
        val key = nals.any { Nal.isKey(Nal.type(it, h265), h265) }
        if (broken) { statDropped++; return true } // perda de pacote: descarta e espera o proximo keyframe
        if (needKey && !key) { statDropped++; return true }
        val params = nals.filter { Nal.isParam(Nal.type(it, h265), h265) }
        val ok = dec.offer(Nal.annexB(nals), ts * 1_000_000L / 90_000L, key, if (params.isEmpty()) null else Nal.annexB(params))
        if (!ok) statDropped++
        return !ok
    }

    // ---------------- decodificador ----------------
    /**
     * A thread de rede so enfileira os quadros; uma thread propria alimenta o MediaCodec e esvazia a saida.
     * Antes o decoder rodava na thread de rede: se ele demorava mais de 20 ms para liberar um buffer de entrada, o quadro
     * era descartado e tudo era ignorado ate o proximo keyframe (a imagem andava de ~3 em 3 s), e o socket UDP enchia.
     */
    private inner class Decoder(private val h265: Boolean) {
        private val codecs = ArrayList<MediaCodec>()
        private val queue = java.util.concurrent.LinkedBlockingQueue<Au>(MAX_QUEUE)
        private val info = MediaCodec.BufferInfo()
        private var first = true
        private val resync = java.util.concurrent.atomic.AtomicBoolean(false)
        // um quadro nao entrou no decoder (sem buffer livre / fila estourada): os quadros seguintes ja na fila dependem
        // dele e saem verdes/borrados ate o proximo keyframe. Entao descarta tudo ate o proximo keyframe.
        @Volatile private var skipUntilKey = false
        @Volatile private var alive = true
        private val pump = Thread({ pumpLoop() }, "dec-${cfg.name}").also { it.start() }

        /** Enfileira o quadro. Falso se a fila estourou (decoder nao acompanha): limpa a fila e pede novo keyframe. */
        fun offer(au: ByteArray, ptsUs: Long, key: Boolean, params: ByteArray?): Boolean {
            if (queue.offer(Au(au, ptsUs, key, params))) return true
            queue.clear(); resync.set(true); skipUntilKey = true
            return false
        }

        /** True (uma vez) se o decoder descartou quadros e a rede deve esperar o proximo keyframe. */
        fun takeResync(): Boolean = resync.getAndSet(false)

        private fun pumpLoop() {
            try {
                while (alive) {
                    val au = queue.poll(30, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (au != null) feed(au)
                    for (c in codecs) drain(c)
                }
            } catch (e: Throwable) {
                if (alive && running) onError(e)
            }
        }

        private fun feed(a: Au) {
            if (codecs.isEmpty()) {
                if (!a.key || a.params == null) { resync.set(true); return } // espera um keyframe com VPS/SPS/PPS
                val mime = if (h265) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
                val f = MediaFormat.createVideoFormat(mime, 1920, 1080)
                f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 shl 20)
                // decoders antigos (ex.: Rockchip) exigem VPS/SPS/PPS no csd-0 ao criar; so em banda dava "PPS id out of range"
                f.setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(a.params))
                if (android.os.Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                Log.i(T, "criando decoder $mime")
                try {
                    // um decoder por surface (camera de duas lentes: cada metade tem a sua)
                    for (s in surfaces) codecs += newDecoder(mime).also { it.configure(f, s, null, 0); it.start() }
                } catch (e: Exception) {
                    releaseCodecs()
                    throw RtspException(RtspException.Kind.UNSUPPORTED, "decoder $mime indisponivel: ${e.message}")
                }
            }
            if (skipUntilKey) { if (!a.key) return; skipUntilKey = false }
            for (c in codecs) if (!feedOne(c, a)) { resync.set(true); skipUntilKey = true }
        }

        /** Decoder de hardware (padrao) ou, se cfg.soft, o de software do Android (limite 1280x720). */
        private fun newDecoder(mime: String): MediaCodec {
            if (cfg.soft) {
                val name = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
                    !it.isEncoder && mime in it.supportedTypes && (it.name.startsWith("OMX.google.") || it.name.startsWith("c2.android."))
                }?.name
                if (name != null) { Log.i(T, "decoder por software: $name"); return MediaCodec.createByCodecName(name) }
            }
            return MediaCodec.createDecoderByType(mime)
        }

        private fun feedOne(c: MediaCodec, a: Au): Boolean {
            // espera ate ~100 ms por um buffer de entrada, esvaziando a saida enquanto isso (ela pode estar segurando os buffers)
            var idx = -1
            var tries = 0
            while (idx < 0 && alive && tries++ < 10) {
                idx = c.dequeueInputBuffer(10_000)
                if (idx < 0) drain(c)
            }
            if (idx < 0) return false
            val ib = c.getInputBuffer(idx) ?: return false
            if (a.data.size > ib.capacity()) { c.queueInputBuffer(idx, 0, 0, a.ptsUs, 0); return false }
            ib.clear(); ib.put(a.data)
            c.queueInputBuffer(idx, 0, a.data.size, a.ptsUs, if (a.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            return true
        }

        private fun drain(c: MediaCodec) {
            while (true) {
                val o = c.dequeueOutputBuffer(info, 0)
                if (o >= 0) {
                    c.releaseOutputBuffer(o, true)
                    if (first) { first = false; onFirstFrame() }
                    onFrame()
                } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED || o == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) continue
                else return
            }
        }

        private fun releaseCodecs() { codecs.forEach { runCatching { it.stop() }; runCatching { it.release() } }; codecs.clear() }

        /** Para a thread do decoder e libera os codecs (a Surface so pode ser reusada depois disso). */
        fun release() {
            alive = false
            if (Thread.currentThread() !== pump) runCatching { pump.join(1500) }
            releaseCodecs()
        }
    }
}
