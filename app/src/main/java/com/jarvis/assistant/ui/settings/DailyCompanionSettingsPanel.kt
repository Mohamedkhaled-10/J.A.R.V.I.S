package com.jarvis.assistant.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import com.jarvis.assistant.speech.farfield.HeadsetMicPreference
import com.jarvis.assistant.weather.GeocodingCandidate
import com.jarvis.assistant.weather.SavedLocationType
import com.jarvis.assistant.weather.WeatherForecastBundle

@Composable
fun DailyCompanionSettingsPanel(
    state: CompanionSettingsUiState,
    headsetMicPreference: HeadsetMicPreference,
    onSelectMode: (AssistantUsageMode) -> Unit,
    onToggleAutoCommute: (Boolean) -> Unit,
    onToggleCampusWakeAllowed: (Boolean) -> Unit,
    onSelectHeadsetMicPreference: (HeadsetMicPreference) -> Unit,
    onCityQueryChange: (String) -> Unit,
    onSearchCity: () -> Unit,
    onSaveCandidate: (GeocodingCandidate, SavedLocationType) -> Unit,
    onRemoveSavedLocation: (SavedLocationType) -> Unit,
    onRefreshWeather: () -> Unit,
    onToggleMorningReminder: (Boolean) -> Unit,
    onSelectReminderLocation: (SavedLocationType) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.available) return

    val extended = JarvisThemeTokens.extended
    val modeSettings = state.usageModeSettings

    HudPanel(
        accentBorder = modeSettings.activeMode != AssistantUsageMode.HOME,
        modifier = modifier.testTag("settings_daily_companion_panel"),
    ) {
        HudSectionHeader(
            title = stringResource(R.string.companion_section_title),
            trailingLabel = modeSettings.activeMode.shortLabel.uppercase(),
        )
        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "Usage Mode Preset",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AssistantUsageMode.entries.forEach { mode ->
                FilterChip(
                    selected = modeSettings.activeMode == mode,
                    onClick = { onSelectMode(mode) },
                    label = { Text(mode.shortLabel, maxLines = 1) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                    modifier = Modifier.testTag("settings_mode_chip_${mode.name.lowercase()}"),
                )
            }
        }
        Text(
            text = state.spokenOutputPolicy.etiquetteSummary,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Auto-Switch to Commute on Headphones", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Switches mode only — never starts mic automatically.",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textMuted,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = modeSettings.autoCommuteOnHeadset,
                onCheckedChange = onToggleAutoCommute,
                modifier = Modifier.testTag("settings_auto_commute_switch"),
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Allow Wake Word in Campus Mode", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Off by default to stay respectful in classes & libraries.",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textMuted,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = modeSettings.campusWakeWordAllowed,
                onCheckedChange = onToggleCampusWakeAllowed,
                modifier = Modifier.testTag("settings_campus_wake_switch"),
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        Spacer(modifier = Modifier.height(10.dp))

        // Headset Mic Routing & MediaSession Status
        Text(
            text = stringResource(R.string.companion_media_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(4.dp))
        KeyValueRow(
            label = "Audio Route",
            value = "${state.audioRouteState.outputDeviceLabel} / ${state.audioRouteState.inputDeviceLabel}",
        )
        KeyValueRow(
            label = "Active MediaSession",
            value = state.activeMediaSnapshot.statusMessage,
            showDivider = false,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Microphone Route Preference",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HeadsetMicPreference.entries.forEach { pref ->
                FilterChip(
                    selected = headsetMicPreference == pref,
                    onClick = { onSelectHeadsetMicPreference(pref) },
                    label = { Text(pref.displayLabel, maxLines = 1) },
                    modifier = Modifier.testTag("settings_mic_pref_${pref.name.lowercase()}"),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        Spacer(modifier = Modifier.height(10.dp))

        // Isolated Open-Meteo Weather Cities + Morning Reminder
        Text(
            text = stringResource(R.string.companion_weather_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Strictly isolated HTTPS queries to Open-Meteo (Africa/Cairo timezone). No GPS or location permission declared.",
            style = MaterialTheme.typography.labelSmall,
            color = extended.textMuted,
        )
        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = state.citySearchQuery,
                onValueChange = onCityQueryChange,
                placeholder = { Text(stringResource(R.string.companion_weather_city_hint)) },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("settings_weather_city_input"),
            )
            Button(
                onClick = onSearchCity,
                enabled = state.citySearchQuery.trim().length >= 2 && !state.isSearchingCities,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.testTag("settings_weather_search_button"),
            ) {
                Text(stringResource(R.string.companion_weather_search_btn))
            }
        }

        state.weatherActionMessage?.let { msg ->
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = msg,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        if (state.citySearchResults.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            state.citySearchResults.take(4).forEachIndexed { idx, cand ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.background.copy(alpha = 0.6f),
                    border = BorderStroke(1.dp, extended.panelStroke),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .testTag("settings_weather_candidate_$idx"),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = listOfNotNull(cand.name, cand.formattedSubtitle().ifBlank { null }).joinToString(", "),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { onSaveCandidate(cand, SavedLocationType.HOME) },
                                shape = MaterialTheme.shapes.small,
                                border = BorderStroke(1.dp, extended.cyanStroke),
                                modifier = Modifier.testTag("settings_weather_save_home_$idx"),
                            ) {
                                Text("Set Home", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { onSaveCandidate(cand, SavedLocationType.UNIVERSITY) },
                                shape = MaterialTheme.shapes.small,
                                border = BorderStroke(1.dp, extended.goldMuted),
                                modifier = Modifier.testTag("settings_weather_save_uni_$idx"),
                            ) {
                                Text("Set University", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        SavedLocationType.entries.forEach { locType ->
            val saved = state.weatherState.locations[locType]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${locType.displayLabel} City",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = saved?.displayName ?: "Not saved",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (saved != null) {
                    OutlinedButton(
                        onClick = { onRemoveSavedLocation(locType) },
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, extended.panelStroke),
                        modifier = Modifier.testTag("settings_weather_remove_${locType.name.lowercase()}"),
                    ) {
                        Text("Remove", maxLines = 1)
                    }
                }
            }
        }

        if (state.weatherState.locations.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedButton(
                onClick = onRefreshWeather,
                enabled = !state.weatherState.isRefreshing,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, extended.cyanStroke),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_weather_refresh_button"),
            ) {
                Text(stringResource(R.string.companion_weather_refresh_btn))
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        val reminder = state.weatherState.reminderSettings
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = String.format(
                        java.util.Locale.US,
                        "Morning Briefing Reminder (%02d:%02d)",
                        reminder.hour,
                        reminder.minute,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = "Inexact notification only (no exact alarm). Tap opens Home briefing — never activates mic.",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textMuted,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = reminder.enabled,
                onCheckedChange = onToggleMorningReminder,
                modifier = Modifier.testTag("settings_morning_reminder_switch"),
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SavedLocationType.entries.forEach { locType ->
                FilterChip(
                    selected = reminder.locationType == locType,
                    onClick = { onSelectReminderLocation(locType) },
                    label = { Text("Briefing: ${locType.displayLabel}", maxLines = 1) },
                    modifier = Modifier.testTag("settings_reminder_loc_${locType.name.lowercase()}"),
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = WeatherForecastBundle.OPEN_METEO_ATTRIBUTION,
            style = MaterialTheme.typography.labelSmall,
            color = extended.textMuted,
            modifier = Modifier.testTag("settings_open_meteo_attribution"),
        )
    }
}
