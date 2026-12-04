package com.keel.auto.feature.browser

/**
 * Lightweight, non-destructive JS hook that observes `fetch` and `XMLHttpRequest` responses
 * for HLS (`#EXTM3U` / `mpegurl`) and DASH (`<MPD` / `dash+xml`) manifests served behind
 * extensionless proxy endpoints (e.g. `/api/proxy/...`, `/hls/...`).
 *
 * Security & performance guardrails:
 * - Read-only: never modifies requests, headers, or responses.
 * - Size-capped (`<= 512 KB`) and static-asset filtered so binary segments (`.ts`, `.m4s`)
 *   and large files are never cloned or inspected.
 * - One-way bridge: native side strictly validates URLs via [BrowserStreamDetector.detectFromContentSniffer].
 */
internal object WebStreamSnifferBridge {
    const val JS_BRIDGE_NAME: String = "KeelStreamBridge"

    val INSTALL_SNIFFER_JS: String =
        """
        (function() {
          if (window.__keelStreamSnifferInstalled) return;
          window.__keelStreamSnifferInstalled = true;
          var IGNORED_RE = /\.(js|mjs|css|svg|woff2?|ttf|otf|ts|m4s|map)(\?|$)/i;
          var MAX_INSPECT_BYTES = 524288;
          function resolveAbs(u) {
            try { return new URL(String(u || ''), window.location.href).href; } catch (_) { return ''; }
          }
          function report(url, mime, isMaster) {
            try {
              var b = window.$JS_BRIDGE_NAME;
              if (b && typeof b.onStreamDetected === 'function' && /^https?:\/\//i.test(url)) {
                b.onStreamDetected(url, mime, Boolean(isMaster));
              }
            } catch (_) {}
          }
          function reportSubtitle(url, mime, lang, label, isDefault) {
            try {
              var b = window.$JS_BRIDGE_NAME;
              if (b && typeof b.onSubtitleDetected === 'function' && /^https?:\/\//i.test(url)) {
                b.onSubtitleDetected(url, mime || '', lang || '', label || '', Boolean(isDefault));
              }
            } catch (_) {}
          }
          function inspectText(url, text) {
            if (!text || text.length < 4) return;
            var head = text.slice(0, 4096).trimStart();
            if (head.indexOf('#EXTM3U') === 0) {
              var isMaster = head.indexOf('#EXT-X-STREAM-INF') !== -1;
              report(url, 'application/x-mpegURL', isMaster);
            } else if (head.indexOf('<MPD') === 0 || (head.indexOf('<?xml') === 0 && head.indexOf('<MPD') !== -1)) {
              report(url, 'application/dash+xml', true);
            } else if (head.indexOf('WEBVTT') === 0) {
              reportSubtitle(url, 'text/vtt', '', '', false);
            } else if (/^\d+\r?\n\d{2}:\d{2}:\d{2},\d{3}\s+-->/.test(head)) {
              reportSubtitle(url, 'application/x-subrip', '', '', false);
            }
          }
          function maybeCheckContentType(url, ct) {
            var low = String(ct || '').toLowerCase();
            if (low.indexOf('mpegurl') !== -1) {
              report(url, 'application/x-mpegURL', false);
              return true;
            }
            if (low.indexOf('dash+xml') !== -1) {
              report(url, 'application/dash+xml', true);
              return true;
            }
            if (low.indexOf('text/vtt') !== -1) {
              reportSubtitle(url, 'text/vtt', '', '', false);
              return true;
            }
            if (low.indexOf('subrip') !== -1 || low.indexOf('text/srt') !== -1) {
              reportSubtitle(url, 'application/x-subrip', '', '', false);
              return true;
            }
            return false;
          }
          if (typeof window.fetch === 'function') {
            var origFetch = window.fetch;
            window.fetch = function(input, init) {
              var reqUrl = resolveAbs(typeof input === 'string' ? input : (input && input.url));
              var p = origFetch.apply(this, arguments);
              try {
                if (reqUrl && !IGNORED_RE.test(reqUrl)) {
                  p.then(function(res) {
                    try {
                      if (!res || !res.ok) return;
                      var finalUrl = resolveAbs(res.url || reqUrl);
                      if (!finalUrl || IGNORED_RE.test(finalUrl)) return;
                      var ct = (res.headers && res.headers.get('content-type')) || '';
                      var len = parseInt((res.headers && res.headers.get('content-length')) || '', 10);
                      if (len > MAX_INSPECT_BYTES) return;
                      var lowCt = ct.toLowerCase();
                      var skipCt = lowCt.indexOf('javascript') !== -1 || lowCt.indexOf('text/css') !== -1 ||
                        lowCt.indexOf('font/') !== -1 || lowCt.indexOf('audio/') !== -1 ||
                        lowCt.indexOf('video/') !== -1;
                      if (skipCt) {
                        maybeCheckContentType(finalUrl, ct);
                        return;
                      }
                      var cloned = res.clone();
                      if (cloned.body && typeof cloned.body.getReader === 'function') {
                        var reader = cloned.body.getReader();
                        var out = '';
                        function pump() {
                          return reader.read().then(function(step) {
                            if (step && step.value && step.value.length) {
                              var chunk = step.value;
                              var take = Math.min(chunk.length, 4096 - out.length);
                              for (var i = 0; i < take; i++) out += String.fromCharCode(chunk[i]);
                            }
                            if (!step || step.done || out.length >= 4096) {
                              try { reader.cancel(); } catch (_) {}
                              inspectText(finalUrl, out);
                              return;
                            }
                            return pump();
                          }).catch(function() { try { reader.cancel(); } catch (_) {} });
                        }
                        pump();
                      } else if (len > 0 && len <= MAX_INSPECT_BYTES) {
                        cloned.text().then(function(t) { inspectText(finalUrl, t); }).catch(function() {});
                      } else {
                        maybeCheckContentType(finalUrl, ct);
                      }
                    } catch (_) {}
                  }).catch(function() {});
                }
              } catch (_) {}
              return p;
            };
          }
          if (window.XMLHttpRequest && XMLHttpRequest.prototype) {
            var origOpen = XMLHttpRequest.prototype.open;
            var origSend = XMLHttpRequest.prototype.send;
            XMLHttpRequest.prototype.open = function(method, url) {
              try { this.__keelUrl = resolveAbs(url); } catch (_) {}
              return origOpen.apply(this, arguments);
            };
            XMLHttpRequest.prototype.send = function() {
              try {
                var xhr = this;
                if (xhr.__keelUrl && !IGNORED_RE.test(xhr.__keelUrl) && !xhr.__keelHooked) {
                  xhr.__keelHooked = true;
                  xhr.addEventListener('load', function() {
                    try {
                      if (xhr.status < 200 || xhr.status >= 300) return;
                      var finalUrl = resolveAbs(xhr.responseURL || xhr.__keelUrl);
                      if (!finalUrl || IGNORED_RE.test(finalUrl)) return;
                      var ct = xhr.getResponseHeader('content-type') || '';
                      if (xhr.responseType === '' || xhr.responseType === 'text') {
                        var txt = xhr.responseText;
                        if (txt && txt.length <= MAX_INSPECT_BYTES) {
                          inspectText(finalUrl, txt);
                        } else {
                          maybeCheckContentType(finalUrl, ct);
                        }
                      } else if (xhr.responseType === 'arraybuffer' && xhr.response &&
                          xhr.response.byteLength > 0 && xhr.response.byteLength <= MAX_INSPECT_BYTES) {
                        var bytes = new Uint8Array(xhr.response, 0, Math.min(4096, xhr.response.byteLength));
                        var decoded = '';
                        for (var i = 0; i < bytes.length; i++) decoded += String.fromCharCode(bytes[i]);
                        inspectText(finalUrl, decoded);
                      } else {
                        maybeCheckContentType(finalUrl, ct);
                      }
                    } catch (_) {}
                  });
                }
              } catch (_) {}
              return origSend.apply(this, arguments);
            };
          }
          function collectTracks(videoEl) {
            try {
              var tracks = videoEl.querySelectorAll('track');
              for (var t = 0; t < tracks.length; t++) {
                var tr = tracks[t];
                var kind = String(tr.kind || '').toLowerCase();
                if (kind && kind !== 'subtitles' && kind !== 'captions') continue;
                var src = resolveAbs(tr.src || tr.getAttribute('src'));
                if (src && /^https?:\/\//i.test(src)) {
                  var low = src.toLowerCase();
                  var mime = low.indexOf('.srt') !== -1 ? 'application/x-subrip' : 'text/vtt';
                  reportSubtitle(src, mime, tr.srclang || '', tr.label || '', Boolean(tr.default));
                }
              }
            } catch (_) {}
          }
          function checkVideoEl(el) {
            try {
              if (!el || el.tagName !== 'VIDEO') return;
              collectTracks(el);
              var src = resolveAbs(el.currentSrc || el.src);
              if (!src || !/^https?:\/\//i.test(src) || IGNORED_RE.test(src)) return;
              if (el.readyState >= 1 || (isFinite(el.duration) && el.duration > 0)) {
                var low = src.toLowerCase();
                var mime = (low.indexOf('.m3u8') !== -1 || low.indexOf('%2em3u8') !== -1)
                  ? 'application/x-mpegURL'
                  : ((low.indexOf('.mpd') !== -1 || low.indexOf('%2empd') !== -1)
                    ? 'application/dash+xml'
                    : 'video/*');
                report(src, mime, mime === 'application/x-mpegURL' || mime === 'application/dash+xml');
              }
            } catch (_) {}
          }
          document.addEventListener('loadedmetadata', function(e) { checkVideoEl(e.target); }, true);
          document.addEventListener('play', function(e) { checkVideoEl(e.target); }, true);
          document.addEventListener('playing', function(e) { checkVideoEl(e.target); }, true);
          var existingVideos = document.querySelectorAll('video');
          for (var k = 0; k < existingVideos.length; k++) checkVideoEl(existingVideos[k]);
        })();
        """.trimIndent()
}
