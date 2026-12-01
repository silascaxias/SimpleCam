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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

private enum class Screen { Camera, Setup, Diag }

/** Unica activity: as telas (configuracao, camera, diagnostico) sao as mesmas do PC, em Compose. */
class MainActivity : ComponentActivity() {
    private lateinit var platform: AndroidPlatform
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var engines: List<AndroidCameraEngine> = emptyList()
    private var cameraShown = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        platform = AndroidPlatform(this)
        setContent { App() }
    }

    @Composable
    private fun App() {
        var screen by remember { mutableStateOf(if (platform.loadConfig() == null) Screen.Setup else Screen.Camera) }
        var error by remember { mutableStateOf<String?>(null) }
        val hasConfig = platform.loadConfig() != null
        cameraShown = screen == Screen.Camera
        LaunchedEffect(screen) { // a camera e sempre na horizontal; as outras telas seguem o sensor
            requestedOrientation = if (screen == Screen.Camera) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
        when (screen) {
            Screen.Setup -> {
                BackHandler(enabled = hasConfig) { screen = Screen.Camera }
                SetupScreen(platform, error, onDone = { error = null; screen = Screen.Camera }, onDiagnostics = { screen = Screen.Diag })
            }
            Screen.Diag -> {
                BackHandler { screen = Screen.Setup }
                DiagScreen(remember { platform.diagnostics() }) { screen = Screen.Setup }
            }
            Screen.Camera -> CameraHost(onSettings = { screen = Screen.Setup }, onFatal = { msg -> error = msg; screen = Screen.Setup })
        }
    }

    @Composable
    private fun CameraHost(onSettings: () -> Unit, onFatal: (String) -> Unit) {
        BackHandler { } // modo quiosque: Voltar nao sai; a saida e pela configuracao
        val cams = remember { runCatching { Config.parse(platform.loadConfig() ?: "") }.getOrDefault(emptyList()) }
        if (cams.isEmpty()) { LaunchedEffect(Unit) { onFatal("Nenhuma câmera configurada.") }; return }
        val failed = remember { mutableStateMapOf<Int, String>() }
        val list = remember(cams) {
            cams.mapIndexed { i, c ->
                AndroidCameraEngine(c, cams.size, platform.sharedPrefs()) { bad, msg -> if (bad) failed[i] = msg else failed.remove(i) }
            }
        }
        DisposableEffect(list) { engines = list; onDispose { engines.forEach { it.dispose() }; engines = emptyList() } }
        // so volta para a configuracao quando TODAS as cameras falham; se uma se recupera, cancela
        val fatal = if (failed.size == list.size) failed.values.firstOrNull() else null
        LaunchedEffect(fatal) { if (fatal != null) { delay(6000); onFatal(fatal) } }

        CameraScreen(platform, cams, list, AndroidVideoLayer, onSettings = onSettings)
    }

    override fun onStart() {
        super.onStart()
        immersive()
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "simplecam").apply { acquire() }
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "simplecam:play").apply { acquire() }
        if (cameraShown) engines.forEach { it.start() } // voltando de segundo plano
    }

    override fun onStop() {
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
