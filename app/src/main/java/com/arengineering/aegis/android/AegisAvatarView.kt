package com.arengineering.aegis.android

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.arengineering.aegis.core.AvatarAccent
import com.arengineering.aegis.core.AvatarFace
import com.arengineering.aegis.core.AvatarMode

/**
 * The AEGIS face: a shield-ring with eyes and a mouth, drawn with plain
 * Canvas vector shapes. No bitmaps, no animation framework, no assets —
 * a handful of Paint objects reused every frame, so memory stays flat.
 *
 * Animation runs only while the view is visible and attached: a ~20 fps
 * self-invalidate loop that stops on detach/hide. The mouth opens/closes
 * while SPEAKING, the ring pulses while LISTENING, eyes scan while
 * THINKING, everything is still when IDLE.
 */
class AegisAvatarView(context: Context) : View(context) {

    var mode: AvatarMode = AvatarMode.IDLE
        set(value) {
            field = value
            if (value == AvatarMode.HIDDEN) stopAnimating() else startAnimating()
            invalidate()
        }

    /** 0f..1f microphone level, widens the listening pulse. */
    var level: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
        }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val arcRect = RectF()

    private var phase = 0f
    private var animating = false
    private val frame = object : Runnable {
        override fun run() {
            if (!animating) return
            phase += FRAME_MS / 1000f
            invalidate()
            postDelayed(this, FRAME_MS)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (mode != AvatarMode.HIDDEN) startAnimating()
    }

    override fun onDetachedFromWindow() {
        stopAnimating()
        super.onDetachedFromWindow()
    }

    private fun startAnimating() {
        if (animating || !isAttachedToWindow) return
        // IDLE needs no frames; active modes animate.
        if (mode == AvatarMode.IDLE || mode == AvatarMode.HIDDEN) return
        animating = true
        postDelayed(frame, FRAME_MS)
    }

    private fun stopAnimating() {
        animating = false
        removeCallbacks(frame)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) / 2f * 0.86f
        if (radius <= 0f) return

        // Gesture parameters are pure core logic (AvatarFace, unit-tested):
        // listening pulses with mic level, thinking scans its eyes,
        // speaking moves its mouth, idle is still. This view only paints.
        val face = AvatarFace.forMode(mode, level, phase)
        val accent = when (face.accent) {
            AvatarAccent.LISTENING -> COLOR_LISTENING
            AvatarAccent.THINKING -> COLOR_THINKING
            AvatarAccent.SPEAKING -> COLOR_SPEAKING
            AvatarAccent.IDLE -> COLOR_IDLE
        }

        // Soft disc behind the face.
        fillPaint.color = COLOR_DISC
        canvas.drawCircle(cx, cy, radius, fillPaint)

        // Shield ring; pulses with voice level while listening.
        val pulse = face.ringPulse
        ringPaint.color = accent
        ringPaint.strokeWidth = radius * 0.09f
        arcRect.set(cx - radius * pulse, cy - radius * pulse, cx + radius * pulse, cy + radius * pulse)
        // Ring with a gap at the bottom, like a shield clasp.
        canvas.drawArc(arcRect, 120f, 300f, false, ringPaint)

        // Eyes; they drift sideways while thinking.
        val eyeDx = radius * 0.34f
        val eyeY = cy - radius * 0.16f
        val scan = radius * face.eyeScan
        facePaint.color = accent
        canvas.drawCircle(cx - eyeDx + scan, eyeY, radius * 0.09f, facePaint)
        canvas.drawCircle(cx + eyeDx + scan, eyeY, radius * 0.09f, facePaint)

        // Mouth: an arc whose openness follows the speaking rhythm.
        val mouthY = cy + radius * 0.30f
val openness = face.mouthOpen
        arcRect.set(
            cx - radius * 0.34f,
            mouthY - radius * 0.22f * openness,
            cx + radius * 0.34f,
            mouthY + radius * 0.22f * openness,
        )
        ringPaint.strokeWidth = radius * 0.07f
        canvas.drawArc(arcRect, 15f, 150f, false, ringPaint)
    }

    companion object {
        private const val FRAME_MS = 50L // ~20 fps, plenty for a face
        private val COLOR_DISC = Color.argb(235, 16, 24, 32)
        private val COLOR_IDLE = Color.rgb(120, 170, 200)
        private val COLOR_LISTENING = Color.rgb(64, 224, 208)
        private val COLOR_THINKING = Color.rgb(255, 193, 7)
        private val COLOR_SPEAKING = Color.rgb(105, 240, 174)
    }
}
