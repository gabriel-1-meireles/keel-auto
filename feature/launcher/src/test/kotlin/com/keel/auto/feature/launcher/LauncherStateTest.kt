package com.keel.auto.feature.launcher

import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [LauncherUiState], [LauncherStateReducer], and `:feature:launcher` module DAG boundaries.
 *
 * @invariant INV-LNC-01 LauncherStateReducer preserves deterministic ordering (pinned favorites first,
 *     then alphabetical by label), case-insensitive search filtering, and 4-state resolution.
 * @invariant INV-LNC-03 :feature:launcher respects unidirectional DAG (:app -> :feature:launcher -> :core:input),
 *     never importing :core:car-bridge or :core:mirroring.
 */
class LauncherStateTest {
    @Test
    fun defaultLauncherStateUsesExpectedTitle() {
        val state = LauncherUiState()
        assertEquals("Keel Auto", state.title)
    }

    @Test
    fun contentStateResolvesAllFourStatesWithExpectedPrecedence() {
        val sampleApps = listOf(LaunchableApp("com.example.maps", "Maps", isFavorite = true))

        val loadingState =
            LauncherUiState(
                allApps = sampleApps,
                visibleApps = sampleApps,
                isLoading = true,
                errorMessage = "ignored while loading"
            )
        assertEquals(LauncherContentState.Loading, loadingState.contentState)

        val errorState =
            LauncherUiState(
                allApps = sampleApps,
                visibleApps = sampleApps,
                isLoading = false,
                errorMessage = "Package query failed"
            )
        assertEquals(LauncherContentState.Error("Package query failed"), errorState.contentState)

        val emptyState =
            LauncherUiState(
                allApps = sampleApps,
                visibleApps = emptyList(),
                searchQuery = "nonexistent",
                isLoading = false,
                errorMessage = null
            )
        assertEquals(LauncherContentState.Empty, emptyState.contentState)

        val successState =
            LauncherUiState(
                allApps = sampleApps,
                visibleApps = sampleApps,
                isLoading = false,
                errorMessage = null
            )
        assertEquals(LauncherContentState.Success(sampleApps), successState.contentState)
    }

    @Test
    fun buildCatalogSortsFavoritesFirstWithAlphabeticalAndPackageTieBreaking() {
        val rawApps =
            listOf(
                LaunchableApp("com.z.zeta", "zeta", isFavorite = true),
                LaunchableApp("com.b.music", "Music", isFavorite = false),
                LaunchableApp("com.a.music", "music", isFavorite = false),
                LaunchableApp("com.w.waze", "Waze", isFavorite = false),
                LaunchableApp("com.m.maps", "Maps", isFavorite = false)
            )
        val favorites = setOf("com.w.waze", "com.m.maps")

        val catalog = LauncherStateReducer.buildCatalog(rawApps, favorites, searchQuery = "")

        assertEquals(
            listOf("com.m.maps", "com.w.waze", "com.a.music", "com.b.music", "com.z.zeta"),
            catalog.map { it.packageName }
        )
        assertEquals(listOf(true, true, false, false, false), catalog.map { it.isFavorite })
    }

    @Test
    fun buildCatalogFiltersCaseInsensitivelyByLabelOrPackageAndHandlesEmptyQuery() {
        val rawApps =
            listOf(
                LaunchableApp("com.spotify.music", "Spotify"),
                LaunchableApp("com.google.android.apps.maps", "Maps"),
                LaunchableApp("org.mozilla.firefox", "Browser")
            )
        val favorites = setOf("com.spotify.music")

        val byLabel = LauncherStateReducer.buildCatalog(rawApps, favorites, "  mAp  ")
        assertEquals(listOf("com.google.android.apps.maps"), byLabel.map { it.packageName })

        val byPackage = LauncherStateReducer.buildCatalog(rawApps, favorites, "MOZILLA")
        assertEquals(listOf("org.mozilla.firefox"), byPackage.map { it.packageName })

        val emptyMatches = LauncherStateReducer.buildCatalog(rawApps, favorites, "   ")
        assertEquals(
            listOf("com.spotify.music", "org.mozilla.firefox", "com.google.android.apps.maps"),
            emptyMatches.map { it.packageName }
        )
    }

    @Test
    fun toggleFavoriteIsPureInvolutionAndPreservesOtherFavorites() {
        val initial = setOf("com.maps", "com.music")
        val added = LauncherStateReducer.toggleFavorite(initial, "com.waze")
        assertEquals(setOf("com.maps", "com.music"), initial)
        assertEquals(setOf("com.maps", "com.music", "com.waze"), added)

        val removed = LauncherStateReducer.toggleFavorite(added, "com.waze")
        assertEquals(initial, removed)

        val removedExisting = LauncherStateReducer.toggleFavorite(removed, "com.maps")
        assertEquals(setOf("com.music"), removedExisting)

        val restored = LauncherStateReducer.toggleFavorite(removedExisting, "com.maps")
        assertEquals(initial, restored)
    }

    @Test
    fun seededPropertyCheckPreservesFavoriteFirstInvariantAcross150Steps() {
        val pool =
            listOf(
                LaunchableApp("com.alpha.one", "Alpha"),
                LaunchableApp("com.alpha.two", "alpha"),
                LaunchableApp("com.beta.nav", "Beta Nav"),
                LaunchableApp("com.gamma.media", "Gamma Media"),
                LaunchableApp("com.delta.radio", "Delta Radio"),
                LaunchableApp("com.omega.dash", "Omega Dash")
            )
        val queries = listOf("", "   ", "alpha", "NAV", "com.gamma", "MEDIA", "missing")
        val rng = Random(20261116)
        var favorites = emptySet<String>()

        repeat(150) { step ->
            val targetPkg = pool[rng.nextInt(pool.size)].packageName
            val beforeToggle = favorites
            favorites = LauncherStateReducer.toggleFavorite(favorites, targetPkg)
            val reverted = LauncherStateReducer.toggleFavorite(favorites, targetPkg)
            assertEquals("step=$step double-toggle", beforeToggle, reverted)

            val query = queries[rng.nextInt(queries.size)]
            val catalog = LauncherStateReducer.buildCatalog(pool, favorites, query)
            val trimmed = query.trim()

            var seenNonFavorite = false
            for (index in catalog.indices) {
                val app = catalog[index]
                assertEquals("step=$step favorite flag", favorites.contains(app.packageName), app.isFavorite)
                if (trimmed.isNotEmpty()) {
                    assertTrue(
                        "step=$step query match",
                        app.label.contains(trimmed, ignoreCase = true) ||
                            app.packageName.contains(trimmed, ignoreCase = true)
                    )
                }
                if (!app.isFavorite) {
                    seenNonFavorite = true
                } else {
                    assertFalse("step=$step favorite preceded by non-favorite", seenNonFavorite)
                }
                if (index > 0) {
                    assertOrderedPair(step, catalog[index - 1], app)
                }
            }

            val uiState = LauncherUiState(allApps = pool, visibleApps = catalog, searchQuery = query)
            if (catalog.isEmpty()) {
                assertEquals("step=$step", LauncherContentState.Empty, uiState.contentState)
            } else {
                assertEquals("step=$step", LauncherContentState.Success(catalog), uiState.contentState)
            }
        }
    }

    @Test
    fun launcherMainSourcesNeverImportCarBridgeOrMirroringModules() {
        val mainDir =
            listOf(
                File("src/main/kotlin"),
                File("feature/launcher/src/main/kotlin")
            ).firstOrNull { it.isDirectory }
        checkNotNull(mainDir) { "Expected :feature:launcher main source directory to exist" }

        val ktFiles = mainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("Expected Kotlin source files in $mainDir", ktFiles.isNotEmpty())

        val forbiddenPrefixes =
            listOf(
                "import com.keel.auto.core.carbridge",
                "import com.keel.auto.core.mirroring"
            )
        for (file in ktFiles) {
            val lines = file.readLines()
            for (forbidden in forbiddenPrefixes) {
                val hit = lines.firstOrNull { it.trim().startsWith(forbidden) }
                assertEquals("Forbidden import in ${file.name}: $hit", null, hit)
            }
        }
    }

    private fun assertOrderedPair(step: Int, prev: LaunchableApp, next: LaunchableApp) {
        if (prev.isFavorite == next.isFavorite) {
            val labelCmp = prev.label.lowercase().compareTo(next.label.lowercase())
            assertTrue("step=$step label order: ${prev.label} vs ${next.label}", labelCmp <= 0)
            if (labelCmp == 0) {
                assertTrue(
                    "step=$step pkg tie-break: ${prev.packageName} vs ${next.packageName}",
                    prev.packageName <= next.packageName
                )
            }
        }
    }
}
