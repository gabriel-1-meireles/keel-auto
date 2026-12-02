package com.keel.auto.core.mirroring

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.core.content.ContextCompat

/**
 * Translucent Activity responsible for requesting a single-use MediaProjection consent token
 * and immediately starting MirroringForegroundService on approval.
 */
class MediaProjectionPromptActivity : Activity() {
    private var promptLaunched = false
    private var resultDispatched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MirroringConsentLauncher.cancelNotification(this)
        promptLaunched = savedInstanceState?.getBoolean(KEY_PROMPT_LAUNCHED, false) ?: false
        if (!promptLaunched) {
            launchProjectionPrompt()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_PROMPT_LAUNCHED, promptLaunched)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE_MEDIA_PROJECTION) {
            promptLaunched = false
            resultDispatched = true
            if (resultCode == RESULT_OK && data != null) {
                MirroringRuntime.markStarting()
                val startIntent = MirroringForegroundService.createStartIntent(this, resultCode, data)
                ContextCompat.startForegroundService(this, startIntent)
            } else {
                MirroringRuntime.markWaitingConsent()
            }
            finish()
        }
    }

    override fun onDestroy() {
        if (isFinishing && !resultDispatched && MirroringRuntime.sessionState.value is MirroringSessionState.Starting) {
            MirroringRuntime.markWaitingConsent()
        }
        super.onDestroy()
    }

    private fun launchProjectionPrompt() {
        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        if (projectionManager == null) {
            resultDispatched = true
            MirroringRuntime.markError(getString(R.string.mirroring_error_projection_unavailable))
            finish()
        } else {
            promptLaunched = true
            startActivityForResult(createCaptureIntent(projectionManager), REQUEST_CODE_MEDIA_PROJECTION)
        }
    }

    private fun createCaptureIntent(projectionManager: MediaProjectionManager): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val config =
                when (MirroringRuntime.preferredCaptureMode.value) {
                    MirrorCaptureMode.FULL_SCREEN -> MediaProjectionConfig.createConfigForDefaultDisplay()
                    MirrorCaptureMode.SINGLE_APP -> MediaProjectionConfig.createConfigForUserChoice()
                }
            projectionManager.createScreenCaptureIntent(config)
        } else {
            projectionManager.createScreenCaptureIntent()
        }

    private companion object {
        private const val REQUEST_CODE_MEDIA_PROJECTION = 4100
        private const val KEY_PROMPT_LAUNCHED = "keel_prompt_launched"
    }
}
