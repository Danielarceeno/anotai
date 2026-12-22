package com.example.notepad.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.biometric.BiometricManager
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.lifecycleScope
import androidx.test.espresso.idling.CountingIdlingResource
import com.example.notepad.R
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.BackupHelper
import com.example.notepad.data.NoteRepository
import com.example.notepad.data.drive.DriveAuth
import com.example.notepad.data.drive.DriveBackupHelper
import com.example.notepad.databinding.ActivitySettingsBinding
import com.example.notepad.databinding.DialogConfirmPinBinding
import com.example.notepad.databinding.DialogSetPinBinding
import com.example.notepad.notification.ReminderPrefs
import com.example.notepad.security.SecurityPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One screen for everything that isn't a note: reminder time, folders, trash, backup, PIN lock. */
class SettingsActivity : LockGuardedActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var repository: NoteRepository

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let { exportTo(it) }
    }
    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { importFrom(it) }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (redirectToLockScreenIfLocked()) return
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.fitSystemBars(binding.toolbar)

        val db = AppDatabase.getInstance(this)
        repository = NoteRepository(db.noteDao(), applicationContext, db.noteTombstoneDao())

        binding.toolbar.setNavigationOnClickListener { finish() }

        updateThemeValueText()
        binding.themeRow.setOnClickListener { showThemePicker() }

        binding.verticalSwipeSwitch.isChecked = CalendarPrefs.isVerticalSwipeEnabled(this)
        binding.verticalSwipeSwitch.setOnCheckedChangeListener { _, isChecked ->
            CalendarPrefs.setVerticalSwipeEnabled(this, isChecked)
        }

        binding.holidaysSwitch.isChecked = CalendarPrefs.isHolidaysEnabled(this)
        binding.holidaysSwitch.setOnCheckedChangeListener { _, isChecked ->
            CalendarPrefs.setHolidaysEnabled(this, isChecked)
        }

        binding.overdueHighlightSwitch.isChecked = CalendarPrefs.isOverdueHighlightEnabled(this)
        binding.overdueHighlightSwitch.setOnCheckedChangeListener { _, isChecked ->
            CalendarPrefs.setOverdueHighlightEnabled(this, isChecked)
        }

        binding.notificationsSwitch.isChecked = ReminderPrefs.isEnabled(this)
        binding.notificationsSwitch.setOnCheckedChangeListener { _, isChecked ->
            ReminderPrefs.setEnabled(this, isChecked)
            if (!isChecked) {
                androidx.core.app.NotificationManagerCompat.from(this)
                    .cancel(com.example.notepad.notification.ReminderNotifier.NOTIFICATION_ID)
            }
        }

        binding.foldersRow.setOnClickListener { startActivity(Intent(this, FoldersActivity::class.java)) }
        binding.trashRow.setOnClickListener { startActivity(Intent(this, TrashActivity::class.java)) }

        updateWidgetRangeText()
        binding.widgetRangeRow.setOnClickListener { showWidgetRangePicker() }

        binding.exportRow.setOnClickListener { exportLauncher.launch("notepad-backup.json") }
        binding.importRow.setOnClickListener { importLauncher.launch(arrayOf("application/json", "text/*")) }

        updateDriveRow()
        binding.driveBackupRow.setOnClickListener { startActivity(Intent(this, DriveSyncActivity::class.java)) }

        binding.pinLockSwitch.isChecked = SecurityPrefs.isPinEnabled(this)
        updatePinDependentRows()
        binding.pinLockSwitch.setOnCheckedChangeListener { _, isChecked ->
            // Also fires when a cancelled dialog below puts the switch back: only a switch that
            // disagrees with what's stored is an actual request to change something.
            if (isChecked == SecurityPrefs.isPinEnabled(this)) return@setOnCheckedChangeListener
            if (isChecked) {
                showSetPinDialog(onCancel = { binding.pinLockSwitch.isChecked = false })
            } else {
                showConfirmPinDialog(
                    onConfirmed = {
                        SecurityPrefs.clearPin(this)
                        updatePinDependentRows()
                    },
                    onCancel = { binding.pinLockSwitch.isChecked = true }
                )
            }
        }
        binding.changePinRow.setOnClickListener {
            showConfirmPinDialog(onConfirmed = { showSetPinDialog(onCancel = {}) }, onCancel = {})
        }

        updateAutoLockValueText()
        binding.autoLockRow.setOnClickListener { showAutoLockPicker() }

        binding.biometricSwitch.isChecked = SecurityPrefs.isBiometricEnabled(this)
        binding.biometricSwitch.setOnCheckedChangeListener { _, isChecked ->
            SecurityPrefs.setBiometricEnabled(this, isChecked)
        }

        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        binding.versionView.text = getString(
            R.string.settings_version, packageInfo.versionName, PackageInfoCompat.getLongVersionCode(packageInfo)
        )
    }

    override fun onResume() {
        super.onResume()
        if (redirectToLockScreenIfLocked()) return
        // Reflects a sign-in/out that happened in DriveSyncActivity without needing to recreate
        // this screen.
        updateDriveRow()
    }

    private fun updatePinDependentRows() {
        val pinEnabled = SecurityPrefs.isPinEnabled(this)
        binding.changePinRow.visibility = if (pinEnabled) View.VISIBLE else View.GONE
        binding.autoLockRow.visibility = if (pinEnabled) View.VISIBLE else View.GONE
        val biometricAvailable = BiometricManager.from(this)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        binding.biometricRow.visibility = if (pinEnabled && biometricAvailable) View.VISIBLE else View.GONE
        if (!pinEnabled) binding.biometricSwitch.isChecked = false
    }

    private fun updateAutoLockValueText() {
        val minutes = SecurityPrefs.getAutoLockMinutes(this)
        binding.autoLockValue.text = when (minutes) {
            SecurityPrefs.AUTO_LOCK_NEVER -> getString(R.string.auto_lock_never)
            1 -> getString(R.string.auto_lock_one_minute)
            else -> getString(R.string.auto_lock_minutes, minutes)
        }
    }

    private fun showAutoLockPicker() {
        val options = intArrayOf(1, 5, 15, 30, SecurityPrefs.AUTO_LOCK_NEVER)
        val labels = options.map {
            when (it) {
                SecurityPrefs.AUTO_LOCK_NEVER -> getString(R.string.auto_lock_never)
                1 -> getString(R.string.auto_lock_one_minute)
                else -> getString(R.string.auto_lock_minutes, it)
            }
        }.toTypedArray()
        val current = options.indexOf(SecurityPrefs.getAutoLockMinutes(this)).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle(R.string.settings_auto_lock_title)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                SecurityPrefs.setAutoLockMinutes(this, options[which])
                updateAutoLockValueText()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.reminder_cancel, null)
            .show()
    }

    private fun updateThemeValueText() {
        binding.themeValue.text = getString(
            when (ThemePrefs.getMode(this)) {
                ThemePrefs.MODE_LIGHT -> R.string.theme_light
                ThemePrefs.MODE_DARK -> R.string.theme_dark
                else -> R.string.theme_system
            }
        )
    }

    private fun showThemePicker() {
        val labels = arrayOf(getString(R.string.theme_system), getString(R.string.theme_light), getString(R.string.theme_dark))
        val modes = intArrayOf(ThemePrefs.MODE_SYSTEM, ThemePrefs.MODE_LIGHT, ThemePrefs.MODE_DARK)
        val current = modes.indexOf(ThemePrefs.getMode(this)).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle(R.string.settings_theme_title)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                ThemePrefs.setMode(this, modes[which])
                updateThemeValueText()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.reminder_cancel, null)
            .show()
    }

    private fun exportTo(uri: Uri) {
        lifecycleScope.launch {
            try {
                BackupHelper.export(applicationContext, uri, repository.getAllForExport())
                Toast.makeText(this@SettingsActivity, R.string.export_success, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@SettingsActivity, R.string.export_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun importFrom(uri: Uri) {
        lifecycleScope.launch {
            val notes = BackupHelper.import(applicationContext, uri)
            if (notes == null) {
                Toast.makeText(this@SettingsActivity, R.string.import_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val saved = repository.importNotes(notes)
            saved.forEach { com.example.notepad.notification.NoteReminderScheduler.schedule(applicationContext, it) }
            val message = if (saved.isEmpty()) {
                getString(R.string.import_nothing_new)
            } else {
                resources.getQuantityString(R.plurals.import_success, saved.size, saved.size)
            }
            Toast.makeText(this@SettingsActivity, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateWidgetRangeText() {
        binding.widgetRangeValue.text = when (com.example.notepad.widget.WidgetPrefs.getRangeDays(this)) {
            3 -> getString(R.string.widget_range_3_days)
            7 -> getString(R.string.widget_range_7_days)
            else -> getString(R.string.widget_range_today)
        }
    }

    private fun showWidgetRangePicker() {
        val daysOptions = intArrayOf(1, 3, 7)
        val labels = arrayOf(
            getString(R.string.widget_range_today),
            getString(R.string.widget_range_3_days),
            getString(R.string.widget_range_7_days)
        )
        val current = daysOptions.indexOf(com.example.notepad.widget.WidgetPrefs.getRangeDays(this)).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle(R.string.settings_widget_range_title)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                com.example.notepad.widget.WidgetPrefs.setRangeDays(this, daysOptions[which])
                updateWidgetRangeText()
                com.example.notepad.widget.TodayNotesWidgetProvider.notifyNotesChanged(applicationContext)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.reminder_cancel, null)
            .show()
    }

    private fun updateDriveRow() {
        val account = DriveBackupHelper.lastSignedInAccount(this)
        binding.driveBackupSubtitle.text = when {
            account == null -> getString(R.string.settings_drive_not_signed_in)
            DriveAuth.needsAuthorization(this) -> getString(R.string.drive_needs_authorization)
            else -> getString(
                R.string.drive_signed_in_as,
                account.email ?: account.displayName ?: getString(R.string.drive_sync_google_label)
            )
        }
    }

    /** Asks for the PIN already in use before [onConfirmed] may change or remove it -- otherwise
     *  anyone handed the unlocked phone could take the lock over. A wrong PIN keeps the dialog
     *  open with an error; the only ways out are the right PIN or [onCancel]. */
    private fun showConfirmPinDialog(onConfirmed: () -> Unit, onCancel: () -> Unit) {
        val dialogBinding = DialogConfirmPinBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.enter_current_pin_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.reminder_done, null)
            .setNegativeButton(R.string.reminder_cancel) { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .create()

        dialog.setOnShowListener {
            val confirmButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            confirmButton.setOnClickListener {
                val pin = dialogBinding.currentPinInput.text.toString()
                confirmButton.isEnabled = false
                pinCheckIdlingResource.increment()
                lifecycleScope.launch {
                    try {
                        // PBKDF2, so off the main thread -- same as NoteEditorActivity.tryUnlockNote.
                        val matches = withContext(Dispatchers.Default) {
                            SecurityPrefs.checkPin(applicationContext, pin)
                        }
                        // Cancelled while the check was still running: onCancel already ran.
                        if (!dialog.isShowing) return@launch
                        if (matches) {
                            dialog.dismiss()
                            onConfirmed()
                        } else {
                            dialogBinding.currentPinErrorView.visibility = View.VISIBLE
                            confirmButton.isEnabled = true
                        }
                    } finally {
                        pinCheckIdlingResource.decrement()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showSetPinDialog(onCancel: () -> Unit) {
        val dialogBinding = DialogSetPinBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.set_pin_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.settings_pin_lock_title, null)
            .setNegativeButton(R.string.reminder_cancel) { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val pin = dialogBinding.newPinInput.text.toString()
                val confirm = dialogBinding.confirmPinInput.text.toString()
                when {
                    pin.length < 4 -> showPinError(dialogBinding, R.string.pin_too_short)
                    pin != confirm -> showPinError(dialogBinding, R.string.pin_mismatch)
                    else -> {
                        SecurityPrefs.setPin(this, pin)
                        updatePinDependentRows()
                        dialog.dismiss()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showPinError(dialogBinding: DialogSetPinBinding, messageRes: Int) {
        dialogBinding.pinErrorView.setText(messageRes)
        dialogBinding.pinErrorView.visibility = View.VISIBLE
    }

    companion object {
        /** Testability seam for [showConfirmPinDialog]'s off-main-thread check; no effect unless
         *  a test registers it -- see [NoteEditorActivity.unlockIdlingResource]. */
        val pinCheckIdlingResource = CountingIdlingResource("SettingsActivity.pinCheck")
    }
}
