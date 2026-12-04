package com.keel.auto.feature.browser

import java.util.concurrent.atomic.AtomicInteger

/** Public immutable tab summary exposed to Android Auto and phone UI. */
data class BrowserTabSummary(
    val id: String,
    val title: String,
    val url: String,
    val isActive: Boolean,
    val isSpeedDial: Boolean = false
)

/** Internal tab metadata entry tracked by [BrowserTabManager]. */
internal data class BrowserTabRecord(
    val id: String,
    val url: String = BrowserUiState.DEFAULT_HOME_URL,
    val title: String = "",
    val isSpeedDial: Boolean = false,
    val isLoading: Boolean = false,
    val loadProgress: Int = 100,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val errorMessage: String? = null,
    val detectedStream: BrowserDetectedStream? = null,
    val detectedSubtitles: List<BrowserDetectedSubtitle> = emptyList()
)

/**
 * Pure JVM-testable manager coordinating up to [MAX_TABS] lightweight browser tabs.
 * Guarantees at least one active tab always exists (closing the last tab resets it to Speed Dial).
 */
internal class BrowserTabManager(initialUrl: String = BrowserUiState.DEFAULT_HOME_URL) {
    private val seq = AtomicInteger(1)
    private val tabs = mutableListOf(BrowserTabRecord(id = "tab-1", url = initialUrl))
    private var activeTabId: String = "tab-1"

    fun activeTab(): BrowserTabRecord = tabs.firstOrNull { it.id == activeTabId } ?: tabs.first()

    fun activeTabId(): String = activeTab().id

    fun tabCount(): Int = tabs.size

    fun summaries(): List<BrowserTabSummary> = tabs.map { tab ->
        BrowserTabSummary(
            id = tab.id,
            title = tab.title.ifBlank { if (tab.isSpeedDial) SPEED_DIAL_TITLE else tab.url },
            url = if (tab.isSpeedDial) "" else tab.url,
            isActive = tab.id == activeTabId,
            isSpeedDial = tab.isSpeedDial
        )
    }

    /** Creates and activates a new tab when under [MAX_TABS], returning the created record or `null` if full. */
    fun createTab(url: String? = null, speedDial: Boolean = url == null): BrowserTabRecord? {
        if (tabs.size >= MAX_TABS) return null
        val safeUrl = url?.let(BrowserUrlValidator::sanitizeUrl)
        val isDial = speedDial || safeUrl == null
        val id = "tab-${seq.incrementAndGet()}"
        val record =
            BrowserTabRecord(
                id = id,
                url = safeUrl ?: BrowserUiState.DEFAULT_HOME_URL,
                title = if (isDial) SPEED_DIAL_TITLE else "",
                isSpeedDial = isDial
            )
        tabs.add(record)
        activeTabId = id
        return record
    }

    /** Activates the tab matching [tabId], returning the activated record or `null` if unknown. */
    fun switchTab(tabId: String): BrowserTabRecord? {
        val target = tabs.firstOrNull { it.id == tabId } ?: return null
        activeTabId = target.id
        return target
    }

    /**
     * Closes [tabId] (returning the closed tab id + new active tab).
     * When closing the sole remaining tab, resets it to Speed Dial instead of leaving zero tabs.
     */
    fun closeTab(tabId: String): Pair<String, BrowserTabRecord>? {
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index < 0) return null
        val nextActive =
            if (tabs.size == 1) {
                val reset =
                    BrowserTabRecord(
                        id = tabs[0].id,
                        url = BrowserUiState.DEFAULT_HOME_URL,
                        title = SPEED_DIAL_TITLE,
                        isSpeedDial = true
                    )
                tabs[0] = reset
                activeTabId = reset.id
                reset
            } else {
                tabs.removeAt(index)
                if (activeTabId == tabId) {
                    val nextIdx = (index - 1).coerceAtLeast(0).coerceAtMost(tabs.lastIndex)
                    activeTabId = tabs[nextIdx].id
                }
                activeTab()
            }
        return tabId to nextActive
    }

    /** Updates the record for [tabId] (defaulting to active tab) and returns the updated record. */
    fun updateTab(tabId: String = activeTabId, transform: (BrowserTabRecord) -> BrowserTabRecord): BrowserTabRecord {
        val index = tabs.indexOfFirst { it.id == tabId }
        return if (index >= 0) {
            val updated = transform(tabs[index])
            tabs[index] = updated
            updated
        } else {
            activeTab()
        }
    }

    companion object {
        const val MAX_TABS = 4
        const val SPEED_DIAL_TITLE = "Início"
    }
}
