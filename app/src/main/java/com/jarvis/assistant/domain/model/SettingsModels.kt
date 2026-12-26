package com.jarvis.assistant.domain.model

data class FutureFeaturePreview(
    val title: String,
    val description: String,
    val plannedPhase: String,
)

data class PermissionOverviewItem(
    val permissionName: String,
    val purpose: String,
    val statusLabel: String,
    val declaredInManifest: Boolean,
)

data class ThemeSwatchItem(
    val label: String,
    val hexLabel: String,
)
