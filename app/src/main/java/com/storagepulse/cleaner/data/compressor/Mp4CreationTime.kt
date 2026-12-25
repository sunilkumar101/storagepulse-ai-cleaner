package com.storagepulse.cleaner.data.compressor

import java.io.File
import java.io.RandomAccessFile

/**
 * Sets the recording date inside an MP4. Android's muxer always writes "now", so without this a
 * compressed holiday video from last year would show up as recorded today in every gallery.
 */
object Mp4CreationTime {
    /** MP4 counts seconds from 1904-01-01. */
    private const val EPOCH_1904 = 2_082_844_800L
    private val CONTAINERS = setOf("moov", "trak", "mdia")
    private val HEADERS = setOf("mvhd", "tkhd", "mdhd")

    fun set(file: File, timeMs: Long): Boolean {
        val seconds = timeMs / 1000 + EPOCH_1904
        if (timeMs <= 0 || seconds > 0xFFFFFFFFL) return false
        return runCatching { RandomAccessFile(file, "rw").use { patch(it, 0, it.length(), seconds) > 0 } }.getOrDefault(false)
    }

    /** Walks the boxes in [start], [end) and returns how many headers were changed. */
    private fun patch(f: RandomAccessFile, start: Long, end: Long, seconds: Long): Int {
        var pos = start
        var changed = 0
        while (pos + 8 <= end) {
            f.seek(pos)
            val size32 = f.readInt().toLong() and 0xFFFFFFFFL
            val type = String(ByteArray(4).also(f::readFully), Charsets.ISO_8859_1)
            var header = 8L
            val size = when (size32) {
                0L -> end - pos // up to the end of the file
                1L -> f.readLong().also { header = 16 }
                else -> size32
            }
            if (size < header || size > end - pos) return changed
            if (type in CONTAINERS) {
                changed += patch(f, pos + header, pos + size, seconds)
            } else if (type in HEADERS && size >= header + 20) {
                f.seek(pos + header)
                val version = f.readByte().toInt()
                f.seek(pos + header + 4) // version and flags
                // Creation and modification time, 32-bit in version 0 and 64-bit in version 1.
                repeat(2) { if (version == 1) f.writeLong(seconds) else f.writeInt(seconds.toInt()) }
                changed++
            }
            pos += size
        }
        return changed
    }
}
