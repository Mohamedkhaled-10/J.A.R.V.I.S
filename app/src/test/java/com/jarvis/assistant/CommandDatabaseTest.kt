package com.jarvis.assistant

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.core.common.AliasNormalizer
import com.jarvis.assistant.data.database.JarvisDatabase
import com.jarvis.assistant.data.repository.CommandRepositoryImpl
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandDraft
import com.jarvis.assistant.domain.model.CommandOperationResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommandDatabaseTest {

    private lateinit var context: Context
    private lateinit var database: JarvisDatabase
    private lateinit var repository: CommandRepositoryImpl
    private var fakeTime = 1_700_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = CommandRepositoryImpl(database, clock = { fakeTime++ })
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun aliasNormalization_trimsLowercasesAndCollapsesSpaces() {
        assertEquals("open the spotify", AliasNormalizer.normalize("   Open   the   SPOTIFY  "))
        assertEquals("lock my phone", AliasNormalizer.normalize("\tLock\n  MY  Phone "))
        assertEquals("", AliasNormalizer.normalize("   \t   "))
        assertFalse(AliasNormalizer.isValidAlias("   "))
        assertTrue(AliasNormalizer.isValidAlias("Go home"))
        assertTrue(AliasNormalizer.isValidIntentId("OPEN_CAMERA"))
        assertFalse(AliasNormalizer.isValidIntentId("123_BAD"))
        assertFalse(AliasNormalizer.isValidIntentId("bad space"))
    }

    @Test
    fun initialSeeding_isIdempotentAndSeedsExactCounts() = runBlocking {
        repository.ensureSeeded()
        repository.ensureSeeded()
        repository.ensureSeeded()

        val summary = repository.observeSummary().first()
        assertEquals(6, summary.totalCommands)
        assertEquals(26, summary.totalAliases)
        assertEquals(6, summary.enabledCommands)
        assertEquals(0, summary.disabledCommands)
    }

    @Test
    fun lockScreenAndShowPowerMenu_haveStrictSemanticDistinction() = runBlocking {
        repository.ensureSeeded()
        val lock = repository.getCommandByIntentId("LOCK_SCREEN")
        val power = repository.getCommandByIntentId("SHOW_POWER_MENU")

        assertNotNull(lock)
        assertNotNull(power)
        assertEquals(CommandActionType.LOCK_SCREEN, lock!!.actionType)
        assertEquals(CommandActionType.SHOW_POWER_MENU, power!!.actionType)
        assertFalse(lock.requiresConfirmation)
        assertTrue(power.requiresConfirmation)

        val lockAliases = lock.aliases.map { it.normalizedPhrase }.toSet()
        val powerAliases = power.aliases.map { it.normalizedPhrase }.toSet()
        assertTrue(
            "LOCK_SCREEN and SHOW_POWER_MENU aliases must never overlap",
            lockAliases.intersect(powerAliases).isEmpty(),
        )
    }

    @Test
    fun commandCreation_editingAndCascadeDeletion_workAtomically() = runBlocking {
        repository.ensureSeeded()

        // Create custom command
        val createResult = repository.saveCommand(
            CommandDraft(
                intentId = "OPEN_CAMERA",
                displayName = "Open Camera",
                description = "Custom local test command",
                category = CommandCategory.APPLICATION,
                actionType = CommandActionType.OPEN_APP,
                targetAppName = "Camera",
                targetPackageName = "com.android.camera",
                isEnabled = true,
                requiresConfirmation = false,
                aliases = listOf("Open Camera", "  Launch   the camera "),
            ),
        )
        assertTrue(createResult is CommandOperationResult.Success)
        val createdId = (createResult as CommandOperationResult.Success).commandId

        val created = repository.observeCommandById(createdId).first()
        assertNotNull(created)
        assertEquals(2, created!!.aliases.size)
        assertEquals("launch the camera", created.aliases[1].normalizedPhrase)
        assertFalse(created.isBuiltIn)

        // Edit custom command
        val editResult = repository.saveCommand(
            CommandDraft(
                id = createdId,
                intentId = "OPEN_CAMERA",
                displayName = "Launch Camera",
                description = "Updated description",
                category = CommandCategory.MEDIA,
                actionType = CommandActionType.CUSTOM,
                targetAppName = "Camera",
                targetPackageName = "com.android.camera",
                isEnabled = true,
                requiresConfirmation = true,
                aliases = listOf("Take a photo", "Camera mode"),
            ),
        )
        assertTrue(editResult is CommandOperationResult.Success)
        val edited = repository.observeCommandById(createdId).first()!!
        assertEquals("Launch Camera", edited.displayName)
        assertEquals(CommandCategory.MEDIA, edited.category)
        assertTrue(edited.requiresConfirmation)
        assertTrue(edited.updatedAt > edited.createdAt)
        assertEquals(listOf("take a photo", "camera mode"), edited.aliases.map { it.normalizedPhrase })

        // Verify foreign key cascade delete cleans up child aliases
        val deleteResult = repository.deleteCommand(createdId)
        assertTrue(deleteResult is CommandOperationResult.Success)
        assertNull(repository.observeCommandById(createdId).first())
        assertTrue(database.aliasDao().getAliasesForCommand(createdId).isEmpty())
        assertEquals(26, repository.observeSummary().first().totalAliases)
    }

    @Test
    fun duplicateAliasesAndIntentIds_areRejectedWithoutPartialWrites() = runBlocking {
        repository.ensureSeeded()

        // Duplicate intent ID
        val dupIntent = repository.saveCommand(
            CommandDraft(
                intentId = "OPEN_SPOTIFY",
                displayName = "Spotify Clone",
                description = "",
                category = CommandCategory.APPLICATION,
                actionType = CommandActionType.OPEN_APP,
                targetAppName = "Spotify",
                targetPackageName = "com.spotify.music",
                isEnabled = true,
                requiresConfirmation = false,
                aliases = listOf("Play spotify app"),
            ),
        )
        assertTrue(dupIntent is CommandOperationResult.ValidationError)

        // Duplicate alias across different commands (case + spacing differences)
        val dupCrossCommandAlias = repository.saveCommand(
            CommandDraft(
                intentId = "PLAY_MUSIC",
                displayName = "Play Music",
                description = "",
                category = CommandCategory.MEDIA,
                actionType = CommandActionType.MEDIA_PLAY_PAUSE,
                targetAppName = null,
                targetPackageName = null,
                isEnabled = true,
                requiresConfirmation = false,
                aliases = listOf("Unique phrase", "  OPEN   the   spotify "),
            ),
        )
        assertTrue(dupCrossCommandAlias is CommandOperationResult.ValidationError)
        // Confirm no partial record persisted
        assertNull(repository.getCommandByIntentId("PLAY_MUSIC"))
        assertNull(database.aliasDao().findByNormalizedPhrase("unique phrase"))

        // Duplicate alias within same command
        val dupIntraCommandAlias = repository.saveCommand(
            CommandDraft(
                intentId = "CUSTOM_ONE",
                displayName = "Custom One",
                description = "",
                category = CommandCategory.GENERAL,
                actionType = CommandActionType.CUSTOM,
                targetAppName = null,
                targetPackageName = null,
                isEnabled = true,
                requiresConfirmation = false,
                aliases = listOf("Start timer", "  start   TIMER "),
            ),
        )
        assertTrue(dupIntraCommandAlias is CommandOperationResult.ValidationError)

        // Empty alias rejected
        val emptyAlias = repository.saveCommand(
            CommandDraft(
                intentId = "CUSTOM_EMPTY",
                displayName = "Empty Alias Test",
                description = "",
                category = CommandCategory.GENERAL,
                actionType = CommandActionType.CUSTOM,
                targetAppName = null,
                targetPackageName = null,
                isEnabled = true,
                requiresConfirmation = false,
                aliases = listOf("   "),
            ),
        )
        assertTrue(emptyAlias is CommandOperationResult.ValidationError)
    }

    @Test
    fun builtInCommands_cannotBeDeleted_butCanBeDisabled() = runBlocking {
        repository.ensureSeeded()
        val spotify = repository.getCommandByIntentId("OPEN_SPOTIFY")!!

        val deleteResult = repository.deleteCommand(spotify.id)
        assertTrue(deleteResult is CommandOperationResult.ValidationError)
        assertNotNull(repository.getCommandByIntentId("OPEN_SPOTIFY"))

        val disableResult = repository.setCommandEnabled(spotify.id, false)
        assertTrue(disableResult is CommandOperationResult.Success)
        val updated = repository.getCommandByIntentId("OPEN_SPOTIFY")!!
        assertFalse(updated.isEnabled)

        val summary = repository.observeSummary().first()
        assertEquals(5, summary.enabledCommands)
        assertEquals(1, summary.disabledCommands)

        // Re-seeding must not re-enable or overwrite user preference
        repository.ensureSeeded()
        assertFalse(repository.getCommandByIntentId("OPEN_SPOTIFY")!!.isEnabled)
    }

    @Test
    fun categoryFilteringAndAliasSearch_returnExactMatches() = runBlocking {
        repository.ensureSeeded()

        val systemCommands = repository.observeCommands(category = CommandCategory.SYSTEM).first()
        val appCommands = repository.observeCommands(category = CommandCategory.APPLICATION).first()
        val mediaCommands = repository.observeCommands(category = CommandCategory.MEDIA).first()
        val generalCommands = repository.observeCommands(category = CommandCategory.GENERAL).first()

        assertEquals(3, systemCommands.size)
        assertEquals(3, appCommands.size)
        assertEquals(0, mediaCommands.size)
        assertEquals(0, generalCommands.size)

        // Search by alias phrases
        val byAliasLock = repository.observeCommands(query = "turn off the screen").first()
        assertEquals(listOf("LOCK_SCREEN"), byAliasLock.map { it.intentId })

        val byAliasPower = repository.observeCommands(query = "shut down").first()
        assertEquals(listOf("SHOW_POWER_MENU"), byAliasPower.map { it.intentId })

        val byAliasApp = repository.observeCommands(query = "launch youtube").first()
        assertEquals(listOf("OPEN_YOUTUBE"), byAliasApp.map { it.intentId })

        // Search by intent ID
        val byIntent = repository.observeCommands(query = "RETURN_HOME").first()
        assertEquals(listOf("RETURN_HOME"), byIntent.map { it.intentId })
    }

    @Test
    fun diskBackedDatabase_persistsAcrossCloseAndReopen() {
        runBlocking {
        val dbName = "jarvis_persistence_test.db"
        context.deleteDatabase(dbName)

        var diskDb = Room.databaseBuilder(context, JarvisDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        var diskRepo = CommandRepositoryImpl(diskDb, clock = { fakeTime++ })
        diskRepo.ensureSeeded()
        diskRepo.saveCommand(
            CommandDraft(
                intentId = "CUSTOM_PLAY_PAUSE",
                displayName = "Toggle Media",
                description = "Persistent media command",
                category = CommandCategory.MEDIA,
                actionType = CommandActionType.MEDIA_PLAY_PAUSE,
                targetAppName = null,
                targetPackageName = null,
                isEnabled = true,
                requiresConfirmation = false,
                aliases = listOf("Pause the music", "Resume playback"),
            ),
        )
        val lock = diskRepo.getCommandByIntentId("LOCK_SCREEN")!!
        diskRepo.setCommandEnabled(lock.id, false)
        diskDb.close()

        // Reopen fresh instance against the same SQLite file
        diskDb = Room.databaseBuilder(context, JarvisDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        diskRepo = CommandRepositoryImpl(diskDb, clock = { fakeTime++ })
        diskRepo.ensureSeeded()

        val summary = diskRepo.observeSummary().first()
        assertEquals(7, summary.totalCommands)
        assertEquals(28, summary.totalAliases)
        assertEquals(6, summary.enabledCommands)
        assertEquals(1, summary.disabledCommands)
        assertNotNull(diskRepo.getCommandByIntentId("CUSTOM_PLAY_PAUSE"))
        assertFalse(diskRepo.getCommandByIntentId("LOCK_SCREEN")!!.isEnabled)

        diskDb.close()
        context.deleteDatabase(dbName)
        }
    }
}
