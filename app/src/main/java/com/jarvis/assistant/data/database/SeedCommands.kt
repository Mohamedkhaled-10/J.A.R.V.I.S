package com.jarvis.assistant.data.database

import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandCategory

data class SeedCommandSpec(
    val intentId: String,
    val displayName: String,
    val description: String,
    val category: CommandCategory,
    val actionType: CommandActionType,
    val targetAppName: String? = null,
    val targetPackageName: String? = null,
    val requiresConfirmation: Boolean = false,
    val aliases: List<String>,
)

/**
 * Built-in example commands seeded idempotently into the local Room database.
 *
 * NOTE: These are metadata definitions only. Device actions are NOT executed in Phase 02.
 */
object SeedCommands {
    val entries: List<SeedCommandSpec> = listOf(
        SeedCommandSpec(
            intentId = "OPEN_SPOTIFY",
            displayName = "Open Spotify",
            description = "Built-in example intent representing launching the Spotify app in a future phase.",
            category = CommandCategory.APPLICATION,
            actionType = CommandActionType.OPEN_APP,
            targetAppName = "Spotify",
            targetPackageName = "com.spotify.music",
            aliases = listOf(
                "Open Spotify",
                "Open the Spotify",
                "Launch Spotify",
                "Launch the Spotify",
                "Start Spotify",
            ),
        ),
        SeedCommandSpec(
            intentId = "OPEN_YOUTUBE",
            displayName = "Open YouTube",
            description = "Built-in example intent representing launching the YouTube app in a future phase.",
            category = CommandCategory.APPLICATION,
            actionType = CommandActionType.OPEN_APP,
            targetAppName = "YouTube",
            targetPackageName = "com.google.android.youtube",
            aliases = listOf(
                "Open YouTube",
                "Open the YouTube",
                "Launch YouTube",
                "Start YouTube",
            ),
        ),
        SeedCommandSpec(
            intentId = "OPEN_GOOGLE",
            displayName = "Open Google",
            description = "Built-in example intent representing launching the Google app in a future phase.",
            category = CommandCategory.APPLICATION,
            actionType = CommandActionType.OPEN_APP,
            targetAppName = "Google",
            targetPackageName = "com.google.android.googlequicksearchbox",
            aliases = listOf(
                "Open Google",
                "Open the Google",
                "Launch Google",
                "Start Google",
            ),
        ),
        SeedCommandSpec(
            intentId = "LOCK_SCREEN",
            displayName = "Lock Screen",
            description = "Built-in example intent to lock the device display only. Distinct from Show Power Menu.",
            category = CommandCategory.SYSTEM,
            actionType = CommandActionType.LOCK_SCREEN,
            requiresConfirmation = false,
            aliases = listOf(
                "Lock the phone",
                "Lock my phone",
                "Lock the screen",
                "Lock my screen",
                "Turn off the screen",
            ),
        ),
        SeedCommandSpec(
            intentId = "SHOW_POWER_MENU",
            displayName = "Show Power Menu",
            description = "Opens the Android power menu only in a future phase. Does NOT power off the device directly; manual user confirmation remains required.",
            category = CommandCategory.SYSTEM,
            actionType = CommandActionType.SHOW_POWER_MENU,
            requiresConfirmation = true,
            aliases = listOf(
                "Show the power menu",
                "Open the power menu",
                "Shut down the phone",
                "Power off the phone",
                "Turn off the phone completely",
            ),
        ),
        SeedCommandSpec(
            intentId = "RETURN_HOME",
            displayName = "Return to Home",
            description = "Built-in example intent representing returning to the Android home screen in a future phase.",
            category = CommandCategory.SYSTEM,
            actionType = CommandActionType.RETURN_HOME,
            aliases = listOf(
                "Go home",
                "Return to home",
                "Show home screen",
            ),
        ),
    )
}
