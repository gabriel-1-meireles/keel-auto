package com.keel.auto.feature.browser

import java.util.Locale

/** Pure-Kotlin JSON codec for exporting and importing [BrowserBookmark] lists safely on JVM/Android. */
object BrowserBookmarksCodec {
    const val MAX_BOOKMARKS = 200
    private const val MIN_PRINTABLE_CHAR = 32
    private const val UNICODE_HEX_DIGITS = 4
    private const val HEX_RADIX = 16

    /** Encodes sanitized [bookmarks] into a portable JSON array string. */
    fun encode(bookmarks: List<BrowserBookmark>): String = buildString {
        append('[')
        var first = true
        bookmarks.forEach { item ->
            val safeUrl = BrowserUrlValidator.sanitizeUrl(item.url) ?: return@forEach
            val safeTitle = item.title.trim().ifEmpty { safeUrl }
            val safeId = item.id.trim().ifEmpty { "bm_${safeUrl.hashCode().toUInt().toString(HEX_RADIX)}" }
            if (!first) append(',')
            first = false
            append("{\"id\":")
            appendQuoted(this, safeId)
            append(",\"title\":")
            appendQuoted(this, safeTitle)
            append(",\"url\":")
            appendQuoted(this, safeUrl)
            append('}')
        }
        append(']')
    }

    /**
     * Decodes a JSON array of bookmark objects, rejecting malformed JSON (`null`) and filtering
     * out entries whose URL fails [BrowserUrlValidator.sanitizeUrl] (`INV-BRW-01`).
     */
    fun decode(rawJson: String): List<BrowserBookmark>? {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith('[') || !trimmed.endsWith(']')) return null
        val out = mutableListOf<BrowserBookmark>()
        val seenUrls = mutableSetOf<String>()
        var idx = skipSpace(trimmed, 1)
        var valid = true
        var done = idx < trimmed.length && trimmed[idx] == ']'
        while (valid && !done && idx < trimmed.length) {
            val obj = readObject(trimmed, idx)
            if (obj == null) {
                valid = false
            } else {
                addBookmarkIfSafe(out, seenUrls, obj.first)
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

    private fun addBookmarkIfSafe(
        out: MutableList<BrowserBookmark>,
        seenUrls: MutableSet<String>,
        fields: Map<String, String>
    ) {
        val safeUrl = if (out.size < MAX_BOOKMARKS) fields["url"]?.let(BrowserUrlValidator::sanitizeUrl) else null
        if (safeUrl != null && seenUrls.add(safeUrl)) {
            val title = fields["title"].orEmpty().trim().ifEmpty { safeUrl }
            val id = fields["id"].orEmpty().trim().ifEmpty { "bm_${safeUrl.hashCode().toUInt().toString(HEX_RADIX)}" }
            out.add(BrowserBookmark(id = id, title = title, url = safeUrl))
        }
    }

    private fun readObject(json: String, start: Int): Pair<Map<String, String>, Int>? {
        if (start >= json.length || json[start] != '{') return null
        val fields = mutableMapOf<String, String>()
        var idx = skipSpace(json, start + 1)
        var valid = true
        var done = idx < json.length && json[idx] == '}'
        var finalIdx = if (done) idx + 1 else -1
        while (valid && !done && idx < json.length) {
            val step = readField(json, idx, fields)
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

    private fun readField(json: String, start: Int, fields: MutableMap<String, String>): Pair<Int, Boolean>? {
        val key = readQuoted(json, start) ?: return null
        val colonIdx = skipSpace(json, key.second)
        val value =
            if (colonIdx < json.length && json[colonIdx] == ':') {
                readQuoted(json, skipSpace(json, colonIdx + 1))
            } else {
                null
            }
        var result: Pair<Int, Boolean>? = null
        if (value != null) {
            fields[key.first] = value.first
            val nextIdx = skipSpace(json, value.second)
            if (nextIdx < json.length) {
                result =
                    when (json[nextIdx]) {
                        ',' -> skipSpace(json, nextIdx + 1) to false
                        '}' -> (nextIdx + 1) to true
                        else -> null
                    }
            }
        }
        return result
    }

    private fun readQuoted(json: String, start: Int): Pair<String, Int>? {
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
                    val esc = decodeEscape(json, idx + 1)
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
            'u' -> decodeUnicode(json, idx + 1)
            else -> null
        }
    }

    private fun decodeUnicode(json: String, start: Int): Pair<Char, Int>? {
        if (start + UNICODE_HEX_DIGITS > json.length) return null
        val hex = json.substring(start, start + UNICODE_HEX_DIGITS)
        return hex.toIntOrNull(HEX_RADIX)?.toChar()?.let { it to (start + UNICODE_HEX_DIGITS) }
    }

    private fun skipSpace(text: String, start: Int): Int {
        var idx = start
        while (idx < text.length && text[idx].isWhitespace()) {
            idx += 1
        }
        return idx
    }

    private fun appendQuoted(out: StringBuilder, value: String) {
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
}
