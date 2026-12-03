# Architectural Symbol Map — `keel-auto`

## High Blast Radius Nodes (Top 10%, fan-in >= 3)
- `[⚠️ HIGH BLAST RADIUS]` `feature/media-player/src/test/kotlin/android/net/TestJvmUri.kt` (score `0.0250`, fan-in `12`)
- `[⚠️ HIGH BLAST RADIUS]` `core/mirroring/src/main/kotlin/com/keel/auto/core/mirroring/TransformSnapshot.kt` (score `0.0124`, fan-in `35`)
- `[⚠️ HIGH BLAST RADIUS]` `e2e/drivers/adb_driver.py` (score `0.0123`, fan-in `3`)
- `[⚠️ HIGH BLAST RADIUS]` `e2e/tests/context.py` (score `0.0108`, fan-in `6`)
- `[⚠️ HIGH BLAST RADIUS]` `e2e/drivers/image_assert.py` (score `0.0101`, fan-in `5`)
- `[⚠️ HIGH BLAST RADIUS]` `core/mirroring/src/main/kotlin/com/keel/auto/core/mirroring/MirrorTelemetry.kt` (score `0.0083`, fan-in `34`)
- `[⚠️ HIGH BLAST RADIUS]` `core/mirroring/src/main/kotlin/com/keel/auto/core/mirroring/GlTestPatternRenderer.kt` (score `0.0056`, fan-in `34`)
- `[⚠️ HIGH BLAST RADIUS]` `core/mirroring/src/main/kotlin/com/keel/auto/core/mirroring/CaptureDimensions.kt` (score `0.0055`, fan-in `33`)

## Registered Surfaces
- `android` (`frontend` / `synthesized`) -> `.`

## Living Module Contracts & Invariants
- `app` (`docs/modules/app.md`) | tables: `[]` | inv: `none`
- `browser` (`docs/modules/browser.md`) | tables: `[]` | inv: `INV-BRW-01, INV-BRW-02, INV-BRW-03, INV-BRW-04`
- `car-bridge` (`docs/modules/car-bridge.md`) | tables: `[]` | inv: `INV-CB-01, INV-CB-02, INV-CB-03, INV-CB-04, INV-CB-05`
- `input` (`docs/modules/input.md`) | tables: `[]` | inv: `INV-INP-01, INV-INP-02, INV-INP-03, INV-INP-04, INV-INP-05`
- `launcher` (`docs/modules/launcher.md`) | tables: `[]` | inv: `INV-LNC-01, INV-LNC-02, INV-LNC-03, INV-LNC-04, INV-LNC-05`
- `media-player` (`docs/modules/media-player.md`) | tables: `[]` | inv: `INV-MP-01, INV-MP-02, INV-MP-03, INV-MP-04`
- `mirroring` (`docs/modules/mirroring.md`) | tables: `[]` | inv: `INV-MIR-01, INV-MIR-02, INV-MIR-03, INV-MIR-04, INV-MIR-05, INV-MIR-06`
