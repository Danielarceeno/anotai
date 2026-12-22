package com.example.notepad.ui

import android.annotation.SuppressLint
import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import android.view.View
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import com.example.notepad.databinding.ItemCalendarDayBinding
import com.google.android.material.snackbar.Snackbar
import com.example.notepad.R
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.BrazilianHolidays
import com.example.notepad.data.ChecklistItem
import com.example.notepad.data.DayMath
import com.example.notepad.data.Holiday
import com.example.notepad.data.Note
import com.example.notepad.data.drive.DriveBackupHelper
import com.example.notepad.data.NoteRepository
import com.example.notepad.data.RecurrenceUtils
import com.example.notepad.databinding.ActivityCalendarBinding
import com.example.notepad.notification.NoteReminderScheduler
import com.example.notepad.notification.ReminderNotifier
import com.example.notepad.notification.ReminderScheduler
import com.example.notepad.security.LockState
import com.example.notepad.security.SecurityPrefs
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** [titles] are the notes due that day, in the same order [DayNotesPanel] lists them.
 *  [holiday] is null unless [CalendarPrefs.isHolidaysEnabled]. An overdue, not-done task is
 *  flagged in [DayNotesPanel] (by its own title text, in red), not here on the grid cell. */
data class CalendarDay(
    val dayOfMonth: Int,
    val dateMillis: Long,
    val inCurrentMonth: Boolean,
    val isToday: Boolean,
    val titles: List<DayTitle>,
    val holiday: Holiday?
)

/**
 * Monthly grid with the titles of the notes due on each day (see
 * [DayTitlesView]). This is the app's launcher activity: it's the first
 * screen shown on open, with [BottomNav] to reach the notes and folders, and a FAB
 * to add a note directly on the selected day.
 */
class CalendarActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCalendarBinding
    private lateinit var repository: NoteRepository

    /** The 42 fixed day-cell views (6 weeks x 7 days), built once by [buildCalendarGrid] and
     *  reused for every month -- only their content changes, never their count or layout. */
    private lateinit var dayCells: List<ItemCalendarDayBinding>
    private var currentDays: List<CalendarDay> = emptyList()
    /** The holidays setting as of the last [buildDays]. */
    private var holidaysShown = false

    private val calendar = Calendar.getInstance().apply { set(Calendar.DAY_OF_MONTH, 1) }
    private var allReminders: List<Note> = emptyList()
    private var gridStartCalendar: Calendar = Calendar.getInstance()
    private var displayedMonth: Int = -1
    private var selectedDayMillis: Long = startOfDay(Calendar.getInstance())
    /** Set from [EXTRA_OPEN_DAY_MILLIS] or [EXTRA_OPEN_TODAY] (the daily notification and the
     *  widget's taps -- see [openDayMillisFrom]) on create, and consumed the first time
     *  [allReminders] arrives -- the day dialog needs that data loaded first, so it can't just be
     *  shown synchronously in onCreate. */
    private var pendingOpenDayMillis: Long? = null

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) runImmediateReminderCheck() else showNotificationPermissionDeniedSnackbar()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (SecurityPrefs.isPinEnabled(this) && LockState.isLocked(this)) {
            startActivity(
                Intent(this, LockActivity::class.java).putExtra(LockActivity.EXTRA_PENDING_ACTION, intent.action)
            )
            finish()
            return
        }

        binding = ActivityCalendarBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.fitSystemBars(binding.toolbar, binding.bottomNav.root)

        setupDailyReminderNotification()

        // Re-affirms the periodic Drive backup on every launch, in case the unique work was
        // cancelled or never enqueued (e.g. app data restored onto a fresh install while still
        // signed in). WorkManager itself already persists its schedule across reboots;
        // schedulePeriodicBackup is safe to call every time.
        if (DriveBackupHelper.lastSignedInAccount(this) != null) {
            DriveBackupHelper.schedulePeriodicBackup(this)
        }

        val db = AppDatabase.getInstance(this)
        repository = NoteRepository(db.noteDao(), applicationContext, db.noteTombstoneDao())

        buildWeekdayHeader()
        buildCalendarGrid()
        binding.calendarGrid.onSwipe = { next, vertical -> changeMonth(if (next) 1 else -1, vertical) }
        binding.calendarGrid.verticalSwipeEnabled = CalendarPrefs.isVerticalSwipeEnabled(this)

        binding.prevMonthButton.setOnClickListener { changeMonth(-1) }
        binding.nextMonthButton.setOnClickListener { changeMonth(1) }
        binding.monthLabel.setOnClickListener { showMonthPicker() }
        // Not a content description: that would hide the month's own name from TalkBack.
        ViewCompat.replaceAccessibilityAction(
            binding.monthLabel, AccessibilityActionCompat.ACTION_CLICK, getString(R.string.pick_date), null
        )

        binding.addNoteButton.setOnClickListener {
            AddNoteTypeDialog.show(
                this,
                onText = { openEditor(selectedDayMillis, Note.TYPE_TEXT) },
                onChecklist = { openEditor(selectedDayMillis, Note.TYPE_CHECKLIST) }
            )
        }

        BottomNav.setUp(this, binding.bottomNav.root, R.id.nav_calendar)

        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_search -> {
                    startActivity(Intent(this, SearchActivity::class.java))
                    true
                }
                R.id.action_settings -> {
                    startActivity(Intent(this, SettingsActivity::class.java))
                    true
                }
                else -> false
            }
        }

        repository.observeAllReminders().observe(this, Observer { notes ->
            allReminders = notes
            buildDays()
            dayPanel?.takeIf { it.isShowing && it.isOutOfDate(notesOn(selectedDayMillis)) }?.let { renderPanel(it) }
            pendingOpenDayMillis?.let { day ->
                pendingOpenDayMillis = null
                showDayDialog(day)
            }
        })

        pendingOpenDayMillis = openDayMillisFrom(intent)
        pendingOpenDayMillis?.let { navigateCalendarToMonthOf(it) }
        renderMonth()
        handleShortcutIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Already running (and allReminders already loaded), so this can show the dialog right
        // away instead of going through the pendingOpenDayMillis/onCreate dance.
        openDayMillisFrom(intent)?.let { day ->
            navigateCalendarToMonthOf(day)
            renderMonth()
            showDayDialog(day)
        }
        handleShortcutIntent(intent)
    }

    /** [EXTRA_OPEN_DAY_MILLIS] (a specific day -- the widget's per-note taps) wins over the
     *  plain [EXTRA_OPEN_TODAY] flag (the daily notification, and the widget's title/add-button
     *  taps, which are always about today); null if the intent asks for neither. */
    private fun openDayMillisFrom(intent: Intent): Long? = when {
        intent.hasExtra(EXTRA_OPEN_DAY_MILLIS) -> intent.getLongExtra(EXTRA_OPEN_DAY_MILLIS, 0L)
        intent.getBooleanExtra(EXTRA_OPEN_TODAY, false) -> startOfDay(Calendar.getInstance())
        else -> null
    }

    /** Moves [calendar] (and so the next [renderMonth]) to the month containing [dayMillis] --
     *  an intent-driven jump (notification, widget) can land on a day outside whatever month the
     *  grid would otherwise open to, e.g. a widget item a few days into next month. */
    private fun navigateCalendarToMonthOf(dayMillis: Long) {
        val target = Calendar.getInstance().apply { timeInMillis = dayMillis }
        calendar.set(Calendar.YEAR, target.get(Calendar.YEAR))
        calendar.set(Calendar.MONTH, target.get(Calendar.MONTH))
        calendar.set(Calendar.DAY_OF_MONTH, 1)
    }

    /** Re-checked on every return to this screen, not just on cold start: this is the app's
     *  `singleTop` launcher activity, so coming back from the background after the auto-lock
     *  window elapses (see [LockState]) re-enters here via [onResume], not a fresh [onCreate]. */
    override fun onResume() {
        super.onResume()
        window.applySecureFlag(this)
        if (SecurityPrefs.isPinEnabled(this) && LockState.isLocked(this)) {
            startActivity(Intent(this, LockActivity::class.java))
            finish()
            return
        }
        // Covers returning here (singleTop, so this is onResume not onCreate) after creating,
        // editing or completing a note elsewhere -- e.g. NoteEditorActivity's save deliberately
        // skips this (see its saveIfNeeded) so creating a note doesn't pop a notification while
        // you're still in the editor, but coming back to the calendar should still reflect it.
        runImmediateReminderCheck()
        // Re-read in case the user just flipped it in Settings and came straight back here.
        binding.calendarGrid.verticalSwipeEnabled = CalendarPrefs.isVerticalSwipeEnabled(this)
        // The grid otherwise only redraws when the notes or the month change.
        if (CalendarPrefs.isHolidaysEnabled(this) != holidaysShown) buildDays()
    }

    /** Not a [LockGuardedActivity], so it reports activity to [LockState] itself. */
    override fun onUserInteraction() {
        super.onUserInteraction()
        LockState.markActive(this)
    }

    override fun onPause() {
        super.onPause()
        LockState.markActive(this)
    }

    /** Launcher long-press shortcuts (see res/xml/shortcuts.xml) target this already-PIN-gated
     *  activity with one of these two actions rather than NoteEditorActivity directly, then this
     *  immediately forwards into a blank note of the right type for today. */
    private fun handleShortcutIntent(intent: Intent) {
        val type = when (intent.action) {
            ACTION_NEW_TEXT_NOTE -> Note.TYPE_TEXT
            ACTION_NEW_CHECKLIST_NOTE -> Note.TYPE_CHECKLIST
            else -> return
        }
        intent.action = Intent.ACTION_MAIN // consume so it doesn't re-trigger on recreate/back
        openEditor(selectedDayMillis, type)
    }

    /** Builds the 42 day cells once, as 6 rows of 7 equally-weighted columns -- a plain Android
     *  weighted layout, so their size is correct on every single layout pass (including mid
     *  window-open-transition ones some launchers play on a cold start), with no custom
     *  measure-then-patch logic needed. Content gets filled in later by [renderDays]; this only
     *  builds the (reused-for-every-month) view structure and wires each cell's click. */
    private fun buildCalendarGrid() {
        val cells = mutableListOf<ItemCalendarDayBinding>()
        repeat(6) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            }
            repeat(7) {
                val cellBinding = ItemCalendarDayBinding.inflate(layoutInflater, row, false)
                cellBinding.root.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                val index = cells.size
                cellBinding.root.setOnClickListener {
                    // Only days belonging to the displayed month are selectable; the
                    // faded leading/trailing days from adjacent months are display-only.
                    currentDays.getOrNull(index)?.let { if (it.inCurrentMonth) onDayClicked(it) }
                }
                // A light press-down/bounce-back scale on touch, independent of the click
                // itself (returns false so performClick/the listener above still fire) -- a
                // plain ripple alone gave no feedback on a fast tap-and-release, since it's
                // easy to miss against the grid's many identical cells.
                cellBinding.root.setOnTouchListener { view, event -> animateDayPress(view, event) }
                row.addView(cellBinding.root)
                cells.add(cellBinding)
            }
            binding.calendarGrid.addView(row)
        }
        dayCells = cells
    }

    /** Scheduled on ACTION_DOWN, fired after [TAP_PRESS_DELAY_MS] -- see [animateDayPress]'s doc
     *  for why this is delayed rather than immediate. Only one day cell can be mid-gesture at a
     *  time (single-finger touch), so one instance field for this (and [isDayPressVisuallyDown])
     *  is enough; no need to track it per cell. */
    private var pendingDayPressRunnable: Runnable? = null
    private var isDayPressVisuallyDown = false

    /** Scales a day cell down slightly, then bounces it back on release, but only for a touch
     *  that's actually a tap -- not one that turns into a swipe. [CalendarGridLayout] doesn't
     *  start intercepting (and cancelling this cell's touch stream) until the finger has already
     *  moved past touch-slop, so reacting to ACTION_DOWN immediately meant every month-swipe
     *  flashed a press-down/bounce-back on whatever cell the swipe happened to start on, even
     *  though the user never intended to tap it. Delaying the press-down by
     *  [TAP_PRESS_DELAY_MS] (same idea as [android.view.ViewConfiguration.getTapTimeout], which
     *  is what AbsListView's own "don't flash pressed state during a fling-start" logic uses)
     *  gives a swipe-start time to be recognized and cancel it first. A fast, deliberate tap
     *  (ACTION_UP arriving before that delay elapses) still gets its feedback -- just compressed
     *  into one beat instead of skipped -- rather than silently doing nothing for a quick tap.
     *  Returns false (never consumes the event) so the view's own OnClickListener and ripple
     *  background still fire normally. A disabled cell (a faded leading/trailing day from an
     *  adjacent month) is left alone, matching that it isn't clickable either. */
    private fun animateDayPress(view: View, event: android.view.MotionEvent): Boolean {
        if (!view.isClickable) return false
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                val runnable = Runnable {
                    isDayPressVisuallyDown = true
                    scaleDayCellDown(view)
                }
                pendingDayPressRunnable = runnable
                view.postDelayed(runnable, TAP_PRESS_DELAY_MS)
            }
            android.view.MotionEvent.ACTION_UP -> {
                val wasStillPending = pendingDayPressRunnable != null && !isDayPressVisuallyDown
                pendingDayPressRunnable?.let { view.removeCallbacks(it) }
                pendingDayPressRunnable = null
                if (wasStillPending) scaleDayCellDown(view) // fast tap: show it now instead of never
                scaleDayCellUp(view)
                isDayPressVisuallyDown = false
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                pendingDayPressRunnable?.let { view.removeCallbacks(it) }
                pendingDayPressRunnable = null
                // Only bounce back if the press-down had actually started -- a cancel arriving
                // before the delay elapses (CalendarGridLayout recognizing a swipe almost right
                // away) means this cell never visibly reacted, so there's nothing to revert.
                if (isDayPressVisuallyDown) scaleDayCellUp(view)
                isDayPressVisuallyDown = false
            }
        }
        return false
    }

    private fun scaleDayCellDown(view: View) {
        view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        view.animate().scaleX(0.92f).scaleY(0.92f).setDuration(100)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    }

    private fun scaleDayCellUp(view: View) {
        view.animate().scaleX(1f).scaleY(1f).setDuration(220)
            .setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
    }

    /**
     * Schedules the 9am alarm, but also runs an immediate check every time the app is opened:
     * daily reminders were being silently lost because OEM battery managers routinely delay or
     * kill background alarms, so this check doesn't depend on AlarmManager actually firing.
     * Also flags the two other common causes of "the notification never showed up": denied
     * notification permission, and battery optimization being on for this app.
     */
    private fun setupDailyReminderNotification() {
        ReminderScheduler.scheduleNext(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !ReminderNotifier.isNotificationPermissionGranted(this)) {
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            runImmediateReminderCheck()
        }

        maybeSuggestDisablingBatteryOptimization()
    }

    private fun runImmediateReminderCheck() {
        lifecycleScope.launch { ReminderNotifier.checkAndNotify(applicationContext) }
    }

    // Only reachable via the POST_NOTIFICATIONS request callback, which is itself gated on
    // SDK_INT >= TIRAMISU (33) at the call site, so ACTION_APP_NOTIFICATION_SETTINGS (API 26+)
    // is always available here despite this module's minSdk of 24.
    @SuppressLint("InlinedApi")
    private fun showNotificationPermissionDeniedSnackbar() {
        Snackbar.make(binding.root, R.string.notifications_disabled_message, Snackbar.LENGTH_LONG)
            .setAnchorView(binding.addNoteButton)
            .setAction(R.string.notifications_disabled_action) {
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                )
            }
            .show()
    }

    // This is a daily-reminder app whose whole job is firing a notification at an exact time;
    // Doze/App Standby routinely kills that silently, which is the #1 user complaint this
    // screen's manual testing uncovered. The prompt is shown once, only if not already
    // exempted, and only via explicit user tap -- the acceptable-use case Play's battery
    // policy carves out for alarm/reminder apps.
    @SuppressLint("BatteryLife")
    private fun maybeSuggestDisablingBatteryOptimization() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (powerManager.isIgnoringBatteryOptimizations(packageName)) return

        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_BATTERY_PROMPT_SHOWN, false)) return
        prefs.edit().putBoolean(KEY_BATTERY_PROMPT_SHOWN, true).apply()

        Snackbar.make(binding.root, R.string.battery_optimization_message, Snackbar.LENGTH_LONG)
            .setAnchorView(binding.addNoteButton)
            .setAction(R.string.battery_optimization_action) {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                )
            }
            .show()
    }

    private fun buildWeekdayHeader() {
        val symbols = SimpleDateFormat("EEE", Locale.getDefault())
        val cal = Calendar.getInstance()
        cal.set(Calendar.DAY_OF_WEEK, Calendar.SUNDAY)
        for (i in 0 until 7) {
            // Sunday (i=0) and Saturday (i=6) get the same tint as their day-number column
            // below, instead of the plain dimmed label every other weekday gets.
            val weekendColorRes = when (i) {
                0 -> R.color.calendar_sunday_number
                6 -> R.color.calendar_saturday_number
                else -> null
            }
            val label = android.widget.TextView(this).apply {
                text = symbols.format(cal.time).uppercase(Locale.getDefault())
                gravity = android.view.Gravity.CENTER
                layoutParams = android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                if (weekendColorRes != null) {
                    setTextColor(getColor(weekendColorRes))
                    alpha = 1f
                } else {
                    alpha = 0.7f
                }
            }
            binding.weekdayRow.addView(label)
            cal.add(Calendar.DAY_OF_MONTH, 1)
        }
    }

    /** True while [changeMonth]'s slide/fade is mid-flight, so a fast double-tap on the
     *  prev/next buttons (or a swipe right after one) can't start a second animation that
     *  stomps on the first one's end action. */
    private var isAnimatingMonthChange = false
    // by lazy, not a plain field initializer: Activity field initializers run in the
    // constructor, before the base Context is attached, so resources is still null there --
    // this crashed on launch with "Attempt to invoke virtual method ... getResources() on a
    // null object reference" until deferred to first use (well after onCreate).
    private val monthSlideDistancePx by lazy { 24 * resources.displayMetrics.density }

    /** Slides the grid out in the direction of travel while fading it, swaps in the new
     *  month's content at the lowest-opacity point, then slides/fades it back in from the
     *  opposite side -- a lighter version of a ViewPager page transition, instead of the
     *  previous instant content swap. [vertical] picks the axis: a vertical swipe (only
     *  reachable when [CalendarPrefs.isVerticalSwipeEnabled]) animates top/bottom instead of the
     *  usual left/right, matching whichever direction the user actually swiped. */
    private fun changeMonth(delta: Int, vertical: Boolean = false) {
        if (isAnimatingMonthChange) return
        isAnimatingMonthChange = true
        val grid = binding.calendarGrid
        val outDistance = if (delta > 0) -monthSlideDistancePx else monthSlideDistancePx
        val outAnimator = grid.animate()
            .alpha(0f)
            .setDuration(120)
            .setInterpolator(android.view.animation.AccelerateInterpolator())
        if (vertical) outAnimator.translationY(outDistance) else outAnimator.translationX(outDistance)
        outAnimator
            .withEndAction {
                calendar.add(Calendar.MONTH, delta)
                renderMonth()
                if (vertical) grid.translationY = -outDistance else grid.translationX = -outDistance
                val inAnimator = grid.animate()
                    .alpha(1f)
                    .setDuration(180)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                if (vertical) inAnimator.translationY(0f) else inAnimator.translationX(0f)
                inAnimator.withEndAction { isAnimatingMonthChange = false }.start()
            }
            .start()
    }

    /** Tapping the "October 2026" label jumps straight to any day: a plain system date picker,
     *  defaulting to whatever day is currently selected, that both moves the grid to that month
     *  and opens that day's dialog -- a shortcut past however many swipes/taps it'd otherwise
     *  take to get to a date months away. No slide animation here (unlike [changeMonth]): a
     *  jump isn't a swipe in either direction, so there's no natural axis to animate along. */
    private fun showMonthPicker() {
        val initial = Calendar.getInstance().apply { timeInMillis = selectedDayMillis }
        DatePickerDialog(
            this,
            { _, year, month, dayOfMonth ->
                calendar.set(Calendar.YEAR, year)
                calendar.set(Calendar.MONTH, month)
                calendar.set(Calendar.DAY_OF_MONTH, 1)
                renderMonth()
                val picked = Calendar.getInstance().apply {
                    set(year, month, dayOfMonth, 0, 0, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                showDayDialog(picked.timeInMillis)
            },
            initial.get(Calendar.YEAR),
            initial.get(Calendar.MONTH),
            initial.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    /** Called only when the displayed month changes: recomputes the grid range. */
    private fun renderMonth() {
        binding.monthLabel.text = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(calendar.time)
            .replaceFirstChar { it.uppercase() }
        displayedMonth = calendar.get(Calendar.MONTH)

        val monthStart = calendar.clone() as Calendar
        val leading = monthStart.get(Calendar.DAY_OF_WEEK) - 1 // SUNDAY = 1

        val gridStart = monthStart.clone() as Calendar
        gridStart.add(Calendar.DAY_OF_MONTH, -leading)
        gridStartCalendar = gridStart

        buildDays()
    }

    /** Rebuilds the 42 day cells from [gridStartCalendar]/[displayedMonth], expanding [allReminders] via [RecurrenceUtils]. */
    private fun buildDays() {
        val cursor = gridStartCalendar.clone() as Calendar
        val todayMillis = startOfDay(Calendar.getInstance())
        holidaysShown = CalendarPrefs.isHolidaysEnabled(this)
        val displayTitles = allReminders.associate { it.id to NoteFormatting.displayTitle(this, it) }
        val days = mutableListOf<CalendarDay>()
        repeat(42) {
            val dayStart = startOfDay(cursor)
            val notesForDay = notesOn(dayStart)
            days.add(
                CalendarDay(
                    dayOfMonth = cursor.get(Calendar.DAY_OF_MONTH),
                    dateMillis = dayStart,
                    inCurrentMonth = cursor.get(Calendar.MONTH) == displayedMonth,
                    isToday = dayStart == todayMillis,
                    titles = notesForDay.map { note ->
                        DayTitle(
                            text = displayTitles.getValue(note.id),
                            color = NoteColors.resolveArgb(this, note),
                            done = RecurrenceUtils.isCompletedOn(note, dayStart)
                        )
                    },
                    holiday = if (holidaysShown) BrazilianHolidays.on(dayStart) else null
                )
            )
            cursor.add(Calendar.DAY_OF_MONTH, 1)
        }
        renderDays(days)
    }

    /** Pinned first, same convention as the main notes list (NoteRepository.observeAllPaged). */
    private fun notesOn(dayMillis: Long): List<Note> =
        allReminders.filter { RecurrenceUtils.occursOn(it, dayMillis) }.sortedByDescending { it.pinned }

    private fun renderDays(days: List<CalendarDay>) {
        currentDays = days
        days.forEachIndexed { index, day ->
            val cell = dayCells[index]
            val weekdayColumn = index % 7 // grid always starts on Sunday: see renderMonth()
            cell.dayNumber.text = day.dayOfMonth.toString()
            cell.dayNumber.alpha = if (day.inCurrentMonth) 1f else 0.35f
            cell.todayIndicator.visibility = if (day.isToday) View.VISIBLE else View.INVISIBLE
            cell.root.isClickable = day.inCurrentMonth
            cell.root.isEnabled = day.inCurrentMonth
            cell.dayNumber.setTextColor(
                getColor(
                    when {
                        // Holiday tint wins over the plain weekend red/blue -- more specific,
                        // more useful information for that one day.
                        day.holiday != null -> R.color.calendar_holiday_number
                        weekdayColumn == 0 -> R.color.calendar_sunday_number
                        weekdayColumn == 6 -> R.color.calendar_saturday_number
                        else -> R.color.on_surface
                    }
                )
            )
            cell.dayTitles.holiday = day.holiday
            cell.dayTitles.titles = day.titles
            cell.dayTitles.alpha = if (day.inCurrentMonth) 1f else 0.4f
            // The titles are drawn, not text views, so TalkBack only knows what's said here.
            val date = DateUtils.formatDateTime(this, day.dateMillis, DateUtils.FORMAT_SHOW_DATE)
            cell.root.contentDescription = (listOfNotNull(date, day.holiday?.let(::holidayLabel)) + day.titles.map { it.text }).joinToString(", ")
        }
    }

    /** The full name, saying so when it isn't actually a national holiday. */
    private fun holidayLabel(holiday: Holiday): String = when (holiday.kind) {
        Holiday.Kind.NATIONAL -> holiday.name
        Holiday.Kind.OPTIONAL -> getString(R.string.holiday_optional, holiday.name)
        Holiday.Kind.OPTIONAL_UNTIL_14H -> getString(R.string.holiday_optional_until_14h, holiday.name)
        Holiday.Kind.OBSERVANCE -> getString(R.string.holiday_observance, holiday.name)
    }

    private fun onDayClicked(day: CalendarDay) {
        showDayDialog(day.dateMillis)
    }

    /** Takes a raw millis value (not a [CalendarDay]) so the prev/next arrows keep working
     *  across month boundaries, where the adjacent day isn't necessarily a cell in the
     *  currently-rendered grid. */
    private fun showDayDialog(dateMillis: Long) {
        LockState.markActive(this) // the dialog's prev/next arrows land here too
        selectedDayMillis = dateMillis
        val panel = dayPanel?.takeIf { it.isShowing } ?: DayNotesPanel(this, dayPanelActions).also { dayPanel = it }
        renderPanel(panel)
        if (!panel.isShowing) panel.show()
    }

    private fun renderPanel(panel: DayNotesPanel) {
        val day = selectedDayMillis
        val holidayName = if (CalendarPrefs.isHolidaysEnabled(this)) BrazilianHolidays.on(day)?.let(::holidayLabel) else null
        panel.render(day, notesOn(day), holidayName)
    }

    private var dayPanel: DayNotesPanel? = null

    private val dayPanelActions = object : DayNotesPanel.Actions {
        override fun onNoteClick(note: Note) = openEditorForExisting(note.id, note.type)
        override fun onToggleComplete(note: Note, dayMillis: Long, completed: Boolean) =
            toggleCompleted(note, dayMillis, completed)
        override fun onToggleChecklistItem(note: Note, itemIndex: Int, checked: Boolean) =
            toggleChecklistItem(note, itemIndex, checked)
        override fun onRemove(note: Note) = removeNote(note)
        override fun onAdd(dayMillis: Long, noteType: Int) = openEditor(dayMillis, noteType)
        override fun onShowDay(dayMillis: Long) = showDayDialog(dayMillis)
    }

    override fun onDestroy() {
        // Also reached when the lock screen takes over: the panel must not outlive this screen.
        dayPanel?.dismiss()
        super.onDestroy()
    }

    /** Serializes [toggleChecklistItem]/[toggleCompleted]. [DayNotesPanel] hands back the [Note]
     *  it was opened with for every tap, however many taps came before it, so each change has to
     *  be applied to the row as it is *now*, not to that snapshot: writing `snapshot.copy(...)`
     *  meant ticking a second checklist item silently un-ticked the first one again, and marking
     *  a note done after ticking an item (or the reverse) reverted whichever came first. The
     *  mutex keeps two quick taps from both re-reading before either has written. */
    private val dayDialogWriteMutex = Mutex()

    private fun toggleChecklistItem(note: Note, itemIndex: Int, checked: Boolean) {
        LockState.markActive(this) // taps inside a dialog don't reach onUserInteraction
        lifecycleScope.launch {
            dayDialogWriteMutex.withLock {
                repository.edit(note.id) { current ->
                    val items = ChecklistItem.parse(current.body).toMutableList()
                    if (itemIndex !in items.indices) return@edit current
                    items[itemIndex] = items[itemIndex].copy(checked = checked)
                    current.copy(body = ChecklistItem.serialize(items))
                }
            }
        }
    }

    private fun toggleCompleted(note: Note, dayMillis: Long, completed: Boolean) {
        LockState.markActive(this)
        lifecycleScope.launch {
            dayDialogWriteMutex.withLock {
                repository.edit(note.id) { RecurrenceUtils.withCompletion(it, dayMillis, completed) }
            }
            // Updates (or cancels, once nothing's left) the ongoing notification right away
            // instead of waiting for the next app open or the 9am alarm.
            ReminderNotifier.checkAndNotify(applicationContext)
        }
    }

    private fun removeNote(note: Note) {
        lifecycleScope.launch {
            repository.delete(note.id)
            ReminderNotifier.checkAndNotify(applicationContext)
            NoteReminderScheduler.cancel(applicationContext, note.id)
        }
        Snackbar.make(binding.root, R.string.note_deleted_message, Snackbar.LENGTH_LONG)
            .setAnchorView(binding.addNoteButton)
            .setAction(R.string.action_undo) {
                lifecycleScope.launch {
                    repository.restore(note.id)
                    NoteReminderScheduler.schedule(applicationContext, note)
                }
            }
            .show()
    }

    private fun openEditor(dueDate: Long, type: Int) {
        val intent = Intent(this, NoteEditorActivity::class.java)
        intent.putExtra(NoteEditorActivity.EXTRA_NOTE_TYPE, type)
        intent.putExtra(NoteEditorActivity.EXTRA_DUE_DATE, dueDate)
        startActivity(intent)
    }

    private fun openEditorForExisting(noteId: Long, type: Int) {
        val intent = Intent(this, NoteEditorActivity::class.java)
        intent.putExtra(NoteEditorActivity.EXTRA_NOTE_ID, noteId)
        intent.putExtra(NoteEditorActivity.EXTRA_NOTE_TYPE, type)
        startActivity(intent)
    }

    private fun startOfDay(cal: Calendar): Long = (cal.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    companion object {
        private const val PREFS_NAME = "calendar_prefs"
        private const val KEY_BATTERY_PROMPT_SHOWN = "battery_prompt_shown"
        const val EXTRA_OPEN_TODAY = "open_today"
        /** A specific start-of-day millis value to open straight to (see [openDayMillisFrom]) --
         *  used by the home-screen widget's per-note taps, so each one lands on its own due day
         *  instead of always today's. */
        const val EXTRA_OPEN_DAY_MILLIS = "open_day_millis"
        private const val ACTION_NEW_TEXT_NOTE = "com.example.notepad.action.NEW_TEXT_NOTE"
        private const val ACTION_NEW_CHECKLIST_NOTE = "com.example.notepad.action.NEW_CHECKLIST_NOTE"

        /** How long a day cell waits, from touch-down, before showing press feedback -- see
         *  [animateDayPress]'s doc. Matches [android.view.ViewConfiguration.getTapTimeout]'s
         *  intent (the delay Android's own scrollable widgets use for the same "don't flash
         *  pressed state if this turns into a swipe" reason) without querying it per-touch. */
        private const val TAP_PRESS_DELAY_MS = 100L
    }
}
