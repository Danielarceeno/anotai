package com.example.notepad

import androidx.room.Room
import androidx.room.migration.Migration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.notepad.data.AppDatabase
import net.sqlcipher.database.SQLiteDatabase
import net.sqlcipher.database.SupportFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [AppDatabase] used `fallbackToDestructiveMigration()`, so a forgotten migration -- or an older
 * build installed over a newer database -- silently erased every note. Both must now refuse to
 * open and leave the file alone; only versions that never had an upgrade path (1-6) are wiped.
 *
 * The table here is a stand-in, not the real schema: what's under test is whether Room touches the
 * file at all, which it decides from the version number alone.
 */
@RunWith(AndroidJUnit4::class)
class AppDatabaseMissingMigrationTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName = "missing-migration-test.db"
    private val passphrase = "missing-migration-test"

    @Before
    fun setUp() {
        SQLiteDatabase.loadLibs(context)
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    private fun seed(version: Int) {
        val file = context.getDatabasePath(dbName).apply { parentFile?.mkdirs() }
        val db = SQLiteDatabase.openOrCreateDatabase(file, passphrase, null)
        db.execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY, title TEXT)")
        db.execSQL("INSERT INTO notes (title) VALUES ('precious')")
        db.version = version
        db.close()
    }

    private fun openWithAppPolicy(migrations: Array<Migration> = AppDatabase.ALL_MIGRATIONS) {
        val builder = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .openHelperFactory(SupportFactory(SQLiteDatabase.getBytes(passphrase.toCharArray())))
        val db = with(AppDatabase) { builder.applyMigrationPolicy(migrations) }.build()
        try {
            db.openHelper.writableDatabase
        } finally {
            db.close()
        }
    }

    private fun savedTitlesAndVersion(): Pair<List<String>, Int> {
        val db = SQLiteDatabase.openDatabase(
            context.getDatabasePath(dbName).absolutePath, passphrase, null, SQLiteDatabase.OPEN_READWRITE
        )
        val titles = mutableListOf<String>()
        db.rawQuery("SELECT title FROM notes", null).use { while (it.moveToNext()) titles.add(it.getString(0)) }
        return (titles to db.version).also { db.close() }
    }

    @Test
    fun missingMigration_failsAndKeepsTheData() {
        seed(version = 14)
        assertThrows(IllegalStateException::class.java) {
            openWithAppPolicy(AppDatabase.ALL_MIGRATIONS.filter { it.startVersion != 14 }.toTypedArray())
        }
        assertEquals(listOf("precious") to 14, savedTitlesAndVersion())
    }

    @Test
    fun databaseFromANewerBuild_failsAndKeepsTheData() {
        seed(version = 16)
        assertThrows(IllegalStateException::class.java) { openWithAppPolicy() }
        assertEquals(listOf("precious") to 16, savedTitlesAndVersion())
    }

    @Test
    fun versionThatNeverHadAMigration_isStillWiped() {
        seed(version = 6)
        openWithAppPolicy()
        assertEquals(emptyList<String>() to 15, savedTitlesAndVersion())
    }
}
