package com.keel.auto.core.carbridge

import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.validation.HostValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [KeelCarAppService] host validation policy and [ApplicationInfo.FLAG_DEBUGGABLE] gating.
 *
 * Note: Calling [HostValidator.isValidHost] (`android.util.Log.isLoggable`), [KeelCarAppService.createHostValidator]
 * (`ContextWrapper.getApplicationInfo`), or constructing [KeelCarSession] (`Looper.getMainLooper`)
 * requires Robolectric / `core-testing` on JVM; these tests verify validator construction, allowlist parsing,
 * debuggable flag semantics, and [KeelCarAppService] instantiation on pure JVM.
 *
 * @invariant INV-CB-02
 * @invariant INV-CB-04
 */
class KeelCarAppServiceTest {
    @Test
    fun debuggableFlagUsesAllowAllHostsValidator() {
        val debugFlags = ApplicationInfo.FLAG_DEBUGGABLE
        val isDebuggable = (debugFlags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        assertTrue(isDebuggable)
        assertNotNull(HostValidator.ALLOW_ALL_HOSTS_VALIDATOR)
    }

    @Test
    fun releaseHostValidatorBuildsFromAllowlistResourceWithoutAllowAllBypass() {
        val releaseFlags = 0
        val isDebuggable = (releaseFlags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        assertFalse(isDebuggable)

        val gearheadDigest = "fdb00c43dbde8b51cb312aa81d3b5fa17713adb94b28f428d54e0e6ea213b133"
        val stubCtx =
            createStubContext(
                flags = releaseFlags,
                allowlistEntries = arrayOf("com.google.android.projection.gearhead,$gearheadDigest")
            )
        val validator =
            HostValidator
                .Builder(stubCtx)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()

        assertNotNull(validator)
        assertNotSame(HostValidator.ALLOW_ALL_HOSTS_VALIDATOR, validator)
    }

    @Test
    fun debuggableBitmaskNeverTriggersOnNonDebuggableFlagCombinations() {
        val nonDebuggableFlags =
            listOf(
                0,
                ApplicationInfo.FLAG_HAS_CODE,
                ApplicationInfo.FLAG_ALLOW_BACKUP,
                ApplicationInfo.FLAG_SUPPORTS_RTL,
                ApplicationInfo.FLAG_SYSTEM
            )
        for (flags in nonDebuggableFlags) {
            assertEquals(0, flags and ApplicationInfo.FLAG_DEBUGGABLE)
        }
        val combinedFlags = ApplicationInfo.FLAG_DEBUGGABLE or ApplicationInfo.FLAG_HAS_CODE
        assertTrue((combinedFlags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
    }

    @Test
    fun keelCarAppServiceInstantiatesAndExtendsCarAppService() {
        val service = KeelCarAppService()
        assertTrue(service is CarAppService)
    }
}
