package com.streambox.player

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory

class MainActivity : ComponentActivity() {
    private val model by viewModels<AppModel> { viewModelFactory { initializer { AppModel(application as StreamBoxApp) } } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_BOOT, false)) model.openLast()
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        setContent { StreamBox(model, onExit = ::finish) }
    }

    override fun onStart() { super.onStart(); showing = true }
    override fun onStop() { super.onStop(); showing = false }

    companion object { /** On the screen now. */ internal var showing = false; private set }
}
