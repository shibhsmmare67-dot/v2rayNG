package com.livetranslator.app

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.livetranslator.app.databinding.ItemCaptionBinding
import com.livetranslator.app.databinding.OverlayBinding

/**
 * Shows the [transcript], both in the floating window and in the preview inside the app.
 *
 * It follows the newest sentence until the user scrolls up to read older ones.
 */
class CaptionPanel(
    private val views: OverlayBinding,
    private val settings: Settings,
    private val transcript: Transcript,
) {
    private val rows = Rows()
    private var following = true
    private var healthy = true

    /** Called when the captions are tapped. */
    var onTap: () -> Unit = {}

    init {
        val list = views.list
        list.layoutManager = LinearLayoutManager(list.context).apply { stackFromEnd = true }
        list.itemAnimator = null
        list.adapter = rows
        list.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(view: RecyclerView, state: Int) {
                    // Only the user drags; following scrolls by itself.
                    if (state == RecyclerView.SCROLL_STATE_DRAGGING) setFollowing(false)
                    if (state == RecyclerView.SCROLL_STATE_IDLE && !view.canScrollVertically(1)) setFollowing(true)
                }
            },
        )
        val taps = GestureDetector(
            list.context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(event: MotionEvent): Boolean {
                    onTap()
                    return false
                }
            },
        )
        list.addOnItemTouchListener(
            object : RecyclerView.SimpleOnItemTouchListener() {
                override fun onInterceptTouchEvent(view: RecyclerView, event: MotionEvent): Boolean {
                    taps.onTouchEvent(event)
                    return false
                }
            },
        )
        list.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) showNewest()
        }
        views.latest.setOnClickListener { setFollowing(true) }
        transcript.listener = object : Transcript.Listener {
            override fun onAdded(index: Int) {
                rows.notifyItemInserted(index)
                // It is no longer the newest and loses its emphasis.
                if (index > 0) rows.notifyItemChanged(index - 1)
                showNewest()
            }

            override fun onChanged(index: Int) {
                rows.notifyItemChanged(index)
                showNewest()
            }

            override fun onFirstRemoved() = rows.notifyItemRemoved(0)
        }
    }

    fun refreshSettings() {
        applyColors()
        views.title.text = buildString {
            append(views.root.context.getString(settings.lang.shortLabel))
            if (settings.cloudConfigured && settings.service != AiService.CUSTOM) {
                append(" · ").append(views.root.context.getString(settings.service.label))
            }
        }
        rows.notifyItemRangeChanged(0, rows.itemCount)
        showNewest()
    }

    /** @param text shown only when there is something the user should know. */
    fun setStatus(@StringRes text: Int?, healthy: Boolean) {
        views.status.isVisible = text != null
        if (text != null) views.status.setText(text)
        this.healthy = healthy
        applyColors()
    }

    /** The buttons and messages only have to suit the glass; the translation has the colour the user chose. */
    private fun applyColors() {
        val context = views.root.context
        val glass = settings.captionColor.glass
        val ink = context.getColor(glass.ink)
        listOf(views.menu, views.pause, views.minimize, views.close, views.bubble).forEach { it.setColorFilter(ink) }
        views.resize.setColorFilter(context.getColor(glass.dim))
        views.title.setTextColor(context.getColor(glass.dim))
        views.latest.backgroundTintList = ColorStateList.valueOf(ink)
        views.latest.setTextColor(glass.body)
        val state = if (healthy) ink else context.getColor(glass.problem)
        views.dot.setColorFilter(state)
        views.status.setTextColor(state)
        views.status.glow(glass)
    }

    /** Keeps text readable where a video of the same colour shows through. */
    private fun TextView.glow(glass: Glass) = setShadowLayer(GLOW, 0f, 0f, glass.body)

    private fun setFollowing(value: Boolean) {
        following = value
        views.latest.isVisible = !value
        showNewest()
    }

    private fun showNewest() {
        if (!following || rows.itemCount == 0) return
        views.list.scrollToPosition(rows.itemCount - 1)
        // A sentence taller than the window must show its end, where the news is.
        views.list.post { if (following) views.list.scrollBy(0, FAR) }
    }

    private inner class Rows : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = transcript.lines.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemCaptionBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val line = transcript.lines[position]
            val newest = position == itemCount - 1
            val size = settings.textSize.toFloat()
            val color = settings.captionColor
            holder.views.original.apply {
                text = line.original
                textSize = size * 0.78f
                setTextColor(context.getColor(color.glass.dim))
                glow(color.glass)
                // Without a translation yet, the original shows that something is being heard.
                isVisible = settings.bilingual || line.translation.isEmpty()
            }
            holder.views.translation.apply {
                text = line.translation
                textSize = size
                setTextColor(color.text)
                glow(color.glass)
                isVisible = line.translation.isNotEmpty()
                setTypeface(null, if (newest) Typeface.BOLD else Typeface.NORMAL)
            }
        }
    }

    private class Holder(val views: ItemCaptionBinding) : RecyclerView.ViewHolder(views.root)

    private companion object {
        const val FAR = 100_000
        const val GLOW = 6f
    }
}
