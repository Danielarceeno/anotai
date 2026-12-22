package com.example.notepad.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.example.notepad.data.Note
import com.example.notepad.databinding.ItemNoteBinding

class NoteAdapter(
    private val onClick: (Note) -> Unit,
    private val onTogglePin: (Note) -> Unit = {},
    private val onLongClick: (Note) -> Unit = {}
) : RecyclerView.Adapter<NoteAdapter.ViewHolder>() {

    private var notes: List<Note> = emptyList()
    private var selectedIds: Set<Long> = emptySet()

    /** Query currently highlighted in results, or blank outside search. */
    var highlight: String = ""
        set(value) {
            field = value
            notifyItemRangeChanged(0, itemCount)
        }

    fun submitList(items: List<Note>) {
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = notes.size
            override fun getNewListSize() = items.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                notes[oldItemPosition].id == items[newItemPosition].id
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                notes[oldItemPosition] == items[newItemPosition]
        })
        notes = items
        diff.dispatchUpdatesTo(this)
    }

    /** Empty set means "not in selection mode" -- every card renders normally. */
    fun setSelection(ids: Set<Long>) {
        selectedIds = ids
        notifyItemRangeChanged(0, itemCount)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemNoteBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val note = notes[position]
        holder.card.bind(
            note, selectedIds.contains(note.id), selectedIds.isNotEmpty(), onClick, onTogglePin, onLongClick, highlight
        )
    }

    override fun getItemCount(): Int = notes.size

    class ViewHolder(binding: ItemNoteBinding) : RecyclerView.ViewHolder(binding.root) {
        val card = NoteCardBinder(binding)
    }
}
