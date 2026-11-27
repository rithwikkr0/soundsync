package com.rithwikkr0.soundsync.playback

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager

internal class SessionResources(context: Context) {
    private val wake = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SoundSync:session").apply { setReferenceCounted(false) }

    @Suppress("DEPRECATION")
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java).createWifiLock(
        if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF,
        "SoundSync:session",
    ).apply { setReferenceCounted(false) }

    @android.annotation.SuppressLint("WakelockTimeout")
    fun acquire() {
        if (!wake.isHeld) wake.acquire()
        if (!wifi.isHeld) runCatching { wifi.acquire() }
    }

    fun release() {
        if (wifi.isHeld) wifi.release()
        if (wake.isHeld) wake.release()
    }
}

