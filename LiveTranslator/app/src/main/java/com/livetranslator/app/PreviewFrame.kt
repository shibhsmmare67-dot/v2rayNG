package com.livetranslator.app

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout

/** A picture of controls: touches go to whatever contains it, and children may be oversized. */
class PreviewFrame(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    override fun dispatchTouchEvent(event: MotionEvent) = false

    override fun measureChildWithMargins(child: View, widthSpec: Int, usedWidth: Int, heightSpec: Int, usedHeight: Int) {
        val params = child.layoutParams
        child.measure(
            MeasureSpec.makeMeasureSpec(maxOf(0, params.width), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(maxOf(0, params.height), MeasureSpec.EXACTLY),
        )
    }
}
