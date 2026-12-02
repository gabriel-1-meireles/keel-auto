package com.keel.auto.feature.mediaplayer

/**
 * Pure-JVM grouped catalog hierarchy and browsing/search helpers for Android Auto
 * `MediaBrowser` / `MediaLibraryService` and mobile catalog views.
 * Enforces [INV-MP-01]: `FLAG_BROWSABLE` category IDs (`root`, `cat:favorites`, `cat:iptv`, `cat:local`),
 * playable leaf IDs (`item:<id>`), allowed URI schemes only, and zero `Bitmap` payloads.
 */
object MediaLibraryCatalog {
    const val ROOT_ID = "root"
    const val CATEGORY_FAVORITES_ID = "cat:favorites"
    const val CATEGORY_IPTV_ID = "cat:iptv"
    const val CATEGORY_LOCAL_ID = "cat:local"
    const val ITEM_PREFIX = "item:"

    /** Formats a playable Media3 `mediaId` for [itemId]. */
    fun itemMediaId(itemId: String): String = "$ITEM_PREFIX$itemId"

    /** Extracts the raw [MediaSourceItem.id] from a playable `item:<id>` mediaId, or `null` if not an item ID. */
    fun extractItemId(mediaId: String): String? =
        mediaId.takeIf { it.startsWith(ITEM_PREFIX) }?.removePrefix(ITEM_PREFIX)?.takeIf { it.isNotBlank() }

    /** Maps [category] to its stable `FLAG_BROWSABLE` category ID. */
    fun categoryIdFor(category: MediaCategory): String = when (category) {
        MediaCategory.FAVORITES -> CATEGORY_FAVORITES_ID
        MediaCategory.IPTV_STREAMS -> CATEGORY_IPTV_ID
        MediaCategory.LOCAL_MEDIA -> CATEGORY_LOCAL_ID
    }

    /** Resolves a category `mediaId` back to [MediaCategory], or `null` if unrecognized. */
    fun categoryForId(categoryId: String): MediaCategory? = when (categoryId) {
        CATEGORY_FAVORITES_ID -> MediaCategory.FAVORITES
        CATEGORY_IPTV_ID -> MediaCategory.IPTV_STREAMS
        CATEGORY_LOCAL_ID -> MediaCategory.LOCAL_MEDIA
        else -> null
    }

    /** Returns the user-facing title for [category]. */
    fun categoryTitle(category: MediaCategory): String = when (category) {
        MediaCategory.FAVORITES -> "Favoritos"
        MediaCategory.IPTV_STREAMS -> "IPTV e Streams"
        MediaCategory.LOCAL_MEDIA -> "Mídia Local"
    }

    /** Groups valid [items] by [MediaCategory], filtering out any entries with disallowed URI schemes. */
    fun groupByCategory(items: List<MediaSourceItem>): Map<MediaCategory, List<MediaSourceItem>> =
        items.filter { M3uPlaylistParser.isValidMediaUri(it.uri) }.groupBy { it.category }

    /** Returns direct browseable or playable children for [parentId] without inline `Bitmap` payloads. */
    fun childrenOf(parentId: String, items: List<MediaSourceItem>): List<MediaBrowseNode> = when (parentId) {
        ROOT_ID ->
            MediaCategory.entries.map { category ->
                MediaBrowseNode(
                    mediaId = categoryIdFor(category),
                    title = categoryTitle(category),
                    isBrowsable = true,
                    isPlayable = false,
                    item = null
                )
            }
        else -> {
            val category = categoryForId(parentId)
            if (category == null) {
                emptyList()
            } else {
                groupByCategory(items)[category].orEmpty().map { sourceItem ->
                    MediaBrowseNode(
                        mediaId = itemMediaId(sourceItem.id),
                        title = sourceItem.title,
                        isBrowsable = false,
                        isPlayable = true,
                        item = sourceItem
                    )
                }
            }
        }
    }

    /** Looks up a valid [MediaSourceItem] by raw ID or `item:<id>` mediaId. */
    fun findItem(mediaId: String, items: List<MediaSourceItem>): MediaSourceItem? {
        val rawId = extractItemId(mediaId) ?: mediaId
        return items.firstOrNull { it.id == rawId && M3uPlaylistParser.isValidMediaUri(it.uri) }
    }
}
