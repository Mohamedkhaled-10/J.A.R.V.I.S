package com.jarvis.assistant.data

import com.jarvis.assistant.core.common.AppConstants
import com.jarvis.assistant.core.common.DeviceInfoProvider
import com.jarvis.assistant.core.common.DeviceTelemetry
import com.jarvis.assistant.domain.model.ActivityRecord
import com.jarvis.assistant.domain.model.AssistantState
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandSummary
import com.jarvis.assistant.domain.model.FutureFeaturePreview
import com.jarvis.assistant.domain.model.PermissionOverviewItem
import com.jarvis.assistant.domain.model.SubsystemStatusItem
import com.jarvis.assistant.domain.model.ThemeSwatchItem

/**
 * Read-only provider for Foundation 1.0 system telemetry, honest Activity empty state,
 * Settings previews, and zero-permission overview.
 */
class FoundationRepository {

    fun getAssistantState(): AssistantState = AssistantState.OFFLINE

    fun getDeviceTelemetry(): DeviceTelemetry = DeviceInfoProvider.current()

    fun getSubsystemStatuses(
        commandSummary: CommandSummary = CommandSummary(),
        deviceControlReady: Boolean = false,
        accessibilityStateLabel: String = "DISABLED",
        voiceEngineLoaded: Boolean = false,
        voiceEngineLabel: String = "NOT LOADED",
        wakeWordLoaded: Boolean = false,
        wakeWordLabel: String = "NOT INSTALLED",
    ): List<SubsystemStatusItem> = listOf(
        SubsystemStatusItem(
            label = "Voice Engine",
            value = voiceEngineLabel,
            active = voiceEngineLoaded,
            phaseTag = AppConstants.VOICE_PHASE_LABEL,
        ),
        SubsystemStatusItem(
            label = "Wake Word (FG)",
            value = wakeWordLabel,
            active = wakeWordLoaded,
            phaseTag = AppConstants.WAKE_WORD_ENGINE_LABEL,
        ),
        SubsystemStatusItem(
            label = "Control Engine",
            value = if (deviceControlReady) "READY" else accessibilityStateLabel,
            active = deviceControlReady,
            phaseTag = "ACCESSIBILITY",
        ),
        SubsystemStatusItem(
            label = "Command Registry",
            value = "${commandSummary.totalCommands} REGISTERED",
            active = commandSummary.totalCommands > 0,
            phaseTag = AppConstants.DATABASE_PHASE_LABEL,
        ),
        SubsystemStatusItem(
            label = "Operating Mode",
            value = "LOCAL FIRST",
            active = true,
            phaseTag = "OFFLINE",
        ),
    )

    fun getCommandCategories(): List<CommandCategory> = CommandCategory.entries

    fun getActivityHistory(): List<ActivityRecord> = emptyList()

    fun getVoiceFeaturePreviews(): List<FutureFeaturePreview> = listOf(
        FutureFeaturePreview(
            title = "Background Listening Service",
            description = "Explicit user-started microphone Foreground Service with persistent notification and local wake-to-Vosk handoff.",
            plannedPhase = "Phase 07",
        ),
        FutureFeaturePreview(
            title = "Local Voice Synthesis (TTS)",
            description = "Installed offline English (US) TextToSpeech engine with rate, pitch, volume, and strict zero-network filtering.",
            plannedPhase = "Phase 08",
        ),
        FutureFeaturePreview(
            title = "Owner Greeting Clip (welcome_sir.wav)",
            description = "Bundled original owner-provided RIFF/WAVE PCM clip (44.1 kHz stereo, 16-bit, 6.08 s) played unmodified after wake detection without TTS substitution.",
            plannedPhase = "Phase 08",
        ),
    )

    fun getPermissionOverview(): List<PermissionOverviewItem> = listOf(
        PermissionOverviewItem(
            permissionName = "RECORD_AUDIO",
            purpose = "Local Vosk speech recognition and openWakeWord Jarvis detection in foreground tests and the user-started background service. Never uploads raw audio.",
            statusLabel = "RUNTIME OPT-IN",
            declaredInManifest = true,
        ),
        PermissionOverviewItem(
            permissionName = "FOREGROUND_SERVICE",
            purpose = "Allows JARVIS to run an explicit user-started foreground service while listening locally.",
            statusLabel = "DECLARED",
            declaredInManifest = true,
        ),
        PermissionOverviewItem(
            permissionName = "FOREGROUND_SERVICE_MICROPHONE",
            purpose = "Required on Android 14–16 for a microphone-typed foreground service with persistent visible indication.",
            statusLabel = "DECLARED",
            declaredInManifest = true,
        ),
        PermissionOverviewItem(
            permissionName = "POST_NOTIFICATIONS",
            purpose = "Android 13+ runtime permission to display the persistent J.A.R.V.I.S ACTIVE notification while background listening is active.",
            statusLabel = "RUNTIME OPT-IN",
            declaredInManifest = true,
        ),
        PermissionOverviewItem(
            permissionName = "WAKE_LOCK",
            purpose = "Controlled PARTIAL_WAKE_LOCK used only while screen-off listening is enabled by the user and the service is active. Never wakes the screen.",
            statusLabel = "DECLARED",
            declaredInManifest = true,
        ),
        PermissionOverviewItem(
            permissionName = "BIND_ACCESSIBILITY_SERVICE (Service)",
            purpose = "Service binding protection for explicit global actions only. No screen reading or event logging.",
            statusLabel = "MANUAL OPT-IN",
            declaredInManifest = false,
        ),
        PermissionOverviewItem(
            permissionName = "BIND_NOTIFICATION_LISTENER_SERVICE (Service)",
            purpose = "Special Android Notification Access opt-in protected on <service> only. Disabled by default until user grants access; all apps default OFF.",
            statusLabel = "MANUAL OPT-IN",
            declaredInManifest = false,
        ),
        PermissionOverviewItem(
            permissionName = "Package Visibility (<queries>)",
            purpose = "Narrow ACTION_MAIN / CATEGORY_LAUNCHER (OPEN_APP) and android.intent.action.TTS_SERVICE (local TTS engines) queries. No QUERY_ALL_PACKAGES.",
            statusLabel = "NARROW SCOPE",
            declaredInManifest = false,
        ),
        PermissionOverviewItem(
            permissionName = "INTERNET",
            purpose = "Not declared. Application operates strictly offline.",
            statusLabel = "NOT DECLARED",
            declaredInManifest = false,
        ),
        PermissionOverviewItem(
            permissionName = "RECEIVE_BOOT_COMPLETED",
            purpose = "Not declared. Service never starts automatically on boot.",
            statusLabel = "NOT DECLARED",
            declaredInManifest = false,
        ),
        PermissionOverviewItem(
            permissionName = "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
            purpose = "Not requested. User adjusts Vivo battery settings manually if desired.",
            statusLabel = "NOT DECLARED",
            declaredInManifest = false,
        ),
        PermissionOverviewItem(
            permissionName = "SYSTEM_ALERT_WINDOW",
            purpose = "Not requested. No floating overlays declared.",
            statusLabel = "NOT DECLARED",
            declaredInManifest = false,
        ),
        PermissionOverviewItem(
            permissionName = "BIND_DEVICE_ADMIN",
            purpose = "Not requested. No DevicePolicyManager workaround used.",
            statusLabel = "NOT DECLARED",
            declaredInManifest = false,
        ),
        PermissionOverviewItem(
            permissionName = "MEDIA_CONTENT_CONTROL",
            purpose = "Not requested. Media Play/Pause uses API 36+ Accessibility global action only.",
            statusLabel = "NOT DECLARED",
            declaredInManifest = false,
        ),
    )

    fun getThemeSwatches(): List<ThemeSwatchItem> = listOf(
        ThemeSwatchItem("Void Black", "#02060D"),
        ThemeSwatchItem("Deep Navy", "#050D1A"),
        ThemeSwatchItem("Electric Cyan", "#00E5FF"),
        ThemeSwatchItem("Holo Blue", "#38BDF8"),
        ThemeSwatchItem("Metallic Gold", "#D4AF37"),
    )
}
