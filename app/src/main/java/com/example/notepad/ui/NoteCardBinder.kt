package com.example.notepad.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.HapticFeedbackConstants
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import com.example.notepad.R
import com.example.notepad.data.ChecklistItem
import com.example.notepad.data.DayMath
import com.example.notepad.data.Note
import com.example.notepad.databinding.ItemNoteBinding
import java.util.Calendar

/** Draws one note card, for both the paged notes list ([PagedNoteAdapter]) and the plain ones
 *  ([NoteAdapter]: search, widget picker). */
class NoteCardBinder(private val binding: ItemNoteBinding) {

    private val context: Context = binding.root.context
    private val metaViews =
        listOf(binding.lockMeta, binding.checklistMeta, binding.dateMeta, binding.repeatMeta, binding.folderMeta)

    init {
        // XML can't size a compound drawable, and the icons' own 24dp dwarfs this small text.
        val size = (16 * context.resources.displayMetrics.density).toInt()
        for (view in metaViews) {
            val icon = view.compoundDrawablesRelative[0] ?: continue
            icon.setBounds(0, 0, size, size)
            view.setCompoundDrawablesRelative(icon, null, null, null)
        }
    }

    fun bind(
        note: Note,
        isSelected: Boolean,
        inSelectionMode: Boolean,
        onClick: (Note) -> Unit,
        onTogglePin: (Note) -> Unit,
        onLongClick: (Note) -> Unit,
        highlight: String = "",
        folderName: String? = null
    ) {
        val isLocked = note.passwordHash.isNotEmpty()
        val isChecklist = note.type == Note.TYPE_CHECKLIST && !isLocked

        binding.titleView.text = highlighted(note.title, highlight)
        binding.titleView.isVisible = note.title.isNotBlank()
        val body = if (isLocked || isChecklist) "" else NoteFormatting.plainText(note.body, note.isFormatted)
        binding.bodyView.text = highlighted(body, highlight)
        binding.bodyView.isVisible = body.isNotBlank()

        val noteColor = NoteColors.resolveArgb(context, note)
        bindChecklist(note, isChecklist, noteColor)
        binding.lockMeta.show(if (isLocked) context.getString(R.string.note_locked_preview) else null)
        bindDate(note)
        binding.repeatMeta.show(
            if (note.repetition == Note.REPEAT_NONE) null
            else context.resources.getStringArray(R.array.repetition_short).getOrNull(note.repetition)
        )
        binding.folderMeta.show(folderName)
        binding.metaRow.isVisible = metaViews.any { it.isVisible }

        val surface = context.getColor(R.color.app_surface)
        binding.root.setCardBackgroundColor(NoteColors.cardTint(surface, noteColor))
        binding.root.strokeColor =
            if (isSelected) context.getColor(R.color.accent_text) else NoteColors.cardStroke(surface, noteColor)
        binding.root.strokeWidth = ((if (isSelected) 3 else 1) * context.resources.displayMetrics.density).toInt()
        binding.root.alpha = if (inSelectionMode && !isSelected) 0.6f else 1f
        binding.root.setOnClickListener { onClick(note) }
        binding.root.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onLongClick(note)
            true
        }

        binding.pinButton.setImageResource(if (note.pinned) R.drawable.ic_pin_filled else R.drawable.ic_pin_outline)
        binding.pinButton.contentDescription =
            context.getString(if (note.pinned) R.string.action_unpin else R.string.action_pin)
        binding.pinButton.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (inSelectionMode) onLongClick(note) else onTogglePin(note)
        }
    }

    private fun bindChecklist(note: Note, isChecklist: Boolean, noteColor: Int) {
        val (done, total) = if (isChecklist) ChecklistItem.countDone(note.body) else 0 to 0
        binding.checklistMeta.show(
            if (isChecklist) context.getString(R.string.checklist_progress, done, total) else null
        )
        binding.checklistProgress.isVisible = total > 0
        if (total > 0) {
            binding.checklistProgress.max = total
            binding.checklistProgress.progress = done
            val onSurface = context.getColor(R.color.on_surface)
            // Pulled toward the text color: a black or white note's bar would vanish otherwise.
            binding.checklistProgress.setIndicatorColor(NoteColors.blend(noteColor, onSurface, 0.35f))
            binding.checklistProgress.trackColor =
                NoteColors.blend(context.getColor(R.color.app_surface), onSurface, 0.15f)
        }
    }

    private fun bindDate(note: Note) {
        val today = DayMath.startOfToday()
        val date = NoteCardDate.of(note, today)
        val isLate = date != null && date.daysOverdue > 0 && CalendarPrefs.isOverdueHighlightEnabled(context)
        binding.dateMeta.show(date?.let {
            val day = when {
                isLate -> context.resources.getQuantityString(R.plurals.note_overdue_days, it.daysOverdue, it.daysOverdue)
                it.dayMillis == today -> context.getString(R.string.reminder_when_today)
                it.dayMillis == DayMath.addDays(today, 1) -> context.getString(R.string.reminder_when_tomorrow)
                else -> DateUtils.formatDateTime(
                    context, it.dayMillis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
                )
            }
            if (isLate || note.reminderTimeMinutes < 0) day else "$day, ${formatTimeOfDay(context, note.reminderTimeMinutes)}"
        })
        val color = ColorStateList.valueOf(
            context.getColor(if (isLate) R.color.note_card_overdue else R.color.note_card_meta)
        )
        binding.dateMeta.setTextColor(color)
        TextViewCompat.setCompoundDrawableTintList(binding.dateMeta, color)
    }

    private fun TextView.show(value: String?) {
        text = value.orEmpty()
        isVisible = !value.isNullOrBlank()
    }

    private fun highlighted(text: String, query: String): CharSequence {
        val start = if (query.isBlank()) -1 else text.indexOf(query, ignoreCase = true)
        if (start == -1) return text
        return SpannableString(text).apply {
            val end = start + query.length
            setSpan(BackgroundColorSpan(Color.YELLOW), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            // The dark theme's light text is unreadable on yellow.
            setSpan(ForegroundColorSpan(Color.BLACK), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}

/** [minutes] since midnight, in the phone's 12/24-hour format. */
internal fun formatTimeOfDay(context: Context, minutes: Int): String = DateFormat.getTimeFormat(context).format(
    Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, minutes / 60)
        set(Calendar.MINUTE, minutes % 60)
    }.time
)
