package com.keel.auto.feature.mediaplayer.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.keel.auto.feature.mediaplayer.MediaCategory

/** Room DAO for indexed IPTV playlists, hidden group rules, channels, and resume history. */
@Suppress("TooManyFunctions", "LongParameterList")
@Dao
internal interface IptvDao {
    @Query("SELECT * FROM iptv_playlists ORDER BY name COLLATE NOCASE ASC")
    fun getAllPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM iptv_playlists WHERE id = :playlistId LIMIT 1")
    fun getPlaylistById(playlistId: String): PlaylistEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertPlaylist(playlist: PlaylistEntity)

    @Query("DELETE FROM iptv_playlists WHERE id = :playlistId")
    fun deletePlaylistById(playlistId: String)

    @Query("SELECT * FROM playlist_hidden_groups WHERE playlistId = :playlistId")
    fun getHiddenGroupsForPlaylist(playlistId: String): List<HiddenGroupEntity>

    @Query("SELECT * FROM playlist_hidden_groups")
    fun getAllHiddenGroups(): List<HiddenGroupEntity>

    @Query("DELETE FROM playlist_hidden_groups WHERE playlistId = :playlistId")
    fun deleteHiddenGroupsForPlaylist(playlistId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertHiddenGroups(entries: List<HiddenGroupEntity>)

    @Transaction
    fun replaceHiddenGroups(playlistId: String, groups: Set<String>) {
        deleteHiddenGroupsForPlaylist(playlistId)
        val entities =
            groups
                .map(String::trim)
                .filter(String::isNotEmpty)
                .distinctBy(String::lowercase)
                .map { group ->
                    HiddenGroupEntity(
                        playlistId = playlistId,
                        groupTitleLower = group.lowercase(),
                        groupTitleDisplay = group
                    )
                }
        if (entities.isNotEmpty()) {
            insertHiddenGroups(entities)
        }
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertChannels(channels: List<MediaChannelEntity>)

    @Query("SELECT * FROM media_channels WHERE id = :itemId LIMIT 1")
    fun getChannelById(itemId: String): MediaChannelEntity?

    @Query("SELECT * FROM media_channels WHERE uri = :uri LIMIT 1")
    fun getChannelByUri(uri: String): MediaChannelEntity?

    @Query("SELECT uri FROM media_channels WHERE playlistId = :playlistId AND category = :favoriteCategory")
    fun getFavoriteUrisForPlaylist(
        playlistId: String,
        favoriteCategory: String = MediaCategory.FAVORITES.name
    ): List<String>

    @Query("DELETE FROM media_channels WHERE playlistId = :playlistId")
    fun deleteChannelsForPlaylist(playlistId: String)

    @Query("DELETE FROM media_channels WHERE id = :itemId")
    fun deleteChannelById(itemId: String): Int

    @Query("DELETE FROM media_channels")
    fun deleteAllChannels()

    @Query("UPDATE media_channels SET category = :category WHERE id = :itemId")
    fun updateChannelCategory(itemId: String, category: String): Int

    @Query("SELECT COUNT(*) FROM media_channels")
    fun countAllChannels(): Int

    @Query(
        """
        SELECT COUNT(*) FROM media_channels c
        WHERE (
            c.playlistId IS NULL
            OR (
                EXISTS (SELECT 1 FROM iptv_playlists p WHERE p.id = c.playlistId AND p.enabled = 1)
                AND NOT EXISTS (
                    SELECT 1 FROM playlist_hidden_groups hg
                    WHERE hg.playlistId = c.playlistId AND hg.groupTitleLower = LOWER(TRIM(c.groupTitle))
                )
            )
        )
        """
    )
    fun countVisibleChannels(): Int

    @Query(
        """
        SELECT c.* FROM media_channels c
        WHERE (
            c.playlistId IS NULL
            OR (
                EXISTS (SELECT 1 FROM iptv_playlists p WHERE p.id = c.playlistId AND p.enabled = 1)
                AND NOT EXISTS (
                    SELECT 1 FROM playlist_hidden_groups hg
                    WHERE hg.playlistId = c.playlistId AND hg.groupTitleLower = LOWER(TRIM(c.groupTitle))
                )
            )
        )
        AND (:category IS NULL OR c.category = :category)
        AND (:playlistId IS NULL OR c.playlistId = :playlistId)
        AND (:groupTitle IS NULL OR LOWER(TRIM(c.groupTitle)) = LOWER(TRIM(:groupTitle)))
        AND (
            :query = ''
            OR LOWER(c.title) LIKE '%' || LOWER(:query) || '%'
            OR LOWER(c.groupTitle) LIKE '%' || LOWER(:query) || '%'
        )
        ORDER BY
            CASE WHEN c.category = 'FAVORITES' THEN 0 ELSE 1 END,
            c.sortOrder ASC,
            c.title COLLATE NOCASE ASC
        LIMIT :limit OFFSET :offset
        """
    )
    fun queryVisibleChannels(
        query: String,
        category: String?,
        playlistId: String?,
        groupTitle: String?,
        limit: Int,
        offset: Int
    ): List<MediaChannelEntity>

    @Query(
        """
        SELECT DISTINCT TRIM(c.groupTitle) FROM media_channels c
        WHERE TRIM(c.groupTitle) != ''
        AND (
            c.playlistId IS NULL
            OR (
                EXISTS (SELECT 1 FROM iptv_playlists p WHERE p.id = c.playlistId AND p.enabled = 1)
                AND NOT EXISTS (
                    SELECT 1 FROM playlist_hidden_groups hg
                    WHERE hg.playlistId = c.playlistId AND hg.groupTitleLower = LOWER(TRIM(c.groupTitle))
                )
            )
        )
        AND (:playlistId IS NULL OR c.playlistId = :playlistId)
        ORDER BY TRIM(c.groupTitle) COLLATE NOCASE ASC
        """
    )
    fun getVisibleGroupNames(playlistId: String? = null): List<String>

    @Query(
        """
        SELECT TRIM(groupTitle) AS groupTitle, COUNT(*) AS itemCount
        FROM media_channels
        WHERE playlistId = :playlistId AND TRIM(groupTitle) != ''
        GROUP BY LOWER(TRIM(groupTitle))
        ORDER BY TRIM(groupTitle) COLLATE NOCASE ASC
        """
    )
    fun getGroupCountsForPlaylist(playlistId: String): List<GroupCountTuple>

    @Query("SELECT uri FROM media_channels WHERE playlistId IS NULL AND category = :favoriteCategory")
    fun getStandaloneFavoriteUris(favoriteCategory: String = MediaCategory.FAVORITES.name): List<String>

    @Query("DELETE FROM media_channels WHERE playlistId IS NULL AND uri IN (:uris)")
    fun deleteStandaloneChannelsByUris(uris: List<String>)

    @Transaction
    fun replacePlaylistChannels(playlistId: String, incoming: List<MediaChannelEntity>): Int {
        val favoriteUris = getFavoriteUrisForPlaylist(playlistId).toHashSet()
        favoriteUris += getStandaloneFavoriteUris()
        deleteChannelsForPlaylist(playlistId)
        val incomingUris = incoming.map { it.uri }.distinct()
        incomingUris.chunked(BATCH_INSERT_SIZE).forEach(::deleteStandaloneChannelsByUris)
        val merged =
            incoming.mapIndexed { index, entity ->
                val preservedCategory =
                    if (entity.uri in favoriteUris) MediaCategory.FAVORITES.name else entity.category
                entity.copy(
                    playlistId = playlistId,
                    category = preservedCategory,
                    sortOrder = index
                )
            }
        merged.chunked(BATCH_INSERT_SIZE).forEach(::insertChannels)
        return merged.size
    }

    @Transaction
    fun deletePlaylistWithChannels(playlistId: String) {
        deleteChannelsForPlaylist(playlistId)
        deleteHiddenGroupsForPlaylist(playlistId)
        deletePlaylistById(playlistId)
    }

    @Query("SELECT positionMs FROM resume_positions WHERE itemId = :itemId LIMIT 1")
    fun getResumePosition(itemId: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertResumePosition(entry: ResumePositionEntity)

    @Query("DELETE FROM resume_positions WHERE itemId = :itemId")
    fun deleteResumePosition(itemId: String)

    @Query("DELETE FROM resume_positions")
    fun clearResumePositions()

    @Query(
        """
        DELETE FROM resume_positions
        WHERE itemId NOT IN (
            SELECT itemId FROM resume_positions ORDER BY updatedAtMs DESC LIMIT :maxEntries
        )
        """
    )
    fun trimResumePositions(maxEntries: Int)

    companion object {
        private const val BATCH_INSERT_SIZE = 500
    }
}
