package com.jarvis.assistant.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeDown
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.jarvis.assistant.companion.mode.AssistantUsageMode
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.KeyValueRow
import com.jarvis.assistant.core.design.StatusPill
import com.jarvis.assistant.weather.SavedLocationType
import com.jarvis.assistant.weather.WeatherFetchResult
import com.jarvis.assistant.weather.WeatherForecastBundle
import kotlin.math.roundToInt

@Composable
fun CompanionHomePanel(
    companion: CompanionHomeUiState,
    serviceActive: Boolean,
    onSelectMode: (AssistantUsageMode) -> Unit,
    onToggleDiscreetPause: () -> Unit,
    onRefreshWeather: () -> Unit,
    onRefreshMedia: () -> Unit,
    onMediaPlay: () -> Unit,
    onMediaPause: () -> Unit,
    onMediaPrevious: () -> Unit,
    onMediaNext: () -> Unit,
    onMediaVolumeDown: () -> Unit,
    onMediaVolumeUp: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenVoiceAccuracyLab: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!companion.available) return

    val extended = JarvisThemeTokens.extended
    val activeMode = companion.usageModeSettings.activeMode
    val isDiscreet = activeMode == AssistantUsageMode.DISCREET
    val route = companion.audioRouteState
    val media = companion.activeMediaSnapshot

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Daily Usage Modes + Discreet Quick Action + Audio Route Summary
        HudPanel(
            accentBorder = isDiscreet || route.headphonesConnected,
            modifier = Modifier.testTag("home_companion_modes_panel"),
        ) {
            HudSectionHeader(
                title = stringResource(R.string.companion_modes_title),
                trailingLabel = activeMode.shortLabel.uppercase(),
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AssistantUsageMode.entries.forEach { mode ->
                    FilterChip(
                        selected = activeMode == mode,
                        onClick = { onSelectMode(mode) },
                        label = { Text(mode.shortLabel, maxLines = 1) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        ),
                        modifier = Modifier.testTag("home_mode_chip_${mode.name.lowercase()}"),
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = companion.spokenOutputPolicy.etiquetteSummary,
                style = MaterialTheme.typography.bodySmall,
                color = if (isDiscreet) extended.goldAccent else MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(8.dp))
            KeyValueRow(
                label = "Audio Output / Mic",
                value = "${route.outputDeviceLabel} • ${route.inputDeviceLabel}",
                valueColor = if (route.headphonesConnected) extended.statusComplete else MaterialTheme.colorScheme.onSurface,
            )
            KeyValueRow(
                label = "Voice Profile",
                value = "${companion.farFieldSettings.profile.displayLabel} (${companion.farFieldSettings.headsetMicPreference.displayLabel})",
                showDivider = false,
            )

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isDiscreet) {
                    Button(
                        onClick = onToggleDiscreetPause,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("home_discreet_toggle_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.companion_resume_listening_btn),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = onToggleDiscreetPause,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, extended.goldMuted),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("home_discreet_toggle_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.companion_discreet_pause_btn),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                OutlinedButton(
                    onClick = onOpenVoiceAccuracyLab,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, extended.cyanStroke),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("home_open_voice_lab_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Voice Lab",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!isDiscreet && !serviceActive) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Mode presets never start listening automatically — press Start Background Assistant when ready.",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textMuted,
                )
            }
        }

        // Morning Briefing & Isolated Open-Meteo Weather Card
        HudPanel(
            accentBorder = companion.highlightBriefingCard || activeMode == AssistantUsageMode.MORNING,
            modifier = Modifier.testTag("home_weather_briefing_panel"),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HudSectionHeader(
                    title = stringResource(R.string.companion_weather_title),
                    trailingLabel = companion.morningBriefing?.cairoTimeLabel ?: "AFRICA/CAIRO",
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onRefreshWeather,
                    enabled = companion.weatherState.locations.isNotEmpty() && !companion.weatherState.isRefreshing,
                    modifier = Modifier.testTag("home_weather_refresh_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.companion_weather_refresh_btn),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            val briefing = companion.morningBriefing
            val homeLoc = companion.weatherState.locations[SavedLocationType.HOME]
            val uniLoc = companion.weatherState.locations[SavedLocationType.UNIVERSITY]

            if (homeLoc == null && uniLoc == null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "No Home or University city saved yet. Search a city (e.g., Tanta, Gharbia, Egypt) in Settings to enable offline-cached weather & clothing advice.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onOpenSettings,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, extended.cyanStroke),
                    modifier = Modifier.testTag("home_weather_open_settings_button"),
                ) {
                    Text("Configure Weather Cities")
                }
            } else {
                Spacer(modifier = Modifier.height(4.dp))
                if (briefing != null) {
                    Text(
                        text = briefing.weatherSummaryLine,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = briefing.commuteRainLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    briefing.clothingAdvice?.guidanceLines?.firstOrNull()?.let { tip ->
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = tip,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    briefing.cacheNotice?.let { cacheNote ->
                        Spacer(modifier = Modifier.height(4.dp))
                        StatusPill(
                            label = cacheNote,
                            accentColor = extended.statusAmber,
                        )
                    }
                }
                if (uniLoc != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    val uniLine = when (val res = companion.weatherState.forecasts[SavedLocationType.UNIVERSITY]) {
                        is WeatherFetchResult.Available -> {
                            val b = res.bundle
                            "${uniLoc.shortLabel()}: ${b.current.temperatureC.roundToInt()}°C, ${b.current.conditionLabel()}"
                        }
                        is WeatherFetchResult.Unavailable -> {
                            val fb = res.cachedFallback
                            if (fb != null) {
                                "${uniLoc.shortLabel()} (cached): ${fb.current.temperatureC.roundToInt()}°C"
                            } else {
                                "${uniLoc.shortLabel()}: Refresh pending"
                            }
                        }
                        null -> "${uniLoc.shortLabel()}: Tap refresh to load forecast"
                    }
                    KeyValueRow(
                        label = "University",
                        value = uniLine,
                        showDivider = false,
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = WeatherForecastBundle.OPEN_METEO_ATTRIBUTION,
                style = MaterialTheme.typography.labelSmall,
                color = extended.textMuted,
                modifier = Modifier.testTag("home_open_meteo_attribution"),
            )
        }

        // Headphones & Active MediaSession Controls Bar
        HudPanel(
            accentBorder = media.hasActiveSession,
            modifier = Modifier.testTag("home_media_control_panel"),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (route.headphonesConnected) Icons.Outlined.Headphones else Icons.Outlined.Mic,
                        contentDescription = null,
                        tint = if (route.headphonesConnected) extended.statusComplete else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    HudSectionHeader(
                        title = stringResource(R.string.companion_media_title),
                        trailingLabel = "VOL ${media.musicVolume}/${media.musicMaxVolume}",
                    )
                }
                IconButton(
                    onClick = onRefreshMedia,
                    modifier = Modifier.testTag("home_media_refresh_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Refresh Media",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = media.statusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = if (media.hasNotificationAccess) MaterialTheme.colorScheme.onSurface else extended.statusAmber,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, extended.panelStroke),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onMediaPrevious,
                        enabled = media.hasNotificationAccess && media.hasActiveSession,
                        modifier = Modifier.testTag("home_media_prev_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SkipPrevious,
                            contentDescription = "Previous Track",
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    IconButton(
                        onClick = if (media.isPlaying) onMediaPause else onMediaPlay,
                        enabled = media.hasNotificationAccess && media.hasActiveSession,
                        modifier = Modifier.testTag("home_media_play_pause_button"),
                    ) {
                        Icon(
                            imageVector = if (media.isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                            contentDescription = if (media.isPlaying) "Pause Media" else "Play Media",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    IconButton(
                        onClick = onMediaNext,
                        enabled = media.hasNotificationAccess && media.hasActiveSession,
                        modifier = Modifier.testTag("home_media_next_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SkipNext,
                            contentDescription = "Next Track",
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    IconButton(
                        onClick = onMediaVolumeDown,
                        modifier = Modifier.testTag("home_media_vol_down_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.VolumeDown,
                            contentDescription = "Volume Down",
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    IconButton(
                        onClick = onMediaVolumeUp,
                        modifier = Modifier.testTag("home_media_vol_up_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.VolumeUp,
                            contentDescription = "Volume Up",
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }

            companion.statusNotice?.let { notice ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = notice,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
