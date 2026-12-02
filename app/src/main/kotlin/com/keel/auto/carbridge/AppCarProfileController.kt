package com.keel.auto.carbridge

import com.keel.auto.core.carbridge.CarAppProfileController
import com.keel.auto.core.carbridge.CarScaleMode
import com.keel.auto.core.input.InputRuntime
import com.keel.auto.feature.launcher.AppDisplayProfile
import com.keel.auto.feature.launcher.AppProfileStore
import com.keel.auto.feature.launcher.ProfileScaleMode
import kotlinx.coroutines.flow.StateFlow

/** Snapshot of extended display settings persisted into per-app profiles when saving from the car. */
data class AppProfileExtrasSnapshot(
    val cropSystemBars: Boolean = false,
    val fpsCap: Int = AppDisplayProfile.DEFAULT_FPS_CAP,
    val dimPhoneScreen: Boolean = false,
    val nightFilter: Boolean = false,
    val rotationDegrees: Int = 0
)

/**
 * Adapts [AppProfileStore] and [InputRuntime.foregroundPackage] to `:core:car-bridge`'s
 * [CarAppProfileController] so Android Auto users can save per-app orientation, scale,
 * and Phase 8 Mirroring Pro display profiles.
 */
class AppCarProfileController(
    private val appProfileStore: AppProfileStore,
    override val foregroundPackage: StateFlow<String?> = InputRuntime.foregroundPackage,
    private val selfPackageName: String = "",
    private val applyProfile: (String) -> AppDisplayProfile,
    private val extrasProvider: () -> AppProfileExtrasSnapshot = { AppProfileExtrasSnapshot() }
) : CarAppProfileController {
    override fun saveCurrentAppProfile(forceLandscape: Boolean, scaleMode: CarScaleMode): Boolean {
        val pkg = foregroundPackage.value
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != selfPackageName }
        val extras = extrasProvider()
        val saved =
            pkg?.let {
                AppDisplayProfile(
                    packageName = it,
                    forceLandscape = forceLandscape,
                    scaleMode = scaleMode.toProfileScaleMode(),
                    updatedAtMs = System.currentTimeMillis(),
                    cropSystemBars = extras.cropSystemBars,
                    fpsCap = extras.fpsCap,
                    dimPhoneScreen = extras.dimPhoneScreen,
                    nightFilter = extras.nightFilter,
                    rotationDegrees = extras.rotationDegrees
                ).also(appProfileStore::saveProfile)
            }
        if (saved != null) {
            applyProfile(saved.packageName)
        }
        return saved != null
    }
}

private fun CarScaleMode.toProfileScaleMode(): ProfileScaleMode = when (this) {
    CarScaleMode.FIT -> ProfileScaleMode.FIT
    CarScaleMode.FILL -> ProfileScaleMode.FILL
    CarScaleMode.CROP -> ProfileScaleMode.CROP
}
