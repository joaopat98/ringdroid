package com.ringdroid.soundfile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class AsyncAudioDecoderTest {
    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    private val wav = File(dir, "async_input.wav")
    private val aac = File(dir, "async_input.m4a")
    private val sounds = mutableListOf<SoundFile>()

    @Before
    fun setUp() {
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
    }

    @Test(timeout = 60_000)
    fun callbacksPreserveEveryDecodedSampleAndWaveformFrame() {
        val polling = decode(asynchronous = false)
        val callbacks = decode(asynchronous = true)
        assertEquals(polling.sampleRate, callbacks.sampleRate)
        assertEquals(polling.channels, callbacks.channels)
        assertEquals(polling.numSamples, callbacks.numSamples)
        assertArrayEquals(samples(polling), samples(callbacks))
        assertArrayEquals(polling.frameGains, callbacks.frameGains)
        assertNoCallbackThread()
    }

    @Test(timeout = 60_000)
    fun cancellationReleasesCallbackThreadAndTemporaryAudio() {
        val before = pcmFiles()
        var reports = 0
        assertNull(
            SoundFile.create(dir, aac.path) {
                reports++
                reports >= 8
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

    private fun decode(asynchronous: Boolean): SoundFile =
        SoundFile.createTimed(dir, aac.path, null, null, asynchronous)!!
            .also { sounds.add(it) }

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
