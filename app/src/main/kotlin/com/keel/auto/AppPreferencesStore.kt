package com.keel.auto

import android.content.Context
import android.content.SharedPreferences
import com.keel.auto.core.carbridge.CarVideoSourceMode
import com.keel.auto.core.mirroring.MirrorBrightnessBoost
import com.keel.auto.core.mirroring.MirrorCaptureMode
import com.keel.auto.core.mirroring.MirrorFpsCap
import com.keel.auto.core.mirroring.MirrorOverscanMargins
import com.keel.auto.core.mirroring.MirrorRenderQuality
import com.keel.auto.core.mirroring.MirrorRotation
import com.keel.auto.core.mirroring.MirrorViewportMode
import com.keel.auto.core.mirroring.ScaleMode

/** Persisted global application preferences for mirroring display, performance, privacy, and auto-resume. */
data class AppPreferences(
    val renderQuality: MirrorRenderQuality = MirrorRenderQuality.BALANCED,
    val scaleMode: ScaleMode = ScaleMode.FIT,
    val autoResumeLastMode: Boolean = false,
    val lastActiveSourceMode: CarVideoSourceMode = CarVideoSourceMode.SCREEN_MIRROR,
    val cropSystemBars: Boolean = false,
    val rotationDegrees: Int = 0,
    val fpsCap: Int = MirrorFpsCap.FPS_60.fps,
    val thermalEcoEnabled: Boolean = true,
    val nightFilterEnabled: Boolean = false,
    val ambientPillarboxEnabled: Boolean = false,
    val overscanPercent: Int = 0,
    val globalDimmerEnabled: Boolean = false,
    val autoDndEnabled: Boolean = false,
    val captureMode: MirrorCaptureMode = MirrorCaptureMode.FULL_SCREEN,
    val dynamicColorEnabled: Boolean = false,
    val viewportMode: MirrorViewportMode = MirrorViewportMode.FULL_SCREEN,
    val preferSoftwareVideoDecoder: Boolean = false,
    val brightnessBoostPercent: Int = 0
)

/**
 * Persists global app preferences in `MODE_PRIVATE` [SharedPreferences], safe on JVM test fakes
 * where `getSharedPreferences` may return `null`.
 */
@Suppress("TooManyFunctions")
class AppPreferencesStore(context: Context) {
    private val preferences: SharedPreferences? by lazy {
        val appContext = context.applicationContext ?: context
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /** Loads persisted [AppPreferences], falling back safely to defaults on missing or invalid entries. */
    fun load(): AppPreferences {
        val prefs = preferences ?: return AppPreferences()
        val quality = parseEnum(prefs.getString(KEY_RENDER_QUALITY, null), MirrorRenderQuality.BALANCED)
        val scaleMode = parseEnum(prefs.getString(KEY_SCALE_MODE, null), ScaleMode.FIT)
        val autoResume = prefs.getBoolean(KEY_AUTO_RESUME_LAST_MODE, false)
        val lastMode = parseEnum(prefs.getString(KEY_LAST_ACTIVE_SOURCE_MODE, null), CarVideoSourceMode.SCREEN_MIRROR)
        val captureMode = parseEnum(prefs.getString(KEY_CAPTURE_MODE, null), MirrorCaptureMode.FULL_SCREEN)
        val viewportMode = parseEnum(prefs.getString(KEY_VIEWPORT_MODE, null), MirrorViewportMode.FULL_SCREEN)
        val rotation = MirrorRotation.fromDegrees(prefs.getInt(KEY_ROTATION_DEGREES, 0)).degrees
        val fpsCap = MirrorFpsCap.fromFps(prefs.getInt(KEY_FPS_CAP, MirrorFpsCap.FPS_60.fps)).fps
        val overscan = MirrorOverscanMargins.fromPercent(prefs.getInt(KEY_OVERSCAN_PERCENT, 0)).percent
        val brightnessBoost =
            MirrorBrightnessBoost.fromPercent(prefs.getInt(KEY_BRIGHTNESS_BOOST_PERCENT, 0)).percent
        return AppPreferences(
            renderQuality = quality,
            scaleMode = scaleMode,
            autoResumeLastMode = autoResume,
            lastActiveSourceMode = lastMode,
            cropSystemBars = prefs.getBoolean(KEY_CROP_SYSTEM_BARS, false),
            rotationDegrees = rotation,
            fpsCap = fpsCap,
            thermalEcoEnabled = prefs.getBoolean(KEY_THERMAL_ECO, true),
            nightFilterEnabled = prefs.getBoolean(KEY_NIGHT_FILTER, false),
            ambientPillarboxEnabled = prefs.getBoolean(KEY_AMBIENT_PILLARBOX, false),
            overscanPercent = overscan,
            globalDimmerEnabled = prefs.getBoolean(KEY_GLOBAL_DIMMER, false),
            autoDndEnabled = prefs.getBoolean(KEY_AUTO_DND, false),
            captureMode = captureMode,
            dynamicColorEnabled = prefs.getBoolean(KEY_DYNAMIC_COLOR, false),
            viewportMode = viewportMode,
            preferSoftwareVideoDecoder = prefs.getBoolean(KEY_PREFER_SW_VIDEO_DECODER, false),
            brightnessBoostPercent = brightnessBoost
        )
    }

    /** Persists the active [MirrorRenderQuality] preset. */
    fun saveRenderQuality(quality: MirrorRenderQuality) {
        preferences?.edit()?.putString(KEY_RENDER_QUALITY, quality.name)?.apply()
    }

    /** Persists the default mirroring [ScaleMode]. */
    fun saveScaleMode(scaleMode: ScaleMode) {
        preferences?.edit()?.putString(KEY_SCALE_MODE, scaleMode.name)?.apply()
    }

    /** Persists whether the last car media/browser mode should auto-resume on connect. */
    fun saveAutoResumeLastMode(enabled: Boolean) {
        preferences?.edit()?.putBoolean(KEY_AUTO_RESUME_LAST_MODE, enabled)?.apply()
    }

    /** Persists the most recently selected [CarVideoSourceMode]. */
    fun saveLastActiveSourceMode(mode: CarVideoSourceMode) {
        preferences?.edit()?.putString(KEY_LAST_ACTIVE_SOURCE_MODE, mode.name)?.apply()
    }

    fun saveCropSystemBars(enabled: Boolean) {
        preferences?.edit()?.putBoolean(KEY_CROP_SYSTEM_BARS, enabled)?.apply()
    }

    fun saveRotationDegrees(degrees: Int) {
        val safe = MirrorRotation.fromDegrees(degrees).degrees
        preferences?.edit()?.putInt(KEY_ROTATION_DEGREES, safe)?.apply()
    }

    fun saveFpsCap(fps: Int) {
        val safe = MirrorFpsCap.fromFps(fps).fps
        preferences?.edit()?.putInt(KEY_FPS_CAP, safe)?.apply()
    }

    fun saveThermalEcoEnabled(enabled: Boolean) {
        preferences?.edit()?.putBoolean(KEY_THERMAL_ECO, enabled)?.apply()
    }

    fun saveNightFilterEnabled(enabled: Boolean) {
        preferences?.edit()?.putBoolean(KEY_NIGHT_FILTER, enabled)?.apply()
    }

    fun saveAmbientPillarboxEnabled(enabled: Boolean) {
        preferences?.edit()?.putBoolean(KEY_AMBIENT_PILLARBOX, enabled)?.apply()
    }

    fun saveOverscanPercent(percent: Int) {
        val safe = MirrorOverscanMargins.fromPercent(percent).percent
        preferences?.edit()?.putInt(KEY_OVERSCAN_PERCENT, safe)?.apply()
    }

    fun saveGlobalDimmerEnabled(enabled: Boolean) {
        preferences?.edit()?.putBoolean(KEY_GLOBAL_DIMMER, enabled)?.apply()
    }

    fun saveAutoDndEnabled(enabled: Boolean) {
        preferences?.edit()?.putBoolean(KEY_AUTO_DND, enabled)?.apply()
    }

    fun saveCaptureMode(mode: MirrorCaptureMode) {
        preferences?.edit()?.putString(KEY_CAPTURE_MODE, mode.name)?.apply()
    }

    fun saveDynamicColorEnabled(enabled: Boolean) {
        preferences?.edit()?.putBoolean(KEY_DYNAMIC_COLOR, enabled)?.apply()
    }

    fun saveViewportMode(mode: MirrorViewportMode) {
        preferences?.edit()?.putString(KEY_VIEWPORT_MODE, mode.name)?.apply()
    }

    fun savePreferSoftwareVideoDecoder(enabled: Boolean) {
        preferences?.edit()?.putBoolean(KEY_PREFER_SW_VIDEO_DECODER, enabled)?.apply()
    }

    fun saveBrightnessBoostPercent(percent: Int) {
        val safe = MirrorBrightnessBoost.fromPercent(percent).percent
        preferences?.edit()?.putInt(KEY_BRIGHTNESS_BOOST_PERCENT, safe)?.apply()
    }

    private inline fun <reified T : Enum<T>> parseEnum(raw: String?, fallback: T): T =
        raw?.trim()?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: fallback

    companion object {
        private const val PREFS_NAME = "keel_global_app_preferences"
        private const val KEY_RENDER_QUALITY = "render_quality"
        private const val KEY_SCALE_MODE = "scale_mode"
        private const val KEY_AUTO_RESUME_LAST_MODE = "auto_resume_last_mode"
        private const val KEY_LAST_ACTIVE_SOURCE_MODE = "last_active_source_mode"
        private const val KEY_CROP_SYSTEM_BARS = "crop_system_bars"
        private const val KEY_ROTATION_DEGREES = "rotation_degrees"
        private const val KEY_FPS_CAP = "fps_cap"
        private const val KEY_THERMAL_ECO = "thermal_eco_enabled"
        private const val KEY_NIGHT_FILTER = "night_filter_enabled"
        private const val KEY_AMBIENT_PILLARBOX = "ambient_pillarbox_enabled"
        private const val KEY_OVERSCAN_PERCENT = "overscan_percent"
        private const val KEY_GLOBAL_DIMMER = "global_dimmer_enabled"
        private const val KEY_AUTO_DND = "auto_dnd_enabled"
        private const val KEY_CAPTURE_MODE = "capture_mode"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color_enabled"
        private const val KEY_VIEWPORT_MODE = "viewport_mode"
        private const val KEY_PREFER_SW_VIDEO_DECODER = "prefer_software_video_decoder"
        private const val KEY_BRIGHTNESS_BOOST_PERCENT = "brightness_boost_percent"

        /**
         * Returns [lastMode] only when [autoResumeEnabled] is true and [lastMode] is
         * [CarVideoSourceMode.WEB_BROWSER] or [CarVideoSourceMode.MEDIA_PLAYER].
         */
        fun resolveAutoResumeTarget(autoResumeEnabled: Boolean, lastMode: CarVideoSourceMode): CarVideoSourceMode? =
            if (autoResumeEnabled &&
                (lastMode == CarVideoSourceMode.WEB_BROWSER || lastMode == CarVideoSourceMode.MEDIA_PLAYER)
            ) {
                lastMode
            } else {
                null
            }
    }
}
