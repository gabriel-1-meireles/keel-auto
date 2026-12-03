# Module Contract: `car-bridge`

- **Scope:** Android Auto host integration (`KeelCarAppService`, `KeelCarSession`, `CarSessionMediaRouter`, `PreconditionScreen` Hub, `MirrorNavigationScreen`, `CarBrowserMenuScreen`, `CarBrowserMenuRows`, `CarBrowserTabsScreen`, `CarBrowserSearchScreen`, `CarWebInputScreen`, `CarMediaCatalogScreen`, `CarMediaGroupScreen`, `CarMediaSearchScreen`, `CarDisplayOptionsScreen`, `CarAudioFocusManager`, `KeelMediaSession`) isolated from `MediaProjection` and `AccessibilityService`.
- **Owned Tables:** none
- **Domain Required:** true
- **Max Complexity:** AST <= 15

## Business Rules & Non-Negotiable Invariants
- `[INV-CB-01]` `:core:car-bridge` never imports `android.media.projection`, `android.accessibilityservice`, `:core:mirroring`, `:core:input`, or `:feature:*`; all interactions flow through `CarVideoSource`, `CarInputSink`, `MirrorSessionController`, and `CarBridgeProvider`.
- `[INV-CB-02]` `HostValidator` uses `ALLOW_ALL_HOSTS_VALIDATOR` exclusively when `ApplicationInfo.FLAG_DEBUGGABLE` is non-zero; release builds use `HostValidator.Builder` with `R.array.hosts_allowlist_sample`.
- `[INV-CB-03]` `MirrorNavigationScreen` enforces max 4 actions in `ActionStrip` (at most 1 with text) and max 4 icon-only actions in `MapActionStrip`, always including `Action.PAN` with a registered `PanModeListener`.
- `[INV-CB-04]` `KeelCarSession` transitions reactively between `MirrorNavigationScreen` (`Active`/`Paused` or configured `autoResumeMode` for `WEB_BROWSER`/`MEDIA_PLAYER`) and `PreconditionScreen` (`Idle`/`WaitingPermission`) without exceeding the 5-step template stack limit.
- `[INV-CB-05]` `CarAudioFocusManager` requests `USAGE_MEDIA` focus and handles `AUDIOFOCUS_LOSS`, `AUDIOFOCUS_LOSS_TRANSIENT`, and `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK` explicitly alongside `KeelMediaSession` (`android.media.session.MediaSession`), routing steering-wheel and focus transitions to `:feature:media-player` or `:feature:browser` via contracts.

## Public Seams & Contracts
- `CarContracts.kt`: `VideoSourceState`, `CarScaleMode`, `CarRenderQuality`, `CarViewportMode` (`FULL_SCREEN`/`SAFE_AREA`), `CarVideoSourceMode`, `CarVideoSource` (incl. viewport mode cycler & `setMenuWakeHandler`), `CarInputSink`, `MirrorSessionController`, `CarVideoSourceSwitcher`, `CarCursorController`, `CarBrowser*`, `CarMedia*`, `CarAppProfileController`, `CarQuickApp`, `CarMirrorDisplayState` (incl. `brightnessBoostPercent`), `CarMirrorProController` (incl. `cycleBrightnessBoost`), `CarBridgeDependencies`, `NoOpCarBridgeDependencies`, `CarBridgeProvider`.
- `KeelCarAppService.kt`, `KeelCarSession.kt`, `CarSessionMediaRouter.kt`: Entry point (`HostValidator` gated by `FLAG_DEBUGGABLE`), auto-resume, `carContext.isDarkMode` sync to browser and `mirrorProController`, steering-wheel + audio-focus routing, browser metadata sync, reactive `CarWebInputScreen` push/pop, and selective top-screen invalidation (avoiding spurious `MirrorNavigationScreen` bar wakeups on browser/media metadata churn).
- `PreconditionScreen.kt`: 3-in-1 `ListTemplate` Hub (`Espelhamento`, `Browser Web`, `Media Player / IPTV`) with `Action.APP_ICON` and primary `Retomar` header action.
- `MirrorNavigationScreen.kt`: `NavigationTemplate` (`SurfaceCallback` incl. `onClick`/`onScroll`/`onFling`/`onScale`, `PanModeListener`, menu-wake handler registration, 4-action `ActionStrip`, and 4-icon `MapActionStrip` with `Action.PAN` + direct mode buttons).
- `CarBrowserMenuScreen.kt`, `CarBrowserMenuRows.kt`, `CarBrowserTabsScreen.kt`, `CarBrowserSearchScreen.kt`, `CarWebInputScreen.kt`: Multi-tab, Speed Dial, stream handoff, opt-in Eco Mode (720p/30fps), Video Fullscreen action, AdBlock/cookie-crusher, background audio, private mode, per-site overrides, and remote keyboard.
- `CarMediaCatalogScreen.kt`, `CarMediaGroupScreen.kt`, `CarMediaSearchScreen.kt`, `CarDisplayOptionsScreen.kt`, `CarMirrorProRows.kt`, `CarQuickAppsScreen.kt`, `CarMirrorTextInputScreen.kt`, `CarMirrorAdvancedScreen.kt`, `CarScreenDisplayActions.kt`, `CarAudioFocusManager.kt`, `KeelMediaSession.kt`: multi-playlist filter entries (`CarMediaPlaylist`), origin subtitles, real async refresh completion feedback, and global video brightness boost cycler (`buildBrightnessBoostOptionRow`) across Media, Browser, and Advanced Display screens.

## Verification & Invariant Tests
- `CarContractsTest.kt` (`@invariant INV-CB-01`), `CarBridgeScreensTest.kt` (`@invariant INV-CB-03`, `@invariant INV-CB-04`), `CarBridgeEnhancementsTest.kt`, `CarBrowserProScreensTest.kt`, `CarMirrorProScreensTest.kt`, `CarWebInputScreenTest.kt`, `CarMediaCatalogPlaylistsTest.kt`, `KeelCarAppServiceTest.kt` (`@invariant INV-CB-02`, `@invariant INV-CB-04`), `CarAudioFocusManagerTest.kt`, `KeelCarSessionAudioFocusTest.kt`, `KeelMediaSessionTest.kt`.
- Command: `./gradlew :core:car-bridge:testDebugUnitTest :core:car-bridge:detekt`.
