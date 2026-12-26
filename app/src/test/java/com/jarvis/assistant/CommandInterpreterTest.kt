package com.jarvis.assistant

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.database.JarvisDatabase
import com.jarvis.assistant.data.repository.CommandRepositoryImpl
import com.jarvis.assistant.domain.interpreter.CommandInterpreter
import com.jarvis.assistant.domain.interpreter.TextNormalizer
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandDraft
import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.model.CommandOperationResult
import com.jarvis.assistant.domain.model.CommandSummary
import com.jarvis.assistant.domain.model.DynamicResolutionStatus
import com.jarvis.assistant.domain.model.InterpretationResult
import com.jarvis.assistant.domain.model.MatchConfidence
import com.jarvis.assistant.domain.model.MatchStrategy
import com.jarvis.assistant.domain.repository.CommandRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommandInterpreterTest {

    private lateinit var database: JarvisDatabase
    private lateinit var repository: CommandRepositoryImpl
    private lateinit var interpreter: CommandInterpreter
    private val normalizer = TextNormalizer()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = CommandRepositoryImpl(database)
        interpreter = CommandInterpreter(repository)
        runBlocking { repository.ensureSeeded() }
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun exactMatches_openSpotifyYoutubeAndGoogle() {
        runBlocking {
            val spotify = interpreter.interpretFromDatabase("Open Spotify")
            val youtube = interpreter.interpretFromDatabase("Open YouTube")
            val google = interpreter.interpretFromDatabase("Open Google")

            assertTrue(spotify is InterpretationResult.ConfirmedMatch)
            assertEquals("OPEN_SPOTIFY", (spotify as InterpretationResult.ConfirmedMatch).match.intentId)
            assertEquals(MatchStrategy.EXACT_ALIAS, spotify.match.strategy)
            assertEquals(MatchConfidence.EXACT, spotify.match.confidence)

            assertTrue(youtube is InterpretationResult.ConfirmedMatch)
            assertEquals("OPEN_YOUTUBE", (youtube as InterpretationResult.ConfirmedMatch).match.intentId)

            assertTrue(google is InterpretationResult.ConfirmedMatch)
            assertEquals("OPEN_GOOGLE", (google as InterpretationResult.ConfirmedMatch).match.intentId)
        }
    }

    @Test
    fun normalization_handlesCasePunctuationWhitespaceWakeWordAndPolitePhrases() {
        runBlocking {
            val upper = interpreter.interpretFromDatabase("  OPEN   YOUTUBE ")
            assertTrue(upper is InterpretationResult.ConfirmedMatch)
            assertEquals("OPEN_YOUTUBE", (upper as InterpretationResult.ConfirmedMatch).match.intentId)

            val wakeAndPunct = interpreter.interpretFromDatabase("JARVIS, Open Spotify!")
            assertTrue(wakeAndPunct is InterpretationResult.ConfirmedMatch)
            assertEquals("open spotify", (wakeAndPunct as InterpretationResult.ConfirmedMatch).normalizedInput)
            assertEquals("OPEN_SPOTIFY", wakeAndPunct.match.intentId)
            assertEquals(MatchStrategy.POLITE_NORMALIZED, wakeAndPunct.match.strategy)

            val politePrefix = interpreter.interpretFromDatabase("Could you please launch Spotify?")
            assertTrue(politePrefix is InterpretationResult.ConfirmedMatch)
            assertEquals("OPEN_SPOTIFY", (politePrefix as InterpretationResult.ConfirmedMatch).match.intentId)

            val trailingPlease = interpreter.interpretFromDatabase("Open Google please.")
            assertTrue(trailingPlease is InterpretationResult.ConfirmedMatch)
            assertEquals("OPEN_GOOGLE", (trailingPlease as InterpretationResult.ConfirmedMatch).match.intentId)

            val apostrophe = normalizer.normalize("Jarvis, what’s on the screen?")
            assertEquals("what's on the screen", apostrophe.refined)
            assertTrue(apostrophe.removedWakeWord)
        }
    }

    @Test
    fun roomDynamicIntegration_supportsCustomCommandsEditedAliasesAndDisabledRejection() {
        runBlocking {
            val createResult = repository.saveCommand(
                CommandDraft(
                    intentId = "OPEN_CAMERA",
                    displayName = "Open Camera",
                    description = "Custom camera command",
                    category = CommandCategory.APPLICATION,
                    actionType = CommandActionType.OPEN_APP,
                    targetAppName = "Camera",
                    targetPackageName = "com.android.camera",
                    isEnabled = true,
                    requiresConfirmation = false,
                    aliases = listOf("Start camera", "Take a picture"),
                ),
            ) as CommandOperationResult.Success

            // Newly added command resolves immediately
            val matchedCustom = interpreter.interpretFromDatabase("Please take a picture")
            assertTrue(matchedCustom is InterpretationResult.ConfirmedMatch)
            assertEquals("OPEN_CAMERA", (matchedCustom as InterpretationResult.ConfirmedMatch).match.intentId)

            // Edited alias persists and resolves
            repository.saveCommand(
                CommandDraft(
                    id = createResult.commandId,
                    intentId = "OPEN_CAMERA",
                    displayName = "Open Camera",
                    description = "Updated camera command",
                    category = CommandCategory.APPLICATION,
                    actionType = CommandActionType.OPEN_APP,
                    targetAppName = "Camera",
                    targetPackageName = "com.android.camera",
                    isEnabled = true,
                    requiresConfirmation = true,
                    aliases = listOf("Camera mode now"),
                ),
            )
            val matchedEdited = interpreter.interpretFromDatabase("camera mode now")
            assertTrue(matchedEdited is InterpretationResult.ConfirmedMatch)
            assertTrue((matchedEdited as InterpretationResult.ConfirmedMatch).match.requiresConfirmation)

            val oldAlias = interpreter.interpretFromDatabase("take a picture")
            assertFalse(oldAlias is InterpretationResult.ConfirmedMatch)

            // Disabled command is never confirmed
            repository.setCommandEnabled(createResult.commandId, false)
            val disabledResult = interpreter.interpretFromDatabase("camera mode now")
            assertTrue(disabledResult is InterpretationResult.NoMatch)
            assertEquals("Open Camera", (disabledResult as InterpretationResult.NoMatch).matchedDisabledCommandName)
        }
    }

    @Test
    fun fuzzySuggestion_detectsTyposAndNeverAutoConfirms() {
        runBlocking {
            val typo = interpreter.interpretFromDatabase("Open Spotfy")
            assertTrue("Expected Suggestion, got $typo", typo is InterpretationResult.Suggestion)
            val suggestion = typo as InterpretationResult.Suggestion
            assertEquals("OPEN_SPOTIFY", suggestion.candidate.intentId)
            assertEquals(MatchStrategy.FUZZY_SUGGESTION, suggestion.candidate.strategy)
            assertTrue(suggestion.requiresUserConfirmation)
        }
    }

    @Test
    fun ambiguityHandling_flagsCloseTieCandidatesForClarification() {
        runBlocking {
            repository.saveCommand(
                CommandDraft(
                    intentId = "PLAY_ALPHA",
                    displayName = "Play Alpha",
                    description = "",
                    category = CommandCategory.MEDIA,
                    actionType = CommandActionType.CUSTOM,
                    targetAppName = null,
                    targetPackageName = null,
                    isEnabled = true,
                    requiresConfirmation = false,
                    aliases = listOf("Launch mode one"),
                ),
            )
            repository.saveCommand(
                CommandDraft(
                    intentId = "PLAY_BETA",
                    displayName = "Play Beta",
                    description = "",
                    category = CommandCategory.MEDIA,
                    actionType = CommandActionType.CUSTOM,
                    targetAppName = null,
                    targetPackageName = null,
                    isEnabled = true,
                    requiresConfirmation = false,
                    aliases = listOf("Launch mode two"),
                ),
            )

            // Distance to both "launch mode one" and "launch mode two" is identical (3 edits)
            val result = interpreter.interpretFromDatabase("launch mode too")
            assertTrue("Expected Ambiguous or Suggestion, got $result", result is InterpretationResult.Ambiguous || result is InterpretationResult.Suggestion)
            val exactTie = interpreter.interpretFromDatabase("launch mode zzz")
            assertTrue("Expected Ambiguous on exact tie, got $exactTie", exactTie is InterpretationResult.Ambiguous)
            val ambiguous = exactTie as InterpretationResult.Ambiguous
            assertTrue(ambiguous.candidates.size >= 2)
            assertTrue(ambiguous.requiresClarification)
        }
    }

    @Test
    fun systemCommandDistinction_lockScreenVsShowPowerMenuAndAmbiguousPhoneOff() {
        runBlocking {
            val lockPhone = interpreter.interpretFromDatabase("Lock my phone")
            assertTrue(lockPhone is InterpretationResult.ConfirmedMatch)
            assertEquals("LOCK_SCREEN", (lockPhone as InterpretationResult.ConfirmedMatch).match.intentId)
            assertFalse(lockPhone.match.requiresConfirmation)

            val turnOffScreen = interpreter.interpretFromDatabase("Turn off the screen")
            assertTrue(turnOffScreen is InterpretationResult.ConfirmedMatch)
            assertEquals("LOCK_SCREEN", (turnOffScreen as InterpretationResult.ConfirmedMatch).match.intentId)

            val powerOff = interpreter.interpretFromDatabase("Power off the phone")
            assertTrue(powerOff is InterpretationResult.ConfirmedMatch)
            assertEquals("SHOW_POWER_MENU", (powerOff as InterpretationResult.ConfirmedMatch).match.intentId)
            assertTrue(powerOff.match.requiresConfirmation)

            val shutDown = interpreter.interpretFromDatabase("Shut down the phone")
            assertTrue(shutDown is InterpretationResult.ConfirmedMatch)
            assertEquals("SHOW_POWER_MENU", (shutDown as InterpretationResult.ConfirmedMatch).match.intentId)
            assertTrue(shutDown.match.requiresConfirmation)

            // Ambiguous "Turn off the phone" must NEVER silently confirm LOCK_SCREEN
            val ambiguous = interpreter.interpretFromDatabase("Turn off the phone")
            assertFalse(
                "Turn off the phone must never auto-confirm LOCK_SCREEN",
                ambiguous is InterpretationResult.ConfirmedMatch,
            )
            assertTrue(ambiguous is InterpretationResult.Ambiguous)
            val candidates = (ambiguous as InterpretationResult.Ambiguous).candidates
            assertEquals("SHOW_POWER_MENU", candidates.first().intentId)
            assertTrue(candidates.first().requiresConfirmation)
        }
    }

    @Test
    fun dynamicOpenApp_extractsUnregisteredAppAndRejectsCloseRequests() {
        runBlocking {
            val whatsapp = interpreter.interpretFromDatabase("Open WhatsApp")
            assertTrue(whatsapp is InterpretationResult.DynamicIntent)
            val dynamic = whatsapp as InterpretationResult.DynamicIntent
            assertEquals(CommandActionType.OPEN_APP, dynamic.actionType)
            assertEquals("WhatsApp", dynamic.requestedAppName)
            assertEquals(DynamicResolutionStatus.NOT_RESOLVED, dynamic.resolutionStatus)

            val telegram = interpreter.interpretFromDatabase("Launch Telegram")
            assertTrue(telegram is InterpretationResult.DynamicIntent)
            assertEquals("Telegram", (telegram as InterpretationResult.DynamicIntent).requestedAppName)

            val turnOffSpotify = interpreter.interpretFromDatabase("Turn off Spotify")
            assertTrue(turnOffSpotify is InterpretationResult.NoMatch)

            val closeWhatsApp = interpreter.interpretFromDatabase("Close WhatsApp")
            assertTrue(closeWhatsApp is InterpretationResult.NoMatch)
        }
    }

    @Test
    fun blankInputAndDatabaseFailure_areHandledSafely() {
        runBlocking {
            val blank = interpreter.interpretFromDatabase("   !!!  ")
            assertTrue(blank is InterpretationResult.InvalidInput)

            val wakeOnly = interpreter.interpretFromDatabase("Jarvis,")
            assertTrue(wakeOnly is InterpretationResult.InvalidInput)

            val failingRepo = object : CommandRepository {
                override fun observeCommands(query: String, category: CommandCategory?): Flow<List<CommandItem>> =
                    flow { throw IllegalStateException("Simulated SQLite read failure") }
                override fun observeCommandById(commandId: Long): Flow<CommandItem?> = flow { emit(null) }
                override fun observeSummary(): Flow<CommandSummary> = flow { emit(CommandSummary()) }
                override suspend fun ensureSeeded() = Unit
                override suspend fun getCommandByIntentId(intentId: String): CommandItem? = null
                override suspend fun saveCommand(draft: CommandDraft): CommandOperationResult =
                    CommandOperationResult.Failure("Not supported")
                override suspend fun setCommandEnabled(commandId: Long, enabled: Boolean): CommandOperationResult =
                    CommandOperationResult.Failure("Not supported")
                override suspend fun deleteCommand(commandId: Long): CommandOperationResult =
                    CommandOperationResult.Failure("Not supported")
            }

            val failingInterpreter = CommandInterpreter(failingRepo)
            val result = failingInterpreter.interpretFromDatabase("Open Spotify")
            assertTrue(result is InterpretationResult.NoMatch)
            assertNotNull((result as InterpretationResult.NoMatch).explanation)
            assertTrue(result.explanation.contains("Unable to read local command database"))
        }
    }

    @Test
    fun originalSeedCounts_remainExactIntact() {
        runBlocking {
            val summary = repository.observeSummary().first()
            assertEquals(6, summary.totalCommands)
            assertEquals(26, summary.totalAliases)
        }
    }
}
