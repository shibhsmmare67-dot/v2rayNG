package com.livetranslator.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import com.livetranslator.app.databinding.OverlayBinding
import kotlin.math.abs

/** The floating caption window. Main thread only. */
class CaptionOverlay(
    context: Context,
    private val settings: Settings,
    private val actions: Actions,
) {
    interface Actions {
        fun onLanguageClick()
        fun onSourceClick()
        fun onSpeakClick()
        fun onPauseClick()
        fun onCloseClick()
    }

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val views = OverlayBinding.inflate(LayoutInflater.from(context))
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        y = settings.overlayY
    }

    init {
        views.language.setOnClickListener { actions.onLanguageClick() }
        views.source.setOnClickListener { actions.onSourceClick() }
        views.speak.setOnClickListener { actions.onSpeakClick() }
        views.pause.setOnClickListener { actions.onPauseClick() }
        views.close.setOnClickListener { actions.onCloseClick() }
        views.bilingual.setOnClickListener {
            settings.bilingual = !settings.bilingual
            refreshSettings()
        }
        views.minimize.setOnClickListener { setMinimized(true) }
        makeDraggable(views.panel, onTap = null)
        makeDraggable(views.bubble) { setMinimized(false) }
        refreshSettings()
        windowManager.addView(views.root, params)
    }

    fun refreshSettings() {
        views.language.setText(settings.lang.shortLabel)
        views.source.setText(if (settings.useMicrophone) R.string.source_mic_short else R.string.source_internal_short)
        views.bilingual.setText(if (settings.bilingual) R.string.mode_bilingual else R.string.mode_translation)
        views.speak.setImageResource(if (settings.speak) R.drawable.ic_volume_on else R.drawable.ic_volume_off)
        views.original.isVisible = settings.bilingual && views.original.text.isNotEmpty()
        val size = settings.textSize.toFloat()
        views.translation.textSize = size
        views.original.textSize = size - 3
        views.previous.textSize = size - 4
    }

    fun setStatus(@StringRes text: Int, healthy: Boolean) {
        views.status.setText(text)
        val color = views.root.context.getColor(if (healthy) R.color.status_ok else R.color.status_problem)
        views.status.setTextColor(color)
    }

    fun setPaused(paused: Boolean) {
        views.pause.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        views.pause.contentDescription =
            views.root.context.getString(if (paused) R.string.action_resume else R.string.action_pause)
    }

    fun showOriginal(text: String) {
        views.original.text = text
        views.original.isVisible = settings.bilingual
    }

    fun showTranslation(text: String) {
        views.translation.text = text
    }

    fun showPrevious(text: String) {
        views.previous.text = text
        views.previous.isVisible = text.isNotEmpty()
    }

    fun remove() {
        settings.overlayY = params.y
        windowManager.removeView(views.root)
    }

    private fun setMinimized(minimized: Boolean) {
        views.panel.isVisible = !minimized
        views.bubble.isVisible = minimized
        // The window must shrink with the bubble or it would block touches beside it.
        params.width =
            if (minimized) WindowManager.LayoutParams.WRAP_CONTENT else WindowManager.LayoutParams.MATCH_PARENT
        params.x = 0
        windowManager.updateViewLayout(views.root, params)
    }

    // Taps are forwarded to performClick, so accessibility services still work.
    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(view: View, onTap: (() -> Unit)?) {
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        if (onTap != null) view.setOnClickListener { onTap() }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > slop || abs(dy) > slop) dragging = true
                    if (dragging) {
                        val bounds = v.resources.displayMetrics
                        if (views.bubble.isVisible) {
                            params.x = (startX + dx.toInt()).coerceIn(0, maxOf(0, bounds.widthPixels - v.width))
                        }
                        params.y = (startY + dy.toInt()).coerceIn(0, maxOf(0, bounds.heightPixels - v.height))
                        windowManager.updateViewLayout(views.root, params)
                    }
                }
                MotionEvent.ACTION_UP -> if (!dragging && onTap != null) v.performClick()
            }
            true
        }
    }
}
