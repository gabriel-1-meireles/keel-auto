# ADR-0001: Initial Stack Dependencies (`keel-auto`)

- **Status:** Accepted (Day-Zero Seeded Baseline — `[S7]` Supply-Chain Lock)

## Approved Baseline Packages
- `com.android.application` (`8.9.1`, surface `android`) — Android Gradle Plugin for `:app` packaging (`minSdk 29`, `targetSdk 35`)
- `com.android.library` (`8.9.1`, surface `android`) — Android Gradle Plugin for modular `:core:*` and `:feature:*` isolation
- `org.jetbrains.kotlin.android` (`2.1.20`, surface `android`) — Kotlin Android compiler plugin
- `org.jetbrains.kotlin.plugin.compose` (`2.1.20`, surface `android`) — Kotlin Compose compiler plugin for phone launcher/onboarding UI
- `io.gitlab.arturbosch.detekt` (`1.23.8`, surface `android`) — Static analysis for Kotlin complexity, boundaries, and code quality
- `org.jlleitschuh.gradle.ktlint` (`14.2.0`, surface `android`) — Kotlin formatting and lint checks
- `androidx.core:core-ktx` (`1.16.0`, surface `android`) — AndroidX Kotlin extensions
- `androidx.lifecycle:lifecycle-runtime-ktx` (`2.9.0`, surface `android`) — Lifecycle-aware coroutine scopes for Activity/Session orchestration
- `androidx.activity:activity-compose` (`1.10.1`, surface `android`) — Jetpack Compose integration for `MainActivity` / `CarLauncherActivity`
- `androidx.compose:compose-bom` (`2025.05.00`, surface `android`) — Jetpack Compose BOM aligning UI/Material3 versions for `compileSdk 35`
- `androidx.compose.ui:ui` (BOM `2025.05.00`, surface `android`) — Jetpack Compose UI runtime
- `androidx.compose.ui:ui-tooling-preview` (BOM `2025.05.00`, surface `android`) — Compose preview annotations
- `androidx.compose.material3:material3` (BOM `2025.05.00`, surface `android`) — Material 3 components mapped to `DESIGN.md` OKLCH palette
- `androidx.car.app:app` (`1.7.0`, surface `android`) — Jetpack Car App Library (`CarAppService`, `NavigationTemplate`, `SurfaceCallback`)
- `androidx.car.app:app-projected` (`1.7.0`, surface `android`) — Projected Android Auto host support
- `androidx.car.app:app-testing` (`1.7.0`, surface `android`) — `TestCarContext` and template unit testing for Android Auto
- `org.jetbrains.kotlinx:kotlinx-coroutines-android` (`1.10.2`, surface `android`) — Structured concurrency and `StateFlow` orchestration across modules
- `org.jetbrains.kotlinx:kotlinx-coroutines-test` (`1.10.2`, surface `android`) — Deterministic coroutine/flow unit testing
- `junit:junit` (`4.13.2`, surface `android`) — JVM unit test runner across Gradle modules
