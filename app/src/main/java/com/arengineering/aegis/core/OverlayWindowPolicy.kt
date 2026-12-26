package com.arengineering.aegis.core

/**
 * Pure policy for the floating avatar window.
 *
 * Regression guard (owner report, 2026-12-26): an invisible overlay must
 * never trap touches. The window exists only while the avatar is visibly
 * shown and overlay permission is granted, is exactly avatar-sized
 * (never full-screen / MATCH_PARENT), and is not touch-modal, so every
 * touch outside the avatar reaches the app underneath. Hidden or
 * permission-less states remove the window instead of leaving a
 * transparent touch trap behind.
 */
object OverlayWindowPolicy {

    /** Avatar window edge length. Window width == height == this, in px. */
    const val SIZE_DP = 120

    fun sizePx(density: Float): Int =
        (SIZE_DP * density.coerceAtLeast(0.5f)).toInt().coerceAtLeast(1)

    /** Add/keep the window only for a visible face with permission. */
    fun shouldHaveWindow(mode: AvatarMode, canDrawOverlays: Boolean): Boolean =
        canDrawOverlays && mode != AvatarMode.HIDDEN

    /** Hidden face or lost permission: remove the window immediately. */
    fun mustRemoveWindow(mode: AvatarMode, canDrawOverlays: Boolean): Boolean =
        !shouldHaveWindow(mode, canDrawOverlays)

    /**
     * Touches outside the avatar must pass through (Android:
     * FLAG_NOT_TOUCH_MODAL + FLAG_NOT_FOCUSABLE on an avatar-sized
     * window). The avatar itself stays touchable for tap/drag, so
     * FLAG_NOT_TOUCHABLE is never set on the visible window.
     */
    val passOutsideTouches: Boolean = true
    val avatarTouchable: Boolean = true
}
