package com.livetranslator.app

import android.app.Dialog
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.Window
import android.view.WindowManager
import com.livetranslator.app.databinding.MenuRowBinding
import com.livetranslator.app.databinding.OverlayMenuBinding
import kotlin.math.roundToInt

/** All functions of the floating window, listed beside it, so they work whatever its size is. */
class CaptionMenu(
    private val context: Context,
    private val settings: Settings,
    private val actions: CaptionOverlay.Actions,
    private val onResizeClick: () -> Unit,
) {
    private val dialog = Dialog(context, R.style.GlassWindow)
    private val window: Window = checkNotNull(dialog.window)
    private val views = OverlayMenuBinding.inflate(LayoutInflater.from(dialog.context))
    private val density = context.resources.displayMetrics.density
    private var closedAt = 0L

    init {
        views.window.onClick(closes = true) { onResizeClick() }
        views.pause.onClick { actions.onPauseClick() }
        views.language.onClick { actions.onLanguageClick() }
        // Opens the system's question, which the menu would cover.
        views.source.onClick(closes = true) { actions.onSourceClick() }
        views.bilingual.onClick { settings.bilingual = !settings.bilingual }
        views.speak.onClick { actions.onSpeakClick() }
        views.app.onClick(closes = true) { actions.onOpenAppClick() }
        views.stop.onClick(closes = true) { actions.onCloseClick() }
        views.color.onClick { settings.captionColor = settings.captionColor.next() }
        views.textSmaller.setOnClickListener { changeTextSize(-2) }
        views.textLarger.setOnClickListener { changeTextSize(2) }

        dialog.setContentView(views.root)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener { closedAt = SystemClock.elapsedRealtime() }
        window.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        )
        window.setGravity(Gravity.TOP or Gravity.START)
    }

    /** @param anchor the floating window on the screen */
    fun toggle(anchor: Rect, minimized: Boolean, paused: Boolean) {
        // The touch that reaches the button has already closed the menu from outside.
        if (SystemClock.elapsedRealtime() - closedAt < REOPEN_MILLIS) return
        if (dialog.isShowing) {
            close()
            return
        }
        refresh(minimized, paused)
        // Always white, and denser than the captions: small text must stay readable over any video.
        window.setBackgroundDrawable(Glass.WHITE.background(maxOf(settings.overlayOpacity, 88), 20 * density, density))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window.setBackgroundBlurRadius((22 * density).roundToInt())
        place(anchor)
        dialog.show()
    }

    fun close() = dialog.dismiss()

    fun refresh(minimized: Boolean, paused: Boolean) {
        val on = R.string.menu_on
        val off = R.string.menu_off
        views.window.show(
            if (minimized) R.drawable.ic_caption else R.drawable.ic_minimize,
            if (minimized) R.string.action_expand else R.string.action_minimize,
        )
        views.pause.show(
            if (paused) R.drawable.ic_play else R.drawable.ic_pause,
            if (paused) R.string.action_resume else R.string.action_pause,
        )
        views.language.show(R.drawable.ic_language, R.string.menu_language, settings.lang.shortLabel)
        views.source.show(
            R.drawable.ic_mic, R.string.menu_source,
            if (settings.useMicrophone) R.string.source_mic_short else R.string.source_internal_short,
        )
        views.bilingual.show(
            R.drawable.ic_translate, R.string.menu_display,
            if (settings.bilingual) R.string.mode_bilingual else R.string.mode_translation,
        )
        views.speak.show(
            if (settings.speak) R.drawable.ic_volume_on else R.drawable.ic_volume_off,
            R.string.action_speak, if (settings.speak) on else off,
        )
        views.textSize.text = context.getString(R.string.menu_text_size, settings.textSize)
        views.color.show(R.drawable.ic_palette, R.string.caption_color, settings.captionColor.label)
        views.app.show(R.drawable.ic_settings, R.string.menu_app)
        views.stop.show(R.drawable.ic_close, R.string.action_stop)
    }

    /** Beside the window where there is room, otherwise over its edge. */
    private fun place(anchor: Rect) {
        val screen = context.resources.displayMetrics
        val gap = (6 * density).roundToInt()
        val width = (WIDTH * density).roundToInt()
        views.root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(screen.heightPixels, View.MeasureSpec.AT_MOST),
        )
        val height = views.root.measuredHeight
        window.attributes = window.attributes.also {
            it.width = width
            it.height = height
            it.x = when {
                anchor.right + gap + width <= screen.widthPixels -> anchor.right + gap
                anchor.left - gap - width >= 0 -> anchor.left - gap - width
                else -> maxOf(0, minOf(anchor.right, screen.widthPixels) - width)
            }
            val beside = it.x >= anchor.right || it.x + width <= anchor.left
            // Over the window, the menu starts below the bar that holds its button.
            val top = if (beside) anchor.top else anchor.top + (BAR * density).roundToInt()
            it.y = top.coerceIn(0, maxOf(0, screen.heightPixels - height))
        }
    }

    private fun changeTextSize(change: Int) {
        settings.textSize = (settings.textSize + change).coerceIn(Settings.MIN_TEXT, Settings.MAX_TEXT)
    }

    private fun MenuRowBinding.onClick(closes: Boolean = false, action: () -> Unit) = root.setOnClickListener {
        if (closes) close()
        action()
    }

    private fun MenuRowBinding.show(icon: Int, title: Int, value: Int? = null) {
        this.icon.setImageResource(icon)
        this.icon.setColorFilter(context.getColor(R.color.glass_text))
        this.title.setText(title)
        if (value != null) this.value.setText(value) else this.value.text = null
    }

    private companion object {
        const val WIDTH = 188
        const val BAR = 44
        const val REOPEN_MILLIS = 300
    }
}
