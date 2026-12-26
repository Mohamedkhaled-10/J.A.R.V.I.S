package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.di.JarvisAppContainer

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            JarvisApp()
        }
    }

    override fun onStart() {
        super.onStart()
        JarvisAppContainer.getInstance(applicationContext).serviceLifecycleManager.onActivityStarted()
    }

    override fun onStop() {
        JarvisAppContainer.getInstance(applicationContext).serviceLifecycleManager.onActivityStopped()
        super.onStop()
    }
}
