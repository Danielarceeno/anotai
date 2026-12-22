package com.example.notepad.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every schema version must either have a migration to the next one or be explicitly listed as too
 * old to upgrade. [AppDatabase] refuses to open (instead of wiping every note) when neither holds,
 * so bumping the version without writing its migration has to fail here first, not on a device.
 */
class AppDatabaseMigrationPolicyTest {

    /** The highest `<version>.json` Room has exported: `@Database`'s own version isn't readable by
     *  reflection. Gradle runs unit tests with the module directory as the working directory. */
    private val currentVersion = File("schemas/com.example.notepad.data.AppDatabase")
        .listFiles().orEmpty().maxOf { it.nameWithoutExtension.toInt() }

    @Test
    fun everyVersionEitherMigratesToTheNextOneOrIsKnownToHaveNoPath() {
        val steps = AppDatabase.ALL_MIGRATIONS.map { it.startVersion to it.endVersion }
        val firstSupported = AppDatabase.VERSIONS_WITHOUT_MIGRATION_PATH.max() + 1

        assertEquals((firstSupported until currentVersion).map { it to it + 1 }, steps)
    }

    @Test
    fun onlyVersionsOlderThanTheFirstMigrationMayBeWiped() {
        assertEquals((1..6).toList(), AppDatabase.VERSIONS_WITHOUT_MIGRATION_PATH.toList())
        assertTrue(AppDatabase.ALL_MIGRATIONS.none { it.startVersion in AppDatabase.VERSIONS_WITHOUT_MIGRATION_PATH })
    }
}
