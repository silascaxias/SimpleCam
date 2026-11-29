package com.silas.simplecam

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import android.widget.TextView

/** Uma camera: SurfaceView + RtspClient (H.264/H.265 via MediaCodec), com reconexao e watchdog. */
class CameraView(
    ctx: Context,
    private val cfg: CameraCfg,
    private val total: Int,
    private val onFail: (failed: Boolean, msg: String) -> Unit,
) : FrameLayout(ctx), SurfaceHolder.Callback {
    private val tag = "SimpleCam"
    private val surface = SurfaceView(ctx)
    private var surfaces: List<Surface> = emptyList()
    private val textures = ArrayList<TextureView>()
    private var splitLayout: SplitLayout? = null
    private val texSurfaces = arrayOfNulls<Surface>(2)
    private val label = TextView(ctx).apply {
        setTextColor(0xCCFFFFFF.toInt()); textSize = 14f; gravity = Gravity.CENTER
        setShadowLayer(4f, 0f, 0f, 0xFF000000.toInt())
    }
    private val h = Handler(Looper.getMainLooper())
    private var client: RtspClient? = null
    private var surfaceReady = false
    private var running = false
    private var rendered = false // ja exibiu imagem alguma vez nesta sessao
    private var delay = 6000L
    @Volatile private var lastFrameAt = 0L
    // Camera dupla em HD (1920x2160, 2 decoders) pode ser pesada demais para TV boxes fracos:
    // se nunca exibiu imagem apos algumas tentativas, cai para o stream SD e lembra disso.
    private val prefs = ctx.getSharedPreferences("simplecam", Context.MODE_PRIVATE)
    private val sdKey = "forceSd_${cfg.ip}"
    private val qualKey = "qual_${cfg.ip}" // escolha manual (toque no indicador): "hd" | "sd"
    private val tcpKey = "tcp_${cfg.ip}"
    private val softKey = "soft_${cfg.ip}" // decoder de software (plano B, so SD)
    private var manual = prefs.getString(qualKey, null) != null
    private var curCfg = initialCfg()

    private fun initialCfg(): CameraCfg {
        var c = cfg
        val q = prefs.getString(qualKey, null)
        if (q != null) c = c.copy(quality = q)
        else if (cfg.split && (prefs.getBoolean(sdKey, false) || (cfg.quality.equals("auto", true) && !hdSupported()))) c = c.copy(quality = "sd")
        if (prefs.contains(tcpKey)) c = c.copy(tcp = prefs.getBoolean(tcpKey, cfg.tcp))
        if (c.isSd(total) && prefs.getBoolean(softKey, false)) c = c.copy(soft = true) // software so cabe no SD
        return c
    }

    /** Toque no indicador: HD·UDP -> SD·UDP -> HD·TCP -> SD·TCP -> ... (fica salvo e reconecta). */
    private fun cycleQuality() {
        val idx = (if (curCfg.tcp) 2 else 0) + (if (curCfg.isSd(total)) 1 else 0)
        val n = (idx + 1) % 4
        val sd = n % 2 == 1; val tcp = n >= 2
        prefs.edit().putString(qualKey, if (sd) "sd" else "hd").putBoolean(tcpKey, tcp).apply()
        manual = true
        curCfg = curCfg.copy(quality = if (sd) "sd" else "hd", tcp = tcp, soft = curCfg.soft && sd)
        updateBadge()
        delay = 500L
        reconnect("trocando para ${badge.text}")
    }

    /** O decodificador HEVC do aparelho aguenta o HD da camera dupla (1920x2160 a 20 fps)? Se nao, vai direto para SD. */
    private fun hdSupported(): Boolean = try {
        val mime = android.media.MediaFormat.MIMETYPE_VIDEO_HEVC
        android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.any { i ->
            !i.isEncoder && mime in i.supportedTypes &&
                i.getCapabilitiesForType(mime).videoCapabilities.areSizeAndRateSupported(1920, 2160, 20.0)
        }
    } catch (e: Exception) { true }
    private var failsNoImage = 0

    /**
     * Sem imagem nenhuma: 1) HD -> SD (apos 2 falhas); 2) SD com decoder de hardware -> decoder de software (apos 1 falha).
     * Retorna true se mudou algo (e o chamador deve reconectar).
     */
    private fun maybeFallbackToSd(noImage: Boolean = false): Boolean {
        if (rendered || !cfg.split) return false
        if (!curCfg.isSd(total)) {
            if (manual || ++failsNoImage < 2) return false
            Log.w(tag, "camera dupla sem imagem em HD: usando SD")
            curCfg = curCfg.copy(quality = "sd")
            failsNoImage = 0
            // so lembra para as proximas aberturas quando a falha nao e do modo TCP (opcao de teste)
            if (!curCfg.tcp) prefs.edit().putBoolean(sdKey, true).apply()
            return true
        }
        // software so quando a conexao esta boa mas o decoder nao entrega imagem (watchdog), nao em erro de rede
        if (!noImage || curCfg.soft) return false
        Log.w(tag, "sem imagem com o decoder de hardware: usando decoder de software")
        curCfg = curCfg.copy(soft = true)
        prefs.edit().putBoolean(softKey, true).apply()
        return true
    }

    // opcao "mostrar qualidade": canto inferior esquerdo, ex.: "SD · UDP"
    private val badge = TextView(ctx).apply {
        setTextColor(0xFFFFFFFF.toInt()); textSize = 12f; setPadding(12, 4, 12, 4)
        setBackgroundColor(0x99000000.toInt())
        isFocusable = true; isClickable = true
        setOnClickListener { cycleQuality() }
    }

    init {
        setBackgroundColor(0xFF000000.toInt())
        if (cfg.split) buildSplit(ctx) else {
            addView(surface, LayoutParams(-1, -1))
            surface.holder.addCallback(this)
        }
        addView(label, LayoutParams(-1, -2, Gravity.CENTER))
        if (cfg.showInfo) addView(badge, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(16, 0, 0, 12) })
    }

    private var stats = "" // ex.: "perda 1.2% · desc 3" (pacotes RTP perdidos e quadros descartados nos ultimos 2 s)

    private fun updateBadge() {
        badge.text = (if (curCfg.isSd(total)) "SD" else "HD") + " · " + (if (curCfg.tcp) "TCP" else "UDP") + (if (curCfg.soft) " · SW" else "") +
            (if (stats.isNotEmpty()) " · $stats" else "")
    }

    /** Camera de duas lentes: o quadro vem com 2 videos empilhados; cada TextureView mostra uma metade (16:9). */
    private fun buildSplit(ctx: Context) {
        val prefs = ctx.getSharedPreferences("simplecam", Context.MODE_PRIVATE)
        val key = "dualMode_${cfg.ip}"
        val lay = SplitLayout(ctx, prefs.getInt(key, -1)) { prefs.edit().putInt(key, it).apply() }
        splitLayout = lay
        for (i in 0..1) {
            val tv = TextureView(ctx)
            tv.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
                val m = Matrix()
                m.setScale(1f, 2f, 0f, if (i == 0) 0f else (b - t).toFloat())
                (v as TextureView).setTransform(m)
            }
            tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, hh: Int) {
                    texSurfaces[i] = Surface(st)
                    if (texSurfaces.all { it != null }) {
                        surfaces = texSurfaces.map { it!! }
                        surfaceReady = true
                        if (running && client == null) connect()
                    }
                }
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, hh: Int) {}
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    surfaceReady = false; stopClient()
                    texSurfaces[i]?.release(); texSurfaces[i] = null
                    return true
                }
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
            textures += tv
            lay.addView(tv)
        }
        addView(lay, LayoutParams(-1, -1))
    }

    /**
     * Duas telas 16:9 com 4 modos que alternam ao tocar no meio da tela:
     * 0 = lado a lado, 1 = empilhadas, 2 = lente 1 cheia + lente 2 pequena (40%) no canto superior direito,
     * 3 = o inverso (lente 2 cheia + lente 1 pequena). -1 = automatico (a disposicao que usa mais area).
     */
    private class SplitLayout(ctx: Context, initial: Int, private val onMode: (Int) -> Unit) : ViewGroup(ctx) {
        var mode = initial
        // referencias proprias: bringToFront() reordena os filhos e quebraria o uso de getChildAt(i)
        private val vs = ArrayList<View>()
        private val rects = arrayOf(android.graphics.Rect(), android.graphics.Rect())
        private val dens = ctx.resources.displayMetrics.density
        override fun addView(child: View) { vs.add(child); super.addView(child) }

        fun next() {
            mode = (mode + 1).mod(4)
            onMode(mode)
            if (mode == 2) vs[1].bringToFront() else if (mode == 3) vs[0].bringToFront()
            requestLayout()
        }

        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val w = MeasureSpec.getSize(wSpec); val h = MeasureSpec.getSize(hSpec)
            val aw = minOf(w / 2, h * 16 / 9); val ah = aw * 9 / 16 // lado a lado
            val bh = minOf(h / 2, w * 9 / 16); val bw = bh * 16 / 9 // empilhadas
            if (mode < 0) mode = if (aw * ah >= bw * bh) 0 else 1
            when (mode) {
                0 -> {
                    val x0 = (w - aw * 2) / 2; val y0 = (h - ah) / 2
                    rects[0].set(x0, y0, x0 + aw, y0 + ah); rects[1].set(x0 + aw, y0, x0 + aw * 2, y0 + ah)
                }
                1 -> {
                    val x0 = (w - bw) / 2; val y0 = (h - bh * 2) / 2
                    rects[0].set(x0, y0, x0 + bw, y0 + bh); rects[1].set(x0, y0 + bh, x0 + bw, y0 + bh * 2)
                }
                else -> {
                    val mw = minOf(w, h * 16 / 9); val mh = mw * 9 / 16
                    val mx = (w - mw) / 2; val my = (h - mh) / 2
                    val sw = mw * 40 / 100; val sh = sw * 9 / 16; val mg = (12 * dens).toInt()
                    val big = android.graphics.Rect(mx, my, mx + mw, my + mh)
                    val small = android.graphics.Rect(mx + mw - sw - mg, my + mg, mx + mw - mg, my + mg + sh)
                    if (mode == 2) { rects[0].set(big); rects[1].set(small) } else { rects[0].set(small); rects[1].set(big) }
                }
            }
            for (i in 0..1) vs[i].measure(
                MeasureSpec.makeMeasureSpec(rects[i].width(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(rects[i].height(), MeasureSpec.EXACTLY))
            setMeasuredDimension(w, h)
        }

        override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for (i in 0..1) vs[i].layout(rects[i].left, rects[i].top, rects[i].right, rects[i].bottom)
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) { surfaces = listOf(holder.surface); surfaceReady = true; if (running && client == null) connect() }
    override fun surfaceChanged(holder: SurfaceHolder, f: Int, w: Int, hh: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) { surfaceReady = false; stopClient() }

    private val watchdog = object : Runnable {
        override fun run() {
            if (running && client != null && System.currentTimeMillis() - lastFrameAt > 12_000) {
                if (maybeFallbackToSd(noImage = true)) { reconnect("sem imagem: trocando decoder/qualidade"); return }
                reconnect("sem imagem"); return
            }
            h.postDelayed(this, 2000)
        }
    }

    fun start() {
        running = true
        label.text = "${cfg.name}\nconectando…"
        if (surfaceReady) connect()
    }

    private fun connect() {
        lastFrameAt = System.currentTimeMillis()
        stats = ""
        updateBadge()
        val me = object { var c: RtspClient? = null }
        me.c = RtspClient(
            curCfg, total, surfaces,
            onFirstFrame = { h.post { if (client === me.c) { rendered = true; label.text = ""; delay = 6000L; onFail(false, "") } } },
            onFrame = { lastFrameAt = System.currentTimeMillis() },
            onError = { e -> h.post { if (client === me.c) handleError(e) } },
            onStats = { s -> h.post { if (client === me.c) { stats = s; updateBadge() } } },
        )
        client = me.c
        me.c!!.start()
        h.removeCallbacks(watchdog); h.postDelayed(watchdog, 2000)
    }

    private fun chain(e: Throwable): String =
        generateSequence(e) { it.cause }.joinToString(" <- ") { "${it.javaClass.simpleName}: ${cfg.mask(it.message ?: "")}" }

    private fun friendly(e: Throwable): String = when {
        e is RtspException && e.kind == RtspException.Kind.AUTH -> "Usuário ou senha incorretos."
        e is RtspException && e.kind == RtspException.Kind.UNSUPPORTED ->
            "A câmera usa um formato de vídeo que este aparelho não suporta."
        else -> "Não foi possível exibir a câmera. Verifique o Wi-Fi e se a câmera está ligada."
    }

    private fun handleError(e: Throwable) {
        // log tecnico completo (senha mascarada)
        Log.e(tag, "Falha RTSP camera='${cfg.name}' ip=${cfg.ip} causas=${chain(e)}\n" + cfg.mask(Log.getStackTraceString(e)))
        stopClient()
        val why = if (cfg.showReason) "${friendly(e)}\n${chain(e)}" else friendly(e)
        if (maybeFallbackToSd()) { delay = 1000L; reconnect("trocando para qualidade SD\n(antes: ${if (cfg.showReason) chain(e) else "sem imagem em HD"})"); return }
        if (cfg.split && !rendered && !curCfg.quality.equals("sd", true)) { reconnect(why); return } // 1a falha em HD: tenta de novo antes de cair para SD
        if (rendered && friendlyRetry(e)) { reconnect(if (cfg.showReason) chain(e) else e.javaClass.simpleName); return } // queda no meio do uso
        if (total > 1) { // com varias cameras, uma que falha tenta de novo sem derrubar as outras
            onFail(true, friendly(e))
            reconnect(why); return
        }
        running = false
        label.text = "${cfg.name}\n$why\n\nVoltando para a configuração…"
        onFail(true, friendly(e))
    }

    private fun friendlyRetry(e: Throwable) = !(e is RtspException && e.kind != RtspException.Kind.NETWORK)

    private fun reconnect(reason: String) {
        stopClient()
        running = true
        label.text = "${cfg.name}\nreconectando…\n$reason"
        val d = delay
        delay = minOf(delay + 5000, 20000)
        h.postDelayed({ if (running && surfaceReady) connect() }, d)
    }

    private fun stopClient() {
        h.removeCallbacksAndMessages(null)
        client?.stop(); client = null
    }

    /** Camera de duas lentes: avanca para o proximo modo de exibicao. */
    fun cycleMode() { splitLayout?.next() }

    fun stop() { running = false; stopClient() }
}
