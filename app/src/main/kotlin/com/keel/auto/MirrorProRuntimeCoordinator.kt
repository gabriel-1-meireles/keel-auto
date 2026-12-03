package com.keel.auto

import com.keel.auto.carbridge.AppMirrorProController
import com.keel.auto.carbridge.AppProfileExtrasSnapshot
import com.keel.auto.core.carbridge.CarMirrorProController
import com.keel.auto.core.carbridge.CarVideoSourceMode
import com.keel.auto.core.input.InputRuntime
import com.keel.auto.core.mirroring.GlMirrorRenderer
import com.keel.auto.core.mirroring.MirrorBrightnessBoost
import com.keel.auto.core.mirroring.MirrorCaptureMode
import com.keel.auto.core.mirroring.MirrorFpsCap
import com.keel.auto.core.mirroring.MirrorOverscanMargins
import com.keel.auto.core.mirroring.MirrorRotation
import com.keel.auto.core.mirroring.MirrorThermalLevel
import com.keel.auto.core.mirroring.MirrorViewportMode
import com.keel.auto.core.mirroring.MirrorVisualConfig
import com.keel.auto.core.mirroring.MirroringRuntime
import com.keel.auto.core.mirroring.MirroringSessionState
import com.keel.auto.feature.launcher.AppCatalogRepository
import com.keel.auto.feature.launcher.AppDisplayProfile
import com.keel.auto.feature.launcher.OverlayManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * Coordinates Phase 8 Mirroring Pro preferences, GL visual config, global dimmer, Auto-DND,
 * Android 14+ capture mode, runtime OSD status banners, and [CarMirrorProController] creation.
 */
@Suppress("LongParameterList", "TooManyFunctions")
internal class MirrorProRuntimeCoordinator(
    private val preferencesStore: AppPreferencesStore,
    private val rendererProvider: () -> GlMirrorRenderer,
    private val isRendererInitialized: () -> Boolean,
    private val overlayManagerProvider: () -> OverlayManager,
    private val autoDndController: AutoDndController,
    private val appCatalogRepositoryProvider: () -> AppCatalogRepository,
    private val onArmNextTapLongPress: () -> Boolean,
    private val nextTapLongPressFlowProvider: () -> StateFlow<Boolean>,
    private val onSelectMirrorMode: () -> Unit,
    private val onViewportModeChanged: () -> Unit = {},
    private val onOverlayPermissionRequired: () -> Unit,
    private val onDndPermissionRequired: () -> Unit,
    private val scope: CoroutineScope
) {
    private val _autoDndEnabled = MutableStateFlow(false)
    val autoDndEnabled: StateFlow<Boolean> = _autoDndEnabled.asStateFlow()

    private val _captureMode = MutableStateFlow(MirrorCaptureMode.FULL_SCREEN)
    val captureMode: StateFlow<MirrorCaptureMode> = _captureMode.asStateFlow()

    private val globalDimmerPreferred = MutableStateFlow(false)
    private var initialVisualConfig = MirrorVisualConfig()
    private var observersStarted = false

    fun hydrate(prefs: AppPreferences) {
        _autoDndEnabled.value = prefs.autoDndEnabled
        _captureMode.value = prefs.captureMode
        globalDimmerPreferred.value = prefs.globalDimmerEnabled
        MirroringRuntime.setPreferredCaptureMode(prefs.captureMode)
        initialVisualConfig =
            MirrorVisualConfig(
                cropSystemBars = prefs.cropSystemBars,
                rotation = MirrorRotation.fromDegrees(prefs.rotationDegrees),
                overscan = MirrorOverscanMargins.fromPercent(prefs.overscanPercent),
                nightFilterEnabled = prefs.nightFilterEnabled,
                ambientPillarboxEnabled = prefs.ambientPillarboxEnabled,
                fpsCap = MirrorFpsCap.fromFps(prefs.fpsCap),
                thermalEcoEnabled = prefs.thermalEcoEnabled,
                viewportMode = prefs.viewportMode,
                brightnessBoost = MirrorBrightnessBoost.fromPercent(prefs.brightnessBoostPercent)
            )
    }

    fun applyInitialToRenderer(renderer: GlMirrorRenderer) {
        val seed = initialVisualConfig
        val initialIdle = MirroringRuntime.deviceLocked.value || !MirroringRuntime.capturedContentVisible.value
        renderer.updateVisualConfig { current ->
            current.copy(
                cropSystemBars = seed.cropSystemBars,
                rotation = seed.rotation,
                overscan = seed.overscan,
                nightFilterEnabled = seed.nightFilterEnabled,
                ambientPillarboxEnabled = seed.ambientPillarboxEnabled,
                fpsCap = seed.fpsCap,
                thermalEcoEnabled = seed.thermalEcoEnabled,
                viewportMode = seed.viewportMode,
                brightnessBoost = seed.brightnessBoost,
                privacyCurtainActive = MirroringRuntime.privacyCurtainActive.value,
                thermalThrottled = MirroringRuntime.thermalThrottled.value,
                thermalLevel = MirroringRuntime.thermalLevel.value,
                idleCapturePacing = initialIdle
            )
        }
        startRuntimeObservers(renderer)
    }

    fun createCarController(): CarMirrorProController {
        val renderer = rendererProvider()
        return AppMirrorProController(
            visualConfigFlow = renderer.visualConfig,
            nextTapLongPressFlow = nextTapLongPressFlowProvider(),
            globalDimmerFlow = overlayManagerProvider().isGlobalDimmerActive,
            autoDndFlow = autoDndEnabled,
            appCatalogRepositoryProvider = appCatalogRepositoryProvider,
            onTogglePrivacyCurtain = ::togglePrivacyCurtain,
            onArmNextTapLongPress = onArmNextTapLongPress,
            onToggleCropSystemBars = { toggleCropSystemBars() },
            onToggleNightFilter = { toggleNightFilter() },
            onToggleAmbientPillarbox = { toggleAmbientPillarbox() },
            onToggleGlobalDimmer = { toggleGlobalDimmer() },
            onToggleAutoDnd = { toggleAutoDnd() },
            onCycleRotation = { cycleRotation() },
            onCycleFpsCap = { cycleFpsCap() },
            onCycleOverscan = { cycleOverscan() },
            onSetCarDarkMode = { enabled -> rendererProvider().setCarDarkMode(enabled) },
            onSelectMirrorMode = onSelectMirrorMode,
            scope = scope,
            onCycleBrightnessBoost = { cycleBrightnessBoost() }
        )
    }

    fun currentProfileExtras(): AppProfileExtrasSnapshot {
        val visual = if (isRendererInitialized()) rendererProvider().visualConfig.value else initialVisualConfig
        return AppProfileExtrasSnapshot(
            cropSystemBars = visual.cropSystemBars,
            fpsCap = visual.fpsCap.fps,
            dimPhoneScreen = overlayManagerProvider().isGlobalDimmerActive.value,
            nightFilter = visual.nightFilterEnabled,
            rotationDegrees = visual.rotation.degrees
        )
    }

    fun applyExtendedAppProfile(profile: AppDisplayProfile) {
        setCropSystemBars(profile.cropSystemBars, persist = false)
        setFpsCap(MirrorFpsCap.fromFps(profile.fpsCap), persist = false)
        setNightFilterEnabled(profile.nightFilter, persist = false)
        setRotation(MirrorRotation.fromDegrees(profile.rotationDegrees), persist = false)
        val overlay = overlayManagerProvider()
        val canUpdateDimmer = overlay.canDrawOverlays() || !profile.dimPhoneScreen
        if (canUpdateDimmer && profile.dimPhoneScreen != overlay.isGlobalDimmerActive.value) {
            overlay.setGlobalDimmerEnabled(profile.dimPhoneScreen)
        }
    }

    fun onMirrorStopped() {
        autoDndController.restoreIfApplied()
        MirroringRuntime.setPrivacyCurtainActive(false)
        if (isRendererInitialized()) {
            rendererProvider().setPrivacyCurtain(false)
        }
    }

    fun togglePrivacyCurtain(): Boolean {
        val active = MirroringRuntime.togglePrivacyCurtain()
        rendererProvider().setPrivacyCurtain(active)
        rendererProvider().showOsd(if (active) "Privacidade ativa — imagem oculta" else "Imagem restaurada")
        return active
    }

    fun armNextTapLongPress(): Boolean = onArmNextTapLongPress()

    fun setCaptureMode(mode: MirrorCaptureMode) {
        _captureMode.value = mode
        MirroringRuntime.setPreferredCaptureMode(mode)
        preferencesStore.saveCaptureMode(mode)
    }

    fun setViewportMode(mode: MirrorViewportMode): MirrorViewportMode {
        preferencesStore.saveViewportMode(mode)
        val renderer = rendererProvider()
        renderer.setViewportMode(mode)
        onViewportModeChanged()
        val label = if (mode == MirrorViewportMode.FULL_SCREEN) "Ecrã Inteiro" else "Área Segura"
        renderer.showOsd("Enquadramento: $label")
        return mode
    }

    fun setCropSystemBars(enabled: Boolean, persist: Boolean = true): Boolean {
        if (persist) preferencesStore.saveCropSystemBars(enabled)
        rendererProvider().setCropSystemBars(enabled)
        return enabled
    }

    fun toggleCropSystemBars(): Boolean = setCropSystemBars(!rendererProvider().visualConfig.value.cropSystemBars)

    fun setNightFilterEnabled(enabled: Boolean, persist: Boolean = true): Boolean {
        if (persist) preferencesStore.saveNightFilterEnabled(enabled)
        rendererProvider().setNightFilterEnabled(enabled)
        return enabled
    }

    fun toggleNightFilter(): Boolean = setNightFilterEnabled(!rendererProvider().visualConfig.value.nightFilterEnabled)

    fun setAmbientPillarboxEnabled(enabled: Boolean): Boolean {
        preferencesStore.saveAmbientPillarboxEnabled(enabled)
        rendererProvider().setAmbientPillarboxEnabled(enabled)
        return enabled
    }

    fun toggleAmbientPillarbox(): Boolean =
        setAmbientPillarboxEnabled(!rendererProvider().visualConfig.value.ambientPillarboxEnabled)

    fun setThermalEcoEnabled(enabled: Boolean): Boolean {
        preferencesStore.saveThermalEcoEnabled(enabled)
        rendererProvider().setThermalEcoEnabled(enabled)
        MirroringRuntime.requestCaptureSizeRefresh()
        return enabled
    }

    fun setFpsCap(cap: MirrorFpsCap, persist: Boolean = true): Int {
        val renderer = rendererProvider()
        val changed = renderer.visualConfig.value.fpsCap != cap
        if (persist) preferencesStore.saveFpsCap(cap.fps)
        renderer.setFpsCap(cap)
        if (persist || changed) {
            renderer.showOsd("FPS: ${cap.fps}")
        }
        return cap.fps
    }

    fun cycleFpsCap(): Int = setFpsCap(rendererProvider().visualConfig.value.fpsCap.next())

    fun setRotation(rotation: MirrorRotation, persist: Boolean = true): Int {
        val renderer = rendererProvider()
        val changed = renderer.visualConfig.value.rotation != rotation
        if (persist) preferencesStore.saveRotationDegrees(rotation.degrees)
        renderer.setRotation(rotation)
        if (persist || changed) {
            renderer.showOsd("Rotação: ${rotation.degrees}°")
        }
        return rotation.degrees
    }

    fun cycleRotation(): Int = setRotation(rendererProvider().visualConfig.value.rotation.next())

    fun setOverscanPercent(percent: Int): Int {
        val margins = MirrorOverscanMargins.fromPercent(percent)
        preferencesStore.saveOverscanPercent(margins.percent)
        rendererProvider().setOverscan(margins)
        rendererProvider().showOsd("Margens: ${margins.percent}%")
        return margins.percent
    }

    fun cycleOverscan(): Int = setOverscanPercent(
        MirrorOverscanMargins.nextPercent(rendererProvider().visualConfig.value.overscan.percent)
    )

    fun setBrightnessBoost(boost: MirrorBrightnessBoost): Int {
        preferencesStore.saveBrightnessBoostPercent(boost.percent)
        val renderer = rendererProvider()
        renderer.setBrightnessBoost(boost)
        val label = if (boost.percent <= 0) "Normal" else "+${boost.percent}%"
        renderer.showOsd("Brilho: $label")
        return boost.percent
    }

    fun cycleBrightnessBoost(): Int = setBrightnessBoost(rendererProvider().visualConfig.value.brightnessBoost.next())

    fun setGlobalDimmerEnabled(enabled: Boolean): Boolean {
        val overlay = overlayManagerProvider()
        if (enabled && !overlay.canDrawOverlays()) {
            onOverlayPermissionRequired()
            return false
        }
        val active = overlay.setGlobalDimmerEnabled(enabled) && enabled
        globalDimmerPreferred.value = active
        preferencesStore.saveGlobalDimmerEnabled(active)
        if (isRendererInitialized()) {
            rendererProvider().showOsd(if (active) "Dimmer global ativo" else "Dimmer global desativado")
        }
        return active
    }

    fun toggleGlobalDimmer(): Boolean = setGlobalDimmerEnabled(!overlayManagerProvider().isGlobalDimmerActive.value)

    fun setAutoDndEnabled(enabled: Boolean): Boolean {
        if (enabled && !autoDndController.hasPolicyAccess()) {
            onDndPermissionRequired()
        }
        _autoDndEnabled.value = enabled
        preferencesStore.saveAutoDndEnabled(enabled)
        val mirroringActive = MirroringRuntime.sessionState.value is MirroringSessionState.Active
        autoDndController.syncForMirroring(mirroringActive = mirroringActive, autoDndEnabled = enabled)
        return enabled
    }

    fun toggleAutoDnd(): Boolean = setAutoDndEnabled(!_autoDndEnabled.value)

    fun hasDndPolicyAccess(): Boolean = autoDndController.hasPolicyAccess()

    private fun startRuntimeObservers(renderer: GlMirrorRenderer) {
        if (observersStarted) return
        observersStarted = true
        MirroringRuntime.registerDimmerToggleHandler { toggleGlobalDimmer() }
        MirroringRuntime.privacyCurtainActive.drop(1).onEach { active ->
            renderer.setPrivacyCurtain(active)
        }.launchIn(scope)
        MirroringRuntime.thermalLevel.drop(1).onEach { level ->
            renderer.setThermalLevel(level)
            if (renderer.visualConfig.value.thermalEcoEnabled) {
                when (level) {
                    MirrorThermalLevel.LIGHT -> renderer.showOsd("Eco térmico: 30 FPS")
                    MirrorThermalLevel.MODERATE_OR_HIGHER -> renderer.showOsd("Eco térmico intenso: 30 FPS · HD")
                    MirrorThermalLevel.NONE -> Unit
                }
            }
        }.launchIn(scope)
        combine(
            MirroringRuntime.deviceLocked,
            MirroringRuntime.capturedContentVisible
        ) { locked, visible -> locked || !visible }
            .distinctUntilChanged()
            .onEach { idle -> renderer.setIdleCapturePacing(idle) }
            .launchIn(scope)
        MirroringRuntime.capturedContentVisible.drop(1).onEach { visible ->
            if (!visible) {
                renderer.showOsd("App capturada oculta")
            }
        }.launchIn(scope)
        MirroringRuntime.deviceLocked.drop(1).onEach { locked ->
            if (locked) {
                renderer.showOsd("Telemóvel bloqueado")
            }
        }.launchIn(scope)
        InputRuntime.isProtectedContentActive.drop(1).onEach { protected ->
            if (protected) {
                renderer.showOsd("Conteúdo protegido (DRM)")
            }
        }.launchIn(scope)
        MirroringRuntime.sessionState.onEach { state ->
            val active = state is MirroringSessionState.Active
            autoDndController.syncForMirroring(mirroringActive = active, autoDndEnabled = _autoDndEnabled.value)
            if (active && globalDimmerPreferred.value) {
                val overlay = overlayManagerProvider()
                if (overlay.canDrawOverlays()) {
                    overlay.setGlobalDimmerEnabled(true)
                }
            }
        }.launchIn(scope)
    }

    internal companion object {
        fun isMirrorActive(mode: CarVideoSourceMode, state: MirroringSessionState): Boolean =
            mode == CarVideoSourceMode.SCREEN_MIRROR && state is MirroringSessionState.Active
    }
}
