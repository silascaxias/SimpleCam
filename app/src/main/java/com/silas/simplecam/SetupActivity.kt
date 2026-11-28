package com.silas.simplecam

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Configuracao pensada para controle remoto (D-pad): busca as cameras sozinha, pede so a senha
 * e tem foco bem visivel. Normalmente basta apertar OK em "Entrar".
 */
class SetupActivity : Activity() {
    private val BG = 0xFF0E1116.toInt()
    private val CARD = 0xFF181C24.toInt()
    private val INNER = 0xFF0E1116.toInt()
    private val ACCENT = 0xFF3B82F6.toInt()
    private val MUTED = 0xFF8B94A5.toInt()
    private val LINE = 0xFF2A3040.toInt()

    private val found = LinkedHashSet<String>()
    private val selected = LinkedHashSet<String>()
    private val rows = HashMap<String, TextView>()
    // opcoes avancadas (card "Opcoes")
    private var optTcp = false
    private var optInfo = false
    private var optReason = true
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private lateinit var summary: TextView
    private lateinit var err: TextView
    private lateinit var user: String
    @Volatile private var alive = true

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun shape(fill: Int, r: Int, stroke: Int = 0, sw: Int = 2) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(r).toFloat(); if (stroke != 0) setStroke(dp(sw), stroke)
    }

    /** Fundo com estado de foco: contorno branco grosso quando o D-pad esta sobre o item. */
    private fun focusable(fill: Int, r: Int, stroke: Int, focusFill: Int = fill) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), shape(focusFill, r, Color.WHITE, 4))
        addState(intArrayOf(), shape(fill, r, stroke, 2))
    }

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = shape(CARD, 20); setPadding(dp(22), dp(14), dp(22), dp(14))
    }

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 20f; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (primary) Color.WHITE else ACCENT)
        background = if (primary) focusable(ACCENT, 14, ACCENT, 0xFF5B9BFF.toInt()) else focusable(INNER, 14, LINE)
        isFocusable = true; isClickable = true
        minHeight = dp(64); setPadding(dp(24), dp(12), dp(24), dp(12))
        setOnClickListener { onClick() }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
        )
        val old = try { Config.parse(MainActivity.readConfig(this) ?: "") } catch (e: Exception) { emptyList() }
        // a ultima escolha vale: o TCP pode ter sido mudado tocando no indicador da tela da camera
        val sp = getSharedPreferences("simplecam", MODE_PRIVATE)
        old.firstOrNull()?.let { optTcp = sp.getBoolean("tcp_${it.ip}", it.tcp); optInfo = it.showInfo; optReason = it.showReason }
        user = old.firstOrNull()?.user ?: Config.DEFAULT_USER // usuario nao e pedido: padrao admin

        // ---- coluna esquerda: cameras
        val cams = card()
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(text("Câmeras na rede", 22f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(button("Buscar", false) { startScan() }, LinearLayout.LayoutParams(-2, dp(56)))
        cams.addView(head)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progressDrawable.setTint(ACCENT)
        }
        cams.addView(bar, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(10) })
        status = text("", 16f, MUTED)
        cams.addView(status, lp(6))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cams.addView(list, lp(4))
        summary = text("", 16f, ACCENT)
        cams.addView(summary, lp(12))

        // ---- coluna direita: senha + entrar
        val acc = card()
        acc.addView(text("Senha da câmera", 22f, Color.WHITE, true))
        val pass = EditText(this).apply {
            hint = "senha"; setText(old.firstOrNull()?.password ?: Config.DEFAULT_PASSWORD)
            setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(Color.WHITE); setHintTextColor(0xFF5B6475.toInt()); textSize = 22f
            background = focusable(INNER, 12, LINE); setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        acc.addView(pass, lp(10))
        var shown = false
        val eye = text("👁  Mostrar senha", 18f, ACCENT).apply {
            setPadding(dp(14), dp(12), dp(14), dp(12)); isFocusable = true; isClickable = true
            background = focusable(Color.TRANSPARENT, 10, Color.TRANSPARENT, INNER)
            setOnClickListener {
                shown = !shown
                val sel = pass.selectionEnd
                pass.inputType = InputType.TYPE_CLASS_TEXT or
                    (if (shown) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD)
                pass.setSelection(sel.coerceIn(0, pass.length()))
                text = if (shown) "🙈  Ocultar senha" else "👁  Mostrar senha"
            }
        }
        acc.addView(eye, lp(2))
        err = text("", 16f, 0xFFFF6B6B.toInt())
        acc.addView(err, lp(2))
        val enter = button("Entrar", true) { save(pass.text.toString()) }
        acc.addView(enter, LinearLayout.LayoutParams(-1, dp(64)).apply { topMargin = dp(8) })

        // ---- opcoes (diagnostico de problemas de conexao)
        val opts = card()
        opts.addView(text("Opções", 22f, Color.WHITE, true))
        opts.addView(toggle("Mostrar o motivo das falhas", "Exibe na tela o erro técnico quando não conecta.", { optReason }) { optReason = it }, lp(6))
        opts.addView(toggle("Mostrar a qualidade em uso", "Canto da tela: HD ou SD, e UDP ou TCP.", { optInfo }) { optInfo = it }, lp(2))
        opts.addView(toggle("Vídeo por TCP", "Use se o vídeo não chega por UDP (a câmera pode não aceitar).", { optTcp }) { optTcp = it }, lp(2))
        opts.addView(button("Diagnóstico do aparelho", false) {
            startActivity(Intent(this, DiagActivity::class.java)); finish()
        }, LinearLayout.LayoutParams(-1, dp(60)).apply { topMargin = dp(10) })

        val land = resources.displayMetrics.let { it.widthPixels >= it.heightPixels }
        val body = LinearLayout(this).apply { orientation = if (land) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        if (land) {
            // esquerda: cameras; direita: senha + Entrar e, abaixo, as opcoes
            val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            right.addView(acc, lp()); right.addView(opts, lp(16))
            body.addView(cams, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(16) })
            body.addView(right, LinearLayout.LayoutParams(0, -2, 1f))
        } else {
            body.addView(cams, lp()); body.addView(acc, lp(16)); body.addView(opts, lp(16))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(28), dp(16), dp(28), dp(16)) }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(text("SimpleCam", 28f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
        // botao de power: fecha o app e volta para a tela inicial do Android
        top.addView(TextView(this).apply {
            text = "Sair"; textSize = 20f; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
            compoundDrawablePadding = dp(10)
            resources.getDrawable(R.drawable.ic_power, theme).also { it.setBounds(0, 0, dp(28), dp(28)) }
                .let { setCompoundDrawables(it, null, null, null) }
            setTextColor(0xFFFF6B6B.toInt()); setPadding(dp(22), dp(10), dp(22), dp(10)); minHeight = dp(56)
            isFocusable = true; isClickable = true
            background = focusable(INNER, 14, 0xFF6B2E33.toInt(), 0xFF3A1A1E.toInt())
            setOnClickListener { finishAffinity() }
        }, LinearLayout.LayoutParams(-2, -2))
        col.addView(top, LinearLayout.LayoutParams(-1, -2))
        col.addView(text("Escolha a câmera, confira a senha e aperte Entrar", 14f, MUTED), lp(0))
        // (duas lentes e modo paisagem agora sao sempre ativos)
        col.addView(body, lp(12))

        setContentView(ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true; addView(col) })

        intent.getStringExtra("error")?.let { err.text = "Falha ao conectar: $it" }
        old.forEach { addRow(it.ip, true) }
        enter.requestFocus() // com a senha ja preenchida, basta apertar OK
        enter.post { enter.requestRectangleOnScreen(android.graphics.Rect(0, 0, enter.width, enter.height)) }
        startScan()
    }

    private fun addRow(ip: String, select: Boolean) {
        if (!found.add(ip)) return
        val row = text("", 22f, Color.WHITE).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(14), dp(18), dp(14))
            isFocusable = true; isClickable = true
            setOnClickListener { toggle(ip) }
        }
        rows[ip] = row
        list.addView(row, lp(8))
        if (select) selected.add(ip)
        refresh()
    }

    private fun toggle(ip: String) {
        if (!selected.remove(ip)) {
            if (selected.size >= 2) selected.remove(selected.first())
            selected.add(ip)
        }
        refresh()
    }

    private fun refresh() {
        rows.forEach { (ip, v) ->
            val on = ip in selected
            v.text = (if (on) "●  " else "○  ") + "Câmera $ip"
            v.background = focusable(INNER, 12, if (on) ACCENT else LINE)
        }
        summary.text = when (selected.size) {
            0 -> ""
            1 -> "1 câmera: toque no meio da tela para trocar o modo"
            else -> "2 câmeras: tela dividida automaticamente"
        }
    }

    /** Linha de opcao liga/desliga, com dica abaixo. */
    private fun toggle(label: String, hint: String, get: () -> Boolean, set: (Boolean) -> Unit): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(10))
            isFocusable = true; isClickable = true
            background = focusable(Color.TRANSPARENT, 10, Color.TRANSPARENT, INNER)
        }
        val t = text("", 18f, ACCENT)
        fun upd() { t.text = (if (get()) "☑  " else "☐  ") + label; t.setTextColor(if (get()) ACCENT else Color.WHITE) }
        box.addView(t); box.addView(text(hint, 13f, MUTED))
        box.setOnClickListener { set(!get()); upd() }
        upd()
        return box
    }

    private fun startScan() {
        status.text = "Procurando câmeras na rede…"; bar.visibility = View.VISIBLE; bar.progress = 0
        Thread {
            val ok = Scanner.scan(
                onFound = { ip -> runOnUiThread { if (alive) { addRow(ip, selected.size < 2); status.text = "" } } },
                onProgress = { p -> runOnUiThread { if (alive) bar.progress = p } },
                cancelled = { !alive },
            )
            runOnUiThread {
                if (!alive) return@runOnUiThread
                bar.visibility = View.INVISIBLE
                status.text = when {
                    !ok -> "Sem rede. Conecte ao Wi-Fi da câmera e aperte Buscar."
                    found.isEmpty() -> "Nenhuma câmera encontrada. Aperte Buscar."
                    else -> "OK para marcar ou desmarcar (até 2)."
                }
            }
        }.start()
    }

    private fun save(pass: String) {
        if (selected.isEmpty()) { err.setTextColor(0xFFFF6B6B.toInt()); err.text = "Selecione ao menos uma câmera"; return }
        err.setTextColor(MUTED); err.text = "Verificando senha…"
        val ip = selected.first()
        Thread {
            val r = RtspAuth.check(ip, 554, user, pass, "onvif2")
            runOnUiThread {
                if (!alive) return@runOnUiThread
                when (r) {
                    is RtspAuth.Result.Ok -> persist(pass)
                    is RtspAuth.Result.BadCredentials -> {
                        err.setTextColor(0xFFFF6B6B.toInt()); err.text = "Senha incorreta."
                    }
                    is RtspAuth.Result.Error -> {
                        err.setTextColor(0xFFFF6B6B.toInt())
                        err.text = "Não foi possível verificar ($ip: ${r.msg}). Confira se é a câmera certa."
                    }
                }
            }
        }.start()
    }

    private fun persist(pass: String) {
        val arr = JSONArray()
        selected.forEachIndexed { i, ip ->
            arr.put(JSONObject().put("name", "Câmera ${i + 1}").put("ip", ip).put("port", 554)
                .put("user", user).put("password", pass)
                .put("pathHd", "onvif1").put("pathSd", "onvif2").put("quality", "auto")
                .put("split", true)) // sempre camera de 2 lentes
        }
        val options = JSONObject().put("tcp", optTcp).put("info", optInfo).put("reason", optReason)
        File(filesDir, "cameras.json").writeText(
            JSONObject().put("cameras", arr).put("landscape", true).put("options", options).toString())
        File(getExternalFilesDir(null), "cameras.json").delete()
        getSharedPreferences("simplecam", MODE_PRIVATE).let { p ->
            p.edit().apply {
                // a queda automatica para SD e esquecida (tenta o HD outra vez); escolhas manuais (SD/HD) continuam salvas
                p.all.keys.filter { it.startsWith("forceSd_") }.forEach { remove(it) }
                selected.forEach { putBoolean("tcp_$it", optTcp) } // TCP/UDP: a ultima escolha vale
            }.apply()
        }
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    override fun onDestroy() { alive = false; super.onDestroy() }
}
