package com.magd.tanweer.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LessonStudioRenderingPolicyTest {
    private fun enabled(
        gl: Int = 0x20000,
        lowRam: Boolean = false,
        animations: Boolean = true,
        powerSave: Boolean = false,
        thermal: Boolean = false
    ) = LessonStudioRenderingPolicy.shouldUseOpenGl(gl, lowRam, animations, powerSave, thermal)

    @Test
    fun enablesShaderOnCapableHealthyDevices() {
        assertTrue(enabled())
        assertTrue(enabled(gl = 0x30000))
    }

    @Test
    fun fallsBackWhenOpenGlEsTwoIsUnavailable() {
        assertFalse(enabled(gl = 0x10000))
        assertFalse(enabled(gl = 0))
    }

    @Test
    fun fallsBackForLowRamDevicesAndReducedMotion() {
        assertFalse(enabled(lowRam = true))
        assertFalse(enabled(animations = false))
    }

    @Test
    fun fallsBackInBatterySaverAndSevereThermalConditions() {
        assertFalse(enabled(powerSave = true))
        assertFalse(enabled(thermal = true))
    }
}