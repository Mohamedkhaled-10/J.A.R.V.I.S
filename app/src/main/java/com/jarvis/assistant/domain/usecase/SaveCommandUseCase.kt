package com.jarvis.assistant.domain.usecase

import com.jarvis.assistant.domain.model.CommandDraft
import com.jarvis.assistant.domain.model.CommandOperationResult
import com.jarvis.assistant.domain.repository.CommandRepository

class SaveCommandUseCase(
    private val repository: CommandRepository,
    private val validator: ValidateCommandDraftUseCase = ValidateCommandDraftUseCase(),
) {
    suspend operator fun invoke(draft: CommandDraft): CommandOperationResult {
        val validation = validator(draft)
        if (validation.isFailure) {
            val error = validation.exceptionOrNull()
            return if (error is ValidateCommandDraftUseCase.ValidationException) {
                error.toOperationError()
            } else {
                CommandOperationResult.ValidationError(
                    message = error?.message ?: "Invalid command details.",
                )
            }
        }
        return repository.saveCommand(draft)
    }
}
