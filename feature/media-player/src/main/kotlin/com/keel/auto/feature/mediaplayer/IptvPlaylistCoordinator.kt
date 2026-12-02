package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.net.Uri
import java.io.IOException
import java.util.UUID

/**
 * Coordinates managed IPTV playlist creation, editing, smart per-playlist sync (M3U URL, Xtream Codes,
 * local SAF file, raw M3U text), group visibility toggles, and scheduled auto-refresh checks.
 */
@Suppress("TooManyFunctions")
internal class IptvPlaylistCoordinator(
    private val appContext: Context,
    private val repository: MediaCatalogRepository,
    private val httpFetcher: (url: String, headers: StreamHttpHeaders) -> String,
    private val useStreamingM3uFetch: Boolean,
    private val isReleased: () -> Boolean,
    private val onStateChanged: (refreshingIds: Set<String>) -> Unit
) {
    private val xtreamClient = XtreamCodesClient(httpFetcher = httpFetcher)
    private val refreshingLock = Any()
    private val refreshingPlaylistIds = LinkedHashSet<String>()

    fun snapshotRefreshingIds(): Set<String> = synchronized(refreshingLock) { refreshingPlaylistIds.toSet() }

    fun createAndSyncPlaylist(request: PlaylistCreateRequest): PlaylistOperationResult {
        val validationError = if (isReleased()) null else validateCreateRequest(request)
        return when {
            isReleased() -> PlaylistOperationResult()
            validationError != null -> PlaylistOperationResult(errorMessage = validationError)
            else -> persistAndSyncCreatedPlaylist(request)
        }
    }

    fun importLocalFilePlaylist(
        name: String,
        uri: Uri,
        userAgent: String = "",
        referer: String = ""
    ): PlaylistOperationResult {
        if (isReleased()) return PlaylistOperationResult()
        val rawUri = uri.toString().trim()
        val fallbackName = M3uPlaylistParser.fallbackTitleFromUri(rawUri).ifBlank { "M3U Local" }
        val resolvedName = name.trim().ifEmpty { fallbackName }
        val playlistId = newPlaylistId()
        val headers = StreamHttpHeaders(userAgent = userAgent.trim(), referer = referer.trim())
        return runLocalFileImport(playlistId, resolvedName, rawUri, uri, headers)
    }

    fun updatePlaylist(request: PlaylistUpdateRequest): PlaylistOperationResult {
        val existing = if (isReleased()) null else repository.getPlaylistById(request.playlistId)
        return when {
            isReleased() -> PlaylistOperationResult()
            existing == null -> PlaylistOperationResult(errorMessage = "Lista IPTV não encontrada")
            else -> applyPlaylistUpdate(existing, request)
        }
    }

    fun syncExistingPlaylist(playlistId: String): PlaylistOperationResult {
        val playlist = if (isReleased()) null else repository.getPlaylistById(playlistId)
        return when {
            isReleased() -> PlaylistOperationResult()
            playlist == null -> PlaylistOperationResult(errorMessage = "Lista IPTV não encontrada")
            playlist.sourceType == PlaylistSourceType.RAW_TEXT ->
                PlaylistOperationResult(playlistId = playlistId, itemCount = playlist.itemCount)
            else -> runRemoteOrLocalSync(playlist)
        }
    }

    fun refreshRemotePlaylists(onlyDue: Boolean): PlaylistOperationResult {
        if (isReleased()) return PlaylistOperationResult()
        val now = System.currentTimeMillis()
        val candidates =
            repository.getPlaylists().filter { pl ->
                pl.enabled &&
                    isRemoteType(pl.sourceType) &&
                    (!onlyDue || isDueForAutoRefresh(pl, now))
            }
        var totalItems = 0
        var totalAdded = 0
        var firstError: String? = null
        candidates.forEach { pl ->
            val result = syncExistingPlaylist(pl.id)
            totalItems += result.itemCount
            totalAdded += result.addedCount
            if (firstError == null && result.errorMessage != null) {
                firstError = result.errorMessage
            }
        }
        return PlaylistOperationResult(itemCount = totalItems, addedCount = totalAdded, errorMessage = firstError)
    }

    fun setPlaylistEnabled(playlistId: String, enabled: Boolean): Boolean {
        val ok = repository.setPlaylistEnabled(playlistId, enabled)
        if (ok) notifyChanged()
        return ok
    }

    fun setPlaylistHiddenGroups(playlistId: String, hiddenGroups: Set<String>): Boolean {
        val ok = repository.setPlaylistHiddenGroups(playlistId, hiddenGroups)
        if (ok) notifyChanged()
        return ok
    }

    fun deletePlaylist(playlistId: String): Boolean {
        val ok = repository.deletePlaylist(playlistId)
        if (ok) notifyChanged()
        return ok
    }

    fun getGroupCounts(playlistId: String): List<PlaylistGroupCount> = repository.getGroupCountsForPlaylist(playlistId)

    private fun persistAndSyncCreatedPlaylist(request: PlaylistCreateRequest): PlaylistOperationResult {
        val playlistId = newPlaylistId()
        val resolvedName = resolvePlaylistName(request.name, request.sourceType, request.sourceUrl)
        val normalizedUrl = normalizeSourceUrl(request.sourceType, request.sourceUrl)
        val encPass =
            if (request.sourceType == PlaylistSourceType.XTREAM_CODES) {
                IptvSecretCipher.encrypt(request.xtreamPassword.trim())
            } else {
                ""
            }
        val initial =
            IptvPlaylist(
                id = playlistId,
                name = resolvedName,
                sourceType = request.sourceType,
                sourceUrl = normalizedUrl,
                xtreamUsername = request.xtreamUsername.trim(),
                hasXtreamPassword = encPass.isNotEmpty(),
                enabled = true,
                autoRefreshIntervalHours = request.autoRefreshIntervalHours.coerceAtLeast(0),
                userAgent = request.userAgent.trim(),
                referer = request.referer.trim()
            )
        repository.upsertPlaylist(initial, encryptedXtreamPassword = encPass)
        return if (request.sourceType == PlaylistSourceType.RAW_TEXT) {
            syncRawTextPlaylist(initial, request.rawContent)
        } else {
            syncExistingPlaylist(playlistId)
        }
    }

    private fun runLocalFileImport(
        playlistId: String,
        resolvedName: String,
        rawUri: String,
        uri: Uri,
        headers: StreamHttpHeaders
    ): PlaylistOperationResult = try {
        val parsed = readStreamItemsFromContentUri(uri, playlistId, headers)
        val emptyError = if (parsed.isEmpty()) "Nenhum canal válido encontrado no ficheiro" else null
        val playlist =
            IptvPlaylist(
                id = playlistId,
                name = resolvedName,
                sourceType = PlaylistSourceType.LOCAL_FILE,
                sourceUrl = rawUri,
                enabled = true,
                userAgent = headers.userAgent,
                referer = headers.referer,
                itemCount = parsed.size,
                lastUpdatedMs = System.currentTimeMillis(),
                lastError = emptyError
            )
        repository.upsertPlaylist(playlist)
        val stored = repository.replacePlaylistChannels(playlistId, parsed)
        notifyChanged()
        PlaylistOperationResult(playlistId, itemCount = stored, addedCount = stored, errorMessage = emptyError)
    } catch (error: IOException) {
        PlaylistOperationResult(errorMessage = error.localizedMessage ?: "Falha ao ler ficheiro M3U")
    } catch (error: SecurityException) {
        PlaylistOperationResult(errorMessage = error.localizedMessage ?: "Sem permissão para ler ficheiro")
    }

    private fun applyPlaylistUpdate(existing: IptvPlaylist, request: PlaylistUpdateRequest): PlaylistOperationResult {
        val isXtream = existing.sourceType == PlaylistSourceType.XTREAM_CODES
        val nextUrl =
            if (request.sourceUrl.isBlank()) {
                existing.sourceUrl
            } else {
                normalizeSourceUrl(existing.sourceType, request.sourceUrl)
            }
        val nextUser = if (isXtream) request.xtreamUsername.trim().ifEmpty { existing.xtreamUsername } else ""
        val nextEncPass =
            if (isXtream && !request.xtreamPassword.isNullOrBlank()) {
                IptvSecretCipher.encrypt(request.xtreamPassword.trim())
            } else {
                null
            }
        val updated =
            existing.copy(
                name = request.name.trim().ifEmpty { existing.name },
                sourceUrl = nextUrl,
                xtreamUsername = nextUser,
                hasXtreamPassword = existing.hasXtreamPassword || nextEncPass != null,
                userAgent = request.userAgent.trim(),
                referer = request.referer.trim(),
                autoRefreshIntervalHours = request.autoRefreshIntervalHours.coerceAtLeast(0)
            )
        repository.upsertPlaylist(updated, encryptedXtreamPassword = nextEncPass)
        notifyChanged()
        val needsResync = isRemoteType(existing.sourceType) && hasSourceChanged(existing, updated, nextEncPass != null)
        return if (needsResync) {
            syncExistingPlaylist(updated.id)
        } else {
            PlaylistOperationResult(playlistId = updated.id, itemCount = updated.itemCount)
        }
    }

    private fun runRemoteOrLocalSync(playlist: IptvPlaylist): PlaylistOperationResult {
        markRefreshing(playlist.id, true)
        return try {
            val headers = StreamHttpHeaders(userAgent = playlist.userAgent, referer = playlist.referer)
            when (playlist.sourceType) {
                PlaylistSourceType.M3U_URL -> syncM3uUrlPlaylist(playlist, headers)
                PlaylistSourceType.XTREAM_CODES -> syncXtreamPlaylist(playlist, headers)
                PlaylistSourceType.LOCAL_FILE -> syncLocalFilePlaylist(playlist, headers)
                PlaylistSourceType.RAW_TEXT ->
                    PlaylistOperationResult(playlistId = playlist.id, itemCount = playlist.itemCount)
            }
        } finally {
            markRefreshing(playlist.id, false)
        }
    }

    private fun hasSourceChanged(before: IptvPlaylist, after: IptvPlaylist, passwordChanged: Boolean): Boolean =
        after.sourceUrl != before.sourceUrl ||
            after.xtreamUsername != before.xtreamUsername ||
            passwordChanged ||
            after.userAgent != before.userAgent ||
            after.referer != before.referer

    private fun isRemoteType(type: PlaylistSourceType): Boolean =
        type == PlaylistSourceType.M3U_URL || type == PlaylistSourceType.XTREAM_CODES

    private fun syncRawTextPlaylist(playlist: IptvPlaylist, rawContent: String): PlaylistOperationResult {
        val headers = StreamHttpHeaders(userAgent = playlist.userAgent, referer = playlist.referer)
        val parsed =
            M3uPlaylistParser.parse(
                playlistContent = rawContent,
                defaultCategory = MediaCategory.IPTV_STREAMS,
                playlistId = playlist.id,
                defaultHeaders = headers
            )
        val stored = repository.replacePlaylistChannels(playlist.id, parsed)
        val error = if (stored == 0) "Nenhum canal válido encontrado no texto M3U" else null
        repository.upsertPlaylist(
            playlist.copy(itemCount = stored, lastUpdatedMs = System.currentTimeMillis(), lastError = error)
        )
        notifyChanged()
        return PlaylistOperationResult(playlist.id, itemCount = stored, addedCount = stored, errorMessage = error)
    }

    private fun syncM3uUrlPlaylist(playlist: IptvPlaylist, headers: StreamHttpHeaders): PlaylistOperationResult = try {
        val parsed =
            if (useStreamingM3uFetch) {
                IptvHttpFetcher.fetchAndParseM3uUrl(
                    url = playlist.sourceUrl,
                    playlistId = playlist.id,
                    headers = headers
                )
            } else {
                val content = httpFetcher(playlist.sourceUrl, headers)
                M3uPlaylistParser.parse(
                    playlistContent = content,
                    defaultCategory = MediaCategory.IPTV_STREAMS,
                    playlistId = playlist.id,
                    defaultHeaders = headers
                )
            }
        val addedCount = countNewlyAdded(parsed)
        val stored = repository.replacePlaylistChannels(playlist.id, parsed)
        val updated =
            playlist.copy(
                itemCount = stored,
                lastUpdatedMs = System.currentTimeMillis(),
                lastError = if (stored == 0) "Playlist M3U sem canais válidos" else null
            )
        repository.upsertPlaylist(updated)
        PlaylistOperationResult(
            playlist.id,
            itemCount = stored,
            addedCount = addedCount,
            errorMessage = updated.lastError
        )
    } catch (error: IOException) {
        recordSyncError(playlist, error.localizedMessage ?: "Falha ao atualizar lista M3U")
    } catch (error: SecurityException) {
        recordSyncError(playlist, error.localizedMessage ?: "Ligação bloqueada ao atualizar M3U")
    }

    private fun syncXtreamPlaylist(playlist: IptvPlaylist, headers: StreamHttpHeaders): PlaylistOperationResult {
        val password = repository.getDecryptedXtreamPassword(playlist.id)
        return try {
            val result =
                xtreamClient.fetchLiveCatalog(
                    rawServerUrl = playlist.sourceUrl,
                    username = playlist.xtreamUsername,
                    password = password,
                    playlistId = playlist.id,
                    headers = headers
                )
            val stored = repository.replacePlaylistChannels(playlist.id, result.items)
            val updated =
                playlist.copy(
                    itemCount = stored,
                    lastUpdatedMs = System.currentTimeMillis(),
                    lastError = if (stored == 0) "Servidor Xtream sem canais Live disponíveis" else null,
                    xtreamAccountInfo = result.accountInfo
                )
            repository.upsertPlaylist(updated)
            PlaylistOperationResult(
                playlistId = playlist.id,
                itemCount = stored,
                addedCount = stored,
                errorMessage = updated.lastError
            )
        } catch (error: IOException) {
            val safeError =
                IptvSecretCipher.redactSecrets(
                    error.localizedMessage ?: "Falha ao sincronizar Xtream Codes",
                    listOf(password)
                )
            recordSyncError(playlist, safeError)
        }
    }

    private fun syncLocalFilePlaylist(playlist: IptvPlaylist, headers: StreamHttpHeaders): PlaylistOperationResult {
        val uri = runCatching { Uri.parse(playlist.sourceUrl) }.getOrNull()
        return if (uri == null) {
            recordSyncError(playlist, "URI de ficheiro local inválido")
        } else {
            try {
                val parsed = readStreamItemsFromContentUri(uri, playlist.id, headers)
                val stored = repository.replacePlaylistChannels(playlist.id, parsed)
                val emptyError = if (stored == 0) "Ficheiro M3U sem canais válidos" else null
                val updated =
                    playlist.copy(
                        itemCount = stored,
                        lastUpdatedMs = System.currentTimeMillis(),
                        lastError = emptyError
                    )
                repository.upsertPlaylist(updated)
                PlaylistOperationResult(playlist.id, stored, stored, emptyError)
            } catch (error: IOException) {
                recordSyncError(playlist, error.localizedMessage ?: "Falha ao reler ficheiro M3U local")
            } catch (error: SecurityException) {
                recordSyncError(
                    playlist,
                    error.localizedMessage ?: "Permissão expirada para o ficheiro M3U; reimporte o ficheiro"
                )
            }
        }
    }

    private fun readStreamItemsFromContentUri(
        uri: Uri,
        playlistId: String,
        headers: StreamHttpHeaders
    ): List<MediaSourceItem> = appContext.contentResolver?.openInputStream(uri)?.use { stream ->
        IptvHttpFetcher.parseM3uFromStream(
            inputStream = stream,
            playlistId = playlistId,
            defaultHeaders = headers
        )
    }.orEmpty()

    private fun recordSyncError(playlist: IptvPlaylist, message: String): PlaylistOperationResult {
        repository.upsertPlaylist(playlist.copy(lastError = message))
        return PlaylistOperationResult(playlistId = playlist.id, itemCount = playlist.itemCount, errorMessage = message)
    }

    private fun markRefreshing(playlistId: String, active: Boolean) {
        synchronized(refreshingLock) {
            if (active) refreshingPlaylistIds += playlistId else refreshingPlaylistIds -= playlistId
        }
        notifyChanged()
    }

    private fun notifyChanged() {
        onStateChanged(snapshotRefreshingIds())
    }

    private fun newPlaylistId(): String = "pl_${UUID.randomUUID().toString().replace("-", "").take(ID_HEX_LEN)}"

    private fun validateCreateRequest(request: PlaylistCreateRequest): String? = when (request.sourceType) {
        PlaylistSourceType.M3U_URL ->
            if (!MediaCatalogCodec.isHttpSubscriptionUrl(request.sourceUrl)) {
                "URL M3U inválido (use http:// ou https://)"
            } else {
                null
            }
        PlaylistSourceType.XTREAM_CODES ->
            when {
                xtreamClient.normalizeServerUrl(request.sourceUrl) == null ->
                    "URL do servidor Xtream inválido (use http:// ou https://)"
                request.xtreamUsername.isBlank() || request.xtreamPassword.isBlank() ->
                    "Utilizador e palavra-passe Xtream são obrigatórios"
                else -> null
            }
        PlaylistSourceType.RAW_TEXT ->
            if (request.rawContent.isBlank()) "Cole o conteúdo M3U antes de importar" else null
        PlaylistSourceType.LOCAL_FILE ->
            if (request.sourceUrl.isBlank()) "Selecione um ficheiro M3U local" else null
    }

    private fun normalizeSourceUrl(type: PlaylistSourceType, rawUrl: String): String = when (type) {
        PlaylistSourceType.XTREAM_CODES -> xtreamClient.normalizeServerUrl(rawUrl) ?: rawUrl.trim()
        else -> rawUrl.trim()
    }

    private fun resolvePlaylistName(rawName: String, type: PlaylistSourceType, sourceUrl: String): String {
        val clean = rawName.trim()
        if (clean.isNotEmpty()) return clean
        return when (type) {
            PlaylistSourceType.M3U_URL -> M3uPlaylistParser.fallbackTitleFromUri(sourceUrl).ifBlank { "Lista M3U" }
            PlaylistSourceType.XTREAM_CODES ->
                M3uPlaylistParser.fallbackTitleFromUri(sourceUrl).ifBlank { "Servidor Xtream" }
            PlaylistSourceType.LOCAL_FILE -> M3uPlaylistParser.fallbackTitleFromUri(sourceUrl).ifBlank { "M3U Local" }
            PlaylistSourceType.RAW_TEXT -> "Lista M3U Manual"
        }
    }

    private fun countNewlyAdded(incoming: List<MediaSourceItem>): Int =
        incoming.count { item -> repository.getChannelByUri(item.uri) == null }

    private fun isDueForAutoRefresh(playlist: IptvPlaylist, nowMs: Long): Boolean {
        val hours = playlist.autoRefreshIntervalHours
        if (hours <= 0) return false
        val intervalMs = hours * MS_PER_HOUR
        return playlist.lastUpdatedMs <= 0L || (nowMs - playlist.lastUpdatedMs) >= intervalMs
    }

    private companion object {
        const val ID_HEX_LEN = 12
        const val MS_PER_HOUR = 3_600_000L
    }
}
