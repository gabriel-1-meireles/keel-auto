package com.keel.auto.core.mirroring

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.util.AndroidRuntimeException
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Hybrid MediaProjection consent launcher: attempts direct Activity launch when allowed and
 * falls back to an actionable high-priority notification when background-restricted.
 */
object MirroringConsentLauncher {
    private const val TAG = "MirroringConsent"
    private const val CONSENT_CHANNEL_ID = "keel_mirroring_consent"
    private const val CONSENT_NOTIFICATION_ID = 4103
    private const val REQUEST_CODE_CONSENT_NOTIF = 4104

    /**
     * Launches [MediaProjectionPromptActivity] directly when in foreground or posts a
     * high-priority consent notification if background activity launch is blocked or restricted.
     */
    fun launchOrNotify(context: Context) {
        val promptIntent = createPromptIntent(context)
        if (context is Activity || isAppInForeground(context)) {
            if (!tryStartPromptActivity(context, promptIntent)) {
                postConsentNotification(context, promptIntent)
            }
        } else {
            postConsentNotification(context, promptIntent)
            tryStartPromptActivity(context, promptIntent)
        }
    }

    /** Dismisses any pending MediaProjection consent notification. */
    fun cancelNotification(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(CONSENT_NOTIFICATION_ID)
    }

    private fun createPromptIntent(context: Context): Intent =
        Intent(context, MediaProjectionPromptActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }

    private fun tryStartPromptActivity(context: Context, promptIntent: Intent): Boolean = try {
        context.startActivity(promptIntent)
        true
    } catch (e: SecurityException) {
        Log.w(TAG, "Background launch blocked for MediaProjectionPromptActivity", e)
        false
    } catch (e: IllegalStateException) {
        Log.w(TAG, "IllegalState launching MediaProjectionPromptActivity", e)
        false
    } catch (e: ActivityNotFoundException) {
        Log.e(TAG, "MediaProjectionPromptActivity not found in manifest", e)
        false
    } catch (e: AndroidRuntimeException) {
        Log.w(TAG, "Unable to start MediaProjectionPromptActivity directly", e)
        false
    }

    private fun postConsentNotification(context: Context, promptIntent: Intent) {
        if (!hasNotificationPermission(context)) {
            Log.w(TAG, "POST_NOTIFICATIONS not granted; cannot post consent fallback notification.")
            return
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureConsentChannel(context, manager)

        val pendingIntent =
            PendingIntent.getActivity(
                context,
                REQUEST_CODE_CONSENT_NOTIF,
                promptIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        val notification =
            NotificationCompat.Builder(context, CONSENT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_mirroring_notification)
                .setContentTitle(context.getString(R.string.mirroring_consent_notif_title))
                .setContentText(context.getString(R.string.mirroring_consent_notif_body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .addAction(
                    R.drawable.ic_mirroring_notification,
                    context.getString(R.string.mirroring_consent_notif_action),
                    pendingIntent
                )
                .build()

        manager.notify(CONSENT_NOTIFICATION_ID, notification)
    }

    private fun ensureConsentChannel(context: Context, manager: NotificationManager) {
        if (manager.getNotificationChannel(CONSENT_CHANNEL_ID) == null) {
            val channel =
                NotificationChannel(
                    CONSENT_CHANNEL_ID,
                    context.getString(R.string.mirroring_consent_channel_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = context.getString(R.string.mirroring_consent_channel_desc)
                }
            manager.createNotificationChannel(channel)
        }
    }

    private fun isAppInForeground(context: Context): Boolean {
        val powerManager = context.getSystemService(PowerManager::class.java)
        val screenInteractive = powerManager?.isInteractive != false
        val activityManager = context.getSystemService(ActivityManager::class.java)
        val myPid = Process.myPid()
        val foregroundProcess =
            activityManager?.runningAppProcesses?.any { proc ->
                proc.pid == myPid &&
                    proc.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            } == true
        return screenInteractive && foregroundProcess
    }

    private fun hasNotificationPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
}
