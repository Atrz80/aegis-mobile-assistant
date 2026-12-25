package com.atrz80.aegis.android

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import com.atrz80.aegis.core.AvatarController
import com.atrz80.aegis.core.AvatarMode

/**
 * Shows the avatar face over other apps when AEGIS is invoked, and hides
 * it after 20 s without interaction (logic in [AvatarController]).
 *
 * Honest permission story: drawing over other apps needs the special
 * "display over other apps" grant (SYSTEM_ALERT_WINDOW), which the user
 * must enable manually in system settings — it cannot be requested like
 * a normal runtime permission. It is OPTIONAL: without it, [show] reports
 * false and the caller falls back to the in-app avatar in MainActivity.
 * The listening service keeps running either way; hiding the face never
 * stops it — it stays latent waiting for the wake word.
 */
class AvatarOverlay(context: Context) {

    private val appContext = context.applicationContext
    private val windowManager: WindowManager? =
        runCatching { appContext.getSystemService(WindowManager::class.java) }.getOrNull()
    private val handler = Handler(Looper.getMainLooper())
    val controller = AvatarController()

    private var view: AegisAvatarView? = null

    val canDrawOverlays: Boolean
        get() = runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)

    val isShowing: Boolean get() = view != null

    private val ticker = object : Runnable {
        override fun run() {
            if (controller.tick(System.currentTimeMillis())) {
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
        if (!canDrawOverlays) return false
        // Permission can be revoked between check and addView: BadToken etc.
        return runCatching {
            ensureView()
            view?.mode = controller.mode
            restartTicker()
            view != null
        }.getOrDefault(false)
    }

    fun setMode(mode: AvatarMode) {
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
        view?.mode = controller.mode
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

    private fun ensureView() {
        if (view != null) return
        val sizePx = (SIZE_DP * appContext.resources.displayMetrics.density).toInt()
        val avatar = AegisAvatarView(appContext).apply {
            setOnClickListener {
                controller.onInteraction(System.currentTimeMillis())
            }
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (TOP_MARGIN_DP * appContext.resources.displayMetrics.density).toInt()
        }
        runCatching { windowManager?.addView(avatar, params) }
            .onSuccess { view = avatar }
            .onFailure { view = null }
    }

    private fun removeView() {
        handler.removeCallbacks(ticker)
        view?.let { runCatching { windowManager?.removeView(it) } }
        view = null
    }

    private fun restartTicker() {
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, TICK_MS)
    }

    companion object {
        private const val SIZE_DP = 144
        private const val TOP_MARGIN_DP = 48
        private const val TICK_MS = 500L
    }
}
