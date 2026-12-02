package com.keel.auto.feature.mediaplayer

/** Application-level provider sharing a single [MediaPlayerController] across app UI and [KeelMediaLibraryService]. */
interface MediaPlayerControllerProvider {
    fun provideMediaPlayerController(): MediaPlayerController
}

/**
 * Process-wide registry so [KeelMediaLibraryService] and `:app` share the active [MediaPlayerController].
 */
object MediaPlayerRuntime {
    private val lock = Any()

    @Volatile
    private var activeController: MediaPlayerController? = null

    fun registerController(controller: MediaPlayerController?) {
        synchronized(lock) {
            activeController = controller
        }
    }

    fun getController(): MediaPlayerController? = activeController
}
