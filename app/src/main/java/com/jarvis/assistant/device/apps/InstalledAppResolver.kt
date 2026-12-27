package com.jarvis.assistant.device.apps

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.util.Locale

sealed interface AppResolutionResult {
    data class Resolved(val app: InstalledAppModel) : AppResolutionResult
    data class Ambiguous(val query: String, val candidates: List<InstalledAppModel>) : AppResolutionResult
    data class NotInstalled(val query: String) : AppResolutionResult
    data class Disabled(val app: InstalledAppModel) : AppResolutionResult
    data class NoLaunchableActivity(val packageName: String, val label: String) : AppResolutionResult
    data class InvalidAppName(val query: String, val reason: String) : AppResolutionResult
    data class InvalidPackage(val packageName: String) : AppResolutionResult
}

interface InstalledAppResolver {
    fun resolve(
        targetPackageName: String? = null,
        targetAppName: String? = null,
    ): AppResolutionResult

    fun listLaunchableApps(): List<InstalledAppModel>
}

/**
 * Resolves installed launchable Android applications strictly using
 * ACTION_MAIN + CATEGORY_LAUNCHER package visibility (NO QUERY_ALL_PACKAGES).
 *
 * Inventory stays 100% local on-device and is never uploaded or cached externally.
 */
class AndroidInstalledAppResolver(
    private val context: Context,
) : InstalledAppResolver {

    override fun listLaunchableApps(): List<InstalledAppModel> {
        val pm = context.packageManager
        val launchIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launchIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launchIntent, 0)
            }
        } catch (_: Exception) {
            return emptyList()
        }

        val seenPackages = mutableMapOf<String, InstalledAppModel>()
        for (info in resolveInfos) {
            val activityInfo = info.activityInfo ?: continue
            val pkg = activityInfo.packageName?.takeIf { it.isNotBlank() } ?: continue
            if (pkg == context.packageName) continue
            if (seenPackages.containsKey(pkg)) continue
            val label = try {
                info.loadLabel(pm)?.toString()?.trim().orEmpty()
            } catch (_: Exception) {
                ""
            }.ifBlank { pkg }
            seenPackages[pkg] = InstalledAppModel(
                packageName = pkg,
                label = label,
                normalizedLabel = normalizeLabel(label),
            )
        }
        return seenPackages.values.sortedBy { it.normalizedLabel }
    }

    override fun resolve(
        targetPackageName: String?,
        targetAppName: String?,
    ): AppResolutionResult {
        val pkgTrimmed = targetPackageName?.trim().orEmpty()
        if (pkgTrimmed.isNotEmpty()) {
            if (!PACKAGE_NAME_REGEX.matches(pkgTrimmed)) {
                return AppResolutionResult.InvalidPackage(pkgTrimmed)
            }
            return resolveByPackage(pkgTrimmed)
        }

        val nameTrimmed = targetAppName?.trim().orEmpty()
        if (nameTrimmed.isEmpty()) {
            return AppResolutionResult.InvalidAppName("", "Application name is empty.")
        }
        if (nameTrimmed.any { it.isISOControl() }) {
            return AppResolutionResult.InvalidAppName(nameTrimmed, "Application name contains invalid characters.")
        }
        val normalizedQuery = normalizeLabel(nameTrimmed)
        if (normalizedQuery.isEmpty() || normalizedQuery.length > MAX_APP_NAME_LENGTH) {
            return AppResolutionResult.InvalidAppName(
                nameTrimmed,
                "Application name \"$nameTrimmed\" is not valid.",
            )
        }

        val apps = listLaunchableApps()

        // 1. Exact label match (case-insensitive)
        val exactMatches = apps.filter { it.label.equals(nameTrimmed, ignoreCase = true) }
        if (exactMatches.size == 1) {
            return verifyAppLaunchable(exactMatches.first())
        }
        if (exactMatches.size > 1) {
            return AppResolutionResult.Ambiguous(nameTrimmed, exactMatches)
        }

        // 2. Normalized label match
        val normalizedMatches = apps.filter { it.normalizedLabel == normalizedQuery }
        if (normalizedMatches.size == 1) {
            return verifyAppLaunchable(normalizedMatches.first())
        }
        if (normalizedMatches.size > 1) {
            return AppResolutionResult.Ambiguous(nameTrimmed, normalizedMatches)
        }

        // 3. Conservative prefix/token match only to surface AMBIGUOUS_APP or unique candidate safely
        val similarMatches = apps.filter { app ->
            app.normalizedLabel.split(' ').contains(normalizedQuery) ||
                (normalizedQuery.length >= 4 && app.normalizedLabel.startsWith(normalizedQuery))
        }
        if (similarMatches.size == 1) {
            return verifyAppLaunchable(similarMatches.first())
        }
        if (similarMatches.size > 1) {
            return AppResolutionResult.Ambiguous(nameTrimmed, similarMatches)
        }

        return AppResolutionResult.NotInstalled(nameTrimmed)
    }

    private fun resolveByPackage(pkgTrimmed: String): AppResolutionResult {
        val pm = context.packageManager
        val appInfo = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(pkgTrimmed, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkgTrimmed, 0)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: Exception) {
            null
        }

        val apps = listLaunchableApps()
        val byPackage = apps.firstOrNull { it.packageName == pkgTrimmed }

        if (appInfo != null) {
            val label = try {
                pm.getApplicationLabel(appInfo).toString().trim().ifBlank { byPackage?.label ?: pkgTrimmed }
            } catch (_: Exception) {
                byPackage?.label ?: pkgTrimmed
            }
            val model = InstalledAppModel(
                packageName = pkgTrimmed,
                label = label,
                normalizedLabel = normalizeLabel(label),
            )
            if (isPackageDisabled(pm, pkgTrimmed, appInfo.enabled)) {
                return AppResolutionResult.Disabled(model)
            }
            if (byPackage != null) {
                return AppResolutionResult.Resolved(model)
            }
            val directIntent = try {
                pm.getLaunchIntentForPackage(pkgTrimmed)
            } catch (_: Exception) {
                null
            }
            return if (directIntent != null) {
                AppResolutionResult.Resolved(model)
            } else {
                AppResolutionResult.NoLaunchableActivity(pkgTrimmed, label)
            }
        }

        if (byPackage != null) {
            return AppResolutionResult.Resolved(byPackage)
        }
        val directIntent = try {
            pm.getLaunchIntentForPackage(pkgTrimmed)
        } catch (_: Exception) {
            null
        }
        if (directIntent != null) {
            return AppResolutionResult.Resolved(
                InstalledAppModel(
                    packageName = pkgTrimmed,
                    label = pkgTrimmed,
                    normalizedLabel = normalizeLabel(pkgTrimmed),
                ),
            )
        }
        return AppResolutionResult.NotInstalled(pkgTrimmed)
    }

    private fun verifyAppLaunchable(app: InstalledAppModel): AppResolutionResult {
        val pm = context.packageManager
        val appInfo = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(app.packageName, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(app.packageName, 0)
            }
        } catch (_: Exception) {
            null
        }
        if (appInfo != null && isPackageDisabled(pm, app.packageName, appInfo.enabled)) {
            return AppResolutionResult.Disabled(app)
        }
        return AppResolutionResult.Resolved(app)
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
        private const val MAX_APP_NAME_LENGTH = 64
        private val PACKAGE_NAME_REGEX =
            Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
        private val NON_ALNUM = Regex("[^a-z0-9\\s]+")
        private val SPACES = Regex("\\s+")

        fun normalizeLabel(raw: String): String =
            raw.lowercase(Locale.ROOT)
                .let { NON_ALNUM.replace(it, " ") }
                .trim()
                .replace(SPACES, " ")
    }
}
