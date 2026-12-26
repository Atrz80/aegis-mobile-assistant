package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Draggable corner avatar + face gestures, proven on the JVM:
 * default corner, drag clamping, edge snap on release, persistence
 * round-trip, and per-mode face parameters (listening pulse, thinking
 * scan, speaking mouth, idle still, hidden after 20 s idle).
 */
class AvatarPositionFaceTest {

    // Pixel-9a-ish portrait screen in px, 120dp face at density ~2.6.
    private val screenW = 1080
    private val screenH = 2424
    private val size = 312
    private val margin = 42

    @Test fun defaultIsTopEndCorner() {
        val pos = AvatarPosition.defaultCorner(screenW, screenH, size, margin)
        assertEquals(screenW - size - margin, pos.x)
        assertEquals(margin, pos.y)
        assertTrue(pos.isAtEdge(screenW, size, margin))
    }

    @Test fun dragFollowsFingerAndClampsOnScreen() {
        val start = AvatarPosition.defaultCorner(screenW, screenH, size, margin)
        val moved = start.draggedBy(-200, 500, screenW, screenH, size, margin)
        assertEquals(start.x - 200, moved.x)
        assertEquals(start.y + 500, moved.y)
        // Dragging far past every edge keeps the whole face visible.
        val clamped = start.draggedBy(-100_000, 100_000, screenW, screenH, size, margin)
        assertEquals(margin, clamped.x)
        assertEquals(screenH - size - margin, clamped.y)
    }

    @Test fun releaseSnapsToNearestEdgeKeepingHeight() {
        val leftish = AvatarPosition(200, 900)
            .snappedToEdge(screenW, screenH, size, margin)
        assertEquals(margin, leftish.x)
        assertEquals(900, leftish.y)
        val rightish = AvatarPosition(700, 1500)
            .snappedToEdge(screenW, screenH, size, margin)
        assertEquals(screenW - size - margin, rightish.x)
        assertEquals(1500, rightish.y)
        assertTrue(leftish.isAtEdge(screenW, size, margin))
        assertTrue(rightish.isAtEdge(screenW, size, margin))
    }

    @Test fun positionPersistsAndCorruptValuesFallBack() {
        val pos = AvatarPosition(42, 1234)
        assertEquals(pos, AvatarPosition.decode(pos.encode()))
        assertNull(AvatarPosition.decode(null))
        assertNull(AvatarPosition.decode(""))
        assertNull(AvatarPosition.decode("garbage"))
        assertNull(AvatarPosition.decode("1,2,3"))
        // Restored on a smaller screen: re-clamped, never off-screen.
        val restored = AvatarPosition.decode("5000,5000")!!
            .clamped(screenW, screenH, size, margin)
        assertEquals(screenW - size - margin, restored.x)
        assertEquals(screenH - size - margin, restored.y)
    }

    @Test fun listeningFacePulsesWithMicLevel() {
        val quiet = AvatarFace.forMode(AvatarMode.LISTENING, level = 0f, phaseSeconds = 0f)
        val loud = AvatarFace.forMode(AvatarMode.LISTENING, level = 1f, phaseSeconds = 0f)
        assertEquals(AvatarAccent.LISTENING, loud.accent)
        assertTrue(loud.animating)
        assertTrue(loud.ringPulse > quiet.ringPulse)
        assertTrue(loud.mouthOpen > quiet.mouthOpen)
        assertEquals(0f, loud.eyeScan, 0.0001f)
    }

    @Test fun thinkingFaceScansEyesAndKeepsMouthStill() {
        val a = AvatarFace.forMode(AvatarMode.THINKING, 0f, phaseSeconds = 0.2f)
        val b = AvatarFace.forMode(AvatarMode.THINKING, 0f, phaseSeconds = 1.2f)
        assertEquals(AvatarAccent.THINKING, a.accent)
        assertTrue(a.animating)
        assertTrue(abs(a.eyeScan - b.eyeScan) > 0.01f) // eyes move
        assertEquals(a.mouthOpen, b.mouthOpen, 0.0001f)
        assertEquals(1f, a.ringPulse, 0.0001f)
    }

    @Test fun speakingFaceMovesMouth() {
        val samples = (0..20).map {
            AvatarFace.forMode(AvatarMode.SPEAKING, 0f, phaseSeconds = it * 0.1f).mouthOpen
        }
        assertEquals(AvatarAccent.SPEAKING,
            AvatarFace.forMode(AvatarMode.SPEAKING, 0f, 0f).accent)
        assertTrue(samples.max() - samples.min() > 0.3f) // mouth opens/closes
    }

    @Test fun idleAndHiddenFacesAreStill() {
        for (mode in listOf(AvatarMode.IDLE, AvatarMode.HIDDEN)) {
            val face = AvatarFace.forMode(mode, level = 1f, phaseSeconds = 3f)
            assertFalse(face.animating)
            assertEquals(1f, face.ringPulse, 0.0001f)
            assertEquals(0f, face.eyeScan, 0.0001f)
        }
    }

    @Test fun idleStillHidesAfter20Seconds() {
        // Controller contract the overlay relies on (regression anchor).
        val controller = AvatarController()
        controller.onInvoked(0L)
        controller.onSpeaking(1_000L)
        controller.onIdle(2_000L)
        assertFalse(controller.tick(21_999L))
        assertTrue(controller.tick(22_000L))
        assertEquals(AvatarMode.HIDDEN, controller.mode)
    }
}
