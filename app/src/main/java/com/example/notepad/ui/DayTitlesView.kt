package com.example.notepad.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextPaint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import com.example.notepad.R

/** One note as the calendar grid shows it. */
data class DayTitle(val text: String, val color: Int, val done: Boolean)

/**
 * The note titles inside one calendar day: a small colored bar per note, then "+2" for the ones
 * that don't fit. How many fit depends on the cell's height, so it's decided while drawing; a
 * cell too short for even one bar (landscape, small screens) shows a dot per note instead.
 *
 * Drawn by hand rather than built from TextViews: there are 42 of these on screen.
 */
class DayTitlesView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var titles: List<DayTitle> = emptyList()
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val dp = resources.displayMetrics.density
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, resources.displayMetrics)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val surface = context.getColor(R.color.app_background)
    private val onSurface = context.getColor(R.color.on_surface)
    private val muted = context.getColor(R.color.on_surface_variant)

    private val barHeight = textPaint.fontSpacing + 2 * dp
    private val gap = 2 * dp

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (titles.isEmpty()) return
        val shown = visibleCount(titles.size, height.toFloat(), barHeight + gap, textPaint.fontSpacing)
        if (shown == 0) {
            drawDots(canvas)
            return
        }
        var top = 0f
        for (title in titles.take(shown)) {
            drawBar(canvas, title, top)
            top += barHeight + gap
        }
        if (shown < titles.size) {
            textPaint.color = muted
            textPaint.isStrikeThruText = false
            val more = "+${titles.size - shown}"
            canvas.drawText(more, (width - textPaint.measureText(more)) / 2, top - textPaint.ascent(), textPaint)
        }
    }

    private fun drawBar(canvas: Canvas, title: DayTitle, top: Float) {
        val radius = 3 * dp
        fillPaint.color = NoteColors.blend(surface, title.color, if (title.done) 0.14f else 0.32f)
        canvas.drawRoundRect(0f, top, width.toFloat(), top + barHeight, radius, radius, fillPaint)
        fillPaint.color = NoteColors.accentFor(context, title.color)
        canvas.drawRect(0f, top, 2 * dp, top + barHeight, fillPaint)

        textPaint.color = if (title.done) muted else onSurface
        textPaint.isStrikeThruText = title.done
        canvas.save()
        canvas.clipRect(0f, top, width - dp, top + barHeight)
        canvas.drawText(title.text, 4 * dp, top + dp - textPaint.ascent(), textPaint)
        canvas.restore()
    }

    private fun drawDots(canvas: Canvas) {
        val dots = titles.take(3)
        val size = 6 * dp
        val space = 3 * dp
        var x = (width - (dots.size * size + (dots.size - 1) * space)) / 2 + size / 2
        for (dot in dots) {
            fillPaint.color = NoteColors.accentFor(context, dot.color)
            canvas.drawCircle(x, height - size / 2, size / 2, fillPaint)
            x += size + space
        }
    }

    companion object {
        /** How many of [count] bars, each [line] tall, fit in [available], leaving room for the
         *  "+N" text ([more] tall) whenever some have to be left out. */
        fun visibleCount(count: Int, available: Float, line: Float, more: Float): Int =
            if (count * line <= available) count
            else ((available - more) / line).toInt().coerceIn(0, count - 1)
    }
}
