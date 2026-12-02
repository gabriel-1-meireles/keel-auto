package com.keel.auto.feature.launcher

import android.content.Context
import android.content.SharedPreferences

/** Application-level hook invoked on launch to apply a per-app [AppDisplayProfile] (`INV-LNC-05`). */
fun interface AppProfileApplier {
    fun applyAppProfile(packageName: String): AppDisplayProfile
}

/**
 * Persists non-sensitive per-app [AppDisplayProfile] preferences in private [SharedPreferences].
 */
class AppProfileStore(context: Context) {
    private val preferences: SharedPreferences by lazy {
        val appContext = context.applicationContext ?: context
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /** Returns the persisted [AppDisplayProfile] for [packageName], or `null` if unset or corrupt. */
    fun getProfile(packageName: String): AppDisplayProfile? {
        val normalized = packageName.trim()
        if (normalized.isEmpty()) {
            return null
        }
        val raw = preferences.getString(profileKey(normalized), null)
        return AppProfilePolicy.decode(normalized, raw)
    }

    /** Saves [profile] for its normalized package name if non-blank. */
    fun saveProfile(profile: AppDisplayProfile) {
        val normalized = profile.packageName.trim()
        if (normalized.isEmpty()) {
            return
        }
        val sanitized = profile.copy(packageName = normalized)
        preferences
            .edit()
            .putString(profileKey(normalized), AppProfilePolicy.encode(sanitized))
            .apply()
    }

    /** Saves or updates a profile for [packageName], returning `null` if [packageName] is blank. */
    fun saveProfile(
        packageName: String,
        forceLandscape: Boolean,
        scaleMode: ProfileScaleMode,
        updatedAtMs: Long = System.currentTimeMillis()
    ): AppDisplayProfile? {
        val normalized = packageName.trim()
        if (normalized.isEmpty()) {
            return null
        }
        val profile =
            AppDisplayProfile(
                packageName = normalized,
                forceLandscape = forceLandscape,
                scaleMode = scaleMode,
                updatedAtMs = updatedAtMs
            )
        saveProfile(profile)
        return profile
    }

    /** Returns all valid persisted [AppDisplayProfile] entries keyed deterministically by package name. */
    fun getAllProfiles(): Map<String, AppDisplayProfile> = preferences.all.entries
        .asSequence()
        .filter { (key, _) -> key.startsWith(KEY_PREFIX) }
        .sortedBy { it.key }
        .mapNotNull { (key, value) ->
            val packageName = key.removePrefix(KEY_PREFIX)
            val raw = value as? String
            AppProfilePolicy.decode(packageName, raw)
        }
        .associateBy { it.packageName }

    /** Removes any persisted display profile for [packageName]. */
    fun removeProfile(packageName: String) {
        val normalized = packageName.trim()
        if (normalized.isEmpty()) {
            return
        }
        preferences.edit().remove(profileKey(normalized)).apply()
    }

    private fun profileKey(packageName: String): String = "$KEY_PREFIX$packageName"

    private companion object {
        const val PREFS_NAME = "keel_launcher_app_profiles"
        const val KEY_PREFIX = "profile:"
    }
}
