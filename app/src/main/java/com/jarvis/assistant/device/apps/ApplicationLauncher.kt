package com.jarvis.assistant.device.apps

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.Build
import com.jarvis.assistant.device.control.ControlResultStatus

data class AppLaunchOutcome(
    val status: ControlResultStatus,
    val message: String,
)

interface ApplicationLauncher {
    fun launchApp(app: InstalledAppModel): AppLaunchOutcome
}

/**
 * Launches installed Android applications using official user-visible Android intents.
 *
 * - On API 33+: prefers [android.content.pm.PackageManager.getLaunchIntentSenderForPackage].
 * - On API < 33: uses [android.content.pm.PackageManager.getLaunchIntentForPackage].
 * - Never uses SYSTEM_ALERT_WINDOW, overlays, root, shell, or hidden APIs.
 * - Reports background activity launch blocks honestly as [ControlResultStatus.NEEDS_FOREGROUND_INTERACTION].
 */
class AndroidApplicationLauncher(
    private val context: Context,
) : ApplicationLauncher {

    override fun launchApp(app: InstalledAppModel): AppLaunchOutcome {
        val pkg = app.packageName.trim()
        if (!PACKAGE_NAME_REGEX.matches(pkg)) {
            return AppLaunchOutcome(
                status = ControlResultStatus.APP_NOT_INSTALLED,
                message = "Invalid application package identifier \"$pkg\".",
            )
        }

        val pm = context.packageManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val sender: IntentSender? = try {
                pm.getLaunchIntentSenderForPackage(pkg)
            } catch (_: SecurityException) {
                return AppLaunchOutcome(
                    status = ControlResultStatus.NEEDS_FOREGROUND_INTERACTION,
                    message = "Android restricted launching \"${app.label}\" from the current context. Open J.A.R.V.I.S in the foreground and try again.",
                )
            } catch (_: IllegalArgumentException) {
                return AppLaunchOutcome(
                    status = ControlResultStatus.APP_NOT_INSTALLED,
                    message = "Application \"${app.label}\" ($pkg) is not installed or cannot be launched.",
                )
            }

            if (sender != null) {
                return try {
                    sender.sendIntent(context, 0, null, null, null)
                    AppLaunchOutcome(
                        status = ControlResultStatus.SUCCESS,
                        message = "Opened ${app.label}.",
                    )
                } catch (_: IntentSender.SendIntentException) {
                    AppLaunchOutcome(
                        status = ControlResultStatus.NEEDS_FOREGROUND_INTERACTION,
                        message = "Android declined to launch \"${app.label}\" (background or sender restriction). Keep J.A.R.V.I.S in the foreground and try again.",
                    )
                } catch (_: SecurityException) {
                    AppLaunchOutcome(
                        status = ControlResultStatus.NEEDS_FOREGROUND_INTERACTION,
                        message = "Android blocked launching \"${app.label}\" due to background activity launch restrictions.",
                    )
                }
            }
        }

        // Legacy API < 33 path (also fallback only when API 33+ returned a null IntentSender)
        val launchIntent = try {
            pm.getLaunchIntentForPackage(pkg)
        } catch (_: SecurityException) {
            return AppLaunchOutcome(
                status = ControlResultStatus.NEEDS_FOREGROUND_INTERACTION,
                message = "Android restricted access to \"${app.label}\". Open J.A.R.V.I.S in the foreground and retry.",
            )
        } ?: return AppLaunchOutcome(
            status = ControlResultStatus.APP_NOT_INSTALLED,
            message = "No launchable activity found for \"${app.label}\" ($pkg).",
        )

        if (context !is Activity) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return try {
            context.startActivity(launchIntent)
            AppLaunchOutcome(
                status = ControlResultStatus.SUCCESS,
                message = "Opened ${app.label}.",
            )
        } catch (_: ActivityNotFoundException) {
            AppLaunchOutcome(
                status = ControlResultStatus.APP_NOT_INSTALLED,
                message = "No launchable activity found for \"${app.label}\" ($pkg).",
            )
        } catch (_: SecurityException) {
            AppLaunchOutcome(
                status = ControlResultStatus.NEEDS_FOREGROUND_INTERACTION,
                message = "Android blocked launching \"${app.label}\" due to background activity launch restrictions.",
            )
        } catch (e: Exception) {
            AppLaunchOutcome(
                status = ControlResultStatus.EXECUTION_FAILED,
                message = "Failed to launch \"${app.label}\": ${e.message ?: "unexpected error"}.",
            )
        }
    }

    companion object {
        private val PACKAGE_NAME_REGEX =
            Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
    }
}
