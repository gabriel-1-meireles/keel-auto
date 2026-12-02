package com.keel.auto.feature.mediaplayer

/** Lists distinct non-blank group names for valid [items], optionally scoped to [category]. */
fun MediaLibraryCatalog.groupNames(
    items: List<MediaSourceItem>,
    category: MediaCategory? = MediaCategory.IPTV_STREAMS
): List<String> = items
    .asSequence()
    .filter { M3uPlaylistParser.isValidMediaUri(it.uri) }
    .filter { category == null || it.category == category }
    .map { it.groupTitle.trim() }
    .filter { it.isNotEmpty() }
    .distinct()
    .toList()

/** Returns valid [items] matching [category]. */
fun MediaLibraryCatalog.itemsByCategory(items: List<MediaSourceItem>, category: MediaCategory): List<MediaSourceItem> =
    items.filter { it.category == category && M3uPlaylistParser.isValidMediaUri(it.uri) }

/** Returns valid [items] matching [groupTitle] (case-insensitive, trimmed), optionally scoped to [category]. */
fun MediaLibraryCatalog.itemsByGroup(
    items: List<MediaSourceItem>,
    groupTitle: String,
    category: MediaCategory? = null
): List<MediaSourceItem> {
    val normalizedGroup = groupTitle.trim()
    return items.filter { item ->
        M3uPlaylistParser.isValidMediaUri(item.uri) &&
            (category == null || item.category == category) &&
            item.groupTitle.trim().equals(normalizedGroup, ignoreCase = true)
    }
}

/** Performs a case-insensitive substring search over valid [items] by title or groupTitle. */
fun MediaLibraryCatalog.searchCatalog(items: List<MediaSourceItem>, query: String): List<MediaSourceItem> {
    val normalized = query.trim()
    val validItems = items.filter { M3uPlaylistParser.isValidMediaUri(it.uri) }
    return if (normalized.isEmpty()) {
        validItems
    } else {
        validItems.filter { item ->
            item.title.contains(normalized, ignoreCase = true) ||
                item.groupTitle.contains(normalized, ignoreCase = true)
        }
    }
}
