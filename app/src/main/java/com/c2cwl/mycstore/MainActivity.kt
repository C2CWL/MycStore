package com.c2cwl.mycstore

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {
    private val model by viewModels<StoreModel>()
    private var downloadsIntent by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        downloadsIntent = intent.takeIf { it.action == SHOW_DOWNLOADS }
        setContent { Library(model, intent.action, downloadsIntent) }
    }
    override fun onStart() {
        super.onStart()
        model.onForeground()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == SHOW_DOWNLOADS) downloadsIntent = intent
    }
}
