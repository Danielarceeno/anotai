package com.example.notepad.ui

import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import android.view.LayoutInflater
import android.view.ViewGroup
import com.example.notepad.data.Note
import com.example.notepad.databinding.ItemNoteBinding

/**
 * [MainActivity]'s paged counterpart to [NoteAdapter] (which [SearchActivity] still uses
 * unpaged, since a search result set is small enough not to need it). Same card rendering as
 * [NoteAdapter] (both use [NoteCardBinder]), just driven by [androidx.paging.PagingData] instead of a plain
 * `List<Note>`, so it can't share that class directly -- [PagingDataAdapter] and
 * [RecyclerView.Adapter] have incompatible submission APIs (`submitData` vs `submitList`).
 */
class PagedNoteAdapter(
    private val onClick: (Note) -> Unit,
    private val onTogglePin: (Note) -> Unit,
    private val onLongClick: (Note) -> Unit
) : PagingDataAdapter<Note, PagedNoteAdapter.ViewHolder>(DIFF_CALLBACK) {

    private var selectedIds: Set<Long> = emptySet()

    /** Shown on each card; left empty inside a single folder's list, where it says nothing new. */
    var folderNames: Map<Long, String> = emptyMap()
        set(value) {
            if (field == value) return
            field = value
            notifyItemRangeChanged(0, itemCount)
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
        val note = getItem(position) ?: return
        holder.card.bind(
            note, selectedIds.contains(note.id), selectedIds.isNotEmpty(), onClick, onTogglePin, onLongClick,
            folderName = folderNames[note.folderId]
        )
    }

    class ViewHolder(binding: ItemNoteBinding) : RecyclerView.ViewHolder(binding.root) {
        val card = NoteCardBinder(binding)
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<Note>() {
            override fun areItemsTheSame(oldItem: Note, newItem: Note) = oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: Note, newItem: Note) = oldItem == newItem
        }
    }
}
