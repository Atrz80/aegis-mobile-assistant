package com.arengineering.aegis.android

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import com.arengineering.aegis.core.AvatarController
import com.arengineering.aegis.core.AvatarMode
import com.arengineering.aegis.core.AvatarGesture
import com.arengineering.aegis.core.AvatarPosition
import com.arengineering.aegis.core.OverlayWindowPolicy
import kotlin.math.abs

/**
 * Floating avatar face over other apps: a draggable corner window.
 *
 * - Appears in a corner (top-end by default, or wherever the user last
 *   left it — position persists in SharedPreferences via [AppSettings]).
 * - Drag it anywhere; on release it snaps to the nearest horizontal
 *   edge (chat-head style) and the new position is saved. A tap that
 *   does not drag just resets the 20 s hide countdown. Drag/clamp/snap
 *   arithmetic is pure core logic ([AvatarPosition], unit-tested); this
 *   class only forwards touch events and window updates.
 * - Faces/gestures per mode come from core AvatarFace via the view:
 *   listening pulses, thinking scans, speaking moves its mouth.
 * - Hides after 20 s without interaction ([AvatarController]); hiding
 *   never stops the listening service, which stays latent.
 *
 * Honest permission story: drawing over other apps needs the special
 * "display over other apps" grant (SYSTEM_ALERT_WINDOW), which the user
 * must enable manually in system settings — it cannot be requested like
 * a normal runtime permission. It is OPTIONAL: without it, [show]
 * reports false and the caller falls back to the in-app avatar.
 */
class AvatarOverlay(context: Context) {

    private val appContext = context.applicationContext
    private val windowManager: WindowManager? =
        runCatching { appContext.getSystemService(WindowManager::class.java) }.getOrNull()
    private val handler = Handler(Looper.getMainLooper())
    private val settings = AppSettings(appContext)
    val controller = AvatarController()

    private var view: AegisAvatarView? = null
    private var params: WindowManager.LayoutParams? = null

    /** Current face position (persisted on drag release). */
    var position: AvatarPosition? = null
        private set

    val canDrawOverlays: Boolean
        get() = runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)

    val isShowing: Boolean get() = view != null

    /** Tap = invoke; long-press = open settings (wired by the service). */
    var onTap: (() -> Unit)? = null
    var onLongPress: (() -> Unit)? = null

    private val ticker = object : Runnable {
        override fun run() {
            if (controller.tick(System.currentTimeMillis()) ||
                OverlayWindowPolicy.mustRemoveWindow(controller.mode, canDrawOverlays)
            ) {
                // Hidden face or revoked permission: never leave a
                // transparent window trapping touches.
                removeView()
            } else if (view != null) {
                handler.postDelayed(this, TICK_MS)
            }
        }
    }

    /** Invoke: show (or refresh) the face. False = no overlay permission. */
    fun show(mode: AvatarMode = AvatarMode.LISTENING): Boolean {
        val now = System.currentTimeMillis()
        when (mode) {
            AvatarMode.LISTENING -> controller.onInvoked(now)
            AvatarMode.THINKING -> controller.onThinking(now)
            AvatarMode.SPEAKING -> controller.onSpeaking(now)
            AvatarMode.IDLE -> controller.onIdle(now)
            AvatarMode.HIDDEN -> { hide(); return true }
        }
        if (!canDrawOverlays) { removeView(); return false }
        // Permission can be revoked between check and addView: BadToken etc.
        return runCatching {
            ensureView()
            applyMode()
            restartTicker()
            view != null
        }.getOrDefault(false)
    }

    fun setMode(mode: AvatarMode) {
        if (OverlayWindowPolicy.mustRemoveWindow(mode, canDrawOverlays)) {
            hide(); return
        }
        // Only meaningful while showing; show() handles first appearance.
        if (view == null) {
            if (mode != AvatarMode.HIDDEN && mode != AvatarMode.IDLE) show(mode)
            return
        }
        val now = System.currentTimeMillis()
        when (mode) {
            AvatarMode.LISTENING -> controller.onListening(now)
            AvatarMode.THINKING -> controller.onThinking(now)
            AvatarMode.SPEAKING -> controller.onSpeaking(now)
            AvatarMode.IDLE -> controller.onIdle(now)
            AvatarMode.HIDDEN -> { hide(); return }
        }
        applyMode()
        restartTicker()
    }

    fun setLevel(level: Float) {
        runCatching { view?.level = level }
    }

    /** Hide the face now. The service stays latent; this is cosmetic. */
    fun hide() {
        controller.hideNow()
        removeView()
    }

    fun destroy() {
        hide()
        handler.removeCallbacksAndMessages(null)
    }

    private fun applyMode() {
        view?.mode = controller.mode
        // Mode in the description lets UI Automator assert the face state
        // in the virtualised test environment without pixel matching.
        view?.contentDescription = "AEGIS avatar overlay ${controller.mode.name.lowercase()}"
    }

    private fun screenSizePx(): Pair<Int, Int> {
        val metrics = appContext.resources.displayMetrics
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val bounds = windowManager?.currentWindowMetrics?.bounds
                if (bounds != null && bounds.width() > 0) {
                    return bounds.width() to bounds.height()
                }
            }
        }
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun ensureView() {
        if (view != null) return
        // No permission (or no WindowManager): never add a window.
        if (!canDrawOverlays || windowManager == null) return
        val density = appContext.resources.displayMetrics.density
        // Exactly avatar-sized, never MATCH_PARENT/full-screen.
        val sizePx = OverlayWindowPolicy.sizePx(density)
        val marginPx = (MARGIN_DP * density).toInt()
        val (screenW, screenH) = screenSizePx()
        // Restore the user's corner, re-clamped to this screen; corrupt
        // or missing stored values fall back to the default corner.
        val start = (settings.loadAvatarPosition()
            ?: AvatarPosition.defaultCorner(screenW, screenH, sizePx, marginPx))
            .clamped(screenW, screenH, sizePx, marginPx)
        position = start

        val avatar = AegisAvatarView(appContext).apply {
            visibility = android.view.View.VISIBLE
            alpha = 1f
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val layoutParams = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            type,
            // NOT_TOUCH_MODAL: touches outside the avatar-sized
            // window pass to the app underneath. No FLAG_NOT_TOUCHABLE:
            // the avatar itself must stay tappable/draggable.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = start.x
            y = start.y
            alpha = 1f // visible face, never a transparent trap
        }
        params = layoutParams
        installDrag(avatar, layoutParams, sizePx, marginPx)
        runCatching { windowManager?.addView(avatar, layoutParams) }
            .onSuccess { view = avatar }
            .onFailure { view = null; params = null }
    }

    /**
     * Drag to move, tap to interact. Movement below [DRAG_THRESHOLD_DP]
     * counts as a tap (resets the hide countdown); a real drag follows
     * the finger, snaps to the nearest edge on release and persists.
     */
    private fun installDrag(
        avatar: AegisAvatarView,
        layoutParams: WindowManager.LayoutParams,
        sizePx: Int,
        marginPx: Int,
    ) {
        val thresholdPx = DRAG_THRESHOLD_DP * appContext.resources.displayMetrics.density
        var downAtMs = 0L
        var downRawX = 0f
        var downRawY = 0f
        var startPos = position ?: AvatarPosition(marginPx, marginPx)
        var dragging = false
        avatar.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downAtMs = event.eventTime
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startPos = position ?: AvatarPosition(layoutParams.x, layoutParams.y)
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!dragging &&
                        (abs(dx) > thresholdPx || abs(dy) > thresholdPx)
                    ) {
                        dragging = true
                    }
                    if (dragging) {
                        val (screenW, screenH) = screenSizePx()
                        val moved = startPos.draggedBy(
                            dx, dy, screenW, screenH, sizePx, marginPx,
                        )
                        position = moved
                        layoutParams.x = moved.x
                        layoutParams.y = moved.y
                        runCatching { windowManager?.updateViewLayout(v, layoutParams) }
                        controller.onInteraction(System.currentTimeMillis())
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        val (screenW, screenH) = screenSizePx()
                        val snapped = (position ?: startPos)
                            .snappedToEdge(screenW, screenH, sizePx, marginPx)
                        position = snapped
                        layoutParams.x = snapped.x
                        layoutParams.y = snapped.y
                        runCatching { windowManager?.updateViewLayout(v, layoutParams) }
                        runCatching { settings.saveAvatarPosition(snapped) }
                        controller.onInteraction(System.currentTimeMillis())
                    } else {
                        controller.onInteraction(System.currentTimeMillis())
                        when (AvatarGesture.classify(event.eventTime - downAtMs, dragged = false)) {
                            AvatarGesture.Kind.LONG_PRESS -> onLongPress?.invoke()
                            else -> { v.performClick(); onTap?.invoke() }
                        }
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun removeView() {
        handler.removeCallbacks(ticker)
        view?.let { v ->
            v.visibility = android.view.View.GONE
            v.setOnTouchListener(null)
            // Immediate removal: a lingering hidden window must not
            // keep intercepting touches while detach animates.
            runCatching { windowManager?.removeViewImmediate(v) }
                .recoverCatching { windowManager?.removeView(v) }
        }
        view = null
        params = null
    }

    private fun restartTicker() {
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, TICK_MS)
    }

    companion object {
        private const val MARGIN_DP = 16
        private const val DRAG_THRESHOLD_DP = 12f
        private const val TICK_MS = 500L
    }
}
