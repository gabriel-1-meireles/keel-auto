# Module Contract: `browser`

- **Scope:** Offscreen multi-tab `WebView` pool rendered into `Presentation` + private `VirtualDisplay` (`VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY`) with native `MotionEvent` touch/fling/pinch injection, curated host-based ad/tracker + GDPR cookie-banner filtering, per-site overrides/allowlist, HTML5 media bridge, stream detection, OKLCH Speed Dial, privacy mode/data cleaner, configurable search engines, preference/session persistence, and strict URL sanitization.
- **Owned Tables:** none
- **Domain Required:** true
- **Max Complexity:** AST <= 15

## Business Rules & Non-Negotiable Invariants
- `[INV-BRW-01]` `BrowserUrlValidator` permits only `http://` and `https://` URLs (auto-prefixing `https://` for bare hostnames) and rejects `javascript:`, `file://`, `content://`, and `data:` schemes.
- `[INV-BRW-02]` `OffscreenBrowserController` creates a private `VirtualDisplay` with `mediaProjection = null` and `VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or VIRTUAL_DISPLAY_FLAG_PRESENTATION` bound to `MirrorInputSurfaceSink`.
- `[INV-BRW-03]` `CarWebPresentation` disables file/content access (`allowFileAccess = false`, `allowContentAccess = false`, `setSupportMultipleWindows(false)`) and dispatches `MotionEvent.obtain` taps/swipes/flings directly onto `rootView.dispatchTouchEvent(...)`.
- `[INV-BRW-04]` `:feature:browser` never imports `:core:car-bridge`, `MediaProjection`, or `AccessibilityService`.

## Public Seams & Contracts
- `BrowserState.kt` & `BrowserBookmarksCodec.kt`: `BrowserBookmark`, `BrowserSearchEngine`, `BrowserHistoryEntry`, `BrowserInputRequest`, `BrowserUiState` (multi-tab summaries, `canGoForward`, `loadProgress`, `isSpeedDialVisible`, `isCookieBannerBlockEnabled`, `isBackgroundAudioEnabled`, `isPrivateMode`, `isCarDarkMode`, `blockedAdCount`, `adBlockAllowlist`, `siteOverrides`, `detectedStream`, `webMediaState`), `BrowserUrlValidator`, `BrowserProtectedMediaPolicy`, `BrowserBookmarksStore`, and pure-Kotlin `BrowserBookmarksCodec`.
- `BrowserAdBlocker.kt`, `BrowserPageScripts.kt`, `BrowserSiteSettings.kt` & `BrowserSiteSettingsCodec.kt`: Curated `assets/adblock_hosts.txt` loader + per-host allowlist/counter, `BrowserUserAgentPolicy` (strips `; wv` for OAuth/Google logins), `BrowserPageScripts.SAME_TAB_LINK_BRIDGE_JS` (`target="_blank"` same-tab redirect), `BrowserCookieBannerCss`, and per-host `BrowserSiteOverride` persistence/resolution.
- `WebMediaBridge.kt`, `BrowserStreamDetector.kt`, `BrowserSpeedDialHtml.kt`, `BrowserTabManager.kt`, `BrowserDataCleaner.kt`: HTML5 `<video>`/`<audio>` steering-wheel & audio-focus bridge, `.m3u8`/`.mpd`/`.mp4`/`.webm` stream detector for Media Player handoff, OKLCH dark/light Speed Dial HTML generator, 4-tab `BrowserTabManager`, and granular `BrowserClearTarget` cleaner.
- `CarWebPresentation.kt`, `BrowserOverlayChromeHost.kt`, `BrowserWebViewPool`: Hardened `WebView` pool preserving sessions across mode switches (with optional background audio), fullscreen `canGoBack` fix, slim top progress bar, native dark/light error overlay, `onRenderProcessGone` auto-recovery, safe JS dialog/SSL handlers, `dispatchFling`/`dispatchScale` (`zoomBy`), and `WebInputBridge`.
- `OffscreenBrowserController.kt`, `BrowserBookmarksCoordinator.kt`, `BrowserPreferencesCoordinator.kt`, `BrowserPreferencesStore.kt`: Lifecycle-safe coordinator exposing tabs (`createTab`, `switchTab`, `closeTab`, `openSpeedDial`), nav (`goBack`, `goForward`, `reload`, `stopLoading`), bookmarks (`add`/`update`/`move`/`remove`/`exportBookmarksJson`/`importBookmarksJson`), per-site overrides/allowlist, privacy/data clearing, dark-mode sync, media/audio-focus commands, and fling/scale input.

## Verification & Invariant Tests
- `BrowserUrlValidatorTest.kt` (`@invariant INV-BRW-01`, `@invariant INV-BRW-04`), `BrowserAdBlockerTest.kt`, `BrowserPreferencesStoreTest.kt`, `OffscreenBrowserStateTest.kt` (`@invariant INV-BRW-02`, `@invariant INV-BRW-03`), `OffscreenBrowserControllerTest.kt`, `WebInputBridgeTest.kt`, `BrowserProFeaturesTest.kt`, and `BrowserControllerProTest.kt`.
- Command: `./gradlew :feature:browser:testDebugUnitTest :feature:browser:detekt` & `./scripts/harness.sh test-ui-unit`.
