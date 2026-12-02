package com.keel.auto.feature.mediaplayer

import java.net.URI
import java.net.URISyntaxException

/** Internal JSON codec and sanitization helpers for [MediaCatalogStore]. */
internal object MediaCatalogCodec {
    private const val FIELD_ID = "id"
    private const val FIELD_TITLE = "title"
    private const val FIELD_URI = "uri"
    private const val FIELD_CATEGORY = "category"
    private const val FIELD_GROUP_TITLE = "groupTitle"
    private const val FIELD_POS = "pos"
    private const val FIELD_URL = "url"
    private const val FIELD_LAST_UPDATED_MS = "lastUpdatedMs"
    private const val FIELD_ITEM_COUNT = "itemCount"

    fun sanitizeCatalog(items: List<MediaSourceItem>): List<MediaSourceItem> = items.mapNotNull { item ->
        val safeId = item.id.trim()
        val safeTitle = item.title.trim()
        val safeUri = item.uri.trim()
        if (safeId.isEmpty() || safeTitle.isEmpty() || !M3uPlaylistParser.isValidMediaUri(safeUri)) {
            null
        } else {
            item.copy(
                id = safeId,
                title = safeTitle,
                uri = safeUri,
                groupTitle = item.groupTitle.trim()
            )
        }
    }

    fun parseCatalogJson(rawJson: String): List<MediaSourceItem> {
        val rows = SimpleJson.parseObjectArray(rawJson) ?: return emptyList()
        return rows.mapNotNull { obj ->
            val id = obj[FIELD_ID].orEmpty().trim()
            val title = obj[FIELD_TITLE].orEmpty().trim()
            val uri = obj[FIELD_URI].orEmpty().trim()
            val categoryName = obj[FIELD_CATEGORY] ?: MediaCategory.IPTV_STREAMS.name
            val groupTitle = obj[FIELD_GROUP_TITLE].orEmpty().trim()
            val category =
                MediaCategory.entries.firstOrNull { it.name == categoryName } ?: MediaCategory.IPTV_STREAMS
            if (id.isNotEmpty() && title.isNotEmpty() && M3uPlaylistParser.isValidMediaUri(uri)) {
                MediaSourceItem(id, title, uri, category, groupTitle)
            } else {
                null
            }
        }
    }

    fun encodeCatalogJson(items: List<MediaSourceItem>): String = SimpleJson.encodeObjectArray(
        items.map { item ->
            linkedMapOf<String, Any?>(
                FIELD_ID to item.id,
                FIELD_TITLE to item.title,
                FIELD_URI to item.uri,
                FIELD_CATEGORY to item.category.name,
                FIELD_GROUP_TITLE to item.groupTitle
            )
        }
    )

    fun parseResumePositionsJson(rawJson: String): LinkedHashMap<String, Long> {
        val result = LinkedHashMap<String, Long>()
        val rows = SimpleJson.parseObjectArray(rawJson) ?: return result
        for (obj in rows) {
            val id = obj[FIELD_ID].orEmpty().trim()
            val pos = obj[FIELD_POS]?.toLongOrNull() ?: 0L
            if (id.isNotEmpty() && pos > 0L) {
                result.remove(id)
                result[id] = pos
            }
        }
        return result
    }

    fun encodeResumePositionsJson(entries: Map<String, Long>): String = SimpleJson.encodeObjectArray(
        entries.map { (id, pos) ->
            linkedMapOf<String, Any?>(
                FIELD_ID to id,
                FIELD_POS to pos
            )
        }
    )

    fun isHttpSubscriptionUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (!M3uPlaylistParser.isValidMediaUri(trimmed)) {
            return false
        }
        val scheme =
            try {
                URI(trimmed).scheme?.lowercase()
            } catch (_: URISyntaxException) {
                null
            }
        return scheme == "http" || scheme == "https"
    }

    fun sanitizeSubscriptions(subscriptions: List<M3uSubscription>): List<M3uSubscription> {
        val byUrl = LinkedHashMap<String, M3uSubscription>()
        for (sub in subscriptions) {
            val safeUrl = sub.url.trim()
            if (isHttpSubscriptionUrl(safeUrl)) {
                byUrl[safeUrl] =
                    M3uSubscription(
                        url = safeUrl,
                        lastUpdatedMs = sub.lastUpdatedMs.coerceAtLeast(0L),
                        itemCount = sub.itemCount.coerceAtLeast(0)
                    )
            }
        }
        return byUrl.values.toList()
    }

    fun parseSubscriptionsJson(rawJson: String): List<M3uSubscription> {
        val rows = SimpleJson.parseObjectArray(rawJson) ?: return emptyList()
        val parsed =
            rows.mapNotNull { obj ->
                val url = obj[FIELD_URL].orEmpty().trim()
                val lastUpdatedMs = obj[FIELD_LAST_UPDATED_MS]?.toLongOrNull() ?: 0L
                val itemCount = obj[FIELD_ITEM_COUNT]?.toIntOrNull() ?: 0
                if (isHttpSubscriptionUrl(url)) {
                    M3uSubscription(url, lastUpdatedMs.coerceAtLeast(0L), itemCount.coerceAtLeast(0))
                } else {
                    null
                }
            }
        return sanitizeSubscriptions(parsed)
    }

    fun encodeSubscriptionsJson(subscriptions: List<M3uSubscription>): String = SimpleJson.encodeObjectArray(
        subscriptions.map { sub ->
            linkedMapOf<String, Any?>(
                FIELD_URL to sub.url,
                FIELD_LAST_UPDATED_MS to sub.lastUpdatedMs,
                FIELD_ITEM_COUNT to sub.itemCount
            )
        }
    )
}
