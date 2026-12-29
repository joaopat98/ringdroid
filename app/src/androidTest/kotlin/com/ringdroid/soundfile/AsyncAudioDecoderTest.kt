package com.ringdroid.soundfile

import android.media.MediaCodec
import android.media.MediaExtractor
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ringdroid.util.LoadTimings
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.ArrayDeque

@RunWith(AndroidJUnit4::class)
class AsyncAudioDecoderTest {
    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    private val wav = File(dir, "async_input.wav")
    private val aac = File(dir, "async_input.m4a")
    private val raw = File(dir, "batch_input.aac")
    private val sounds = mutableListOf<SoundFile>()

    @Before
    fun setUp() {
        TestAudio.copyAsset(raw, "test_batch.aac")
        TestAudio.writeWav(wav, 2, TestAudio.ramp(TestAudio.SAMPLE_RATE * 3 * 2))
        val source = TestAudio.load(wav)
        try {
            SoundFileWriter(source, 1.0f).writeM4A(aac, 0, 128)
        } finally {
            source.release()
        }
    }

    @After
    fun tearDown() {
        sounds.forEach { it.release() }
        wav.delete()
        aac.delete()
        raw.delete()
    }

    @Test(timeout = 60_000)
    fun callbacksPreserveEveryDecodedSampleAndWaveformFrame() {
        val polling = decode(asynchronous = false)
        for (batching in listOf(false, true)) {
            val callbacks = decode(asynchronous = true, batching = batching)
            assertEquals(polling.sampleRate, callbacks.sampleRate)
            assertEquals(polling.channels, callbacks.channels)
            assertEquals(polling.numSamples, callbacks.numSamples)
            assertArrayEquals(samples(polling), samples(callbacks))
            assertArrayEquals(polling.frameGains, callbacks.frameGains)
        }
        assertNoCallbackThread()
    }

    @Test(timeout = 60_000)
    fun cancellationReleasesCallbackThreadAndTemporaryAudio() {
        val before = pcmFiles()
        var reports = 0
        assertNull(
            SoundFile.create(dir, aac.path) {
                reports++
                reports >= 40
            },
        )
        assertEquals(before, pcmFiles())
        assertNoCallbackThread()
    }

    @Test(timeout = 60_000)
    fun callbackFailureReachesCallerAndReleasesResources() {
        val before = pcmFiles()
        val failure = IOException("Progress listener failed")
        val caught =
            assertThrows(IOException::class.java) {
                SoundFile.create(dir, aac.path) { throw failure }
            }
        assertSame(failure, caught)
        assertEquals(before, pcmFiles())
        assertNoCallbackThread()
    }

    @Test(timeout = 60_000)
    fun rawAacBatchesPreserveAllSamplesIncludingTheFinalPartialBatch() {
        val polling = decode(asynchronous = false, file = raw)
        val callbacks = decode(asynchronous = true, file = raw)
        assertEquals(polling.numSamples, callbacks.numSamples)
        assertArrayEquals(samples(polling), samples(callbacks))
        assertArrayEquals(polling.frameGains, callbacks.frameGains)
        assertNoCallbackThread()
    }

    @Test(timeout = 60_000)
    fun batchedModeActuallyCombinesInputPacketsAndOutputBuffers() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        val timings = LoadTimings()
        decode(asynchronous = true, timings = timings)
        assertTrue(timings.maxInputPackets > 1)
        assertTrue(timings.inputSubmissions < timings.inputPackets / 2)
        if (timings.groupedOutputRequested) {
            assertTrue(timings.groupedOutputBuffers > 0)
            assertTrue(timings.outputBuffers < timings.inputPackets / 2)
        }
    }

    @Test(timeout = 60_000)
    fun batchesRespectBufferCapacityAndPreservePacketBytesAndTimestamps() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        val source = MediaExtractor()
        val reference = MediaExtractor()
        try {
            source.setDataSource(raw.path)
            source.selectTrack(0)
            reference.setDataSource(raw.path)
            reference.selectTrack(0)
            val batch = AacInputBatch(source)
            val buffer = ByteBuffer.allocateDirect(4096)
            var ended = false
            var capacityLimited = false
            while (!ended) {
                val result = batch.fill(buffer, null) { false }
                comparePackets(buffer, batch.infos, reference)
                capacityLimited = capacityLimited ||
                    (result.packets in 1 until AacInputBatch.MAX_PACKETS && !result.ended)
                ended = result.ended
            }
            assertTrue(capacityLimited)
            assertEquals(-1L, reference.sampleSize)
        } finally {
            source.release()
            reference.release()
        }
    }

    private fun comparePackets(
        buffer: ByteBuffer,
        infos: ArrayDeque<MediaCodec.BufferInfo>,
        reference: MediaExtractor,
    ) {
        val expectedBuffer = ByteBuffer.allocateDirect(4096)
        for (info in infos) {
            if (info.size > 0) {
                expectedBuffer.clear()
                assertEquals(info.size, reference.readSampleData(expectedBuffer, 0))
                assertEquals(info.presentationTimeUs, reference.sampleTime)
                val expected = ByteArray(info.size)
                expectedBuffer.position(0)
                expectedBuffer.get(expected)
                val actual = ByteArray(info.size)
                buffer.position(info.offset)
                buffer.get(actual)
                assertArrayEquals(expected, actual)
                reference.advance()
            }
        }
    }

    private fun decode(
        asynchronous: Boolean,
        batching: Boolean = true,
        timings: LoadTimings? = null,
        file: File = aac,
    ): SoundFile {
        val mode = when {
            !asynchronous -> DecodeMode.POLLING
            batching -> DecodeMode.BATCHED
            else -> DecodeMode.CALLBACKS
        }
        return SoundFile.createTimed(dir, file.path, null, timings, mode)!!
            .also { sounds.add(it) }
    }

    private fun samples(sound: SoundFile): ShortArray =
        ShortArray(sound.samples!!.remaining()).also { sound.samples!!.get(it) }

    private fun pcmFiles(): Set<String> =
        dir.list { _, name -> name.startsWith("ringdroid_pcm_") }.orEmpty().toSet()

    private fun assertNoCallbackThread() {
        assertFalse(
            Thread.getAllStackTraces().keys.any {
                it.name == AsyncDecodeSession.THREAD_NAME && it.isAlive
            },
        )
    }
}
