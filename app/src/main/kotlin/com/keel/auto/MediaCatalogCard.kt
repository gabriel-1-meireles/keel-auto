package com.keel.auto

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.keel.auto.feature.mediaplayer.IptvPlaylist
import com.keel.auto.feature.mediaplayer.MediaCategory
import com.keel.auto.feature.mediaplayer.MediaPlayerUiState
import com.keel.auto.feature.mediaplayer.MediaSourceItem

private val CHANNEL_LOGO_SIZE = 40.dp

internal data class CatalogFilterState(
    val searchQuery: String = "",
    val selectedCategory: MediaCategory? = null,
    val selectedPlaylistId: String? = null,
    val selectedGroup: String? = null,
    val pageLimit: Int = 200
) {
    fun hasActiveFilters(): Boolean = searchQuery.isNotBlank() ||
        selectedCategory != null ||
        selectedPlaylistId != null ||
        selectedGroup != null
}

internal data class CatalogFilterCallbacks(
    val onSearchChange: (String) -> Unit,
    val onSelectCategory: (MediaCategory?) -> Unit,
    val onSelectPlaylist: (String?) -> Unit,
    val onSelectGroup: (String?) -> Unit,
    val onResetFilters: () -> Unit,
    val onLoadMore: () -> Unit
)

@Suppress("LongParameterList")
internal fun LazyListScope.mediaCatalogItems(
    mediaState: MediaPlayerUiState,
    displayedItems: List<MediaSourceItem>,
    filterState: CatalogFilterState,
    filterCallbacks: CatalogFilterCallbacks,
    actions: MediaTabActions,
    onEmptyCta: () -> Unit
) {
    val activePlaylists = mediaState.playlists.filter { it.enabled }
    val playlistNameById = activePlaylists.associate { it.id to it.name }
    val totalCount = mediaState.totalCatalogCount.coerceAtLeast(mediaState.catalog.size)
    val showPlaylistOrigin = activePlaylists.size > 1

    item(key = "media_catalog_header", contentType = "header") {
        KeelSectionHeader(title = stringResource(R.string.media_catalog_title, totalCount))
    }
    if (totalCount > 0 || filterState.hasActiveFilters()) {
        item(key = "media_catalog_filters", contentType = "filters") {
            CatalogSearchAndFilters(filterState, activePlaylists, mediaState.visibleGroups, filterCallbacks)
        }
    }
    if (displayedItems.isEmpty()) {
        item(key = "media_catalog_empty", contentType = "empty") {
            CatalogEmptyStateCard(filterState.hasActiveFilters(), filterCallbacks.onResetFilters, onEmptyCta)
        }
    } else {
        items(items = displayedItems, key = { it.id }, contentType = { "catalog_row" }) { item ->
            val origin = if (showPlaylistOrigin) item.playlistId?.let(playlistNameById::get).orEmpty() else ""
            MediaCatalogRow(
                item = item,
                playlistOrigin = origin,
                isCurrent = mediaState.currentItem?.id == item.id,
                onSelect = { actions.onSelectCatalogItem(item.id) },
                onToggleFavorite = { actions.onToggleFavorite(item.id) },
                onRemove = { actions.onRemoveCatalogItem(item.id) }
            )
        }
        if (displayedItems.size >= filterState.pageLimit && displayedItems.size < totalCount) {
            item(key = "media_catalog_load_more", contentType = "load_more") {
                OutlinedButton(
                    onClick = filterCallbacks.onLoadMore,
                    modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch)
                ) { Text(text = stringResource(R.string.media_catalog_load_more)) }
            }
        }
    }
}

@Composable
private fun CatalogEmptyStateCard(filtered: Boolean, onResetFilters: () -> Unit, onEmptyCta: () -> Unit) {
    KeelEmptyState(
        iconRes = R.drawable.ic_ui_media,
        title = stringResource(R.string.media_catalog_title, 0),
        description = stringResource(
            if (filtered) R.string.media_catalog_filtered_empty else R.string.media_catalog_empty
        ),
        ctaLabel = stringResource(
            if (filtered) R.string.media_catalog_reset_filters else R.string.media_empty_cta
        ),
        onCta = if (filtered) onResetFilters else onEmptyCta
    )
}

@Composable
private fun CatalogSearchAndFilters(
    filterState: CatalogFilterState,
    activePlaylists: List<IptvPlaylist>,
    visibleGroups: List<String>,
    callbacks: CatalogFilterCallbacks
) {
    Column(verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)) {
        OutlinedTextField(
            value = filterState.searchQuery,
            onValueChange = callbacks.onSearchChange,
            placeholder = { Text(text = stringResource(R.string.media_search_placeholder)) },
            singleLine = true,
            shape = MaterialTheme.shapes.large,
            trailingIcon =
            if (filterState.searchQuery.isNotEmpty()) {
                {
                    IconButton(
                        onClick = { callbacks.onSearchChange("") },
                        modifier = Modifier.size(KeelSpacing.minTouch)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_ui_close),
                            contentDescription = stringResource(R.string.media_search_clear),
                            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: visual icon inside 48.dp IconButton
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            } else {
                null
            },
            modifier = Modifier.fillMaxWidth()
        )
        CatalogCategoryAndPlaylistRow(
            filterState = filterState,
            activePlaylists = activePlaylists,
            callbacks = callbacks
        )
        if (visibleGroups.isNotEmpty()) {
            CatalogGroupFilterRow(
                selectedGroup = filterState.selectedGroup,
                visibleGroups = visibleGroups,
                onSelectGroup = callbacks.onSelectGroup
            )
        }
    }
}

@Composable
private fun CatalogCategoryAndPlaylistRow(
    filterState: CatalogFilterState,
    activePlaylists: List<IptvPlaylist>,
    callbacks: CatalogFilterCallbacks
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.xs),
        contentPadding = PaddingValues(vertical = 2.dp)
    ) {
        item(key = "cat_all") {
            CatalogFilterChip(
                label = stringResource(R.string.media_filter_all),
                selected = filterState.selectedCategory == null && filterState.selectedPlaylistId == null,
                onClick = {
                    callbacks.onSelectCategory(null)
                    callbacks.onSelectPlaylist(null)
                }
            )
        }
        item(key = "cat_fav") {
            val isFav = filterState.selectedCategory == MediaCategory.FAVORITES
            CatalogFilterChip(
                label = stringResource(R.string.media_category_favorites),
                selected = isFav,
                onClick = {
                    callbacks.onSelectPlaylist(null)
                    callbacks.onSelectCategory(if (isFav) null else MediaCategory.FAVORITES)
                }
            )
        }
        item(key = "cat_local") {
            val isLocal = filterState.selectedCategory == MediaCategory.LOCAL_MEDIA
            CatalogFilterChip(
                label = stringResource(R.string.media_category_local),
                selected = isLocal,
                onClick = {
                    callbacks.onSelectPlaylist(null)
                    callbacks.onSelectCategory(if (isLocal) null else MediaCategory.LOCAL_MEDIA)
                }
            )
        }
        if (activePlaylists.size > 1) {
            items(items = activePlaylists, key = { "pl_${it.id}" }) { pl ->
                val selected = filterState.selectedPlaylistId == pl.id
                CatalogFilterChip(
                    label = pl.name,
                    selected = selected,
                    onClick = {
                        callbacks.onSelectCategory(null)
                        callbacks.onSelectPlaylist(if (selected) null else pl.id)
                    }
                )
            }
        }
    }
}

@Composable
private fun CatalogFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = Modifier.heightIn(min = KeelSpacing.minTouch),
        label = { Text(text = label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    )
}

@Composable
private fun CatalogGroupFilterRow(
    selectedGroup: String?,
    visibleGroups: List<String>,
    onSelectGroup: (String?) -> Unit
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.xs),
        contentPadding = PaddingValues(vertical = 2.dp)
    ) {
        item(key = "grp_all") {
            FilterChip(
                selected = selectedGroup == null,
                onClick = { onSelectGroup(null) },
                modifier = Modifier.heightIn(min = KeelSpacing.minTouch),
                label = { Text(text = stringResource(R.string.media_filter_all_groups), maxLines = 1) }
            )
        }
        items(items = visibleGroups, key = { "grp_${it.lowercase()}" }) { group ->
            val selected = selectedGroup.equals(group, ignoreCase = true)
            FilterChip(
                selected = selected,
                onClick = { onSelectGroup(if (selected) null else group) },
                modifier = Modifier.heightIn(min = KeelSpacing.minTouch),
                label = { Text(text = group, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun MediaCatalogRow(
    item: MediaSourceItem,
    playlistOrigin: String,
    isCurrent: Boolean,
    onSelect: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRemove: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val colors = MaterialTheme.colorScheme
    val isFavorite = item.category == MediaCategory.FAVORITES
    val baseSubtitle = item.groupTitle.ifBlank { categoryLabel(item.category) }
    val subtitle =
        if (playlistOrigin.isNotBlank()) "$baseSubtitle · $playlistOrigin" else baseSubtitle
    val containerColor = if (isCurrent) colors.primaryContainer else colors.surfaceContainerLow
    val titleColor = if (isCurrent) colors.onPrimaryContainer else colors.onSurface
    val subtitleColor = if (isCurrent) titleColor.copy(alpha = 0.8f) else colors.onSurfaceVariant

    Surface(
        modifier = Modifier.fillMaxWidth().semantics { selected = isCurrent },
        shape = MaterialTheme.shapes.large,
        color = containerColor
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = KeelSpacing.minTouch)
                .clickable {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelect()
                }
                .padding(start = KeelSpacing.md, end = KeelSpacing.xs, top = KeelSpacing.sm, bottom = KeelSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(KeelSpacing.md)
        ) {
            ChannelLogoBadge(logoUrl = item.logoUrl, title = item.title, isCurrent = isCurrent)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = subtitleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            CatalogRowActions(item.title, isFavorite, isCurrent, onToggleFavorite, onRemove)
        }
    }
}

@Composable
private fun ChannelLogoBadge(logoUrl: String, title: String, isCurrent: Boolean) {
    var loadFailed by remember(logoUrl) { mutableStateOf(false) }
    if (logoUrl.isBlank() || loadFailed || isCurrent) {
        KeelRowIconBadge(
            iconRes = if (isCurrent) R.drawable.ic_ui_play else R.drawable.ic_ui_media,
            highlighted = isCurrent
        )
    } else {
        Box(
            modifier = Modifier
                .size(CHANNEL_LOGO_SIZE)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            AsyncImage(
                model = logoUrl,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                onError = { loadFailed = true },
                modifier = Modifier.size(CHANNEL_LOGO_SIZE).clip(CircleShape)
            )
        }
    }
}

@Composable
private fun CatalogRowActions(
    title: String,
    isFavorite: Boolean,
    isCurrent: Boolean,
    onToggleFavorite: () -> Unit,
    onRemove: () -> Unit
) {
    val favDesc = stringResource(if (isFavorite) R.string.media_favorite_remove else R.string.media_favorite_add)
    val remDesc = stringResource(R.string.media_item_remove)
    val baseTint = if (isCurrent) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val favTint = if (isFavorite && !isCurrent) MaterialTheme.colorScheme.primary else baseTint

    IconButton(
        onClick = onToggleFavorite,
        modifier = Modifier.size(KeelSpacing.minTouch).semantics { contentDescription = "$favDesc: $title" }
    ) {
        Icon(
            painter = painterResource(
                if (isFavorite) R.drawable.ic_ui_star_filled else R.drawable.ic_ui_star_outline
            ),
            contentDescription = null,
            tint = favTint,
            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: visual icon inside 48.dp IconButton
            modifier = Modifier.size(20.dp)
        )
    }
    IconButton(
        onClick = onRemove,
        modifier = Modifier.size(KeelSpacing.minTouch).semantics { contentDescription = "$remDesc: $title" }
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_ui_close),
            contentDescription = null,
            tint = baseTint,
            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: visual icon inside 48.dp IconButton
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun categoryLabel(category: MediaCategory): String = when (category) {
    MediaCategory.FAVORITES -> stringResource(R.string.media_category_favorites)
    MediaCategory.IPTV_STREAMS -> stringResource(R.string.media_category_iptv)
    MediaCategory.LOCAL_MEDIA -> stringResource(R.string.media_category_local)
}
