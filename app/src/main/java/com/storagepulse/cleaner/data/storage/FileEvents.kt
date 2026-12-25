package com.storagepulse.cleaner.data.storage

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Files that left their folder: path to size. [toTrash] = they now sit in Safe Trash. */
data class FilesRemoved(val files: Map<String, Long>, val toTrash: Boolean)

/**
 * One place where every feature reports files it moved away, so the storage map and the photo
 * groups can never offer a file (or count on a kept copy) that is already gone.
 */
object FileEvents {
    private val _removed = MutableSharedFlow<FilesRemoved>(extraBufferCapacity = 256)
    val removed: SharedFlow<FilesRemoved> = _removed.asSharedFlow()

    suspend fun reportRemoved(files: Map<String, Long>, toTrash: Boolean) {
        if (files.isNotEmpty()) _removed.emit(FilesRemoved(files, toTrash))
    }
}
