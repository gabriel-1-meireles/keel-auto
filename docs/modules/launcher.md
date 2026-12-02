# Module Contract: `launcher`

- **Scope:** Landscape `CarLauncherActivity`, `LauncherScreen` Compose grid + favorites/search, `AppCatalogRepository`, `AppProfileStore`/`AppProfilePolicy` (per-app landscape/scale preferences), and `OverlayManager`.
- **Owned Tables:** none
- **Domain Required:** true
- **Max Complexity:** AST <= 15

## Business Rules & Non-Negotiable Invariants
- `[INV-LNC-01]` `LauncherStateReducer` preserves deterministic ordering (pinned favorites first, then alphabetical by label), case-insensitive search filtering, and 4-state (`Loading`, `Empty`, `Error`, `Success`) resolution.
- `[INV-LNC-02]` `OverlayManager` verifies `Settings.canDrawOverlays(context)` before attaching `TYPE_APPLICATION_OVERLAY` views (`FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE or FLAG_LAYOUT_NO_LIMITS` for 1x1 `SCREEN_ORIENTATION_LANDSCAPE`), and detaches all overlay views idempotently on disable or `release()`.
- `[INV-LNC-03]` `:feature:launcher` respects unidirectional DAG (`:app -> :feature:launcher -> :core:input`), never importing `:core:car-bridge` or `:core:mirroring`, and stores only non-sensitive favorite package names and display profiles in `SharedPreferences`.
- `[INV-LNC-04]` `LauncherTheme` and `LauncherScreen` / `CarLauncherActivity` map `DESIGN.md` OKLCH `dark-tech` tokens via `ColorSpaces.Oklab` (`light-dark-system`) with max 1 primary CTA and `>= 48dp` touch targets.
- `[INV-LNC-05]` `AppProfilePolicy` resolves per-app `AppDisplayProfile` (`forceLandscape`, `scaleModeName`) deterministically and applies it on app launch without mutating unrelated apps.

## Public Seams & Contracts
- `LauncherUiState.kt`, `LauncherTheme.kt`, `LauncherScreen.kt`, `ScreenDimOverlay.kt`, `AppProfileDialog.kt`, & `CarLauncherActivity.kt`: Pure-JVM `LaunchableApp` + `LauncherUiState`, `LauncherScreen`, `ScreenDimOverlay`, scrollable `AppProfileDialog` (editing `forceLandscape`, `scaleMode`, `cropSystemBars`, `dimPhoneScreen`, `nightFilter`, `fpsCap`, `rotationDegrees` with `LauncherTheme` OKLCH tokens, max 1 primary `Button`, `>= 48dp` targets), and `CarLauncherActivity`.
- `AppCatalogRepository.kt`, `OverlayManager.kt` (`OverlayManagerProvider`), & `FloatingDockTouchListener.kt`: Bounded icon loader, `loadFavoriteApps()`, per-app profile persistence, and `OverlayManager` (`landscapeSlot`, collapsible/draggable `dockSlot`, and 1x1 invisible `dimmerSlot` with `FLAG_KEEP_SCREEN_ON` + `screenBrightness = 0.01f` global phone dimmer).
- `AppProfilePolicy.kt` & `AppProfileStore.kt`: Backward-compatible `v1` per-app `AppDisplayProfile` persistence and resolution (`forceLandscape`, `scaleMode`, `cropSystemBars`, `fpsCap`, `dimPhoneScreen`, `nightFilter`, `rotationDegrees`).

## Verification & Invariant Tests
- `feature/launcher/src/test/kotlin/com/keel/auto/feature/launcher/LauncherStateTest.kt` (`@invariant INV-LNC-01`, `@invariant INV-LNC-03`).
- `feature/launcher/src/test/kotlin/com/keel/auto/feature/launcher/OverlayManagerContractTest.kt` (`@invariant INV-LNC-02`).
- `feature/launcher/src/test/kotlin/com/keel/auto/feature/launcher/LauncherThemeContractTest.kt` (`@invariant INV-LNC-04`).
- `feature/launcher/src/test/kotlin/com/keel/auto/feature/launcher/AppProfilePolicyTest.kt`, `AppCatalogProfilesTest.kt`, & `MirrorProLauncherTest.kt` (`@invariant INV-LNC-01`, `@invariant INV-LNC-02`, `@invariant INV-LNC-05`).
- Command: `./scripts/harness.sh test-ui-unit` & `./scripts/harness.sh typecheck`.
