package com.keel.auto.feature.mediaplayer

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/** Bounded video ABR resolution ceiling tailored to the active Android Auto viewport. */
internal data class VideoResolutionCap(val maxWidth: Int, val maxHeight: Int)

/**
 * Hardware-accelerated IPTV playback tuning: HW-preferred async MediaCodec renderers with fallback,
 * fast-zapping live LoadControl, car-viewport ABR track selector, and HTTP/2 pooled OkHttp transport.
 */
@OptIn(UnstableApi::class)
internal object IptvHardwareTuning {
    const val MIN_CAP_VIDEO_WIDTH = 1_280
    const val MIN_CAP_VIDEO_HEIGHT = 720
    const val MAX_CAP_VIDEO_WIDTH = 1_920
    const val MAX_CAP_VIDEO_HEIGHT = 1_080

    const val MIN_BUFFER_MS = 12_000
    const val MAX_BUFFER_MS = 30_000
    const val BUFFER_FOR_PLAYBACK_MS = 1_500
    const val BUFFER_FOR_REBUFFER_MS = 3_000
    const val BACK_BUFFER_MS = 3_000

    private const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000L
    private const val DEFAULT_READ_TIMEOUT_MS = 30_000L
    private const val MAX_IDLE_CONNECTIONS = 1
    private const val KEEP_ALIVE_SECONDS = 15L
    private const val MAX_REQUESTS_PER_HOST = 1
    private const val MAX_TOTAL_REQUESTS = 4

    private val sharedCookieJar = InMemoryCookieJar()
    private val sharedConnectionPool = ConnectionPool(MAX_IDLE_CONNECTIONS, KEEP_ALIVE_SECONDS, TimeUnit.SECONDS)
    private val evictionExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "keel-iptv-pool-evict").apply { isDaemon = true }
        }
    private val sharedDispatcher =
        Dispatcher().apply {
            maxRequests = MAX_TOTAL_REQUESTS
            maxRequestsPerHost = MAX_REQUESTS_PER_HOST
        }

    private val sharedOkHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dispatcher(sharedDispatcher)
            .connectionPool(sharedConnectionPool)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(false)
            .connectTimeout(DEFAULT_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(DEFAULT_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .cookieJar(sharedCookieJar)
            .build()
    }

    /**
     * Creates a [DefaultRenderersFactory] prioritizing reliable hardware video decoders with decoder fallback,
     * respecting Media3's API-safe MediaCodec queueing mode (or forcing synchronous software video decoding
     * when [preferSoftwareVideoDecoder] is enabled after a silent hardware decoder stall).
     */
    fun createRenderersFactory(context: Context, preferSoftwareVideoDecoder: Boolean = false): DefaultRenderersFactory =
        DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            .apply {
                if (preferSoftwareVideoDecoder) {
                    forceDisableMediaCodecAsynchronousQueueing()
                }
            }
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(
                createHardwarePreferredCodecSelector(preferSoftwareVideo = preferSoftwareVideoDecoder)
            )

    /** Wraps [delegate] so video MIME types prefer reliable hardware (or software fallback) decoders. */
    fun createHardwarePreferredCodecSelector(
        delegate: MediaCodecSelector = MediaCodecSelector.DEFAULT,
        preferSoftwareVideo: Boolean = false
    ): MediaCodecSelector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
        val decoders = delegate.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
        if (mimeType.startsWith("video/", ignoreCase = true) && decoders.size > 1) {
            prioritizeHardwareDecoders(decoders, preferSoftwareVideo)
        } else {
            decoders
        }
    }

    /**
     * Stably orders [decoders] so reliable hardware-accelerated non-software codecs come first (or software
     * decoders when [preferSoftwareVideo] is set), demoting known-stalling virtualized decoders (`goldfish`).
     */
    fun prioritizeHardwareDecoders(
        decoders: List<MediaCodecInfo>,
        preferSoftwareVideo: Boolean = false
    ): List<MediaCodecInfo> = decoders.sortedBy { info ->
        when {
            isKnownUnreliableHardwareDecoder(info.name) -> 3
            preferSoftwareVideo && info.softwareOnly -> 0
            preferSoftwareVideo && !info.hardwareAccelerated -> 1
            preferSoftwareVideo -> 2
            info.hardwareAccelerated && !info.softwareOnly -> 0
            !info.softwareOnly -> 1
            else -> 2
        }
    }

    /** Creates a [DefaultLoadControl] tuned for fast IPTV live channel zapping and low RAM footprint. */
    fun createIptvLoadControl(): DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            MIN_BUFFER_MS,
            MAX_BUFFER_MS,
            BUFFER_FOR_PLAYBACK_MS,
            BUFFER_FOR_REBUFFER_MS
        )
        .setPrioritizeTimeOverSizeThresholds(true)
        .setBackBuffer(BACK_BUFFER_MS, false)
        .build()

    /** Creates a [DefaultTrackSelector] capped to the car display resolution with adaptive fallback enabled. */
    fun createTrackSelector(
        context: Context,
        targetWidth: Int = MAX_CAP_VIDEO_WIDTH,
        targetHeight: Int = MAX_CAP_VIDEO_HEIGHT
    ): DefaultTrackSelector {
        val cap = resolveVideoResolutionCap(targetWidth, targetHeight)
        return DefaultTrackSelector(context).apply {
            setParameters(
                buildUponParameters()
                    .setMaxVideoSize(cap.maxWidth, cap.maxHeight)
                    .setExceedVideoConstraintsIfNecessary(true)
                    .setAllowVideoMixedMimeTypeAdaptiveness(true)
                    .setAllowVideoNonSeamlessAdaptiveness(false)
                    .setForceLowestBitrate(false)
            )
        }
    }

    /** Resolves an HD-bounded ABR video ceiling from car display output dimensions without wasting 4K bandwidth. */
    fun resolveVideoResolutionCap(targetWidth: Int, targetHeight: Int): VideoResolutionCap =
        if (targetWidth <= 0 || targetHeight <= 0) {
            VideoResolutionCap(MAX_CAP_VIDEO_WIDTH, MAX_CAP_VIDEO_HEIGHT)
        } else {
            VideoResolutionCap(
                maxWidth = targetWidth.coerceIn(MIN_CAP_VIDEO_WIDTH, MAX_CAP_VIDEO_WIDTH),
                maxHeight = targetHeight.coerceIn(MIN_CAP_VIDEO_HEIGHT, MAX_CAP_VIDEO_HEIGHT)
            )
        }

    /** Updates [baseParams] with the resolved car-display video ceiling while preserving track overrides. */
    fun applyVideoOutputConstraints(
        baseParams: TrackSelectionParameters,
        targetWidth: Int,
        targetHeight: Int
    ): TrackSelectionParameters {
        val cap = resolveVideoResolutionCap(targetWidth, targetHeight)
        return baseParams
            .buildUpon()
            .setMaxVideoSize(cap.maxWidth, cap.maxHeight)
            .setForceLowestBitrate(false)
            .build()
    }

    /**
     * Creates an HTTP/2 connection-pooled [OkHttpDataSource.Factory] with session cookies and no hardcoded
     * User-Agent so per-stream headers from `ResolvingDataSource` are sent verbatim.
     */
    fun createHttpDataSourceFactory(
        connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Long = DEFAULT_READ_TIMEOUT_MS,
        redirectCookieGuard: Interceptor? = null
    ): OkHttpDataSource.Factory {
        val defaultTimeouts =
            connectTimeoutMs == DEFAULT_CONNECT_TIMEOUT_MS && readTimeoutMs == DEFAULT_READ_TIMEOUT_MS
        val client =
            if (defaultTimeouts && redirectCookieGuard == null) {
                sharedOkHttpClient
            } else {
                sharedOkHttpClient
                    .newBuilder()
                    .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
                    .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                    .apply {
                        if (redirectCookieGuard != null) {
                            addNetworkInterceptor(redirectCookieGuard)
                        }
                    }
                    .build()
            }
        return OkHttpDataSource.Factory(client)
    }

    /**
     * Evicts idle keep-alive sockets asynchronously on a background daemon thread so single-connection IPTV servers
     * release slots promptly without performing TLS `close_notify` socket I/O on the Android Main thread.
     */
    fun evictIdleConnections() {
        evictionExecutor.execute {
            runCatching { sharedConnectionPool.evictAll() }
        }
    }

    /** Clears in-memory HTTP session cookies (used by unit tests for isolation). */
    fun clearSessionCookies() {
        sharedCookieJar.clear()
    }
}

private fun isKnownUnreliableHardwareDecoder(codecName: String): Boolean =
    codecName.startsWith("c2.goldfish.", ignoreCase = true) ||
        codecName.startsWith("omx.goldfish.", ignoreCase = true)

/**
 * Network interceptor scrubbing manual browser-handoff `Cookie` headers whenever an HTTP 30x
 * redirect crosses hosts or downgrades from `https://` to `http://`.
 */
internal class RedirectCookieScrubInterceptor(private val headerRegistry: StreamHeaderRegistry) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val scopedHeaders = if (request.header("Cookie") != null) headerRegistry.resolveCookieScope() else null
        val shouldStrip =
            scopedHeaders != null &&
                !StreamHeaderRegistry.isRequestAllowedForCookie(
                    requestScheme = request.url.scheme,
                    requestHost = request.url.host,
                    cookieDomain = scopedHeaders.cookieDomain,
                    secureOnly = scopedHeaders.cookieSecureOnly
                )
        val sanitizedRequest =
            if (shouldStrip) {
                request.newBuilder().removeHeader("Cookie").build()
            } else {
                request
            }
        return chain.proceed(sanitizedRequest)
    }
}

/** Bounded, thread-safe in-memory [CookieJar] preserving tokenized IPTV redirect cookies across HLS/DASH segments. */
internal class InMemoryCookieJar(private val nowMsProvider: () -> Long = System::currentTimeMillis) : CookieJar {
    private val cookiesByDomain = ConcurrentHashMap<String, ConcurrentHashMap<String, Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val nowMs = nowMsProvider()
        cookies.forEach { cookie ->
            val domain = cookie.domain.lowercase()
            if (!cookiesByDomain.containsKey(domain) && cookiesByDomain.size >= MAX_COOKIE_DOMAINS) {
                return@forEach
            }
            val bucket = cookiesByDomain.computeIfAbsent(domain) { ConcurrentHashMap() }
            val key = "${cookie.name}|${cookie.path}"
            if (cookie.expiresAt <= nowMs) {
                bucket.remove(key)
            } else if (bucket.containsKey(key) || bucket.size < MAX_COOKIES_PER_DOMAIN) {
                bucket[key] = cookie
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val nowMs = nowMsProvider()
        val matched = mutableListOf<Cookie>()
        cookiesByDomain.values.forEach { bucket ->
            val iterator = bucket.entries.iterator()
            while (iterator.hasNext()) {
                val cookie = iterator.next().value
                if (cookie.expiresAt <= nowMs) {
                    iterator.remove()
                } else if (cookie.matches(url)) {
                    matched += cookie
                }
            }
        }
        return matched
    }

    fun clear() {
        cookiesByDomain.clear()
    }

    private companion object {
        const val MAX_COOKIE_DOMAINS = 128
        const val MAX_COOKIES_PER_DOMAIN = 64
    }
}
