package com.example.notepad

import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.BackupHelper
import com.example.notepad.data.DayMath
import com.example.notepad.data.Note
import com.example.notepad.data.NoteRepository
import com.example.notepad.data.NoteZone
import com.example.notepad.notification.BootReceiver
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Reminders follow the clock: the receiver that sets the alarms again hears about every change,
 *  and the days in the database move with the time zone. The calculations are covered on the JVM by
 *  `NoteZoneTest` and `NoteReminderTriggerTest`. Changes this process's zone, never the device's. */
@RunWith(AndroidJUnit4::class)
class ReminderRearmTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var repository: NoteRepository
    private lateinit var originalZone: TimeZone

    @Before
    fun setUp() {
        TestPrereqs.resetAppState()
        val db = AppDatabase.getInstance(context)
        repository = NoteRepository(db.noteDao(), context, db.noteTombstoneDao())
        originalZone = TimeZone.getDefault()
        inZone("America/Sao_Paulo")
    }

    @After
    fun restoreZone() {
        TimeZone.setDefault(originalZone)
        runBlocking { NoteZone.update(context) }
    }

    private fun inZone(id: String): Boolean {
        TimeZone.setDefault(TimeZone.getTimeZone(id))
        return runBlocking { NoteZone.update(context) }
    }

    @Test
    fun receiver_isRegisteredForEveryEventThatAffectsAlarms_andNotExported() {
        listOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED
        ).forEach { action ->
            val matches = context.packageManager
                .queryBroadcastReceivers(Intent(action).setPackage(context.packageName), 0)
                .filter { it.activityInfo.name == BootReceiver::class.java.name }
            assertEquals("receivers for $action", 1, matches.size)
            assertFalse(matches.single().activityInfo.exported)
        }
    }

    @Test
    fun changingTheZone_movesTheStoredDay_withoutCountingAsAnEdit() {
        val id = runBlocking {
            repository.insert(Note(title = "Today", body = "", dueDate = DayMath.startOfDay(NOON), modifiedDate = 100L))
        }

        assertTrue(inZone("Europe/Lisbon"))

        val moved = runBlocking { repository.getById(id)!! }
        assertEquals(DayMath.startOfDay(NOON), moved.dueDate)
        assertEquals(100L, moved.modifiedDate)
        assertFalse("nothing left to move", inZone("Europe/Lisbon"))
    }

    @Test
    fun aBackupFromAnotherZone_keepsItsDates() {
        val json = BackupHelper.toJson(listOf(Note(title = "Today", body = "", dueDate = DayMath.startOfDay(NOON))))
        inZone("Asia/Tokyo")

        assertEquals(DayMath.startOfDay(NOON), BackupHelper.fromJson(json)!!.single().dueDate)
    }

    private companion object {
        /** 10 July 2026, 12:00 UTC: the same date in all the zones used here. */
        const val NOON = 1_783_684_800_000L
    }
}
