package com.jarvis.assistant.domain.model

enum class CommandCategory(
    val title: String,
    val pluralTitle: String,
    val description: String,
) {
    SYSTEM(
        title = "System",
        pluralTitle = "System",
        description = "Device diagnostics, screen lock, power menu, and navigation intents.",
    ),
    APPLICATION(
        title = "Application",
        pluralTitle = "Applications",
        description = "Authorized local app launch and workspace navigation intents.",
    ),
    MEDIA(
        title = "Media",
        pluralTitle = "Media",
        description = "Playback state control and audio route actions on-device.",
    ),
    GENERAL(
        title = "General",
        pluralTitle = "General",
        description = "Custom local workflows and extensible future assistant intents.",
    ),
}

/**
 * Extensible action identifiers stored in the local database.
 *
 * NOTE: Phase 02 stores metadata definitions ONLY. No device control,
 * app launching, screen locking, power menu, or media execution is active.
 */
enum class CommandActionType(
    val label: String,
    val description: String,
) {
    OPEN_APP(
        label = "Open App",
        description = "Future action to open a target Android application by package name.",
    ),
    RETURN_HOME(
        label = "Return Home",
        description = "Future action to navigate back to the Android home screen.",
    ),
    LOCK_SCREEN(
        label = "Lock Screen",
        description = "Future action to lock the device display (distinct from power menu).",
    ),
    SHOW_POWER_MENU(
        label = "Show Power Menu",
        description = "Future action to open the system power menu only; never powers off automatically.",
    ),
    MEDIA_PLAY_PAUSE(
        label = "Media Play / Pause",
        description = "Future action to toggle active local media playback.",
    ),
    CUSTOM(
        label = "Custom",
        description = "Extensible placeholder for custom local actions in later phases.",
    ),
}

data class CommandAlias(
    val id: Long = 0L,
    val commandId: Long = 0L,
    val originalPhrase: String,
    val normalizedPhrase: String,
    val createdAt: Long = 0L,
)

data class CommandItem(
    val id: Long,
    val intentId: String,
    val displayName: String,
    val description: String,
    val category: CommandCategory,
    val actionType: CommandActionType,
    val targetAppName: String?,
    val targetPackageName: String?,
    val isEnabled: Boolean,
    val isBuiltIn: Boolean,
    val requiresConfirmation: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val aliases: List<CommandAlias>,
)

data class CommandSummary(
    val totalCommands: Int = 0,
    val totalAliases: Int = 0,
    val enabledCommands: Int = 0,
    val disabledCommands: Int = 0,
)

data class CommandDraft(
    val id: Long? = null,
    val intentId: String,
    val displayName: String,
    val description: String,
    val category: CommandCategory,
    val actionType: CommandActionType,
    val targetAppName: String?,
    val targetPackageName: String?,
    val isEnabled: Boolean,
    val requiresConfirmation: Boolean,
    val aliases: List<String>,
)

sealed interface CommandOperationResult {
    data class Success(val commandId: Long, val message: String) : CommandOperationResult
    data class ValidationError(val message: String, val field: String? = null) : CommandOperationResult
    data class Failure(val message: String, val cause: Throwable? = null) : CommandOperationResult
}
