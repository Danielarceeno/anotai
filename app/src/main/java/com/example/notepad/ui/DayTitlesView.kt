package com.example.notepad.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import com.example.notepad.R
import com.example.notepad.data.Holiday

/** One note as the calendar grid shows it. */
data class DayTitle(val text: String, val color: Int, val done: Boolean)

/**
 * The note titles inside one calendar day: a small colored bar per note, then "+2" for the ones
 * that don't fit. How many fit depends on the cell's height, so it's decided while drawing; a
 * cell too short for even one bar (landscape, small screens) shows a dot per note instead.
 *
 * A holiday's name goes above them, as plain centered text with no bar so it doesn't look like a
 * note: bold green for a national holiday, gray for the other dates. It's never part of "+2", and
 * takes a second line only when that doesn't cost a note its place.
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

    var holiday: Holiday? = null
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val dp = resources.displayMetrics.density
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, resources.displayMetrics)
    }
    private val holidayPaint = TextPaint(textPaint).apply { textAlign = Paint.Align.CENTER }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val surface = context.getColor(R.color.app_background)
    private val onSurface = context.getColor(R.color.on_surface)
    private val muted = context.getColor(R.color.on_surface_variant)

    private val holidayColor = context.getColor(R.color.calendar_holiday_number)

    private val barHeight = textPaint.fontSpacing + 2 * dp
    private val gap = 2 * dp

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val holidayHeight = holiday?.let { drawHoliday(canvas, it) } ?: 0f
        if (titles.isEmpty()) return
        val shown = visibleCount(titles.size, height - holidayHeight, barHeight + gap, textPaint.fontSpacing)
        if (shown == 0) {
            drawDots(canvas)
            return
        }
        var top = holidayHeight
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

    /** Returns the height it took, 0 if there was no room for it. */
    private fun drawHoliday(canvas: Canvas, holiday: Holiday): Float {
        val isNational = holiday.kind == Holiday.Kind.NATIONAL
        holidayPaint.color = if (isNational) holidayColor else muted
        holidayPaint.typeface = if (isNational) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        holidayPaint.textScaleX = 1f
        val fits = { text: String -> holidayPaint.measureText(text) * MIN_TEXT_SCALE <= width }

        val lineHeight = holidayPaint.fontSpacing
        var lines = holidayLines(holiday, maxLines = 2, fits)
        val count = holidayLineCount(lines.size, titles.size, height.toFloat(), lineHeight, barHeight + gap, DOT_DP * dp)
        if (count == 0) return 0f
        if (count < lines.size) lines = holidayLines(holiday, count, fits)

        // Slightly condensed if that's what it takes; "…" only past that.
        val widest = lines.maxOf { holidayPaint.measureText(it) }
        if (widest > width) holidayPaint.textScaleX = (width / widest).coerceAtLeast(MIN_TEXT_SCALE)
        lines.forEachIndexed { index, line ->
            val text = TextUtils.ellipsize(line, holidayPaint, width.toFloat(), TextUtils.TruncateAt.END).toString()
            canvas.drawText(text, width / 2f, index * lineHeight - holidayPaint.ascent(), holidayPaint)
        }
        return count * lineHeight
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
        val size = DOT_DP * dp
        val space = 3 * dp
        var x = (width - (dots.size * size + (dots.size - 1) * space)) / 2 + size / 2
        for (dot in dots) {
            fillPaint.color = NoteColors.accentFor(context, dot.color)
            canvas.drawCircle(x, height - size / 2, size / 2, fillPaint)
            x += size + space
        }
    }

    companion object {
        private const val DOT_DP = 6f
        private const val MIN_TEXT_SCALE = 0.85f

        /** How many of [count] bars, each [line] tall, fit in [available], leaving room for the
         *  "+N" text ([more] tall) whenever some have to be left out. */
        fun visibleCount(count: Int, available: Float, line: Float, more: Float): Int =
            if (count * line <= available) count
            else ((available - more) / line).toInt().coerceIn(0, count - 1)

        /** How many lines of the holiday's name to show, out of the [wanted] ones it'd like: all
         *  the notes come first, then a single line as long as the notes still get at least
         *  their [dots], and none at all in a cell too short for even that. */
        fun holidayLineCount(
            wanted: Int, notes: Int, available: Float, nameLine: Float, noteLine: Float, dots: Float
        ): Int = (wanted downTo 1).firstOrNull { notes * noteLine <= available - it * nameLine }
            ?: if (nameLine + dots <= available) 1 else 0

        /** The full name over at most [maxLines] lines if every line [fits], else the short one. */
        fun holidayLines(holiday: Holiday, maxLines: Int, fits: (String) -> Boolean): List<String> =
            wrap(holiday.name, maxLines, fits).takeIf { it.all(fits) } ?: wrap(holiday.shortName, maxLines, fits)

        /** Breaks [text] between words; whatever doesn't fit stays on the last line. */
        private fun wrap(text: String, maxLines: Int, fits: (String) -> Boolean): List<String> {
            val lines = mutableListOf<String>()
            for (word in text.split(' ')) {
                val joined = lines.lastOrNull()?.let { "$it $word" }
                if (joined != null && (fits(joined) || lines.size == maxLines)) lines[lines.lastIndex] = joined
                else lines += word
            }
            return lines
        }
    }
}
