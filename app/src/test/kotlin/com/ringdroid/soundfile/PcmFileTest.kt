package com.ringdroid.soundfile

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PcmFileTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun mappedBytesMatchAppendedBytes() {
        val pcm = PcmFile.create(folder.root)
        pcm.append(byteArrayOf(1, 2, 3, 4, 5), 3)
        pcm.append(byteArrayOf(6, 7), 2)

        val mapped = pcm.mapWritten()
        assertEquals(5, mapped.limit())
        assertEquals(listOf<Byte>(1, 2, 3, 6, 7), List(mapped.limit()) { mapped.get(it) })

        pcm.delete()
    }

    @Test
    fun emptyFileMapsToEmptyBuffer() {
        val pcm = PcmFile.create(folder.root)

        assertEquals(0, pcm.mapWritten().limit())

        pcm.delete()
    }

    @Test
    fun writesAcrossBufferBoundariesKeepEveryByte() {
        val pcm = PcmFile.create(folder.root)
        try {
            val expected = ByteArray(700_013) { (it * 31).toByte() }
            pcm.append(expected.copyOfRange(0, 123), 123)
            val rest = expected.copyOfRange(123, expected.size)
            pcm.append(rest, rest.size)

            val mapped = pcm.mapWritten()
            val actual = ByteArray(mapped.remaining())
            mapped.get(actual)
            assertArrayEquals(expected, actual)
        } finally {
            pcm.delete()
        }
    }

    @Test
    fun mappingFlushesPartialBufferAndAllowsFurtherAppends() {
        val pcm = PcmFile.create(folder.root)
        try {
            pcm.append(byteArrayOf(1, 2, 99), 2)
            assertEquals(2, pcm.mapWritten().remaining())
            pcm.append(byteArrayOf(3, 4), 2)

            val mapped = pcm.mapWritten()
            val actual = ByteArray(mapped.remaining())
            mapped.get(actual)
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), actual)
        } finally {
            pcm.delete()
        }
    }
}
