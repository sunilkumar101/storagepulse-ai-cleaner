package com.storagepulse.cleaner.data.storage

import com.storagepulse.cleaner.data.storage.model.AppFootprints
import com.storagepulse.cleaner.data.storage.model.DeviceParts
import com.storagepulse.cleaner.data.storage.model.NodeKind
import com.storagepulse.cleaner.data.storage.model.StorageNode
import com.storagepulse.cleaner.data.storage.model.VolumeStats

/**
 * Puts everything that uses space under one root: the user's files, SD cards, installed apps,
 * Safe Trash and the Android system. Android does not let any app open the last part (or other
 * apps' private data), so those blocks carry a measured size but no files.
 *
 * Blocks without a real folder use "device:/…" paths, which can never clash with a file path.
 */
object DeviceTree {
    const val ROOT = "device:"
    const val APPS = "$ROOT/apps"
    const val SYSTEM = "$ROOT/system"
    const val TRASH = "$ROOT/trash"

    data class Labels(
        val device: String,
        val internal: String,
        val sdCard: String,
        val apps: String,
        val otherApps: String,
        val appCode: String,
        val appData: String,
        val appCache: String,
        val system: String,
        val appsAndSystem: String,
        val trash: String,
    )

    fun compose(volume: VolumeStats, parts: DeviceParts, labels: Labels): StorageNode {
        val internal = parts.internal.copy(name = labels.internal, kind = NodeKind.INTERNAL)
        val cards = parts.sdCards.mapIndexed { i, card ->
            val name = if (parts.sdCards.size > 1) "${labels.sdCard} ${i + 1}" else labels.sdCard
            card.copy(name = name, kind = NodeKind.SD_CARD)
        }
        // Rounding and hard links can make Android's app total too large: never exceed what is used.
        val room = (volume.occupiedBytes - internal.sizeBytes - parts.internalTrashBytes).coerceAtLeast(0)
        val apps = parts.apps?.let { all ->
            val excess = (all.totalBytes - room).coerceIn(0, all.otherBytes)
            appsNode(all.copy(otherBytes = all.otherBytes - excess), labels)
        }
        val trashBytes = parts.internalTrashBytes + parts.cardTrashBytes
        // What is used on the internal volume but is neither a visible file, an app nor our trash.
        val rest = (room - (apps?.sizeBytes ?: 0L)).coerceAtLeast(0)

        val children = buildList {
            add(internal)
            addAll(cards)
            apps?.let(::add)
            if (trashBytes > 0) {
                add(virtual(labels.trash, TRASH, NodeKind.TRASH, trashBytes, parts.trashFiles))
            }
            if (rest > 0) {
                add(
                    if (apps != null) virtual(labels.system, SYSTEM, NodeKind.SYSTEM, rest)
                    else virtual(labels.appsAndSystem, SYSTEM, NodeKind.APPS_LOCKED, rest),
                )
            }
        }.sortedByDescending { it.sizeBytes }

        return StorageNode(
            name = labels.device,
            path = ROOT,
            isDirectory = true,
            sizeBytes = children.sumOf { it.sizeBytes },
            fileCount = internal.fileCount + cards.sumOf { it.fileCount },
            category = null,
            lastModified = maxOf(internal.lastModified, cards.maxOfOrNull { it.lastModified } ?: 0L),
            children = children,
            kind = NodeKind.DEVICE,
        )
    }

    /**
     * Android counts an app's folders in Android/data, /media and /obb as part of the app. The
     * ones the scan could read are already drawn under the user's files, so they are taken off
     * here: no byte is shown twice.
     */
    fun withoutVisibleFolders(all: AppFootprints, internal: StorageNode): AppFootprints {
        fun sizes(folder: String): Map<String, Long> =
            StorageTree.find(internal, "${internal.path}/Android/$folder")?.children.orEmpty()
                .filter { it.isDirectory }
                .associate { it.name to it.sizeBytes }

        val data = sizes("data")
        val media = sizes("media")
        val obb = sizes("obb")
        val apps = all.apps.map { app ->
            var visible = (data[app.packageName] ?: 0L) + (media[app.packageName] ?: 0L)
            val privateData = (app.dataBytes - visible).coerceAtLeast(0)
            visible = (visible - app.dataBytes).coerceAtLeast(0)
            app.copy(
                codeBytes = (app.codeBytes - (obb[app.packageName] ?: 0L)).coerceAtLeast(0),
                dataBytes = privateData,
                cacheBytes = (app.cacheBytes - visible).coerceAtLeast(0),
            )
        }
        val named = all.apps.mapTo(HashSet()) { it.packageName }
        val visibleOther = listOf(data, media, obb).sumOf { m -> m.filterKeys { it !in named }.values.sum() }
        return AppFootprints(apps, (all.otherBytes - visibleOther).coerceAtLeast(0))
    }

    private fun appsNode(all: AppFootprints, labels: Labels): StorageNode {
        val children = buildList {
            all.apps.filter { it.totalBytes > 0 }.forEach { app ->
                val path = "$APPS/${app.packageName}"
                val inside = listOf(
                    virtual(labels.appCode, "$path/code", NodeKind.APP_PART, app.codeBytes),
                    virtual(labels.appData, "$path/data", NodeKind.APP_PART, app.dataBytes),
                    virtual(labels.appCache, "$path/cache", NodeKind.APP_PART, app.cacheBytes),
                ).filter { it.sizeBytes > 0 }.sortedByDescending { it.sizeBytes }
                add(
                    virtual(app.label, path, NodeKind.APP, app.totalBytes)
                        .copy(isDirectory = true, children = inside, packageName = app.packageName),
                )
            }
            if (all.otherBytes > 0) add(virtual(labels.otherApps, "$APPS/other", NodeKind.APP_PART, all.otherBytes))
        }.sortedByDescending { it.sizeBytes }
        return virtual(labels.apps, APPS, NodeKind.APPS, children.sumOf { it.sizeBytes }, all.apps.size)
            .copy(isDirectory = true, children = children)
    }

    private fun virtual(name: String, path: String, kind: NodeKind, bytes: Long, count: Int = 0) = StorageNode(
        name = name, path = path, isDirectory = false, sizeBytes = bytes, fileCount = count,
        category = null, lastModified = 0L, kind = kind,
    )
}
