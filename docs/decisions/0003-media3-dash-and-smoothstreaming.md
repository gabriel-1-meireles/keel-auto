# ADR-0003: Media3 DASH & SmoothStreaming Support (`[S7]`)

- **Status:** Accepted (IPTV crash remediation — `[S7]` Supply-Chain Lock)

## Context
IPTV/M3U playlists commonly mix HLS (`.m3u8`), MPEG-DASH (`.mpd`), and SmoothStreaming (`.ism`/`.isml`) channel URIs in the same catalog. When `MediaPlayerController` queues catalog items into `ExoPlayer.setMediaItems(...)`, `DefaultMediaSourceFactory` eagerly resolves every queued item's `MediaSource.Factory` via reflection and throws `IllegalStateException(ClassNotFoundException: androidx.media3.exoplayer.dash.DashMediaSource$Factory)` if a `.mpd` stream is present without `media3-exoplayer-dash`.

## Approved New Dependencies (`gradle/libs.versions.toml`)
- `androidx.media3:media3-exoplayer-dash` (`1.6.1`, surface `android`) — Official Google Jetpack Media3 extension (same `media3 = "1.6.1"` version pin and Google Maven provenance as existing Media3 dependencies); enables native MPEG-DASH (`.mpd`) IPTV stream decoding on `:feature:media-player` without third-party native blobs.
- `androidx.media3:media3-exoplayer-smoothstreaming` (`1.6.1`, surface `android`) — Official Google Jetpack Media3 extension (`media3 = "1.6.1"`); enables native SmoothStreaming (`.ism`/`.isml`) HTTP stream playback and prevents `SsMediaSource$Factory` reflection crashes in `DefaultMediaSourceFactory`.

## Security & Resilience Consequences
- Both artifacts share the pinned `media3` version catalog (`1.6.1`) and introduce zero additional runtime Android permissions or network cleavage exemptions.
- `MediaPlayerEngine.startQueueWithFallback` pairs this format support with deterministic runtime fallback to the selected item and `MediaPlayerStatus.ERROR` reporting on unplayable streams so malformed playlist entries never crash the process.
