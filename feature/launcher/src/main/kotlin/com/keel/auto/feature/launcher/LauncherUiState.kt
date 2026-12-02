package com.keel.auto.feature.launcher

/** Installed launchable application entry rendered in CarLauncherActivity. */
data class LaunchableApp(val packageName: String, val label: String, val isFavorite: Boolean = false)

/** Four-state visual content model for the landscape app catalog. */
sealed interface LauncherContentState {
    data object Loading : LauncherContentState

    data object Empty : LauncherContentState

    data class Error(val message: String) : LauncherContentState

    data class Success(val apps: List<LaunchableApp>) : LauncherContentState
}

/** Consolidated UI state rendered on CarLauncherActivity and onboarding previews. */
data class LauncherUiState(
    val title: String = "Keel Auto",
    val subtitle: String = "Android Auto Developer Mode Mirroring",
    val allApps: List<LaunchableApp> = emptyList(),
    val visibleApps: List<LaunchableApp> = emptyList(),
    val searchQuery: String = "",
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val isForceLandscape: Boolean = false,
    val isFloatingDockEnabled: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val isScreenDimmed: Boolean = false,
    val appProfiles: Map<String, AppDisplayProfile> = emptyMap(),
    val editingApp: LaunchableApp? = null,
    val editingProfile: AppDisplayProfile? = null
) {
    val contentState: LauncherContentState
        get() =
            when {
                isLoading -> LauncherContentState.Loading
                errorMessage != null -> LauncherContentState.Error(errorMessage)
                visibleApps.isEmpty() -> LauncherContentState.Empty
                else -> LauncherContentState.Success(visibleApps)
            }
}

/** Pure JVM-safe catalog sorting, favorite toggling, and search filtering logic. */
object LauncherStateReducer {
    fun buildCatalog(
        rawApps: List<LaunchableApp>,
        favoritePackages: Set<String>,
        searchQuery: String
    ): List<LaunchableApp> {
        val normalizedQuery = searchQuery.trim()
        return rawApps
            .asSequence()
            .map { app -> app.copy(isFavorite = favoritePackages.contains(app.packageName)) }
            .filter { app ->
                normalizedQuery.isEmpty() ||
                    app.label.contains(normalizedQuery, ignoreCase = true) ||
                    app.packageName.contains(normalizedQuery, ignoreCase = true)
            }
            .sortedWith(
                compareByDescending<LaunchableApp> { it.isFavorite }
                    .thenBy { it.label.lowercase() }
                    .thenBy { it.packageName }
            )
            .toList()
    }

    fun toggleFavorite(favorites: Set<String>, packageName: String): Set<String> =
        if (favorites.contains(packageName)) favorites - packageName else favorites + packageName
}
