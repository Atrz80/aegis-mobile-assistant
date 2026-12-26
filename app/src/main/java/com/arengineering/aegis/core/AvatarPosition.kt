package com.arengineering.aegis.core

/**
 * Where the floating avatar sits on screen (pure logic, unit-tested).
 *
 * The overlay window is draggable: the user pulls the face to whichever
 * corner suits them, it snaps to the nearest horizontal edge on release
 * (chat-head style, so it never parks mid-screen over content), and the
 * position persists across invocations and restarts. Default is the
 * top-end corner. All coordinates are raw pixels in the overlay window's
 * gravity space (TOP|START); the Android layer supplies screen size,
 * avatar size and margin, this file only does the arithmetic so drag,
 * clamp and snap behaviour is provable on the JVM without an emulator.
 */
data class AvatarPosition(val x: Int, val y: Int) {

    /** Keep the whole face on screen, inside [marginPx] on every side. */
    fun clamped(screenWidthPx: Int, screenHeightPx: Int, sizePx: Int, marginPx: Int): AvatarPosition {
        val maxX = maxOf(marginPx, screenWidthPx - sizePx - marginPx)
        val maxY = maxOf(marginPx, screenHeightPx - sizePx - marginPx)
        return AvatarPosition(x.coerceIn(marginPx, maxX), y.coerceIn(marginPx, maxY))
    }

    /** Position while dragging: start position plus finger travel, clamped. */
    fun draggedBy(
        dxPx: Int, dyPx: Int,
        screenWidthPx: Int, screenHeightPx: Int, sizePx: Int, marginPx: Int,
    ): AvatarPosition =
        AvatarPosition(x + dxPx, y + dyPx)
            .clamped(screenWidthPx, screenHeightPx, sizePx, marginPx)

    /**
     * On release, snap horizontally to the nearest edge (left/right
     * corner column); vertical position stays where the user left it.
     */
    fun snappedToEdge(
        screenWidthPx: Int, screenHeightPx: Int, sizePx: Int, marginPx: Int,
    ): AvatarPosition {
        val clamped = clamped(screenWidthPx, screenHeightPx, sizePx, marginPx)
        val centreX = clamped.x + sizePx / 2
        val snappedX = if (centreX < screenWidthPx / 2) {
            marginPx
        } else {
            maxOf(marginPx, screenWidthPx - sizePx - marginPx)
        }
        return clamped.copy(x = snappedX)
    }

    /** True when this position is in a corner column (post-snap state). */
    fun isAtEdge(screenWidthPx: Int, sizePx: Int, marginPx: Int): Boolean =
        x <= marginPx || x >= screenWidthPx - sizePx - marginPx

    /** Compact persisted form, e.g. "812,96". See [decode]. */
    fun encode(): String = "$x,$y"

    companion object {
        /** Default corner: top-end, clear of the status bar via margin. */
        fun defaultCorner(
            screenWidthPx: Int, screenHeightPx: Int, sizePx: Int, marginPx: Int,
        ): AvatarPosition =
            AvatarPosition(screenWidthPx - sizePx - marginPx, marginPx)
                .clamped(screenWidthPx, screenHeightPx, sizePx, marginPx)

        /**
         * Parse [encode] output. Corrupt/missing values return null so
         * the caller falls back to [defaultCorner] instead of crashing
         * or parking the face off-screen; valid values are re-clamped
         * by the caller against the current screen (rotation, new phone).
         */
        fun decode(stored: String?): AvatarPosition? {
            val parts = stored?.trim()?.split(',') ?: return null
            if (parts.size != 2) return null
            val x = parts[0].trim().toIntOrNull() ?: return null
            val y = parts[1].trim().toIntOrNull() ?: return null
            return AvatarPosition(x, y)
        }
    }
}

/** Which accent the face wears; the Android layer maps these to colours. */
enum class AvatarAccent { IDLE, LISTENING, THINKING, SPEAKING }

/**
 * Face gesture parameters for one animation frame (pure, unit-tested).
 *
 * The Android view only paints what this computes, so "listening pulses,
 * thinking scans, speaking moves its mouth, idle is still" is a tested
 * contract instead of eyeball-only behaviour:
 * - LISTENING: ring pulse grows with microphone [level]; mouth slightly
 *   open with level (it is hearing you).
 * - THINKING: eyes scan sideways; ring and mouth still.
 * - SPEAKING: mouth openness oscillates with [phaseSeconds]; slight ring
 *   pulse; eyes centred.
 * - IDLE/HIDDEN: everything still, neutral mouth.
 * All values are fractions of the face radius.
 */
data class AvatarFace(
    val accent: AvatarAccent,
    val ringPulse: Float,
    val eyeScan: Float,
    val mouthOpen: Float,
    val animating: Boolean,
) {
    companion object {
        fun forMode(mode: AvatarMode, level: Float, phaseSeconds: Float): AvatarFace {
            val lvl = level.coerceIn(0f, 1f)
            return when (mode) {
                AvatarMode.LISTENING -> AvatarFace(
                    accent = AvatarAccent.LISTENING,
                    ringPulse = 1f + 0.05f * lvl + 0.02f * sin(phaseSeconds * 6f),
                    eyeScan = 0f,
                    mouthOpen = 0.25f + 0.5f * lvl,
                    animating = true,
                )
                AvatarMode.THINKING -> AvatarFace(
                    accent = AvatarAccent.THINKING,
                    ringPulse = 1f,
                    eyeScan = 0.10f * sin(phaseSeconds * 3f),
                    mouthOpen = 0.3f,
                    animating = true,
                )
                AvatarMode.SPEAKING -> AvatarFace(
                    accent = AvatarAccent.SPEAKING,
                    ringPulse = 1f + 0.02f * sin(phaseSeconds * 10f),
                    eyeScan = 0f,
                    mouthOpen = 0.35f + 0.65f * kotlin.math.abs(sin(phaseSeconds * 9f)),
                    animating = true,
                )
                AvatarMode.IDLE, AvatarMode.HIDDEN -> AvatarFace(
                    accent = AvatarAccent.IDLE,
                    ringPulse = 1f,
                    eyeScan = 0f,
                    mouthOpen = 0.3f,
                    animating = false,
                )
            }
        }

        private fun sin(x: Float): Float = kotlin.math.sin(x.toDouble()).toFloat()
    }
}
