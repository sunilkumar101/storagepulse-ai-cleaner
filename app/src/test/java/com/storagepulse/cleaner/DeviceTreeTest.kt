package com.storagepulse.cleaner

import com.storagepulse.cleaner.data.storage.DeviceTree
import com.storagepulse.cleaner.data.storage.StorageTree
import com.storagepulse.cleaner.data.storage.model.AppFootprint
import com.storagepulse.cleaner.data.storage.model.AppFootprints
import com.storagepulse.cleaner.data.storage.model.DeviceParts
import com.storagepulse.cleaner.data.storage.model.NodeKind
import com.storagepulse.cleaner.data.storage.model.StorageNode
import com.storagepulse.cleaner.data.storage.model.VolumeStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The map must account for every used byte, once. */
class DeviceTreeTest {
    private val base = "/storage/emulated/0"
    private val labels = DeviceTree.Labels(
        "Phone", "Files", "SD card", "Apps", "Other apps", "App", "Data", "Cache", "System", "Apps & system", "Trash",
    )

    private fun dir(path: String, size: Long, vararg children: StorageNode) = StorageNode(
        path.substringAfterLast('/'), path, true, size, 1, null, 0L, children.toList(),
    )

    private val internal = dir(
        base, 300,
        dir("$base/Android", 100, dir("$base/Android/media", 100, dir("$base/Android/media/com.chat", 100))),
        dir("$base/DCIM", 200, StorageNode("a.mp4", "$base/DCIM/a.mp4", false, 200, 1, null, 0L)),
    )
    private val card = dir("/storage/AAAA-BBBB", 50)
    private val volume = VolumeStats(totalBytes = 1_000, freeBytes = 100)

    private fun parts(apps: AppFootprints?) = DeviceParts(internal, listOf(card), apps, 30, 5, 2)

    @Test
    fun internalBlocksAddUpToUsedSpace() {
        val apps = AppFootprints(listOf(AppFootprint("com.chat", "Chat", 40, 20, 10)), 15)
        val root = DeviceTree.compose(volume, parts(apps), labels)
        // Used (900) + SD card files (50) + trash on the SD card (5).
        assertEquals(955, root.sizeBytes)
        assertEquals(900L - 300 - 85 - 30, StorageTree.find(root, DeviceTree.SYSTEM)!!.sizeBytes)
        assertEquals(70, StorageTree.find(root, "${DeviceTree.APPS}/com.chat")!!.sizeBytes)
    }

    @Test
    fun withoutUsageAccess_oneLockedBlockHoldsTheRest() {
        val rest = StorageTree.find(DeviceTree.compose(volume, parts(null), labels), DeviceTree.SYSTEM)!!
        assertEquals(NodeKind.APPS_LOCKED, rest.kind)
        assertEquals(570, rest.sizeBytes)
    }

    @Test
    fun visibleAppFoldersAreNotCountedTwice() {
        val all = AppFootprints(listOf(AppFootprint("com.chat", "Chat", 40, 120, 10)), 15)
        val chat = DeviceTree.withoutVisibleFolders(all, internal).apps.single()
        assertEquals(20, chat.dataBytes)
        assertEquals(70, chat.totalBytes)
    }

    @Test
    fun appTotalTooLarge_neverExceedsUsedSpace() {
        val apps = AppFootprints(listOf(AppFootprint("com.chat", "Chat", 40, 20, 10)), 5_000)
        val root = DeviceTree.compose(volume, parts(apps), labels)
        assertEquals(955, root.sizeBytes)
        assertEquals(70, StorageTree.find(root, "${DeviceTree.APPS}/com.chat")!!.sizeBytes)
    }

    @Test
    fun clearableCacheIsStillOnTheMap() {
        // Android reports 100 free, but 60 of that is cache it has not cleared yet.
        val v = VolumeStats(totalBytes = 1_000, freeBytes = 100, emptyBytes = 40)
        assertEquals(960, v.occupiedBytes)
        assertEquals(60, v.clearableBytes)
        assertEquals(960L + 50 + 5, DeviceTree.compose(v, parts(null), labels).sizeBytes)
    }

    @Test
    fun filesBySize_listsFilesOfEveryVolume() {
        val sd = dir("/storage/AAAA-BBBB", 50, StorageNode("b.zip", "/storage/AAAA-BBBB/b.zip", false, 50, 1, null, 0L))
        assertEquals(listOf("a.mp4", "b.zip"), StorageTree.filesBySize(listOf(sd, internal)).map { it.name })
    }

    @Test
    fun parentOfAVolumeIsTheDevice() {
        val root = DeviceTree.compose(volume, parts(null), labels)
        assertEquals(DeviceTree.ROOT, StorageTree.parentPath(root, base))
        assertEquals("$base/DCIM", StorageTree.parentPath(root, "$base/DCIM/a.mp4"))
        assertNull(StorageTree.parentPath(root, DeviceTree.ROOT))
        assertTrue(StorageTree.chain(root, "/nowhere").isEmpty())
    }
}
