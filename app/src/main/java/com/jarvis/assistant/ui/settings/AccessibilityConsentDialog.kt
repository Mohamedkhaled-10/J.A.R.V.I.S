package com.jarvis.assistant.ui.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens

/**
 * Mandatory prominent disclosure & explicit affirmative consent dialog
 * shown BEFORE launching Android Accessibility Settings.
 */
@Composable
fun AccessibilityConsentDialog(
    onConsentAndOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val extended = JarvisThemeTokens.extended
    var accepted by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .testTag("accessibility_consent_dialog"),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, extended.cyanStroke),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp),
                    )
                    Text(
                        text = stringResource(R.string.consent_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                // Required primary statement
                HudPanel(accentBorder = true) {
                    Text(
                        text = stringResource(R.string.consent_primary_statement),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }

                // Permitted functions
                HudSectionHeader(title = stringResource(R.string.consent_allowed_title))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ConsentBulletRow(
                        icon = Icons.Outlined.CheckCircle,
                        text = "Return to Home Screen (GLOBAL_ACTION_HOME).",
                        tint = extended.statusComplete,
                    )
                    ConsentBulletRow(
                        icon = Icons.Outlined.CheckCircle,
                        text = "Lock Screen on Android 9+ / API 28+ (GLOBAL_ACTION_LOCK_SCREEN).",
                        tint = extended.statusComplete,
                    )
                    ConsentBulletRow(
                        icon = Icons.Outlined.CheckCircle,
                        text = "Show Android Power Menu only after explicit confirmation.",
                        tint = extended.statusComplete,
                    )
                    ConsentBulletRow(
                        icon = Icons.Outlined.CheckCircle,
                        text = "Media Play/Pause where supported by Android API 36+.",
                        tint = extended.statusComplete,
                    )
                }

                // Strict privacy guarantees
                HudSectionHeader(title = stringResource(R.string.consent_privacy_title))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ConsentBulletRow(
                        icon = Icons.Outlined.Lock,
                        text = "JARVIS does not read screen contents or inspect other applications.",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    ConsentBulletRow(
                        icon = Icons.Outlined.Lock,
                        text = "JARVIS does not capture screenshots, record screen activity, or simulate taps.",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    ConsentBulletRow(
                        icon = Icons.Outlined.Lock,
                        text = "JARVIS does not intercept keyboard input, monitor notifications, or collect accessibility events.",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    ConsentBulletRow(
                        icon = Icons.Outlined.Lock,
                        text = "You can disable the service at any time in Android Accessibility Settings.",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }

                // Disablement & independence notice
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = extended.goldSurface.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, extended.goldMuted.copy(alpha = 0.55f)),
                ) {
                    Text(
                        text = stringResource(R.string.consent_disable_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = extended.goldAccent,
                        modifier = Modifier.padding(10.dp),
                    )
                }

                // Explicit affirmative checkbox
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { accepted = !accepted }
                        .padding(vertical = 4.dp)
                        .testTag("consent_checkbox_row"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = accepted,
                        onCheckedChange = { accepted = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = MaterialTheme.colorScheme.primary,
                            checkmarkColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier.testTag("consent_checkbox"),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.consent_ack_checkbox),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, extended.panelStroke),
                        modifier = Modifier
                            .weight(0.7f)
                            .testTag("consent_decline_button"),
                    ) {
                        Text(stringResource(R.string.consent_decline_button))
                    }
                    Button(
                        onClick = onConsentAndOpenSettings,
                        enabled = accepted,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .weight(1.3f)
                            .testTag("consent_proceed_button"),
                    ) {
                        Text(stringResource(R.string.consent_proceed_button))
                    }
                }
            }
        }
    }
}

@Composable
private fun ConsentBulletRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    tint: androidx.compose.ui.graphics.Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(16.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Safely opens the official Android Accessibility Settings screen.
 * Never attempts programmatic enablement or security bypasses.
 */
fun openAndroidAccessibilitySettings(context: Context): Boolean {
    return try {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }
}
