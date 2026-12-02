package com.keel.auto.feature.mediaplayer

import java.io.IOException
import java.net.URLEncoder

/** Result of fetching live TV channels and account metadata from an Xtream Codes server. */
internal data class XtreamFetchResult(val accountInfo: XtreamAccountInfo, val items: List<MediaSourceItem>)

/**
 * Pure-JVM client for Xtream Codes `player_api.php` (Live TV categories, live streams, and account metadata).
 * Enforces `http`/`https` server URLs, strict stream/logo sanitization (INV-MP-01), and password redaction.
 */
internal class XtreamCodesClient(
    private val httpFetcher: (url: String, headers: StreamHttpHeaders) -> String = { url, headers ->
        IptvHttpFetcher.fetchHttpText(url = url, headers = headers, maxBytes = IptvHttpFetcher.MAX_M3U_STREAM_BYTES)
    }
) {
    @Suppress("LongParameterList")
    fun fetchLiveCatalog(
        rawServerUrl: String,
        username: String,
        password: String,
        playlistId: String,
        headers: StreamHttpHeaders = StreamHttpHeaders()
    ): XtreamFetchResult {
        val baseUrl = normalizeServerUrl(rawServerUrl)
        val cleanUser = username.trim()
        val cleanPass = password.trim()
        val validationError =
            when {
                baseUrl == null -> "URL do servidor Xtream inválido (use http:// ou https://)"
                cleanUser.isEmpty() || cleanPass.isEmpty() -> "Utilizador e palavra-passe Xtream são obrigatórios"
                else -> null
            }
        if (validationError != null) throw IOException(validationError)
        val secrets = listOf(cleanPass, urlEncode(cleanPass))
        return executeFetch(baseUrl.orEmpty(), cleanUser, cleanPass, playlistId, headers, secrets)
    }

    @Suppress("LongParameterList")
    private fun executeFetch(
        baseUrl: String,
        cleanUser: String,
        cleanPass: String,
        playlistId: String,
        headers: StreamHttpHeaders,
        secrets: List<String>
    ): XtreamFetchResult = try {
        val encUser = urlEncode(cleanUser)
        val encPass = urlEncode(cleanPass)
        val apiBase = "$baseUrl/player_api.php?username=$encUser&password=$encPass"

        val accountJson = httpFetcher(apiBase, headers)
        val accountInfo = parseAccountInfo(accountJson)
        val categoriesJson = runCatching { httpFetcher("$apiBase&action=get_live_categories", headers) }.getOrNull()
        val categoryMap = parseCategoryMap(categoriesJson.orEmpty())
        val streamsJson = httpFetcher("$apiBase&action=get_live_streams", headers)
        val items =
            parseLiveStreams(
                rawJson = streamsJson,
                baseUrl = baseUrl,
                encUser = encUser,
                encPass = encPass,
                outputExt = accountInfo.preferredOutputFormat.ifBlank { "m3u8" },
                categoryMap = categoryMap,
                playlistId = playlistId,
                headers = headers
            )
        XtreamFetchResult(accountInfo = accountInfo, items = items)
    } catch (error: IOException) {
        val safeMsg = IptvSecretCipher.redactSecrets(error.message ?: "Falha na ligação Xtream", secrets)
        throw IOException(safeMsg, error)
    } catch (error: SecurityException) {
        val safeMsg = IptvSecretCipher.redactSecrets(error.message ?: "Ligação Xtream bloqueada", secrets)
        throw IOException(safeMsg, error)
    }

    internal fun normalizeServerUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim().trimEnd('/')
        val withoutApi =
            when {
                trimmed.endsWith("/player_api.php", ignoreCase = true) ->
                    trimmed.dropLast("/player_api.php".length)
                trimmed.endsWith("/get.php", ignoreCase = true) ->
                    trimmed.dropLast("/get.php".length)
                else -> trimmed
            }.trimEnd('/')
        return M3uPlaylistParser.sanitizeHttpUrl(withoutApi).takeIf(String::isNotEmpty)
    }

    @Suppress("UNCHECKED_CAST")
    internal fun parseAccountInfo(rawJson: String): XtreamAccountInfo {
        val root = IptvJsonReader.parseObject(rawJson)
        val userInfo = root?.get("user_info") as? Map<String, Any?>
        val auth = userInfo?.get("auth").asIntOrNull() ?: 0
        val errorMsg =
            when {
                root == null -> "Resposta inválida do servidor Xtream"
                userInfo == null -> "Servidor não devolveu informações de conta Xtream"
                auth == 0 -> "Autenticação Xtream recusada (verifique utilizador e palavra-passe)"
                else -> null
            }
        if (errorMsg != null) throw IOException(errorMsg)
        val info = userInfo.orEmpty()
        val status = info["status"]?.toString()?.trim().orEmpty()
        val expDate = info["exp_date"].asLongOrNull()?.takeIf { it > 0L }
        val activeCons = info["active_cons"].asIntOrNull() ?: 0
        val maxCons = info["max_connections"].asIntOrNull() ?: 0
        val formats =
            (info["allowed_output_formats"] as? List<Any?>)
                .orEmpty()
                .mapNotNull { it?.toString()?.trim()?.lowercase()?.takeIf(String::isNotEmpty) }
        val preferredFormat =
            when {
                "m3u8" in formats -> "m3u8"
                "ts" in formats -> "ts"
                formats.isNotEmpty() -> formats.first()
                else -> "m3u8"
            }
        val serverInfo = root?.get("server_info") as? Map<String, Any?>
        val protocol = serverInfo?.get("server_protocol")?.toString()?.trim().orEmpty()
        return XtreamAccountInfo(
            status = status,
            expiresAtEpochSec = expDate,
            activeConnections = activeCons.coerceAtLeast(0),
            maxConnections = maxCons.coerceAtLeast(0),
            serverProtocol = protocol,
            preferredOutputFormat = preferredFormat
        )
    }

    @Suppress("UNCHECKED_CAST")
    internal fun parseCategoryMap(rawJson: String): Map<String, String> {
        val rows = IptvJsonReader.parseArray(rawJson) ?: return emptyMap()
        val map = LinkedHashMap<String, String>(rows.size)
        rows.forEach { entry ->
            val obj = entry as? Map<String, Any?> ?: return@forEach
            val id = obj["category_id"]?.toString()?.trim().orEmpty()
            val name = obj["category_name"]?.toString()?.trim().orEmpty()
            if (id.isNotEmpty() && name.isNotEmpty()) {
                map[id] = name
            }
        }
        return map
    }

    @Suppress("LongParameterList", "UNCHECKED_CAST")
    internal fun parseLiveStreams(
        rawJson: String,
        baseUrl: String,
        encUser: String,
        encPass: String,
        outputExt: String,
        categoryMap: Map<String, String>,
        playlistId: String,
        headers: StreamHttpHeaders
    ): List<MediaSourceItem> {
        val rows = IptvJsonReader.parseArray(rawJson) ?: return emptyList()
        val items = ArrayList<MediaSourceItem>(rows.size)
        val seenIds = HashSet<String>(rows.size)
        rows.forEach { entry ->
            val obj = entry as? Map<String, Any?> ?: return@forEach
            val streamId = obj["stream_id"]?.toString()?.trim().orEmpty()
            val name = obj["name"]?.toString()?.trim().orEmpty()
            if (streamId.isEmpty() || name.isEmpty()) return@forEach
            val streamUrl = "$baseUrl/live/$encUser/$encPass/$streamId.$outputExt"
            if (!M3uPlaylistParser.isValidMediaUri(streamUrl)) return@forEach
            val baseId = M3uPlaylistParser.stableIdFor("$playlistId|$streamId")
            val uniqueId = if (seenIds.add(baseId)) baseId else "${baseId}_${items.size}"
            val categoryId = obj["category_id"]?.toString()?.trim().orEmpty()
            val groupTitle = categoryMap[categoryId].orEmpty()
            val logoUrl = M3uPlaylistParser.sanitizeHttpUrl(obj["stream_icon"]?.toString().orEmpty())
            val tvgId = obj["epg_channel_id"]?.toString()?.trim().orEmpty()
            items +=
                MediaSourceItem(
                    id = uniqueId,
                    title = name,
                    uri = streamUrl,
                    category = MediaCategory.IPTV_STREAMS,
                    groupTitle = groupTitle,
                    playlistId = playlistId,
                    logoUrl = logoUrl,
                    userAgent = headers.userAgent,
                    referer = headers.referer,
                    tvgId = tvgId
                )
        }
        return items
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun Any?.asIntOrNull(): Int? = when (this) {
        is Number -> toInt()
        is String -> trim().toIntOrNull()
        else -> null
    }

    private fun Any?.asLongOrNull(): Long? = when (this) {
        is Number -> toLong()
        is String -> trim().toLongOrNull()
        else -> null
    }
}
