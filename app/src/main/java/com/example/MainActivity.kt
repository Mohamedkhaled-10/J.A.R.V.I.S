package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.di.JarvisAppContainer
import com.jarvis.assistant.weather.MorningBriefingScheduler

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        handleBriefingIntentIfPresent(intent)
        runCatching {
            val container = JarvisAppContainer.getInstance(applicationContext)
            val reminderSettings = container.weatherRepository?.current()?.reminderSettings
            if (reminderSettings != null) {
                container.morningBriefingScheduler?.refreshIfEnabled(reminderSettings)
            }
        }
        setContent {
            JarvisApp()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleBriefingIntentIfPresent(intent)
    }

    override fun onStart() {
        super.onStart()
        JarvisAppContainer.getInstance(applicationContext).serviceLifecycleManager.onActivityStarted()
    }

    override fun onStop() {
        JarvisAppContainer.getInstance(applicationContext).serviceLifecycleManager.onActivityStopped()
        super.onStop()
    }

    private fun handleBriefingIntentIfPresent(intent: Intent?) {
        if (intent?.getBooleanExtra(MorningBriefingScheduler.EXTRA_OPEN_MORNING_BRIEFING, false) == true) {
            JarvisAppContainer.getInstance(applicationContext).notifyOpenMorningBriefingFromReminder()
        }
    }
}
