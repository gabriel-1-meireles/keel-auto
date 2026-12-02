package com.keel.auto.feature.mediaplayer

import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Bounded HTTP/stream reader for large M3U playlists and Xtream Codes API endpoints (up to 50 MB),
 * applying custom `User-Agent` and `Referer` headers and validating post-redirect URI schemes
 * (including cross-protocol `http` <-> `https` redirects).
 */
internal object IptvHttpFetcher {
    const val MAX_M3U_STREAM_BYTES = 50 * 1024 * 1024
    private const val BYTES_PER_MB = 1024 * 1024
    private const val IO_BUFFER_BYTES = 8 * 1024
    private const val HTTP_CONNECT_TIMEOUT_MS = 15_000
    private const val HTTP_READ_TIMEOUT_MS = 60_000
    private const val HTTP_OK_MIN = 200
    private const val HTTP_OK_MAX = 299
    private const val MAX_REDIRECTS = 5
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    fun readBoundedText(inputStream: InputStream, maxBytes: Int = MAX_M3U_STREAM_BYTES): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(IO_BUFFER_BYTES)
        var total = 0
        while (true) {
            val read = inputStream.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                val limitMb = (maxBytes / BYTES_PER_MB).coerceAtLeast(1)
                throw IOException("Playlist excede o limite de $limitMb MB")
            }
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    fun parseM3uFromStream(
        inputStream: InputStream,
        playlistId: String? = null,
        defaultHeaders: StreamHttpHeaders = StreamHttpHeaders(),
        maxBytes: Int = MAX_M3U_STREAM_BYTES
    ): List<MediaSourceItem> {
        val bounded = BoundedM3uInputStream(inputStream, maxBytes)
        return BufferedReader(InputStreamReader(bounded, Charsets.UTF_8)).use { reader ->
            M3uPlaylistParser.parseLines(
                lines = reader.lineSequence(),
                defaultCategory = MediaCategory.IPTV_STREAMS,
                playlistId = playlistId,
                defaultHeaders = defaultHeaders
            )
        }
    }

    fun fetchHttpText(
        url: String,
        headers: StreamHttpHeaders = StreamHttpHeaders(),
        maxBytes: Int = MAX_M3U_STREAM_BYTES
    ): String = openHttpConnection(url, headers) { stream -> readBoundedText(stream, maxBytes) }

    fun fetchAndParseM3uUrl(
        url: String,
        playlistId: String,
        headers: StreamHttpHeaders = StreamHttpHeaders(),
        maxBytes: Int = MAX_M3U_STREAM_BYTES
    ): List<MediaSourceItem> = openHttpConnection(url, headers) { stream ->
        parseM3uFromStream(stream, playlistId = playlistId, defaultHeaders = headers, maxBytes = maxBytes)
    }

    private fun <T> openHttpConnection(url: String, headers: StreamHttpHeaders, consumer: (InputStream) -> T): T {
        var currentUrl = url
        var hops = 0
        while (true) {
            val connection = createConfiguredConnection(currentUrl, headers)
            val statusCode = connection.responseCode
            if (statusCode in REDIRECT_CODES && hops < MAX_REDIRECTS) {
                val location = connection.getHeaderField("Location").orEmpty().trim()
                val nextUrl = resolveRedirectUrl(connection.url, location)
                connection.disconnect()
                currentUrl = nextUrl
                hops++
                continue
            }
            return try {
                val resolvedScheme = connection.url.protocol.lowercase()
                val errorMsg =
                    when {
                        resolvedScheme != "http" && resolvedScheme != "https" ->
                            "Esquema HTTP inválido após redirecionamento"
                        statusCode !in HTTP_OK_MIN..HTTP_OK_MAX -> "HTTP $statusCode"
                        else -> null
                    }
                if (errorMsg != null) throw IOException(errorMsg)
                connection.inputStream.use(consumer)
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun createConfiguredConnection(url: String, headers: StreamHttpHeaders): HttpURLConnection {
        val parsed = URL(url)
        val scheme = parsed.protocol.lowercase()
        if (scheme != "http" && scheme != "https") {
            throw IOException("Esquema HTTP inválido")
        }
        return (parsed.openConnection() as HttpURLConnection).apply {
            connectTimeout = HTTP_CONNECT_TIMEOUT_MS
            readTimeout = HTTP_READ_TIMEOUT_MS
            instanceFollowRedirects = false
            requestMethod = "GET"
            val effectiveUa = headers.userAgent.ifBlank { IptvPlaybackSupport.DEFAULT_PLAYER_USER_AGENT }
            setRequestProperty("User-Agent", effectiveUa)
            if (headers.referer.isNotBlank()) {
                setRequestProperty("Referer", headers.referer)
            }
            if (headers.origin.isNotBlank()) {
                setRequestProperty("Origin", headers.origin)
            }
        }
    }

    private fun resolveRedirectUrl(baseUrl: URL, location: String): String {
        val resolved = if (location.isNotEmpty()) URL(baseUrl, location) else null
        val scheme = resolved?.protocol?.lowercase()
        if (resolved == null || (scheme != "http" && scheme != "https")) {
            throw IOException("Esquema HTTP inválido após redirecionamento")
        }
        return resolved.toString()
    }
}

private class BoundedM3uInputStream(private val delegate: InputStream, private val maxBytes: Int) : InputStream() {
    private var totalRead = 0L

    override fun read(): Int {
        val value = delegate.read()
        if (value >= 0) checkLimit(1)
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val count = delegate.read(b, off, len)
        if (count > 0) checkLimit(count.toLong())
        return count
    }

    override fun close() {
        delegate.close()
    }

    private fun checkLimit(delta: Long) {
        totalRead += delta
        if (totalRead > maxBytes) {
            val limitMb = (maxBytes / BYTES_PER_MB).coerceAtLeast(1)
            throw IOException("Playlist excede o limite de $limitMb MB")
        }
    }

    private companion object {
        const val BYTES_PER_MB = 1024 * 1024
    }
}
