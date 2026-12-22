package com.example.notepad.ui

import android.annotation.SuppressLint
import android.graphics.Paint
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.example.notepad.R
import com.example.notepad.data.ChecklistItem
import com.example.notepad.databinding.ItemChecklistAddBinding
import com.example.notepad.databinding.ItemChecklistBinding

/**
 * Shows the open items, then the "add item" row, then the done ones under a "Done (2)" heading.
 *
 * That grouping is only how it looks: [items] keeps the user's own order, which is what gets
 * saved, so unchecking an item puts it back where it was. [rows] maps one to the other.
 *
 * The "add item" row ([VIEW_TYPE_ADD]) is part of the same list, not a separate input bar.
 * Submitting it (IME "Next") calls [addItem], which inserts a real row just above it, and it
 * stays there, cleared and focused, so adding several items in a row is one continuous flow.
 */
class ChecklistAdapter(
    private val items: MutableList<ChecklistItem>,
    private val onStartDrag: (RecyclerView.ViewHolder) -> Unit = {}
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** [id] is stable while the screen is open, [index] points into [items], and [state] is what
     *  the row must be rebound for (typing isn't: the row's own EditText already shows it). */
    private data class Row(val type: Int, val id: Long, val index: Int, val state: Any? = null)

    /** One per entry of [items], always changed together with it. */
    private val ids = mutableListOf<Long>()
    private var nextId = 0L
    private var rows: List<Row> = emptyList()

    init {
        items.forEach { _ -> ids.add(nextId++) }
        rows = buildRows()
    }

    /** Typed into the "add item" row but not submitted yet. Kept here, not only in the EditText,
     *  so it survives that row being rebound or recycled (scrolled away), and so the editor can
     *  include it when saving. */
    var pendingItemText: String = ""
        private set

    private fun buildRows(): List<Row> {
        val (done, open) = items.indices
            .map { Row(VIEW_TYPE_ITEM, ids[it], it, items[it].checked) }
            .partition { items[it.index].checked }
        val heading = if (done.isEmpty()) emptyList() else listOf(Row(VIEW_TYPE_HEADER, -2, -1, done.size))
        return open + Row(VIEW_TYPE_ADD, -1, -1) + heading + done
    }

    private fun refresh() {
        val old = rows
        val new = buildRows()
        rows = new
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = new.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int) =
                old[oldPos].type == new[newPos].type && old[oldPos].id == new[newPos].id
            override fun areContentsTheSame(oldPos: Int, newPos: Int) = old[oldPos].state == new[newPos].state
            // Any payload makes the row keep its own view, and with it the keyboard focus.
            override fun getChangePayload(oldPos: Int, newPos: Int) = Unit
        }).dispatchUpdatesTo(this)
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int = rows[position].type

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_ADD -> AddViewHolder(ItemChecklistAddBinding.inflate(inflater, parent, false))
            VIEW_TYPE_HEADER -> HeaderViewHolder(inflater.inflate(R.layout.item_checklist_header, parent, false) as TextView)
            else -> ViewHolder(ItemChecklistBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is ViewHolder -> holder.bind(items[rows[position].index])
            is AddViewHolder -> holder.bind()
            is HeaderViewHolder -> holder.bind(rows[position].state as Int)
        }
    }

    fun addItem(text: String) {
        items.add(ChecklistItem(text, checked = false))
        ids.add(nextId++)
        refresh()
    }

    /** Only ever called once, to load a note's items when the editor first opens, so a full
     *  reset is correct here -- there's no previous content on screen to diff against. */
    @SuppressLint("NotifyDataSetChanged")
    fun setItems(newItems: List<ChecklistItem>) {
        items.clear()
        ids.clear()
        items.addAll(newItems)
        newItems.forEach { _ -> ids.add(nextId++) }
        rows = buildRows()
        notifyDataSetChanged()
    }

    /** Only open items can be dragged, and only among themselves. */
    fun canDrag(position: Int): Boolean =
        rows.getOrNull(position)?.let { it.type == VIEW_TYPE_ITEM && !items[it.index].checked } ?: false

    /** Called by the [androidx.recyclerview.widget.ItemTouchHelper] while a drag is in progress. */
    fun moveItem(fromPosition: Int, toPosition: Int) {
        if (!canDrag(fromPosition) || !canDrag(toPosition)) return
        val from = rows[fromPosition].index
        val to = rows[toPosition].index
        items.add(to, items.removeAt(from))
        ids.add(to, ids.removeAt(from))
        rows = buildRows()
        notifyItemMoved(fromPosition, toPosition)
    }

    private fun EditText.setTextIfDifferent(value: String) {
        if (text.toString() == value) return
        setText(value)
        setSelection(value.length)
    }

    inner class ViewHolder(private val binding: ItemChecklistBinding) : RecyclerView.ViewHolder(binding.root) {
        private var watcher: TextWatcher? = null

        /** Where this row's item is in [items] right now, or null if the row is on its way out. */
        private fun itemIndex(): Int? = rows.getOrNull(bindingAdapterPosition)?.index?.takeIf { it >= 0 }

        @SuppressLint("ClickableViewAccessibility")
        fun bind(item: ChecklistItem) {
            // Both off first: this view may have been showing another item until now.
            watcher?.let { binding.itemText.removeTextChangedListener(it) }
            binding.checkBox.setOnCheckedChangeListener(null)

            binding.dragHandle.visibility = if (item.checked) View.INVISIBLE else View.VISIBLE
            binding.dragHandle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) onStartDrag(this)
                false
            }

            binding.checkBox.isChecked = item.checked
            binding.checkBox.contentDescription = item.text
            binding.itemText.setTextIfDifferent(item.text)
            showAsDone(item.checked)

            binding.checkBox.setOnCheckedChangeListener { _, isChecked ->
                val index = itemIndex() ?: return@setOnCheckedChangeListener
                items[index] = items[index].copy(checked = isChecked)
                refresh()
            }

            binding.removeButton.setOnClickListener {
                val index = itemIndex() ?: return@setOnClickListener
                items.removeAt(index)
                ids.removeAt(index)
                refresh()
            }

            val newWatcher = object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val index = itemIndex() ?: return
                    items[index] = items[index].copy(text = s.toString())
                    binding.checkBox.contentDescription = s.toString()
                }
            }
            binding.itemText.addTextChangedListener(newWatcher)
            watcher = newWatcher
        }

        private fun showAsDone(done: Boolean) {
            val text = binding.itemText
            text.paintFlags = if (done) {
                text.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            } else {
                text.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
            }
            text.setTextColor(text.context.getColor(if (done) R.color.on_surface_variant else R.color.on_surface))
        }
    }

    class HeaderViewHolder(private val view: TextView) : RecyclerView.ViewHolder(view) {
        fun bind(doneCount: Int) {
            view.text = view.context.getString(R.string.checklist_done_heading, doneCount)
        }
    }

    inner class AddViewHolder(private val binding: ItemChecklistAddBinding) : RecyclerView.ViewHolder(binding.root) {
        private var watcher: TextWatcher? = null

        fun bind() {
            watcher?.let { binding.newItemText.removeTextChangedListener(it) }
            binding.newItemText.setTextIfDifferent(pendingItemText)
            val newWatcher = object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    pendingItemText = s.toString()
                }
            }
            binding.newItemText.addTextChangedListener(newWatcher)
            watcher = newWatcher
            binding.newItemText.setOnEditorActionListener { textView, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_NEXT) {
                    val text = textView.text.toString()
                    if (text.isNotBlank()) {
                        // Cleared here, not left to a rebind: inserting the new row above doesn't
                        // rebind this one, and leftover text would be saved as a second item.
                        textView.text = ""
                        addItem(text)
                    }
                    true
                } else {
                    false
                }
            }
        }
    }

    companion object {
        const val VIEW_TYPE_ITEM = 0
        const val VIEW_TYPE_ADD = 1
        const val VIEW_TYPE_HEADER = 2
    }
}
