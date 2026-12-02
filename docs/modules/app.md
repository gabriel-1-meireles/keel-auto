# Module Contract: `app`

- **Scope:** Application composition root wiring `:core:car-bridge`, `:core:mirroring`, `:core:input`, `:feature:launcher`, `:feature:media-player`, and `:feature:browser` (`KeelAutoApplication`, `AppPreferencesStore`, `MainActivity`, `SharedLinkExtractor`, tabbed UI sections, `KeelTheme`, `MirrorControlUiState`, adaptive launcher icon, R8 release config, and `carbridge` adapters).
- **Owned Tables:** none
- **Domain Required:** false
- **Max Complexity:** AST <= 15

## Business Rules & Non-Negotiable Invariants
- `:app` is the single wiring boundary connecting `:core:car-bridge` contracts (`CarVideoSource`, `CarVideoSourceSwitcher`, `CarCursorController`, `CarInputSink`, `MirrorSessionController`, `CarAppProfileController`, `CarBrowserController`, `CarMediaController`) to concrete `:core:mirroring`, `:core:input`, `:feature:launcher`, `:feature:media-player`, and `:feature:browser` implementations via `CarBridgeProvider` and `OverlayManagerProvider`.
- `KeelAutoApplication` lazily initializes `appScope`, `GlMirrorRenderer`, `OverlayManager`, `MediaPlayerController`, `OffscreenBrowserController`, `AppProfileStore`, `AppPreferencesStore`, `VirtualCursorController`, `AppCarProfileController`, and `CompositeCarVideoSource`; wires `AppCarBrowserController` stream handoff into `playMediaUri(...)` and resolves phone address-bar queries via `loadUrlOrSearch(...)`; releases initialized controllers on `onTerminate()`.
- `MainActivity` (`launchMode="singleTop"`) handles `ACTION_SEND` (`text/plain`) and `ACTION_VIEW` (`http`/`https`) via `SharedLinkExtractor` (strict `http`/`https` sanitization -> Browser tab + `WEB_BROWSER` car mode), orchestrates Android 13+ permissions, SAF bookmark JSON import/export, and hosts `KeelAutoTheme` + `MainTabbedScreen` (`>= 48dp` touch targets, `tabular-nums`, max 1 primary `Button` per card, zero raw `#hex`).
- Release builds (`app/build.gradle.kts`) enable R8 (`isMinifyEnabled = true`), resource shrinking (`isShrinkResources = true`), `pt`/`en` resource configs, and adaptive launcher icon.

## Public Seams & Contracts
- `KeelAutoApplication.kt`, `MirrorProRuntimeCoordinator.kt`, `AutoDndController.kt`, `MirrorQuickSettingsTileService.kt`, `AppPreferencesStore.kt`, `SharedLinkExtractor.kt`: Application root, Phase 8 Mirroring Pro coordinator (GL visual config, Auto-DND save/restore, global dimmer, runtime OSD alerts for thermal/DRM/lock/visibility), Quick Settings tile, and persisted preferences.
- `MainActivity.kt`, `DashboardTabSection.kt`, `GlobalSettingsSheets.kt`, `ActiveModeBanner.kt`, `MirrorTabSection.kt`, `MirrorStatusCard.kt`, `SourceControlSection.kt`, `MirrorProSettingsCard.kt`: 4-tab shell (`Início`, `Espelho`, `Média`, `Browser`) separating global car/system settings & Car Launcher/Dock in the Dashboard from mode-specific controls and `ActiveModeBanner` quick switching.
- `BrowserTabSection.kt`, `BrowserRemoteInputCard.kt`, `BrowserTabsAndStreamCard.kt`, `BrowserBookmarksCard.kt`, `BrowserPrivacyCard.kt`, `BrowserHistoryCard.kt`: Phone Browser tab.
- `MediaTabSection.kt`, `MediaCatalogCard.kt`, `MediaPlaylistsSection.kt`, `MediaPlaylistEditorSheet.kt`, `MediaPlaylistGroupsSheet.kt`, `MediaSheets.kt`, `KeelTheme.kt`, `KeelUiComponents.kt`, `MirrorControlUiState.kt`: segmented `Canais | Listas` IPTV manager, indexed search/filters, Coil channel logos, M3U/Xtream/File/Text editor, and per-list group visibility sheet.
- `carbridge/CarMediaAndBrowserAdapters.kt`, `carbridge/CompositeCarVideoSource.kt`, `carbridge/AppCarProfileController.kt`, `carbridge/AppMirrorProController.kt`, `carbridge/AccessibilityCarInputSink.kt`: Stable viewport & Menu pill/safe-area margin tap interception, browser viewport resize gating, mirror fling/pinch-zoom gestures, tap ripple, one-shot long-press, surface-detach auto-pause/resume, and `CarMirrorProController` wiring.

## Verification & Invariant Tests
- Manifest & build config verified in `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/automotive_app_desc.xml`, and `app/build.gradle.kts`.
- Unit tests in `AppModuleBoundaryTest.kt`, `SharedLinkExtractorTest.kt`, `Phase2MirrorWiringTest.kt`..`Phase8MirrorProWiringTest.kt`.
- Command: `./gradlew :app:testDebugUnitTest :app:detekt`.
