package com.keel.auto.feature.browser

import java.util.Locale

/**
 * Pure JS-payload and JSON-parsing helpers for detecting tapped editable elements inside
 * [CarWebPresentation]'s offscreen `WebView` and injecting text from the Android Auto keyboard.
 */
internal object WebInputBridge {
    private const val SHARED_JS_HELPERS =
        """
        function findDeepActive() {
          var doc = document;
          var el = doc.activeElement;
          var ox = 0;
          var oy = 0;
          for (var i = 0; i < 8 && el; i++) {
            if (el.shadowRoot && el.shadowRoot.activeElement) {
              el = el.shadowRoot.activeElement;
              continue;
            }
            if (el.tagName === 'IFRAME') {
              try {
                var cd = el.contentDocument;
                if (cd && cd.activeElement) {
                  var r = el.getBoundingClientRect();
                  ox += r.left;
                  oy += r.top;
                  doc = cd;
                  el = cd.activeElement;
                  continue;
                }
              } catch (e) {}
            }
            break;
          }
          return { el: el, doc: doc, ox: ox, oy: oy };
        }
        function isEditableEl(el) {
          if (!el || el.disabled || el.readOnly) return false;
          if (el.isContentEditable) return true;
          if (el.tagName === 'TEXTAREA') return true;
          if (el.tagName === 'INPUT') {
            var t = (el.type || 'text').toLowerCase();
            var blocked = {
              button: 1, checkbox: 1, color: 1, file: 1, hidden: 1,
              image: 1, radio: 1, range: 1, reset: 1, submit: 1
            };
            return !blocked[t];
          }
          return false;
        }
        """

    private const val SHOULD_SUBMIT_JS =
        """
        function shouldSubmitOnDone(el) {
          var role = (el.getAttribute('role') || '').toLowerCase();
          var ekh = (el.getAttribute('enterkeyhint') || '').toLowerCase();
          if (el.isContentEditable) return false;
          if (el.tagName === 'TEXTAREA' &&
              role !== 'combobox' && role !== 'searchbox' &&
              ekh !== 'search' && el.name !== 'q') {
            return false;
          }
          var form = el.form;
          if (!form) return true;
          var fields = Array.prototype.slice.call(form.querySelectorAll('input,textarea'));
          var idx = fields.indexOf(el);
          if (idx >= 0) {
            for (var i = idx + 1; i < fields.length; i++) {
              var next = fields[i];
              if (next.type === 'password' && !next.disabled && !next.readOnly && !next.value) {
                var nr = next.getBoundingClientRect();
                if (nr.width > 0 && nr.height > 0) return false;
              }
            }
          }
          return true;
        }
        """

    const val INSTALL_TRACKER_JS: String =
        "(function(){" +
            "if(window.__keelInputTracker)return;" +
            "window.__keelInputTracker=true;" +
            "window.__keelLastFocusAt=0;" +
            "document.addEventListener('focusin',function(){window.__keelLastFocusAt=Date.now();},true);" +
            "})();"

    fun buildInspectInputScript(tapStartMs: Long, normX: Float, normY: Float): String {
        val safeX = if (normX.isFinite()) normX.coerceIn(0f, 1f) else 0f
        val safeY = if (normY.isFinite()) normY.coerceIn(0f, 1f) else 0f
        val nxStr = String.format(Locale.US, "%.6f", safeX)
        val nyStr = String.format(Locale.US, "%.6f", safeY)
        return """
            (function(tapMs, nx, ny) {
              $SHARED_JS_HELPERS
              $SHOULD_SUBMIT_JS
              var info = findDeepActive();
              var el = info.el;
              if (!isEditableEl(el)) return null;
              var focusedRecently = (window.__keelLastFocusAt || 0) >= (tapMs - 50);
              var vv = window.visualViewport;
              var vw = vv ? vv.width : window.innerWidth;
              var vh = vv ? vv.height : window.innerHeight;
              var cssX = (vv ? vv.offsetLeft : 0) + nx * vw;
              var cssY = (vv ? vv.offsetTop : 0) + ny * vh;
              var rect = el.getBoundingClientRect();
              var slop = 12;
              var hitActive = cssX >= rect.left + info.ox - slop &&
                cssX <= rect.right + info.ox + slop &&
                cssY >= rect.top + info.oy - slop &&
                cssY <= rect.bottom + info.oy + slop;
              if (!focusedRecently && !hitActive) return null;
              window.__keelActiveInput = el;
              var isPass = el.tagName === 'INPUT' && (el.type || '').toLowerCase() === 'password';
              var textVal = isPass ? '' : (el.isContentEditable ? (el.innerText || '') : (el.value || ''));
              var hintVal = el.getAttribute('placeholder') ||
                el.getAttribute('aria-label') ||
                el.getAttribute('name') || '';
              return {
                text: isPass ? '' : String(textVal),
                hint: String(hintVal),
                isPassword: Boolean(isPass),
                submitOnDone: Boolean(shouldSubmitOnDone(el))
              };
            })($tapStartMs, $nxStr, $nyStr);
        """.trimIndent()
    }

    private const val SUBMIT_ACTIVE_INPUT_JS =
        """
        function submitEditableInput(el, doc) {
          window.__keelActiveInput = null;
          var opts = {
            key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true
          };
          var notCancelled = el.dispatchEvent(new KeyboardEvent('keydown', opts));
          el.dispatchEvent(new KeyboardEvent('keypress', opts));
          el.dispatchEvent(new KeyboardEvent('keyup', opts));
          if (!notCancelled) return 'handled';
          if (el.form) {
            if (typeof el.form.requestSubmit === 'function') {
              el.form.requestSubmit();
            } else {
              el.form.submit();
            }
            return 'submitted';
          }
          var scope = (el.closest && el.closest('[role="search"], form, header, ytm-searchbox, ytd-searchbox')) || doc;
          var submitBtn = scope && scope.querySelector(
            'button[type="submit"], input[type="submit"], button[aria-label*="search" i], button[aria-label*="pesquis" i], button.search-icon, #search-icon-legacy'
          );
          if (submitBtn) {
            submitBtn.click();
            return 'submitted';
          }
          return 'needs_key';
        }
        """

    fun buildApplyTextScript(text: String, submit: Boolean): String {
        val quotedText = quoteJsString(text)
        return """
            (function(text, shouldSubmit) {
              $SHARED_JS_HELPERS
              $SUBMIT_ACTIVE_INPUT_JS
              var info = findDeepActive();
              var el = info.el;
              var doc = info.doc;
              if (!isEditableEl(el)) {
                var saved = window.__keelActiveInput;
                if (saved && saved.isConnected && isEditableEl(saved)) {
                  el = saved;
                  doc = saved.ownerDocument || document;
                }
              }
              if (!isEditableEl(el)) return 'missing';
              el.focus();
              if (el.isContentEditable) {
                try {
                  doc.execCommand('selectAll', false, null);
                  doc.execCommand('insertText', false, text);
                } catch (e) {}
                if ((el.innerText || '') !== text) {
                  el.textContent = text;
                }
                el.dispatchEvent(new InputEvent('input', {
                  bubbles: true, cancelable: true, data: text, inputType: 'insertText'
                }));
              } else {
                var proto = el.tagName === 'TEXTAREA'
                  ? HTMLTextAreaElement.prototype
                  : HTMLInputElement.prototype;
                var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                if (desc && desc.set) {
                  desc.set.call(el, text);
                } else {
                  el.value = text;
                }
                el.dispatchEvent(new InputEvent('input', {
                  bubbles: true, cancelable: true, data: text, inputType: 'insertText'
                }));
                el.dispatchEvent(new Event('change', { bubbles: true }));
              }
              return shouldSubmit ? submitEditableInput(el, doc) : 'applied';
            })($quotedText, $submit);
        """.trimIndent()
    }

    fun shouldDispatchNativeEnterKey(rawResult: String?): Boolean =
        unwrapOuterJsonString(rawResult?.trim().orEmpty()) == "needs_key"

    fun quoteJsString(text: String): String = buildString(text.length + 2) {
        append('"')
        text.forEach { ch -> appendEscapedJsChar(this, ch) }
        append('"')
    }

    fun parseInputRequestResult(rawResult: String?, requestId: Long): BrowserInputRequest? {
        val unwrapped = unwrapOuterJsonString(rawResult?.trim().orEmpty())
        val fields = parseFlatJsonObject(unwrapped) ?: return null
        val isPassword = fields["isPassword"] as? Boolean ?: false
        return BrowserInputRequest(
            requestId = requestId,
            initialText = if (isPassword) "" else (fields["text"] as? String ?: ""),
            hint = (fields["hint"] as? String).orEmpty().trim(),
            isPassword = isPassword,
            submitOnDone = fields["submitOnDone"] as? Boolean ?: true
        )
    }
}

private const val SPACE_CHAR_CODE = 32
private const val UNICODE_HEX_LEN = 4
private const val HEX_RADIX = 16

private val JS_CHAR_ESCAPES =
    mapOf(
        '\\' to "\\\\",
        '"' to "\\\"",
        '\n' to "\\n",
        '\r' to "\\r",
        '\t' to "\\t",
        '\b' to "\\b",
        '\u000C' to "\\f",
        '<' to "\\u003C",
        '\u2028' to "\\u2028",
        '\u2029' to "\\u2029"
    )

private val JSON_SIMPLE_ESCAPES =
    mapOf(
        '"' to '"',
        '\\' to '\\',
        '/' to '/',
        'b' to '\b',
        'f' to '\u000C',
        'n' to '\n',
        'r' to '\r',
        't' to '\t'
    )

private fun appendEscapedJsChar(out: StringBuilder, ch: Char) {
    val mapped = JS_CHAR_ESCAPES[ch]
    when {
        mapped != null -> out.append(mapped)
        ch.code < SPACE_CHAR_CODE -> out.append(String.format(Locale.US, "\\u%04x", ch.code))
        else -> out.append(ch)
    }
}

private fun unwrapOuterJsonString(raw: String): String {
    val isQuoted = raw.length >= 2 && raw.startsWith('"') && raw.endsWith('"')
    return if (isQuoted) readJsonString(raw, 0)?.first ?: raw else raw
}

private fun parseFlatJsonObject(json: String): Map<String, Any?>? {
    val trimmed = json.trim()
    if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
    val result = mutableMapOf<String, Any?>()
    var idx = skipWhitespace(trimmed, 1)
    var valid = true
    while (valid && idx < trimmed.length && trimmed[idx] != '}') {
        val entry = readJsonEntry(trimmed, idx)
        if (entry == null) {
            valid = false
        } else {
            result[entry.first] = entry.second
            idx = entry.third
        }
    }
    return if (valid && idx < trimmed.length && trimmed[idx] == '}') result else null
}

private fun readJsonEntry(json: String, start: Int): Triple<String, Any?, Int>? {
    val keyPair = readJsonString(json, start) ?: return null
    val colonIdx = skipWhitespace(json, keyPair.second)
    val valueStart = if (colonIdx < json.length && json[colonIdx] == ':') skipWhitespace(json, colonIdx + 1) else -1
    val valuePair = if (valueStart >= 0) readJsonValue(json, valueStart) else null
    val nextIdx = valuePair?.let { advancePastDelimiter(json, skipWhitespace(json, it.second)) }
    return if (valuePair != null && nextIdx != null) Triple(keyPair.first, valuePair.first, nextIdx) else null
}

private fun advancePastDelimiter(json: String, afterVal: Int): Int? = when {
    afterVal >= json.length -> null
    json[afterVal] == ',' -> skipWhitespace(json, afterVal + 1)
    json[afterVal] == '}' -> afterVal
    else -> null
}

private fun skipWhitespace(text: String, start: Int): Int {
    var i = start
    while (i < text.length && text[i].isWhitespace()) {
        i += 1
    }
    return i
}

private fun readJsonValue(json: String, start: Int): Pair<Any?, Int>? = when {
    start >= json.length -> null
    json[start] == '"' -> readJsonString(json, start)
    json.startsWith("true", start) -> true to (start + 4)
    json.startsWith("false", start) -> false to (start + 5)
    json.startsWith("null", start) -> null to (start + 4)
    else -> null
}

private fun readJsonString(json: String, start: Int): Pair<String, Int>? {
    if (start >= json.length || json[start] != '"') return null
    val out = StringBuilder()
    var i = start + 1
    var failed = false
    var terminated = false
    while (i < json.length && !terminated && !failed) {
        val ch = json[i]
        when {
            ch == '"' -> {
                terminated = true
                i += 1
            }
            ch == '\\' -> {
                val decoded = decodeJsonEscapeAt(json, i + 1)
                if (decoded == null) {
                    failed = true
                } else {
                    out.append(decoded.first)
                    i = decoded.second
                }
            }
            else -> {
                out.append(ch)
                i += 1
            }
        }
    }
    return if (terminated && !failed) out.toString() to i else null
}

private fun decodeJsonEscapeAt(json: String, escIdx: Int): Pair<Char, Int>? {
    if (escIdx >= json.length) return null
    val esc = json[escIdx]
    val simple = JSON_SIMPLE_ESCAPES[esc]
    return when {
        simple != null -> simple to (escIdx + 1)
        esc == 'u' && escIdx + UNICODE_HEX_LEN < json.length -> {
            val hex = json.substring(escIdx + 1, escIdx + 1 + UNICODE_HEX_LEN)
            hex.toIntOrNull(HEX_RADIX)?.toChar()?.let { it to (escIdx + 1 + UNICODE_HEX_LEN) }
        }
        else -> null
    }
}
