package com.silas.simplecam

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log

/**
 * Mantem o Wi-Fi ligado. Alguns TV boxes voltam da queda de energia com o Wi-Fi desligado.
 * Funciona ate o Android 9 (o TV box); do Android 10 em diante o sistema nao deixa um app comum ligar o Wi-Fi.
 */
object WifiKeeper {
    /** Liga o Wi-Fi se estiver desligado. true = estava desligado e o pedido de ligar foi aceito. */
    @Suppress("DEPRECATION")
    fun ensureOn(c: Context): Boolean {
        val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return false
        if (wm.isWifiEnabled || wm.wifiState == WifiManager.WIFI_STATE_ENABLING) return false
        if (Build.VERSION.SDK_INT >= 29) { Log.w("SimpleCam", "Wi-Fi desligado e o Android ${Build.VERSION.RELEASE} nao deixa o app ligar"); return false }
        val ok = runCatching { wm.setWifiEnabled(true) }.getOrDefault(false)
        Log.i("SimpleCam", "Wi-Fi estava desligado: ligando (${if (ok) "ok" else "recusado"})")
        return ok
    }
}
