package com.storagepulse.cleaner.data.storage.model

/** The 5 dashboard partitions. Colors are the DESIGN.md category tokens. */
enum class StorageCategory(val colorArgb: Long) {
    VIDEOS(0xFFF43F5E),
    PHOTOS(0xFF8B5CF6),
    SOCIAL(0xFF10B981),
    APPS(0xFF06B6D4),
    SYSTEM(0xFFF59E0B), // system + cache + everything not in another bucket (audio, documents…)
}

/** Whole-volume numbers straight from StorageStatsManager (instant, no scan needed). */
data class VolumeStats(
    val totalBytes: Long,
    val freeBytes: Long,
    /**
     * Really empty space right now. Android's own "free" ([freeBytes]) also counts app cache it can
     * clear by itself, so it is larger.
     */
    val emptyBytes: Long = freeBytes,
) {
    /** Used including clearable cache: what the storage map has to add up to. */
    val occupiedBytes: Long get() = (totalBytes - emptyBytes).coerceAtLeast(0)
    val clearableBytes: Long get() = (freeBytes - emptyBytes).coerceAtLeast(0)
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0)
    val usedFraction: Float get() = if (totalBytes > 0) usedBytes.toFloat() / totalBytes else 0f
}

/** What a block on the map stands for. Only [FILES], [INTERNAL] and [SD_CARD] have a real path. */
enum class NodeKind {
    FILES, INTERNAL, SD_CARD,
    DEVICE, APPS, APP, APP_PART, TRASH, SYSTEM,
    /** Apps and system together: app sizes are unknown until Usage Access is allowed. */
    APPS_LOCKED;

    val hasRealPath: Boolean get() = this == FILES || this == INTERNAL || this == SD_CARD
}

/**
 * One folder (or large file) in the in-memory disk tree.
 * Folders are always kept; files only when >= [StorageNode.FILE_NODE_MIN_BYTES] to keep memory small.
 * [sizeBytes] and [fileCount] are always exact totals of everything below the folder.
 */
data class StorageNode(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val fileCount: Int,
    val category: StorageCategory?,
    val lastModified: Long,
    val children: List<StorageNode> = emptyList(),
    val kind: NodeKind = NodeKind.FILES,
    val packageName: String? = null,
) {
    companion object {
        const val FILE_NODE_MIN_BYTES = 1_000_000L
    }
}

/** One installed app. [dataBytes] does not include [cacheBytes]. */
data class AppFootprint(
    val packageName: String,
    val label: String,
    val codeBytes: Long,
    val dataBytes: Long,
    val cacheBytes: Long,
) {
    val totalBytes: Long get() = codeBytes + dataBytes + cacheBytes
}

/** [otherBytes] = services and apps without a launcher icon, which cannot be named. */
data class AppFootprints(val apps: List<AppFootprint>, val otherBytes: Long) {
    val totalBytes: Long get() = apps.sumOf { it.totalBytes } + otherBytes
}

/** Everything the device map is built from. [apps] is null without Usage Access. */
data class DeviceParts(
    val internal: StorageNode,
    val sdCards: List<StorageNode>,
    val apps: AppFootprints?,
    val internalTrashBytes: Long,
    val cardTrashBytes: Long,
    val trashFiles: Int,
)

data class FileRef(
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val lastModified: Long,
)

data class BurstGroup(
    val folder: String,
    val files: List<FileRef>,
) {
    val totalBytes: Long get() = files.sumOf { it.sizeBytes }
}

enum class ClutterKind { DUPLICATE, WHATSAPP_SENT, APK_INSTALLER, THUMBNAIL }

/** A file that is safe to move to Safe Trash. Duplicates carry the copy that is kept. */
data class ClutterFile(
    val path: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val kind: ClutterKind,
    val keeperPath: String? = null,
)

/** Same bytes in several places. [paths] first = the copy we keep. */
data class DuplicateGroup(
    val sizeBytes: Long,
    val paths: List<String>,
) {
    val keeper: String get() = paths.first()
    val extraCopies: List<String> get() = paths.drop(1)
    val wastedBytes: Long get() = sizeBytes * (paths.size - 1)
}

/** What the "Safe to Clean" card adds up. Every item ends in Safe Trash, never hard-deleted. */
data class CleanupBreakdown(
    val duplicateBytes: Long = 0,
    val duplicateFiles: Int = 0,
    val whatsAppSentBytes: Long = 0,
    val whatsAppSentFiles: Int = 0,
    val apkInstallerBytes: Long = 0,
    val apkInstallerFiles: Int = 0,
    val thumbnailBytes: Long = 0,
    val thumbnailFiles: Int = 0,
) {
    val totalBytes: Long get() = duplicateBytes + whatsAppSentBytes + apkInstallerBytes + thumbnailBytes
    val totalFiles: Int get() = duplicateFiles + whatsAppSentFiles + apkInstallerFiles + thumbnailFiles

    companion object {
        fun from(clutter: List<ClutterFile>): CleanupBreakdown {
            fun of(kind: ClutterKind) = clutter.filter { it.kind == kind }
            val dup = of(ClutterKind.DUPLICATE)
            val sent = of(ClutterKind.WHATSAPP_SENT)
            val apk = of(ClutterKind.APK_INSTALLER)
            val thumb = of(ClutterKind.THUMBNAIL)
            return CleanupBreakdown(
                duplicateBytes = dup.sumOf { it.sizeBytes }, duplicateFiles = dup.size,
                whatsAppSentBytes = sent.sumOf { it.sizeBytes }, whatsAppSentFiles = sent.size,
                apkInstallerBytes = apk.sumOf { it.sizeBytes }, apkInstallerFiles = apk.size,
                thumbnailBytes = thumb.sumOf { it.sizeBytes }, thumbnailFiles = thumb.size,
            )
        }
    }
}

data class Heavyweights(
    val largestVideo: FileRef? = null,
    val largestBurst: BurstGroup? = null,
)

enum class ScanMode { FULL_DISK, MEDIA_ONLY }

data class StorageSnapshot(
    val volume: VolumeStats,
    val categoryBytes: Map<StorageCategory, Long>,
    /** The whole device (see DeviceTree); null in Scoped Mode. */
    val root: StorageNode?,
    val parts: DeviceParts?,
    val cleanup: CleanupBreakdown,
    /** Every clutter file found (feeds Safe to Clean, Treemap purge, AI Clean). */
    val clutter: List<ClutterFile>,
    /** Duplicate groups, most wasted bytes first. */
    val duplicateGroups: List<DuplicateGroup>,
    val heavyweights: Heavyweights,
    /** Videos over 100 MB (Swipe Deck candidates). */
    val largeVideoCount: Int,
    val videoCount: Int,
    val scannedFiles: Int,
    val mode: ScanMode,
    val durationMs: Long,
    val scannedAt: Long,
)

sealed interface ScanState {
    data object Idle : ScanState
    data class Scanning(val filesSeen: Int, val bytesSeen: Long) : ScanState
    data class Done(val snapshot: StorageSnapshot) : ScanState
    data class Failed(val message: String) : ScanState
}
