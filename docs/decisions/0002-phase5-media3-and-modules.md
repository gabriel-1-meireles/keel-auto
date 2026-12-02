# ADR-0002: Phase 5 Modules (`:feature:media-player`, `:feature:browser`) & Jetpack Media3 (`[S7]`)

- **Status:** Accepted (User-approved Phase 5 expansion — `[S7]` Supply-Chain Lock)

## Context
Phase 5 extends `keel-auto` beyond `MediaProjection` screen mirroring toward a modular Fermata-style car suite:
1. **`:feature:media-player`** — Local & IPTV/HLS video/audio playback directly to `GlMirrorRenderer` + `MediaLibraryService` for steering-wheel controls and browsable media trees.
2. **`:feature:browser`** — Offscreen `WebView` rendered into `Presentation` + `VirtualDisplay` (`VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY`), using native `dispatchTouchEvent` without `MediaProjection` or `AccessibilityService`.

## Approved New Dependencies (`gradle/libs.versions.toml`)
- `androidx.media3:media3-exoplayer` (`1.6.1`, surface `android`) — Hardware-accelerated media playback onto `Surface` with automatic `AudioFocus` handling
- `androidx.media3:media3-exoplayer-hls` (`1.6.1`, surface `android`) — HLS (`.m3u8` / IPTV) adaptive streaming support
- `androidx.media3:media3-session` (`1.6.1`, surface `android`) — `MediaLibraryService` and `MediaLibrarySession` for Android Auto media controls and resumption
- `androidx.media3:media3-common` (`1.6.1`, surface `android`) — Core `MediaItem`, `Player`, `AudioAttributes`, and `MediaMetadata` contracts

## Architectural Consequences
- `:core:car-bridge` remains isolated from `:feature:media-player` and `:feature:browser`, communicating strictly via `CarVideoSource`, `CarVideoSourceSwitcher`, and `CarCursorController` wired in `:app`.
- `:feature:browser` enforces `allowFileAccess = false`, `allowContentAccess = false`, and validates URL schemes (`http`/`https` only) before loading into `WebView`.
