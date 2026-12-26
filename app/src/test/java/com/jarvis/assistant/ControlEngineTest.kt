package com.jarvis.assistant

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.database.JarvisDatabase
import com.jarvis.assistant.data.execution.ExecutionHistoryRepositoryImpl
import com.jarvis.assistant.data.repository.CommandRepositoryImpl
import com.jarvis.assistant.device.accessibility.AccessibilityServiceState
import com.jarvis.assistant.device.apps.AppLaunchOutcome
import com.jarvis.assistant.device.apps.AppResolutionResult
import com.jarvis.assistant.device.apps.InstalledAppModel
import com.jarvis.assistant.device.control.ActionConfirmationHandler
import com.jarvis.assistant.device.control.CommandExecutionCoordinator
import com.jarvis.assistant.device.control.ControlCapabilitiesSnapshot
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.DeviceActionExecutor
import com.jarvis.assistant.device.control.ExecutionSource
import com.jarvis.assistant.domain.interpreter.CommandInterpreter
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandDraft
import com.jarvis.assistant.domain.model.CommandOperationResult
import com.jarvis.assistant.domain.model.InterpretationResult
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
class ControlEngineTest {

    private lateinit var database: JarvisDatabase
    private lateinit var commandRepository: CommandRepositoryImpl
    private lateinit var historyRepository: ExecutionHistoryRepositoryImpl
    private lateinit var interpreter: CommandInterpreter
    private lateinit var fakeExecutor: FakeDeviceActionExecutor
    private lateinit var coordinator: CommandExecutionCoordinator

    private var fakeTime = 1_760_000_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        commandRepository = CommandRepositoryImpl(database)
        historyRepository = ExecutionHistoryRepositoryImpl(database)
        interpreter = CommandInterpreter(commandRepository)
        fakeExecutor = FakeDeviceActionExecutor()
        coordinator = CommandExecutionCoordinator(
            commandRepository = commandRepository,
            deviceExecutor = fakeExecutor,
            historyRepository = historyRepository,
            confirmationHandler = ActionConfirmationHandler(),
            clock = { fakeTime++ },
        )
        runBlocking { commandRepository.ensureSeeded() }
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun openApp_withValidTargetPackage_launchesAndRecordsSuccess() {
        runBlocking {
            val spotify = InstalledAppModel("com.spotify.music", "Spotify", "spotify")
            fakeExecutor.resolveResult = AppResolutionResult.Resolved(spotify)
            fakeExecutor.launchOutcome = AppLaunchOutcome(ControlResultStatus.SUCCESS, "Opened Spotify.")

            val interp = interpreter.interpretFromDatabase("Open Spotify")
            val result = coordinator.execute(interp, source = ExecutionSource.TEXT_TEST)

            assertEquals(ControlResultStatus.SUCCESS, result.status)
            assertEquals(listOf("com.spotify.music"), fakeExecutor.launchedPackages)

            val history = historyRepository.observeHistory().first()
            assertEquals(1, history.size)
            assertEquals(ControlResultStatus.SUCCESS, history.first().status)
            assertEquals(ExecutionSource.TEXT_TEST, history.first().source)
            assertNull(history.first().errorExplanation)
        }
    }

    @Test
    fun openApp_withMissingApp_returnsAppNotInstalledAndPersistsFailure() {
        runBlocking {
            fakeExecutor.resolveResult = AppResolutionResult.NotInstalled("WhatsApp")
            val interp = interpreter.interpretFromDatabase("Open WhatsApp")
            assertTrue(interp is InterpretationResult.DynamicIntent)

            val result = coordinator.execute(interp)
            assertEquals(ControlResultStatus.APP_NOT_INSTALLED, result.status)
            assertTrue(fakeExecutor.launchedPackages.isEmpty())

            val history = historyRepository.observeHistory().first()
            assertEquals(1, history.size)
            assertEquals(ControlResultStatus.APP_NOT_INSTALLED, history.first().status)
            assertNotNull(history.first().errorExplanation)
        }
    }

    @Test
    fun openApp_withAmbiguousAppName_returnsAmbiguousAppAndDoesNotLaunch() {
        runBlocking {
            val candidates = listOf(
                InstalledAppModel("com.example.cam1", "Camera", "camera"),
                InstalledAppModel("com.example.cam2", "Camera Pro", "camera pro"),
            )
            fakeExecutor.resolveResult = AppResolutionResult.Ambiguous("Camera", candidates)

            val interp = interpreter.interpretFromDatabase("Open Camera")
            val result = coordinator.execute(interp)

            assertEquals(ControlResultStatus.AMBIGUOUS_APP, result.status)
            assertEquals(2, result.ambiguousApps.size)
            assertTrue(fakeExecutor.launchedPackages.isEmpty())
        }
    }

    @Test
    fun openApp_withInvalidPackage_returnsAppNotInstalled() {
        runBlocking {
            fakeExecutor.resolveResult = AppResolutionResult.InvalidPackage("not-a-valid-package")
            val interp = interpreter.interpretFromDatabase("Open Spotify")
            val result = coordinator.execute(interp)

            assertEquals(ControlResultStatus.APP_NOT_INSTALLED, result.status)
            assertTrue(fakeExecutor.launchedPackages.isEmpty())
        }
    }

    @Test
    fun globalActions_returnHomeLockScreenAndPowerMenuDispatch() {
        runBlocking {
            val homeResult = coordinator.execute(interpreter.interpretFromDatabase("Go home"))
            assertEquals(ControlResultStatus.SUCCESS, homeResult.status)

            val lockResult = coordinator.execute(interpreter.interpretFromDatabase("Lock my screen"))
            assertEquals(ControlResultStatus.SUCCESS, lockResult.status)

            // SHOW_POWER_MENU requires explicit confirmation
            val powerUnconfirmed = coordinator.execute(
                interpreter.interpretFromDatabase("Show the power menu"),
                confirmedByUser = false,
            )
            assertEquals(ControlResultStatus.CONFIRMATION_REQUIRED, powerUnconfirmed.status)
            assertFalse(fakeExecutor.globalActionsInvoked.contains(CommandActionType.SHOW_POWER_MENU))

            // After confirmation, dispatches SHOW_POWER_MENU and reports honest power menu message
            val powerConfirmed = coordinator.execute(
                interpreter.interpretFromDatabase("Show the power menu"),
                confirmedByUser = true,
            )
            assertEquals(ControlResultStatus.SUCCESS, powerConfirmed.status)
            assertEquals("The Android power menu is now open.", powerConfirmed.explanation)
            assertFalse(powerConfirmed.explanation.contains("shut down", ignoreCase = true))

            assertEquals(
                listOf(
                    CommandActionType.RETURN_HOME,
                    CommandActionType.LOCK_SCREEN,
                    CommandActionType.SHOW_POWER_MENU,
                ),
                fakeExecutor.globalActionsInvoked,
            )
        }
    }

    @Test
    fun mediaPlayPause_enforcesApi36Compatibility() {
        runBlocking {
            commandRepository.saveCommand(
                CommandDraft(
                    intentId = "MEDIA_TOGGLE",
                    displayName = "Toggle Media",
                    description = "Play or pause media",
                    category = CommandCategory.MEDIA,
                    actionType = CommandActionType.MEDIA_PLAY_PAUSE,
                    targetAppName = null,
                    targetPackageName = null,
                    isEnabled = true,
                    requiresConfirmation = false,
                    aliases = listOf("pause music"),
                ),
            )
            fakeExecutor.globalActionResponse =
                ControlResultStatus.UNSUPPORTED_API to "Media Play / Pause requires Android API 36 or higher (current API 35)."

            val result = coordinator.execute(interpreter.interpretFromDatabase("pause music"))
            assertEquals(ControlResultStatus.UNSUPPORTED_API, result.status)

            fakeExecutor.globalActionResponse =
                ControlResultStatus.SUCCESS to "Media play/pause global action sent."
            val api36Result = coordinator.execute(interpreter.interpretFromDatabase("pause music"))
            assertEquals(ControlResultStatus.SUCCESS, api36Result.status)
        }
    }

    @Test
    fun safetyGuards_rejectDisabledUnknownAmbiguousFuzzyAndCustomCommands() {
        runBlocking {
            // Disabled command reloaded fresh from Room even with stale ConfirmedMatch
            val spotifyCmd = commandRepository.getCommandByIntentId("OPEN_SPOTIFY")!!
            val staleConfirmed = interpreter.interpretFromDatabase("Open Spotify")
            commandRepository.setCommandEnabled(spotifyCmd.id, false)

            val disabledResult = coordinator.execute(staleConfirmed)
            assertEquals(ControlResultStatus.COMMAND_DISABLED, disabledResult.status)

            // Unknown command (must not match dynamic OPEN_APP pattern)
            val unknownResult = coordinator.execute(interpreter.interpretFromDatabase("Do a backflip across Mars"))
            assertEquals(ControlResultStatus.COMMAND_NOT_FOUND, unknownResult.status)

            // Ambiguous interpretation ("turn off the phone")
            val ambiguousResult = coordinator.execute(interpreter.interpretFromDatabase("Turn off the phone"))
            assertEquals(ControlResultStatus.CONFIRMATION_REQUIRED, ambiguousResult.status)

            // Fuzzy suggestion ("Open Spotfy")
            commandRepository.setCommandEnabled(spotifyCmd.id, true)
            val fuzzyResult = coordinator.execute(interpreter.interpretFromDatabase("Open Spotfy"))
            assertEquals(ControlResultStatus.CONFIRMATION_REQUIRED, fuzzyResult.status)

            // CUSTOM command returns UNSUPPORTED_ACTION
            commandRepository.saveCommand(
                CommandDraft(
                    intentId = "CUSTOM_WAVE",
                    displayName = "Custom Wave",
                    description = "Placeholder",
                    category = CommandCategory.GENERAL,
                    actionType = CommandActionType.CUSTOM,
                    targetAppName = null,
                    targetPackageName = null,
                    isEnabled = true,
                    requiresConfirmation = false,
                    aliases = listOf("run custom wave"),
                ),
            )
            val customResult = coordinator.execute(interpreter.interpretFromDatabase("run custom wave"))
            assertEquals(ControlResultStatus.UNSUPPORTED_ACTION, customResult.status)
            assertTrue(fakeExecutor.launchedPackages.isEmpty())
            assertTrue(fakeExecutor.globalActionsInvoked.isEmpty())
        }
    }

    @Test
    fun accessibilityStates_andGlobalActionFalse_neverReportSuccess() {
        runBlocking {
            // Disconnected
            fakeExecutor.globalActionResponse =
                ControlResultStatus.SERVICE_NOT_CONNECTED to "Accessibility Service is enabled but disconnected."
            val disconnected = coordinator.execute(interpreter.interpretFromDatabase("Go home"))
            assertEquals(ControlResultStatus.SERVICE_NOT_CONNECTED, disconnected.status)

            // Disabled
            fakeExecutor.globalActionResponse =
                ControlResultStatus.SERVICE_DISABLED to "Accessibility Service is disabled."
            val disabled = coordinator.execute(interpreter.interpretFromDatabase("Go home"))
            assertEquals(ControlResultStatus.SERVICE_DISABLED, disabled.status)

            // performGlobalAction returning false
            fakeExecutor.globalActionResponse =
                ControlResultStatus.EXECUTION_FAILED to "Android declined global action Return Home (performGlobalAction returned false)."
            val failed = coordinator.execute(interpreter.interpretFromDatabase("Go home"))
            assertEquals(ControlResultStatus.EXECUTION_FAILED, failed.status)
        }
    }

    @Test
    fun backgroundLaunchRestriction_returnsNeedsForegroundInteraction() {
        runBlocking {
            fakeExecutor.resolveResult = AppResolutionResult.Resolved(
                InstalledAppModel("com.spotify.music", "Spotify", "spotify"),
            )
            fakeExecutor.launchOutcome = AppLaunchOutcome(
                ControlResultStatus.NEEDS_FOREGROUND_INTERACTION,
                "Android blocked background activity launch.",
            )
            val result = coordinator.execute(interpreter.interpretFromDatabase("Open Spotify"))
            assertEquals(ControlResultStatus.NEEDS_FOREGROUND_INTERACTION, result.status)

            val persisted = historyRepository.observeHistory(ControlResultStatus.NEEDS_FOREGROUND_INTERACTION).first()
            assertEquals(1, persisted.size)
            assertEquals("Android blocked background activity launch.", persisted.first().errorExplanation)
        }
    }

    @Test
    fun confirmationPrompt_forPowerMenu_usesRequiredCopyAndBlocksWhenCancelled() {
        runBlocking {
            val handler = ActionConfirmationHandler()
            assertTrue(handler.requiresConfirmation(CommandActionType.SHOW_POWER_MENU, false))
            val prompt = handler.buildPrompt(CommandActionType.SHOW_POWER_MENU, "Show Power Menu")
            assertEquals("Sir, do you want me to open the Android power menu?", prompt.message)

            // Cancelled confirmation never writes a success record or calls executor
            val pending = coordinator.execute(
                interpreter.interpretFromDatabase("Power off the phone"),
                confirmedByUser = false,
            )
            assertEquals(ControlResultStatus.CONFIRMATION_REQUIRED, pending.status)
            assertTrue(fakeExecutor.globalActionsInvoked.isEmpty())
            assertTrue(historyRepository.observeHistory().first().isEmpty())
        }
    }

    @Test
    fun deletedCommand_afterInterpretation_returnsCommandNotFound() {
        runBlocking {
            val saved = commandRepository.saveCommand(
                CommandDraft(
                    intentId = "TEMP_APP",
                    displayName = "Temp App",
                    description = "",
                    category = CommandCategory.APPLICATION,
                    actionType = CommandActionType.OPEN_APP,
                    targetAppName = "Temp",
                    targetPackageName = "com.example.temp",
                    isEnabled = true,
                    requiresConfirmation = false,
                    aliases = listOf("open temp app"),
                ),
            ) as CommandOperationResult.Success
            val staleMatch = interpreter.interpretFromDatabase("open temp app")
            commandRepository.deleteCommand(saved.commandId)

            val result = coordinator.execute(staleMatch)
            assertEquals(ControlResultStatus.COMMAND_NOT_FOUND, result.status)
        }
    }

    private class FakeDeviceActionExecutor : DeviceActionExecutor {
        var serviceState: AccessibilityServiceState = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
        var resolveResult: AppResolutionResult = AppResolutionResult.NotInstalled("")
        var launchOutcome: AppLaunchOutcome = AppLaunchOutcome(ControlResultStatus.SUCCESS, "Launched.")
        var globalActionResponse: Pair<ControlResultStatus, String>? = null
        val launchedPackages = mutableListOf<String>()
        val globalActionsInvoked = mutableListOf<CommandActionType>()

        override fun getCapabilities(): ControlCapabilitiesSnapshot =
            ControlCapabilitiesSnapshot(accessibilityState = serviceState, apiLevel = 36)

        override fun refreshCapabilities(): ControlCapabilitiesSnapshot = getCapabilities()

        override fun getAccessibilityState(): AccessibilityServiceState = serviceState

        override fun resolveApp(targetPackageName: String?, targetAppName: String?): AppResolutionResult =
            resolveResult

        override fun launchApp(app: InstalledAppModel): AppLaunchOutcome {
            if (launchOutcome.status == ControlResultStatus.SUCCESS) {
                launchedPackages.add(app.packageName)
            }
            return launchOutcome
        }

        override fun executeGlobalAction(actionType: CommandActionType): Pair<ControlResultStatus, String> {
            globalActionResponse?.let { return it }
            globalActionsInvoked.add(actionType)
            return when (actionType) {
                CommandActionType.SHOW_POWER_MENU -> ControlResultStatus.SUCCESS to "The Android power menu is now open."
                CommandActionType.RETURN_HOME -> ControlResultStatus.SUCCESS to "Returned to the Android home screen."
                CommandActionType.LOCK_SCREEN -> ControlResultStatus.SUCCESS to "Screen locked."
                CommandActionType.MEDIA_PLAY_PAUSE -> ControlResultStatus.SUCCESS to "Media play/pause global action sent."
                else -> ControlResultStatus.UNSUPPORTED_ACTION to "Unsupported action."
            }
        }
    }
}
