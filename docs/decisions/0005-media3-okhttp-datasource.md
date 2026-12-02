# ADR-0005: Media3 OkHttp DataSource for HTTP/2 Pooled IPTV Streaming (`[S7]`)

- **Status:** Accepted (User-approved IPTV hardware & network optimization — `[S7]` Supply-Chain Lock)

## Context
Live IPTV playback over HLS (`.m3u8`) and MPEG-DASH (`.mpd`) fetches short media segments (`.ts`/`.m4s`) continuously over mobile 4G/5G networks from CDNs such as CloudFront, Impresa, and RTP. Android's `DefaultHttpDataSource` (`HttpURLConnection`) incurs higher TLS/TCP handshake overhead and inconsistent header handling (including restricted `Origin` header quirks on JVM) compared to HTTP/2 connection pooling. Replacing the HTTP transport inside `:feature:media-player` with Media3's official `OkHttpDataSource` enables HTTP/2 multiplexing, pooled TLS keep-alive sockets, reliable `User-Agent`/`Referer`/`Origin` propagation, and bounded in-memory session cookie persistence across redirects.

## Approved New Dependencies (`gradle/libs.versions.toml`)
- `androidx.media3:media3-datasource-okhttp` (`1.6.1`, surface `android` / `:feature:media-player`) — Official Google Jetpack Media3 DataSource extension sharing the exact pinned `media3 = "1.6.1"` version catalog and Google Maven provenance as existing Media3 dependencies (`media3-common`, `media3-exoplayer`, `media3-exoplayer-dash`, `media3-exoplayer-hls`, `media3-exoplayer-smoothstreaming`, `media3-session`).

## Security & Resilience Consequences
- Shares the existing `media3 = "1.6.1"` pin and introduces zero additional runtime Android permissions (reusing existing `INTERNET` and `WAKE_LOCK` in `:feature:media-player`).
- A single shared `OkHttpClient` instance with bounded `ConnectionPool(8, 5m)` and bounded `InMemoryCookieJar` (`128` domains × `64` cookies, pruning expired entries) avoids thread/socket leaks and unbounded memory growth.
- Per-stream `User-Agent`, `Referer`, and `Origin` headers continue to be sanitized (`sanitizeHeaderValue` stripping CRLF/ISO controls) and injected via `ResolvingDataSource`, while credentials remain redacted in error diagnostics (`INV-MP-01`).
