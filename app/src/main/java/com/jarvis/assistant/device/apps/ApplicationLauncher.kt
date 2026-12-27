package com.jarvis.assistant.device.apps

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import com.jarvis.assistant.device.control.ControlResultStatus

data class AppLaunchOutcome(
    val status: ControlResultStatus,
    val message: String,
    val requiresUserTapFallback: Boolean = false,
    val targetPackageName: String? = null,
    val targetLabel: String? = null,
)

interface ApplicationLauncher {
    fun launchApp(app: InstalledAppModel): AppLaunchOutcome
    fun buildLaunchIntent(packageName: String): Intent? = null
}

/**
 * Launches installed Android applications using official user-visible Android intents.
 *
 * - Case A (J.A.R.V.I.S visible): dispatches launch via `getLaunchIntentSenderForPackage` (API 33+)
 *   or `startActivity` and reports [ControlResultStatus.LAUNCH_REQUEST_DISPATCHED] honestly
 *   (never falsely claims foreground visibility is proven).
 * - Case B (J.A.R.V.I.S in background on Android 10–16): does NOT silently claim success when
 *   Android Background Activity Launch (BAL) restrictions apply. Reports
 *   [ControlResultStatus.LAUNCH_BLOCKED_OR_UNAVAILABLE] with [AppLaunchOutcome.requiresUserTapFallback]
 *   so the user can tap a compliant notification action to open the requested app.
 * - Never uses SYSTEM_ALERT_WINDOW, overlays, root, shell, Accessibility gestures, or hidden APIs.
 */
class AndroidApplicationLauncher(
    private val context: Context,
    private val isAppVisible: () -> Boolean = { true },
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) : ApplicationLauncher {

    override fun buildLaunchIntent(packageName: String): Intent? {
        val pkg = packageName.trim()
        if (!PACKAGE_NAME_REGEX.matches(pkg)) return null
        return try {
            context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
        } catch (_: Throwable) {
            null
        }
    }

    override fun launchApp(app: InstalledAppModel): AppLaunchOutcome {
        val pkg = app.packageName.trim()
        if (!PACKAGE_NAME_REGEX.matches(pkg)) {
            return AppLaunchOutcome(
                status = ControlResultStatus.INVALID_APP_NAME,
                message = "Invalid application package identifier \"$pkg\".",
            )
        }

        val pm = context.packageManager

        // Verify disabled state when visible through narrow package visibility.
        val appInfo = try {
            if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkg, 0)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            return AppLaunchOutcome(
                status = ControlResultStatus.APP_NOT_INSTALLED,
                message = "Application \"${app.label}\" ($pkg) is not installed.",
            )
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }

        if (appInfo != null && isPackageDisabled(pm, pkg, appInfo.enabled)) {
            return AppLaunchOutcome(
                status = ControlResultStatus.APP_DISABLED,
                message = "Application \"${app.label}\" is currently disabled on this device.",
            )
        }

        val hasLaunchIntent = try {
            pm.getLaunchIntentForPackage(pkg) != null
        } catch (_: SecurityException) {
            true // Proceed to foreground/background check below
        }
        if (!hasLaunchIntent) {
            return AppLaunchOutcome(
                status = ControlResultStatus.NO_LAUNCHABLE_ACTIVITY,
                message = "No launchable activity found for \"${app.label}\" ($pkg).",
            )
        }

        // Case B: Backgrounded on Android 10–16 where BAL silently blocks service launches.
        if (!isAppVisible() && sdkInt >= Build.VERSION_CODES.Q) {
            return AppLaunchOutcome(
                status = ControlResultStatus.LAUNCH_BLOCKED_OR_UNAVAILABLE,
                message = "Android restricts launching \"${app.label}\" from the background. Tap the notification action to open ${app.label}.",
                requiresUserTapFallback = true,
                targetPackageName = pkg,
                targetLabel = app.label,
            )
        }

        // Case A: J.A.R.V.I.S is in the foreground (or pre-API 29).
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            val sender: IntentSender? = try {
                pm.getLaunchIntentSenderForPackage(pkg)
            } catch (_: SecurityException) {
                return AppLaunchOutcome(
                    status = ControlResultStatus.LAUNCH_BLOCKED_OR_UNAVAILABLE,
                    message = "Android restricted launching \"${app.label}\" from the current context. Tap the notification action to open ${app.label}.",
                    requiresUserTapFallback = true,
                    targetPackageName = pkg,
                    targetLabel = app.label,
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
                        status = ControlResultStatus.LAUNCH_REQUEST_DISPATCHED,
                        message = "Launch request sent for ${app.label}.",
                        targetPackageName = pkg,
                        targetLabel = app.label,
                    )
                } catch (_: IntentSender.SendIntentException) {
                    AppLaunchOutcome(
                        status = ControlResultStatus.LAUNCH_BLOCKED_OR_UNAVAILABLE,
                        message = "Android declined to launch \"${app.label}\". Tap the notification action to open ${app.label}.",
                        requiresUserTapFallback = true,
                        targetPackageName = pkg,
                        targetLabel = app.label,
                    )
                } catch (_: SecurityException) {
                    AppLaunchOutcome(
                        status = ControlResultStatus.LAUNCH_BLOCKED_OR_UNAVAILABLE,
                        message = "Android blocked launching \"${app.label}\" due to activity launch restrictions. Tap the notification action to open ${app.label}.",
                        requiresUserTapFallback = true,
                        targetPackageName = pkg,
                        targetLabel = app.label,
                    )
                } catch (e: Exception) {
                    AppLaunchOutcome(
                        status = ControlResultStatus.LAUNCH_FAILED,
                        message = "Failed to launch \"${app.label}\": ${e.message ?: "unexpected error"}.",
                    )
                }
            }
        }

        // Legacy API < 33 path (also fallback when API 33+ returned a null IntentSender)
        val launchIntent = try {
            pm.getLaunchIntentForPackage(pkg)
        } catch (_: SecurityException) {
            return AppLaunchOutcome(
                status = ControlResultStatus.LAUNCH_BLOCKED_OR_UNAVAILABLE,
                message = "Android restricted access to \"${app.label}\". Tap the notification action to open ${app.label}.",
                requiresUserTapFallback = true,
                targetPackageName = pkg,
                targetLabel = app.label,
            )
        } ?: return AppLaunchOutcome(
            status = ControlResultStatus.NO_LAUNCHABLE_ACTIVITY,
            message = "No launchable activity found for \"${app.label}\" ($pkg).",
        )

        if (context !is Activity) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return try {
            context.startActivity(launchIntent)
            AppLaunchOutcome(
                status = ControlResultStatus.LAUNCH_REQUEST_DISPATCHED,
                message = "Launch request sent for ${app.label}.",
                targetPackageName = pkg,
                targetLabel = app.label,
            )
        } catch (_: ActivityNotFoundException) {
            AppLaunchOutcome(
                status = ControlResultStatus.NO_LAUNCHABLE_ACTIVITY,
                message = "No launchable activity found for \"${app.label}\" ($pkg).",
            )
        } catch (_: SecurityException) {
            AppLaunchOutcome(
                status = ControlResultStatus.LAUNCH_BLOCKED_OR_UNAVAILABLE,
                message = "Android blocked launching \"${app.label}\" due to activity launch restrictions. Tap the notification action to open ${app.label}.",
                requiresUserTapFallback = true,
                targetPackageName = pkg,
                targetLabel = app.label,
            )
        } catch (e: Exception) {
            AppLaunchOutcome(
                status = ControlResultStatus.LAUNCH_FAILED,
                message = "Failed to launch \"${app.label}\": ${e.message ?: "unexpected error"}.",
            )
        }
    }

    private fun isPackageDisabled(pm: PackageManager, pkg: String, infoEnabled: Boolean): Boolean {
        if (!infoEnabled) return true
        return try {
            when (pm.getApplicationEnabledSetting(pkg)) {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED,
                -> true
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private val PACKAGE_NAME_REGEX =
            Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
    }
}
