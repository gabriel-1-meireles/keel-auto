package com.keel.auto.feature.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Thread-safe coordinator encapsulating persisted bookmark mutations (add, update, reorder,
 * remove, export, and sanitized JSON import) for [OffscreenBrowserController].
 */
internal class BrowserBookmarksCoordinator(
    private val bookmarksStore: BrowserBookmarksStore,
    private val uiState: MutableStateFlow<BrowserUiState>,
    private val isHydrationPending: () -> Boolean,
    private val onBookmarksChanged: () -> Unit,
    private val lock: Any = Any()
) {

    @Volatile
    private var mutated = false

    fun applyHydrated(initialBookmarks: List<BrowserBookmark>) {
        synchronized(lock) {
            if (!mutated) {
                uiState.update { it.copy(bookmarks = initialBookmarks) }
            }
        }
    }

    fun addBookmark(title: String, url: String): Boolean {
        val safeUrl = BrowserUrlValidator.sanitizeUrl(url) ?: return false
        val safeTitle = title.trim().ifEmpty { safeUrl }
        synchronized(lock) {
            val current = currentUnlocked()
            mutated = true
            val existing = current.firstOrNull { it.url == safeUrl }
            val id = existing?.id ?: generateBookmarkId(safeUrl, current)
            val entry = BrowserBookmark(id = id, title = safeTitle, url = safeUrl)
            val updated = current.filterNot { it.id == id } + entry
            val persisted = persistBookmarks(bookmarksStore, updated)
            uiState.update { it.copy(bookmarks = persisted) }
        }
        onBookmarksChanged()
        return true
    }

    fun updateBookmark(bookmarkId: String, title: String, url: String): Boolean {
        val safeUrl = BrowserUrlValidator.sanitizeUrl(url)
        val trimmedId = bookmarkId.trim()
        if (safeUrl == null || trimmedId.isEmpty()) return false
        val safeTitle = title.trim().ifEmpty { safeUrl }
        var updatedAny = false
        synchronized(lock) {
            val current = currentUnlocked()
            mutated = true
            if (current.any { it.id == trimmedId }) {
                val updated =
                    current.map { item ->
                        if (item.id == trimmedId) item.copy(title = safeTitle, url = safeUrl) else item
                    }
                val persisted = persistBookmarks(bookmarksStore, updated)
                uiState.update { it.copy(bookmarks = persisted) }
                updatedAny = true
            }
        }
        if (updatedAny) onBookmarksChanged()
        return updatedAny
    }

    fun moveBookmark(bookmarkId: String, delta: Int): Boolean {
        if (delta == 0) return false
        var moved = false
        synchronized(lock) {
            val current = currentUnlocked().toMutableList()
            val index = current.indexOfFirst { it.id == bookmarkId }
            val targetIndex = index + delta
            if (index >= 0 && targetIndex in current.indices) {
                mutated = true
                val item = current.removeAt(index)
                current.add(targetIndex, item)
                val persisted = persistBookmarks(bookmarksStore, current)
                uiState.update { it.copy(bookmarks = persisted) }
                moved = true
            }
        }
        if (moved) onBookmarksChanged()
        return moved
    }

    fun removeBookmark(bookmarkId: String): Boolean {
        val trimmedId = bookmarkId.trim()
        var removed = false
        if (trimmedId.isNotEmpty()) {
            synchronized(lock) {
                val current = currentUnlocked()
                mutated = true
                if (current.any { it.id == trimmedId }) {
                    val updated = current.filterNot { it.id == trimmedId }
                    val persisted = persistBookmarks(bookmarksStore, updated)
                    uiState.update { it.copy(bookmarks = persisted) }
                    removed = true
                }
            }
        }
        if (removed) onBookmarksChanged()
        return removed
    }

    fun exportJson(): String = BrowserBookmarksCodec.encode(uiState.value.bookmarks)

    fun importJson(rawJson: String): Int {
        val decoded = BrowserBookmarksCodec.decode(rawJson) ?: return -1
        var addedCount = 0
        if (decoded.isNotEmpty()) {
            synchronized(lock) {
                val current = currentUnlocked().toMutableList()
                mutated = true
                val existingUrls = current.map { it.url }.toMutableSet()
                decoded.forEach { item ->
                    if (current.size < BrowserBookmarksCodec.MAX_BOOKMARKS && existingUrls.add(item.url)) {
                        val uniqueId = generateBookmarkId(item.url, current)
                        current.add(item.copy(id = uniqueId))
                        addedCount += 1
                    }
                }
                val persisted = persistBookmarks(bookmarksStore, current)
                uiState.update { it.copy(bookmarks = persisted) }
            }
            if (addedCount > 0) onBookmarksChanged()
        }
        return addedCount
    }

    private fun currentUnlocked(): List<BrowserBookmark> = if (isHydrationPending() && !mutated) {
        loadInitialBookmarksFromStore(bookmarksStore)
    } else {
        uiState.value.bookmarks
    }
}
