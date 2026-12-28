package com.jarvis.assistant.companion.voice

import com.jarvis.assistant.companion.audio.AudioRouteMonitor
import com.jarvis.assistant.companion.media.MediaSessionControlManager
import com.jarvis.assistant.companion.mode.AssistantUsageMode
import com.jarvis.assistant.companion.mode.AssistantUsageModeManager
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import com.jarvis.assistant.notifications.voice.NotificationCommandMatchers
import com.jarvis.assistant.notifications.voice.NotificationVoiceQueryHandler
import com.jarvis.assistant.speech.farfield.FarFieldSettingsRepository
import com.jarvis.assistant.weather.ClothingAdviceEngine
import com.jarvis.assistant.weather.MorningBriefingGenerator
import com.jarvis.assistant.weather.SavedLocationType
import com.jarvis.assistant.weather.WeatherFetchResult
import com.jarvis.assistant.weather.WeatherRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CompanionCommandResponse(
    val spokenText: String,
    val statusSummary: String,
    val enterStandbyAfter: Boolean = false,
    val stopListeningForDiscreet: Boolean = false,
    val requestOpenAccuracyLab: Boolean = false,
)

/**
 * Executes matched Phase 11 voice queries (weather briefing, usage modes, MediaSession controls,
 * and diagnostic status) offline or via isolated [WeatherRepository].
 */
class CompanionVoiceCommandHandler(
    private val weatherRepository: WeatherRepository? = null,
    private val usageModeManager: AssistantUsageModeManager? = null,
    private val audioRouteMonitor: AudioRouteMonitor? = null,
    private val mediaControlManager: MediaSessionControlManager? = null,
    private val farFieldSettingsRepository: FarFieldSettingsRepository? = null,
    private val notificationPreferencesRepository: NotificationPreferencesRepository? = null,
    private val notificationVoiceQueryHandler: NotificationVoiceQueryHandler? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val isUiVisibleProvider: () -> Boolean = { true },
) {
    private val _openVoiceAccuracyLabRequestCount = MutableStateFlow(0)
    val openVoiceAccuracyLabRequestCount: StateFlow<Int> = _openVoiceAccuracyLabRequestCount.asStateFlow()

    private val _pendingOpenVoiceAccuracyLab = MutableStateFlow(false)
    val pendingOpenVoiceAccuracyLab: StateFlow<Boolean> = _pendingOpenVoiceAccuracyLab.asStateFlow()

    fun acknowledgeOpenVoiceAccuracyLabRequest() {
        _pendingOpenVoiceAccuracyLab.value = false
    }

    suspend fun handle(command: CompanionVoiceCommand): CompanionCommandResponse = when (command) {
        CompanionVoiceCommand.MorningBriefing -> handleMorningBriefing()
        CompanionVoiceCommand.WeatherHome -> handleWeatherForLocation(SavedLocationType.HOME)
        CompanionVoiceCommand.WeatherUniversity -> handleWeatherForLocation(SavedLocationType.UNIVERSITY)
        CompanionVoiceCommand.ClothingAdvice -> handleClothingAdvice()
        CompanionVoiceCommand.CommuteRain -> handleCommuteRain()
        CompanionVoiceCommand.MorningTemperature -> handleMorningTemp()

        is CompanionVoiceCommand.SwitchMode -> handleSwitchMode(command.mode)
        CompanionVoiceCommand.ResumeListening -> handleResumeListening()
        CompanionVoiceCommand.CurrentModeStatus -> handleCurrentModeStatus()

        CompanionVoiceCommand.PauseMusic -> handleMedia(mediaControlManager?.pauseMusic())
        CompanionVoiceCommand.ResumeMusic -> handleMedia(mediaControlManager?.playMusic())
        CompanionVoiceCommand.NextTrack -> handleMedia(mediaControlManager?.nextTrack())
        CompanionVoiceCommand.PreviousTrack -> handleMedia(mediaControlManager?.previousTrack())
        CompanionVoiceCommand.WhatIsPlaying -> handleMedia(mediaControlManager?.whatIsPlaying())
        CompanionVoiceCommand.VolumeUp -> handleMedia(mediaControlManager?.volumeUp())
        CompanionVoiceCommand.VolumeDown -> handleMedia(mediaControlManager?.volumeDown())

        CompanionVoiceCommand.StartVoiceAccuracyTest -> {
            _openVoiceAccuracyLabRequestCount.value += 1
            _pendingOpenVoiceAccuracyLab.value = true
            val uiVisible = try {
                isUiVisibleProvider()
            } catch (_: Throwable) {
                false
            }
            val spoken = if (uiVisible) {
                "Opening the Voice Accuracy Lab. Recording will not start automatically."
            } else {
                "Voice Accuracy Lab request saved. Open J.A.R.V.I.S to view the diagnostic screen — recording will not start automatically."
            }
            val summary = if (uiVisible) {
                "Opening Voice Accuracy Lab (manual start only)."
            } else {
                "Voice Accuracy Lab queued until J.A.R.V.I.S is open."
            }
            CompanionCommandResponse(
                spokenText = spoken,
                statusSummary = summary,
                requestOpenAccuracyLab = true,
            )
        }
        CompanionVoiceCommand.ShowMicrophoneStatus -> handleMicrophoneStatus()
    }

    private suspend fun handleMorningBriefing(): CompanionCommandResponse {
        val repo = weatherRepository ?: return CompanionCommandResponse(
            spokenText = "Weather service is not configured yet, sir.",
            statusSummary = "Weather unavailable",
        )
        val locations = repo.current().locations
        val reminderType = repo.current().reminderSettings.locationType
        val targetType = when {
            locations.containsKey(reminderType) -> reminderType
            locations.containsKey(SavedLocationType.HOME) -> SavedLocationType.HOME
            else -> SavedLocationType.UNIVERSITY
        }
        val savedLocation = locations[targetType]
        val weatherResult = if (savedLocation != null) {
            repo.getWeather(targetType, forceNetwork = false)
        } else {
            null
        }
        val mode = usageModeManager?.currentSettings()?.activeMode ?: AssistantUsageMode.HOME
        val recentNotifNote = buildRecentNotifHeadlineIfAllowed().orEmpty()

        val briefing = MorningBriefingGenerator.build(
            weatherResult = weatherResult,
            locationType = targetType,
            savedLocation = savedLocation,
            unreadNotificationCount = 0,
            notificationSummaryText = recentNotifNote,
            activeModeLabel = mode.shortLabel,
            nowMs = clockMs(),
        )
        val spoken = MorningBriefingGenerator.formatSpokenBriefing(briefing)
        return CompanionCommandResponse(
            spokenText = spoken,
            statusSummary = briefing.weatherSummaryLine,
        )
    }

    private suspend fun buildRecentNotifHeadlineIfAllowed(): String? {
        val prefs = notificationPreferencesRepository?.currentGlobalSettings() ?: return null
        if (!prefs.masterEnabled || !prefs.historyEnabled) return null
        val handler = notificationVoiceQueryHandler ?: return null
        return try {
            val match = NotificationCommandMatchers.match("any notifications") ?: return null
            handler.handle(match)
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun handleWeatherForLocation(type: SavedLocationType): CompanionCommandResponse {
        val repo = weatherRepository ?: return CompanionCommandResponse(
            spokenText = "Weather module is unavailable right now, sir.",
            statusSummary = "Weather unavailable",
        )
        val savedLoc = repo.current().locations[type]
            ?: return CompanionCommandResponse(
                spokenText = "No ${type.displayLabel} city is saved yet. Add your city in Settings under Daily Companion.",
                statusSummary = "No ${type.displayLabel} city set",
            )
        return when (val res = repo.getWeather(type, forceNetwork = false)) {
            is WeatherFetchResult.Available -> formatBundleResponse(res.bundle, fromFallback = false)
            is WeatherFetchResult.Unavailable -> {
                val cached = res.cachedFallback
                if (cached != null) {
                    formatBundleResponse(cached, fromFallback = true)
                } else {
                    CompanionCommandResponse(
                        spokenText = "Unable to reach Open-Meteo for ${savedLoc.shortLabel()}, and no offline cache is saved.",
                        statusSummary = res.reason,
                    )
                }
            }
        }
    }

    private fun formatBundleResponse(
        bundle: com.jarvis.assistant.weather.WeatherForecastBundle,
        fromFallback: Boolean,
    ): CompanionCommandResponse {
        val c = bundle.current
        val staleNote = if (fromFallback || bundle.isCached || bundle.isStaleCache) {
            " Showing cached forecast from offline storage."
        } else {
            ""
        }
        val text = "In ${bundle.location.shortLabel()}, it is ${c.temperatureC.toInt()} degrees Celsius, " +
            "${c.conditionLabel()}, feels like ${c.apparentTemperatureC.toInt()} degrees.$staleNote"
        return CompanionCommandResponse(
            spokenText = text,
            statusSummary = "${bundle.location.shortLabel()}: ${c.temperatureC.toInt()}°C ${c.conditionLabel()}",
        )
    }

    private suspend fun handleClothingAdvice(): CompanionCommandResponse {
        val repo = weatherRepository ?: return CompanionCommandResponse(
            spokenText = "Set your Home or University city first so I can advise on clothing, sir.",
            statusSummary = "Weather unavailable",
        )
        val locs = repo.current().locations
        val targetType = when {
            locs.containsKey(SavedLocationType.HOME) -> SavedLocationType.HOME
            locs.containsKey(SavedLocationType.UNIVERSITY) -> SavedLocationType.UNIVERSITY
            else -> null
        } ?: return CompanionCommandResponse(
            spokenText = "Save your Home or University city in Settings first so I can check clothing conditions, sir.",
            statusSummary = "No location saved",
        )
        val bundle = when (val res = repo.getWeather(targetType, forceNetwork = false)) {
            is WeatherFetchResult.Available -> res.bundle
            is WeatherFetchResult.Unavailable -> res.cachedFallback
        }
        return if (bundle != null) {
            val advice = ClothingAdviceEngine.generateAdvice(bundle)
            val detail = advice.guidanceLines.firstOrNull().orEmpty()
            CompanionCommandResponse(
                spokenText = "${advice.headline} $detail".trim(),
                statusSummary = advice.headline,
            )
        } else {
            CompanionCommandResponse(
                spokenText = "No forecast is cached yet for clothing advice. Refresh weather in Settings first, sir.",
                statusSummary = "Forecast unavailable",
            )
        }
    }

    private suspend fun handleCommuteRain(): CompanionCommandResponse {
        val repo = weatherRepository ?: return CompanionCommandResponse(
            spokenText = "Weather service is unavailable right now, sir.",
            statusSummary = "Weather unavailable",
        )
        val locs = repo.current().locations
        val targetType = when {
            locs.containsKey(SavedLocationType.UNIVERSITY) -> SavedLocationType.UNIVERSITY
            locs.containsKey(SavedLocationType.HOME) -> SavedLocationType.HOME
            else -> null
        } ?: return CompanionCommandResponse(
            spokenText = "Please save your Home or University city in Settings first to check commute rain, sir.",
            statusSummary = "No location configured",
        )
        val ref = when (val res = repo.getWeather(targetType, forceNetwork = false)) {
            is WeatherFetchResult.Available -> res.bundle
            is WeatherFetchResult.Unavailable -> res.cachedFallback
        } ?: return CompanionCommandResponse(
            spokenText = "Unable to check commute rain right now with no cached forecast saved, sir.",
            statusSummary = "Forecast unavailable",
        )
        val maxRain = ref.hourly.take(12).maxOfOrNull { it.precipitationProbabilityPercent } ?: 0
        val rainText = when {
            maxRain >= 50 -> "Rain is likely during commute hours for ${ref.location.shortLabel()}, up to $maxRain percent chance. Carry an umbrella, sir."
            maxRain >= 25 -> "Moderate chance of light rain in ${ref.location.shortLabel()} at $maxRain percent."
            else -> "Low chance of rain during commute hours in ${ref.location.shortLabel()}, max $maxRain percent."
        }
        return CompanionCommandResponse(
            spokenText = rainText,
            statusSummary = "Commute rain max $maxRain% (${ref.location.shortLabel()})",
        )
    }

    private suspend fun handleMorningTemp(): CompanionCommandResponse {
        val repo = weatherRepository ?: return CompanionCommandResponse(
            spokenText = "Weather service is unavailable, sir.",
            statusSummary = "Weather unavailable",
        )
        val targetType = if (repo.current().locations.containsKey(SavedLocationType.HOME)) {
            SavedLocationType.HOME
        } else {
            SavedLocationType.UNIVERSITY
        }
        if (!repo.current().locations.containsKey(targetType)) {
            return CompanionCommandResponse(
                spokenText = "Save and refresh your Home weather city in Settings to check morning temperatures, sir.",
                statusSummary = "No city configured",
            )
        }
        val bundle = when (val res = repo.getWeather(targetType, forceNetwork = false)) {
            is WeatherFetchResult.Available -> res.bundle
            is WeatherFetchResult.Unavailable -> res.cachedFallback
        }
        return if (bundle != null) {
            val today = bundle.daily
            val cur = bundle.current
            val range = if (today != null) {
                " Today's low is ${today.minTempC.toInt()} and high is ${today.maxTempC.toInt()} degrees."
            } else {
                ""
            }
            CompanionCommandResponse(
                spokenText = "Currently ${cur.temperatureC.toInt()} degrees in ${bundle.location.shortLabel()}.$range",
                statusSummary = "${cur.temperatureC.toInt()}°C in ${bundle.location.shortLabel()}",
            )
        } else {
            CompanionCommandResponse(
                spokenText = "Save and refresh your Home weather city in Settings to check morning temperatures, sir.",
                statusSummary = "No cached forecast",
            )
        }
    }

    private fun handleSwitchMode(mode: AssistantUsageMode): CompanionCommandResponse {
        val mgr = usageModeManager ?: return CompanionCommandResponse(
            spokenText = "Usage mode manager is unavailable, sir.",
            statusSummary = "Mode manager unavailable",
        )
        mgr.selectMode(mode)
        if (mode == AssistantUsageMode.DISCREET) {
            return CompanionCommandResponse(
                spokenText = "",
                statusSummary = "Discreet Mode active — listening paused and audio muted.",
                stopListeningForDiscreet = true,
            )
        }
        if (mode == AssistantUsageMode.CAMPUS && !mgr.currentSettings().campusWakeWordAllowed) {
            return CompanionCommandResponse(
                spokenText = "",
                statusSummary = "Campus Mode active — wake listening paused cleanly.",
                stopListeningForDiscreet = true,
            )
        }
        val policy = mgr.currentPolicy()
        return CompanionCommandResponse(
            spokenText = "${mode.displayName} enabled. ${policy.etiquetteSummary}",
            statusSummary = mode.displayName,
        )
    }

    private fun handleResumeListening(): CompanionCommandResponse {
        val mgr = usageModeManager ?: return CompanionCommandResponse(
            spokenText = "Listening is active, sir.",
            statusSummary = "Listening active",
        )
        val restored = mgr.exitDiscreetMode()
        return CompanionCommandResponse(
            spokenText = "Restored ${restored.activeMode.displayName}, sir.",
            statusSummary = restored.activeMode.displayName,
        )
    }

    private fun handleCurrentModeStatus(): CompanionCommandResponse {
        val mgr = usageModeManager ?: return CompanionCommandResponse(
            spokenText = "Currently operating in standard offline mode, sir.",
            statusSummary = "Standard offline mode",
        )
        val policy = mgr.currentPolicy()
        return CompanionCommandResponse(
            spokenText = "Current mode is ${policy.mode.displayName}. ${policy.etiquetteSummary}",
            statusSummary = policy.mode.displayName,
        )
    }

    private fun handleMedia(outcome: com.jarvis.assistant.companion.media.MediaActionOutcome?): CompanionCommandResponse {
        if (outcome == null) {
            return CompanionCommandResponse(
                spokenText = "Media controller is unavailable right now, sir.",
                statusSummary = "Media controller unavailable",
            )
        }
        return CompanionCommandResponse(
            spokenText = outcome.spokenFeedback,
            statusSummary = outcome.snapshot.statusMessage,
        )
    }

    private fun handleMicrophoneStatus(): CompanionCommandResponse {
        val route = audioRouteMonitor?.refresh()
        val settings = farFieldSettingsRepository?.current()
        val profile = settings?.profile?.displayLabel ?: "Stable Default"
        val src = settings?.inputSource?.displayLabel ?: "Voice Recognition"
        val routeNote = if (route != null) {
            "Input: ${route.inputDeviceLabel}. Output: ${route.outputDeviceLabel}."
        } else {
            "Default device microphone active."
        }
        val text = "Profile: $profile. Source: $src. $routeNote"
        return CompanionCommandResponse(
            spokenText = text,
            statusSummary = text,
        )
    }
}
