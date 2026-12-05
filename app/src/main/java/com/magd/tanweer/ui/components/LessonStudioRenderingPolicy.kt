package com.magd.tanweer.ui.components

/**
 * Keeps the decorative shader optional. The Compose Canvas is the always-on fallback.
 */
internal object LessonStudioRenderingPolicy {
    fun shouldUseOpenGl(
        openGlEsVersion: Int,
        isLowRamDevice: Boolean,
        animationsEnabled: Boolean,
        powerSaveMode: Boolean,
        thermalThrottling: Boolean
    ): Boolean = openGlEsVersion >= 0x20000 &&
        !isLowRamDevice &&
        animationsEnabled &&
        !powerSaveMode &&
        !thermalThrottling
}