package com.keel.auto.core.mirroring

import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground service (mediaProjection) owning the active single-use MediaProjection session,
 * VirtualDisplayController lifecycle, thermal/lock monitors, and privacy/dimmer quick actions.
 */
@Suppress("TooManyFunctions")
class MirroringForegroundService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stopping = AtomicBoolean(false)

    private var virtualDisplayController: VirtualDisplayController? = null
    private var mediaProjection: MediaProjection? = null
    private var thermalListenerRegistered = false
    private var screenLockReceiverRegistered = false

    private val pausedIdleAutoStopRunnable = Runnable {
        Log.i(TAG, "Paused capture idle timeout reached; stopping mirroring session.")
        stopMirroring()
    }

    private val thermalListener =
        PowerManager.OnThermalStatusChangedListener { status ->
            val previous = MirroringRuntime.thermalLevel.value
            val next = mapThermalStatus(status)
            MirroringRuntime.setThermalLevel(next)
            val crossedModerateBoundary =
                (previous == MirrorThermalLevel.MODERATE_OR_HIGHER) !=
                    (next == MirrorThermalLevel.MODERATE_OR_HIGHER)
            if (crossedModerateBoundary) {
                virtualDisplayController?.refreshCaptureSize()
            }
        }

    private val screenLockReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> MirroringRuntime.setDeviceLocked(true)
                    Intent.ACTION_USER_PRESENT -> MirroringRuntime.setDeviceLocked(false)
                }
            }
        }

    private val projectionCallback =
        object : MediaProjection.Callback() {
            override fun onStop() {
                handleProjectionStopped()
            }

            override fun onCapturedContentResize(width: Int, height: Int) {
                virtualDisplayController?.onCapturedContentResize(width, height)
            }

            override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
                MirroringRuntime.setCapturedContentVisible(isVisible)
            }
        }

    override fun onCreate() {
        super.onCreate()
        virtualDisplayController = VirtualDisplayController(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStartIntent(intent)
            ACTION_STOP -> stopMirroring()
            ACTION_TOGGLE_PRIVACY -> handleTogglePrivacy()
            ACTION_TOGGLE_DIMMER -> MirroringRuntime.requestDimmerToggle()
            else -> {
                if (mediaProjection == null) {
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        val hadActiveProjection = mediaProjection != null
        MirroringRuntime.registerStopHandler(null)
        teardownProjection(transitionToWaitingConsent = hadActiveProjection)
        virtualDisplayController = null
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun handleStartIntent(intent: Intent) {
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val resultData = IntentCompat.getParcelableExtra(intent, EXTRA_RESULT_DATA, Intent::class.java)
        if (resultCode != Activity.RESULT_OK || resultData == null) {
            Log.w(TAG, "Missing valid MediaProjection consent result; stopping service.")
            MirroringRuntime.markWaitingConsent()
            stopSelf()
        } else {
            startProjectionSession(resultCode, resultData)
        }
    }

    private fun handleTogglePrivacy() {
        MirroringRuntime.togglePrivacyCurtain()
        if (mediaProjection != null) {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildActiveNotification())
        }
    }

    private fun startProjectionSession(resultCode: Int, resultData: Intent) {
        stopping.set(false)
        teardownProjection(transitionToWaitingConsent = false)

        ensureNotificationChannel()
        val notification = buildActiveNotification()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )

        val projection = acquireMediaProjection(resultCode, resultData)
        if (projection == null) {
            failStart(getString(R.string.mirroring_error_projection_unavailable))
            return
        }

        mediaProjection = projection
        projection.registerCallback(projectionCallback, mainHandler)
        MirroringRuntime.registerStopHandler { stopMirroring() }
        registerSystemMonitors()

        val controller =
            virtualDisplayController ?: VirtualDisplayController(this).also {
                virtualDisplayController = it
            }
        MirroringRuntime.captureBinding =
            MirrorCaptureBinding(
                onPause = {
                    controller.pauseOutput()
                    mainHandler.removeCallbacks(pausedIdleAutoStopRunnable)
                    mainHandler.postDelayed(pausedIdleAutoStopRunnable, PAUSED_IDLE_AUTO_STOP_MS)
                },
                onResume = {
                    mainHandler.removeCallbacks(pausedIdleAutoStopRunnable)
                    controller.resumeOutput()
                },
                onRefreshCaptureSize = {
                    mainHandler.post { controller.refreshCaptureSize() }
                }
            )
        val captureSize = controller.start(projection)
        if (captureSize == null) {
            failStart(getString(R.string.mirroring_error_surface_unavailable))
        } else {
            MirroringRuntime.markActive(captureSize.width, captureSize.height)
        }
    }

    private fun acquireMediaProjection(resultCode: Int, resultData: Intent): MediaProjection? {
        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        return try {
            projectionManager?.getMediaProjection(resultCode, resultData)
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException acquiring MediaProjection", e)
            null
        } catch (e: IllegalStateException) {
            Log.e(TAG, "IllegalStateException acquiring MediaProjection", e)
            null
        }
    }

    private fun failStart(errorMessage: String) {
        MirroringRuntime.markError(errorMessage)
        teardownProjection(transitionToWaitingConsent = false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopMirroring() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { stopMirroring() }
            return
        }
        if (stopping.compareAndSet(false, true)) {
            teardownProjection(transitionToWaitingConsent = true)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun handleProjectionStopped() {
        if (stopping.compareAndSet(false, true)) {
            teardownProjection(transitionToWaitingConsent = true)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun teardownProjection(transitionToWaitingConsent: Boolean) {
        mainHandler.removeCallbacks(pausedIdleAutoStopRunnable)
        unregisterSystemMonitors()
        MirroringRuntime.registerStopHandler(null)
        MirroringRuntime.captureBinding = null
        val activeProjection = mediaProjection
        mediaProjection = null
        if (activeProjection != null) {
            try {
                activeProjection.unregisterCallback(projectionCallback)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Failed to unregister MediaProjection callback cleanly", e)
            }
            try {
                activeProjection.stop()
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Failed to stop MediaProjection cleanly", e)
            }
        }
        virtualDisplayController?.release()
        if (transitionToWaitingConsent) {
            MirroringRuntime.markWaitingConsent()
        }
    }

    private fun registerSystemMonitors() {
        val powerManager = getSystemService(PowerManager::class.java)
        if (powerManager != null && !thermalListenerRegistered) {
            runCatching {
                powerManager.addThermalStatusListener(mainExecutor, thermalListener)
                thermalListenerRegistered = true
                MirroringRuntime.setThermalLevel(mapThermalStatus(powerManager.currentThermalStatus))
            }.onFailure { error -> Log.w(TAG, "Failed to register thermal status listener", error) }
        }

        val keyguardManager = getSystemService(KeyguardManager::class.java)
        MirroringRuntime.setDeviceLocked(keyguardManager?.isKeyguardLocked == true)
        if (!screenLockReceiverRegistered) {
            val filter =
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_USER_PRESENT)
                }
            runCatching {
                ContextCompat.registerReceiver(
                    this,
                    screenLockReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                screenLockReceiverRegistered = true
            }.onFailure { error -> Log.w(TAG, "Failed to register screen lock receiver", error) }
        }
    }

    private fun mapThermalStatus(status: Int): MirrorThermalLevel = when {
        status >= PowerManager.THERMAL_STATUS_MODERATE -> MirrorThermalLevel.MODERATE_OR_HIGHER
        status >= PowerManager.THERMAL_STATUS_LIGHT -> MirrorThermalLevel.LIGHT
        else -> MirrorThermalLevel.NONE
    }

    private fun unregisterSystemMonitors() {
        if (thermalListenerRegistered) {
            runCatching {
                getSystemService(PowerManager::class.java)?.removeThermalStatusListener(thermalListener)
            }.onFailure { error -> Log.w(TAG, "Failed to unregister thermal status listener", error) }
            thermalListenerRegistered = false
        }
        if (screenLockReceiverRegistered) {
            runCatching { unregisterReceiver(screenLockReceiver) }
                .onFailure { error -> Log.w(TAG, "Failed to unregister screen lock receiver", error) }
            screenLockReceiverRegistered = false
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.mirroring_notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.mirroring_notif_channel_desc)
                    setShowBadge(false)
                }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildActiveNotification(): Notification {
        val privacyActive = MirroringRuntime.privacyCurtainActive.value
        val privacyLabel =
            getString(
                if (privacyActive) {
                    R.string.mirroring_notif_action_privacy_show
                } else {
                    R.string.mirroring_notif_action_privacy_hide
                }
            )
        val bodyText =
            getString(
                if (privacyActive) R.string.mirroring_notif_body_privacy else R.string.mirroring_notif_body
            )
        val privacyPendingIntent = servicePendingIntent(REQUEST_CODE_TOGGLE_PRIVACY, createTogglePrivacyIntent(this))
        val dimmerPendingIntent = servicePendingIntent(REQUEST_CODE_TOGGLE_DIMMER, createToggleDimmerIntent(this))
        val stopPendingIntent = servicePendingIntent(REQUEST_CODE_STOP, createStopIntent(this))
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mirroring_notification)
            .setContentTitle(getString(R.string.mirroring_notif_title))
            .setContentText(bodyText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, privacyLabel, privacyPendingIntent)
            .addAction(0, getString(R.string.mirroring_notif_action_dimmer), dimmerPendingIntent)
            .addAction(
                R.drawable.ic_mirroring_stop,
                getString(R.string.mirroring_notif_action_stop),
                stopPendingIntent
            )
            .build()
    }

    private fun servicePendingIntent(requestCode: Int, intent: Intent): PendingIntent = PendingIntent.getService(
        this,
        requestCode,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    companion object {
        const val ACTION_START = "com.keel.auto.core.mirroring.action.START"
        const val ACTION_STOP = "com.keel.auto.core.mirroring.action.STOP"
        const val ACTION_TOGGLE_PRIVACY = "com.keel.auto.core.mirroring.action.TOGGLE_PRIVACY"
        const val ACTION_TOGGLE_DIMMER = "com.keel.auto.core.mirroring.action.TOGGLE_DIMMER"
        const val EXTRA_RESULT_CODE = "com.keel.auto.core.mirroring.extra.RESULT_CODE"
        const val EXTRA_RESULT_DATA = "com.keel.auto.core.mirroring.extra.RESULT_DATA"

        private const val TAG = "MirroringFgService"
        private const val CHANNEL_ID = "keel_mirroring_active"
        private const val NOTIFICATION_ID = 4101
        private const val REQUEST_CODE_STOP = 4102
        private const val REQUEST_CODE_TOGGLE_PRIVACY = 4103
        private const val REQUEST_CODE_TOGGLE_DIMMER = 4104
        private const val PAUSED_IDLE_AUTO_STOP_MS = 5 * 60 * 1000L

        fun createStartIntent(context: Context, resultCode: Int, data: Intent): Intent =
            Intent(context, MirroringForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }

        fun createStopIntent(context: Context): Intent = Intent(
            context,
            MirroringForegroundService::class.java
        ).apply {
            action = ACTION_STOP
        }

        fun createTogglePrivacyIntent(context: Context): Intent = Intent(
            context,
            MirroringForegroundService::class.java
        ).apply {
            action = ACTION_TOGGLE_PRIVACY
        }

        fun createToggleDimmerIntent(context: Context): Intent = Intent(
            context,
            MirroringForegroundService::class.java
        ).apply {
            action = ACTION_TOGGLE_DIMMER
        }
    }
}
