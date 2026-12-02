package com.keel.auto.feature.browser

import java.net.URI
import java.net.URISyntaxException

/**
 * Pure Kotlin generator for the local car-friendly Speed Dial home page rendered via
 * `WebView.loadDataWithBaseURL` using `DESIGN.md` OKLCH dark/light tokens, large touch targets,
 * keyboard/rotary `:focus-visible` rings, and strict HTML escaping (zero external network assets).
 */
internal object BrowserSpeedDialHtml {
    const val BASE_URL: String = "https://home.keel.local/"
    private const val MAX_RECENT_TILES = 6

    /** Builds a responsive dark or light HTML document for [bookmarks], [history], and [searchEngine]. */
    fun buildHtml(
        bookmarks: List<BrowserBookmark>,
        history: List<BrowserHistoryEntry>,
        searchEngine: BrowserSearchEngine,
        isDarkMode: Boolean
    ): String {
        val bookmarkUrls = bookmarks.map { it.url.trimEnd('/') }.toSet()
        val recents =
            history
                .filterNot { it.url.trimEnd('/') in bookmarkUrls }
                .take(MAX_RECENT_TILES)
        val themeCss = if (isDarkMode) DARK_TOKENS_CSS else LIGHT_TOKENS_CSS
        val searchActionJs = WebInputBridge.quoteJsString(searchEngine.searchUrlPrefix)
        val engineName = escapeHtml(searchEngine.displayName)
        return buildString(capacity = 4096) {
            append("<!DOCTYPE html><html lang=\"pt\"><head><meta charset=\"utf-8\">")
            append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
            append("<title>Keel Auto — Início</title><style>")
            append(themeCss)
            append(BASE_LAYOUT_CSS)
            append("</style></head><body><main class=\"wrap\">")
            append("<header class=\"hero\"><div class=\"brand\">KEEL AUTO</div>")
            append("<form class=\"search\" onsubmit=\"return keelSearch(event)\">")
            append("<input id=\"q\" type=\"search\" autocomplete=\"off\" placeholder=\"Pesquisar em ")
            append(engineName)
            append(" ou escrever URL...\" />")
            append("<button type=\"submit\">Ir</button></form></header>")
            append("<section class=\"sec\"><h2>Favoritos</h2>")
            if (bookmarks.isEmpty()) {
                append("<p class=\"empty\">Sem favoritos guardados. Pesquise acima ou adicione no telemóvel.</p>")
            } else {
                append("<div class=\"grid\">")
                bookmarks.forEach { bm -> appendTile(this, bm.title, bm.url) }
                append("</div>")
            }
            append("</section>")
            if (recents.isNotEmpty()) {
                append("<section class=\"sec\"><h2>Recentes</h2><div class=\"grid\">")
                recents.forEach { entry -> appendTile(this, entry.title.ifBlank { entry.url }, entry.url) }
                append("</div></section>")
            }
            append("</main><script>")
            append("var KEEL_SEARCH_PREFIX=").append(searchActionJs).append(";")
            append("var KEEL_BLOCKED_SCHEME=/^(javascript|vbscript|data|file|content|about|blob|intent|ftp|ws|wss):/i;")
            append("function keelSearch(e){e.preventDefault();var v=(document.getElementById('q').value||'').trim();")
            append("if(!v||KEEL_BLOCKED_SCHEME.test(v))return false;")
            append("var hasSpace=/\\s/.test(v);")
            append("if(!hasSpace&&(v.indexOf('://')>0||v.indexOf('.')>0)){")
            append("var candidate=v.indexOf('://')>0?v:'https://'+v;")
            append("try{var u=new URL(candidate);")
            append("if(u.protocol==='http:'||u.protocol==='https:'){window.location.assign(u.href);}")
            append("}catch(_e){}return false;}")
            append("window.location.assign(KEEL_SEARCH_PREFIX+encodeURIComponent(v));return false;}")
            append("</script></body></html>")
        }
    }

    /** Escapes HTML special characters to prevent markup/script injection in tile titles or URLs. */
    fun escapeHtml(raw: String): String = buildString(raw.length) {
        raw.forEach { ch ->
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    private fun appendTile(out: StringBuilder, title: String, url: String) {
        val safeUrl = BrowserUrlValidator.sanitizeUrl(url) ?: return
        val host = extractHostLabel(safeUrl)
        val badge = host.firstOrNull()?.uppercaseChar()?.toString() ?: "W"
        out.append("<a class=\"tile\" href=\"").append(escapeHtml(safeUrl)).append("\">")
        out.append("<span class=\"badge\">").append(escapeHtml(badge)).append("</span>")
        out.append("<span class=\"meta\"><span class=\"t\">").append(escapeHtml(title.ifBlank { host }))
        out.append("</span><span class=\"u\">").append(escapeHtml(host)).append("</span></span></a>")
    }

    private fun extractHostLabel(url: String): String = try {
        URI(url).host?.removePrefix("www.")?.ifBlank { url } ?: url
    } catch (_: URISyntaxException) {
        url
    }

    private const val DARK_TOKENS_CSS =
        ":root{--bg:oklch(0.125 0.010 240);--surface:oklch(0.168 0.012 240);" +
            "--badge-bg:oklch(0.212 0.014 240);--fg:oklch(0.955 0.006 240);" +
            "--fg-muted:oklch(0.675 0.014 240);--border:oklch(0.255 0.014 240);" +
            "--border-control:oklch(0.580 0.016 240);--ring-focus:oklch(0.740 0.105 192);" +
            "--accent:oklch(0.740 0.105 192);--accent-fg:oklch(0.135 0.014 240);}"

    private const val LIGHT_TOKENS_CSS =
        ":root{--bg:oklch(0.978 0.004 240);--surface:oklch(0.995 0.002 240);" +
            "--badge-bg:oklch(0.952 0.006 240);--fg:oklch(0.175 0.016 240);" +
            "--fg-muted:oklch(0.465 0.015 240);--border:oklch(0.895 0.008 240);" +
            "--border-control:oklch(0.570 0.015 240);--ring-focus:oklch(0.485 0.080 195);" +
            "--accent:oklch(0.485 0.080 195);--accent-fg:oklch(0.990 0.003 240);}"

    private const val BASE_LAYOUT_CSS =
        "*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--fg);" +
            "font-family:'IBM Plex Sans',system-ui,-apple-system,sans-serif;padding:24px 28px;}" +
            ".wrap{max-width:1680px;margin:0 auto;display:flex;flex-direction:column;gap:22px;}" +
            ".hero{display:flex;flex-wrap:wrap;align-items:center;gap:16px;}" +
            ".brand{font-weight:700;letter-spacing:0.12em;font-size:14px;color:var(--accent);}" +
            ".search{flex:1;min-width:260px;display:flex;gap:10px;}" +
            ".search input{flex:1;min-height:54px;padding:0 18px;border-radius:10px;" +
            "border:1px solid var(--border-control);background:var(--surface);color:var(--fg);font-size:18px;}" +
            ".search button{min-height:54px;min-width:86px;padding:0 22px;border-radius:10px;border:none;" +
            "background:var(--accent);color:var(--accent-fg);font-size:17px;font-weight:700;}" +
            ".search input:focus-visible,.search button:focus-visible,.tile:focus-visible{" +
            "outline:2px solid var(--ring-focus);outline-offset:2px;}" +
            ".sec h2{margin:0 0 12px 0;font-size:13px;letter-spacing:0.08em;" +
            "text-transform:uppercase;color:var(--fg-muted);}" +
            ".empty{margin:0;max-width:66ch;font-size:15px;color:var(--fg-muted);}" +
            ".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(230px,1fr));gap:14px;}" +
            ".tile{display:flex;align-items:center;gap:14px;min-height:72px;padding:14px 16px;border-radius:10px;" +
            "background:var(--surface);border:1px solid var(--border);color:var(--fg);text-decoration:none;}" +
            ".badge{width:40px;height:40px;border-radius:8px;background:var(--badge-bg);color:var(--accent);" +
            "display:flex;align-items:center;justify-content:center;font-weight:700;font-size:18px;flex-shrink:0;}" +
            ".meta{display:flex;flex-direction:column;min-width:0;}" +
            ".t{font-size:16px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}" +
            ".u{font-size:13px;color:var(--fg-muted);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}"
}
