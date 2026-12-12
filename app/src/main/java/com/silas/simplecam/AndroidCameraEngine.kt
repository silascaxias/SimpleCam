package com.silas.simplecam

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Uma camera no Android: RTSP + MediaCodec direto nas 2 superficies (uma por lente), com reconexao,
 * queda automatica HD->SD, UDP<->TCP e decoder de hardware->software. A tela (Compose) so desenha o que o estado manda.
 */
class AndroidCameraEngine(
    private val cfg: CameraCfg,
    private val total: Int,
    private val prefs: SharedPreferences,
) : CameraEngine {
    private val tag = "SimpleCam"
    private val h = Handler(Looper.getMainLooper())
    private val _ui = MutableStateFlow(EngineUi())
    override val ui: StateFlow<EngineUi> = _ui

    private var surface: Surface? = null // um decoder so por camera (o OpenGL recorta as 2 lentes)
    @Volatile private var stats = "" // perda de pacotes / quadros descartados (aparece na etiqueta SD/FHD)
    val split: Boolean get() = cfg.split
    private var client: RtspClient? = null
    private var running = false
    private var rendered = false // ja exibiu imagem alguma vez nesta sessao
    private var delay = 6000L
    @Volatile private var lastFrameAt = 0L
    private val audio = if (cfg.audio) AudioPlayer() else null // so existe com a opcao Som ligada; comeca mudo

    // o que o app aprendeu (SD, TCP, decoder de software) fica pela posicao da camera: o IP pode mudar sozinho
    private val qualKey = "qual_${cfg.name}"
    private val tcpKey = "tcp_${cfg.name}"
    // "soft2": com um decoder so, o de hardware volta a ser tentado (o "soft_" aprendido com 2 decoders nao vale mais)
    private val softKey = "soft2_${cfg.name}"
    init { migrateLearned() }
    private var curCfg = initialCfg()
    private val greenChecks = IntArray(2)
    private var transportFails = 0
    private var failsNoImage = 0
    private var switching = false // acabou de trocar a qualidade pelo toque: falhas aqui nunca devolvem para a configuracao
    private var lastSwitchAt = 0L

    /** Versoes antigas guardavam por IP: copia o que ja foi aprendido (qualquer IP) para a chave nova. */
    private fun migrateLearned() {
        val all = prefs.all
        val e = prefs.edit()
        for ((newKey, prefix) in listOf(qualKey to "qual_", tcpKey to "tcp_")) {
            if (newKey in all) continue
            val old = all.entries.firstOrNull { it.key.startsWith(prefix) && it.key.substringAfter(prefix).firstOrNull()?.isDigit() == true }?.value
            when (old) { is String -> e.putString(newKey, old); is Boolean -> e.putBoolean(newKey, old) }
        }
        e.apply()
    }

    private fun initialCfg(): CameraCfg {
        var c = cfg.copy(quality = prefs.getString(qualKey, null) ?: if (hdSupported()) "hd" else "sd")
        if (prefs.getBoolean(tcpKey, false)) c = c.copy(tcp = true)
        if (c.isSd(total) && prefs.getBoolean(softKey, false)) c = c.copy(soft = true) // software so cabe no SD
        return c
    }

    /** O decodificador HEVC do aparelho aguenta o HD da camera dupla (1920x2160 a 20 fps)? */
    private fun hdSupported(): Boolean = try {
        val mime = android.media.MediaFormat.MIMETYPE_VIDEO_HEVC
        android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.any { i ->
            !i.isEncoder && mime in i.supportedTypes &&
                i.getCapabilitiesForType(mime).videoCapabilities.areSizeAndRateSupported(1920, 2160, 20.0)
        }
    } catch (e: Exception) { true }

    private fun badge() = (if (curCfg.isSd(total)) "SD" else "FHD") + (if (curCfg.soft) " SW" else " HW") +
        (if (stats.isNotEmpty()) " · $stats" else "")
    private fun setLabel(s: String) { _ui.value = _ui.value.copy(label = s, badge = badge()) }

    // ---------------- superficies (vem das TextureViews) ----------------
    fun setSurface(s: Surface?) {
        h.post {
            if (s == null) { stopClient(); surface = null; return@post } // a Surface e do GlVideoRenderer: ele libera
            if (s === surface) return@post
            stopClient()
            surface = s
            if (running) connect()
        }
    }

    // ---------------- CameraEngine ----------------
    override fun start() {
        running = true
        setLabel("${cfg.name}\nconectando…")
        if (surface != null) connect()
    }

    override fun stop() { running = false; stopClient() }

    /** Libera o audio de vez (ao sair da tela da camera). */
    fun dispose() { stop(); audio?.release() }

    override fun setMuted(muted: Boolean) { audio?.muted = muted }

    /** Alterna SD <-> HD e reconecta. */
    override fun cycleQuality() {
        h.post {
            val now = System.currentTimeMillis()
            if (now - lastSwitchAt < 3000) return@post // o decoder anterior ainda esta soltando a tela
            val toHd = curCfg.isSd(total)
            if (toHd && !hdSupported()) {
                setLabel("FHD não disponível neste aparelho")
                h.postDelayed({ if (rendered) setLabel("") }, 2500)
                return@post
            }
            lastSwitchAt = now
            prefs.edit().putString(qualKey, if (toHd) "hd" else "sd").apply()
            curCfg = curCfg.copy(quality = if (toHd) "hd" else "sd", soft = !toHd && prefs.getBoolean(softKey, false))
            rendered = false; failsNoImage = 0; switching = true
            delay = 2000L
            reconnect("trocando para ${if (toHd) "FHD" else "SD"}")
        }
    }

    /**
     * Amostra da imagem (TextureView), 1 por segundo: [green] = quase tudo verde. O decoder de hardware de alguns
     * TV boxes (Rockchip) solta quadros verdes quando nao aguenta o FHD; como "chegou quadro", a queda para SD nao
     * disparava. 3 amostras verdes seguidas: FHD -> SD; ja em SD com hardware -> decoder de software.
     */
    fun frameSample(lens: Int, green: Boolean) {
        h.post {
            if (!running || client == null) return@post
            // um decoder por lente: no Rockchip so um deles pode sair verde, entao cada lente conta sozinha
            if (!green) { greenChecks[lens] = 0; return@post }
            if (++greenChecks[lens] < 3) return@post
            greenChecks.fill(0)
            if (!curCfg.isSd(total)) {
                Log.w(tag, "imagem verde em FHD: usando SD")
                curCfg = curCfg.copy(quality = "sd", soft = prefs.getBoolean(softKey, false))
                prefs.edit().putString(qualKey, "sd").apply()
            } else if (!curCfg.soft) {
                Log.w(tag, "imagem verde com o decoder de hardware: usando decoder de software")
                curCfg = curCfg.copy(soft = true)
                prefs.edit().putBoolean(softKey, true).apply()
            } else {
                // ja no decoder de software e ainda verde (o decoder se perdeu): reinicia a conexao, volta em segundos
                Log.w(tag, "imagem verde no decoder de software: reconectando")
                delay = 4000L
                reconnect("imagem verde: reiniciando o vídeo")
                return@post
            }
            rendered = false; failsNoImage = 0 // (o estado da tela continua "ja mostrou imagem": o quadro velho fica escurecido)
            delay = 4000L // a camera limita sessoes: espera a anterior fechar (com 1 s ela recusava: "respondeu 0")
            reconnect("imagem verde: trocando para ${if (curCfg.soft) "decoder de software" else "SD"}")
        }
    }

    // ---------------- conexao ----------------
    private val watchdog = object : Runnable {
        override fun run() {
            if (running && client != null && System.currentTimeMillis() - lastFrameAt > 12_000) {
                if (maybeFallback(true)) { reconnect("sem imagem: trocando decoder/qualidade"); return }
                reconnect("sem imagem"); return
            }
            h.postDelayed(this, 2000)
        }
    }

    private fun connect() {
        lastFrameAt = System.currentTimeMillis()
        _ui.value = _ui.value.copy(badge = badge())
        val me = object { var c: RtspClient? = null }
        me.c = RtspClient(
            curCfg, total, listOf(surface!!),
            onFirstFrame = {
                h.post {
                    if (client === me.c) {
                        rendered = true; switching = false; transportFails = 0; delay = 6000L
                        _ui.value = _ui.value.copy(label = "", rendered = true, badge = badge())
                    }
                }
            },
            onFrame = { lastFrameAt = System.currentTimeMillis() },
            onStats = { st -> h.post { if (client === me.c) { stats = st; _ui.value = _ui.value.copy(badge = badge()) } } },
            onError = { e -> h.post { if (client === me.c) handleError(e) } },
            audio = audio,
        )
        client = me.c
        me.c!!.start()
        h.removeCallbacks(watchdog); h.postDelayed(watchdog, 2000)
    }

    /**
     * Sem imagem nenhuma: HD -> SD; SD com decoder de hardware -> decoder de software (so quando a conexao esta boa, noImage).
     * true = mudou algo (reconectar).
     */
    private fun maybeFallback(noImage: Boolean): Boolean {
        if (rendered || !cfg.split) return false
        if (!curCfg.isSd(total)) {
            if (++failsNoImage < (if (switching) 1 else 2)) return false
            Log.w(tag, "camera dupla sem imagem em HD: usando SD")
            curCfg = curCfg.copy(quality = "sd")
            failsNoImage = 0
            prefs.edit().putString(qualKey, "sd").apply()
            return true
        }
        if (!noImage || curCfg.soft) return false
        Log.w(tag, "sem imagem com o decoder de hardware: usando decoder de software")
        curCfg = curCfg.copy(soft = true)
        prefs.edit().putBoolean(softKey, true).apply()
        return true
    }

    private fun chain(e: Throwable): String =
        generateSequence(e) { it.cause }.joinToString(" <- ") { "${it.javaClass.simpleName}: ${cfg.mask(it.message ?: "")}" }

    private fun friendly(e: Throwable): String = when {
        e is RtspException && e.kind == RtspException.Kind.AUTH -> "Usuário ou senha incorretos."
        e is RtspException && e.kind == RtspException.Kind.UNSUPPORTED -> "A câmera usa um formato de vídeo que este aparelho não suporta."
        else -> "Não foi possível exibir a câmera. Verifique o Wi-Fi e se a câmera está ligada."
    }

    private fun handleError(e: Throwable) {
        Log.e(tag, "Falha RTSP camera='${cfg.name}' ip=${cfg.ip} causas=${chain(e)}\n" + cfg.mask(Log.getStackTraceString(e)))
        stopClient()
        val why = if (cfg.showReason) "${friendly(e)}\n${chain(e)}" else friendly(e)
        // o app escolhe sozinho entre UDP e TCP: se os pacotes nao chegam, tenta o outro transporte
        if (!rendered && isTransportError(e)) {
            if (++transportFails >= 2) {
                transportFails = 0
                curCfg = curCfg.copy(tcp = !curCfg.tcp)
                prefs.edit().putBoolean(tcpKey, curCfg.tcp).apply()
                delay = 3000L
                reconnect("trocando para ${if (curCfg.tcp) "TCP" else "UDP"}")
            } else reconnect(why) // 1a falha: tenta de novo antes de trocar o transporte
            return
        }
        if (maybeFallback(false)) { delay = 3000L; reconnect("trocando para SD\n(antes: ${if (cfg.showReason) chain(e) else "sem imagem em FHD"})"); return }
        if (cfg.split && !rendered && !curCfg.isSd(total)) { reconnect(why); return } // 1a falha em HD: tenta de novo antes de cair para SD
        if ((rendered || switching) && friendlyRetry(e)) { reconnect(if (cfg.showReason) chain(e) else e.javaClass.simpleName); return }
        // nunca desiste nem volta para a configuracao: tenta de novo em loop. Se o IP mudou, a busca automatica
        // (CameraSupervisor) acha a camera no IP novo e troca este motor por outro.
        reconnect(why)
    }

    /** Falha de transporte (pacotes de video nao chegam por UDP, ou o SETUP por TCP foi recusado). */
    private fun isTransportError(e: Throwable): Boolean {
        val m = e.message ?: return false
        return e is RtspException && e.kind == RtspException.Kind.NETWORK && (m.startsWith("sem pacotes") || m.contains("(TCP)"))
    }

    private fun friendlyRetry(e: Throwable) = !(e is RtspException && e.kind != RtspException.Kind.NETWORK)

    private fun reconnect(reason: String) {
        stopClient()
        running = true
        setLabel("${cfg.name}\nreconectando…\n$reason")
        val d = delay
        delay = minOf(delay + 5000, 20000)
        h.postDelayed({ if (running && surface != null) connect() }, d)
    }

    private fun stopClient() {
        h.removeCallbacksAndMessages(null)
        client?.stop(); client = null
    }
}
