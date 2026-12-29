package com.ringdroid.soundfile

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.ringdroid.util.LoadTimings
import com.ringdroid.util.LoadTimings.Stage
import com.ringdroid.util.measure
import java.io.IOException
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch

/** Serializes extractor, codec and PCM access on one callback thread, without buffer polling. */
internal class AsyncDecodeSession(private val codec: MediaCodec, decoder: AudioDecoder) {
    private val thread = HandlerThread(THREAD_NAME)
    private lateinit var handler: Handler
    private val completed = CountDownLatch(1)

    // Only the callback thread mutates these; await() publishes the result to the loading thread.
    private var finished = false
    private var success = false
    private var failure: Exception? = null
    private var lastActivity = SystemClock.uptimeMillis()

    private val callback =
        object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = handle {
                if (!decoder.doneReading && !decoder.feedInput(index)) {
                    throw IOException("Decoder returned an unavailable input buffer")
                }
                if (decoder.canceled) complete(false)
            }

            override fun onOutputBufferAvailable(
                codec: MediaCodec,
                index: Int,
                info: MediaCodec.BufferInfo,
            ) = handle {
                if (decoder.readOutput(index, info)) complete(true)
            }

            override fun onOutputBuffersAvailable(
                codec: MediaCodec,
                index: Int,
                infos: ArrayDeque<MediaCodec.BufferInfo>,
            ) = handle {
                if (decoder.readOutput(index, infos)) complete(true)
            }

            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = handle {
                decoder.outputFormat = format
            }

            override fun onError(codec: MediaCodec, error: MediaCodec.CodecException) = handle {
                complete(false, error)
            }
        }

    private val watchdog =
        object : Runnable {
            override fun run() = handle(isCallback = false) {
                when {
                    decoder.checkCanceled() -> complete(false)

                    SystemClock.uptimeMillis() - lastActivity > STALL_TIMEOUT_MS ->
                        complete(false, IOException("Audio decoder stopped returning buffers"))

                    else -> handler.postDelayed(this, CHECK_INTERVAL_MS)
                }
            }
        }

    /** Must be called before the codec is configured. Blocks without polling codec buffers. */
    fun run(format: MediaFormat, timings: LoadTimings?): Boolean {
        thread.start()
        handler = Handler(thread.looper)
        try {
            codec.setCallback(callback, handler)
            handler.post {
                handle {
                    timings.measure(Stage.SETUP) {
                        codec.configure(format, null, null, 0)
                        codec.start()
                    }
                    handler.post(watchdog)
                }
            }
            completed.await()
            failure?.let { throw it }
            return success
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Audio decoding interrupted", e)
        } finally {
            closeThread()
        }
    }

    // Callback failures must reach the waiting loader, rather than escape on the handler thread.
    @Suppress("TooGenericExceptionCaught")
    private inline fun handle(isCallback: Boolean = true, block: () -> Unit) {
        if (!finished) {
            try {
                block()
                if (isCallback) lastActivity = SystemClock.uptimeMillis()
            } catch (e: IOException) {
                complete(false, e)
            } catch (e: RuntimeException) {
                complete(false, e)
            }
        }
    }

    private fun complete(result: Boolean, error: Exception? = null) {
        finished = true
        success = result
        failure = error
        completed.countDown()
    }

    private fun closeThread() {
        handler.removeCallbacksAndMessages(null)
        // Drop queued callbacks; codec.stop() reclaims their buffers after this thread has exited.
        thread.quit()
        var interrupted = false
        while (thread.isAlive) {
            try {
                thread.join()
            } catch (ignored: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    companion object {
        const val THREAD_NAME = "RingdroidAACDecode"
        private const val CHECK_INTERVAL_MS = 200L
        private const val STALL_TIMEOUT_MS = 30_000L
    }
}
