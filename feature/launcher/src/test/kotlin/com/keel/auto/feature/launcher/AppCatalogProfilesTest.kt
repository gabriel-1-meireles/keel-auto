package com.keel.auto.feature.launcher

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [AppCatalogRepository.getAllProfiles], [AppProfileStore], and
 * [LauncherUiState] per-app profile editor state (`appProfiles`, `editingApp`, `editingProfile`).
 *
 * @invariant INV-LNC-01 LauncherUiState resolves 4-state content while carrying profile editor state.
 * @invariant INV-LNC-05 AppCatalogRepository.getAllProfiles returns deterministic per-app profiles
 *     without mutating unrelated apps.
 */
class AppCatalogProfilesTest {
    @Test
    fun appCatalogRepositoryGetAllProfilesReturnsDeterministicPersistedProfiles() {
        val prefs = InMemorySharedPreferences()
        val context = createPrefsContext(prefs)
        val profileStore = AppProfileStore(context)
        val repository = createJvmSafeRepository(context, profileStore)

        assertTrue(repository.getAllProfiles().isEmpty())

        val wazeProfile =
            AppDisplayProfile(
                packageName = "com.waze",
                forceLandscape = true,
                scaleMode = ProfileScaleMode.FILL,
                updatedAtMs = 1_000L
            )
        val mapsProfile =
            AppDisplayProfile(
                packageName = " com.google.android.apps.maps ",
                forceLandscape = false,
                scaleMode = ProfileScaleMode.CROP,
                updatedAtMs = 2_000L
            )

        repository.saveProfile(wazeProfile)
        repository.saveProfile(mapsProfile)
        // Corrupt or blank entries in prefs are ignored safely.
        prefs.edit().putString("profile:com.corrupt", "bad-payload").apply()
        repository.saveProfile(
            AppDisplayProfile(
                packageName = "   ",
                forceLandscape = true,
                scaleMode = ProfileScaleMode.FIT
            )
        )

        val allProfiles = repository.getAllProfiles()
        assertEquals(listOf("com.google.android.apps.maps", "com.waze"), allProfiles.keys.toList())
        assertEquals(
            mapsProfile.copy(packageName = "com.google.android.apps.maps"),
            allProfiles["com.google.android.apps.maps"]
        )
        assertEquals(wazeProfile, allProfiles["com.waze"])
        assertEquals(wazeProfile, repository.getProfile("com.waze"))
        assertEquals(
            AppDisplayProfile("com.example.unset", forceLandscape = false, scaleMode = ProfileScaleMode.FIT),
            repository.getProfile("com.example.unset")
        )

        profileStore.removeProfile("com.waze")
        assertEquals(setOf("com.google.android.apps.maps"), repository.getAllProfiles().keys)
    }

    @Test
    fun launcherUiStateTracksAppProfilesEditingAppAndEditingProfileWithoutBreakingContentState() {
        val initial = LauncherUiState()
        assertTrue(initial.appProfiles.isEmpty())
        assertNull(initial.editingApp)
        assertNull(initial.editingProfile)
        assertEquals(LauncherContentState.Empty, initial.contentState)

        val mapsApp = LaunchableApp("com.google.android.apps.maps", "Maps", isFavorite = true)
        val musicApp = LaunchableApp("com.spotify.music", "Spotify", isFavorite = false)
        val mapsProfile = AppDisplayProfile("com.google.android.apps.maps", true, ProfileScaleMode.FILL, 100L)
        val editingProfile = AppDisplayProfile("com.spotify.music", false, ProfileScaleMode.FIT, 0L)

        val editingState =
            LauncherUiState(
                allApps = listOf(mapsApp, musicApp),
                visibleApps = listOf(mapsApp, musicApp),
                appProfiles = mapOf(mapsApp.packageName to mapsProfile),
                editingApp = musicApp,
                editingProfile = editingProfile
            )

        assertEquals(mapOf(mapsApp.packageName to mapsProfile), editingState.appProfiles)
        assertEquals(musicApp, editingState.editingApp)
        assertEquals(editingProfile, editingState.editingProfile)
        assertEquals(LauncherContentState.Success(listOf(mapsApp, musicApp)), editingState.contentState)

        val savedProfile =
            editingProfile.copy(
                forceLandscape = true,
                scaleMode = ProfileScaleMode.CROP,
                updatedAtMs = 200L
            )
        val savedState =
            editingState.copy(
                appProfiles = editingState.appProfiles + (savedProfile.packageName to savedProfile),
                editingApp = null,
                editingProfile = null
            )

        assertNull(savedState.editingApp)
        assertNull(savedState.editingProfile)
        assertEquals(2, savedState.appProfiles.size)
        assertEquals(savedProfile, savedState.appProfiles[musicApp.packageName])
        assertEquals(mapsProfile, savedState.appProfiles[mapsApp.packageName])
    }

    @Test
    fun repositorySaveProfileByPackageAndResolveAppLabelHandleValidAndBlankInputs() {
        val prefs = InMemorySharedPreferences()
        val context = createPrefsContext(prefs)
        val profileStore = AppProfileStore(context)
        val repository = createJvmSafeRepository(context, profileStore)

        assertNull(repository.saveProfile("   ", forceLandscape = true, scaleMode = ProfileScaleMode.FILL))
        val saved =
            repository.saveProfile(
                packageName = " com.example.nav ",
                forceLandscape = true,
                scaleMode = ProfileScaleMode.CROP,
                updatedAtMs = 4_200L
            )
        assertEquals(
            AppDisplayProfile(
                packageName = "com.example.nav",
                forceLandscape = true,
                scaleMode = ProfileScaleMode.CROP,
                updatedAtMs = 4_200L
            ),
            saved
        )
        assertEquals(saved, repository.getProfile("com.example.nav"))

        val updated =
            repository.saveProfile(
                packageName = "com.example.nav",
                forceLandscape = false,
                scaleMode = ProfileScaleMode.FILL,
                updatedAtMs = 5_000L
            )
        assertEquals(updated, repository.getProfile("com.example.nav"))
        assertEquals("", repository.resolveAppLabel("   "))
    }

    @Test
    fun launcherUiStateTracksScreenDimmedIndependentlyFromContentState() {
        val apps = listOf(LaunchableApp("com.example.maps", "Maps", isFavorite = true))
        val normal = LauncherUiState(allApps = apps, visibleApps = apps)
        assertTrue(!normal.isScreenDimmed)
        assertEquals(LauncherContentState.Success(apps), normal.contentState)

        val dimmed = normal.copy(isScreenDimmed = true)
        assertTrue(dimmed.isScreenDimmed)
        assertEquals(LauncherContentState.Success(apps), dimmed.contentState)
    }

    @Test
    fun loadAppsCachesCatalogAcrossQueriesAndRecomputesFavoritesWithoutRequery() {
        val prefs = InMemorySharedPreferences()
        val context = createPrefsContext(prefs)
        val profileStore = AppProfileStore(context)
        var queryCount = 0
        val installed =
            mutableListOf(
                LaunchableApp("com.spotify.music", "Spotify"),
                LaunchableApp("com.google.android.apps.maps", "Maps")
            )
        val repository =
            createJvmSafeRepository(context, profileStore) {
                queryCount += 1
                installed.toList()
            }

        val initial = repository.loadApps()
        assertEquals(1, queryCount)
        assertEquals(listOf("Maps", "Spotify"), initial.map { it.label })

        repository.toggleFavorite("com.spotify.music")
        val filtered = repository.loadApps(searchQuery = "spot")
        val allWithFavorites = repository.loadApps()
        assertEquals(1, queryCount)
        assertEquals(listOf("com.spotify.music"), filtered.map { it.packageName })
        assertTrue(filtered.single().isFavorite)
        assertEquals(
            listOf("com.spotify.music", "com.google.android.apps.maps"),
            allWithFavorites.map { it.packageName }
        )
    }

    @Test
    fun invalidateCatalogCacheAndForceRefreshTriggerRequeryAndDropStaleInFlightResults() {
        val prefs = InMemorySharedPreferences()
        val context = createPrefsContext(prefs)
        val profileStore = AppProfileStore(context)
        var queryCount = 0
        var installed = listOf(LaunchableApp("com.example.one", "One"))
        lateinit var repository: AppCatalogRepository
        var invalidateDuringNextQuery = false
        repository =
            createJvmSafeRepository(context, profileStore) {
                queryCount += 1
                if (invalidateDuringNextQuery) {
                    invalidateDuringNextQuery = false
                    repository.invalidateCatalogCache("com.example.one")
                }
                installed
            }

        assertEquals(listOf("com.example.one"), repository.loadApps().map { it.packageName })
        assertEquals(1, queryCount)

        installed = listOf(LaunchableApp("com.example.one", "One"), LaunchableApp("com.example.two", "Two"))
        assertEquals(listOf("com.example.one"), repository.loadApps().map { it.packageName })
        assertEquals(1, queryCount)

        assertEquals(
            listOf("com.example.one", "com.example.two"),
            repository.loadApps(forceRefresh = true).map { it.packageName }
        )
        assertEquals(2, queryCount)

        invalidateDuringNextQuery = true
        installed = listOf(LaunchableApp("com.example.one", "One"))
        repository.invalidateCatalogCache("com.example.two")
        assertEquals(listOf("com.example.one"), repository.loadApps().map { it.packageName })
        assertEquals(3, queryCount)

        installed = listOf(LaunchableApp("com.example.three", "Three"))
        assertEquals(listOf("com.example.three"), repository.loadApps().map { it.packageName })
        assertEquals(4, queryCount)
    }

    private fun createJvmSafeRepository(
        context: Context,
        profileStore: AppProfileStore,
        queryRawApps: (() -> List<LaunchableApp>)? = null
    ): AppCatalogRepository {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafeInstance = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val repo = allocateMethod.invoke(unsafeInstance, AppCatalogRepository::class.java) as AppCatalogRepository

        setField(repo, "appContext", context)
        setField(repo, "favoritesStore", FavoriteAppsStore(context))
        setField(repo, "profileStore", profileStore)
        setField(repo, "onAppProfileResolved", { _: AppDisplayProfile -> })
        setField(repo, "ownPackageName", "com.keel.auto")
        setField(repo, "queryRawApps", queryRawApps)
        return repo
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    private fun createPrefsContext(prefs: SharedPreferences): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getPackageName(): String = "com.keel.auto"

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs

        override fun getSystemService(name: String): Any? = null
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()

        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = InMemoryEditor(data)

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit
    }

    private class InMemoryEditor(private val data: MutableMap<String, Any?>) : SharedPreferences.Editor {
        private val pending = linkedMapOf<String, Any?>()
        private var clearRequested = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = values?.toSet()
        }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun remove(key: String?): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = null
        }

        override fun clear(): SharedPreferences.Editor = apply {
            clearRequested = true
            pending.clear()
        }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            if (clearRequested) {
                data.clear()
                clearRequested = false
            }
            pending.forEach { (key, value) ->
                if (value == null) data.remove(key) else data[key] = value
            }
            pending.clear()
        }
    }
}
