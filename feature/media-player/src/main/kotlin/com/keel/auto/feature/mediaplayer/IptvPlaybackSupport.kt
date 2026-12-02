package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import java.net.ConnectException
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.util.Base64
import javax.net.ssl.SSLException

/**
 * IPTV-resilient Media3 helpers: cookie propagation, MPEG-TS/HLS extractor tuning,
 * MIME inference, Xtream `.m3u8` <-> `.ts` fallback, and actionable error diagnostics.
 */
internal object IptvPlaybackSupport {
    const val DEFAULT_PLAYER_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Mobile Safari/537.36"

    private const val TS_EXTRACTOR_FLAGS = 0
    private const val TS_PACKET_SIZE = 188
    private const val TS_SEARCH_PACKETS = 2_600
    private const val TS_TIMESTAMP_SEARCH_BYTES = TS_PACKET_SIZE * TS_SEARCH_PACKETS
    private val XTREAM_LIVE_REGEX =
        Regex("""^(https?://[^/]+/live/[^/]+/[^/]+/\d+)\.(m3u8|ts)(\?.*)?$""", RegexOption.IGNORE_CASE)
    private const val HTTP_STATUS_CONNECTION_LIMIT = 509
    private val HTTP_RETRYABLE_XTREAM_CODES = setOf(403, 404, 405, 500, 502, 503, HTTP_STATUS_CONNECTION_LIMIT)

    private val cookieInitLock = Any()

    /** Ensures a process-wide [CookieManager] is installed when Android defaults [CookieHandler] to `null`. */
    fun ensureCookieHandler() {
        if (CookieHandler.getDefault() != null) return
        synchronized(cookieInitLock) {
            if (CookieHandler.getDefault() == null) {
                CookieHandler.setDefault(CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER))
            }
        }
    }

    /** Routes HTTP(S) directly to [httpFactory] and local/content URIs to [defaultFactory]. */
    @OptIn(UnstableApi::class)
    fun createSchemeRoutingFactory(
        httpFactory: DataSource.Factory,
        defaultFactory: DataSource.Factory
    ): DataSource.Factory = DataSource.Factory { SchemeRoutingDataSource(httpFactory, defaultFactory) }

    /** Creates a [MediaSource.Factory] tuned for live IPTV HLS, MPEG-DASH (ClearKey), and MPEG-TS streams. */
    @OptIn(UnstableApi::class)
    fun createMediaSourceFactory(
        context: Context,
        dataSourceFactory: DataSource.Factory,
        headerRegistry: StreamHeaderRegistry = StreamHeaderRegistry()
    ): MediaSource.Factory {
        val extractorsFactory =
            DefaultExtractorsFactory()
                .setConstantBitrateSeekingEnabled(true)
                .setTsExtractorFlags(TS_EXTRACTOR_FLAGS)
                .setTsExtractorTimestampSearchBytes(TS_TIMESTAMP_SEARCH_BYTES)
        val errorPolicy: LoadErrorHandlingPolicy = IptvLoadErrorHandlingPolicy()
        val defaultFactory =
            DefaultMediaSourceFactory(context, extractorsFactory)
                .setDataSourceFactory(dataSourceFactory)
                .setLoadErrorHandlingPolicy(errorPolicy)
        val hlsFactory =
            HlsMediaSource.Factory(dataSourceFactory)
                .setExtractorFactory(DefaultHlsExtractorFactory(TS_EXTRACTOR_FLAGS, true))
                .setAllowChunklessPreparation(true)
                .setLoadErrorHandlingPolicy(errorPolicy)
        return IptvMediaSourceFactory(
            context = context,
            dataSourceFactory = dataSourceFactory,
            extractorsFactory = extractorsFactory,
            defaultFactory = defaultFactory,
            hlsFactory = hlsFactory,
            headerRegistry = headerRegistry,
            tsFlags = TS_EXTRACTOR_FLAGS,
            initialLoadErrorPolicy = errorPolicy
        )
    }

    /** Converts Kodi ClearKey `<kidHex>:<keyHex>` (or JSON JWK) into W3C ClearKey JSON for [LocalMediaDrmCallback]. */
    fun buildClearKeyJson(rawSpec: String): String? {
        val trimmed = rawSpec.trim()
        return when {
            trimmed.isEmpty() -> null
            trimmed.startsWith("{") && trimmed.contains("\"keys\"") -> trimmed
            else -> encodeClearKeyHexPairs(trimmed)
        }
    }

    /** Infers explicit Media3 MIME type hints for IPTV URLs that Media3's extension check misses. */
    fun inferMimeType(rawUri: String): String? {
        val parsed = runCatching { URI(rawUri.trim()) }.getOrNull() ?: return null
        val path = parsed.path.orEmpty().lowercase()
        val query = parsed.rawQuery.orEmpty().lowercase()
        return when {
            path.endsWith(".m3u8") || path.endsWith(".m3u") -> MimeTypes.APPLICATION_M3U8
            hasHlsQueryHint(query) -> MimeTypes.APPLICATION_M3U8
            path.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
            path.endsWith(".ism") || path.endsWith(".isml") || path.endsWith(".ism/manifest") ->
                MimeTypes.APPLICATION_SS
            else -> null
        }
    }

    /** Swaps Xtream live stream extension `.m3u8` <-> `.ts` for single-shot fallback recovery. */
    fun resolveXtreamAlternateUri(rawUri: String): String? {
        val match = XTREAM_LIVE_REGEX.matchEntire(rawUri.trim()) ?: return null
        val prefix = match.groupValues[1]
        val currentExt = match.groupValues[2].lowercase()
        val query = match.groupValues[3]
        val nextExt = if (currentExt == "m3u8") "ts" else "m3u8"
        return "$prefix.$nextExt$query"
    }

    /** Returns `true` when [error] represents a container/extractor mismatch suitable for HLS retry. */
    @OptIn(UnstableApi::class)
    fun isUnrecognizedContainerError(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            findCause(error, UnrecognizedInputFormatException::class.java) != null

    /** Returns `true` when [error] indicates HLS manifest parsing failed (candidate for progressive TS retry). */
    fun isManifestParseError(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED

    /** Returns `true` when an Xtream `.m3u8`/`.ts` URL error is a strong candidate for extension fallback. */
    @OptIn(UnstableApi::class)
    fun shouldRetryXtreamAlternate(error: PlaybackException): Boolean {
        val httpError = findCause(error, HttpDataSource.InvalidResponseCodeException::class.java)
        return (httpError != null && httpError.responseCode in HTTP_RETRYABLE_XTREAM_CODES) ||
            isManifestParseError(error) ||
            isUnrecognizedContainerError(error)
    }

    /** Produces a concise, credential-redacted diagnostic message instead of bare `"Source error"`. */
    @OptIn(UnstableApi::class)
    fun formatPlaybackError(error: PlaybackException, fallback: String, context: Context? = null): String {
        val httpErr = findCause(error, HttpDataSource.InvalidResponseCodeException::class.java)
        val rawMessage =
            when {
                httpErr != null && httpErr.responseCode == HTTP_STATUS_CONNECTION_LIMIT ->
                    resolveMediaString(
                        context,
                        R.string.media_error_http_509,
                        "IPTV server connection limit reached (HTTP 509). Wait a few seconds and try again."
                    )
                httpErr != null ->
                    resolveMediaString(
                        context,
                        R.string.media_error_http_status,
                        "HTTP error %d while opening channel",
                        httpErr.responseCode
                    )
                findCause(error, HttpDataSource.CleartextNotPermittedException::class.java) != null ->
                    resolveMediaString(
                        context,
                        R.string.media_error_cleartext_blocked,
                        "HTTP connection blocked by network policy"
                    )
                isUnrecognizedContainerError(error) ->
                    resolveMediaString(
                        context,
                        R.string.media_error_unsupported_stream,
                        "Unsupported stream format or invalid URL"
                    )
                findCause(error, SSLException::class.java) != null ||
                    findCause(error, CertPathValidatorException::class.java) != null ->
                    resolveMediaString(
                        context,
                        R.string.media_error_ssl,
                        "SSL/TLS certificate error on server"
                    )
                findCause(error, UnknownHostException::class.java) != null ||
                    findCause(error, ConnectException::class.java) != null ||
                    findCause(error, SocketTimeoutException::class.java) != null ->
                    resolveMediaString(
                        context,
                        R.string.media_error_unreachable,
                        "Server unreachable or timed out"
                    )
                else -> buildFallbackMessage(error, fallback)
            }
        return redactPlaybackErrorMessage(rawMessage)
    }
}

/** Resolves a localized string resource with a safe English fallback for pure-JVM unit tests. */
internal fun resolveMediaString(context: Context?, resId: Int, englishDefault: String, vararg formatArgs: Any): String {
    val resolved =
        context?.let { ctx ->
            runCatching {
                if (formatArgs.isEmpty()) ctx.getString(resId) else ctx.getString(resId, *formatArgs)
            }.getOrNull()?.takeIf { it.isNotBlank() }
        }
    return resolved
        ?: if (formatArgs.isEmpty()) englishDefault else String.format(java.util.Locale.US, englishDefault, *formatArgs)
}

/** Redacts credentialed Xtream paths, URL userinfo, and password parameters from error strings. */
internal fun redactPlaybackErrorMessage(rawMessage: String): String {
    val pathRedacted = CREDENTIAL_PATH_REGEX.replace(rawMessage, "$1***$3")
    val userInfoRedacted = USERINFO_CREDENTIAL_REGEX.replace(pathRedacted, "$1***$3")
    return IptvSecretCipher.redactSecrets(userInfoRedacted)
}

private val CREDENTIAL_PATH_REGEX =
    Regex("""(/(?:live|movie|series)/[^/]+/)([^/]+)(/)""", RegexOption.IGNORE_CASE)
private val USERINFO_CREDENTIAL_REGEX = Regex("""(://[^/@:\s]+:)([^/@\s]+)(@)""")

private const val MAX_CAUSE_DEPTH = 10

private fun buildFallbackMessage(error: PlaybackException, fallback: String): String {
    val causeMsg = error.cause?.localizedMessage?.trim().orEmpty()
    val baseMsg = error.localizedMessage?.trim().orEmpty()
    return when {
        causeMsg.isNotEmpty() -> "${error.errorCodeName}: $causeMsg"
        baseMsg.isNotEmpty() && !baseMsg.equals("Source error", ignoreCase = true) -> baseMsg
        else -> "${error.errorCodeName}: $fallback"
    }
}

private fun hasHlsQueryHint(query: String): Boolean {
    if (query.isEmpty()) return false
    return query.split('&').any { param ->
        param == "output=m3u8" || param == "extension=m3u8" || param == "format=m3u8" || param == "type=m3u8"
    }
}

private fun <T : Throwable> findCause(root: Throwable?, target: Class<T>): T? {
    var current = root
    var depth = 0
    while (current != null && depth < MAX_CAUSE_DEPTH) {
        if (target.isInstance(current)) {
            return target.cast(current)
        }
        current = current.cause
        depth++
    }
    return null
}

@OptIn(UnstableApi::class)
@Suppress("LongParameterList")
private class IptvMediaSourceFactory(
    private val context: Context,
    private val dataSourceFactory: DataSource.Factory,
    private val extractorsFactory: DefaultExtractorsFactory,
    private val defaultFactory: DefaultMediaSourceFactory,
    private val hlsFactory: HlsMediaSource.Factory,
    private val headerRegistry: StreamHeaderRegistry,
    private val tsFlags: Int,
    initialLoadErrorPolicy: LoadErrorHandlingPolicy? = null
) : MediaSource.Factory {
    private var loadErrorPolicy: LoadErrorHandlingPolicy? = initialLoadErrorPolicy

    override fun setDrmSessionManagerProvider(
        drmSessionManagerProvider: DrmSessionManagerProvider
    ): MediaSource.Factory {
        defaultFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
        hlsFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: LoadErrorHandlingPolicy): MediaSource.Factory {
        loadErrorPolicy = loadErrorHandlingPolicy
        defaultFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        hlsFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        return this
    }

    override fun getSupportedTypes(): IntArray = defaultFactory.supportedTypes

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val local = mediaItem.localConfiguration
        val explicitMime = local?.mimeType
        val uriString = local?.uri?.toString().orEmpty()
        val inferredMime = explicitMime ?: IptvPlaybackSupport.inferMimeType(uriString)
        val clearKeyJson =
            headerRegistry.resolveClearKeyForUri(uriString)?.let(IptvPlaybackSupport::buildClearKeyJson)
        return when {
            clearKeyJson != null -> createClearKeyMediaSource(mediaItem, inferredMime, clearKeyJson)
            inferredMime == MimeTypes.APPLICATION_M3U8 -> hlsFactory.createMediaSource(mediaItem)
            else -> defaultFactory.createMediaSource(mediaItem)
        }
    }

    private fun createClearKeyMediaSource(mediaItem: MediaItem, mimeType: String?, clearKeyJson: String): MediaSource {
        val drmManager =
            DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .build(LocalMediaDrmCallback(clearKeyJson.toByteArray(Charsets.UTF_8)))
        val provider = DrmSessionManagerProvider { drmManager }
        val targetFactory: MediaSource.Factory =
            when (mimeType) {
                MimeTypes.APPLICATION_MPD ->
                    DashMediaSource.Factory(dataSourceFactory).setDrmSessionManagerProvider(provider)
                MimeTypes.APPLICATION_M3U8 ->
                    HlsMediaSource.Factory(dataSourceFactory)
                        .setExtractorFactory(DefaultHlsExtractorFactory(tsFlags, true))
                        .setAllowChunklessPreparation(true)
                        .setDrmSessionManagerProvider(provider)
                else ->
                    DefaultMediaSourceFactory(context, extractorsFactory)
                        .setDataSourceFactory(dataSourceFactory)
                        .setDrmSessionManagerProvider(provider)
            }
        loadErrorPolicy?.let(targetFactory::setLoadErrorHandlingPolicy)
        return targetFactory.createMediaSource(mediaItem)
    }
}

private fun encodeClearKeyHexPairs(rawPairs: String): String? {
    val entries =
        rawPairs.split(',').mapNotNull { entry ->
            val colon = entry.indexOf(':')
            if (colon <= 0) {
                null
            } else {
                val kidBytes = decodeHexBytes(entry.substring(0, colon))
                val keyBytes = decodeHexBytes(entry.substring(colon + 1))
                if (kidBytes != null && keyBytes != null) {
                    val encoder = Base64.getUrlEncoder().withoutPadding()
                    val keyB64 = encoder.encodeToString(keyBytes)
                    val kidB64 = encoder.encodeToString(kidBytes)
                    """{"kty":"oct","k":"$keyB64","kid":"$kidB64"}"""
                } else {
                    null
                }
            }
        }
    return if (entries.isEmpty()) null else """{"keys":[${entries.joinToString(",")}],"type":"temporary"}"""
}

private fun decodeHexBytes(rawHex: String): ByteArray? {
    val clean = rawHex.trim().replace("-", "")
    val valid = clean.isNotEmpty() && clean.length % 2 == 0 && clean.all { it.digitToIntOrNull(16) != null }
    return if (!valid) {
        null
    } else {
        ByteArray(clean.length / 2) { index ->
            val hi = clean[index * 2].digitToInt(16)
            val lo = clean[index * 2 + 1].digitToInt(16)
            ((hi shl 4) or lo).toByte()
        }
    }
}

@OptIn(UnstableApi::class)
private class SchemeRoutingDataSource(
    private val httpFactory: DataSource.Factory,
    private val defaultFactory: DataSource.Factory
) : DataSource {
    private val listeners = ArrayList<TransferListener>()
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        active?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val scheme = dataSpec.uri.scheme?.lowercase()
        val chosen =
            if (scheme == "http" || scheme == "https") {
                httpFactory.createDataSource()
            } else {
                defaultFactory.createDataSource()
            }
        listeners.forEach(chosen::addTransferListener)
        active = chosen
        return chosen.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = active?.read(buffer, offset, length) ?: -1

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()

    override fun close() {
        try {
            active?.close()
        } finally {
            active = null
        }
    }
}

@OptIn(UnstableApi::class)
private class IptvLoadErrorHandlingPolicy(
    private val onConnectionLimitHit: () -> Unit = IptvHardwareTuning::evictIdleConnections
) : DefaultLoadErrorHandlingPolicy(MAX_TRANSIENT_RETRIES) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val httpError = findCause(loadErrorInfo.exception, HttpDataSource.InvalidResponseCodeException::class.java)
        return when (httpError?.responseCode) {
            HTTP_CONNECTION_LIMIT, HTTP_TOO_MANY_REQUESTS -> {
                onConnectionLimitHit()
                cooldownDelayForAttempt(loadErrorInfo.errorCount)
            }
            in HTTP_FAST_FAIL_CODES -> C.TIME_UNSET
            else -> super.getRetryDelayMsFor(loadErrorInfo)
        }
    }

    private fun cooldownDelayForAttempt(errorCount: Int): Long = when (errorCount) {
        1 -> FIRST_COOLDOWN_MS
        2 -> SECOND_COOLDOWN_MS
        3 -> THIRD_COOLDOWN_MS
        MAX_TRANSIENT_RETRIES -> FOURTH_COOLDOWN_MS
        else -> C.TIME_UNSET
    }

    private companion object {
        const val MAX_TRANSIENT_RETRIES = 4
        const val HTTP_CONNECTION_LIMIT = 509
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val FIRST_COOLDOWN_MS = 3_000L
        const val SECOND_COOLDOWN_MS = 6_000L
        const val THIRD_COOLDOWN_MS = 10_000L
        const val FOURTH_COOLDOWN_MS = 15_000L
        val HTTP_FAST_FAIL_CODES = setOf(401, 403, 404, 410)
    }
}
