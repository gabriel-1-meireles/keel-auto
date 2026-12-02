package com.keel.auto.feature.launcher

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

private val TOUCH_TARGET_MIN = 48.dp
private val CARD_HEIGHT_MIN = 72.dp
private val GRID_MIN_CELL_WIDTH = 240.dp
private const val LOADING_SKELETON_COUNT = 6
private const val STAR_POINTS = 5
private const val STAR_OUTER_ANGLE_OFFSET_DEG = -90.0
private const val STAR_HALF_STEP_DEG = 36.0
private const val STAR_INNER_RATIO = 0.44f
private const val DEGREES_IN_CIRCLE = 360.0
private const val TUNE_LINE_TOP_Y = 0.25f
private const val TUNE_LINE_MID_Y = 0.5f
private const val TUNE_LINE_BOT_Y = 0.75f
private const val TUNE_KNOB_TOP_X = 0.7f
private const val TUNE_KNOB_MID_X = 0.35f
private const val TUNE_KNOB_BOT_X = 0.6f
private const val TUNE_KNOB_RADIUS_RATIO = 0.13f

private data class TuneSliderSpec(val yFraction: Float, val knobXFraction: Float)

private data class TuneSliderGeometry(val start: Offset, val end: Offset, val knobCenter: Offset)

private val TUNE_SLIDER_SPECS =
    listOf(
        TuneSliderSpec(TUNE_LINE_TOP_Y, TUNE_KNOB_TOP_X),
        TuneSliderSpec(TUNE_LINE_MID_Y, TUNE_KNOB_MID_X),
        TuneSliderSpec(TUNE_LINE_BOT_Y, TUNE_KNOB_BOT_X)
    )

private val STAR_OUTER_COS =
    FloatArray(STAR_POINTS) { index ->
        val deg = STAR_OUTER_ANGLE_OFFSET_DEG + index * (DEGREES_IN_CIRCLE / STAR_POINTS)
        cos(Math.toRadians(deg)).toFloat()
    }
private val STAR_OUTER_SIN =
    FloatArray(STAR_POINTS) { index ->
        val deg = STAR_OUTER_ANGLE_OFFSET_DEG + index * (DEGREES_IN_CIRCLE / STAR_POINTS)
        sin(Math.toRadians(deg)).toFloat()
    }
private val STAR_INNER_COS =
    FloatArray(STAR_POINTS) { index ->
        val deg = STAR_OUTER_ANGLE_OFFSET_DEG + index * (DEGREES_IN_CIRCLE / STAR_POINTS) + STAR_HALF_STEP_DEG
        cos(Math.toRadians(deg)).toFloat()
    }
private val STAR_INNER_SIN =
    FloatArray(STAR_POINTS) { index ->
        val deg = STAR_OUTER_ANGLE_OFFSET_DEG + index * (DEGREES_IN_CIRCLE / STAR_POINTS) + STAR_HALF_STEP_DEG
        sin(Math.toRadians(deg)).toFloat()
    }

/** Landscape launcher screen supporting compact header preview and 4-state app catalog UI. */
@Suppress("LongParameterList")
@Composable
fun LauncherScreen(
    state: LauncherUiState = LauncherUiState(),
    modifier: Modifier = Modifier,
    onSearchChange: (String) -> Unit = {},
    onAppClick: (LaunchableApp) -> Unit = {},
    onToggleFavorite: (String) -> Unit = {},
    onToggleForceLandscape: () -> Unit = {},
    onToggleDock: () -> Unit = {},
    onToggleScreenDim: () -> Unit = {},
    onRetry: () -> Unit = {},
    icons: Map<String, ImageBitmap> = emptyMap(),
    onRequestIcon: (String) -> Unit = {},
    onEditProfile: ((LaunchableApp) -> Unit)? = null,
    onSaveProfile: (AppDisplayProfile) -> Unit = {},
    onDismissProfileEditor: () -> Unit = {}
) {
    val isHeaderOnly =
        state.allApps.isEmpty() && !state.isLoading && state.errorMessage == null && state.visibleApps.isEmpty()
    if (isHeaderOnly) {
        LauncherHeaderOnly(title = state.title, subtitle = state.subtitle, modifier = modifier)
        return
    }
    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(modifier = Modifier.fillMaxSize(), containerColor = MaterialTheme.colorScheme.background) { pad ->
            Column(
                modifier = Modifier.fillMaxSize().padding(pad).padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                LauncherTopBar(state, onSearchChange, onToggleForceLandscape, onToggleDock, onToggleScreenDim)
                Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    LauncherCatalogContent(
                        state = state,
                        icons = icons,
                        onRequestIcon = onRequestIcon,
                        onSearchChange = onSearchChange,
                        onAppClick = onAppClick,
                        onToggleFavorite = onToggleFavorite,
                        onEditProfile = onEditProfile,
                        onRetry = onRetry
                    )
                }
            }
        }
        if (state.isScreenDimmed) ScreenDimOverlay(onWake = onToggleScreenDim)
    }
    val editingApp = state.editingApp
    val editingProfile = state.editingProfile
    if (editingApp != null && editingProfile != null) {
        AppProfileDialog(editingApp, editingProfile, onSave = onSaveProfile, onDismiss = onDismissProfileEditor)
    }
}

@Composable
private fun LauncherHeaderOnly(title: String, subtitle: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun LauncherTopBar(
    state: LauncherUiState,
    onSearchChange: (String) -> Unit,
    onToggleForceLandscape: () -> Unit,
    onToggleDock: () -> Unit,
    onToggleScreenDim: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.widthIn(min = 140.dp, max = 220.dp)) {
            Text(
                text = state.title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${state.visibleApps.size}/${state.allApps.size} apps",
                style = MaterialTheme.typography.bodySmall.merge(TextStyle(fontFeatureSettings = "tnum")),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = onSearchChange,
            modifier = Modifier.weight(1f).heightIn(min = TOUCH_TARGET_MIN),
            singleLine = true,
            placeholder = { Text(text = stringResource(R.string.launcher_search_hint)) }
        )
        OverlayControlChip(
            label = stringResource(R.string.launcher_force_landscape),
            selected = state.isForceLandscape,
            onClick = onToggleForceLandscape
        )
        OverlayControlChip(
            label = stringResource(R.string.launcher_floating_dock),
            selected = state.isFloatingDockEnabled,
            onClick = onToggleDock
        )
        OverlayControlChip(
            label = stringResource(R.string.launcher_dim_screen),
            selected = state.isScreenDimmed,
            onClick = onToggleScreenDim
        )
    }
}

@Composable
private fun OverlayControlChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = Modifier.heightIn(min = TOUCH_TARGET_MIN),
        label = { Text(text = label, maxLines = 1) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
        )
    )
}

@Suppress("LongParameterList")
@Composable
private fun LauncherCatalogContent(
    state: LauncherUiState,
    icons: Map<String, ImageBitmap>,
    onRequestIcon: (String) -> Unit,
    onSearchChange: (String) -> Unit,
    onAppClick: (LaunchableApp) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onEditProfile: ((LaunchableApp) -> Unit)?,
    onRetry: () -> Unit
) {
    when (val content = state.contentState) {
        is LauncherContentState.Loading -> LauncherLoadingGrid()
        is LauncherContentState.Empty ->
            LauncherEmptyState(
                searchQuery = state.searchQuery,
                onClearSearch = { onSearchChange("") },
                onRetry = onRetry
            )

        is LauncherContentState.Error ->
            LauncherErrorState(message = content.message, onRetry = onRetry)

        is LauncherContentState.Success ->
            LauncherAppGrid(
                apps = content.apps,
                icons = icons,
                appProfiles = state.appProfiles,
                onRequestIcon = onRequestIcon,
                onAppClick = onAppClick,
                onToggleFavorite = onToggleFavorite,
                onEditProfile = onEditProfile
            )
    }
}

@Composable
private fun LauncherLoadingGrid() {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(R.string.launcher_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = GRID_MIN_CELL_WIDTH),
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(
                count = LOADING_SKELETON_COUNT,
                key = { index -> "loading_skeleton_$index" },
                contentType = { "skeleton" }
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth().height(CARD_HEIGHT_MIN),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {}
            }
        }
    }
}

@Composable
private fun LauncherEmptyState(searchQuery: String, onClearSearch: () -> Unit, onRetry: () -> Unit) {
    val hasQuery = searchQuery.isNotBlank()
    val emptyTitle = stringResource(R.string.launcher_empty_title)
    val message = if (hasQuery) "$emptyTitle: \"$searchQuery\"" else emptyTitle
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(modifier = Modifier.height(14.dp))
        Button(
            onClick = if (hasQuery) onClearSearch else onRetry,
            modifier = Modifier.heightIn(min = TOUCH_TARGET_MIN)
        ) {
            Text(text = stringResource(R.string.launcher_empty_cta))
        }
    }
}

@Composable
private fun LauncherErrorState(message: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.error
        )
        Spacer(modifier = Modifier.height(14.dp))
        Button(
            onClick = onRetry,
            modifier = Modifier.heightIn(min = TOUCH_TARGET_MIN)
        ) {
            Text(text = stringResource(R.string.launcher_error_retry))
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun LauncherAppGrid(
    apps: List<LaunchableApp>,
    icons: Map<String, ImageBitmap>,
    appProfiles: Map<String, AppDisplayProfile>,
    onRequestIcon: (String) -> Unit,
    onAppClick: (LaunchableApp) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onEditProfile: ((LaunchableApp) -> Unit)?
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = GRID_MIN_CELL_WIDTH),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(items = apps, key = { it.packageName }) { app ->
            val icon = icons[app.packageName]
            if (icon == null) {
                LaunchedEffect(app.packageName) {
                    onRequestIcon(app.packageName)
                }
            }
            LauncherAppCard(
                app = app,
                icon = icon,
                profile = appProfiles[app.packageName],
                onClick = { onAppClick(app) },
                onToggleFavorite = { onToggleFavorite(app.packageName) },
                onEditProfile = { onEditProfile?.invoke(app) }
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun LauncherAppCard(
    app: LaunchableApp,
    icon: ImageBitmap?,
    profile: AppDisplayProfile?,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onEditProfile: () -> Unit
) {
    val borderColor =
        if (app.isFavorite) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outlineVariant
        }
    val hasCustomProfile = profile?.hasCustomOverrides() == true

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = CARD_HEIGHT_MIN),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppIconBadge(label = app.label, icon = icon)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProfileEditButton(
                    appLabel = app.label,
                    isCustom = hasCustomProfile,
                    onClick = onEditProfile
                )
                FavoriteToggleButton(
                    appLabel = app.label,
                    isFavorite = app.isFavorite,
                    onClick = onToggleFavorite
                )
            }
        }
    }
}

@Composable
private fun AppIconBadge(label: String, icon: ImageBitmap?) {
    val initial = label.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        if (icon != null) {
            Image(
                bitmap = icon,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit
            )
        } else {
            Text(
                text = initial,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun ProfileEditButton(appLabel: String, isCustom: Boolean, onClick: () -> Unit) {
    val actionPrefix = stringResource(R.string.launcher_profile_edit)
    val actionDescription = "$actionPrefix: $appLabel"
    val tint =
        if (isCustom) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }

    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(TOUCH_TARGET_MIN)
            .semantics { contentDescription = actionDescription }
    ) {
        Spacer(
            modifier = Modifier
                .size(20.dp)
                .drawWithCache {
                    val strokePx = 2.dp.toPx()
                    val radius = size.minDimension * TUNE_KNOB_RADIUS_RATIO
                    val sliders =
                        TUNE_SLIDER_SPECS.map { spec ->
                            val y = size.height * spec.yFraction
                            TuneSliderGeometry(
                                start = Offset(0f, y),
                                end = Offset(size.width, y),
                                knobCenter = Offset(size.width * spec.knobXFraction, y)
                            )
                        }
                    onDrawBehind {
                        sliders.forEach { slider ->
                            drawLine(
                                color = tint,
                                start = slider.start,
                                end = slider.end,
                                strokeWidth = strokePx,
                                cap = StrokeCap.Round
                            )
                            drawCircle(color = tint, radius = radius, center = slider.knobCenter)
                        }
                    }
                }
        )
    }
}

@Composable
private fun FavoriteToggleButton(appLabel: String, isFavorite: Boolean, onClick: () -> Unit) {
    val actionPrefix =
        stringResource(
            if (isFavorite) R.string.launcher_favorite_remove else R.string.launcher_favorite_add
        )
    val actionDescription = "$actionPrefix: $appLabel"
    val tint =
        if (isFavorite) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }

    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(TOUCH_TARGET_MIN)
            .semantics { contentDescription = actionDescription }
    ) {
        StarIcon(filled = isFavorite, tint = tint, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun StarIcon(filled: Boolean, tint: Color, modifier: Modifier = Modifier) {
    Spacer(
        modifier = modifier.drawWithCache {
            val outerRadius = size.minDimension / 2f
            val innerRadius = outerRadius * STAR_INNER_RATIO
            val centerX = size.width / 2f
            val centerY = size.height / 2f
            val path = Path()

            for (index in 0 until STAR_POINTS) {
                val outerX = centerX + outerRadius * STAR_OUTER_COS[index]
                val outerY = centerY + outerRadius * STAR_OUTER_SIN[index]
                val innerX = centerX + innerRadius * STAR_INNER_COS[index]
                val innerY = centerY + innerRadius * STAR_INNER_SIN[index]
                if (index == 0) path.moveTo(outerX, outerY) else path.lineTo(outerX, outerY)
                path.lineTo(innerX, innerY)
            }
            path.close()

            val drawStyle = if (filled) Fill else Stroke(width = 2.dp.toPx())
            onDrawBehind {
                drawPath(path = path, color = tint, style = drawStyle)
            }
        }
    )
}
