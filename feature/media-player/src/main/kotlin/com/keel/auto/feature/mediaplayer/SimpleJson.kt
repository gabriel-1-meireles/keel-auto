package com.keel.auto.feature.mediaplayer

/**
 * Pure-JVM minimal JSON serializer/parser for flat object arrays (`List<Map<String, Any?>>`),
 * avoiding `org.json.*` Android stub failures in pure-JVM unit tests while producing standard JSON.
 */
internal object SimpleJson {
    fun encodeObjectArray(rows: List<Map<String, Any?>>): String = buildString {
        append('[')
        rows.forEachIndexed { rowIndex, row ->
            if (rowIndex > 0) append(',')
            append('{')
            var firstField = true
            for ((key, value) in row) {
                if (!firstField) append(',')
                firstField = false
                appendQuoted(key)
                append(':')
                when (value) {
                    null -> append("null")
                    is Number, is Boolean -> append(value.toString())
                    else -> appendQuoted(value.toString())
                }
            }
            append('}')
        }
        append(']')
    }

    fun parseObjectArray(rawJson: String): List<Map<String, String>>? {
        val reader = JsonReader(rawJson)
        var result: List<Map<String, String>>? = null
        if (reader.consume('[')) {
            if (reader.consume(']')) {
                result = emptyList()
            } else {
                result = reader.readObjectList()
            }
        }
        return result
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
                else -> {
                    if (ch.code < CONTROL_CHAR_LIMIT) {
                        append("\\u")
                        append(ch.code.toString(HEX_RADIX).padStart(UNICODE_HEX_LEN, '0'))
                    } else {
                        append(ch)
                    }
                }
            }
        }
        append('"')
    }

    private class JsonReader(private val text: String) {
        private var pos = 0

        fun skipWhitespace() {
            while (pos < text.length && text[pos].isWhitespace()) {
                pos++
            }
        }

        fun consume(expected: Char): Boolean {
            skipWhitespace()
            val matched = pos < text.length && text[pos] == expected
            if (matched) pos++
            return matched
        }

        fun readObjectList(): List<Map<String, String>>? {
            val rows = mutableListOf<Map<String, String>>()
            var valid = true
            var done = false
            while (valid && !done) {
                val obj = readObject()
                if (obj == null) {
                    valid = false
                } else {
                    rows += obj
                    if (consume(']')) {
                        done = true
                    } else {
                        valid = consume(',')
                    }
                }
            }
            return if (valid && done) rows else null
        }

        private fun readObject(): Map<String, String>? {
            if (!consume('{')) {
                return null
            }
            val map = linkedMapOf<String, String>()
            var valid = true
            var done = consume('}')
            while (valid && !done) {
                val key = readString()
                val hasColon = key != null && consume(':')
                val value = if (hasColon) readScalarAsString() else null
                if (key == null || !hasColon || value == null) {
                    valid = false
                } else {
                    map[key] = value
                    if (consume('}')) {
                        done = true
                    } else {
                        valid = consume(',')
                    }
                }
            }
            return if (valid && done) map else null
        }

        private fun readScalarAsString(): String? {
            skipWhitespace()
            return if (pos < text.length && text[pos] == '"') {
                readString()
            } else {
                val start = pos
                while (pos < text.length && text[pos] !in DELIMITERS) {
                    pos++
                }
                text.substring(start, pos).trim().takeIf { it.isNotEmpty() }
            }
        }

        private fun readString(): String? {
            if (!consume('"')) {
                return null
            }
            val sb = StringBuilder()
            var closed = false
            var failed = false
            while (pos < text.length && !closed && !failed) {
                val ch = text[pos++]
                when (ch) {
                    '"' -> closed = true
                    '\\' -> failed = !appendEscaped(sb)
                    else -> sb.append(ch)
                }
            }
            return if (closed && !failed) sb.toString() else null
        }

        private fun appendEscaped(sb: StringBuilder): Boolean {
            if (pos >= text.length) {
                return false
            }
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
                'u' -> appendUnicodeEscape(sb)
                else -> {
                    sb.append(esc)
                    true
                }
            }
        }

        private fun appendUnicodeEscape(sb: StringBuilder): Boolean {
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
    }

    private val DELIMITERS = charArrayOf(',', '}', ']', ' ', '\t', '\n', '\r')
    private const val CONTROL_CHAR_LIMIT = 0x20
    private const val HEX_RADIX = 16
    private const val UNICODE_HEX_LEN = 4
}
