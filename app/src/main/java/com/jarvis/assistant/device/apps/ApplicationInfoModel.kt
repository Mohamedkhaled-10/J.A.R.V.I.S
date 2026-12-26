package com.jarvis.assistant.device.apps

/**
 * Minimal local metadata for a launchable Android application resolved
 * solely via narrow ACTION_MAIN / CATEGORY_LAUNCHER package visibility.
 */
data class InstalledAppModel(
    val packageName: String,
    val label: String,
    val normalizedLabel: String,
)
