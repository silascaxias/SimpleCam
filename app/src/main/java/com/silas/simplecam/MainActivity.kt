package com.silas.simplecam

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.PowerManager
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

private enum class Screen { Camera, Setup, Diag }

/** Unica activity: as telas (configuracao, camera, diagnostico) sao as mesmas do PC, em Compose. */
class MainActivity : ComponentActivity() {
    private lateinit var platform: AndroidPlatform
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var engines: List<AndroidCameraEngine> = emptyList()
    private var cameraShown = false
    @Volatile private var visible = false
    private val wifiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val wifiCheck = object : Runnable {
        override fun run() { WifiKeeper.ensureOn(this@MainActivity); wifiHandler.postDelayed(this, 20_000) }
    } // em primeiro plano (a busca automatica pausa em segundo plano)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        platform = AndroidPlatform(this)
        WifiKeeper.ensureOn(this)
        setContent { App() }
    }

    @Composable
    private fun App() {
        // sempre abre na camera: a busca automatica acha as cameras sozinha (nao ha IP nem senha para preencher)
        var screen by remember { mutableStateOf(Screen.Camera) }
        cameraShown = screen == Screen.Camera
        LaunchedEffect(screen) { // a camera e sempre na horizontal; as outras telas seguem o sensor
            requestedOrientation = if (screen == Screen.Camera) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
        when (screen) {
            Screen.Setup -> {
                BackHandler { screen = Screen.Camera }
                SetupScreen(platform, onDone = { screen = Screen.Camera }, onDiagnostics = { screen = Screen.Diag })
            }
            Screen.Diag -> {
                BackHandler { screen = Screen.Setup }
                DiagScreen(remember { platform.diagnostics() }) { screen = Screen.Setup }
            }
            Screen.Camera -> CameraHost(onSettings = { screen = Screen.Setup })
        }
    }

    @Composable
    private fun CameraHost(onSettings: () -> Unit) {
        BackHandler { } // modo quiosque: Voltar nao sai; a saida e pela configuracao
        val sup = remember { CameraSupervisor(platform) }
        val cams by sup.cameras.collectAsState()
        val generation by sup.generation.collectAsState()
        val status by sup.status.collectAsState()
        // camera nova (IP mudou) ou travada ha muito tempo: motores e telas de video novos, como reabrir o app
        val list = remember(cams, generation) { cams.map { AndroidCameraEngine(it, cams.size, platform.sharedPrefs()) } }
        DisposableEffect(list) { engines = list; onDispose { list.forEach { it.dispose() }; if (engines === list) engines = emptyList() } }
        SideEffect { sup.health = { list.map { it.ui.value.live } } }
        LaunchedEffect(sup) { sup.active = { visible }; sup.run() } // procura em loop enquanto esta tela existe

        key(cams, generation) { CameraScreen(platform, cams, list, AndroidVideoLayer, onSettings = onSettings, status = status) }
    }

    override fun onStart() {
        super.onStart()
        visible = true
        immersive()
        wifiHandler.post(wifiCheck) // Wi-Fi desligado (queda de energia, alguem desligou): liga de novo, a cada 20 s
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "simplecam").apply { acquire() }
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "simplecam:play").apply { acquire() }
        if (cameraShown) engines.forEach { it.start() } // voltando de segundo plano
    }

    override fun onStop() {
        visible = false
        wifiHandler.removeCallbacks(wifiCheck)
        engines.forEach { it.stop() }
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
}
