package com.keel.auto.feature.launcher

/** Scale mode preference persisted per launchable application. */
enum class ProfileScaleMode {
    FIT,
    FILL,
    CROP
}

/**
 * Per-application display profile controlling forced landscape, mirroring scale mode,
 * system-bar UV crop, FPS cap, global dimmer, night filter, and GL rotation.
 */
data class AppDisplayProfile(
    val packageName: String,
    val forceLandscape: Boolean,
    val scaleMode: ProfileScaleMode,
    val updatedAtMs: Long = 0L,
    val cropSystemBars: Boolean = false,
    val fpsCap: Int = DEFAULT_FPS_CAP,
    val dimPhoneScreen: Boolean = false,
    val nightFilter: Boolean = false,
    val rotationDegrees: Int = 0
) {
    /** Returns `true` when any orientation, scale, or Phase 8 display setting differs from defaults. */
    fun hasCustomOverrides(): Boolean {
        val hasBase = forceLandscape || scaleMode != ProfileScaleMode.FIT
        val hasVisual = cropSystemBars || dimPhoneScreen || nightFilter
        val hasTuning = fpsCap != DEFAULT_FPS_CAP || rotationDegrees != 0
        return hasBase || hasVisual || hasTuning
    }

    companion object {
        const val DEFAULT_FPS_CAP = 60
        val SUPPORTED_FPS_CAPS = listOf(30, 45, 60)
        val SUPPORTED_ROTATIONS = listOf(0, 90, 180, 270)
    }
}

/**
 * Pure JVM-testable policy for resolving and serializing per-app [AppDisplayProfile] entries.
 */
object AppProfilePolicy {
    private const val FORMAT_VERSION = "v1"
    private const val FIELD_SEPARATOR = '|'
    private const val KEY_VALUE_SEPARATOR = '='
    private const val KEY_LANDSCAPE = "landscape"
    private const val KEY_SCALE = "scale"
    private const val KEY_UPDATED_AT = "updatedAt"
    private const val KEY_CROP_BARS = "cropBars"
    private const val KEY_FPS_CAP = "fps"
    private const val KEY_DIM_SCREEN = "dim"
    private const val KEY_NIGHT_FILTER = "night"
    private const val KEY_ROTATION = "rot"

    /**
     * Resolves the effective [AppDisplayProfile] for [packageName] from [storedProfiles],
     * falling back to [defaultForceLandscape] and [defaultScaleMode] without mutating other apps.
     */
    fun resolveProfile(
        packageName: String,
        storedProfiles: Map<String, AppDisplayProfile>,
        defaultForceLandscape: Boolean = false,
        defaultScaleMode: ProfileScaleMode = ProfileScaleMode.FIT
    ): AppDisplayProfile {
        val normalizedPackage = packageName.trim()
        val stored =
            if (normalizedPackage.isNotEmpty()) {
                storedProfiles[normalizedPackage] ?: storedProfiles[packageName]
            } else {
                null
            }
        return if (stored != null) {
            stored.copy(packageName = normalizedPackage)
        } else {
            AppDisplayProfile(
                packageName = normalizedPackage,
                forceLandscape = defaultForceLandscape,
                scaleMode = defaultScaleMode
            )
        }
    }

    /** Encodes [profile] into a deterministic v1 pipe-delimited key=value string for SharedPreferences. */
    fun encode(profile: AppDisplayProfile): String = buildString {
        append(FORMAT_VERSION)
        append(FIELD_SEPARATOR).append(KEY_LANDSCAPE).append(KEY_VALUE_SEPARATOR).append(profile.forceLandscape)
        append(FIELD_SEPARATOR).append(KEY_SCALE).append(KEY_VALUE_SEPARATOR).append(profile.scaleMode.name)
        append(FIELD_SEPARATOR).append(KEY_UPDATED_AT).append(KEY_VALUE_SEPARATOR).append(profile.updatedAtMs)
        if (profile.cropSystemBars) {
            append(FIELD_SEPARATOR).append(KEY_CROP_BARS).append(KEY_VALUE_SEPARATOR).append(true)
        }
        if (profile.fpsCap != AppDisplayProfile.DEFAULT_FPS_CAP) {
            append(FIELD_SEPARATOR).append(KEY_FPS_CAP).append(KEY_VALUE_SEPARATOR).append(sanitizeFps(profile.fpsCap))
        }
        if (profile.dimPhoneScreen) {
            append(FIELD_SEPARATOR).append(KEY_DIM_SCREEN).append(KEY_VALUE_SEPARATOR).append(true)
        }
        if (profile.nightFilter) {
            append(FIELD_SEPARATOR).append(KEY_NIGHT_FILTER).append(KEY_VALUE_SEPARATOR).append(true)
        }
        val safeRotation = sanitizeRotation(profile.rotationDegrees)
        if (safeRotation != 0) {
            append(FIELD_SEPARATOR).append(KEY_ROTATION).append(KEY_VALUE_SEPARATOR).append(safeRotation)
        }
    }

    /** Decodes a persisted [raw] string for [packageName], returning `null` if invalid or malformed. */
    fun decode(packageName: String, raw: String?): AppDisplayProfile? {
        val normalizedPackage = packageName.trim()
        val tokens =
            raw
                ?.trim()
                ?.takeIf { normalizedPackage.isNotEmpty() && it.isNotEmpty() }
                ?.split(FIELD_SEPARATOR)
        val fields =
            tokens
                ?.takeIf { it.firstOrNull() == FORMAT_VERSION }
                ?.let { parseFields(it.drop(1)) }
        val forceLandscape = fields?.get(KEY_LANDSCAPE)?.toBooleanStrictOrNull()
        val scaleMode = parseScaleMode(fields?.get(KEY_SCALE))
        val updatedAtRaw = fields?.get(KEY_UPDATED_AT)
        val updatedAtMs = if (updatedAtRaw == null) 0L else updatedAtRaw.toLongOrNull()
        val extras = fields?.let(::parseExtendedFields)
        return buildDecodedProfile(normalizedPackage, forceLandscape, scaleMode, updatedAtMs, extras)
    }

    private fun buildDecodedProfile(
        packageName: String,
        forceLandscape: Boolean?,
        scaleMode: ProfileScaleMode?,
        updatedAtMs: Long?,
        extras: ExtendedFields?
    ): AppDisplayProfile? = if (forceLandscape == null || scaleMode == null || updatedAtMs == null) {
        null
    } else if (extras == null) {
        null
    } else {
        AppDisplayProfile(
            packageName = packageName,
            forceLandscape = forceLandscape,
            scaleMode = scaleMode,
            updatedAtMs = updatedAtMs,
            cropSystemBars = extras.cropSystemBars,
            fpsCap = extras.fpsCap,
            dimPhoneScreen = extras.dimPhoneScreen,
            nightFilter = extras.nightFilter,
            rotationDegrees = extras.rotationDegrees
        )
    }

    private fun parseExtendedFields(fields: Map<String, String>): ExtendedFields? {
        val flags = parseBooleanFlags(fields) ?: return null
        val fpsRaw = fields[KEY_FPS_CAP]
        val fpsCap = if (fpsRaw == null) AppDisplayProfile.DEFAULT_FPS_CAP else fpsRaw.toIntOrNull()?.let(::sanitizeFps)
        val rotRaw = fields[KEY_ROTATION]
        val rotation = if (rotRaw == null) 0 else rotRaw.toIntOrNull()?.let(::sanitizeRotation)
        return if (fpsCap != null && rotation != null) {
            ExtendedFields(flags.first, fpsCap, flags.second, flags.third, rotation)
        } else {
            null
        }
    }

    private fun parseBooleanFlags(fields: Map<String, String>): Triple<Boolean, Boolean, Boolean>? {
        val cropBars = parseOptionalBoolean(fields[KEY_CROP_BARS], false)
        val dimScreen = parseOptionalBoolean(fields[KEY_DIM_SCREEN], false)
        val nightFilter = parseOptionalBoolean(fields[KEY_NIGHT_FILTER], false)
        return if (cropBars != null && dimScreen != null && nightFilter != null) {
            Triple(cropBars, dimScreen, nightFilter)
        } else {
            null
        }
    }

    private fun parseOptionalBoolean(raw: String?, defaultValue: Boolean): Boolean? =
        if (raw == null) defaultValue else raw.toBooleanStrictOrNull()

    private fun parseFields(tokens: List<String>): Map<String, String>? {
        val fields = LinkedHashMap<String, String>(tokens.size)
        var valid = true
        for (token in tokens) {
            val separatorIndex = token.indexOf(KEY_VALUE_SEPARATOR)
            val key = if (separatorIndex > 0) token.substring(0, separatorIndex) else null
            if (key == null || fields.containsKey(key)) {
                valid = false
                break
            }
            fields[key] = token.substring(separatorIndex + 1)
        }
        return if (valid) fields else null
    }

    private fun parseScaleMode(raw: String?): ProfileScaleMode? =
        enumValues<ProfileScaleMode>().firstOrNull { it.name == raw }

    private data class ExtendedFields(
        val cropSystemBars: Boolean,
        val fpsCap: Int,
        val dimPhoneScreen: Boolean,
        val nightFilter: Boolean,
        val rotationDegrees: Int
    )
}

private const val FULL_CIRCLE = 360

private fun sanitizeFps(fps: Int): Int =
    if (fps in AppDisplayProfile.SUPPORTED_FPS_CAPS) fps else AppDisplayProfile.DEFAULT_FPS_CAP

private fun sanitizeRotation(degrees: Int): Int {
    val normalized = ((degrees % FULL_CIRCLE) + FULL_CIRCLE) % FULL_CIRCLE
    return if (normalized in AppDisplayProfile.SUPPORTED_ROTATIONS) normalized else 0
}
