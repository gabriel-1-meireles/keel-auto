package com.keel.auto.feature.browser

import java.util.Locale

/** Pure-Kotlin JSON codec for persisting per-site [BrowserSiteOverride] entries and host allowlists. */
internal object BrowserSiteSettingsCodec {
    fun encodeOverrides(overrides: Map<String, BrowserSiteOverride>): String = buildString {
        append('[')
        var first = true
        overrides.values.sortedBy { it.host }.forEach { item ->
            val host = BrowserSiteSettingsResolver.normalizeHost(item.host) ?: return@forEach
            if (!item.hasAnyOverride()) return@forEach
            if (!first) append(',')
            first = false
            append("{\"host\":")
            appendQuoted(this, host)
            item.desktopMode?.let { append(",\"desktopMode\":").append(it) }
            item.textZoom?.let {
                append(",\"textZoom\":")
                    .append(it.coerceIn(BrowserUiState.MIN_TEXT_ZOOM, BrowserUiState.MAX_TEXT_ZOOM))
            }
            item.adBlockEnabled?.let { append(",\"adBlockEnabled\":").append(it) }
            append('}')
        }
        append(']')
    }

    fun decodeOverrides(rawJson: String): Map<String, BrowserSiteOverride>? {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith('[') || !trimmed.endsWith(']')) return null
        val out = linkedMapOf<String, BrowserSiteOverride>()
        var idx = skipSpace(trimmed, 1)
        var valid = true
        var done = idx < trimmed.length && trimmed[idx] == ']'
        while (valid && !done && idx < trimmed.length) {
            val obj = readObject(trimmed, idx)
            if (obj == null) {
                valid = false
            } else {
                addOverride(out, obj.first)
                idx = skipSpace(trimmed, obj.second)
                when {
                    idx >= trimmed.length -> valid = false
                    trimmed[idx] == ',' -> idx = skipSpace(trimmed, idx + 1)
                    trimmed[idx] == ']' -> {
                        done = idx == trimmed.length - 1
                        valid = done
                    }
                    else -> valid = false
                }
            }
        }
        return if (valid && done) out else null
    }

    fun encodeHostSet(hosts: Set<String>): String = buildString {
        append('[')
        hosts
            .mapNotNull(BrowserSiteSettingsResolver::normalizeHost)
            .distinct()
            .sorted()
            .forEachIndexed { index, host ->
                if (index > 0) append(',')
                appendQuoted(this, host)
            }
        append(']')
    }

    fun decodeHostSet(rawJson: String): Set<String>? {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith('[') || !trimmed.endsWith(']')) return null
        val out = linkedSetOf<String>()
        var idx = skipSpace(trimmed, 1)
        var valid = true
        var done = idx < trimmed.length && trimmed[idx] == ']'
        while (valid && !done && idx < trimmed.length) {
            val str = readQuoted(trimmed, idx)
            if (str == null) {
                valid = false
            } else {
                BrowserSiteSettingsResolver.normalizeHost(str.first)?.let(out::add)
                idx = skipSpace(trimmed, str.second)
                when {
                    idx >= trimmed.length -> valid = false
                    trimmed[idx] == ',' -> idx = skipSpace(trimmed, idx + 1)
                    trimmed[idx] == ']' -> {
                        done = idx == trimmed.length - 1
                        valid = done
                    }
                    else -> valid = false
                }
            }
        }
        return if (valid && done) out else null
    }

    private fun addOverride(out: MutableMap<String, BrowserSiteOverride>, fields: Map<String, Any?>) {
        val host = BrowserSiteSettingsResolver.normalizeHost(fields["host"] as? String) ?: return
        val desktopMode = fields["desktopMode"] as? Boolean
        val textZoom =
            (fields["textZoom"] as? Long)
                ?.toInt()
                ?.coerceIn(BrowserUiState.MIN_TEXT_ZOOM, BrowserUiState.MAX_TEXT_ZOOM)
        val adBlock = fields["adBlockEnabled"] as? Boolean
        val entry =
            BrowserSiteOverride(
                host = host,
                desktopMode = desktopMode,
                textZoom = textZoom,
                adBlockEnabled = adBlock
            )
        if (entry.hasAnyOverride()) {
            out[host] = entry
        }
    }

    private fun readObject(json: String, start: Int): Pair<Map<String, Any?>, Int>? = readSiteJsonObject(json, start)

    private fun readQuoted(json: String, start: Int): Pair<String, Int>? = readSiteJsonString(json, start)

    private fun skipSpace(text: String, start: Int): Int = skipSiteJsonSpace(text, start)

    private fun appendQuoted(out: StringBuilder, value: String) = appendSiteJsonString(out, value)
}

private const val SITE_MIN_PRINTABLE_CHAR = 32
private const val SITE_TRUE_LEN = 4
private const val SITE_FALSE_LEN = 5
private const val SITE_NULL_LEN = 4

private fun readSiteJsonObject(json: String, start: Int): Pair<Map<String, Any?>, Int>? {
    if (start >= json.length || json[start] != '{') return null
    val fields = mutableMapOf<String, Any?>()
    var idx = skipSiteJsonSpace(json, start + 1)
    var valid = true
    var done = idx < json.length && json[idx] == '}'
    var finalIdx = if (done) idx + 1 else -1
    while (valid && !done && idx < json.length) {
        val step = readSiteJsonField(json, idx, fields)
        if (step == null) {
            valid = false
        } else {
            idx = step.first
            done = step.second
            if (done) finalIdx = idx
        }
    }
    return if (valid && done && finalIdx > start) fields to finalIdx else null
}

private fun readSiteJsonField(json: String, start: Int, fields: MutableMap<String, Any?>): Pair<Int, Boolean>? {
    val key = readSiteJsonString(json, start) ?: return null
    val colonIdx = skipSiteJsonSpace(json, key.second)
    val value =
        if (colonIdx < json.length && json[colonIdx] == ':') {
            readSiteJsonValue(json, skipSiteJsonSpace(json, colonIdx + 1))
        } else {
            null
        }
    var result: Pair<Int, Boolean>? = null
    if (value != null) {
        fields[key.first] = value.first
        val nextIdx = skipSiteJsonSpace(json, value.second)
        if (nextIdx < json.length) {
            result =
                when (json[nextIdx]) {
                    ',' -> skipSiteJsonSpace(json, nextIdx + 1) to false
                    '}' -> (nextIdx + 1) to true
                    else -> null
                }
        }
    }
    return result
}

private fun readSiteJsonValue(json: String, start: Int): Pair<Any?, Int>? {
    if (start >= json.length) return null
    return when (json[start]) {
        '"' -> readSiteJsonString(json, start)
        't' -> if (json.startsWith("true", start)) true to (start + SITE_TRUE_LEN) else null
        'f' -> if (json.startsWith("false", start)) false to (start + SITE_FALSE_LEN) else null
        'n' -> if (json.startsWith("null", start)) null to (start + SITE_NULL_LEN) else null
        '-', in '0'..'9' -> readSiteJsonLong(json, start)
        else -> null
    }
}

private fun readSiteJsonLong(json: String, start: Int): Pair<Long, Int>? {
    var idx = if (json[start] == '-') start + 1 else start
    val digitsStart = idx
    while (idx < json.length && json[idx] in '0'..'9') {
        idx += 1
    }
    val parsed = if (idx > digitsStart) json.substring(start, idx).toLongOrNull() else null
    return parsed?.let { it to idx }
}

private fun readSiteJsonString(json: String, start: Int): Pair<String, Int>? {
    if (start >= json.length || json[start] != '"') return null
    val out = StringBuilder()
    var idx = start + 1
    var terminated = false
    var failed = false
    while (idx < json.length && !terminated && !failed) {
        when (val ch = json[idx]) {
            '"' -> {
                terminated = true
                idx += 1
            }
            '\\' -> {
                val esc = decodeSiteSimpleEscape(json, idx + 1)
                if (esc == null) {
                    failed = true
                } else {
                    out.append(esc.first)
                    idx = esc.second
                }
            }
            else -> {
                out.append(ch)
                idx += 1
            }
        }
    }
    return if (terminated && !failed) out.toString() to idx else null
}

private fun decodeSiteSimpleEscape(json: String, idx: Int): Pair<Char, Int>? {
    if (idx >= json.length) return null
    return when (json[idx]) {
        '"' -> '"' to (idx + 1)
        '\\' -> '\\' to (idx + 1)
        '/' -> '/' to (idx + 1)
        'n' -> '\n' to (idx + 1)
        'r' -> '\r' to (idx + 1)
        't' -> '\t' to (idx + 1)
        else -> null
    }
}

private fun skipSiteJsonSpace(text: String, start: Int): Int {
    var idx = start
    while (idx < text.length && text[idx].isWhitespace()) {
        idx += 1
    }
    return idx
}

private fun appendSiteJsonString(out: StringBuilder, value: String) {
    out.append('"')
    value.forEach { ch ->
        when (ch) {
            '\\' -> out.append("\\\\")
            '"' -> out.append("\\\"")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> {
                if (ch.code < SITE_MIN_PRINTABLE_CHAR) {
                    out.append(String.format(Locale.US, "\\u%04x", ch.code))
                } else {
                    out.append(ch)
                }
            }
        }
    }
    out.append('"')
}
