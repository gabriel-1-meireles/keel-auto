package com.keel.auto.carbridge

import com.keel.auto.core.carbridge.CarMirrorDisplayState
import com.keel.auto.core.carbridge.CarMirrorProController
import com.keel.auto.core.carbridge.CarQuickApp
import com.keel.auto.core.input.InputRuntime
import com.keel.auto.core.mirroring.MirrorVisualConfig
import com.keel.auto.feature.launcher.AppCatalogRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * `:app` adapter implementing `:core:car-bridge`'s [CarMirrorProController] by bridging
 * renderer visual config, one-shot long-press, global dimmer, Auto-DND, quick apps, and text injection.
 */
@Suppress("LongParameterList", "TooManyFunctions")
class AppMirrorProController(
    visualConfigFlow: StateFlow<MirrorVisualConfig>,
    nextTapLongPressFlow: StateFlow<Boolean>,
    globalDimmerFlow: StateFlow<Boolean>,
    autoDndFlow: StateFlow<Boolean>,
    private val appCatalogRepositoryProvider: () -> AppCatalogRepository,
    private val onTogglePrivacyCurtain: () -> Boolean,
    private val onArmNextTapLongPress: () -> Boolean,
    private val onToggleCropSystemBars: () -> Boolean,
    private val onToggleNightFilter: () -> Boolean,
    private val onToggleAmbientPillarbox: () -> Boolean,
    private val onToggleGlobalDimmer: () -> Boolean,
    private val onToggleAutoDnd: () -> Boolean,
    private val onCycleRotation: () -> Int,
    private val onCycleFpsCap: () -> Int,
    private val onCycleOverscan: () -> Int,
    private val onSetCarDarkMode: (Boolean) -> Unit,
    private val onSelectMirrorMode: () -> Unit,
    private val textInjector: (String) -> Boolean = InputRuntime::injectTextIntoFocusedField,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    private val onCycleBrightnessBoost: () -> Int = { 0 }
) : CarMirrorProController {
    override val displayState: StateFlow<CarMirrorDisplayState> =
        combine(
            visualConfigFlow,
            nextTapLongPressFlow,
            globalDimmerFlow,
            autoDndFlow
        ) { visual, longPressArmed, dimmer, autoDnd ->
            CarMirrorDisplayState(
                privacyCurtainActive = visual.privacyCurtainActive,
                nextTapLongPressArmed = longPressArmed,
                cropSystemBars = visual.cropSystemBars,
                nightFilterEnabled = visual.nightFilterEnabled,
                ambientPillarboxEnabled = visual.ambientPillarboxEnabled,
                globalDimmerActive = dimmer,
                autoDndEnabled = autoDnd,
                rotationDegrees = visual.rotation.degrees,
                fpsCap = visual.fpsCap.fps,
                overscanPercent = visual.overscan.percent,
                brightnessBoostPercent = visual.brightnessBoost.percent
            )
        }.stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue =
            CarMirrorDisplayState(
                privacyCurtainActive = visualConfigFlow.value.privacyCurtainActive,
                nextTapLongPressArmed = nextTapLongPressFlow.value,
                cropSystemBars = visualConfigFlow.value.cropSystemBars,
                nightFilterEnabled = visualConfigFlow.value.nightFilterEnabled,
                ambientPillarboxEnabled = visualConfigFlow.value.ambientPillarboxEnabled,
                globalDimmerActive = globalDimmerFlow.value,
                autoDndEnabled = autoDndFlow.value,
                rotationDegrees = visualConfigFlow.value.rotation.degrees,
                fpsCap = visualConfigFlow.value.fpsCap.fps,
                overscanPercent = visualConfigFlow.value.overscan.percent,
                brightnessBoostPercent = visualConfigFlow.value.brightnessBoost.percent
            )
        )

    override fun togglePrivacyCurtain(): Boolean = onTogglePrivacyCurtain()

    override fun armNextTapLongPress(): Boolean = onArmNextTapLongPress()

    override fun toggleCropSystemBars(): Boolean = onToggleCropSystemBars()

    override fun toggleNightFilter(): Boolean = onToggleNightFilter()

    override fun toggleAmbientPillarbox(): Boolean = onToggleAmbientPillarbox()

    override fun toggleGlobalDimmer(): Boolean = onToggleGlobalDimmer()

    override fun toggleAutoDnd(): Boolean = onToggleAutoDnd()

    override fun cycleRotation(): Int = onCycleRotation()

    override fun cycleFpsCap(): Int = onCycleFpsCap()

    override fun cycleOverscan(): Int = onCycleOverscan()

    override fun cycleBrightnessBoost(): Int = onCycleBrightnessBoost()

    override fun setCarDarkMode(enabled: Boolean) {
        onSetCarDarkMode(enabled)
    }

    override fun injectText(text: String): Boolean = textInjector(text)

    override fun getQuickApps(): List<CarQuickApp> = runCatching {
        appCatalogRepositoryProvider().loadFavoriteApps().map { app ->
            CarQuickApp(packageName = app.packageName, label = app.label, isFavorite = app.isFavorite)
        }
    }.getOrDefault(emptyList())

    override fun launchQuickApp(packageName: String): Boolean {
        val launched = runCatching { appCatalogRepositoryProvider().launchApp(packageName) }.getOrDefault(false)
        if (launched) {
            onSelectMirrorMode()
        }
        return launched
    }
}
