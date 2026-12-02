package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.content.ContextWrapper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import java.io.File
import java.lang.reflect.Proxy
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for IPTV hardware acceleration tuning, ABR resolution caps, fast live LoadControl,
 * and OkHttp session cookie handling.
 *
 * @invariant INV-MP-03 MediaPlayerController updates video output constraints deterministically without leaking state.
 */
@OptIn(UnstableApi::class)
class IptvHardwareTuningTest {
    @Test
    fun hardwareCodecSelectorPrioritizesHardwareVideoDecodersAndLeavesAudioUntouched() {
        val swAvc = codecInfo("c2.android.avc.decoder", "video/avc", hw = false, sw = true)
        val hybridAvc = codecInfo("omx.vendor.avc.decoder", "video/avc", hw = false, sw = false)
        val hwAvc = codecInfo("c2.qti.avc.decoder", "video/avc", hw = true, sw = false)
        val swAac = codecInfo("c2.android.aac.decoder", "audio/mp4a-latm", hw = false, sw = true)
        val hwAac = codecInfo("c2.qti.aac.decoder", "audio/mp4a-latm", hw = true, sw = false)

        val delegate =
            MediaCodecSelector { mimeType, _, _ ->
                if (mimeType == "video/avc") listOf(swAvc, hybridAvc, hwAvc) else listOf(swAac, hwAac)
            }
        val selector = IptvHardwareTuning.createHardwarePreferredCodecSelector(delegate)

        val videoOrder = selector.getDecoderInfos("video/avc", false, false).map(MediaCodecInfo::name)
        assertEquals(
            listOf("c2.qti.avc.decoder", "omx.vendor.avc.decoder", "c2.android.avc.decoder"),
            videoOrder
        )

        val audioOrder = selector.getDecoderInfos("audio/mp4a-latm", false, false).map(MediaCodecInfo::name)
        assertEquals(listOf("c2.android.aac.decoder", "c2.qti.aac.decoder"), audioOrder)
    }

    @Test
    fun videoResolutionCapBoundsSplitTilesAnd4kToCarDisplayHdRange() {
        assertEquals(VideoResolutionCap(1_920, 1_080), IptvHardwareTuning.resolveVideoResolutionCap(0, 0))
        assertEquals(VideoResolutionCap(1_280, 720), IptvHardwareTuning.resolveVideoResolutionCap(640, 360))
        assertEquals(VideoResolutionCap(1_600, 900), IptvHardwareTuning.resolveVideoResolutionCap(1_600, 900))
        assertEquals(VideoResolutionCap(1_920, 1_080), IptvHardwareTuning.resolveVideoResolutionCap(3_840, 2_160))

        val base =
            TrackSelectionParameters.DEFAULT
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
        val constrained = IptvHardwareTuning.applyVideoOutputConstraints(base, targetWidth = 1_280, targetHeight = 720)
        assertEquals(1_280, constrained.maxVideoWidth)
        assertEquals(720, constrained.maxVideoHeight)
        assertFalse(constrained.forceLowestBitrate)
        assertTrue(constrained.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT))
    }

    @Test
    fun iptvLoadControlAndControllerViewportUpdatesApplyCleanly() {
        val loadControl = IptvHardwareTuning.createIptvLoadControl()
        assertNotNull(loadControl)
        assertEquals(3_000_000L, loadControl.getBackBufferDurationUs(PlayerId.UNSET))

        var activeParams = TrackSelectionParameters.DEFAULT
        val fakePlayer =
            Proxy.newProxyInstance(
                Player::class.java.classLoader,
                arrayOf(Player::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "getTrackSelectionParameters" -> activeParams
                    "setTrackSelectionParameters" ->
                        Unit.also {
                            activeParams = args?.firstOrNull() as TrackSelectionParameters
                        }
                    "getPlaybackState" -> Player.STATE_IDLE
                    "isPlaying", "getPlayWhenReady", "isCurrentMediaItemLive" -> false
                    "getDuration", "getCurrentPosition" -> 0L
                    "getCurrentMediaItemIndex", "getMediaItemCount" -> 0
                    else -> null
                }
            } as Player

        val controller =
            MediaPlayerController(
                context = createJvmContext(),
                playerFactory = { fakePlayer },
                mainDispatcher = { action -> action() }
            )
        controller.getOrCreatePlayer()
        assertEquals(1_920, activeParams.maxVideoWidth)
        assertEquals(1_080, activeParams.maxVideoHeight)

        controller.updateOutputViewport(width = 1_280, height = 720)
        assertEquals(1_280, activeParams.maxVideoWidth)
        assertEquals(720, activeParams.maxVideoHeight)
        controller.release()
    }

    @Test
    fun inMemoryCookieJarMatchesDomainPathAndExpiresStaleCookies() {
        var nowMs = 10_000L
        val jar = InMemoryCookieJar(nowMsProvider = { nowMs })
        val loginUrl = "https://cdn.iptv.test/live/ch1".toHttpUrl()
        val segmentUrl = "https://cdn.iptv.test/hls/seg1.ts".toHttpUrl()
        val otherHostUrl = "https://other.test/hls/seg1.ts".toHttpUrl()

        val validCookie =
            Cookie.Builder()
                .name("iptv_tok")
                .value("abc123")
                .domain("cdn.iptv.test")
                .path("/")
                .expiresAt(20_000L)
                .build()
        jar.saveFromResponse(loginUrl, listOf(validCookie))

        assertEquals(listOf("iptv_tok=abc123"), jar.loadForRequest(segmentUrl).map { "${it.name}=${it.value}" })
        assertTrue(jar.loadForRequest(otherHostUrl).isEmpty())

        nowMs = 25_000L
        assertTrue(jar.loadForRequest(segmentUrl).isEmpty())
    }

    @Test
    fun hardwareCodecSelectorDemotesUnreliableGoldfishDecoderBelowSoftwareFallback() {
        val goldfishAvc = codecInfo("c2.goldfish.h264.decoder", "video/avc", hw = true, sw = false)
        val swAvc = codecInfo("c2.android.avc.decoder", "video/avc", hw = false, sw = true)
        val qtiAvc = codecInfo("c2.qti.avc.decoder", "video/avc", hw = true, sw = false)

        val emulatorDelegate = MediaCodecSelector { _, _, _ -> listOf(goldfishAvc, swAvc) }
        val emulatorOrder =
            IptvHardwareTuning.createHardwarePreferredCodecSelector(emulatorDelegate)
                .getDecoderInfos("video/avc", false, false)
                .map(MediaCodecInfo::name)
        assertEquals(listOf("c2.android.avc.decoder", "c2.goldfish.h264.decoder"), emulatorOrder)

        val deviceDelegate = MediaCodecSelector { _, _, _ -> listOf(swAvc, goldfishAvc, qtiAvc) }
        val deviceOrder =
            IptvHardwareTuning.createHardwarePreferredCodecSelector(deviceDelegate)
                .getDecoderInfos("video/avc", false, false)
                .map(MediaCodecInfo::name)
        assertEquals(
            listOf("c2.qti.avc.decoder", "c2.android.avc.decoder", "c2.goldfish.h264.decoder"),
            deviceOrder
        )
    }

    @Test
    fun prioritizeHardwareDecodersWithPreferSoftwareOrdersSwFirstAndGoldfishLast() {
        val hwQti = codecInfo("c2.qti.avc.decoder", "video/avc", hw = true, sw = false)
        val hybridVendor = codecInfo("omx.vendor.avc.decoder", "video/avc", hw = false, sw = false)
        val swAndroid = codecInfo("c2.android.avc.decoder", "video/avc", hw = false, sw = true)
        val goldfish = codecInfo("c2.goldfish.h264.decoder", "video/avc", hw = true, sw = false)
        val omxGoldfish = codecInfo("omx.goldfish.h264.decoder", "video/avc", hw = true, sw = false)

        val ordered =
            IptvHardwareTuning.prioritizeHardwareDecoders(
                listOf(goldfish, hwQti, hybridVendor, swAndroid, omxGoldfish),
                preferSoftwareVideo = true
            ).map(MediaCodecInfo::name)
        assertEquals(
            listOf(
                "c2.android.avc.decoder",
                "omx.vendor.avc.decoder",
                "c2.qti.avc.decoder",
                "c2.goldfish.h264.decoder",
                "omx.goldfish.h264.decoder"
            ),
            ordered
        )

        val selectorOrder =
            IptvHardwareTuning.createHardwarePreferredCodecSelector(
                delegate = MediaCodecSelector { _, _, _ -> listOf(hwQti, goldfish, swAndroid) },
                preferSoftwareVideo = true
            ).getDecoderInfos("video/avc", false, false).map(MediaCodecInfo::name)
        assertEquals(
            listOf("c2.android.avc.decoder", "c2.qti.avc.decoder", "c2.goldfish.h264.decoder"),
            selectorOrder
        )
    }

    @Test
    fun renderersFactoryAvoidsForcedAsyncQueueingAndControllerUsesAspectOnlySizeUpdates() {
        val tuningSource = resolveMediaPlayerMainFile("IptvHardwareTuning.kt").readText()
        assertFalse(
            "Must not force asynchronous MediaCodec queueing globally across Android 10-15 codecs",
            tuningSource.contains("forceEnableMediaCodecAsynchronousQueueing()")
        )

        val controllerSource = resolveMediaPlayerMainFile("MediaPlayerController.kt").readText()
        val onVideoSizeBlock =
            controllerSource
                .substringAfter("onVideoSize = {")
                .substringBefore("onTracks =")
        assertTrue(
            "onVideoSize must update aspect ratio without calling SurfaceTexture.setDefaultBufferSize mid-decode",
            onVideoSizeBlock.contains("updateSourceAspect(")
        )
        assertFalse(
            "onVideoSize must not invoke updateSourceSize (which resizes SurfaceTexture mid-MediaCodec playback)",
            onVideoSizeBlock.contains("updateSourceSize(")
        )
    }

    @Test
    fun iptvExtractorDisablesNonIdrKeyframePromotionAndFieldSplittingAndNonSeamlessAbr() {
        val playbackSupportSource = resolveMediaPlayerMainFile("IptvPlaybackSupport.kt").readText()
        assertFalse(
            "Must not enable FLAG_ALLOW_NON_IDR_KEYFRAMES (forges Open-GOP I-slices into keyframes)",
            playbackSupportSource.contains("FLAG_ALLOW_NON_IDR_KEYFRAMES")
        )
        assertFalse(
            "Must not force FLAG_DETECT_ACCESS_UNITS (splits interlaced PAFF fields into half-frames)",
            playbackSupportSource.contains("FLAG_DETECT_ACCESS_UNITS")
        )

        val tuningSource = resolveMediaPlayerMainFile("IptvHardwareTuning.kt").readText()
        assertFalse(
            "Must not allow non-seamless ABR video transitions inside an active MediaCodec instance",
            tuningSource.contains("setAllowVideoNonSeamlessAdaptiveness(true)")
        )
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

    private fun codecInfo(name: String, mimeType: String, hw: Boolean, sw: Boolean): MediaCodecInfo =
        MediaCodecInfo.newInstance(
            name,
            mimeType,
            mimeType,
            null,
            hw,
            sw,
            !sw,
            false,
            false
        )

    private fun createJvmContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }
}
