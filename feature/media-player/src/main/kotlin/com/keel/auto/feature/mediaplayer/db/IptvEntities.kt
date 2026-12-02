package com.keel.auto.feature.mediaplayer.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.keel.auto.feature.mediaplayer.IptvPlaylist
import com.keel.auto.feature.mediaplayer.MediaCategory
import com.keel.auto.feature.mediaplayer.MediaSourceItem
import com.keel.auto.feature.mediaplayer.PlaylistSourceType
import com.keel.auto.feature.mediaplayer.XtreamAccountInfo

/** Room entity storing managed IPTV playlist definitions and encrypted Xtream credentials. */
@Suppress("LongParameterList")
@Entity(tableName = "iptv_playlists")
internal data class PlaylistEntity(
    @PrimaryKey val id: String,
    val name: String,
    val sourceType: String,
    val sourceUrl: String,
    val xtreamUsername: String,
    val xtreamPasswordEnc: String,
    val enabled: Boolean,
    val autoRefreshIntervalHours: Int,
    val userAgent: String,
    val referer: String,
    val itemCount: Int,
    val lastUpdatedMs: Long,
    val lastError: String?,
    val xtreamStatus: String,
    val xtreamExpiresAtEpochSec: Long?,
    val xtreamActiveCons: Int,
    val xtreamMaxCons: Int,
    val xtreamServerProtocol: String,
    val xtreamPreferredFormat: String
)

/** Room entity storing hidden group names (lowercased) per playlist for indexed SQL filtering. */
@Entity(
    tableName = "playlist_hidden_groups",
    primaryKeys = ["playlistId", "groupTitleLower"],
    indices = [Index("playlistId")]
)
internal data class HiddenGroupEntity(
    val playlistId: String,
    val groupTitleLower: String,
    val groupTitleDisplay: String
)

/** Room entity storing indexed IPTV channels and local media items (zero Bitmap payloads, INV-MP-01). */
@Suppress("LongParameterList")
@Entity(
    tableName = "media_channels",
    indices = [
        Index("playlistId"),
        Index("category"),
        Index("groupTitle"),
        Index("title"),
        Index(value = ["playlistId", "groupTitle"])
    ]
)
internal data class MediaChannelEntity(
    @PrimaryKey val id: String,
    val title: String,
    val uri: String,
    val category: String,
    val groupTitle: String,
    val playlistId: String?,
    val logoUrl: String,
    val userAgent: String,
    val referer: String,
    val tvgId: String,
    val sortOrder: Int,
    val origin: String = "",
    val clearKeyDrm: String = ""
)

/** Room entity storing bounded LRU watch-history resume positions. */
@Entity(
    tableName = "resume_positions",
    indices = [Index("updatedAtMs")]
)
internal data class ResumePositionEntity(@PrimaryKey val itemId: String, val positionMs: Long, val updatedAtMs: Long)

/** Room projection for per-playlist group channel counts. */
internal data class GroupCountTuple(val groupTitle: String, val itemCount: Int)

internal fun PlaylistEntity.toDomain(hiddenGroups: Set<String>, isRefreshing: Boolean = false): IptvPlaylist {
    val type = PlaylistSourceType.entries.firstOrNull { it.name == sourceType } ?: PlaylistSourceType.M3U_URL
    val xtreamInfo =
        if (type == PlaylistSourceType.XTREAM_CODES && (xtreamStatus.isNotBlank() || xtreamExpiresAtEpochSec != null)) {
            XtreamAccountInfo(
                status = xtreamStatus,
                expiresAtEpochSec = xtreamExpiresAtEpochSec,
                activeConnections = xtreamActiveCons,
                maxConnections = xtreamMaxCons,
                serverProtocol = xtreamServerProtocol,
                preferredOutputFormat = xtreamPreferredFormat.ifBlank { "m3u8" }
            )
        } else {
            null
        }
    return IptvPlaylist(
        id = id,
        name = name,
        sourceType = type,
        sourceUrl = sourceUrl,
        xtreamUsername = xtreamUsername,
        hasXtreamPassword = xtreamPasswordEnc.isNotEmpty(),
        enabled = enabled,
        autoRefreshIntervalHours = autoRefreshIntervalHours,
        userAgent = userAgent,
        referer = referer,
        hiddenGroups = hiddenGroups,
        itemCount = itemCount,
        lastUpdatedMs = lastUpdatedMs,
        lastError = lastError,
        isRefreshing = isRefreshing,
        xtreamAccountInfo = xtreamInfo
    )
}

internal fun MediaChannelEntity.toDomain(): MediaSourceItem = MediaSourceItem(
    id = id,
    title = title,
    uri = uri,
    category = MediaCategory.entries.firstOrNull { it.name == category } ?: MediaCategory.IPTV_STREAMS,
    groupTitle = groupTitle,
    playlistId = playlistId,
    logoUrl = logoUrl,
    userAgent = userAgent,
    referer = referer,
    tvgId = tvgId,
    origin = origin,
    clearKeyDrm = clearKeyDrm
)

internal fun MediaSourceItem.toEntity(sortOrder: Int): MediaChannelEntity = MediaChannelEntity(
    id = id,
    title = title,
    uri = uri,
    category = category.name,
    groupTitle = groupTitle,
    playlistId = playlistId,
    logoUrl = logoUrl,
    userAgent = userAgent,
    referer = referer,
    tvgId = tvgId,
    sortOrder = sortOrder,
    origin = origin,
    clearKeyDrm = clearKeyDrm
)
