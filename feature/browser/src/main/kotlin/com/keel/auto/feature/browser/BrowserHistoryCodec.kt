package com.keel.auto.feature.browser

import java.util.Locale

/** Pure-Kotlin JSON codec for persisting [BrowserHistoryEntry] lists without `org.json` runtime stubs. */
internal object BrowserHistoryCodec {
    private const val MIN_PRINTABLE_CHAR = 32
    private const val UNICODE_HEX_DIGITS = 4
    private const val HEX_RADIX = 16
    private const val NULL_LITERAL_LEN = 4

    fun encode(entries: List<BrowserHistoryEntry>): String = buildString {
        append('[')
        entries.forEachIndexed { index, entry ->
            if (index > 0) append(',')
            append("{\"url\":")
            appendJsonString(this, entry.url)
            append(",\"title\":")
            appendJsonString(this, entry.title)
            append(",\"visitedAtMs\":")
            append(entry.visitedAtMs)
            append('}')
        }
        append(']')
    }

    fun decode(rawJson: String): List<BrowserHistoryEntry>? {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith('[') || !trimmed.endsWith(']')) {
            return null
        }
        val entries = mutableListOf<BrowserHistoryEntry>()
        var idx = skipWs(trimmed, 1)
        var valid = true
        var done = idx < trimmed.length && trimmed[idx] == ']'
        while (valid && !done && idx < trimmed.length) {
            val objResult = readJsonObject(trimmed, idx)
            if (objResult == null) {
                valid = false
            } else {
                addEntryIfValid(entries, objResult.first)
                idx = skipWs(trimmed, objResult.second)
                when {
                    idx >= trimmed.length -> valid = false
                    trimmed[idx] == ',' -> idx = skipWs(trimmed, idx + 1)
                    trimmed[idx] == ']' -> {
                        done = idx == trimmed.length - 1
                        valid = done
                    }
                    else -> valid = false
                }
            }
        }
        return if (valid && done) entries else null
    }

    private fun addEntryIfValid(entries: MutableList<BrowserHistoryEntry>, fields: Map<String, Any?>) {
        val url = (fields["url"] as? String)?.let(BrowserUrlValidator::sanitizeUrl) ?: return
        val title = (fields["title"] as? String).orEmpty().trim()
        val visitedAtMs = (fields["visitedAtMs"] as? Long) ?: 0L
        entries.add(BrowserHistoryEntry(url = url, title = title, visitedAtMs = visitedAtMs))
    }

    private fun readJsonObject(json: String, start: Int): Pair<Map<String, Any?>, Int>? {
        if (start >= json.length || json[start] != '{') return null
        val fields = mutableMapOf<String, Any?>()
        var idx = skipWs(json, start + 1)
        var valid = true
        var done = idx < json.length && json[idx] == '}'
        val endIdx = if (done) idx + 1 else -1
        var finalIdx = endIdx
        while (valid && !done && idx < json.length) {
            val next = readObjectField(json, idx, fields)
            if (next == null) {
                valid = false
            } else {
                idx = next.first
                done = next.second
                if (done) finalIdx = idx
            }
        }
        return if (valid && done && finalIdx > start) fields to finalIdx else null
    }

    private fun readObjectField(json: String, start: Int, fields: MutableMap<String, Any?>): Pair<Int, Boolean>? {
        val key = readJsonString(json, start) ?: return null
        val colonIdx = skipWs(json, key.second)
        val hasColon = colonIdx < json.length && json[colonIdx] == ':'
        val value = if (hasColon) readJsonValue(json, skipWs(json, colonIdx + 1)) else null
        var result: Pair<Int, Boolean>? = null
        if (value != null) {
            fields[key.first] = value.first
            val nextIdx = skipWs(json, value.second)
            if (nextIdx < json.length) {
                result =
                    when (json[nextIdx]) {
                        ',' -> skipWs(json, nextIdx + 1) to false
                        '}' -> (nextIdx + 1) to true
                        else -> null
                    }
            }
        }
        return result
    }

    private fun readJsonValue(json: String, start: Int): Pair<Any?, Int>? {
        if (start >= json.length) return null
        return when (json[start]) {
            '"' -> readJsonString(json, start)
            'n' -> if (json.startsWith("null", start)) null to (start + NULL_LITERAL_LEN) else null
            '-', in '0'..'9' -> readJsonLong(json, start)
            else -> null
        }
    }

    private fun readJsonLong(json: String, start: Int): Pair<Long, Int>? {
        var idx = if (json[start] == '-') start + 1 else start
        val digitsStart = idx
        while (idx < json.length && json[idx] in '0'..'9') {
            idx += 1
        }
        val parsed = if (idx > digitsStart) json.substring(start, idx).toLongOrNull() else null
        return parsed?.let { it to idx }
    }

    private fun readJsonString(json: String, start: Int): Pair<String, Int>? {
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
                    val decoded = decodeEscape(json, idx + 1)
                    if (decoded == null) {
                        failed = true
                    } else {
                        out.append(decoded.first)
                        idx = decoded.second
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

    private fun decodeEscape(json: String, idx: Int): Pair<Char, Int>? {
        if (idx >= json.length) return null
        return when (json[idx]) {
            '"' -> '"' to (idx + 1)
            '\\' -> '\\' to (idx + 1)
            '/' -> '/' to (idx + 1)
            'b' -> '\b' to (idx + 1)
            'f' -> '\u000C' to (idx + 1)
            'n' -> '\n' to (idx + 1)
            'r' -> '\r' to (idx + 1)
            't' -> '\t' to (idx + 1)
            'u' -> decodeUnicodeEscape(json, idx + 1)
            else -> null
        }
    }
}

private const val MIN_PRINTABLE_CHAR = 32
private const val UNICODE_HEX_DIGITS = 4
private const val HEX_RADIX = 16

private fun decodeUnicodeEscape(json: String, hexStart: Int): Pair<Char, Int>? {
    val hasDigits = hexStart + UNICODE_HEX_DIGITS <= json.length
    val hex = if (hasDigits) json.substring(hexStart, hexStart + UNICODE_HEX_DIGITS) else null
    return hex?.toIntOrNull(HEX_RADIX)?.toChar()?.let { it to (hexStart + UNICODE_HEX_DIGITS) }
}

private fun skipWs(text: String, start: Int): Int {
    var idx = start
    while (idx < text.length && text[idx].isWhitespace()) {
        idx += 1
    }
    return idx
}

private fun appendJsonString(out: StringBuilder, value: String) {
    out.append('"')
    value.forEach { ch ->
        when (ch) {
            '\\' -> out.append("\\\\")
            '"' -> out.append("\\\"")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            '\b' -> out.append("\\b")
            '\u000C' -> out.append("\\f")
            else -> {
                if (ch.code < MIN_PRINTABLE_CHAR) {
                    out.append(String.format(Locale.US, "\\u%04x", ch.code))
                } else {
                    out.append(ch)
                }
            }
        }
    }
    out.append('"')
}
