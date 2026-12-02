package com.keel.auto

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Permission-safe Do Not Disturb (DND) automation controller for active mirroring sessions.
 * Saves the previous interruption filter before enabling priority-only mode and restores it on stop.
 */
class AutoDndController(
    context: Context,
    private val policyAccessChecker: () -> Boolean = {
        context.applicationContext
            ?.getSystemService(NotificationManager::class.java)
            ?.isNotificationPolicyAccessGranted == true
    },
    private val filterReader: () -> Int = {
        context.applicationContext
            ?.getSystemService(NotificationManager::class.java)
            ?.currentInterruptionFilter
            ?: NotificationManager.INTERRUPTION_FILTER_ALL
    },
    private val filterWriter: (Int) -> Boolean = { filter ->
        val manager = context.applicationContext?.getSystemService(NotificationManager::class.java)
        if (manager != null && manager.isNotificationPolicyAccessGranted) {
            runCatching {
                manager.setInterruptionFilter(filter)
                true
            }.getOrDefault(false)
        } else {
            false
        }
    }
) {
    private val lock = Any()
    private var previousFilter: Int? = null

    private val _isAppliedByMirroring = MutableStateFlow(false)
    val isAppliedByMirroring: StateFlow<Boolean> = _isAppliedByMirroring.asStateFlow()

    /** Returns whether the user has granted Notification Policy (Do Not Disturb) access. */
    fun hasPolicyAccess(): Boolean = runCatching { policyAccessChecker() }.getOrDefault(false)

    /**
     * Synchronizes system DND state with [mirroringActive] and [autoDndEnabled].
     * Returns `true` when DND is active under mirroring management, `false` otherwise.
     */
    fun syncForMirroring(mirroringActive: Boolean, autoDndEnabled: Boolean): Boolean = synchronized(lock) {
        val shouldApply = mirroringActive && autoDndEnabled
        if (shouldApply) {
            applyIfPermittedLocked()
        } else {
            restoreIfAppliedLocked()
            false
        }
    }

    /** Restores the previous interruption filter if this controller modified it. */
    fun restoreIfApplied() {
        synchronized(lock) {
            restoreIfAppliedLocked()
        }
    }

    private fun applyIfPermittedLocked(): Boolean = when {
        _isAppliedByMirroring.value -> true
        !hasPolicyAccess() -> false
        else -> {
            val current = runCatching { filterReader() }.getOrDefault(NotificationManager.INTERRUPTION_FILTER_ALL)
            val applied = filterWriter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
            if (applied) {
                previousFilter = current
                _isAppliedByMirroring.value = true
            }
            applied
        }
    }

    private fun restoreIfAppliedLocked() {
        if (!_isAppliedByMirroring.value) {
            return
        }
        val target = previousFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
        previousFilter = null
        _isAppliedByMirroring.value = false
        if (hasPolicyAccess()) {
            filterWriter(target)
        }
    }

    companion object {
        fun createPolicyAccessSettingsIntent(): Intent =
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
    }
}
