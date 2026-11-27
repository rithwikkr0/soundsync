package com.rithwikkr0.soundsync

import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.rithwikkr0.soundsync.ui.SoundApp
import com.rithwikkr0.soundsync.ui.SoundViewModel

class MainActivity : ComponentActivity() {
    private val model by viewModels<SoundViewModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) acceptInvite(intent)
        setContent { SoundApp(model) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptInvite(intent)
    }

    private fun acceptInvite(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) {
            model.openInvite(intent.dataString.orEmpty().take(800))
        } else if (intent.action == OPEN_TOGETHER) model.openTogether()
    }

    companion object {
        const val OPEN_TOGETHER = "com.rithwikkr0.soundsync.OPEN_TOGETHER"
    }
}

