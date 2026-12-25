package com.storagepulse.cleaner.data.trash

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import android.webkit.MimeTypeMap
import com.storagepulse.cleaner.data.settings.SettingsRepository
import com.storagepulse.cleaner.data.storage.FileClassifier
import com.storagepulse.cleaner.data.storage.FileEvents
import com.storagepulse.cleaner.data.storage.StorageAccess
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

sealed interface TrashMoveResult {
    data class Moved(val item: TrashItemEntity) : TrashMoveResult
    data class Failed(val path: String, val reason: String) : TrashMoveResult
}

sealed interface TrashRestoreResult {
    data class Restored(val path: String) : TrashRestoreResult
    data class Failed(val reason: String) : TrashRestoreResult
}

/** What "Empty Trash" really deleted. [failed] = still in the trash (e.g. the SD card is out). */
data class TrashEmptyResult(val count: Int, val bytes: Long, val failed: Int)

/**
 * 30-Day Safe Trash. Nothing the app "deletes" is deleted: files are moved into a hidden
 * quarantine folder on the same storage (instant rename, no copy) and stay restorable until
 * they expire. Only [purgeFromTrashPermanently] (explicit user confirmation) and
 * [purgeExpired] (after the retention period) remove bytes for good.
 *
 * The quarantine folder lives in shared storage, not in app-private storage, so uninstalling
 * the app never destroys files that are still in the trash.
 */
@Singleton
class SafeTrashRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: TrashDao,
    private val settings: SettingsRepository,
) {
    /** Moves, restores, purges and [adoptOrphans] never overlap. */
    private val mutex = Mutex()

    fun observeTrash(): Flow<List<TrashItemEntity>> = dao.observeAll()

    fun observeTotals(): Flow<TrashTotals> = dao.observeTotals()

    /**
     * Quarantine folder on the SAME volume as [source] (internal storage or SD card), so moving
     * is an instant rename instead of copying gigabytes across volumes. Falls back to internal
     * storage if the volume root is not writable.
     */
    private fun trashDirFor(source: File): File {
        val onVolume = File(volumeRootOf(source), TRASH_DIR_NAME)
        val dir = if (onVolume.isDirectory || onVolume.mkdirs()) onVolume else File(Environment.getExternalStorageDirectory(), TRASH_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        val noMedia = File(dir, ".nomedia")
        if (!noMedia.exists()) runCatching { noMedia.createNewFile() }
        return dir
    }

    private fun volumeRootOf(file: File): File {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            context.getSystemService(android.os.storage.StorageManager::class.java)
                ?.getStorageVolume(file)?.directory?.let { return it }
        }
        val p = file.absolutePath
        return when {
            p.startsWith("/storage/emulated/") -> Environment.getExternalStorageDirectory()
            p.startsWith("/storage/") -> File(p.split('/').take(3).joinToString("/")) // /storage/XXXX-XXXX
            else -> Environment.getExternalStorageDirectory()
        }
    }

    /**
     * Moves each file into quarantine. Needs All Files Access (Full mode). Once started it runs to
     * the end even if the user leaves the screen, so files and database always match.
     * [stillSafe] is asked right before each file moves, when no other move can run in between.
     */
    suspend fun moveToSafeTrash(files: List<File>, stillSafe: (File) -> Boolean = { true }): List<TrashMoveResult> =
        withContext(NonCancellable + Dispatchers.IO) { mutex.withLock { moveAll(files, stillSafe) } }

    private suspend fun moveAll(files: List<File>, stillSafe: (File) -> Boolean): List<TrashMoveResult> {
        if (!StorageAccess.hasAllFilesAccess(context)) {
            return files.map { TrashMoveResult.Failed(it.path, "All Files Access required") }
        }
        val retentionDays = settings.trashRetentionDays.first()
        val now = System.currentTimeMillis()
        return files.map { source ->
            if (isReadOnlyCard(source)) TrashMoveResult.Failed(source.path, "Android does not let apps change files on this SD card")
            else if (!stillSafe(source)) TrashMoveResult.Failed(source.path, "The copy to keep has changed")
            else moveOne(source, trashDirFor(source), now, retentionDays)
        }
            .also { results ->
                val moved = results.filterIsInstance<TrashMoveResult.Moved>()
                rescan(moved.map { it.item.originalPath })
                FileEvents.reportRemoved(moved.associate { it.item.originalPath to it.item.sizeBytes }, toTrash = true)
            }
    }

    private suspend fun moveOne(source: File, dir: File, now: Long, retentionDays: Int): TrashMoveResult {
        if (!source.isFile) return TrashMoveResult.Failed(source.path, "Not a file")
        if (source.canonicalPath.startsWith(dir.canonicalPath)) {
            return TrashMoveResult.Failed(source.path, "Already in Safe Trash")
        }
        val size = source.length()
        // File names are limited to 255 bytes: keep the end (extension) of very long ones.
        // Never start inside an emoji: half a character would not match the name on disk later.
        val keptName = source.name.takeLast(MAX_KEPT_NAME).let { if (it.first().isLowSurrogate()) it.drop(1) else it }
        val target = File(dir, "${UUID.randomUUID()}_$keptName")
        val entity = TrashItemEntity(
            originalPath = source.path,
            quarantinePath = target.path,
            fileName = source.name,
            sizeBytes = size,
            mimeType = mimeOf(source.name),
            deletedAt = now,
            expiresAt = now + TimeUnit.DAYS.toMillis(retentionDays.toLong()),
        )
        // Record first, move second: if the app is killed in between, no file is ever untracked.
        val id = try {
            dao.insert(entity)
        } catch (e: Exception) {
            return TrashMoveResult.Failed(source.path, "Database error: ${e.message}")
        }
        if (!moveFile(source, target)) {
            dao.delete(id)
            return TrashMoveResult.Failed(source.path, "Could not move file")
        }
        return TrashMoveResult.Moved(entity.copy(id = id))
    }

    /** Puts a file back where it was. If that name is taken, restores next to it with a suffix. */
    suspend fun restoreFromTrash(id: Long): TrashRestoreResult =
        withContext(NonCancellable + Dispatchers.IO) { mutex.withLock { restoreOne(id) } }

    private suspend fun restoreOne(id: Long): TrashRestoreResult {
        val item = dao.get(id) ?: return TrashRestoreResult.Failed("Not in trash")
        val quarantined = File(item.quarantinePath)
        if (!isReachable(quarantined)) return TrashRestoreResult.Failed("Storage not available")
        if (!quarantined.exists()) {
            dao.delete(id)
            return TrashRestoreResult.Failed("Quarantined file is missing")
        }
        val destination = freeDestination(File(item.originalPath))
        destination.parentFile?.mkdirs()
        if (!moveFile(quarantined, destination)) {
            return TrashRestoreResult.Failed("Could not move file back")
        }
        dao.delete(id)
        rescan(listOf(destination.path))
        return TrashRestoreResult.Restored(destination.path)
    }

    /**
     * Deletes the quarantined copy for good. Call ONLY after the user confirmed in a
     * destructive (#EF4444) dialog that states count and size.
     */
    suspend fun purgeFromTrashPermanently(id: Long): Boolean =
        withContext(NonCancellable + Dispatchers.IO) { mutex.withLock { purgeOne(id) } }

    private suspend fun purgeOne(id: Long): Boolean {
        val item = dao.get(id) ?: return false
        val file = File(item.quarantinePath)
        // SD card out or access revoked: the file still exists, so keep its record.
        if (!isReachable(file)) return false
        val gone = !file.exists() || file.delete()
        if (gone) {
            dao.delete(id)
            rescan(listOf(file.path)) // drop the stale MediaStore row too
        }
        return gone
    }

    /** "Restore All": returns how many files went back. */
    suspend fun restoreAll(): Int {
        var n = 0
        for (item in dao.all()) if (restoreFromTrash(item.id) is TrashRestoreResult.Restored) n++
        return n
    }

    /**
     * "Empty Trash": permanently deletes everything in Safe Trash. Call ONLY after the user
     * confirmed a destructive (#EF4444) dialog that states count and size.
     */
    suspend fun emptyTrashPermanently(): TrashEmptyResult {
        var n = 0
        var bytes = 0L
        var failed = 0
        for (item in dao.all()) {
            val existed = File(item.quarantinePath).exists()
            if (purgeFromTrashPermanently(item.id)) {
                n++
                if (existed) bytes += item.sizeBytes
            } else {
                failed++
            }
        }
        return TrashEmptyResult(n, bytes, failed)
    }

    /**
     * Files in a quarantine folder without a record (the app was reinstalled or its data was
     * cleared): list them again with a fresh retention period, so they can be restored or deleted.
     */
    suspend fun adoptOrphans(): Int = withContext(NonCancellable + Dispatchers.IO) {
        if (!StorageAccess.hasAllFilesAccess(context)) return@withContext 0
        mutex.withLock {
            val known = dao.all().mapTo(HashSet()) { it.quarantinePath }
            val restoreDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "StoragePulse Restored",
            )
            val now = System.currentTimeMillis()
            val expires = now + TimeUnit.DAYS.toMillis(settings.trashRetentionDays.first().toLong())
            val roots = context.getExternalFilesDirs(null).filterNotNull().map { File(it.path.substringBefore("/Android/")) }
            val orphans = roots.flatMap { File(it, TRASH_DIR_NAME).listFiles()?.toList().orEmpty() }
                .filter { it.isFile && it.path !in known && UUID_PREFIX.containsMatchIn(it.name) }
            orphans.forEach { f ->
                val name = f.name.substring(UUID_LENGTH + 1)
                dao.insert(
                    TrashItemEntity(
                        originalPath = File(restoreDir, name).path, quarantinePath = f.path, fileName = name,
                        sizeBytes = f.length(), mimeType = mimeOf(name), deletedAt = now, expiresAt = expires,
                    ),
                )
            }
            orphans.size
        }
    }

    /** Called daily by [TrashPurgeWorker]. Returns how many items were purged. */
    suspend fun purgeExpired(now: Long = System.currentTimeMillis()): Int {
        var purged = 0
        for (item in dao.expired(now)) {
            if (purgeFromTrashPermanently(item.id)) purged++
        }
        return purged
    }

    // ------------------------------------------------------------------ helpers

    /** False when a missing file may only be out of reach: SD card removed or access revoked. */
    private fun isReachable(file: File): Boolean {
        if (!StorageAccess.hasAllFilesAccess(context)) return false
        val root = volumeRootOf(file)
        return root.canRead() && Environment.getExternalStorageState(root) == Environment.MEDIA_MOUNTED
    }

    /** Android 8–10 give apps no write access to SD cards: fail at once instead of copying first. */
    private fun isReadOnlyCard(file: File): Boolean {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) return false
        val root = volumeRootOf(file)
        return root != Environment.getExternalStorageDirectory() && !root.canWrite()
    }

    /** Rename (instant on the same volume); falls back to copy → verify size → delete. */
    private fun moveFile(from: File, to: File): Boolean {
        if (from.renameTo(to)) return true
        val modified = from.lastModified()
        return try {
            from.inputStream().use { input -> to.outputStream().use { input.copyTo(it) } }
            if (to.length() != from.length()) {
                to.delete()
                false
            } else if (!from.delete()) {
                to.delete() // original still exists: undo the copy
                false
            } else {
                runCatching { to.setLastModified(modified) } // refuses dates before 1970
                true
            }
        } catch (e: Exception) {
            to.delete()
            false
        }
    }

    private fun freeDestination(original: File): File {
        if (!original.exists()) return original
        val base = original.nameWithoutExtension
        val ext = original.extension.let { if (it.isEmpty()) "" else ".$it" }
        var n = 1
        while (true) {
            val candidate = File(original.parentFile, "$base (restored${if (n > 1) " $n" else ""})$ext")
            if (!candidate.exists()) return candidate
            n++
        }
    }

    private fun mimeOf(name: String): String? =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(FileClassifier.extensionOf(name))

    /** Tell MediaStore so galleries stop/start showing the file. */
    private fun rescan(paths: List<String>) {
        if (paths.isNotEmpty()) MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null)
    }

    companion object {
        const val TRASH_DIR_NAME = ".StoragePulseTrash"
        private const val MAX_KEPT_NAME = 50
        private const val UUID_LENGTH = 36
        private val UUID_PREFIX = Regex("^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}_.")
    }
}
