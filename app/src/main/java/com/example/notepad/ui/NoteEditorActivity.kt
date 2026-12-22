package com.example.notepad.ui

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.notepad.NotepadApplication
import com.example.notepad.R
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.ChecklistItem
import com.example.notepad.data.Folder
import com.example.notepad.data.FolderRepository
import com.example.notepad.data.DayMath
import com.example.notepad.data.Note
import com.example.notepad.data.NoteEdits
import com.example.notepad.data.NoteRepository
import com.example.notepad.data.NoteZone
import com.example.notepad.databinding.ActivityNoteEditorBinding
import androidx.test.espresso.idling.CountingIdlingResource
import com.example.notepad.notification.NoteReminderScheduler
import com.example.notepad.notification.ReminderNotifier
import com.example.notepad.security.PasswordHasher
import com.example.notepad.security.PasswordHasher.fromHex
import com.example.notepad.security.PasswordHasher.toHex
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Create/edit screen. Autosaves on exit (back press or losing focus),
 * mirroring how ColorNote itself has no explicit "Save" button: a note
 * is written as soon as there's a title or body and discarded if both
 * stay empty.
 */
class NoteEditorActivity : LockGuardedActivity() {

    private lateinit var binding: ActivityNoteEditorBinding
    private lateinit var repository: NoteRepository
    private lateinit var folderRepository: FolderRepository
    private lateinit var checklistAdapter: ChecklistAdapter
    private val checklistItems = mutableListOf<ChecklistItem>()

    // @Volatile: set by the background save and read by onSaveInstanceState on the main thread.
    @Volatile private var note: Note? = null
    /** True until an existing note's row has been read. The restored views already show its title by
     *  then, so a save would take it for a new note and insert it again (or write its body empty). */
    private var isLoading = false
    /** The zone the days on this screen are midnights of, in case it changes while it's open. */
    private val openedInZone = java.util.TimeZone.getDefault()
    private var isDeleting = false
    /** Guards saveIfNeeded() against firing twice close together (see its own comment) --
     *  true from the moment a save/delete coroutine is launched until it finishes. */
    private var saveInFlight = false
    private var selectedColorIndex = 0
    /** Free RGB color picked via [openColorPickerDialog], or null to use [selectedColorIndex]
     *  into the fixed palette instead -- mutually exclusive with it, see [selectCustomColor]. */
    private var selectedCustomColor: Int? = null
    private lateinit var customColorButton: ImageView
    private lateinit var customColorRing: View
    private var isNoteLocked = false
    private var noteType = Note.TYPE_TEXT
    private var selectedDueDate = 0L
    private var selectedRepetition = Note.REPEAT_NONE
    private var selectedRepeatUntil = 0L
    private var selectedReminderTimeMinutes = -1
    private var selectedReminderEndTimeMinutes = -1
    private var selectedFolderId = 0L
    private var selectedImagePath = ""
    private var selectedPasswordHash = ""
        set(value) {
            field = value
            updateSecureFlag()
            binding.passwordButton.contentDescription = getString(
                if (value.isEmpty()) R.string.action_set_note_password else R.string.action_remove_note_password
            )
        }
    private var selectedPinned = false
        set(value) {
            field = value
            binding.pinButton.setImageResource(if (value) R.drawable.ic_pin_filled else R.drawable.ic_pin_outline)
            binding.pinButton.contentDescription = getString(if (value) R.string.action_unpin else R.string.action_pin)
        }
    override val showsPasswordProtectedNote get() = selectedPasswordHash.isNotEmpty()
    private var selectedPasswordSalt = ""
    /** Set synchronously (on this thread, before the actual DB write is even launched) the
     *  moment a brand-new note's *first* save begins, to exactly the uuid that save's draft
     *  [Note] will have -- [Note.uuid] defaults to a fresh random one at construction time,
     *  normally generated too late (inside the background save coroutine) for anything
     *  synchronous like [onSaveInstanceState] to have caught it otherwise. Without this, a config
     *  change (or process death) arriving between that first save starting and [onCreate]'s next
     *  run has no way to know this not-yet-identified note already has a row in flight -- its
     *  [EXTRA_NOTE_ID]-less Intent looks exactly like "create a new note" again, and the next save
     *  duplicates it. Cleared once [loadNoteIntoUi] actually finds the row. */
    @Volatile private var pendingNewNoteUuid: String? = null
    private val colorSwatches = mutableListOf<ImageView>()
    private val colorRings = mutableListOf<View>()

    private val checklistTouchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
    ) {
        override fun onMove(
            recyclerView: androidx.recyclerview.widget.RecyclerView,
            viewHolder: androidx.recyclerview.widget.RecyclerView.ViewHolder,
            target: androidx.recyclerview.widget.RecyclerView.ViewHolder
        ): Boolean {
            checklistAdapter.moveItem(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
            return true
        }

        // Never the "add item" row, the heading or a done item: see ChecklistAdapter.canDrag.
        override fun getDragDirs(
            recyclerView: androidx.recyclerview.widget.RecyclerView,
            viewHolder: androidx.recyclerview.widget.RecyclerView.ViewHolder
        ): Int = if (checklistAdapter.canDrag(viewHolder.bindingAdapterPosition)) {
            super.getDragDirs(recyclerView, viewHolder)
        } else 0

        override fun canDropOver(
            recyclerView: androidx.recyclerview.widget.RecyclerView,
            current: androidx.recyclerview.widget.RecyclerView.ViewHolder,
            target: androidx.recyclerview.widget.RecyclerView.ViewHolder
        ): Boolean = checklistAdapter.canDrag(target.bindingAdapterPosition)

        override fun onSwiped(viewHolder: androidx.recyclerview.widget.RecyclerView.ViewHolder, direction: Int) {}
    })

    private val reminderLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data ?: return@registerForActivityResult
        selectedDueDate = data.getLongExtra(ReminderActivity.EXTRA_DUE_DATE, 0L)
        selectedRepetition = data.getIntExtra(ReminderActivity.EXTRA_REPETITION, Note.REPEAT_NONE)
        selectedRepeatUntil = data.getLongExtra(ReminderActivity.EXTRA_REPEAT_UNTIL, 0L)
        selectedReminderTimeMinutes = data.getIntExtra(ReminderActivity.EXTRA_REMINDER_TIME_MINUTES, -1)
        selectedReminderEndTimeMinutes = data.getIntExtra(ReminderActivity.EXTRA_REMINDER_END_TIME_MINUTES, -1)
        updateReminderRowText()
    }

    private val imagePickLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) copyImageIntoStorage(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Only the first time: once this screen has been left, the shared text is already a note.
        val shared = if (savedInstanceState == null) SharedNote.from(intent) else null
        if (redirectToLockScreenIfLocked(shared)) return
        binding = ActivityNoteEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val db = AppDatabase.getInstance(this)
        repository = NoteRepository(db.noteDao(), applicationContext, db.noteTombstoneDao())
        folderRepository = FolderRepository(db.folderDao(), db.noteDao())

        binding.folderRow.setOnClickListener { showFolderPicker() }
        binding.photoButton.setOnClickListener { imagePickLauncher.launch("image/*") }
        binding.reminderButton.setOnClickListener { openReminderScreen() }
        binding.passwordButton.setOnClickListener { togglePassword() }
        binding.pinButton.setOnClickListener { selectedPinned = !selectedPinned }
        // Wraps a long title but still has no line breaks: a multi-line inputType would allow them.
        binding.titleInput.setHorizontallyScrolling(false)
        binding.titleInput.maxLines = 4
        binding.removeImageButton.setOnClickListener { removeImage() }

        binding.doneButton.setOnClickListener {
            // Not calling saveIfNeeded() here: finish() below triggers onPause(), which already
            // calls it -- calling it both here and from onPause() raced two saveIfNeeded()
            // invocations against each other (both would still see the not-yet-assigned `note`
            // as null before the first one's async insert finished), inserting the same new note
            // twice. onPause() alone is both necessary and sufficient, for every way this screen
            // can go away (done button, back press, home button, switching apps).
            finish()
        }
        binding.colorToggleContainer.setOnClickListener { toggleColorRow() }
        binding.overflowButton.setOnClickListener { showOverflowMenu() }
        binding.boldButton.setOnClickListener { NoteFormatting.toggleBold(binding.bodyInput) }
        binding.italicButton.setOnClickListener { NoteFormatting.toggleItalic(binding.bodyInput) }
        binding.underlineButton.setOnClickListener { NoteFormatting.toggleUnderline(binding.bodyInput) }

        onBackPressedDispatcher.addCallback(this) {
            // See the doneButton listener above: onPause() (triggered once the back press
            // actually finishes this activity, below) already calls saveIfNeeded() -- an
            // explicit call here too was the other half of the same double-insert race.
            isEnabled = false
            onBackPressedDispatcher.onBackPressed()
        }

        setupChecklist()
        buildColorRow()
        updateReminderRowText()
        binding.reminderRow.setOnClickListener { openReminderScreen() }

        binding.unlockNoteButton.setOnClickListener { tryUnlockNote() }

        val noteId = intent.getLongExtra(EXTRA_NOTE_ID, -1L)
        // See pendingNewNoteUuid's own doc: a brand-new note that already got its first
        // (async) save before this exact Activity instance existed -- a config change, or
        // process death, recreating it before EXTRA_NOTE_ID was ever known -- carries its uuid
        // here instead, so it can be found and treated as existing rather than inserted again.
        val pendingUuid = savedInstanceState?.getString(KEY_PENDING_NEW_NOTE_UUID)
        if (noteId != -1L) {
            isLoading = true
            lifecycleScope.launch { loadNoteIntoUi(saveMutex.withLock { repository.getById(noteId) }) }
        } else if (pendingUuid != null) {
            // Right away, not once the lookup returns: this instance may be recreated before that.
            pendingNewNoteUuid = pendingUuid
            isLoading = true
            lifecycleScope.launch {
                val found = saveMutex.withLock { repository.getByUuid(pendingUuid) }
                if (found?.activeState == Note.ACTIVE) {
                    loadNoteIntoUi(found)
                } else if (found != null) {
                    // Emptied, and so trashed, before the recreation: whatever comes next is a new note.
                    pendingNewNoteUuid = null
                    setUpAsNewNote()
                } else {
                    // The insert hasn't landed yet (a second config change arriving faster than
                    // the first save's background write) -- keep carrying the same uuid forward
                    // instead of falling back to a plain new note, so the next attempt (or the
                    // save this onCreate's own setup will trigger) still has a chance to match it.
                    setUpAsNewNote()
                }
            }
        } else {
            setUpAsNewNote()
            if (shared != null) {
                binding.titleInput.setText(shared.title)
                binding.bodyInput.setText(shared.body)
            }
        }
    }

    /** Populates every field from an already-saved [loaded] note -- shared by the normal
     *  [EXTRA_NOTE_ID] path and the [pendingNewNoteUuid] recovery path, which both end up with a
     *  real [Note] to show, just found a different way. */
    private fun loadNoteIntoUi(loaded: Note?) {
        note = loaded
        isLoading = false
        pendingNewNoteUuid = null
        binding.titleInput.setText(loaded?.title.orEmpty())
        noteType = loaded?.type ?: Note.TYPE_TEXT
        selectedDueDate = loaded?.dueDate ?: 0L
        selectedRepetition = loaded?.repetition ?: Note.REPEAT_NONE
        selectedRepeatUntil = loaded?.repeatUntil ?: 0L
        selectedReminderTimeMinutes = loaded?.reminderTimeMinutes ?: -1
        selectedReminderEndTimeMinutes = loaded?.reminderEndTimeMinutes ?: -1
        selectedFolderId = loaded?.folderId ?: 0L
        selectedImagePath = loaded?.imagePath ?: ""
        selectedPinned = loaded?.pinned ?: false
        selectedPasswordHash = loaded?.passwordHash ?: ""
        selectedPasswordSalt = loaded?.passwordSalt ?: ""
        // While locked, the body/checklist is never loaded into the UI at all (not just
        // visually hidden) -- so the protected content never sits in a visible EditText
        // or the accessibility tree until the right password is entered.
        isNoteLocked = selectedPasswordHash.isNotEmpty()
        updateFolderRowText()
        applyTypeVisibility()
        updateReminderRowText()
        if (!isNoteLocked) loadBodyIntoViews()
        binding.overflowButton.visibility = View.VISIBLE
        val customColor = loaded?.customColorArgb
        if (customColor != null) selectCustomColor(customColor) else selectColor(loaded?.colorIndex ?: lastUsedColorIndex())
    }

    private fun setUpAsNewNote() {
        isLoading = false
        noteType = intent.getIntExtra(EXTRA_NOTE_TYPE, Note.TYPE_TEXT)
        selectedDueDate = intent.getLongExtra(EXTRA_DUE_DATE, 0L)
        selectedFolderId = intent.getLongExtra(EXTRA_FOLDER_ID, 0L)
        applyTypeVisibility()
        updateReminderRowText()
        updateFolderRowText()
        // New note: pick up on the color the user picked last time, rather than
        // always resetting to the same default, so a color scheme sticks across notes.
        selectColor(lastUsedColorIndex())
    }

    /** Persists [pendingNewNoteUuid] (if this Activity has a not-yet-identified new note in
     *  flight) across a config change or process death, so [onCreate] can find that note's row
     *  again instead of inserting a duplicate -- see that field's own doc. Also once it's saved,
     *  which can happen before this runs: the Intent still says "new note". The uuid is read before
     *  [note] because the save sets them in the opposite order, so one of the two is always there. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        (pendingNewNoteUuid ?: note?.uuid)?.let { outState.putString(KEY_PENDING_NEW_NOTE_UUID, it) }
    }

    private fun setupChecklist() {
        checklistAdapter = ChecklistAdapter(
            checklistItems,
            onStartDrag = { holder -> checklistTouchHelper.startDrag(holder) }
        )
        binding.checklistRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.checklistRecyclerView.adapter = checklistAdapter
        checklistTouchHelper.attachToRecyclerView(binding.checklistRecyclerView)
    }

    private fun applyTypeVisibility() {
        val isChecklist = noteType == Note.TYPE_CHECKLIST
        binding.lockOverlay.isVisible = isNoteLocked
        binding.bodyScroll.isVisible = !isNoteLocked && !isChecklist
        binding.checklistRecyclerView.isVisible = !isNoteLocked && isChecklist
        // While locked only the title and the note's color are within reach.
        binding.noteDetails.isVisible = !isNoteLocked
        binding.photoButton.isVisible = !isNoteLocked
        binding.reminderButton.isVisible = !isNoteLocked
        binding.passwordButton.isVisible = !isNoteLocked
        binding.formatToolbar.isVisible = !isNoteLocked && !isChecklist
        updateImagePreview()
    }

    private fun loadBodyIntoViews() {
        if (noteType == Note.TYPE_CHECKLIST) {
            checklistAdapter.setItems(ChecklistItem.parse(note?.body.orEmpty()))
        } else {
            NoteFormatting.load(binding.bodyInput, note?.body.orEmpty(), note?.isFormatted ?: false)
        }
    }

    /** Verifies the password typed into [ActivityNoteEditorBinding.notePasswordInput] against
     *  [selectedPasswordHash]/[selectedPasswordSalt] off the main thread (PBKDF2 at 120k
     *  iterations is tens of milliseconds -- noticeable jank if run inline with the click).
     *  Wrapped in [unlockIdlingResource] (a no-op outside instrumented tests -- see its own doc)
     *  so a test can wait for this specific background hop deterministically instead of
     *  polling/sleeping for however long PBKDF2 happens to take on the test device. */
    private fun tryUnlockNote() {
        val entered = binding.notePasswordInput.text.toString()
        val hash = selectedPasswordHash
        val salt = selectedPasswordSalt
        unlockIdlingResource.increment()
        lifecycleScope.launch {
            try {
                val matches = withContext(Dispatchers.Default) {
                    PasswordHasher.matches(entered, salt.fromHex(), hash)
                }
                if (matches) {
                    binding.notePasswordError.visibility = View.GONE
                    binding.notePasswordInput.text?.clear()
                    isNoteLocked = false
                    applyTypeVisibility()
                    loadBodyIntoViews()
                } else {
                    binding.notePasswordError.visibility = View.VISIBLE
                }
            } finally {
                unlockIdlingResource.decrement()
            }
        }
    }

    private fun openReminderScreen() {
        val intent = android.content.Intent(this, ReminderActivity::class.java)
        intent.putExtra(ReminderActivity.EXTRA_DUE_DATE, selectedDueDate)
        intent.putExtra(ReminderActivity.EXTRA_REPETITION, selectedRepetition)
        intent.putExtra(ReminderActivity.EXTRA_REPEAT_UNTIL, selectedRepeatUntil)
        intent.putExtra(ReminderActivity.EXTRA_REMINDER_TIME_MINUTES, selectedReminderTimeMinutes)
        intent.putExtra(ReminderActivity.EXTRA_REMINDER_END_TIME_MINUTES, selectedReminderEndTimeMinutes)
        reminderLauncher.launch(intent)
    }

    private fun updateReminderRowText() {
        val hasDueDate = selectedDueDate != 0L
        binding.reminderRow.text = when {
            !hasDueDate -> getString(R.string.set_reminder)
            selectedReminderTimeMinutes >= 0 -> {
                val timeText = if (selectedReminderEndTimeMinutes >= 0) {
                    String.format(
                        java.util.Locale.getDefault(), "%02d:%02d – %02d:%02d",
                        selectedReminderTimeMinutes / 60, selectedReminderTimeMinutes % 60,
                        selectedReminderEndTimeMinutes / 60, selectedReminderEndTimeMinutes % 60
                    )
                } else {
                    String.format(
                        java.util.Locale.getDefault(), "%02d:%02d",
                        selectedReminderTimeMinutes / 60, selectedReminderTimeMinutes % 60
                    )
                }
                "${dayText(selectedDueDate)}, $timeText"
            }
            else -> dayText(selectedDueDate)
        }
    }

    private fun dayText(dayMillis: Long): String {
        val today = DayMath.startOfToday()
        return when (dayMillis) {
            today -> getString(R.string.reminder_when_today)
            DayMath.addDays(today, 1) -> getString(R.string.reminder_when_tomorrow)
            else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(dayMillis))
        }
    }

    private fun updateFolderRowText() {
        if (selectedFolderId == 0L) {
            binding.folderRow.text = getString(R.string.folder_none)
            return
        }
        lifecycleScope.launch {
            val name = folderRepository.getAll().firstOrNull { it.id == selectedFolderId }?.name
            binding.folderRow.text = name ?: getString(R.string.folder_none)
        }
    }

    /** Downsamples to at most [MAX_STORED_IMAGE_DIMENSION] on the long edge and re-encodes as
     *  JPEG, instead of copying the picked file byte-for-byte -- a modern phone camera photo can
     *  be 12MP+ (several MB), and this note is never going to display it any larger than a small
     *  preview/thumbnail, so storing (and, via Drive, re-uploading) the original resolution was
     *  pure waste. [decodeAndOrientBitmap] bakes the EXIF rotation into the pixels first since
     *  re-encoding to a fresh JPEG would otherwise silently drop that tag and the photo could
     *  come out sideways. */
    private fun copyImageIntoStorage(uri: Uri) {
        lifecycleScope.launch {
            try {
                val bitmap = withContext(Dispatchers.IO) { decodeAndOrientBitmap(uri, MAX_STORED_IMAGE_DIMENSION) } ?: return@launch
                val dir = File(filesDir, "images").apply { mkdirs() }
                val dest = File(dir, "img_${System.currentTimeMillis()}.jpg")
                withContext(Dispatchers.IO) {
                    dest.outputStream().use { output -> bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output) }
                }
                bitmap.recycle()
                removeOldImageFile()
                selectedImagePath = dest.absolutePath
                updateImagePreview()
            } catch (e: Exception) {
                // Picker returned something unreadable (revoked permission, deleted file, etc.);
                // simplest safe fallback is to just leave the note without an image.
            }
        }
    }

    /** Same inSampleSize approach as [decodeSampledBitmap], just reading from a [Uri] (needs a
     *  fresh InputStream per decode pass: bounds, then content, then EXIF) instead of a path on
     *  disk, since the source here is still the picker's content:// URI, not yet copied anywhere. */
    private fun decodeAndOrientBitmap(uri: Uri, maxDimension: Int): android.graphics.Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / (sampleSize * 2) >= maxDimension && bounds.outHeight / (sampleSize * 2) >= maxDimension) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val sampled = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null

        val rotationDegrees = contentResolver.openInputStream(uri)?.use {
            android.media.ExifInterface(it).getAttributeInt(
                android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL
            )
        }?.let { orientation ->
            when (orientation) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } ?: 0
        if (rotationDegrees == 0) return sampled

        val matrix = android.graphics.Matrix().apply { postRotate(rotationDegrees.toFloat()) }
        val rotated = android.graphics.Bitmap.createBitmap(sampled, 0, 0, sampled.width, sampled.height, matrix, true)
        if (rotated !== sampled) sampled.recycle()
        return rotated
    }

    private fun removeImage() {
        removeOldImageFile()
        selectedImagePath = ""
        updateImagePreview()
    }

    private fun removeOldImageFile() {
        if (selectedImagePath.isNotBlank()) File(selectedImagePath).delete()
    }

    private fun updateImagePreview() {
        if (selectedImagePath.isBlank() || isNoteLocked) {
            binding.imagePreviewContainer.visibility = View.GONE
            binding.photoButton.contentDescription = getString(R.string.add_photo)
            return
        }
        binding.photoButton.contentDescription = getString(R.string.change_photo)
        binding.imagePreviewContainer.visibility = View.VISIBLE
        val bitmap = decodeSampledBitmap(selectedImagePath, 240, 240)
        if (bitmap != null) {
            binding.imagePreview.setImageBitmap(bitmap)
        } else {
            // The file isn't here (e.g. a synced photo not downloaded yet). Keep the reference:
            // clearing it would save as "photo removed" and erase it on every other device too.
            binding.imagePreviewContainer.visibility = View.GONE
            binding.photoButton.contentDescription = getString(R.string.add_photo)
        }
    }

    private fun decodeSampledBitmap(path: String, reqWidth: Int, reqHeight: Int): android.graphics.Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0) return null
        var sampleSize = 1
        while (bounds.outWidth / (sampleSize * 2) >= reqWidth && bounds.outHeight / (sampleSize * 2) >= reqHeight) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeFile(path, options)
    }

    private fun showFolderPicker() {
        lifecycleScope.launch {
            val folders = folderRepository.getAll()
            val labels = mutableListOf(getString(R.string.folder_none))
            labels.addAll(folders.map { it.name })
            labels.add(getString(R.string.folder_manage))

            androidx.appcompat.app.AlertDialog.Builder(this@NoteEditorActivity)
                .setTitle(R.string.folder_choose)
                .setItems(labels.toTypedArray()) { _, which ->
                    when (which) {
                        0 -> { selectedFolderId = 0L; updateFolderRowText() }
                        labels.lastIndex -> startActivity(
                            android.content.Intent(this@NoteEditorActivity, FoldersActivity::class.java)
                        )
                        else -> {
                            selectedFolderId = folders[which - 1].id
                            updateFolderRowText()
                        }
                    }
                }
                .show()
        }
    }

    /** Builds the row of tappable color circles used to tag the note's color, as seen in ColorNote. */
    private fun buildColorRow() {
        val sizePx = (30 * resources.displayMetrics.density).toInt()
        val ringPaddingPx = (6 * resources.displayMetrics.density).toInt()
        val marginPx = (10 * resources.displayMetrics.density).toInt()
        val colorNames = resources.getStringArray(R.array.note_color_names)

        NoteColors.values.forEachIndexed { index, colorRes ->
            // Each cell stays visible at all times; only the selection ring
            // (a sibling behind the swatch, not a parent) toggles, so hiding
            // it for unselected colors doesn't also hide their swatch.
            val cell = android.widget.FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(sizePx + ringPaddingPx, sizePx + ringPaddingPx).apply {
                    marginEnd = marginPx
                }
            }
            val ring = View(this).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                )
                setBackgroundResource(R.drawable.shape_selection_ring)
                visibility = View.INVISIBLE
            }
            val swatch = ImageView(this).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(sizePx, sizePx, android.view.Gravity.CENTER)
                setBackgroundResource(R.drawable.shape_color_swatch)
                backgroundTintList = ColorStateList.valueOf(getColor(colorRes))
                contentDescription = colorNames[index]
                setOnClickListener { selectColor(index) }
            }
            cell.addView(ring)
            cell.addView(swatch)
            colorSwatches.add(swatch)
            colorRings.add(ring)
            binding.colorRow.addView(cell)
        }

        // Trailing "+" cell: opens the free RGB picker instead of selecting a fixed swatch.
        // Reuses the same ring/swatch look as the palette cells above so a custom color, once
        // picked, highlights exactly the same way.
        val customCell = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(sizePx + ringPaddingPx, sizePx + ringPaddingPx)
        }
        customColorRing = View(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundResource(R.drawable.shape_selection_ring)
            visibility = View.INVISIBLE
        }
        customColorButton = ImageView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(sizePx, sizePx, android.view.Gravity.CENTER)
            setBackgroundResource(R.drawable.shape_color_swatch)
            backgroundTintList = ColorStateList.valueOf(getColor(R.color.app_surface))
            setImageResource(R.drawable.ic_add_circle)
            setColorFilter(getColor(R.color.on_surface_variant))
            contentDescription = getString(R.string.custom_color_title)
            setOnClickListener { openColorPickerDialog() }
        }
        customCell.addView(customColorRing)
        customCell.addView(customColorButton)
        binding.colorRow.addView(customCell)

        selectColor(DEFAULT_COLOR_INDEX)
    }

    /** Picks a palette color for the note, which also tints the whole screen ([applyNoteColor]). */
    private fun selectColor(index: Int) {
        selectedColorIndex = index
        selectedCustomColor = null
        colorRings.forEachIndexed { i, ring ->
            ring.visibility = if (i == index) View.VISIBLE else View.INVISIBLE
        }
        customColorRing.visibility = View.INVISIBLE
        customColorButton.setImageResource(R.drawable.ic_add_circle)
        customColorButton.colorFilter = null
        customColorButton.backgroundTintList = ColorStateList.valueOf(getColor(R.color.app_surface))

        applyNoteColor(getColor(NoteColors.colorResFor(index)))
    }

    /** Picked from [openColorPickerDialog] -- mutually exclusive with the fixed palette: clears
     *  [selectedColorIndex]'s ring and shows the custom pick's own ring/swatch instead. */
    private fun selectCustomColor(argb: Int) {
        selectedCustomColor = argb
        colorRings.forEach { it.visibility = View.INVISIBLE }
        customColorRing.visibility = View.VISIBLE
        customColorButton.setImageDrawable(null)
        customColorButton.backgroundTintList = ColorStateList.valueOf(argb)

        applyNoteColor(argb)
    }

    /** A light tint only, so the theme's normal text colors stay readable over any note color. */
    private fun applyNoteColor(colorInt: Int) {
        val background = NoteColors.screenTint(getColor(R.color.app_background), colorInt, 0.10f)
        val bar = NoteColors.screenTint(getColor(R.color.toolbar_background), colorInt, 0.16f)
        binding.editorRoot.setBackgroundColor(background)
        binding.editorTools.setBackgroundColor(bar)
        binding.colorRowScroll.setBackgroundColor(bar)
        binding.colorToggleButton.backgroundTintList = ColorStateList.valueOf(colorInt)
        window.statusBarColor = background
        // Older versions only draw light buttons, on the theme's black (see navigation_bar).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) window.navigationBarColor = bar
    }

    /** RGB picker for a free note color, beyond the 8 fixed palette swatches -- 3 plain sliders
     *  (0-255 each) kept in sync both ways with a hex input, plus a live preview, no external
     *  color-picker library needed. */
    private fun openColorPickerDialog() {
        val dialogBinding = com.example.notepad.databinding.DialogColorPickerBinding.inflate(layoutInflater)
        val initial = selectedCustomColor ?: getColor(NoteColors.colorResFor(selectedColorIndex))
        dialogBinding.redSlider.progress = android.graphics.Color.red(initial)
        dialogBinding.greenSlider.progress = android.graphics.Color.green(initial)
        dialogBinding.blueSlider.progress = android.graphics.Color.blue(initial)

        fun currentColor() = android.graphics.Color.rgb(
            dialogBinding.redSlider.progress, dialogBinding.greenSlider.progress, dialogBinding.blueSlider.progress
        )
        fun hexFor(color: Int) = "#%06X".format(0xFFFFFF and color)

        // Both guard flags below exist so updating one input from the other's listener doesn't
        // bounce straight back and forth between them (slider -> hex -> slider -> ...).
        var updatingFromHex = false
        dialogBinding.hexInput.setText(hexFor(initial))

        fun updatePreview() { dialogBinding.colorPreview.setBackgroundColor(currentColor()) }
        updatePreview()

        val sliderListener = object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                updatePreview()
                if (fromUser && !updatingFromHex) dialogBinding.hexInput.setText(hexFor(currentColor()))
            }
            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {}
        }
        dialogBinding.redSlider.setOnSeekBarChangeListener(sliderListener)
        dialogBinding.greenSlider.setOnSeekBarChangeListener(sliderListener)
        dialogBinding.blueSlider.setOnSeekBarChangeListener(sliderListener)

        dialogBinding.hexInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val hex = s?.toString()?.removePrefix("#").orEmpty()
                if (hex.length != 6 || hex.toIntOrNull(16) == null) return
                val parsed = try { android.graphics.Color.parseColor("#$hex") } catch (e: IllegalArgumentException) { return }
                updatingFromHex = true
                dialogBinding.redSlider.progress = android.graphics.Color.red(parsed)
                dialogBinding.greenSlider.progress = android.graphics.Color.green(parsed)
                dialogBinding.blueSlider.progress = android.graphics.Color.blue(parsed)
                updatingFromHex = false
                updatePreview()
            }
        })

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.custom_color_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.reminder_done) { _, _ -> selectCustomColor(currentColor()) }
            .setNegativeButton(R.string.reminder_cancel, null)
            .show()
    }

    private fun toggleColorRow() {
        binding.colorRowScroll.isVisible = !binding.colorRowScroll.isVisible
    }

    private fun showOverflowMenu() {
        val popup = androidx.appcompat.widget.PopupMenu(this, binding.overflowButton)
        popup.menuInflater.inflate(R.menu.menu_editor, popup.menu)
        popup.menu.findItem(R.id.action_toggle_password).setTitle(
            if (selectedPasswordHash.isEmpty()) R.string.action_set_note_password else R.string.action_remove_note_password
        )
        // While locked, removing the password would be a way around it, and sharing would send a
        // body that was never loaded. Delete stays: it only moves the note to the trash.
        for (id in intArrayOf(R.id.action_toggle_password, R.id.action_share, R.id.action_share_image)) {
            popup.menu.findItem(id).isVisible = !isNoteLocked
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_delete -> { deleteAndFinish(); true }
                R.id.action_share -> { shareNote(); true }
                R.id.action_share_image -> { shareNoteAsImage(); true }
                R.id.action_toggle_password -> {
                    togglePassword()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun togglePassword() {
        if (selectedPasswordHash.isEmpty()) showSetNotePasswordDialog() else showRemoveNotePasswordConfirm()
    }

    /** No date/reminder required, unlike the calendar-driven lock elsewhere in the app -- just a
     *  password gating this one note's body, independent of the app-wide PIN (see [Note.passwordHash]). */
    private fun showSetNotePasswordDialog() {
        val dialogBinding = com.example.notepad.databinding.DialogSetNotePasswordBinding.inflate(layoutInflater)
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.set_note_password_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.reminder_done, null)
            .setNegativeButton(R.string.reminder_cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val newPassword = dialogBinding.newPasswordInput.text.toString()
                val confirmPassword = dialogBinding.confirmPasswordInput.text.toString()
                when {
                    newPassword.isBlank() -> dialogBinding.passwordErrorView.apply {
                        visibility = View.VISIBLE; setText(R.string.note_password_empty)
                    }
                    newPassword != confirmPassword -> dialogBinding.passwordErrorView.apply {
                        visibility = View.VISIBLE; setText(R.string.pin_mismatch)
                    }
                    else -> {
                        val salt = PasswordHasher.randomSalt()
                        selectedPasswordHash = PasswordHasher.hash(newPassword, salt)
                        selectedPasswordSalt = salt.toHex()
                        dialog.dismiss()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showRemoveNotePasswordConfirm() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.action_remove_note_password)
            .setMessage(R.string.remove_note_password_confirm)
            .setPositiveButton(R.string.action_remove) { _, _ ->
                selectedPasswordHash = ""
                selectedPasswordSalt = ""
            }
            .setNegativeButton(R.string.reminder_cancel, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        // Covers the auto-lock window elapsing while this screen was already open and the user
        // merely backgrounded (not closed) the app -- onCreate's own check only runs once, on
        // first opening this exact Activity instance. Whatever was being typed is already safe
        // either way: onPause (below) always saves before the app can actually leave this screen.
        redirectToLockScreenIfLocked()
    }

    override fun onPause() {
        super.onPause()
        saveIfNeeded()
    }

    private fun saveIfNeeded() {
        // Belt-and-suspenders alongside removing the duplicate call sites above: `note` is only
        // assigned once the async insert below actually completes, so two saveIfNeeded() calls
        // close enough together (there used to be exactly this: an explicit call immediately
        // followed by finish() triggering onPause()'s call) would both still see `existing` as
        // null and both insert a brand new row for what the user meant as one note.
        if (isDeleting || saveInFlight || isLoading) return
        val title = binding.titleInput.text.toString()
        val isFormatted: Boolean
        val body: String
        val itemsToSave = ChecklistItem.withPending(checklistItems, checklistAdapter.pendingItemText)
        // Locked note: the real body was never loaded into bodyInput/checklistItems (see
        // loadBodyIntoViews's doc), so reading from those here would silently wipe it with
        // whatever those views' empty defaults are. Keep the already-persisted body untouched.
        if (isNoteLocked) {
            body = note?.body.orEmpty()
            isFormatted = note?.isFormatted ?: false
        } else if (noteType == Note.TYPE_CHECKLIST) {
            body = ChecklistItem.serialize(itemsToSave)
            isFormatted = false
        } else {
            val (text, formatted) = NoteFormatting.save(binding.bodyInput)
            body = text
            isFormatted = formatted
        }
        val isEmpty = title.isBlank() &&
            (if (isNoteLocked) body.isBlank() else if (noteType == Note.TYPE_CHECKLIST) itemsToSave.isEmpty() else binding.bodyInput.text.isBlank())
        val existing = note
        // Everything below this point runs on NotepadApplication.applicationScope, not
        // lifecycleScope: this is only ever called from onPause(), and the normal exit path
        // (done button / back press) already called finish() just before onPause() runs here --
        // so onDestroy() (which cancels lifecycleScope) can land while the suspend DB write below
        // is still in flight, silently dropping the save along with the reminder-scheduling/
        // Drive-sync-trigger that follows it. Everything the coroutine needs is snapshotted into
        // local vals first so it never has to read from (destroyed) Activity state.
        val appContext = applicationContext
        val repo = repository

        if (isEmpty) {
            if (existing != null) {
                saveInFlight = true
                NotepadApplication.applicationScope.launch {
                    try {
                        repo.delete(existing.id)
                        ReminderNotifier.checkAndNotify(appContext)
                        NoteReminderScheduler.cancel(appContext, existing.id)
                    } finally {
                        saveInFlight = false
                    }
                }
            }
            return
        }

        rememberLastUsedColor(selectedColorIndex)

        val colorIndex = selectedColorIndex
        val customColorArgb = selectedCustomColor
        val passwordHash = selectedPasswordHash
        val passwordSalt = selectedPasswordSalt
        val type = noteType
        val zone = java.util.TimeZone.getDefault()
        val dueDate = DayMath.moveDay(selectedDueDate, openedInZone, zone)
        val repetition = selectedRepetition
        val repeatUntil = DayMath.moveDay(selectedRepeatUntil, openedInZone, zone)
        val reminderTimeMinutes = selectedReminderTimeMinutes
        val reminderEndTimeMinutes = selectedReminderEndTimeMinutes
        val folderId = selectedFolderId
        val imagePath = selectedImagePath
        val pinned = selectedPinned
        // Generated here (synchronously, on whatever thread called saveIfNeeded -- always the
        // main thread, from onPause) rather than left to Note's own default random generator
        // inside the coroutine below, specifically so pendingNewNoteUuid (and therefore
        // onSaveInstanceState) can know it in time -- see that field's own doc. Reusing an
        // already-pending uuid (instead of always generating a fresh one) matters when this
        // exact save is itself the recovery path's own first save: generating a *different* uuid
        // here would leave the earlier, still-in-flight insert on the old uuid to land as a
        // second, permanently-unreachable row once this one also inserts under its own.
        val newNoteUuid = if (existing == null) {
            (pendingNewNoteUuid ?: java.util.UUID.randomUUID().toString()).also { pendingNewNoteUuid = it }
        } else null

        saveInFlight = true
        // UNDISPATCHED so the lock is taken before onPause returns, hence before a recreated
        // instance can ask for it: that one then reads the row this save has finished writing.
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        NotepadApplication.applicationScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            saveMutex.lock()
            try {
                // Testability seam (no-op/null outside tests): lets a test force a window where
                // this Activity gets fully destroyed while this coroutine is still in flight, to
                // prove the save still lands exactly once regardless -- this coroutine runs on
                // NotepadApplication.applicationScope, not this Activity's own lifecycleScope,
                // specifically so Activity destruction can't cancel it mid-write.
                saveRaceHookForTesting?.invoke()
                val saved: Note
                // Re-checked here, right at save time, rather than trusted from onCreate's own
                // earlier lookup: that lookup can race ahead of an still-in-flight insert from a
                // *previous* instance of this same not-yet-identified note (see newNoteUuid's own
                // doc) and come back empty, so this is the actual, final word on whether a row
                // already exists for it by now.
                val existingRow = existing?.let { NoteZone.moved(it, openedInZone, zone) } ?: newNoteUuid?.let { repo.getByUuid(it) }
                if (existingRow != null) {
                    val edited = existingRow.copy(
                        title = title,
                        body = body,
                        isFormatted = isFormatted,
                        colorIndex = colorIndex,
                        customColorArgb = customColorArgb,
                        passwordHash = passwordHash,
                        passwordSalt = passwordSalt,
                        type = type,
                        dueDate = dueDate,
                        repetition = repetition,
                        repeatUntil = repeatUntil,
                        reminderTimeMinutes = reminderTimeMinutes,
                        reminderEndTimeMinutes = reminderEndTimeMinutes,
                        folderId = folderId,
                        imagePath = imagePath,
                        pinned = pinned
                    )
                    // This runs on every onPause, including after just opening a note to read it.
                    // Writing an identical row anyway bumped modifiedDate each time, which (a)
                    // reshuffled the "most recent" sort for a note nobody edited and (b) made this
                    // device's untouched copy look newer than a real edit made on another device,
                    // so the next Drive merge -- newer modifiedDate wins -- discarded that edit.
                    val stamped = NoteEdits.stamped(existingRow, edited, System.currentTimeMillis())
                    saved = stamped ?: existingRow
                    if (stamped != null) repo.updateKeepingCompletion(stamped)
                    // Harmless no-op if this Activity instance is already destroyed; only
                    // matters if it's merely paused and comes back -- same as the insert branch
                    // below. Keeps `note` equal to what's actually in the database, so the next
                    // saveIfNeeded() on this instance (if any) both goes through the normal
                    // existing-note path instead of a uuid lookup and compares against the right
                    // row for the "unchanged" check above.
                    note = saved
                    pendingNewNoteUuid = null
                } else {
                    val draft = Note(
                        title = title,
                        body = body,
                        isFormatted = isFormatted,
                        colorIndex = colorIndex,
                        customColorArgb = customColorArgb,
                        passwordHash = passwordHash,
                        passwordSalt = passwordSalt,
                        type = type,
                        dueDate = dueDate,
                        repetition = repetition,
                        repeatUntil = repeatUntil,
                        reminderTimeMinutes = reminderTimeMinutes,
                        reminderEndTimeMinutes = reminderEndTimeMinutes,
                        folderId = folderId,
                        imagePath = imagePath,
                        pinned = pinned,
                        uuid = newNoteUuid!!
                    )
                    val id = repo.insert(draft)
                    saved = draft.copy(id = id)
                    // A harmless no-op write if this Activity instance is already destroyed by
                    // the time this line runs; only matters if it's merely paused and comes back.
                    note = saved
                    pendingNewNoteUuid = null
                    // "Create" (not every edit) is the moment the user most needs to know this
                    // note is actually safe -- an immediate background sync instead of waiting
                    // for the next periodic tick (up to several hours away). A no-op if nobody's
                    // signed in to Drive.
                    if (com.example.notepad.data.drive.DriveBackupHelper.lastSignedInAccount(appContext) != null) {
                        com.example.notepad.data.drive.DriveBackupHelper.triggerImmediateBackup(appContext)
                    }
                }
                // Deliberately not calling ReminderNotifier.checkAndNotify() here: creating/editing
                // a note shouldn't pop a notification on screen right away, only the scheduled daily
                // check (or the next app open) should surface it. The note's own exact-time alarm
                // (if any) is a separate concern and always needs re-scheduling after a save, though,
                // since the date/time/repetition the alarm depends on may have just changed.
                NoteReminderScheduler.schedule(appContext, saved)
            } finally {
                saveMutex.unlock()
                saveInFlight = false
            }
        }
    }

    private fun shareNote() {
        val title = binding.titleInput.text.toString()
        val body = if (noteType == Note.TYPE_CHECKLIST) {
            checklistItems.joinToString("\n") { (if (it.checked) "☑ " else "☐ ") + it.text }
        } else {
            binding.bodyInput.text.toString()
        }
        val text = if (title.isBlank()) body else "$title\n\n$body"
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_TEXT, text)
            if (title.isNotBlank()) putExtra(android.content.Intent.EXTRA_SUBJECT, title)
        }
        startActivity(android.content.Intent.createChooser(intent, getString(R.string.action_share)))
    }

    /** Builds a throwaway [Note] from whatever's currently on screen (title/body/color), same as
     *  [shareNote] does for its plain-text share -- lets the user share a render of an edit
     *  they haven't saved yet, not just whatever's already persisted. */
    private fun shareNoteAsImage() {
        val title = binding.titleInput.text.toString()
        val body = if (noteType == Note.TYPE_CHECKLIST) {
            ChecklistItem.serialize(checklistItems)
        } else {
            binding.bodyInput.text.toString()
        }
        val draft = Note(
            title = title, body = body, colorIndex = selectedColorIndex,
            customColorArgb = selectedCustomColor, type = noteType
        )
        ShareImageHelper.share(this, draft)
    }

    private fun deleteAndFinish() {
        isDeleting = true
        val existing = note
        if (existing != null) {
            lifecycleScope.launch {
                repository.delete(existing.id)
                ReminderNotifier.checkAndNotify(applicationContext)
                NoteReminderScheduler.cancel(applicationContext, existing.id)
                UndoDeleteState.recordDeletion(existing.id)
                finish()
            }
        } else {
            finish()
        }
    }

    private fun lastUsedColorIndex(): Int =
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getInt(KEY_LAST_COLOR, DEFAULT_COLOR_INDEX)

    private fun rememberLastUsedColor(index: Int) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putInt(KEY_LAST_COLOR, index).apply()
    }

    companion object {
        /** Held while a note is being saved, across instances: "is there a row for this uuid yet?"
         *  followed by an insert must not run twice at once, and a recreated instance must not read
         *  the row while the previous one is still writing it. */
        private val saveMutex = Mutex()

        private const val KEY_PENDING_NEW_NOTE_UUID = "pending_new_note_uuid"
        const val EXTRA_NOTE_ID = "note_id"
        const val EXTRA_NOTE_TYPE = "note_type"
        const val EXTRA_DUE_DATE = "due_date"
        const val EXTRA_FOLDER_ID = "folder_id"

        private const val PREFS_NAME = "note_editor_prefs"
        private const val KEY_LAST_COLOR = "last_color_index"

        /** Index into [NoteColors.values] for the dark/black swatch, the fallback before any note is ever saved. */
        private const val DEFAULT_COLOR_INDEX = 6

        /** Long-edge cap, in pixels, for an attached photo once copied into app storage -- well
         *  above anything this note ever actually displays it at (see [decodeSampledBitmap]'s
         *  240x240 preview), but enough to still look sharp if ever viewed/exported full-screen. */
        private const val MAX_STORED_IMAGE_DIMENSION = 1600

        /** Testability seam for [tryUnlockNote]'s off-main-thread password check: a plain
         *  [CountingIdlingResource] has no effect at all outside an instrumented test (nothing
         *  calls `IdlingRegistry.register` on it in production), so this costs nothing at
         *  runtime -- it only lets a test that *does* register it (e.g. `NotePasswordLockTest`)
         *  have Espresso automatically wait for an in-flight unlock instead of polling/sleeping
         *  for however long PBKDF2 happens to take on that device. */
        val unlockIdlingResource = CountingIdlingResource("NoteEditorActivity.unlockNote")

        /** Testability seam for [saveIfNeeded]'s background save coroutine -- see its own call
         *  site's doc. Null (a no-op) in production; only a test sets it. */
        @androidx.annotation.VisibleForTesting
        var saveRaceHookForTesting: (suspend () -> Unit)? = null
    }
}
