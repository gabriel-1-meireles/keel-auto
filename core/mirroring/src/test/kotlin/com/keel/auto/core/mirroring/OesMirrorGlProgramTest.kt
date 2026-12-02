package com.keel.auto.core.mirroring

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for [OesMirrorGlProgram] shader sampling reduction and vertex-buffer caching.
 *
 * @invariant INV-MIR-01 OES mirror shaders and vertex buffers remain deterministic and lean on KeelGLThread.
 */
class OesMirrorGlProgramTest {
    @Test
    fun sharpFragmentShaderDownscaleBranchUsesFiveTextureLookups() {
        val shader = OesMirrorGlProgram.SHARP_FRAGMENT_SHADER
        val downscaleBranch = shader.substringAfter("if (minScale < 0.85)").substringBefore("} else {")
        val lookupCount = Regex("texture2D\\(").findAll(downscaleBranch).count()

        assertEquals(5, lookupCount)
        assertTrue(downscaleBranch.contains("vDstStepX * 0.5 + vDstStepY * 0.25"))
        assertTrue(downscaleBranch.contains("vDstStepX * -0.25 + vDstStepY * 0.5"))
    }

    @Test
    fun fragmentShadersApplyZeroSafeBlackPreservingBrightnessBoost() {
        val balanced = OesMirrorGlProgram.BALANCED_FRAGMENT_SHADER
        val sharp = OesMirrorGlProgram.SHARP_FRAGMENT_SHADER
        listOf(balanced, sharp).forEach { shader ->
            assertTrue(shader.contains("uniform vec2 uBrightnessBoost;"))
            assertTrue(shader.contains("pow(max(color, vec3(0.0001)), vec3(uBrightnessBoost.x))"))
            assertTrue(shader.contains("min(color * 255.0, vec3(1.0))"))
        }
        assertTrue(balanced.contains("uAmbientMode < 0.5 && (uBrightnessBoost.x < 0.999"))
    }

    @Test
    fun updateVertexBufferIfNeededCachesDrawnRectAndWritesFloatBufferOnlyOnChange() {
        val program = createJvmSafeProgram()
        val rectA = ViewportRect(left = 10f, top = 20f, right = 1010f, bottom = 520f)
        val rectB = ViewportRect(left = 0f, top = 0f, right = 1280f, bottom = 720f)

        assertTrue(program.updateVertexBufferIfNeeded(rectA))
        assertEquals(
            listOf(10f, 20f, 0f, 1f, 1010f, 20f, 1f, 1f, 10f, 520f, 0f, 0f, 1010f, 520f, 1f, 0f),
            readBufferFloats(program)
        )

        // Identical rect skips rewriting the native ByteBuffer.
        assertFalse(program.updateVertexBufferIfNeeded(ViewportRect(10f, 20f, 1010f, 520f)))

        // Changing drawnRect marks the buffer dirty and updates all four quad vertices.
        assertTrue(program.updateVertexBufferIfNeeded(rectB))
        assertEquals(
            listOf(0f, 0f, 0f, 1f, 1280f, 0f, 1f, 1f, 0f, 720f, 0f, 0f, 1280f, 720f, 1f, 0f),
            readBufferFloats(program)
        )
    }

    private fun createJvmSafeProgram(): OesMirrorGlProgram {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafeInstance = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val program = allocateMethod.invoke(unsafeInstance, OesMirrorGlProgram::class.java) as OesMirrorGlProgram

        val buffer =
            ByteBuffer
                .allocateDirect(4 * 4 * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
        val field = OesMirrorGlProgram::class.java.getDeclaredField("vertexBuffer")
        field.isAccessible = true
        field.set(program, buffer)
        return program
    }

    private fun readBufferFloats(program: OesMirrorGlProgram): List<Float> {
        val field = OesMirrorGlProgram::class.java.getDeclaredField("vertexBuffer")
        field.isAccessible = true
        val buffer = field.get(program) as FloatBuffer
        return List(16) { index -> buffer.get(index) }
    }
}
