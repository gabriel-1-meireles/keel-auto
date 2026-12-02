# ADR-0004: Room SQLite for Large IPTV Catalogs & Coil Compose for Channel Logos (`[S7]`)

- **Status:** Accepted (User-approved during `/grill-me` design review — `[S7]` Supply-Chain Lock)

## Context
Real-world M3U and Xtream Codes IPTV playlists routinely contain 10,000–50,000+ channels (10–50 MB). Storing the entire catalog as a single JSON blob inside `SharedPreferences` creates memory pressure, UI jank, and prevents indexed search, pagination, and transactional per-playlist synchronization. Additionally, rendering channel logos (`tvg-logo` / Xtream `stream_icon`) in the phone UI requires asynchronous image fetching and disk/memory caching without storing inline `Bitmap` payloads in database/domain models (`INV-MP-01`).

## Approved New Dependencies (`gradle/libs.versions.toml`)
- `com.google.devtools.ksp` (`2.1.20-2.0.1`) — Official Kotlin Symbol Processing plugin matching `kotlin = "2.1.20"`, used by Room compiler in `:feature:media-player`.
- `androidx.room:room-runtime`, `androidx.room:room-ktx`, `androidx.room:room-compiler` (`2.7.1`, surface `android` / `:feature:media-player`) — Official Jetpack Room SQLite persistence for `iptv_playlists`, `media_channels`, and `resume_positions` with indexed search, group aggregation, and transactional per-playlist sync.
- `io.coil-kt:coil-compose` (`2.7.0`, surface `android` / `:app`) — Lightweight Kotlin-first Compose async image loader for rendering validated `http`/`https` channel `logoUrl` entries on the phone UI while keeping zero `Bitmap` payloads in `:feature:media-player` models and database rows.

## Security & Resilience Consequences
- All `logoUrl` values are sanitized to `http`/`https` schemes only before storage or rendering.
- Xtream Codes passwords are encrypted at rest via Android Keystore (`AES/GCM/NoPadding`) with masked UI presentation and credential redaction in error messages and logs.
- Legacy `SharedPreferences` (`keel_media_catalog`) entries are migrated automatically into Room once on upgrade, and pure-JVM unit tests continue running fast via the `MediaCatalogRepository` abstraction.
