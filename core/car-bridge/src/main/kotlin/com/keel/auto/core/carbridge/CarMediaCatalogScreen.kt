package com.keel.auto.core.carbridge

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template

internal data class MediaGroupBucket(
    val title: String,
    val items: List<CarMediaEntry>,
    val matcher: (CarMediaEntry) -> Boolean
)

internal data class MediaCatalogBudget(val controlCount: Int, val browseCount: Int)

internal fun computeMediaCatalogBudget(limit: Int, controlTotal: Int, browseTotal: Int): MediaCatalogBudget {
    val safeLimit = limit.coerceAtLeast(0)
    if (browseTotal <= 0) {
        return MediaCatalogBudget(controlCount = minOf(controlTotal, safeLimit), browseCount = 0)
    }
    val maxBrowseReserve = minOf(browseTotal, (safeLimit / 2).coerceAtLeast(1))
    val controlCount = minOf(controlTotal, (safeLimit - maxBrowseReserve).coerceAtLeast(1))
    val browseCount = minOf(browseTotal, (safeLimit - controlCount).coerceAtLeast(0))
    return MediaCatalogBudget(controlCount = controlCount, browseCount = browseCount)
}

internal fun nextMediaPlaybackSpeed(currentSpeed: Float): Float {
    val next = MEDIA_SPEED_PRESETS.firstOrNull { it > currentSpeed + SPEED_EPSILON }
    return next ?: MEDIA_SPEED_PRESETS.first()
}

internal fun formatMediaPlaybackSpeed(speed: Float): String = when {
    kotlin.math.abs(speed - 1.0f) < SPEED_EPSILON -> "1.0x"
    kotlin.math.abs(speed - 1.25f) < SPEED_EPSILON -> "1.25x"
    kotlin.math.abs(speed - 1.5f) < SPEED_EPSILON -> "1.5x"
    kotlin.math.abs(speed - 2.0f) < SPEED_EPSILON -> "2.0x"
    else -> "${speed}x"
}

internal fun nextAudioTrackOption(tracks: List<CarMediaTrack>): CarMediaTrack? {
    if (tracks.isEmpty()) return null
    val selectedIdx = tracks.indexOfFirst { it.selected }
    return tracks[(selectedIdx + 1) % tracks.size]
}

internal fun nextSubtitleTrackOption(tracks: List<CarMediaTrack>): CarMediaTrack? {
    if (tracks.isEmpty()) return null
    val selectedIdx = tracks.indexOfFirst { it.selected }
    return when {
        selectedIdx < 0 -> tracks.first()
        selectedIdx >= tracks.lastIndex -> null
        else -> tracks[selectedIdx + 1]
    }
}

internal fun buildMediaGroupBuckets(
    mediaState: CarMediaState,
    favoritesLabel: String,
    localLabel: String,
    iptvLabel: String
): List<MediaGroupBucket> {
    if (mediaState.items.isEmpty()) return emptyList()
    val buckets = mutableListOf<MediaGroupBucket>()
    val isFavorite = { entry: CarMediaEntry -> matchesCategory(entry, favoritesLabel, CATEGORY_FAVORITES) }
    val isLocal = { entry: CarMediaEntry ->
        matchesCategory(entry, localLabel, CATEGORY_LOCAL, CATEGORY_LOCAL_SHORT)
    }
    val isIptv = { entry: CarMediaEntry ->
        matchesCategory(entry, iptvLabel, CATEGORY_IPTV) ||
            (entry.category.isBlank() && !isFavorite(entry) && !isLocal(entry))
    }
    addGroupBucketIfNonEmpty(buckets, favoritesLabel, mediaState.items, isFavorite)
    addGroupBucketIfNonEmpty(buckets, localLabel, mediaState.items, isLocal)
    addGroupBucketIfNonEmpty(buckets, iptvLabel, mediaState.items, isIptv)
    appendCustomGroupBuckets(buckets, mediaState)
    return buckets
}

private fun matchesCategory(entry: CarMediaEntry, label: String, vararg keys: String): Boolean =
    entry.category.equals(label, ignoreCase = true) ||
        keys.any { entry.category.equals(it, ignoreCase = true) }

private fun addGroupBucketIfNonEmpty(
    buckets: MutableList<MediaGroupBucket>,
    title: String,
    items: List<CarMediaEntry>,
    matcher: (CarMediaEntry) -> Boolean
) {
    val filtered = items.filter(matcher)
    if (filtered.isNotEmpty()) {
        buckets += MediaGroupBucket(title, filtered, matcher)
    }
}

private fun appendCustomGroupBuckets(buckets: MutableList<MediaGroupBucket>, mediaState: CarMediaState) {
    val seenLower = buckets.mapTo(mutableSetOf()) { it.title.lowercase() }
    val groupNames =
        (mediaState.groups + mediaState.items.map { it.group })
            .map(String::trim)
            .filter(String::isNotBlank)
    groupNames.forEach { groupName ->
        if (seenLower.add(groupName.lowercase())) {
            val matcher: (CarMediaEntry) -> Boolean = { it.group.equals(groupName, ignoreCase = true) }
            addGroupBucketIfNonEmpty(buckets, groupName, mediaState.items, matcher)
        }
    }
}

internal fun buildMediaItemRow(
    screen: Screen,
    dependencies: CarBridgeDependencies,
    entry: CarMediaEntry,
    isCurrent: Boolean
): Row {
    val ctx = screen.carContext
    val icon =
        if (isCurrent) {
            buildCarIcon(ctx, R.drawable.ic_keel_play, CarColor.PRIMARY)
        } else {
            buildCarIcon(ctx, R.drawable.ic_keel_media)
        }
    val builder =
        Row
            .Builder()
            .setImage(icon)
            .setTitle(entry.title)
            .setOnClickListener {
                dependencies.mediaController?.selectItem(entry.id)
                popBackToMirrorNavigation(screen)
            }
    val subtitle = resolveMediaItemSubtitle(ctx, entry, isCurrent)
    if (subtitle.isNotBlank()) {
        builder.addText(subtitle)
    }
    return builder.build()
}

internal fun popBackToMirrorNavigation(screen: Screen) {
    val manager = screen.screenManager
    manager.popTo(MirrorNavigationScreen.MIRROR_NAVIGATION_MARKER)
    if (manager.stackSize > 1 && manager.top === screen) {
        manager.pop()
    }
}

internal fun buildMediaSearchHeaderAction(screen: Screen, dependencies: CarBridgeDependencies): Action = Action
    .Builder()
    .setIcon(buildCarIcon(screen.carContext, R.drawable.ic_keel_search))
    .setOnClickListener {
        pushScreenIfShallow(screen) { CarMediaSearchScreen(screen.carContext, dependencies) }
    }
    .build()

internal fun buildDecoderModeRow(screen: Screen, dependencies: CarBridgeDependencies, mediaState: CarMediaState): Row {
    val carContext = screen.carContext
    val softwareMode = mediaState.preferSoftwareVideoDecoder
    val modeLabel =
        carContext.getString(
            if (softwareMode) R.string.car_media_decoder_software else R.string.car_media_decoder_auto
        )
    return Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_settings))
        .setTitle(carContext.getString(R.string.car_media_decoder_title))
        .addText(modeLabel)
        .setOnClickListener {
            val nextEnabled = !softwareMode
            dependencies.mediaController?.setPreferSoftwareVideoDecoder(nextEnabled)
            val nextLabel =
                carContext.getString(
                    if (nextEnabled) R.string.car_media_decoder_software else R.string.car_media_decoder_auto
                )
            showCarToast(carContext, carContext.getString(R.string.car_media_decoder_toast, nextLabel))
            screen.invalidate()
        }
        .build()
}

private fun resolveMediaItemSubtitle(carContext: CarContext, entry: CarMediaEntry, isCurrent: Boolean): String {
    val base =
        when {
            entry.subtitle.isNotBlank() &&
                entry.playlistName.isNotBlank() &&
                !entry.subtitle.contains(entry.playlistName, ignoreCase = true) ->
                "${entry.subtitle} • ${entry.playlistName}"
            entry.subtitle.isNotBlank() -> entry.subtitle
            entry.group.isNotBlank() && entry.playlistName.isNotBlank() -> "${entry.group} • ${entry.playlistName}"
            entry.group.isNotBlank() -> entry.group
            else -> entry.playlistName
        }
    return when {
        isCurrent && base.isNotBlank() -> carContext.getString(R.string.car_media_playing_item_desc, base)
        isCurrent -> carContext.getString(R.string.car_media_playing_now)
        else -> base
    }
}

private const val CATEGORY_FAVORITES = "FAVORITES"
private const val CATEGORY_LOCAL = "LOCAL_MEDIA"
private const val CATEGORY_LOCAL_SHORT = "LOCAL"
private const val CATEGORY_IPTV = "IPTV_STREAMS"
private const val SPEED_EPSILON = 0.01f
private val MEDIA_SPEED_PRESETS = listOf(1.0f, 1.25f, 1.5f, 2.0f)

/**
 * Media / IPTV grouped catalog, search entry point, and quick transport/track controls
 * opened from the Media Player action strip.
 */
class CarMediaCatalogScreen(carContext: CarContext, private val dependencies: CarBridgeDependencies) :
    Screen(carContext) {
    override fun onGetTemplate(): Template {
        val mediaState = dependencies.mediaController?.state?.value ?: CarMediaState()
        val limit = carListLimit(carContext)
        return if (mediaState.items.isEmpty()) {
            buildEmptyCatalogTemplate(limit)
        } else {
            buildGroupedCatalogTemplate(mediaState, limit)
        }
    }

    private fun buildEmptyCatalogTemplate(limit: Int): Template {
        val controlsBudget = (limit - 1).coerceAtLeast(1)
        val controls =
            buildList {
                add(buildSeekRow(R.drawable.ic_keel_seek_back, R.string.car_media_seek_back, -SEEK_STEP_MS))
                add(buildSeekRow(R.drawable.ic_keel_seek_forward, R.string.car_media_seek_forward, SEEK_STEP_MS))
                add(buildRefreshRow())
                add(buildStopMediaRow())
                buildBrightnessBoostOptionRow(this@CarMediaCatalogScreen, dependencies)?.let(::add)
                add(buildScaleOptionRow(this@CarMediaCatalogScreen, dependencies))
            }.take(controlsBudget)
        val controlsList = ItemList.Builder().apply { controls.forEach(::addItem) }.build()
        val fallbackList = ItemList.Builder().addItem(buildEmptyBrowserFallbackRow()).build()
        return ListTemplate
            .Builder()
            .setHeader(buildBackHeader(carContext, R.string.car_media_catalog_title))
            .addSectionedList(
                SectionedItemList.create(controlsList, carContext.getString(R.string.car_media_section_controls))
            )
            .addSectionedList(
                SectionedItemList.create(fallbackList, carContext.getString(R.string.car_media_section_items))
            )
            .build()
    }

    private fun buildGroupedCatalogTemplate(mediaState: CarMediaState, limit: Int): Template {
        val allControls = buildActiveControlRows(mediaState)
        val buckets =
            buildMediaGroupBuckets(
                mediaState = mediaState,
                favoritesLabel = carContext.getString(R.string.car_media_group_favorites),
                localLabel = carContext.getString(R.string.car_media_group_local),
                iptvLabel = carContext.getString(R.string.car_media_group_iptv)
            )
        val playlistRows =
            if (mediaState.playlists.size > 1) {
                mediaState.playlists.map(::buildPlaylistRow)
            } else {
                emptyList()
            }
        val browseRows = buckets.map(::buildGroupRow) + playlistRows + buildSearchRow()
        val budget = computeMediaCatalogBudget(limit, allControls.size, browseRows.size)

        val controlsList =
            ItemList.Builder().apply { allControls.take(budget.controlCount).forEach(::addItem) }.build()
        val groupsList =
            ItemList.Builder().apply { browseRows.take(budget.browseCount).forEach(::addItem) }.build()

        val header =
            Header
                .Builder()
                .setStartHeaderAction(Action.BACK)
                .setTitle(carContext.getString(R.string.car_media_catalog_title))
                .addEndHeaderAction(buildMediaSearchHeaderAction(this, dependencies))
                .build()

        return ListTemplate
            .Builder()
            .setHeader(header)
            .addSectionedList(
                SectionedItemList.create(controlsList, carContext.getString(R.string.car_media_section_controls))
            )
            .addSectionedList(
                SectionedItemList.create(groupsList, carContext.getString(R.string.car_media_section_groups))
            )
            .build()
    }

    private fun buildActiveControlRows(mediaState: CarMediaState): List<Row> {
        val rows = mutableListOf(buildSpeedRow(mediaState))
        buildBrightnessBoostOptionRow(this, dependencies)?.let { rows += it }
        rows += buildDecoderModeRow(this, dependencies, mediaState)
        rows += buildRefreshRow(mediaState.isRefreshingPlaylists)
        if (mediaState.audioTracks.isNotEmpty()) {
            rows += buildAudioTrackRow(mediaState.audioTracks)
        }
        if (mediaState.subtitleTracks.isNotEmpty()) {
            rows += buildSubtitleTrackRow(mediaState.subtitleTracks)
        }
        rows += buildSeekRow(R.drawable.ic_keel_seek_back, R.string.car_media_seek_back, -SEEK_STEP_MS)
        rows += buildSeekRow(R.drawable.ic_keel_seek_forward, R.string.car_media_seek_forward, SEEK_STEP_MS)
        rows += buildStopMediaRow()
        rows += buildScaleOptionRow(this, dependencies)
        return rows
    }

    private fun buildSpeedRow(mediaState: CarMediaState): Row {
        val currentLabel = formatMediaPlaybackSpeed(mediaState.playbackSpeed)
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_settings))
            .setTitle(carContext.getString(R.string.car_media_speed_title))
            .addText(carContext.getString(R.string.car_media_speed_desc, currentLabel))
            .setOnClickListener {
                val nextSpeed = nextMediaPlaybackSpeed(mediaState.playbackSpeed)
                dependencies.mediaController?.setPlaybackSpeed(nextSpeed)
                val nextLabel = formatMediaPlaybackSpeed(nextSpeed)
                showCarToast(carContext, carContext.getString(R.string.car_media_speed_toast, nextLabel))
                invalidate()
            }
            .build()
    }

    private fun buildRefreshRow(isRefreshing: Boolean = false): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_reload))
        .setTitle(carContext.getString(R.string.car_media_refresh_title))
        .addText(
            carContext.getString(
                if (isRefreshing) R.string.car_media_refreshing_desc else R.string.car_media_refresh_desc
            )
        )
        .setOnClickListener {
            dependencies.mediaController?.refreshPlaylists { count, error ->
                val msg =
                    when {
                        !error.isNullOrBlank() -> carContext.getString(R.string.car_media_refresh_error_toast, error)
                        count > 0 -> carContext.getString(R.string.car_media_refreshed_count_toast, count)
                        else -> carContext.getString(R.string.car_media_refreshed_toast)
                    }
                showCarToast(carContext, msg)
                invalidate()
            }
            invalidate()
        }
        .build()

    private fun buildPlaylistRow(playlist: CarMediaPlaylist): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_playlist))
        .setTitle(carContext.getString(R.string.car_media_playlist_row_title, playlist.name))
        .addText(carContext.getString(R.string.car_media_group_count, playlist.itemCount))
        .setOnClickListener {
            pushScreenIfShallow(this) {
                CarMediaGroupScreen(
                    carContext = carContext,
                    dependencies = dependencies,
                    groupTitle = playlist.name,
                    itemMatcher = { entry -> entry.playlistId == playlist.id }
                )
            }
        }
        .build()

    private fun buildAudioTrackRow(tracks: List<CarMediaTrack>): Row {
        val active = tracks.firstOrNull { it.selected }
        val activeLabel = active?.label?.ifBlank { active.language }
            ?: carContext.getString(R.string.car_media_track_default)
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_media))
            .setTitle(carContext.getString(R.string.car_media_audio_track_title))
            .addText(carContext.getString(R.string.car_media_audio_track_desc, activeLabel))
            .setOnClickListener {
                val next = nextAudioTrackOption(tracks) ?: return@setOnClickListener
                dependencies.mediaController?.selectAudioTrack(next.id)
                invalidate()
            }
            .build()
    }

    private fun buildSubtitleTrackRow(tracks: List<CarMediaTrack>): Row {
        val active = tracks.firstOrNull { it.selected }
        val activeLabel = active?.label?.ifBlank { active.language }
            ?: carContext.getString(R.string.car_media_subtitle_track_off)
        return Row
            .Builder()
            .setImage(buildCarIcon(carContext, R.drawable.ic_keel_media))
            .setTitle(carContext.getString(R.string.car_media_subtitle_track_title))
            .addText(carContext.getString(R.string.car_media_audio_track_desc, activeLabel))
            .setOnClickListener {
                val next = nextSubtitleTrackOption(tracks)
                dependencies.mediaController?.selectSubtitleTrack(next?.id)
                invalidate()
            }
            .build()
    }

    private fun buildGroupRow(bucket: MediaGroupBucket): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_playlist))
        .setTitle(bucket.title)
        .addText(carContext.getString(R.string.car_media_group_count, bucket.items.size))
        .setOnClickListener {
            pushScreenIfShallow(this) {
                CarMediaGroupScreen(carContext, dependencies, bucket.title, bucket.matcher)
            }
        }
        .build()

    private fun buildSearchRow(): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_search))
        .setTitle(carContext.getString(R.string.car_media_search_row_title))
        .addText(carContext.getString(R.string.car_media_search_row_desc))
        .setOnClickListener {
            pushScreenIfShallow(this) { CarMediaSearchScreen(carContext, dependencies) }
        }
        .build()

    private fun buildSeekRow(iconRes: Int, titleRes: Int, deltaMs: Long): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, iconRes))
        .setTitle(carContext.getString(titleRes))
        .setOnClickListener {
            dependencies.mediaController?.seekBy(deltaMs)
        }
        .build()

    private fun buildStopMediaRow(): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_stop))
        .setTitle(carContext.getString(R.string.car_action_stop))
        .setOnClickListener {
            dependencies.mediaController?.stop()
            invalidate()
        }
        .build()

    private fun buildEmptyBrowserFallbackRow(): Row = Row
        .Builder()
        .setImage(buildCarIcon(carContext, R.drawable.ic_keel_browser))
        .setTitle(carContext.getString(R.string.car_media_empty_title))
        .addText(carContext.getString(R.string.car_media_empty_desc))
        .setOnClickListener {
            dependencies.browserController?.loadUrlOrSearch(YOUTUBE_HOME_URL)
            dependencies.sourceSwitcher?.selectMode(CarVideoSourceMode.WEB_BROWSER)
            screenManager.pop()
        }
        .build()
}
