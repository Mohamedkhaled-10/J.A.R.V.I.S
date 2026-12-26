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
            val apps = listLaunchableApps()
            val byPackage = apps.firstOrNull { it.packageName == pkgTrimmed }
            if (byPackage != null) {
                return AppResolutionResult.Resolved(byPackage)
            }
            // Fallback direct launchable check if target package isn't listed yet.
            val directIntent = context.packageManager.getLaunchIntentForPackage(pkgTrimmed)
            if (directIntent != null) {
                val appLabel = try {
                    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        context.packageManager.getApplicationInfo(pkgTrimmed, PackageManager.ApplicationInfoFlags.of(0L))
                    } else {
                        @Suppress("DEPRECATION")
                        context.packageManager.getApplicationInfo(pkgTrimmed, 0)
                    }
                    context.packageManager.getApplicationLabel(info).toString().ifBlank { pkgTrimmed }
                } catch (_: Exception) {
                    pkgTrimmed
                }
                return AppResolutionResult.Resolved(
                    InstalledAppModel(
                        packageName = pkgTrimmed,
                        label = appLabel,
                        normalizedLabel = normalizeLabel(appLabel),
                    ),
                )
            }
            return AppResolutionResult.NotInstalled(pkgTrimmed)
        }

        val nameTrimmed = targetAppName?.trim().orEmpty()
        if (nameTrimmed.isEmpty()) {
            return AppResolutionResult.NotInstalled("")
        }

        val apps = listLaunchableApps()

        // 2. Exact label match (case-insensitive)
        val exactMatches = apps.filter { it.label.equals(nameTrimmed, ignoreCase = true) }
        if (exactMatches.size == 1) {
            return AppResolutionResult.Resolved(exactMatches.first())
        }
        if (exactMatches.size > 1) {
            return AppResolutionResult.Ambiguous(nameTrimmed, exactMatches)
        }

        // 3. Normalized label match
        val normalizedQuery = normalizeLabel(nameTrimmed)
        val normalizedMatches = apps.filter { it.normalizedLabel == normalizedQuery }
        if (normalizedMatches.size == 1) {
            return AppResolutionResult.Resolved(normalizedMatches.first())
        }
        if (normalizedMatches.size > 1) {
            return AppResolutionResult.Ambiguous(nameTrimmed, normalizedMatches)
        }

        // Conservative prefix/token match only to surface AMBIGUOUS_APP or exact unique candidate safely
        val similarMatches = apps.filter { app ->
            app.normalizedLabel.split(' ').contains(normalizedQuery) ||
                (normalizedQuery.length >= 4 && app.normalizedLabel.startsWith(normalizedQuery))
        }
        if (similarMatches.size == 1) {
            return AppResolutionResult.Resolved(similarMatches.first())
        }
        if (similarMatches.size > 1) {
            return AppResolutionResult.Ambiguous(nameTrimmed, similarMatches)
        }

        return AppResolutionResult.NotInstalled(nameTrimmed)
    }

    companion object {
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
