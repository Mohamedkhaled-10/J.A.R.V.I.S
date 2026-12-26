package com.jarvis.assistant.speech.integration

import com.jarvis.assistant.domain.interpreter.CommandInterpreter
import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.model.InterpretationResult

/**
 * Thin bridge connecting exact Vosk final transcripts to the existing Phase 03
 * [CommandInterpreter]. Duplicates zero normalization, alias matching, fuzzy, or
 * safety logic — spoken and typed phrases follow the exact same interpretation rules.
 */
class SpeechCommandBridge(
    private val commandInterpreter: CommandInterpreter,
) {
    fun interpretTranscript(
        transcript: String,
        commands: List<CommandItem>,
    ): InterpretationResult = commandInterpreter.interpret(
        rawInput = transcript,
        commands = commands,
    )

    suspend fun interpretTranscriptFromDatabase(transcript: String): InterpretationResult =
        commandInterpreter.interpretFromDatabase(transcript)
}
