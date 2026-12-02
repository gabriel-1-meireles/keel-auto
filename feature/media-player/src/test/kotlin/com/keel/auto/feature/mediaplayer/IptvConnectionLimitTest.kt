package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.content.ContextWrapper
import android.net.TestJvmUri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.File
import okhttp3.Call
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reproduction & regression tests for IPTV live stream stalls followed by HTTP 509
 * (Bandwidth Limit Exceeded / Max Concurrent Connections on single-line IPTV servers).
 *
 * @invariant INV-MP-02
 */
@OptIn(UnstableApi::class)
class IptvConnectionLimitTest {
    @Test
    fun iptvOkHttpClientLimitsConcurrentRequestsPerHostAndDisablesBlindRetries() {
        val factory = IptvHardwareTuning.createHttpDataSourceFactory()
        val callFactoryField =
            factory.javaClass.declaredFields.firstOrNull { Call.Factory::class.java.isAssignableFrom(it.type) }
        assertNotNull("OkHttpDataSource.Factory must expose Call.Factory", callFactoryField)
        callFactoryField!!.isAccessible = true
        val client = callFactoryField.get(factory) as? OkHttpClient
        assertNotNull("IPTV HTTP factory must be backed by OkHttpClient", client)

        assertEquals(
            "IPTV HTTP transport must serialize requests to 1 concurrent connection per host to avoid HTTP 509",
            1,
            client!!.dispatcher.maxRequestsPerHost
        )
        assertFalse(
            "IPTV HTTP transport must disable silent OkHttp retryOnConnectionFailure " +
                "so Media3 backoff controls retries",
            client.retryOnConnectionFailure
        )

        val tuningSource = resolveMediaPlayerMainFile("IptvHardwareTuning.kt").readText()
        assertFalse(
            "IPTV ConnectionPool must not retain 8 idle sockets",
            tuningSource.contains("MAX_IDLE_CONNECTIONS = 8")
        )
        assertFalse(
            "IPTV ConnectionPool must not hold idle sockets for 5 minutes",
            tuningSource.contains("KEEP_ALIVE_MINUTES = 5L")
        )
    }

    @Test
    fun iptvMediaSourceFactoryInstallsCooldownPolicyForHttp509AndFastFails404() {
        val dataSourceFactory = IptvHardwareTuning.createHttpDataSourceFactory()
        val mediaSourceFactory =
            IptvPlaybackSupport.createMediaSourceFactory(
                context = createJvmContext(),
                dataSourceFactory = dataSourceFactory
            )
        val policyField =
            mediaSourceFactory.javaClass.declaredFields.firstOrNull {
                LoadErrorHandlingPolicy::class.java.isAssignableFrom(it.type)
            }
        assertNotNull("IptvMediaSourceFactory must hold a LoadErrorHandlingPolicy field", policyField)
        policyField!!.isAccessible = true
        val policy = policyField.get(mediaSourceFactory) as? LoadErrorHandlingPolicy
        assertNotNull(
            "IPTV MediaSource.Factory must install a default LoadErrorHandlingPolicy for HTTP 509 cooldown",
            policy
        )

        val delay509Attempt1 = policy!!.getRetryDelayMsFor(buildHttpLoadErrorInfo(509, errorCount = 1))
        val delay509Attempt2 = policy.getRetryDelayMsFor(buildHttpLoadErrorInfo(509, errorCount = 2))
        val delay509Exhausted = policy.getRetryDelayMsFor(buildHttpLoadErrorInfo(509, errorCount = 5))
        assertTrue(
            "HTTP 509 first retry must wait at least 3000ms for server slot release, was $delay509Attempt1",
            delay509Attempt1 >= 3_000L
        )
        assertTrue(
            "HTTP 509 backoff must increase across attempts ($delay509Attempt1 -> $delay509Attempt2)",
            delay509Attempt2 > delay509Attempt1
        )
        assertEquals(
            "HTTP 509 must stop retrying after exhausting cooldown attempts",
            C.TIME_UNSET,
            delay509Exhausted
        )

        val delay404 = policy.getRetryDelayMsFor(buildHttpLoadErrorInfo(404, errorCount = 1))
        assertEquals(
            "HTTP 404 must fail fast so Xtream .m3u8 <-> .ts recovery runs immediately",
            C.TIME_UNSET,
            delay404
        )
    }

    @Test
    fun formatPlaybackErrorExplainsHttp509ConnectionLimit() {
        val http509 =
            HttpDataSource.InvalidResponseCodeException(
                509,
                "Bandwidth Limit Exceeded",
                null,
                emptyMap(),
                DataSpec(TestJvmUri.of("http://iptv.example.com/live/u/p/101.m3u8")),
                ByteArray(0)
            )
        val err =
            object : PlaybackException(
                "Source error",
                http509,
                ERROR_CODE_IO_BAD_HTTP_STATUS,
                Bundle.EMPTY,
                0L
            ) {}
        val formatted = IptvPlaybackSupport.formatPlaybackError(err, fallback = "Falha")
        assertTrue("Formatted HTTP 509 message must include 509: $formatted", formatted.contains("509"))
        assertTrue(
            "Formatted HTTP 509 message must mention connection limit: $formatted",
            formatted.contains("connection limit", ignoreCase = true)
        )
    }

    @Test
    fun evictIdleConnectionsDispatchesOffCallerThreadToAvoidNetworkOnMainThread() {
        val tuningSource = resolveMediaPlayerMainFile("IptvHardwareTuning.kt").readText()
        val hasExecutorField =
            IptvHardwareTuning::class.java.declaredFields.any { field ->
                java.util.concurrent.Executor::class.java.isAssignableFrom(field.type)
            }
        assertTrue(
            "IptvHardwareTuning must own a background Executor so TLS close_notify never runs on the Main thread",
            hasExecutorField
        )
        val evictBody =
            tuningSource
                .substringAfter("fun evictIdleConnections()")
                .substringBefore("fun clearSessionCookies()")
        assertTrue(
            "evictIdleConnections() must dispatch sharedConnectionPool.evictAll() onto a background executor",
            evictBody.contains(".execute") && evictBody.contains("sharedConnectionPool.evictAll()")
        )
        IptvHardwareTuning.evictIdleConnections()
    }

    private fun buildHttpLoadErrorInfo(responseCode: Int, errorCount: Int): LoadErrorHandlingPolicy.LoadErrorInfo {
        val spec = DataSpec(TestJvmUri.of("http://iptv.example.com/live/u/p/101.m3u8"))
        val exception =
            HttpDataSource.InvalidResponseCodeException(
                responseCode,
                "HTTP $responseCode",
                null,
                emptyMap(),
                spec,
                ByteArray(0)
            )
        val loadEventInfo = LoadEventInfo(1L, spec, 0L)
        val mediaLoadData = MediaLoadData(C.DATA_TYPE_MANIFEST)
        return LoadErrorHandlingPolicy.LoadErrorInfo(loadEventInfo, mediaLoadData, exception, errorCount)
    }

    private fun createJvmContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getPackageName(): String = "com.keel.auto.test"
    }

    private fun resolveMediaPlayerMainFile(fileName: String): File {
        val relative = "com/keel/auto/feature/mediaplayer/$fileName"
        val resolved =
            listOf(
                File("src/main/kotlin/$relative"),
                File("feature/media-player/src/main/kotlin/$relative")
            ).firstOrNull { it.isFile }
        return checkNotNull(resolved) { "Expected :feature:media-player source file $fileName" }
    }
}
