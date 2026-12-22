package com.example.notepad.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import com.example.notepad.R

/** Draws "Pinned" / "Others" above the first card of each group, only when something is pinned.
 *  Drawn rather than added as list rows so adapter positions keep mapping one to one to notes. */
class PinnedHeaderDecoration(
    private val context: Context,
    private val isPinnedAt: (Int) -> Boolean?
) : RecyclerView.ItemDecoration() {

    private val metrics = context.resources.displayMetrics
    private val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, metrics)
        color = context.getColor(R.color.on_surface_variant)
        isFakeBoldText = true
    }
    private val gap = (8 * metrics.density).toInt()
    private val height = (paint.fontSpacing + 2 * gap).toInt()

    private fun headerAt(position: Int): String? {
        val pinned = isPinnedAt(position) ?: return null
        return when {
            position == 0 -> if (pinned) context.getString(R.string.notes_section_pinned) else null
            !pinned && isPinnedAt(position - 1) == true -> context.getString(R.string.notes_section_others)
            else -> null
        }
    }

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        if (headerAt(parent.getChildAdapterPosition(view)) != null) outRect.top = height
    }

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        for (i in 0 until parent.childCount) {
            val view = parent.getChildAt(i)
            val text = headerAt(parent.getChildAdapterPosition(view)) ?: continue
            val isRtl = parent.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val x = if (isRtl) view.right - gap - paint.measureText(text) else (view.left + gap).toFloat()
            c.drawText(text, x, view.top - gap - paint.descent(), paint)
        }
    }
}
