package com.keel.auto.feature.mediaplayer

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks

/** Extracted immutable audio and subtitle track lists for UI state. */
internal data class ExtractedTracks(val audio: List<MediaTrackOption>, val subtitles: List<MediaTrackOption>)

/** Resolved Media3 track group and index for applying [TrackSelectionOverride]. */
internal data class TrackTarget(val id: String, val group: Tracks.Group, val trackIndex: Int)

/** Internal helpers for Media3 track enumeration and selection parameter overrides. */
internal object MediaTrackSelector {
    fun extractTracks(tracks: Tracks?): ExtractedTracks {
        if (tracks == null) {
            return ExtractedTracks(emptyList(), emptyList())
        }
        val audio = extractTracksOfType(tracks, C.TRACK_TYPE_AUDIO)
        val subtitles = extractTracksOfType(tracks, C.TRACK_TYPE_TEXT)
        return ExtractedTracks(audio = audio, subtitles = subtitles)
    }

    fun findTrackTarget(tracks: Tracks?, trackType: Int, trackId: String): TrackTarget? {
        if (tracks == null || trackId.isBlank()) {
            return null
        }
        val normalizedId = trackId.trim()
        var exactMatch: TrackTarget? = null
        var fallbackMatch: TrackTarget? = null
        tracks.groups.forEachIndexed { groupIndex, group ->
            if (group.type == trackType && exactMatch == null) {
                for (trackIndex in 0 until group.length) {
                    if (group.isTrackSupported(trackIndex)) {
                        val generatedId = buildTrackId(trackType, groupIndex, trackIndex)
                        if (generatedId == normalizedId) {
                            exactMatch = TrackTarget(generatedId, group, trackIndex)
                            break
                        }
                        val formatId = group.getTrackFormat(trackIndex).id
                        if (fallbackMatch == null && formatId == normalizedId) {
                            fallbackMatch = TrackTarget(generatedId, group, trackIndex)
                        }
                    }
                }
            }
        }
        return exactMatch ?: fallbackMatch
    }

    fun applyAudioSelection(player: Player, target: TrackTarget) {
        val baseParams = player.trackSelectionParameters ?: TrackSelectionParameters.DEFAULT
        val updated =
            baseParams
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .addOverride(TrackSelectionOverride(target.group.mediaTrackGroup, target.trackIndex))
                .build()
        player.trackSelectionParameters = updated
    }

    fun applySubtitleSelection(player: Player, target: TrackTarget?) {
        val baseParams = player.trackSelectionParameters ?: TrackSelectionParameters.DEFAULT
        val builder =
            baseParams
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        if (target == null) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            builder
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .addOverride(TrackSelectionOverride(target.group.mediaTrackGroup, target.trackIndex))
        }
        player.trackSelectionParameters = builder.build()
    }

    fun updateSelectedFlags(options: List<MediaTrackOption>, selectedId: String?): List<MediaTrackOption> =
        options.map { option ->
            option.copy(selected = selectedId != null && option.id == selectedId)
        }

    private fun extractTracksOfType(tracks: Tracks, trackType: Int): List<MediaTrackOption> {
        val options = mutableListOf<MediaTrackOption>()
        tracks.groups.forEachIndexed { groupIndex, group ->
            if (group.type == trackType) {
                for (trackIndex in 0 until group.length) {
                    if (!group.isTrackSupported(trackIndex)) {
                        continue
                    }
                    val format = group.getTrackFormat(trackIndex)
                    val language = format.language.orEmpty().trim()
                    val label =
                        format.label?.trim()?.takeIf { it.isNotEmpty() }
                            ?: language.takeIf { it.isNotEmpty() }
                            ?: defaultTrackLabel(trackType, options.size + 1)
                    options +=
                        MediaTrackOption(
                            id = buildTrackId(trackType, groupIndex, trackIndex),
                            label = label,
                            language = language,
                            selected = group.isTrackSelected(trackIndex)
                        )
                }
            }
        }
        return options
    }

    private fun buildTrackId(trackType: Int, groupIndex: Int, trackIndex: Int): String {
        val prefix = if (trackType == C.TRACK_TYPE_AUDIO) "audio" else "text"
        return "$prefix:$groupIndex:$trackIndex"
    }

    private fun defaultTrackLabel(trackType: Int, oneBasedIndex: Int): String = if (trackType == C.TRACK_TYPE_AUDIO) {
        "Audio $oneBasedIndex"
    } else {
        "Subtitle $oneBasedIndex"
    }
}
