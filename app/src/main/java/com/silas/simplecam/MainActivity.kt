package com.silas.simplecam

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.PowerManager
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private var views = listOf<CameraView>()
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var muted = true // o som sempre comeca desligado
    private lateinit var muteBtn: android.widget.ImageView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyOrientation()
        root = LinearLayout(this)
        val d = resources.displayMetrics.density
        val gear = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_settings)
            val p = (10 * d).toInt(); setPadding(p, p, p, p)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0x80000000.toInt())
            }
            alpha = 0.75f; isFocusable = true; contentDescription = "Configurações"
            setOnClickListener { openSetup() }
        }
        muteBtn = android.widget.ImageView(this).apply {
            val p = (10 * d).toInt(); setPadding(p, p, p, p)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0x80000000.toInt())
            }
            alpha = 0.75f; isFocusable = true
            setOnClickListener { setMuted(!muted) }
        }
        updateMuteIcon()
        val frame = android.widget.FrameLayout(this)
        frame.addView(root, android.widget.FrameLayout.LayoutParams(-1, -1))
        frame.addView(gear, android.widget.FrameLayout.LayoutParams((44 * d).toInt(), (44 * d).toInt(),
            android.view.Gravity.TOP or android.view.Gravity.END).apply { setMargins(0, (16 * d).toInt(), (16 * d).toInt(), 0) })
        frame.addView(muteBtn, android.widget.FrameLayout.LayoutParams((44 * d).toInt(), (44 * d).toInt(),
            android.view.Gravity.TOP or android.view.Gravity.END).apply { setMargins(0, (16 * d).toInt(), (68 * d).toInt(), 0) })
        setContentView(frame)
    }

    private fun updateMuteIcon() {
        muteBtn.setImageResource(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up)
        muteBtn.contentDescription = if (muted) "Ligar o som" else "Desligar o som"
    }

    private fun setMuted(m: Boolean) {
        muted = m
        views.forEach { it.setMuted(m) }
        updateMuteIcon()
    }

    /** Orientacao da tela da camera conforme o "Modo paisagem" da configuracao (marcado = horizontal, senao vertical). */
    private fun applyOrientation() {
        requestedOrientation = if (Config.landscape(readConfig(this) ?: ""))
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    }

    override fun onStart() {
        super.onStart()
        applyOrientation()
        immersive()
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "simplecam").apply { acquire() }
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "simplecam:play").apply { acquire() }
        muted = true; updateMuteIcon() // ao abrir (ou voltar da configuracao) o som comeca desligado
        build()
    }

    override fun onStop() {
        handler.removeCallbacksAndMessages(null); fatalPosted = false
        views.forEach { it.stop() }
        root.removeAllViews(); views = emptyList()
        wifiLock?.release(); wakeLock?.release()
        super.onStop()
    }

    override fun onWindowFocusChanged(f: Boolean) {
        super.onWindowFocusChanged(f); if (f) immersive()
    }

    @Suppress("DEPRECATION")
    private fun immersive() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    companion object {
        /** cameras.json externo (adb) tem prioridade; senao o salvo pela tela de configuracao. */
        fun readConfig(c: Context): String? {
            val ext = File(c.getExternalFilesDir(null), "cameras.json")
            if (ext.exists()) return ext.readText()
            val int = File(c.filesDir, "cameras.json")
            return if (int.exists()) int.readText() else null
        }
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var fatalPosted = false

    /** Na tela da camera o botao Voltar nao sai do app (modo quiosque); a saida e pela engrenagem. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {}

    private fun openSetup(error: String? = null) =
        startActivity(Intent(this, SetupActivity::class.java).putExtra("error", error))

    /** Erro ao conectar: mostra a mensagem alguns segundos e volta para a configuracao. */
    private val failed = HashSet<Int>()

    /** So volta para a configuracao quando TODAS as cameras falham; se uma se recupera, cancela. */
    private fun onFail(i: Int, bad: Boolean, msg: String) {
        if (bad) failed.add(i) else failed.remove(i)
        if (failed.isNotEmpty() && failed.size == views.size) {
            if (fatalPosted) return
            fatalPosted = true
            handler.postDelayed({ openSetup(msg); finish() }, 6000)
        } else if (fatalPosted) {
            handler.removeCallbacksAndMessages(null); fatalPosted = false
        }
    }

    /** Toque simples no meio da tela alterna o modo de exibicao da camera de duas lentes. */
    private val tapDetector by lazy {
        android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: android.view.MotionEvent): Boolean {
                val w = window.decorView.width; val h = window.decorView.height
                if (e.x > w * 0.25 && e.x < w * 0.75 && e.y > h * 0.25 && e.y < h * 0.75) views.forEach { it.cycleMode() }
                return false
            }
        })
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        tapDetector.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onKeyDown(k: Int, e: KeyEvent): Boolean {
        if (k == KeyEvent.KEYCODE_DPAD_RIGHT || k == KeyEvent.KEYCODE_DPAD_LEFT) { // controle remoto (TV box)
            views.forEach { it.cycleMode() }; return true
        }
        if (k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) {
            openSetup(); return true
        }
        return super.onKeyDown(k, e)
    }

    private fun build() {
        root.removeAllViews()
        val json = readConfig(this)
        if (json == null) { openSetup(); finish(); return }
        root.setOnLongClickListener { openSetup(); true }
        val cams = try {
            Config.parse(json)
        } catch (e: Exception) {
            root.addView(TextView(this).apply {
                text = "cameras.json invalido:\n${e.message}"
                setTextColor(-1); textSize = 20f; setPadding(40, 40, 40, 40)
            })
            return
        }
        val dm = resources.displayMetrics
        val landscape = dm.widthPixels >= dm.heightPixels
        val n = cams.size
        failed.clear()
        // tela limpa: o icone de volume so existe com a opcao Som ligada na configuracao
        muteBtn.visibility = if (cams.any { it.audio }) View.VISIBLE else View.GONE
        views = cams.mapIndexed { i, c -> CameraView(this, c, n) { bad, msg -> onFail(i, bad, msg) } }

        if (n <= 3) {
            // 1 = tela cheia; 2/3 = divisao automatica (lado a lado em landscape)
            val horizontal = landscape || n == 1
            root.orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            views.forEach {
                val lp = if (horizontal) LinearLayout.LayoutParams(0, -1, 1f)
                else LinearLayout.LayoutParams(-1, 0, 1f)
                root.addView(it, lp)
            }
        } else { // 4 = grade 2x2
            root.orientation = LinearLayout.VERTICAL
            views.chunked(2).forEach { pair ->
                val row = LinearLayout(this)
                pair.forEach { row.addView(it, LinearLayout.LayoutParams(0, -1, 1f)) }
                root.addView(row, LinearLayout.LayoutParams(-1, 0, 1f))
            }
        }
        views.forEach { it.start() }
    }
}
