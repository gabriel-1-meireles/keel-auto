package com.keel.auto.feature.launcher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap

/**
 * Persists non-sensitive favorite package names in [SharedPreferences].
 */
class FavoriteAppsStore(context: Context) {
    private val preferences: SharedPreferences by lazy {
        val appContext = context.applicationContext ?: context
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /** Returns the current immutable set of pinned favorite package names. */
    fun getFavorites(): Set<String> = preferences.getStringSet(KEY_FAVORITES, emptySet())?.toSet().orEmpty()

    /** Toggles [packageName] in the persisted favorites set and returns the updated set. */
    fun toggleFavorite(packageName: String): Set<String> {
        val normalized = packageName.trim()
        if (normalized.isEmpty()) {
            return getFavorites()
        }
        val updated = LauncherStateReducer.toggleFavorite(getFavorites(), normalized)
        preferences.edit().putStringSet(KEY_FAVORITES, updated.toSet()).apply()
        return updated
    }

    private companion object {
        const val PREFS_NAME = "keel_launcher_favorites"
        const val KEY_FAVORITES = "favorite_package_names"
    }
}

/**
 * Queries installed launchable applications via [PackageManager], manages per-app profiles,
 * and launches applications on demand.
 */
class AppCatalogRepository(
    context: Context,
    private val favoritesStore: FavoriteAppsStore = FavoriteAppsStore(context),
    private val profileStore: AppProfileStore = AppProfileStore(context),
    private val onAppProfileResolved: (AppDisplayProfile) -> Unit = {},
    private val queryRawApps: (() -> List<LaunchableApp>)? = null
) {
    private val appContext: Context = context.applicationContext ?: context
    private val packageManager: PackageManager = appContext.packageManager
    private val ownPackageName: String = appContext.packageName
    private var iconCache: LruCache<String, ImageBitmap>? = LruCache(ICON_CACHE_MAX_ENTRIES)

    @Volatile
    private var cachedRawApps: List<LaunchableApp>? = null
    private var catalogGeneration: Long = 0L
    private var catalogLock: Any? = Any()

    /** Loads launchable apps excluding this app, filtered by [searchQuery] and sorted deterministically. */
    @JvmOverloads
    fun loadApps(searchQuery: String = "", forceRefresh: Boolean = false): List<LaunchableApp> {
        val favorites = favoritesStore.getFavorites()
        val (cached, startGen) =
            synchronized(catalogLock ?: this) {
                val hit = if (forceRefresh) null else cachedRawApps
                hit to catalogGeneration
            }
        val rawApps =
            cached ?: queryLaunchableApps().also { queried ->
                synchronized(catalogLock ?: this) {
                    if (catalogGeneration == startGen) {
                        cachedRawApps = queried
                    }
                }
            }
        return LauncherStateReducer.buildCatalog(rawApps, favorites, searchQuery)
    }

    /** Returns pinned favorite apps first, falling back to top installed apps when no favorites are pinned. */
    fun loadFavoriteApps(): List<LaunchableApp> {
        val all = loadApps()
        val favorites = all.filter { it.isFavorite }
        return favorites.ifEmpty { all }
    }

    /** Clears the cached app catalog (and optionally [packageName]'s cached icon) so the next load re-queries. */
    @JvmOverloads
    fun invalidateCatalogCache(packageName: String? = null) {
        synchronized(catalogLock ?: this) {
            catalogGeneration += 1L
            cachedRawApps = null
        }
        val normalized = packageName?.trim().orEmpty()
        if (normalized.isNotEmpty()) {
            iconCache?.remove(normalized)
        }
    }

    /** Returns the cached icon for [packageName] without performing PackageManager I/O. */
    fun getCachedAppIcon(packageName: String): ImageBitmap? {
        val normalized = packageName.trim()
        return if (normalized.isEmpty()) null else iconCache?.get(normalized)
    }

    /** Loads and caches the downsampled launcher icon for [packageName], returning `null` if unavailable. */
    fun loadAppIcon(packageName: String): ImageBitmap? {
        val normalized = packageName.trim()
        var resolved = if (normalized.isEmpty()) null else iconCache?.get(normalized)
        if (resolved == null && normalized.isNotEmpty()) {
            val drawable: Drawable? =
                try {
                    packageManager.getApplicationIcon(normalized)
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            val bitmap = drawable?.let(LauncherIconDecoder::drawableToImageBitmap)
            if (bitmap != null) {
                iconCache?.put(normalized, bitmap)
                resolved = bitmap
            }
        }
        return resolved
    }

    /** Returns a bounded snapshot of currently cached launcher icons keyed by package name. */
    fun getCachedIconsSnapshot(): Map<String, ImageBitmap> = iconCache?.snapshot().orEmpty()

    /** Toggles favorite status for [packageName] and returns the updated favorite package set. */
    fun toggleFavorite(packageName: String): Set<String> = favoritesStore.toggleFavorite(packageName)

    /** Resolves the effective [AppDisplayProfile] for [packageName], falling back to defaults when unset. */
    fun getProfile(packageName: String): AppDisplayProfile {
        val stored = profileStore.getProfile(packageName)?.let { mapOf(it.packageName to it) }.orEmpty()
        return AppProfilePolicy.resolveProfile(packageName, stored)
    }

    /** Returns all persisted per-app [AppDisplayProfile] entries keyed by package name. */
    fun getAllProfiles(): Map<String, AppDisplayProfile> = profileStore.getAllProfiles()

    /** Persists a per-app [AppDisplayProfile] preference. */
    fun saveProfile(profile: AppDisplayProfile) {
        profileStore.saveProfile(profile)
    }

    /** Saves or updates a per-app [AppDisplayProfile] for [packageName], returning `null` if blank. */
    fun saveProfile(
        packageName: String,
        forceLandscape: Boolean,
        scaleMode: ProfileScaleMode,
        updatedAtMs: Long = System.currentTimeMillis()
    ): AppDisplayProfile? = profileStore.saveProfile(packageName, forceLandscape, scaleMode, updatedAtMs)

    /** Resolves the human-readable application label for [packageName], falling back to [packageName]. */
    fun resolveAppLabel(packageName: String): String {
        val normalized = packageName.trim()
        if (normalized.isEmpty()) {
            return ""
        }
        return try {
            val appInfo =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    packageManager.getApplicationInfo(normalized, PackageManager.ApplicationInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    packageManager.getApplicationInfo(normalized, 0)
                }
            packageManager.getApplicationLabel(appInfo)?.toString()?.takeIf { it.isNotBlank() } ?: normalized
        } catch (_: PackageManager.NameNotFoundException) {
            normalized
        } catch (_: IllegalArgumentException) {
            normalized
        }
    }

    /** Launches [packageName] in a new task and notifies the resolved display profile on success. */
    fun launchApp(packageName: String): Boolean {
        val launchIntent =
            packageName
                .takeIf { it.isNotBlank() }
                ?.let { packageManager.getLaunchIntentForPackage(it) }
                ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            appContext.startActivity(launchIntent)
            onAppProfileResolved(getProfile(packageName))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun queryLaunchableApps(): List<LaunchableApp> {
        val customQuery = queryRawApps
        if (customQuery != null) {
            return customQuery.invoke()
        }
        val launcherIntent =
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
        val resolved =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentActivities(
                    launcherIntent,
                    PackageManager.ResolveInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.queryIntentActivities(launcherIntent, 0)
            }
        return resolved
            .asSequence()
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName?.takeIf { it.isNotBlank() }
                if (pkg == null || pkg == ownPackageName) {
                    null
                } else {
                    val label = info.loadLabel(packageManager)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
                    LaunchableApp(packageName = pkg, label = label)
                }
            }
            .distinctBy { it.packageName }
            .toList()
    }

    private companion object {
        const val ICON_CACHE_MAX_ENTRIES = 64
    }
}
