---
format_version: 2
preset: dark-tech
archetype: dark-technical
shell_topology: bottom-dock-spatial
surface_style: tonal-layered
corner_profile: organic-soft
chromatic_strategy: dark-first-instrument
platform_overlays: [android-native]
color_space: oklch
theme_policy: "light-dark-system"
density: "comfortable"
dials: { variance: 5, motion_intensity: 6, visual_density: 5 }
context:
  audience: "Android Auto drivers and phone companion users"
  environment: "In-vehicle daylight and night cabin, one-handed thumb operation"
  primary_task: "Mirroring control, media queue playback, offscreen browser, and car launcher setup"
  brand_adjectives: "native, tactile, calm, precise"
tokens:
  bg-canvas-light: "oklch(0.978 0.004 240.0)"
  bg-sunken-light: "oklch(0.952 0.006 240.0)"
  bg-surface-light: "oklch(0.995 0.002 240.0)"
  bg-elevated-light: "oklch(1.000 0.000 0)"
  bg-overlay-light: "oklch(0.992 0.003 240.0)"
  fg-primary-light: "oklch(0.175 0.016 240.0)"
  fg-secondary-light: "oklch(0.360 0.016 240.0)"
  fg-muted-light: "oklch(0.465 0.015 240.0)"
  border-hairline-light: "oklch(0.895 0.008 240.0)"
  border-control-light: "oklch(0.570 0.015 240.0)"
  ring-focus-light: "oklch(0.485 0.080 195.0)"
  accent-primary-light: "oklch(0.485 0.080 195.0)"
  accent-hover-light: "oklch(0.435 0.070 195.0)"
  accent-fg-light: "oklch(0.990 0.003 240.0)"
  bg-canvas-dark: "oklch(0.125 0.010 240.0)"
  bg-sunken-dark: "oklch(0.102 0.008 240.0)"
  bg-surface-dark: "oklch(0.168 0.012 240.0)"
  bg-elevated-dark: "oklch(0.212 0.014 240.0)"
  bg-overlay-dark: "oklch(0.245 0.015 240.0)"
  fg-primary-dark: "oklch(0.955 0.006 240.0)"
  fg-secondary-dark: "oklch(0.775 0.012 240.0)"
  fg-muted-dark: "oklch(0.675 0.014 240.0)"
  border-hairline-dark: "oklch(0.255 0.014 240.0)"
  border-control-dark: "oklch(0.600 0.016 240.0)"
  ring-focus-dark: "oklch(0.740 0.105 192.0)"
  accent-primary-dark: "oklch(0.740 0.105 192.0)"
  accent-hover-dark: "oklch(0.785 0.095 192.0)"
  accent-fg-dark: "oklch(0.135 0.014 240.0)"
  status-success: "oklch(0.560 0.140 152.0)"
  status-warning: "oklch(0.650 0.130 78.0)"
  status-danger: "oklch(0.555 0.175 27.0)"
typography:
  font-display: "'IBM Plex Sans', system-ui, sans-serif"
  font-sans: "'IBM Plex Sans', system-ui, sans-serif"
  font-mono: "'IBM Plex Mono', 'JetBrains Mono', ui-monospace, monospace"
  measure-ch: "66ch"
radius: { xs: "0.5rem", sm: "0.75rem", md: "1rem", lg: "1.25rem", xl: "1.75rem" }
motion: { micro_ms: "110ms", popover_ms: "180ms", modal_enter_ms: "240ms", modal_exit_ms: "160ms", ease_out: "cubic-bezier(0.22, 1, 0.36, 1)" }
page_archetypes: [IndexTableLayout, DetailSplitLayout, FocusedFormLayout, DashboardGridLayout, WorkspaceCanvasLayout, AuthOnboardingLayout]
---
# Design System Contract — Material 3 Expressive Tonal (`keel-auto` / `android-native`)

- **Compose OKLCH + Material You Contract (`KeelTheme.kt` / `LauncherTheme.kt`):** `DESIGN.md` OKLCH tokens map directly via `ColorSpaces.Oklab` into Material 3 `ColorScheme` (`surfaceContainerLowest`..`surfaceContainerHighest`, brand-tinted `primaryContainer`/`secondaryContainer`, `tertiary`, `errorContainer`) and `KeelExtendedColors`, with opt-in Android 12+ `dynamicDarkColorScheme`/`dynamicLightColorScheme`. Zero `#hex`, `rgb()`, `hsl()`, or raw palettes.
- **Visual Signature Motif (Android 15/16 Native Tonal Craft):** Borderless Material 3 tonal surface stepping (`surfaceContainerLow` -> `surfaceContainer` -> `surfaceContainerHigh`), expressive rounded corners (`16dp`–`24dp`), `TopAppBar` scroll-reactive tonal transitions, native `SingleChoiceSegmentedButtonRow` selectors, tactile Quick Settings tiles, `ModalBottomSheet` progressive disclosure, `KeelMotionSpecs` Spatial vs. Effect springs (`DampingRatioNoBouncy` on color/alpha), and `LocalHapticFeedback` actuation.
- **Visual Anti-Slop & Rejection Log:** Max 1 primary `Button` per view; rejected bordered card-inside-card soup (`KeelMetricTile` uses borderless tonal cells), Material 2 bar dividers/drop shadows, `rememberSystemUiController()`, decorative emojis, neon glows, pure `#000`/`#FFF` halation, and layout-blocking animations; enforce `48dp` touch floor, `.sp`-only typography (200% font scale resilient), `tabularNums()` on live telemetry, and `LazyColumn` stable `key`/`contentType`.
- **Primitives & 4 States (`KeelUiComponents.kt`):** Reuse `KeelSectionCard` (borderless tonal), `KeelGroupedList` / `KeelSettingsRow`, `KeelQuickTile`, `KeelExpandableSection` (`graphicsLayer` chevron + spatial spring), `KeelStatusPill`, `KeelAlertBanner`, `KeelEmptyState`, `KeelToggleRow`, and `KeelMetricStrip` across Loading, Empty (CTA), Error (Retry), and Active states.
