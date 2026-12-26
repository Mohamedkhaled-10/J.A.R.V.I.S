package com.jarvis.assistant.device.control

import com.jarvis.assistant.domain.model.CommandActionType

data class ConfirmationPrompt(
    val title: String,
    val message: String,
    val confirmLabel: String = "CONFIRM",
    val cancelLabel: String = "CANCEL",
)

/**
 * Enforces explicit confirmation rules before sensitive device actions execute.
 * [CommandActionType.SHOW_POWER_MENU] ALWAYS requires confirmation regardless
 * of database flags.
 */
class ActionConfirmationHandler {

    fun requiresConfirmation(
        actionType: CommandActionType,
        commandRequiresConfirmation: Boolean,
    ): Boolean = actionType == CommandActionType.SHOW_POWER_MENU || commandRequiresConfirmation

    fun buildPrompt(
        actionType: CommandActionType,
        displayName: String,
    ): ConfirmationPrompt = when (actionType) {
        CommandActionType.SHOW_POWER_MENU -> ConfirmationPrompt(
            title = "CONFIRM POWER MENU",
            message = "Sir, do you want me to open the Android power menu?",
        )
        else -> ConfirmationPrompt(
            title = "CONFIRM ACTION",
            message = "Confirm execution of \"$displayName\" (${actionType.label})?",
        )
    }
}
