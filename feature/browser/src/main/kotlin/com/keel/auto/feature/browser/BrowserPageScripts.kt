package com.keel.auto.feature.browser

/**
 * Pure JVM-testable user-agent normalization and lightweight page-enhancement scripts
 * (`target="_blank"` same-tab redirector and GDPR/cookie-banner CSS hider) that preserve
 * `INV-BRW-01` and `INV-BRW-03` (`setSupportMultipleWindows(false)`).
 */
internal object BrowserUserAgentPolicy {
    private val wvTokenRegex = Regex(";\\s*wv\\b", RegexOption.IGNORE_CASE)
    private val versionTokenRegex = Regex("\\s*Version/[\\d.]+", RegexOption.IGNORE_CASE)

    /**
     * Strips WebView-only `; wv` and `Version/x.y` markers from the default Android WebView
     * user-agent so OAuth / Google / YouTube login flows work reliably in mobile mode.
     */
    fun normalizeMobileUserAgent(rawUserAgent: String?): String? {
        val trimmed = rawUserAgent?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return trimmed
            .replace(wvTokenRegex, "")
            .replace(versionTokenRegex, "")
            .replace("  ", " ")
            .trim()
    }
}

internal object BrowserPageScripts {
    /**
     * Redirects `<a target="_blank">` clicks and `window.open(url)` calls into the current tab
     * via `window.location.assign(...)`, strictly permitting only `http:` and `https:` URLs
     * so `shouldOverrideUrlLoading` + `BrowserUrlValidator` always validate the navigation.
     */
    const val SAME_TAB_LINK_BRIDGE_JS: String =
        "(function(){" +
            "if(window.__keelSameTabBridge)return;" +
            "window.__keelSameTabBridge=true;" +
            "function safeHttp(raw){" +
            "if(!raw)return null;" +
            "try{var u=new URL(String(raw),window.location.href);" +
            "if(u.protocol==='http:'||u.protocol==='https:')return u.href;}catch(e){}" +
            "return null;}" +
            "document.addEventListener('click',function(ev){" +
            "if(ev.defaultPrevented)return;" +
            "var node=ev.target;" +
            "while(node&&node.tagName!=='A'){node=node.parentElement;}" +
            "if(!node||!node.href)return;" +
            "var t=(node.getAttribute('target')||'').toLowerCase();" +
            "if(t==='_blank'||t==='_new'){" +
            "var targetUrl=safeHttp(node.href);" +
            "if(targetUrl){ev.preventDefault();window.location.assign(targetUrl);}" +
            "}" +
            "},true);" +
            "window.open=function(url){" +
            "var targetUrl=safeHttp(url);" +
            "if(targetUrl){window.location.assign(targetUrl);}" +
            "return null;" +
            "};" +
            "})();"
}

internal object BrowserCookieBannerCss {
    private const val STYLE_ELEMENT_ID = "__keel_cookie_banner_crusher"
    private const val UNLOCK_STYLE_ELEMENT_ID = "__keel_cookie_scroll_unlock"
    private const val UNLOCK_BODY_POS_ATTR = "data-keel-prev-pos"

    private val SELECTORS: List<String> =
        listOf(
            "#onetrust-consent-sdk",
            "#onetrust-banner-sdk",
            ".onetrust-pc-dark-filter",
            "#CybotCookiebotDialog",
            "#CybotCookiebotDialogBodyUnderlay",
            ".qc-cmp2-container",
            "#qc-cmp2-main",
            "[id^='sp_message_container_']",
            ".didomi-popup-container",
            "#didomi-host",
            "#truste-consent-track",
            ".truste_overlay",
            ".truste_box_overlay",
            ".cky-consent-container",
            ".cky-overlay",
            ".klaro .cookie-notice",
            ".klaro .cookie-modal",
            "#cookie-law-info-bar",
            "#cmplz-cookiebanner-container",
            ".fc-consent-root",
            ".cc-window",
            "#usercentrics-root"
        )

    private val COMBINED_SELECTOR: String = SELECTORS.joinToString(",")

    /** Pure CSS rules hiding common CMP/GDPR cookie banners without mutating global page scroll. */
    val CSS_RULES: String =
        "$COMBINED_SELECTOR{display:none!important;visibility:hidden!important;pointer-events:none!important;}"

    private const val SCROLL_UNLOCK_CSS: String = "html,body{overflow:auto!important;}"

    /**
     * JavaScript payload injecting [CSS_RULES] idempotently into `<head>` and conditionally
     * restoring document scroll only when a known CMP banner selector is actually present in the DOM.
     */
    val INJECT_JS: String =
        "(function(){" +
            "var head=document.head||document.documentElement;" +
            "if(!document.getElementById('$STYLE_ELEMENT_ID')){" +
            "var s=document.createElement('style');" +
            "s.id='$STYLE_ELEMENT_ID';" +
            "s.type='text/css';" +
            "s.textContent=" + WebInputBridge.quoteJsString(CSS_RULES) + ";" +
            "head.appendChild(s);" +
            "}" +
            "var cmp=document.querySelector(" + WebInputBridge.quoteJsString(COMBINED_SELECTOR) + ");" +
            "if(cmp){" +
            "if(!document.getElementById('$UNLOCK_STYLE_ELEMENT_ID')){" +
            "var u=document.createElement('style');" +
            "u.id='$UNLOCK_STYLE_ELEMENT_ID';" +
            "u.type='text/css';" +
            "u.textContent=" + WebInputBridge.quoteJsString(SCROLL_UNLOCK_CSS) + ";" +
            "head.appendChild(u);" +
            "}" +
            "if(document.body&&window.getComputedStyle(document.body).position==='fixed'){" +
            "if(!document.body.hasAttribute('$UNLOCK_BODY_POS_ATTR')){" +
            "document.body.setAttribute('$UNLOCK_BODY_POS_ATTR',document.body.style.position||'');" +
            "}" +
            "document.body.style.position='static';" +
            "}" +
            "}" +
            "})();"

    /** JavaScript payload removing the injected cookie-banner styles when disabled/allowlisted. */
    val REMOVE_JS: String =
        "(function(){" +
            "var el=document.getElementById('$STYLE_ELEMENT_ID');" +
            "if(el&&el.parentNode)el.parentNode.removeChild(el);" +
            "var u=document.getElementById('$UNLOCK_STYLE_ELEMENT_ID');" +
            "if(u&&u.parentNode)u.parentNode.removeChild(u);" +
            "if(document.body&&document.body.hasAttribute('$UNLOCK_BODY_POS_ATTR')){" +
            "document.body.style.position=document.body.getAttribute('$UNLOCK_BODY_POS_ATTR')||'';" +
            "document.body.removeAttribute('$UNLOCK_BODY_POS_ATTR');" +
            "}" +
            "})();"
}
