package com.keel.auto.feature.mediaplayer

import android.content.Context
import com.keel.auto.feature.mediaplayer.db.IptvDao
import com.keel.auto.feature.mediaplayer.db.IptvDatabase
import com.keel.auto.feature.mediaplayer.db.PlaylistEntity
import com.keel.auto.feature.mediaplayer.db.ResumePositionEntity
import com.keel.auto.feature.mediaplayer.db.toDomain
import com.keel.auto.feature.mediaplayer.db.toEntity

/** Internal persistence contract backed by Room SQLite on Android and an in-memory engine in pure-JVM tests. */
@Suppress("TooManyFunctions")
internal interface MediaCatalogRepository {
    fun migrateLegacyIfNeeded(legacyStore: MediaCatalogStore)

    fun getPlaylists(): List<IptvPlaylist>

    fun getPlaylistById(playlistId: String): IptvPlaylist?

    fun getDecryptedXtreamPassword(playlistId: String): String

    fun upsertPlaylist(playlist: IptvPlaylist, encryptedXtreamPassword: String? = null)

    fun setPlaylistEnabled(playlistId: String, enabled: Boolean): Boolean

    fun setPlaylistHiddenGroups(playlistId: String, hiddenGroups: Set<String>): Boolean

    fun deletePlaylist(playlistId: String): Boolean

    fun replacePlaylistChannels(playlistId: String, items: List<MediaSourceItem>): Int

    fun getGroupCountsForPlaylist(playlistId: String): List<PlaylistGroupCount>

    fun getVisibleGroupNames(playlistId: String? = null): List<String>

    fun countVisibleChannels(): Int

    fun queryVisibleChannels(filter: CatalogQueryFilter): List<MediaSourceItem>

    fun getChannelById(itemId: String): MediaSourceItem?

    fun getChannelByUri(uri: String): MediaSourceItem?

    fun upsertStandaloneItems(items: List<MediaSourceItem>): Int

    fun replaceStandaloneCatalog(items: List<MediaSourceItem>)

    fun updateChannelCategory(itemId: String, category: MediaCategory): Boolean

    fun removeChannel(itemId: String): Boolean

    fun clearAllChannels()

    fun saveResumePosition(itemId: String, positionMs: Long)

    fun getResumePosition(itemId: String): Long

    fun clearResumePosition(itemId: String)

    fun clearResumePositions()

    companion object {
        fun create(context: Context): MediaCatalogRepository {
            val db = IptvDatabase.getOrNull(context)
            return if (db != null) {
                RoomMediaCatalogRepository(context, db.iptvDao())
            } else {
                InMemoryMediaCatalogRepository()
            }
        }
    }
}

@Suppress("TooManyFunctions")
internal class RoomMediaCatalogRepository(context: Context, private val dao: IptvDao) : MediaCatalogRepository {
    private val appContext = context.applicationContext ?: context
    private val lock = Any()

    override fun migrateLegacyIfNeeded(legacyStore: MediaCatalogStore) {
        synchronized(lock) {
            val prefs =
                try {
                    appContext.getSharedPreferences(MIGRATION_PREFS, Context.MODE_PRIVATE)
                } catch (_: RuntimeException) {
                    null
                }
            if (prefs?.getBoolean(KEY_MIGRATED_V1, false) == true) {
                return
            }
            val legacyItems = legacyStore.getCatalog()
            val legacySubs = legacyStore.getM3uSubscriptions()
            if (dao.countAllChannels() == 0 && dao.getAllPlaylists().isEmpty()) {
                legacySubs.forEach { sub ->
                    val id = M3uPlaylistParser.stableIdFor("playlist:${sub.url}")
                    val hostName = M3uPlaylistParser.fallbackTitleFromUri(sub.url)
                    dao.upsertPlaylist(
                        IptvPlaylist(
                            id = id,
                            name = hostName.ifBlank { "IPTV M3U" },
                            sourceType = PlaylistSourceType.M3U_URL,
                            sourceUrl = sub.url,
                            itemCount = sub.itemCount,
                            lastUpdatedMs = sub.lastUpdatedMs
                        ).toEntity("")
                    )
                }
                if (legacyItems.isNotEmpty()) {
                    val sanitized = sanitizeValidItems(legacyItems)
                    sanitized.mapIndexed { idx, item -> item.toEntity(idx) }
                        .chunked(BATCH_SIZE)
                        .forEach(dao::insertChannels)
                }
            }
            prefs?.edit()?.putBoolean(KEY_MIGRATED_V1, true)?.apply()
        }
    }

    override fun getPlaylists(): List<IptvPlaylist> {
        val hiddenByPlaylist =
            dao.getAllHiddenGroups().groupBy({ it.playlistId }, { it.groupTitleDisplay })
        return dao.getAllPlaylists().map { entity ->
            entity.toDomain(hiddenGroups = hiddenByPlaylist[entity.id].orEmpty().toSet())
        }
    }

    override fun getPlaylistById(playlistId: String): IptvPlaylist? {
        val entity = dao.getPlaylistById(playlistId) ?: return null
        val hidden = dao.getHiddenGroupsForPlaylist(playlistId).mapTo(linkedSetOf()) { it.groupTitleDisplay }
        return entity.toDomain(hiddenGroups = hidden)
    }

    override fun getDecryptedXtreamPassword(playlistId: String): String {
        val enc = dao.getPlaylistById(playlistId)?.xtreamPasswordEnc.orEmpty()
        return IptvSecretCipher.decrypt(enc)
    }

    override fun upsertPlaylist(playlist: IptvPlaylist, encryptedXtreamPassword: String?) {
        val existingEnc = dao.getPlaylistById(playlist.id)?.xtreamPasswordEnc.orEmpty()
        val finalEnc = encryptedXtreamPassword ?: existingEnc
        dao.upsertPlaylist(playlist.toEntity(finalEnc))
        dao.replaceHiddenGroups(playlist.id, playlist.hiddenGroups)
    }

    override fun setPlaylistEnabled(playlistId: String, enabled: Boolean): Boolean {
        val existing = dao.getPlaylistById(playlistId) ?: return false
        dao.upsertPlaylist(existing.copy(enabled = enabled))
        return true
    }

    override fun setPlaylistHiddenGroups(playlistId: String, hiddenGroups: Set<String>): Boolean {
        if (dao.getPlaylistById(playlistId) == null) return false
        dao.replaceHiddenGroups(playlistId, hiddenGroups)
        return true
    }

    override fun deletePlaylist(playlistId: String): Boolean {
        if (dao.getPlaylistById(playlistId) == null) return false
        dao.deletePlaylistWithChannels(playlistId)
        return true
    }

    override fun replacePlaylistChannels(playlistId: String, items: List<MediaSourceItem>): Int {
        val sanitized = sanitizeValidItems(items)
        return dao.replacePlaylistChannels(
            playlistId = playlistId,
            incoming = sanitized.mapIndexed { idx, item -> item.toEntity(idx) }
        )
    }

    override fun getGroupCountsForPlaylist(playlistId: String): List<PlaylistGroupCount> {
        val hiddenLower = dao.getHiddenGroupsForPlaylist(playlistId).mapTo(HashSet()) { it.groupTitleLower }
        return dao.getGroupCountsForPlaylist(playlistId).map { tuple ->
            PlaylistGroupCount(
                groupTitle = tuple.groupTitle,
                itemCount = tuple.itemCount,
                hidden = tuple.groupTitle.trim().lowercase() in hiddenLower
            )
        }
    }

    override fun getVisibleGroupNames(playlistId: String?): List<String> = dao.getVisibleGroupNames(playlistId)

    override fun countVisibleChannels(): Int = dao.countVisibleChannels()

    override fun queryVisibleChannels(filter: CatalogQueryFilter): List<MediaSourceItem> = dao.queryVisibleChannels(
        query = filter.searchQuery.trim(),
        category = filter.category?.name,
        playlistId = filter.playlistId?.takeIf { it.isNotBlank() },
        groupTitle = filter.groupTitle?.trim()?.takeIf { it.isNotEmpty() },
        limit = filter.limit.coerceIn(1, MAX_QUERY_LIMIT),
        offset = filter.offset.coerceAtLeast(0)
    ).map { it.toDomain() }

    override fun getChannelById(itemId: String): MediaSourceItem? = dao.getChannelById(itemId)?.toDomain()

    override fun getChannelByUri(uri: String): MediaSourceItem? = dao.getChannelByUri(uri)?.toDomain()

    override fun upsertStandaloneItems(items: List<MediaSourceItem>): Int {
        val sanitized = sanitizeValidItems(items)
        val baseOrder = dao.countAllChannels()
        val toInsert =
            sanitized.mapIndexedNotNull { idx, item ->
                if (dao.getChannelByUri(item.uri) != null) null else item.toEntity(baseOrder + idx)
            }
        if (toInsert.isNotEmpty()) {
            toInsert.chunked(BATCH_SIZE).forEach(dao::insertChannels)
        }
        return toInsert.size
    }

    override fun replaceStandaloneCatalog(items: List<MediaSourceItem>) {
        dao.deleteAllChannels()
        val sanitized = sanitizeValidItems(items)
        sanitized.mapIndexed { idx, item -> item.toEntity(idx) }
            .chunked(BATCH_SIZE)
            .forEach(dao::insertChannels)
    }

    override fun updateChannelCategory(itemId: String, category: MediaCategory): Boolean =
        dao.updateChannelCategory(itemId, category.name) > 0

    override fun removeChannel(itemId: String): Boolean {
        val removed = dao.deleteChannelById(itemId) > 0
        if (removed) {
            dao.deleteResumePosition(itemId)
        }
        return removed
    }

    override fun clearAllChannels() {
        dao.deleteAllChannels()
    }

    override fun saveResumePosition(itemId: String, positionMs: Long) {
        val trimmed = itemId.trim()
        if (trimmed.isEmpty()) return
        if (positionMs <= 0L) {
            dao.deleteResumePosition(trimmed)
        } else {
            dao.upsertResumePosition(ResumePositionEntity(trimmed, positionMs, System.currentTimeMillis()))
            dao.trimResumePositions(MediaCatalogStore.MAX_RESUME_ENTRIES)
        }
    }

    override fun getResumePosition(itemId: String): Long =
        itemId.trim().takeIf(String::isNotEmpty)?.let(dao::getResumePosition) ?: 0L

    override fun clearResumePosition(itemId: String) {
        itemId.trim().takeIf(String::isNotEmpty)?.let(dao::deleteResumePosition)
    }

    override fun clearResumePositions() {
        dao.clearResumePositions()
    }

    private companion object {
        const val MIGRATION_PREFS = "keel_iptv_room_migration"
        const val KEY_MIGRATED_V1 = "migrated_from_prefs_v1"
        const val BATCH_SIZE = 500
        const val MAX_QUERY_LIMIT = 5_000
    }
}

@Suppress("TooManyFunctions")
internal class InMemoryMediaCatalogRepository : MediaCatalogRepository {
    private val lock = Any()
    private val playlists = LinkedHashMap<String, PlaylistRecord>()
    private val channels = LinkedHashMap<String, MediaSourceItem>()
    private val resumePositions = LinkedHashMap<String, Long>()
    private var migrated = false

    private data class PlaylistRecord(val playlist: IptvPlaylist, val encryptedPassword: String)

    override fun migrateLegacyIfNeeded(legacyStore: MediaCatalogStore) {
        synchronized(lock) {
            if (migrated) return
            migrated = true
            if (channels.isEmpty() && playlists.isEmpty()) {
                legacyStore.getM3uSubscriptions().forEach { sub ->
                    val id = M3uPlaylistParser.stableIdFor("playlist:${sub.url}")
                    val pl =
                        IptvPlaylist(
                            id = id,
                            name = M3uPlaylistParser.fallbackTitleFromUri(sub.url).ifBlank { "IPTV M3U" },
                            sourceType = PlaylistSourceType.M3U_URL,
                            sourceUrl = sub.url,
                            itemCount = sub.itemCount,
                            lastUpdatedMs = sub.lastUpdatedMs
                        )
                    playlists[id] = PlaylistRecord(pl, "")
                }
                sanitizeValidItems(legacyStore.getCatalog()).forEach { item ->
                    channels[item.id] = item
                }
            }
        }
    }

    override fun getPlaylists(): List<IptvPlaylist> = synchronized(lock) {
        playlists.values.map { it.playlist }.sortedBy { it.name.lowercase() }
    }

    override fun getPlaylistById(playlistId: String): IptvPlaylist? = synchronized(lock) {
        playlists[playlistId]?.playlist
    }

    override fun getDecryptedXtreamPassword(playlistId: String): String = synchronized(lock) {
        playlists[playlistId]?.encryptedPassword?.let(IptvSecretCipher::decrypt).orEmpty()
    }

    override fun upsertPlaylist(playlist: IptvPlaylist, encryptedXtreamPassword: String?) {
        synchronized(lock) {
            val prevEnc = playlists[playlist.id]?.encryptedPassword.orEmpty()
            val finalEnc = encryptedXtreamPassword ?: prevEnc
            val normalized = playlist.copy(hasXtreamPassword = finalEnc.isNotEmpty())
            playlists[playlist.id] = PlaylistRecord(normalized, finalEnc)
        }
    }

    override fun setPlaylistEnabled(playlistId: String, enabled: Boolean): Boolean = synchronized(lock) {
        val current = playlists[playlistId] ?: return false
        playlists[playlistId] = current.copy(playlist = current.playlist.copy(enabled = enabled))
        true
    }

    override fun setPlaylistHiddenGroups(playlistId: String, hiddenGroups: Set<String>): Boolean = synchronized(lock) {
        val current = playlists[playlistId] ?: return false
        val clean = hiddenGroups.map(String::trim).filter(String::isNotEmpty).toSet()
        playlists[playlistId] = current.copy(playlist = current.playlist.copy(hiddenGroups = clean))
        true
    }

    override fun deletePlaylist(playlistId: String): Boolean = synchronized(lock) {
        val removed = playlists.remove(playlistId) != null
        if (removed) {
            channels.entries.removeAll { it.value.playlistId == playlistId }
        }
        removed
    }

    override fun replacePlaylistChannels(playlistId: String, items: List<MediaSourceItem>): Int = synchronized(lock) {
        val sanitized = sanitizeValidItems(items)
        val incomingUris = sanitized.mapTo(HashSet()) { it.uri }
        val favoriteUris =
            channels.values
                .filter {
                    it.category == MediaCategory.FAVORITES &&
                        (it.playlistId == playlistId || (it.playlistId == null && it.uri in incomingUris))
                }
                .mapTo(HashSet()) { it.uri }
        channels.entries.removeAll {
            it.value.playlistId == playlistId || (it.value.playlistId == null && it.value.uri in incomingUris)
        }
        sanitized.forEach { item ->
            val category = if (item.uri in favoriteUris) MediaCategory.FAVORITES else item.category
            val normalized = item.copy(playlistId = playlistId, category = category)
            channels[normalized.id] = normalized
        }
        sanitized.size
    }

    override fun getGroupCountsForPlaylist(playlistId: String): List<PlaylistGroupCount> = synchronized(lock) {
        val hiddenLower = playlists[playlistId]?.playlist?.hiddenGroups?.mapTo(HashSet()) { it.lowercase() }.orEmpty()
        channels.values
            .filter { it.playlistId == playlistId && it.groupTitle.isNotBlank() }
            .groupBy { it.groupTitle.trim().lowercase() }
            .values
            .map { groupItems ->
                val title = groupItems.first().groupTitle.trim()
                PlaylistGroupCount(title, groupItems.size, title.lowercase() in hiddenLower)
            }
            .sortedBy { it.groupTitle.lowercase() }
    }

    override fun getVisibleGroupNames(playlistId: String?): List<String> = synchronized(lock) {
        visibleItemsLocked()
            .asSequence()
            .filter { playlistId == null || it.playlistId == playlistId }
            .map { it.groupTitle.trim() }
            .filter(String::isNotEmpty)
            .distinctBy(String::lowercase)
            .sortedBy(String::lowercase)
            .toList()
    }

    override fun countVisibleChannels(): Int = synchronized(lock) { visibleItemsLocked().size }

    override fun queryVisibleChannels(filter: CatalogQueryFilter): List<MediaSourceItem> = synchronized(lock) {
        val q = filter.searchQuery.trim()
        val group = filter.groupTitle?.trim()?.takeIf(String::isNotEmpty)
        val playlistId = filter.playlistId?.takeIf(String::isNotBlank)
        visibleItemsLocked()
            .asSequence()
            .filter { filter.category == null || it.category == filter.category }
            .filter { playlistId == null || it.playlistId == playlistId }
            .filter { group == null || it.groupTitle.trim().equals(group, ignoreCase = true) }
            .filter {
                q.isEmpty() ||
                    it.title.contains(q, ignoreCase = true) ||
                    it.groupTitle.contains(q, ignoreCase = true)
            }
            .drop(filter.offset.coerceAtLeast(0))
            .take(filter.limit.coerceAtLeast(1))
            .toList()
    }

    override fun getChannelById(itemId: String): MediaSourceItem? = synchronized(lock) { channels[itemId] }

    override fun getChannelByUri(uri: String): MediaSourceItem? = synchronized(lock) {
        channels.values.firstOrNull { it.uri == uri }
    }

    override fun upsertStandaloneItems(items: List<MediaSourceItem>): Int = synchronized(lock) {
        val existingUris = channels.values.mapTo(HashSet()) { it.uri }
        var added = 0
        sanitizeValidItems(items).forEach { item ->
            if (existingUris.add(item.uri)) {
                channels[item.id] = item
                added++
            }
        }
        added
    }

    override fun replaceStandaloneCatalog(items: List<MediaSourceItem>) {
        synchronized(lock) {
            channels.clear()
            sanitizeValidItems(items).forEach { item -> channels[item.id] = item }
        }
    }

    override fun updateChannelCategory(itemId: String, category: MediaCategory): Boolean = synchronized(lock) {
        val existing = channels[itemId] ?: return false
        channels[itemId] = existing.copy(category = category)
        true
    }

    override fun removeChannel(itemId: String): Boolean = synchronized(lock) {
        val removed = channels.remove(itemId) != null
        if (removed) resumePositions.remove(itemId)
        removed
    }

    override fun clearAllChannels() {
        synchronized(lock) { channels.clear() }
    }

    override fun saveResumePosition(itemId: String, positionMs: Long) {
        val trimmed = itemId.trim()
        if (trimmed.isEmpty()) return
        synchronized(lock) {
            resumePositions.remove(trimmed)
            if (positionMs > 0L) {
                resumePositions[trimmed] = positionMs
                while (resumePositions.size > MediaCatalogStore.MAX_RESUME_ENTRIES) {
                    val eldest = resumePositions.entries.iterator().next().key
                    resumePositions.remove(eldest)
                }
            }
        }
    }

    override fun getResumePosition(itemId: String): Long = synchronized(lock) {
        resumePositions[itemId.trim()] ?: 0L
    }

    override fun clearResumePosition(itemId: String) {
        synchronized(lock) { resumePositions.remove(itemId.trim()) }
    }

    override fun clearResumePositions() {
        synchronized(lock) { resumePositions.clear() }
    }

    private fun visibleItemsLocked(): List<MediaSourceItem> = channels.values.filter { item ->
        val plId = item.playlistId ?: return@filter true
        val pl = playlists[plId]?.playlist ?: return@filter true
        if (!pl.enabled) return@filter false
        val groupLower = item.groupTitle.trim().lowercase()
        groupLower.isEmpty() || pl.hiddenGroups.none { it.equals(groupLower, ignoreCase = true) }
    }
}

private fun IptvPlaylist.toEntity(encryptedPassword: String): PlaylistEntity = PlaylistEntity(
    id = id,
    name = name.trim(),
    sourceType = sourceType.name,
    sourceUrl = sourceUrl.trim(),
    xtreamUsername = xtreamUsername.trim(),
    xtreamPasswordEnc = encryptedPassword,
    enabled = enabled,
    autoRefreshIntervalHours = autoRefreshIntervalHours.coerceAtLeast(0),
    userAgent = userAgent.trim(),
    referer = referer.trim(),
    itemCount = itemCount.coerceAtLeast(0),
    lastUpdatedMs = lastUpdatedMs.coerceAtLeast(0L),
    lastError = lastError,
    xtreamStatus = xtreamAccountInfo?.status.orEmpty(),
    xtreamExpiresAtEpochSec = xtreamAccountInfo?.expiresAtEpochSec,
    xtreamActiveCons = xtreamAccountInfo?.activeConnections ?: 0,
    xtreamMaxCons = xtreamAccountInfo?.maxConnections ?: 0,
    xtreamServerProtocol = xtreamAccountInfo?.serverProtocol.orEmpty(),
    xtreamPreferredFormat = xtreamAccountInfo?.preferredOutputFormat ?: "m3u8"
)

private fun sanitizeValidItems(items: List<MediaSourceItem>): List<MediaSourceItem> = items.mapNotNull { item ->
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
            groupTitle = item.groupTitle.trim(),
            logoUrl = M3uPlaylistParser.sanitizeHttpUrl(item.logoUrl),
            userAgent = item.userAgent.trim(),
            referer = item.referer.trim(),
            tvgId = item.tvgId.trim(),
            origin = item.origin.trim(),
            clearKeyDrm = item.clearKeyDrm.trim()
        )
    }
}
