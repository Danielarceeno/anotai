package com.example.notepad.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Paint
import android.text.format.DateUtils
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import com.example.notepad.R
import com.example.notepad.data.ChecklistItem
import com.example.notepad.data.DayMath
import com.example.notepad.data.Note
import com.example.notepad.data.RecurrenceUtils
import com.example.notepad.databinding.ItemDayNoteBinding
import com.example.notepad.databinding.SheetDayNotesBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * The panel that slides up when a calendar day is tapped: the notes due that day, each with a
 * "done" toggle (and one per checklist item), plus buttons to add a note or checklist on that
 * day. Long-pressing a note opens a quick-action menu (mark done, open reminder, remove).
 *
 * One instance is one open panel; [render] swaps the day it shows without closing it, which is
 * what the previous/next arrows rely on.
 */
class DayNotesPanel(private val context: Context, private val actions: Actions) {

    interface Actions {
        fun onNoteClick(note: Note)
        fun onToggleComplete(note: Note, dayMillis: Long, completed: Boolean)
        fun onToggleChecklistItem(note: Note, itemIndex: Int, checked: Boolean)
        fun onRemove(note: Note)
        fun onAdd(dayMillis: Long, noteType: Int)
        fun onShowDay(dayMillis: Long)
    }

    private val binding = SheetDayNotesBinding.inflate(LayoutInflater.from(context))
    private val dialog = BottomSheetDialog(context)

    val isShowing: Boolean get() = dialog.isShowing

    private var shownDay = 0L
    private var doneIds = mutableSetOf<Long>()

    init {
        dialog.setContentView(binding.root)
        dialog.window?.applySecureFlag(context)
        // Half-open would hide the add buttons on a day with several notes.
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }

    fun show() = dialog.show()

    fun dismiss() = dialog.dismiss()

    fun render(dayMillis: Long, notes: List<Note>, holidayName: String?) {
        binding.dayTitle.text = dayLabel(dayMillis)
        binding.holidayName.text = holidayName
        binding.holidayName.isVisible = holidayName != null

        binding.prevDayButton.setOnClickListener { actions.onShowDay(DayMath.addDays(dayMillis, -1)) }
        binding.nextDayButton.setOnClickListener { actions.onShowDay(DayMath.addDays(dayMillis, 1)) }
        binding.addTextButton.setOnClickListener { closeAnd { actions.onAdd(dayMillis, Note.TYPE_TEXT) } }
        binding.addChecklistButton.setOnClickListener { closeAnd { actions.onAdd(dayMillis, Note.TYPE_CHECKLIST) } }

        shownDay = dayMillis
        doneIds = doneIdsOf(notes)
        fun updateSummary() {
            binding.daySummary.text = if (notes.isEmpty()) {
                context.getString(R.string.day_empty)
            } else {
                context.resources.getQuantityString(R.plurals.day_summary, notes.size, doneIds.size, notes.size)
            }
        }
        updateSummary()

        binding.notesContainer.removeAllViews()
        binding.notesScroll.scrollTo(0, 0)
        for (note in notes) {
            addNote(note, dayMillis, isDone = note.id in doneIds) { done ->
                if (done) doneIds.add(note.id) else doneIds.remove(note.id)
                updateSummary()
            }
        }
    }

    /** Whether [notes], as stored now, disagree with the "done" toggles on screen: one was marked
     *  done from the notification while this panel was open. */
    fun isOutOfDate(notes: List<Note>): Boolean = doneIdsOf(notes) != doneIds

    private fun doneIdsOf(notes: List<Note>): MutableSet<Long> =
        notes.filter { RecurrenceUtils.isCompletedOn(it, shownDay) }.map { it.id }.toMutableSet()

    private fun addNote(note: Note, dayMillis: Long, isDone: Boolean, onDoneChanged: (Boolean) -> Unit) {
        val row = ItemDayNoteBinding.inflate(LayoutInflater.from(context), binding.notesContainer, false)
        val isLocked = note.passwordHash.isNotEmpty()
        val items = if (note.type == Note.TYPE_CHECKLIST && !isLocked) {
            ChecklistItem.parse(note.body).toMutableList()
        } else {
            mutableListOf()
        }

        row.noteTitle.text = NoteFormatting.displayTitle(context, note)
        row.pinIcon.isVisible = note.pinned
        showDetails(row.noteDetails, note, items)
        styleTitle(row.noteTitle, dayMillis, isDone)

        val color = NoteColors.accentFor(context, NoteColors.resolveArgb(context, note))
        TextViewCompat.setCompoundDrawableTintList(row.doneToggle, ColorStateList.valueOf(color))
        row.doneToggle.isChecked = isDone
        row.doneToggle.setOnCheckedChangeListener { button, checked ->
            button.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            styleTitle(row.noteTitle, dayMillis, checked)
            onDoneChanged(checked)
            actions.onToggleComplete(note, dayMillis, checked)
        }

        row.noteContent.setOnClickListener { closeAnd { actions.onNoteClick(note) } }
        row.noteContent.setOnLongClickListener { anchor ->
            showQuickActions(anchor, note, row.doneToggle)
            true
        }
        binding.notesContainer.addView(row.root)

        items.forEachIndexed { index, item ->
            val itemRow = LayoutInflater.from(context)
                .inflate(R.layout.item_day_checklist_item, binding.notesContainer, false) as CheckBox
            itemRow.text = item.text
            itemRow.isChecked = item.checked
            applyCompletedStyle(itemRow, item.checked)
            itemRow.setOnCheckedChangeListener { button, checked ->
                button.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                applyCompletedStyle(itemRow, checked)
                items[index] = items[index].copy(checked = checked)
                showDetails(row.noteDetails, note, items)
                actions.onToggleChecklistItem(note, index, checked)
            }
            binding.notesContainer.addView(itemRow)
        }
    }

    /** "Today, December 22", or the weekday in place of "Today" for any other day. */
    private fun dayLabel(dayMillis: Long): String {
        val today = DayMath.startOfToday()
        val date = DateUtils.formatDateTime(context, dayMillis, DateUtils.FORMAT_SHOW_DATE)
        val name = when (dayMillis) {
            today -> context.getString(R.string.reminder_when_today)
            DayMath.addDays(today, 1) -> context.getString(R.string.reminder_when_tomorrow)
            else -> DateUtils.formatDateTime(
                context, dayMillis, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY
            ).replaceFirstChar { it.uppercase() }
        }
        return context.getString(R.string.day_with_name, name, date)
    }

    private fun showDetails(view: TextView, note: Note, items: List<ChecklistItem>) {
        view.text = listOfNotNull(
            note.reminderTimeMinutes.takeIf { it >= 0 }?.let { formatTimeOfDay(context, it) },
            context.resources.getStringArray(R.array.repetition_short).getOrNull(note.repetition)
                ?.takeIf { note.repetition != Note.REPEAT_NONE },
            items.takeIf { it.isNotEmpty() }?.let { list ->
                context.getString(R.string.checklist_progress, list.count { it.checked }, list.size)
            }
        ).joinToString(" · ")
        view.isVisible = view.text.isNotEmpty()
    }

    /** Struck through once done; red while still open after its day has passed, unless that's
     *  turned off in Settings ([CalendarPrefs.isOverdueHighlightEnabled]). */
    private fun styleTitle(title: TextView, dayMillis: Long, isDone: Boolean) {
        applyCompletedStyle(title, isDone)
        val isOverdue = !isDone && dayMillis < DayMath.startOfToday() && CalendarPrefs.isOverdueHighlightEnabled(context)
        title.setTextColor(context.getColor(if (isOverdue) R.color.task_overdue_text else R.color.on_surface))
    }

    private fun applyCompletedStyle(view: TextView, completed: Boolean) {
        view.paintFlags = if (completed) {
            view.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        } else {
            view.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
        }
        view.alpha = if (completed) 0.6f else 1f
    }

    private fun showQuickActions(anchor: View, note: Note, doneToggle: CheckBox) {
        val isDone = doneToggle.isChecked
        val popup = PopupMenu(context, anchor)
        popup.menu.add(if (isDone) R.string.action_mark_undone else R.string.action_mark_done)
            .setOnMenuItemClickListener {
                doneToggle.isChecked = !isDone // its own listener saves it and restyles the row
                true
            }
        popup.menu.add(R.string.action_reminder).setOnMenuItemClickListener {
            closeAnd { actions.onNoteClick(note) }
            true
        }
        popup.menu.add(R.string.action_remove).setOnMenuItemClickListener {
            closeAnd { actions.onRemove(note) }
            true
        }
        popup.show()
    }

    private fun closeAnd(action: () -> Unit) {
        dismiss()
        action()
    }
}
