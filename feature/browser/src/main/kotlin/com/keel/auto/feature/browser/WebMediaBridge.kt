package com.keel.auto.feature.browser

import java.util.Locale

/** Transport commands dispatched from car steering-wheel buttons or audio focus changes to HTML5 media. */
sealed interface BrowserMediaCommand {
    data object Play : BrowserMediaCommand

    data object Pause : BrowserMediaCommand

    data object TogglePlayPause : BrowserMediaCommand

    data class SeekBySeconds(val deltaSeconds: Int) : BrowserMediaCommand

    data object Next : BrowserMediaCommand

    data object Previous : BrowserMediaCommand

    data class SetVolume(val volume01: Float) : BrowserMediaCommand

    data object EnterFullscreen : BrowserMediaCommand
}

/** Snapshot of active HTML5 `<video>` / `<audio>` playback detected inside the offscreen WebView. */
data class BrowserWebMediaState(
    val hasMedia: Boolean = false,
    val isPlaying: Boolean = false,
    val title: String = "",
    val durationMs: Long = -1L,
    val positionMs: Long = 0L
)

/**
 * Pure JVM-testable JS bridge for controlling HTML5 `<video>` and `<audio>` elements
 * (including nested shadow roots) from steering-wheel media buttons and Android Auto audio focus.
 */
internal object WebMediaBridge {
    private const val FIND_MEDIA_JS =
        """
        function collectMedia(root, out) {
          if (!root) return;
          var list = root.querySelectorAll('video,audio');
          for (var i = 0; i < list.length; i++) {
            out.push(list[i]);
          }
          var all = root.querySelectorAll('*');
          for (var j = 0; j < all.length; j++) {
            if (all[j].shadowRoot) {
              collectMedia(all[j].shadowRoot, out);
            }
          }
        }
        function pickBestMedia() {
          var list = [];
          collectMedia(document, list);
          if (list.length === 0) return null;
          for (var i = 0; i < list.length; i++) {
            if (!list[i].paused && !list[i].ended && list[i].readyState > 0) return list[i];
          }
          for (var j = 0; j < list.length; j++) {
            if (list[j].readyState > 0 || list[j].currentSrc) return list[j];
          }
          return list[0];
        }
        """

    /** Builds a JS snippet executing [command] on the primary HTML5 media element. */
    fun buildCommandScript(command: BrowserMediaCommand): String = when (command) {
        BrowserMediaCommand.Play ->
            wrapAction("if (m.paused) { var p = m.play(); if (p && p.catch) p.catch(function(){}); }")
        BrowserMediaCommand.Pause -> wrapAllAction("if (!el.paused) el.pause();")
        BrowserMediaCommand.TogglePlayPause ->
            wrapAction(
                "if (m.paused) { var p = m.play(); if (p && p.catch) p.catch(function(){}); } else { m.pause(); }"
            )
        is BrowserMediaCommand.SeekBySeconds -> {
            val delta = command.deltaSeconds.coerceIn(-MAX_SEEK_SECONDS, MAX_SEEK_SECONDS)
            wrapAction(
                "var dur = isFinite(m.duration) ? m.duration : (m.currentTime + Math.abs($delta));" +
                    "m.currentTime = Math.max(0, Math.min(dur, (m.currentTime || 0) + ($delta)));"
            )
        }
        BrowserMediaCommand.Next -> buildNextScript()
        BrowserMediaCommand.Previous -> buildPreviousScript()
        is BrowserMediaCommand.SetVolume -> {
            val vol = if (command.volume01.isFinite()) command.volume01.coerceIn(0f, 1f) else 1f
            val volStr = String.format(Locale.US, "%.2f", vol)
            wrapAllAction("el.volume = $volStr;")
        }
        BrowserMediaCommand.EnterFullscreen -> ENTER_FULLSCREEN_JS
    }

    /** JS snippet returning a flat JSON summary of active HTML5 media playback state. */
    val INSPECT_MEDIA_STATE_JS: String =
        """
        (function() {
          $FIND_MEDIA_JS
          var m = pickBestMedia();
          if (!m) return { hasMedia: false, isPlaying: false, title: '', durationMs: -1, positionMs: 0 };
          var msTitle = (navigator.mediaSession && navigator.mediaSession.metadata && navigator.mediaSession.metadata.title)
            ? navigator.mediaSession.metadata.title : (document.title || '');
          var dur = (isFinite(m.duration) && m.duration > 0) ? Math.round(m.duration * 1000) : -1;
          var pos = (isFinite(m.currentTime) && m.currentTime >= 0) ? Math.round(m.currentTime * 1000) : 0;
          return {
            hasMedia: true,
            isPlaying: Boolean(!m.paused && !m.ended),
            title: String(msTitle),
            durationMs: dur,
            positionMs: pos
          };
        })();
        """.trimIndent()

    /** Parses the JSON string returned by `evaluateJavascript(INSPECT_MEDIA_STATE_JS)`. */
    fun parseMediaStateResult(rawResult: String?): BrowserWebMediaState? {
        val raw = rawResult?.trim().orEmpty()
        val unwrapped =
            when {
                raw.isEmpty() || raw == "null" -> null
                raw.length >= 2 && raw.startsWith('"') && raw.endsWith('"') -> unescapeOuter(raw)
                else -> raw
            }?.takeIf { it.startsWith("{") && it.endsWith("}") }
        val hasMedia = unwrapped?.let { extractBoolean(it, "hasMedia") } ?: return null
        val isPlaying = extractBoolean(unwrapped, "isPlaying") ?: false
        val title = extractString(unwrapped, "title").orEmpty().trim()
        val durationMs = extractLong(unwrapped, "durationMs") ?: -1L
        val positionMs = extractLong(unwrapped, "positionMs") ?: 0L
        return BrowserWebMediaState(
            hasMedia = hasMedia,
            isPlaying = isPlaying,
            title = title,
            durationMs = durationMs,
            positionMs = positionMs.coerceAtLeast(0L)
        )
    }

    private fun wrapAction(body: String): String =
        """
        (function() {
          $FIND_MEDIA_JS
          var m = pickBestMedia();
          if (!m) return false;
          $body
          return true;
        })();
        """.trimIndent()

    private fun wrapAllAction(body: String): String =
        """
        (function() {
          $FIND_MEDIA_JS
          var list = [];
          collectMedia(document, list);
          if (list.length === 0) return false;
          for (var i = 0; i < list.length; i++) {
            var el = list[i];
            $body
          }
          return true;
        })();
        """.trimIndent()

    private fun buildNextScript(): String =
        """
        (function() {
          var btn = document.querySelector('.ytp-next-button, button[aria-label="Next"], button[aria-label="Seguinte"], a.ytp-next-button');
          if (btn) { btn.click(); return true; }
          $FIND_MEDIA_JS
          var m = pickBestMedia();
          if (!m) return false;
          var dur = isFinite(m.duration) ? m.duration : (m.currentTime + 15);
          m.currentTime = Math.min(dur, (m.currentTime || 0) + 15);
          return true;
        })();
        """.trimIndent()

    private fun buildPreviousScript(): String =
        """
        (function() {
          $FIND_MEDIA_JS
          var m = pickBestMedia();
          if (m && (m.currentTime || 0) > 5) {
            m.currentTime = Math.max(0, m.currentTime - 15);
            return true;
          }
          var btn = document.querySelector('.ytp-prev-button, button[aria-label="Previous"], button[aria-label="Anterior"]');
          if (btn) { btn.click(); return true; }
          if (m) { m.currentTime = 0; return true; }
          return false;
        })();
        """.trimIndent()

    private val ENTER_FULLSCREEN_JS: String =
        """
        (function() {
          $FIND_MEDIA_JS
          var list = [];
          collectMedia(document, list);
          var v = null;
          for (var i = 0; i < list.length; i++) {
            if (list[i].tagName === 'VIDEO' && !list[i].paused && !list[i].ended && list[i].readyState > 0) {
              v = list[i];
              break;
            }
          }
          if (!v) {
            for (var j = 0; j < list.length; j++) {
              if (list[j].tagName === 'VIDEO') {
                v = list[j];
                break;
              }
            }
          }
          if (!v) return false;
          function applyCssCinema(el) {
            var styleId = '__keel_cinema_fs';
            var existing = document.getElementById(styleId);
            if (existing && el.classList.contains('__keel_cinema_video')) {
              el.classList.remove('__keel_cinema_video');
              existing.remove();
              return true;
            }
            if (!existing) {
              var s = document.createElement('style');
              s.id = styleId;
              s.textContent =
                'html,body{overflow:hidden!important;}' +
                '.__keel_cinema_video{position:fixed!important;inset:0!important;top:0!important;left:0!important;' +
                'width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;' +
                'z-index:2147483647!important;background:oklch(0.125 0.010 240)!important;object-fit:contain!important;}';
              (document.head || document.documentElement).appendChild(s);
            }
            el.classList.add('__keel_cinema_video');
            return true;
          }
          if (v.requestFullscreen) {
            try {
              var p = v.requestFullscreen();
              if (p && p.catch) {
                p.catch(function() { applyCssCinema(v); });
              }
              return true;
            } catch (e) {
              return applyCssCinema(v);
            }
          }
          if (v.webkitEnterFullscreen) {
            try { v.webkitEnterFullscreen(); return true; } catch (e) {}
          }
          return applyCssCinema(v);
        })();
        """.trimIndent()

    private fun unescapeOuter(quoted: String): String = quoted
        .substring(1, quoted.length - 1)
        .replace("\\\"", "\"")
        .replace("\\\\", "\\")

    private fun extractBoolean(json: String, key: String): Boolean? {
        val regex = Regex("\"$key\"\\s*:\\s*(true|false)")
        val value = regex.find(json)?.groupValues?.getOrNull(1) ?: return null
        return value == "true"
    }

    private fun extractLong(json: String, key: String): Long? {
        val regex = Regex("\"$key\"\\s*:\\s*(-?\\d+)")
        return regex.find(json)?.groupValues?.getOrNull(1)?.toLongOrNull()
    }

    private fun extractString(json: String, key: String): String? {
        val regex = Regex("\"$key\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
        val escaped = regex.find(json)?.groupValues?.getOrNull(1) ?: return null
        return escaped
            .replace("\\\"", "\"")
            .replace("\\n", "\n")
            .replace("\\t", "\t")
            .replace("\\\\", "\\")
    }

    private const val MAX_SEEK_SECONDS = 300
}
