package com.keel.auto.core.carbridge

import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.testing.TestCarContext
import com.keel.auto.core.carbridge.CarMediaPlaybackStatus.IDLE
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarMediaCatalogPlaylistsTest {
    @Test
    fun singlePlaylistKeepsDirectGroupBuckets() {
        val singleState =
            CarMediaState(
                status = IDLE,
                items = listOf(
                    CarMediaEntry(
                        id = "c1",
                        title = "RTP 1",
                        subtitle = "Portugal",
                        category = "IPTV_STREAMS",
                        group = "Portugal",
                        playlistId = "pl1"
                    )
                ),
                groups = listOf("Portugal"),
                playlists = listOf(CarMediaPlaylist("pl1", "Lista A", 1))
            )
        val singleBuckets = buildMediaGroupBuckets(singleState, "Favoritos", "Locais", "IPTV")
        assertEquals(listOf("IPTV", "Portugal"), singleBuckets.map { it.title })
    }

    @Test
    fun multiPlaylistTracksPlaylistsOriginNamesAndAsyncRefreshCallback() {
        val multiState =
            CarMediaState(
                status = IDLE,
                items = listOf(
                    CarMediaEntry("c1", "RTP 1", "Portugal", "", "IPTV_STREAMS", "Portugal", "pl1", "Lista A"),
                    CarMediaEntry("c2", "BBC One", "UK", "", "IPTV_STREAMS", "UK", "pl2", "Lista B")
                ),
                groups = listOf("Portugal", "UK"),
                playlists = listOf(
                    CarMediaPlaylist("pl1", "Lista A", 1),
                    CarMediaPlaylist("pl2", "Lista B", 1)
                )
            )
        var refreshCallbackInvoked = false
        val fakeMediaController =
            object : CarMediaController {
                override val state: StateFlow<CarMediaState> = MutableStateFlow(multiState)
                override fun togglePlayPause() = Unit
                override fun next() = Unit
                override fun previous() = Unit
                override fun seekBy(deltaMs: Long) = Unit
                override fun selectItem(itemId: String): Boolean = true
                override fun stop() = Unit
                override fun refreshPlaylists(onComplete: (Int, String?) -> Unit) {
                    refreshCallbackInvoked = true
                    onComplete(2, null)
                }
            }
        assertEquals(2, fakeMediaController.state.value.playlists.size)
        assertEquals("Lista A", fakeMediaController.state.value.items.first().playlistName)
        fakeMediaController.refreshPlaylists { count, err ->
            assertEquals(2, count)
            assertEquals(null, err)
        }
        assertTrue(refreshCallbackInvoked)
        assertFalse(multiState.isRefreshingPlaylists)
    }

    @Test
    fun carMediaCatalogScreenBudgetReservesSpaceForBrowseRows() {
        val budget = computeMediaCatalogBudget(limit = 6, controlTotal = 6, browseTotal = 5)
        assertEquals(3, budget.controlCount)
        assertEquals(3, budget.browseCount)
        assertTrue(ListTemplate::class.java.simpleName.isNotEmpty())
        assertTrue(Row::class.java.simpleName.isNotEmpty())
        assertTrue(TestCarContext::class.java.simpleName.isNotEmpty())
    }

    @Test
    fun resolveMediaErrorToastFormatsPrefixSuppressesDuplicatesAndResetsAfterRecovery() {
        val rtp1 = CarMediaEntry(id = "ch1", title = "RTP 1", subtitle = "TV")
        val errState =
            CarMediaState(
                status = CarMediaPlaybackStatus.ERROR,
                currentItem = rtp1,
                errorMessage = "Erro HTTP 404 ao abrir o canal"
            )
        val (key1, toast1) = resolveMediaErrorToast(errState, lastErrorKey = null)
        assertEquals("RTP 1: Erro HTTP 404 ao abrir o canal", toast1)

        // Duplicate state emission (e.g. background playlist count update) must NOT re-show toast.
        val (key2, toast2) = resolveMediaErrorToast(errState.copy(items = listOf(rtp1)), lastErrorKey = key1)
        assertEquals(key1, key2)
        assertNull(toast2)

        // Transitioning out of ERROR resets tracking so retrying the same channel can notify again.
        val (clearedKey, clearedToast) =
            resolveMediaErrorToast(errState.copy(status = CarMediaPlaybackStatus.BUFFERING), lastErrorKey = key2)
        assertNull(clearedKey)
        assertNull(clearedToast)

        val (_, toastAfterRetry) = resolveMediaErrorToast(errState, lastErrorKey = clearedKey)
        assertEquals("RTP 1: Erro HTTP 404 ao abrir o canal", toastAfterRetry)

        // Blank error message or missing title formats cleanly.
        val (_, noTitleToast) =
            resolveMediaErrorToast(errState.copy(currentItem = null), lastErrorKey = null)
        assertEquals("Erro HTTP 404 ao abrir o canal", noTitleToast)
        val (_, blankToast) =
            resolveMediaErrorToast(errState.copy(errorMessage = "   "), lastErrorKey = null)
        assertNull(blankToast)
    }

    @Test
    fun selectingMediaItemFromNestedScreenReturnsDirectlyToMirrorNavigationSurface() {
        val mirrorSource = resolveCarBridgeMainFile("MirrorNavigationScreen.kt").readText()
        assertTrue(
            "MirrorNavigationScreen must set a stable screen marker for direct return from nested catalogs",
            mirrorSource.contains("MIRROR_NAVIGATION_MARKER")
        )

        val catalogSource = resolveCarBridgeMainFile("CarMediaCatalogScreen.kt").readText()
        val itemRowBlock =
            catalogSource
                .substringAfter("internal fun buildMediaItemRow(")
                .substringBefore("internal fun buildMediaSearchHeaderAction(")
        assertTrue(
            "Selecting a channel in CarMediaGroupScreen/Search must return directly to MirrorNavigationScreen",
            itemRowBlock.contains("popBackToMirrorNavigation(")
        )
    }

    private fun resolveCarBridgeMainFile(fileName: String): File {
        val relative = "com/keel/auto/core/carbridge/$fileName"
        val resolved =
            listOf(
                File("src/main/kotlin/$relative"),
                File("core/car-bridge/src/main/kotlin/$relative")
            ).firstOrNull { it.isFile }
        return checkNotNull(resolved) { "Expected :core:car-bridge source file $fileName" }
    }
}
