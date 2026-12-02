package com.keel.auto.feature.launcher

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [AppProfilePolicy] resolution, serialization round-trips, and per-app isolation.
 *
 * @invariant INV-LNC-05 AppProfilePolicy resolves per-app AppDisplayProfile (forceLandscape,
 *     scaleModeName) deterministically and applies it on app launch without mutating unrelated apps.
 */
class AppProfilePolicyTest {
    @Test
    fun resolveProfileReturnsDefaultsWhenMissingAndOverridesWhenStored() {
        val stored =
            mapOf(
                "com.example.maps" to
                    AppDisplayProfile(
                        packageName = "com.example.maps",
                        forceLandscape = true,
                        scaleMode = ProfileScaleMode.FILL,
                        updatedAtMs = 1700000000000L
                    )
            )

        val resolvedOverride =
            AppProfilePolicy.resolveProfile(
                packageName = "  com.example.maps  ",
                storedProfiles = stored,
                defaultForceLandscape = false,
                defaultScaleMode = ProfileScaleMode.FIT
            )
        assertEquals(
            AppDisplayProfile(
                packageName = "com.example.maps",
                forceLandscape = true,
                scaleMode = ProfileScaleMode.FILL,
                updatedAtMs = 1700000000000L
            ),
            resolvedOverride
        )

        val resolvedDefault =
            AppProfilePolicy.resolveProfile(
                packageName = "com.example.video",
                storedProfiles = stored,
                defaultForceLandscape = true,
                defaultScaleMode = ProfileScaleMode.CROP
            )
        assertEquals(
            AppDisplayProfile(
                packageName = "com.example.video",
                forceLandscape = true,
                scaleMode = ProfileScaleMode.CROP,
                updatedAtMs = 0L
            ),
            resolvedDefault
        )

        val blankPackage =
            AppProfilePolicy.resolveProfile(
                packageName = "   ",
                storedProfiles = stored,
                defaultForceLandscape = false,
                defaultScaleMode = ProfileScaleMode.FIT
            )
        assertEquals("", blankPackage.packageName)
        assertEquals(ProfileScaleMode.FIT, blankPackage.scaleMode)
    }

    @Test
    fun encodeAndDecodeRoundTripAcrossAllProfileScaleModes() {
        for (mode in ProfileScaleMode.entries) {
            for (forceLandscape in listOf(false, true)) {
                val original =
                    AppDisplayProfile(
                        packageName = "com.keel.sample.${mode.name.lowercase()}",
                        forceLandscape = forceLandscape,
                        scaleMode = mode,
                        updatedAtMs = 1_731_760_000_000L + mode.ordinal
                    )

                val encoded = AppProfilePolicy.encode(original)
                val decoded = AppProfilePolicy.decode("  ${original.packageName}  ", encoded)
                assertEquals(original, decoded)
            }
        }

        // Legacy or minimal v1 format without updatedAt defaults updatedAtMs to 0L
        val minimal = AppProfilePolicy.decode("com.example.app", "v1|landscape=true|scale=CROP")
        assertEquals(
            AppDisplayProfile(
                packageName = "com.example.app",
                forceLandscape = true,
                scaleMode = ProfileScaleMode.CROP,
                updatedAtMs = 0L
            ),
            minimal
        )
    }

    @Test
    fun decodeRejectsMalformedInputsWithNullFallback() {
        val pkg = "com.example.valid"
        val malformedInputs =
            listOf(
                null,
                "",
                "   ",
                "v2|landscape=true|scale=FIT|updatedAt=1",
                "landscape=true|scale=FIT",
                "v1|landscape=true",
                "v1|scale=FIT",
                "v1|landscape=yes|scale=FIT",
                "v1|landscape=true|scale=STRETCH",
                "v1|landscape=true|scale=FIT|updatedAt=abc",
                "v1|landscape=true|landscape=false|scale=FIT",
                "v1|broken_token|landscape=true|scale=FIT",
                "v1|=true|landscape=true|scale=FIT"
            )

        for (raw in malformedInputs) {
            assertNull("Expected null for raw='$raw'", AppProfilePolicy.decode(pkg, raw))
        }
        assertNull(AppProfilePolicy.decode("   ", "v1|landscape=true|scale=FIT|updatedAt=1"))
    }

    @Test
    fun resolveProfileIsolatesUnrelatedPackagesWithoutMutatingMap() {
        val mapsProfile =
            AppDisplayProfile("com.example.maps", forceLandscape = true, scaleMode = ProfileScaleMode.CROP)
        val musicProfile =
            AppDisplayProfile("com.example.music", forceLandscape = false, scaleMode = ProfileScaleMode.FILL)
        val stored = linkedMapOf(mapsProfile.packageName to mapsProfile, musicProfile.packageName to musicProfile)
        val snapshotBefore = stored.toMap()

        val resolvedMaps = AppProfilePolicy.resolveProfile("com.example.maps", stored)
        val resolvedOther = AppProfilePolicy.resolveProfile("com.example.other", stored)

        assertEquals(mapsProfile, resolvedMaps)
        assertEquals(
            AppDisplayProfile("com.example.other", forceLandscape = false, scaleMode = ProfileScaleMode.FIT),
            resolvedOther
        )
        assertEquals(musicProfile, AppProfilePolicy.resolveProfile("com.example.music", stored))
        assertEquals(snapshotBefore, stored)
    }

    @Test
    fun propertyRoundTripAndIsolationAcross120RandomProfiles() {
        val rng = Random(SEED)
        val modes = ProfileScaleMode.entries
        val stored = LinkedHashMap<String, AppDisplayProfile>()

        repeat(PROPERTY_ITERATIONS) { index ->
            val pkg = "com.keel.app$index"
            val profile =
                AppDisplayProfile(
                    packageName = pkg,
                    forceLandscape = rng.nextBoolean(),
                    scaleMode = modes[rng.nextInt(modes.size)],
                    updatedAtMs = rng.nextLong(0L, 2_000_000_000_000L)
                )
            val encoded = AppProfilePolicy.encode(profile)
            val decoded = AppProfilePolicy.decode(pkg, encoded)
            assertEquals(profile, decoded)

            stored[pkg] = profile
            val unrelatedPkg = "com.keel.unrelated.$index"
            val unrelated = AppProfilePolicy.resolveProfile(unrelatedPkg, stored)
            assertEquals(unrelatedPkg, unrelated.packageName)
            assertEquals(false, unrelated.forceLandscape)
            assertEquals(ProfileScaleMode.FIT, unrelated.scaleMode)
            assertTrue(stored.containsKey(pkg))
        }
    }

    private companion object {
        const val PROPERTY_ITERATIONS = 120
        const val SEED = 20261116L
    }
}
