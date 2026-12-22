package com.livetranslator.app

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.Window
import android.view.WindowManager
import androidx.core.view.isVisible
import com.livetranslator.app.databinding.OverlayBinding
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The floating caption window. Main thread only.
 *
 * It is a dialog rather than a bare view because only a [Window] can blur what is behind it.
 */
class CaptionOverlay(
    context: Context,
    private val settings: Settings,
    transcript: Transcript,
    private val actions: Actions,
) {
    interface Actions {
        fun onLanguageClick()
        fun onSourceClick()
        fun onSpeakClick()
        fun onPauseClick()
        fun onOpenAppClick()
        fun onCloseClick()
    }

    private val dialog = Dialog(context, R.style.GlassWindow)
    private val window: Window = checkNotNull(dialog.window)
    private val views = OverlayBinding.inflate(LayoutInflater.from(dialog.context))
    private val density = context.resources.displayMetrics.density
    private var minimized = false
    private var x = settings.overlayX
    private var y = settings.overlayY
    private var width = 0
    private var height = 0

    private var paused = false
    private val menu = CaptionMenu(context, settings, actions) { setMinimized(!minimized) }

    val captions = CaptionPanel(views, settings, transcript)

    init {
        views.menu.setOnClickListener { toggleMenu() }
        views.pause.setOnClickListener { actions.onPauseClick() }
        views.close.setOnClickListener { actions.onCloseClick() }
        views.minimize.setOnClickListener { setMinimized(true) }

        val move = { startX: Int, startY: Int, dx: Int, dy: Int ->
            x = startX + dx
            y = startY + dy
        }
        captions.onTap = { views.toolbar.isVisible = !views.toolbar.isVisible }
        makeDraggable(views.toolbar, { x to y }, move, onTap = null)
        makeDraggable(views.panel, { x to y }, move, onTap = null)
        makeDraggable(views.bubble, { x to y }, move) { toggleMenu() }
        val resize = { startWidth: Int, startHeight: Int, dx: Int, dy: Int ->
            width = startWidth + dx
            height = startHeight + dy
        }
        makeDraggable(views.resize, { width to height }, resize, onTap = null)

        views.bubble.setColorFilter(context.getColor(R.color.glass_text))
        dialog.setContentView(views.root)
        dialog.setCanceledOnTouchOutside(false)
        window.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        window.setGravity(Gravity.TOP or Gravity.START)
        refreshSettings()
        dialog.show()
    }

    fun refreshSettings() {
        width = px(settings.overlayWidth)
        height = px(settings.overlayHeight)
        x = settings.overlayX
        y = settings.overlayY
        captions.refreshSettings()
        menu.refresh(minimized, paused)
        val radius = (if (minimized) 26 else 24) * density
        window.setBackgroundDrawable(Glass.background(settings.overlayOpacity, radius, density))
        // Phones that cannot blur simply ignore this and show plain translucent white.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window.setBackgroundBlurRadius(px(BLUR))
        applyBounds()
    }

    /** Call when the screen was rotated or resized. */
    fun onScreenChanged() {
        menu.close()
        applyBounds()
    }

    fun setPaused(paused: Boolean) {
        this.paused = paused
        menu.refresh(minimized, paused)
        views.pause.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        views.pause.contentDescription =
            views.root.context.getString(if (paused) R.string.action_resume else R.string.action_pause)
    }

    fun remove() {
        menu.close()
        dialog.dismiss()
    }

    private fun toggleMenu() = menu.toggle(
        Rect(x, y, x + window.attributes.width, y + window.attributes.height), minimized, paused,
    )

    private fun setMinimized(value: Boolean) {
        minimized = value
        views.panel.isVisible = !value
        views.resize.isVisible = !value
        views.bubble.isVisible = value
        refreshSettings()
    }

    /** Keeps the window on screen, whatever was saved or dragged. */
    private fun applyBounds() {
        val screen = views.root.context.resources.displayMetrics
        width = width.coerceIn(px(Settings.MIN_WIDTH), maxOf(px(Settings.MIN_WIDTH), screen.widthPixels))
        height = height.coerceIn(px(Settings.MIN_HEIGHT), maxOf(px(Settings.MIN_HEIGHT), screen.heightPixels * 9 / 10))
        // A narrow bar keeps the menu, which also offers this.
        views.pause.isVisible = width >= px(NARROW)
        val shownWidth = if (minimized) px(BUBBLE) else width
        val shownHeight = if (minimized) px(BUBBLE) else height
        x = x.coerceIn(0, maxOf(0, screen.widthPixels - shownWidth))
        y = y.coerceIn(0, maxOf(0, screen.heightPixels - shownHeight))
        window.attributes = window.attributes.also {
            it.x = x
            it.y = y
            it.width = shownWidth
            it.height = shownHeight
        }
    }

    private fun saveBounds() = settings.saveOverlayBounds(
        x, y, (width / density).roundToInt(), (height / density).roundToInt(),
    )

    private fun px(dp: Int) = (dp * density).roundToInt()

    // Taps are forwarded to performClick, so accessibility services still work.
    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(
        view: View,
        start: () -> Pair<Int, Int>,
        onDrag: (Int, Int, Int, Int) -> Unit,
        onTap: (() -> Unit)?,
    ) {
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var from = 0 to 0
        var dragging = false
        if (onTap != null) view.setOnClickListener { onTap() }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    from = start()
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > slop || abs(dy) > slop) {
                        if (!dragging) menu.close()
                        dragging = true
                    }
                    if (dragging) {
                        onDrag(from.first, from.second, dx.roundToInt(), dy.roundToInt())
                        applyBounds()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> when {
                    dragging -> saveBounds()
                    onTap != null && event.actionMasked == MotionEvent.ACTION_UP -> v.performClick()
                }
            }
            true
        }
    }

    private companion object {
        const val BLUR = 22
        const val NARROW = 230
        const val BUBBLE = 52
    }
}
