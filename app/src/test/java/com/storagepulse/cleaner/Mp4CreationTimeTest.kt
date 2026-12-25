package com.storagepulse.cleaner

import com.storagepulse.cleaner.data.compressor.Mp4CreationTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

class Mp4CreationTimeTest {
    private fun box(type: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).run { writeInt(8 + body.size); writeBytes(type); write(body) }
        return out.toByteArray()
    }

    private fun temp(bytes: ByteArray) = File.createTempFile("sptest", ".mp4").apply { writeBytes(bytes); deleteOnExit() }

    @Test
    fun setsTheDateAndNothingElse() {
        val media = ByteArray(64) { it.toByte() }
        val before = box("ftyp", ByteArray(8)) + box("mdat", media) +
            box("moov", box("mvhd", ByteArray(100)) + box("trak", box("tkhd", ByteArray(84)) + box("mdia", box("mdhd", ByteArray(24)))))
        val file = temp(before)
        assertTrue(Mp4CreationTime.set(file, 1_772_704_800_000L))
        val after = file.readBytes()
        assertEquals(before.size, after.size)
        assertArrayEquals(media, after.copyOfRange(24, 24 + 64))
        val mvhd = 16 + 72 + 8 + 8 + 4 // ftyp, mdat, moov header, mvhd header, version
        val stored = DataInputStream(after.inputStream(mvhd, 4)).readInt().toLong() and 0xFFFFFFFFL
        assertEquals(1_772_704_800L + 2_082_844_800L, stored)
    }

    @Test
    fun brokenFileIsLeftAlone() {
        val junk = ByteArray(40) { 7 }
        val file = temp(junk)
        assertFalse(Mp4CreationTime.set(file, 1_772_704_800_000L))
        assertArrayEquals(junk, file.readBytes())
    }
}
