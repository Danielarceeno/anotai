package com.example.notepad.data.drive

import android.content.Context
import com.example.notepad.data.AppDatabase
import com.example.notepad.data.BackupHelper
import com.example.notepad.data.BackupRefs
import com.example.notepad.data.Note
import com.example.notepad.data.NoteZone
import com.example.notepad.data.PortableRefs
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.Scope
import com.google.api.client.googleapis.extensions.android.gms.auth.GoogleAccountCredential
import com.google.api.client.http.ByteArrayContent
import com.google.api.client.http.FileContent
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.drive.Drive
import com.google.api.services.drive.DriveScopes
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.notepad.data.NoteRepository
import com.example.notepad.notification.NoteReminderScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Backs the notes up to the signed-in Google account's hidden Drive "app data" folder --
 * invisible in the user's regular Drive UI, scoped so this app can only ever see files it
 * created itself. Requires an OAuth client (Android type) for this app's package name + signing
 * certificate to exist in Google Cloud Console with the Drive API enabled; without that, sign-in
 * will fail with a developer-facing error (not something end users can fix on their own).
 *
 * One JSON file, same format as the manual export without a password in [BackupHelper]. SettingsActivity's "back up
 * now" / "restore backup" flows both call [mergeByUuid] against whatever's currently in Drive
 * before writing anything, so two devices that each added different notes since the last sync
 * both end up with the union instead of one silently overwriting the other.
 *
 * Attached photos sit next to it, one Drive file each, named after the note's uuid and the photo's
 * file name. They never change once uploaded, so a sync only transfers the ones a side is missing.
 */
object DriveBackupHelper {
    private const val BACKUP_FILE_NAME = "anotai-backup.json"
    private const val PHOTO_PREFIX = "photo-"
    private const val APP_NAME = "Anotaí"
    private const val PERIODIC_WORK_NAME = "drive_periodic_backup"
    private const val IMMEDIATE_WORK_NAME = "drive_immediate_backup"
    private const val PREFS_NAME = "drive_backup_prefs"
    private const val KEY_INTERVAL_HOURS = "interval_hours"
    private const val DEFAULT_INTERVAL_HOURS = 12
    private const val KEY_LAST_SYNC_MILLIS = "last_sync_millis"
    private const val KEY_LAST_SYNC_NOTE_COUNT = "last_sync_note_count"

    /** The user's chosen auto-backup interval in hours, set from Settings. WorkManager's own
     *  minimum for periodic work is 15 minutes, well under any of the offered choices. */
    fun getIntervalHours(context: Context): Int =
        prefs(context).getInt(KEY_INTERVAL_HOURS, DEFAULT_INTERVAL_HOURS)

    fun setIntervalHours(context: Context, hours: Int) {
        prefs(context).edit().putInt(KEY_INTERVAL_HOURS, hours).apply()
    }

    /** Every [getIntervalHours] hours, only on a network connection, via [DriveBackupWorker].
     *  Safe to call repeatedly (e.g. every app launch, or right after the interval is changed in
     *  Settings) -- [ExistingPeriodicWorkPolicy.UPDATE] re-applies these params to an
     *  already-scheduled run without resetting its next run time from scratch. */
    fun schedulePeriodicBackup(context: Context) {
        val request = PeriodicWorkRequestBuilder<DriveBackupWorker>(getIntervalHours(context).toLong(), TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** Runs [DriveBackupWorker] once, right away (network permitting) instead of waiting for the
     *  next periodic tick -- called after creating a note so it doesn't sit unsynced for up to
     *  [getIntervalHours]. [ExistingWorkPolicy.REPLACE]: several notes created in quick succession
     *  only need the latest request to actually run, since each one is a full resync anyway. A
     *  no-op (the worker itself checks) if nobody's signed in to Drive. */
    fun triggerImmediateBackup(context: Context) {
        val request = OneTimeWorkRequestBuilder<DriveBackupWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(IMMEDIATE_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    /** When [backup] last actually uploaded something, or 0 if never. */
    fun getLastSyncMillis(context: Context): Long = prefs(context).getLong(KEY_LAST_SYNC_MILLIS, 0L)

    /** How many notes were in the merged set as of the last successful [backup]. */
    fun getLastSyncNoteCount(context: Context): Int = prefs(context).getInt(KEY_LAST_SYNC_NOTE_COUNT, 0)

    fun cancelPeriodicBackup(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
    }

    /**
     * Merges a remote backup's notes against this device's own, matched by [Note.uuid] (stable
     * across devices, unlike the local autoincrement [Note.id]) instead of replacing one side
     * wholesale: for a uuid present on both sides, whichever copy has the newer [Note.modifiedDate]
     * wins; a uuid present on only one side is just kept. The winning remote copy is returned with
     * the matching local row's [Note.id] substituted in, so applying the result locally is a plain
     * update instead of a delete-and-reinsert; a uuid that doesn't exist locally yet keeps its
     * (local-storage-absent) `id = 0`, which the caller inserts as a new row.
     *
     * [local] only ever contains *active* notes ([com.example.notepad.data.NoteRepository
     * .getAllForExport]), so a note this device trashed looks identical here to one it never
     * had at all -- without [tombstones] (uuid -> when it was deleted; pass
     * [com.example.notepad.data.NoteRepository.mergeTombstones]'s result, not just
     * [com.example.notepad.data.NoteRepository.getTombstones], so a deletion made on *another*
     * device is caught too, not only this one's own) a deleted note's remote copy would get
     * merged back in as "remote-only" on every single backup, forever. A tombstoned uuid is
     * dropped unless the surviving copy was modified *after* the deletion (someone is still
     * actively using that note), in which case it still wins through, same as any other
     * newer-edit-wins conflict here. That drop applies both to a remote-only note (never had it
     * tombstoned locally, e.g. deleted on a third device) and to a note still active in [local]
     * (deleted on some *other* device after this one last synced, so this device never got the
     * chance to trash it and record its own tombstone) -- [MergeResult.locallyDeletedIds] is the
     * latter case, for the caller to actually trash locally since this function only computes
     * the merge, it doesn't touch the database.
     */
    fun mergeByUuid(local: List<Note>, remote: List<Note>, tombstones: Map<String, Long> = emptyMap()): MergeResult {
        // One copy per uuid, the newest: a backup file can hold several of the same note (written
        // by an app version, or from a database, that had duplicated it), which must neither be
        // added several times nor hide the latest edit behind an older copy.
        val remoteByUuid = remote.groupBy { it.uuid }.mapValues { (_, copies) -> copies.maxByOrNull { it.modifiedDate }!! }
        val locallyDeletedIds = mutableListOf<Long>()
        val merged = local.mapNotNull { localNote ->
            val remoteNote = remoteByUuid[localNote.uuid]
            val winner = if (remoteNote != null && remoteNote.modifiedDate > localNote.modifiedDate) {
                remoteNote.copy(id = localNote.id)
            } else {
                localNote
            }
            if (isDeleted(winner, tombstones[localNote.uuid])) {
                locallyDeletedIds.add(localNote.id)
                null
            } else {
                winner
            }
        }
        val localUuids = local.map { it.uuid }.toSet()
        // A remote-only note's `id` is some *other* device's local row id -- meaningless (and
        // potentially collision-prone) here, so it's reset to 0 like any other not-yet-inserted
        // Note, consistent with what a remote-wins match above already does via .copy(id = ...).
        val remoteOnly = remoteByUuid.values
            .filter { it.uuid !in localUuids }
            .filterNot { isDeleted(it, tombstones[it.uuid]) }
            .map { it.copy(id = 0L) }
        return MergeResult(merged + remoteOnly, locallyDeletedIds)
    }

    internal fun isDeleted(note: Note, deletedAt: Long?) = deletedAt != null && deletedAt >= note.modifiedDate

    /**
     * What a merged note coming from the remote should become, given this device's row for it
     * ([current]) and tombstone ([deletedAt]) as they are right before writing. The merge worked
     * on what was here before the download, which can take seconds: an edit or a deletion the user
     * made in the meantime must not be overwritten by it. Returns [incoming] to write it,
     * [current] to leave that alone, or null if the note is deleted.
     */
    internal fun resolveBeforeWrite(incoming: Note, current: Note?, deletedAt: Long?): Note? = when {
        current != null && current.activeState == Note.ACTIVE ->
            if (current.modifiedDate >= incoming.modifiedDate) current else incoming
        isDeleted(incoming, deletedAt) -> null
        else -> incoming
    }

    /** [notes] is what the caller should upload/apply as the new merged state; [locallyDeletedIds]
     *  are local row ids (always from [local] in [mergeByUuid], so always a real, already-assigned
     *  id, never 0) that need [com.example.notepad.data.NoteRepository.trashLocally] called on
     *  them to actually apply a deletion this device only just learned about from another device. */
    data class MergeResult(val notes: List<Note>, val locallyDeletedIds: List<Long>)

    fun signInClient(context: Context): GoogleSignInClient {
        val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(DriveScopes.DRIVE_APPDATA))
            .build()
        return GoogleSignIn.getClient(context, options)
    }

    /** The account last signed in with Drive-appdata consent already granted, or null. */
    fun lastSignedInAccount(context: Context): GoogleSignInAccount? {
        val account = GoogleSignIn.getLastSignedInAccount(context) ?: return null
        val hasScope = GoogleSignIn.hasPermissions(account, Scope(DriveScopes.DRIVE_APPDATA))
        return if (hasScope) account else null
    }

    fun signOut(context: Context, onComplete: () -> Unit) {
        signInClient(context).signOut().addOnCompleteListener { onComplete() }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Serializes every call to [syncNow] process-wide -- see its doc for why. */
    private val syncMutex = Mutex()

    data class SyncResult(val notes: List<Note>, val addedCount: Int, val hadRemoteBackup: Boolean)

    /** The remote half of a sync, abstracted out of [syncNow] so [DriveBackupHelperSyncRaceTest]
     *  can race two [syncNow] calls against a fake, in-memory remote instead of a real Drive
     *  account -- the [Mutex] guarantee being tested is about this app's own two callers
     *  overlapping, not about Drive itself. [RealDriveRemoteStore] (the production default) is
     *  just [restore]/[backup] with the `context`/`account` already bound. */
    interface DriveRemoteStore {
        suspend fun restore(): BackupHelper.BackupData?
        suspend fun backup(notes: List<Note>, tombstones: Map<String, Long>)

        /** Downloads a note's photo into [dest]; false if the remote doesn't have it. */
        suspend fun fetchPhoto(uuid: String, photoName: String, dest: File): Boolean = false
    }

    private class RealDriveRemoteStore(
        private val context: Context,
        private val account: GoogleSignInAccount
    ) : DriveRemoteStore {
        override suspend fun restore() = DriveBackupHelper.restore(context, account)
        override suspend fun backup(notes: List<Note>, tombstones: Map<String, Long>) =
            DriveBackupHelper.backup(context, account, notes, tombstones)

        private var photoIds: Map<String, String>? = null

        override suspend fun fetchPhoto(uuid: String, photoName: String, dest: File): Boolean =
            withContext(Dispatchers.IO) {
                val service = driveService(context, account)
                val ids = photoIds ?: listPhotos(service).also { photoIds = it }
                val fileId = ids[photoDriveName(uuid, photoName)] ?: return@withContext false
                BackupRefs.writePhoto(dest) { out ->
                    service.files().get(fileId).executeMediaAsInputStream().use { it.copyTo(out) }
                }
                true
            }
    }

    /**
     * The one place every Drive sync path goes through: the manual "Sync"/"Restore" buttons in
     * [com.example.notepad.ui.DriveSyncActivity], the first-sign-in backup, and
     * [DriveBackupWorker]'s periodic and immediate (triggered right after creating a note) runs.
     * A single process-wide [Mutex] serializes them.
     *
     * Without it, two syncs running at the same moment -- e.g. the periodic worker firing right
     * as a just-created note's [triggerImmediateBackup] run kicks off, or that happening while
     * the user is also sitting on the sync screen tapping the button -- could each call [restore]
     * before either has called [backup] with its own result, so both independently decide the
     * same remote-only note needs inserting locally and both call [NoteRepository.insert] for it:
     * two local rows, same uuid, genuinely duplicated. [mergeByUuid]'s one copy per uuid only
     * guards against a single read seeing a duplicate *within* one remote file; it can't do
     * anything about two overlapping reads/writes racing each other.
     *
     * [account] is nullable only so a test can override [remoteStore] without needing a real
     * signed-in account at all; every production call site always has one (it's only ever
     * absent here because [RealDriveRemoteStore]'s default construction is never evaluated once
     * [remoteStore] is supplied explicitly).
     */
    suspend fun syncNow(
        context: Context,
        repository: NoteRepository,
        account: GoogleSignInAccount? = null,
        remoteStore: DriveRemoteStore = RealDriveRemoteStore(context, requireNotNull(account) {
            "account is required unless remoteStore is overridden"
        })
    ): SyncResult =
        syncMutex.withLock {
            NoteZone.update(context) // the backup says its days are in the current zone
            val local = repository.getAllForExport()
            val remoteData = remoteStore.restore()
            var addedCount = 0
            val merged = if (remoteData != null) {
                val tombstones = repository.mergeTombstones(remoteData.tombstones)
                val result = mergeByUuid(local, remoteData.notes, tombstones)
                // Counted from the merge itself (id == 0 is "this device didn't have it yet"),
                // not as `merged.size - local.size`: that difference also subtracts every note
                // the same merge trashed, so it under-reported -- or went negative -- whenever a
                // sync both brought notes in and applied another device's deletions.
                addedCount = result.notes.count { it.id == 0L }
                val refs = BackupHelper.matchRenamedFolders(context, local, remoteData)
                applyMergeResult(context, repository, local, result, refs)
            } else {
                local
            }
            remoteStore.backup(merged, repository.getTombstones())
            // After the upload: downloads can be slow, and another device's sync landing between
            // the restore and the backup above is what this shouldn't make more likely.
            fetchMissingPhotos(context, repository, merged, remoteStore)
            SyncResult(merged, addedCount, hadRemoteBackup = remoteData != null)
        }

    /** Applies a [mergeByUuid] result locally: a merged note with `id == 0` is one this device
     *  didn't have yet (insert); one that kept an existing local id is an update -- but only if
     *  the remote copy actually won. A note [mergeByUuid] left exactly as it was in [local] is
     *  skipped: on a typical sync that's nearly all of them, and each [NoteRepository.update]
     *  costs a write transaction, a paged-list invalidation and a refresh of every home-screen
     *  widget. [MergeResult.locallyDeletedIds] are trashed too -- notes this device still had
     *  active, but that the merge found a newer tombstone for from another device.
     *
     *  Returns the merged notes as stored here: a remote note's folder and photo are only turned
     *  into local ones (see [BackupHelper.localize]) at this point, for the notes that won. */
    private suspend fun applyMergeResult(
        context: Context,
        repository: NoteRepository,
        local: List<Note>,
        result: MergeResult,
        refs: Map<String, PortableRefs>
    ): List<Note> {
        val localById = local.associateBy { it.id }
        val applied = result.notes.mapNotNull { note ->
            if (note.id != 0L && note == localById[note.id]) return@mapNotNull note
            // [local] is only the active notes. One restored on another device is still a trashed
            // row here: it has to be brought back, not inserted a second time beside it.
            val existing = if (note.id != 0L) repository.getById(note.id) else repository.getByUuid(note.uuid)
            val resolved = resolveBeforeWrite(note, existing, repository.getDeletedAt(note.uuid))
            if (resolved !== note) return@mapNotNull resolved
            val localized = BackupHelper.localize(context, note, refs[note.uuid], existing)
                .copy(id = existing?.id ?: 0L)
            val saved = if (localized.id == 0L) {
                localized.copy(id = repository.insert(localized))
            } else {
                localized.also { repository.update(it) }
            }
            NoteReminderScheduler.schedule(context, saved)
            saved
        }
        for (id in result.locallyDeletedIds) {
            val current = repository.getById(id)
            // Edited since the merge read it, so it's newer than its deletion again.
            if (current != null && !isDeleted(current, repository.getDeletedAt(current.uuid))) continue
            repository.trashLocally(id)
            NoteReminderScheduler.cancel(context, id)
        }
        return applied
    }

    /** Downloads every photo a note refers to that isn't on this device: just received, left over
     *  from an interrupted sync, or synced by an app version that only sent the path. A failure
     *  doesn't fail the sync, since the notes themselves are already safe and the next one
     *  tries again. */
    private suspend fun fetchMissingPhotos(
        context: Context,
        repository: NoteRepository,
        notes: List<Note>,
        remoteStore: DriveRemoteStore
    ) = withContext(Dispatchers.IO) {
        for (note in notes) {
            if (note.imagePath.isBlank() || File(note.imagePath).exists()) continue
            val photoName = BackupRefs.photoName(note.imagePath)
            val dest = BackupRefs.photoFile(BackupHelper.imagesDir(context), note.uuid, photoName) ?: continue
            val available = try {
                dest.exists() || remoteStore.fetchPhoto(note.uuid, photoName, dest)
            } catch (e: IOException) {
                break
            }
            if (!available || dest.path == note.imagePath) continue
            // Re-read: the note may have been edited during the download. modifiedDate stays as it
            // is, since where the file sits on this device isn't an edit.
            val current = repository.getById(note.id) ?: continue
            if (current.imagePath == note.imagePath) repository.update(current.copy(imagePath = dest.path))
        }
    }

    suspend fun backup(context: Context, account: GoogleSignInAccount, notes: List<Note>, tombstones: Map<String, Long>) {
        withContext(Dispatchers.IO) {
            val service = driveService(context, account)
            val folderNames = AppDatabase.getInstance(context).folderDao().getAll().associate { it.id to it.name }
            val json = BackupHelper.toJsonWithTombstones(notes, tombstones, folderNames)
            val content = ByteArrayContent("application/json", json.toByteArray())
            val existingId = findBackupFile(service)
            if (existingId != null) {
                service.files().update(existingId, null, content).execute()
            } else {
                val metadata = com.google.api.services.drive.model.File().apply {
                    name = BACKUP_FILE_NAME
                    parents = listOf("appDataFolder")
                }
                service.files().create(metadata, content).execute()
            }
            // After the JSON, so photos (large, and what would hit a full Drive quota) never hold
            // up the notes themselves.
            uploadPhotos(service, notes)
        }
        prefs(context).edit()
            .putLong(KEY_LAST_SYNC_MILLIS, System.currentTimeMillis())
            .putInt(KEY_LAST_SYNC_NOTE_COUNT, notes.size)
            .apply()
    }

    /** Uploads the photos Drive doesn't have yet and deletes the ones no note uses any more. If
     *  that ever removes one another device had only just uploaded, its next sync puts it back. */
    private suspend fun uploadPhotos(service: Drive, notes: List<Note>) {
        val onDrive = listPhotos(service)
        val inUse = notes.filter { it.imagePath.isNotBlank() }
            .associate { photoDriveName(it.uuid, BackupRefs.photoName(it.imagePath)) to File(it.imagePath) }
        for ((driveName, file) in inUse) {
            if (driveName in onDrive || !file.isFile) continue
            currentCoroutineContext().ensureActive()
            val metadata = com.google.api.services.drive.model.File().apply {
                name = driveName
                parents = listOf("appDataFolder")
            }
            service.files().create(metadata, FileContent("image/jpeg", file)).execute()
        }
        for ((driveName, id) in onDrive) {
            if (driveName !in inUse) service.files().delete(id).execute()
        }
    }

    private fun photoDriveName(uuid: String, photoName: String) = "$PHOTO_PREFIX$uuid-$photoName"

    /** Drive file name -> file id of every uploaded photo. */
    private fun listPhotos(service: Drive): Map<String, String> {
        val photos = mutableMapOf<String, String>()
        var pageToken: String? = null
        do {
            val page = service.files().list()
                .setSpaces("appDataFolder")
                .setQ("name contains '$PHOTO_PREFIX'")
                .setFields("nextPageToken, files(id, name)")
                .setPageSize(1000)
                .setPageToken(pageToken)
                .execute()
            page.files?.forEach { photos[it.name] = it.id }
            pageToken = page.nextPageToken
        } while (pageToken != null)
        return photos
    }

    /** Null means no backup file exists yet in Drive; distinct from a parse failure, which
     *  throws so the caller can tell "nothing to restore" from "something went wrong". */
    suspend fun restore(context: Context, account: GoogleSignInAccount): BackupHelper.BackupData? {
        return withContext(Dispatchers.IO) {
            val service = driveService(context, account)
            val fileId = findBackupFile(service) ?: return@withContext null
            val text = service.files().get(fileId).executeMediaAsInputStream().use { it.readBytes().decodeToString() }
            BackupHelper.fromJsonWithTombstones(text) ?: throw IllegalStateException("Drive backup file is not valid JSON")
        }
    }

    /** The backup file's id, or null if it doesn't exist yet. */
    private fun findBackupFile(service: Drive): String? {
        val result = service.files().list()
            .setSpaces("appDataFolder")
            .setQ("name = '$BACKUP_FILE_NAME'")
            .setFields("files(id)")
            .execute()
        return result.files?.firstOrNull()?.id
    }

    private fun driveService(context: Context, account: GoogleSignInAccount): Drive {
        val credential = GoogleAccountCredential.usingOAuth2(context, listOf(DriveScopes.DRIVE_APPDATA))
        credential.selectedAccount = account.account
        return Drive.Builder(NetHttpTransport(), GsonFactory.getDefaultInstance(), credential)
            .setApplicationName(APP_NAME)
            .build()
    }
}
