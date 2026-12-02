package com.keel.auto.feature.mediaplayer

/**
 * Pure-JVM recursive-descent JSON reader and string-set codec avoiding `org.json.*` Android stubs.
 * Handles nested objects and arrays returned by Xtream Codes `player_api.php` endpoints.
 */
internal object IptvJsonReader {
    fun parse(rawJson: String): Any? {
        if (rawJson.isBlank()) return null
        val cursor = Cursor(rawJson)
        val value = cursor.readValue()
        cursor.skipWhitespace()
        return if (cursor.isAtEnd() && value !== INVALID_TOKEN) value else null
    }

    @Suppress("UNCHECKED_CAST")
    fun parseObject(rawJson: String): Map<String, Any?>? = parse(rawJson) as? Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    fun parseArray(rawJson: String): List<Any?>? = parse(rawJson) as? List<Any?>

    fun encodeStringList(values: Collection<String>): String = buildString {
        append('[')
        var first = true
        values.forEach { item ->
            val trimmed = item.trim()
            if (trimmed.isNotEmpty()) {
                if (!first) append(',')
                first = false
                appendQuoted(trimmed)
            }
        }
        append(']')
    }

    fun parseStringSet(rawJson: String): Set<String> {
        val list = parseArray(rawJson) ?: return emptySet()
        return list.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }.toSet()
    }

    private fun StringBuilder.appendQuoted(text: String) {
        append('"')
        for (ch in text) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
        append('"')
    }

    private class Cursor(private val text: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length && text[pos].isWhitespace()) {
                pos++
            }
        }

        fun readValue(): Any? {
            skipWhitespace()
            return if (pos >= text.length) {
                INVALID_TOKEN
            } else {
                when (text[pos]) {
                    '{' -> readObject()
                    '[' -> readArray()
                    '"' -> readString()
                    't', 'f' -> readBoolean()
                    'n' -> readNull()
                    else -> readNumber()
                }
            }
        }

        private fun readObject(): Any {
            pos++ // '{'
            val map = linkedMapOf<String, Any?>()
            var valid = true
            var done = consumeChar('}')
            while (valid && !done) {
                skipWhitespace()
                val key = readString() as? String
                val hasColon = key != null && consumeChar(':')
                val value = if (hasColon) readValue() else INVALID_TOKEN
                if (key == null || !hasColon || value === INVALID_TOKEN) {
                    valid = false
                } else {
                    map[key] = value
                    done = consumeChar('}')
                    if (!done) valid = consumeChar(',')
                }
            }
            return if (valid && done) map else INVALID_TOKEN
        }

        private fun readArray(): Any {
            pos++ // '['
            val list = mutableListOf<Any?>()
            var valid = true
            var done = consumeChar(']')
            while (valid && !done) {
                val item = readValue()
                if (item === INVALID_TOKEN) {
                    valid = false
                } else {
                    list += item
                    done = consumeChar(']')
                    if (!done) valid = consumeChar(',')
                }
            }
            return if (valid && done) list else INVALID_TOKEN
        }

        private fun readString(): Any {
            var result: Any = INVALID_TOKEN
            if (consumeChar('"')) {
                val sb = StringBuilder()
                var closed = false
                var failed = false
                while (pos < text.length && !closed && !failed) {
                    val ch = text[pos++]
                    when (ch) {
                        '"' -> closed = true
                        '\\' -> failed = !readEscape(sb)
                        else -> sb.append(ch)
                    }
                }
                if (closed && !failed) result = sb.toString()
            }
            return result
        }

        private fun consumeChar(expected: Char): Boolean {
            skipWhitespace()
            val matched = pos < text.length && text[pos] == expected
            if (matched) pos++
            return matched
        }

        private fun readEscape(sb: StringBuilder): Boolean {
            if (pos >= text.length) return false
            val esc = text[pos++]
            return when (esc) {
                '"', '\\', '/' -> {
                    sb.append(esc)
                    true
                }
                'b' -> {
                    sb.append('\b')
                    true
                }
                'f' -> {
                    sb.append('\u000C')
                    true
                }
                'n' -> {
                    sb.append('\n')
                    true
                }
                'r' -> {
                    sb.append('\r')
                    true
                }
                't' -> {
                    sb.append('\t')
                    true
                }
                'u' -> readUnicode(sb)
                else -> {
                    sb.append(esc)
                    true
                }
            }
        }

        private fun readUnicode(sb: StringBuilder): Boolean {
            val code =
                if (pos + UNICODE_HEX_LEN <= text.length) {
                    text.substring(pos, pos + UNICODE_HEX_LEN).toIntOrNull(HEX_RADIX)
                } else {
                    null
                }
            if (code != null) {
                pos += UNICODE_HEX_LEN
                sb.append(code.toChar())
            }
            return code != null
        }

        private fun readBoolean(): Any = when {
            text.startsWith("true", pos) -> {
                pos += TRUE_LEN
                true
            }
            text.startsWith("false", pos) -> {
                pos += FALSE_LEN
                false
            }
            else -> INVALID_TOKEN
        }

        private fun readNull(): Any? = if (text.startsWith("null", pos)) {
            pos += NULL_LEN
            null
        } else {
            INVALID_TOKEN
        }

        private fun readNumber(): Any {
            val start = pos
            while (pos < text.length && text[pos] !in DELIMITERS) {
                pos++
            }
            val token = text.substring(start, pos).trim()
            return token.toLongOrNull() ?: token.toDoubleOrNull() ?: INVALID_TOKEN
        }
    }

    private val INVALID_TOKEN = Any()
    private val DELIMITERS = charArrayOf(',', '}', ']', ' ', '\t', '\n', '\r')
    private const val UNICODE_HEX_LEN = 4
    private const val HEX_RADIX = 16
    private const val TRUE_LEN = 4
    private const val FALSE_LEN = 5
    private const val NULL_LEN = 4
}
