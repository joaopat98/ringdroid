package com.ringdroid.soundfile

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import com.ringdroid.util.LoadTimings
import com.ringdroid.util.LoadTimings.Stage
import com.ringdroid.util.measure
import java.nio.ByteBuffer

/** Feeds an extractor's selected track through a started codec into a [PcmFile]. */
internal class AudioDecoder(
    private val extractor: MediaExtractor,
    private val codec: MediaCodec,
    private val isAac: Boolean,
    private val fileSize: Long,
    private val listener: SoundFile.ProgressListener?,
    private val pcm: PcmFile,
) {
    /** The decoder's output format, if it reported one. */
    var outputFormat: MediaFormat? = null
        private set

    private val info = MediaCodec.BufferInfo()
    private var chunk = ByteArray(0)
    private var totalSizeRead = 0L
    private var doneReading = false
    private var firstSampleData = true
    private var inputDoneAt = 0L
    private var canceled = false
    private var timings: LoadTimings? = null

    /** Decodes to the end of the stream. Returns false if the listener canceled. */
    fun run(timings: LoadTimings? = null): Boolean {
        this.timings = timings
        var finished = false
        while (!finished && !canceled) {
            // Fill available input slots without waiting for one output per input packet.
            // Bound each batch so output and cancellation are serviced regularly.
            var fed = 0
            while (!doneReading && !canceled && fed < MAX_INPUT_BATCH) {
                if (!feedInput()) {
                    break
                }
                fed++
            }
            if (!canceled) {
                finished = drainOutput(if (fed == 0) IDLE_TIMEOUT_US else 0L)
            }
        }
        return !canceled
    }

    private fun feedInput(): Boolean {
        val inputIndex = timings.measure(Stage.INPUT) { codec.dequeueInputBuffer(0L) }
        val inputBuffer =
            timings.measure(Stage.INPUT) {
                if (inputIndex >= 0) codec.getInputBuffer(inputIndex) else null
            } ?: return false
        inputBuffer.clear()
        val sampleSize = timings.measure(Stage.EXTRACTOR) {
            extractor.readSampleData(inputBuffer, 0)
        }
        when {
            firstSampleData && isAac && sampleSize == AAC_CONFIG_SIZE -> {
                // Some devices (e.g. Samsung S3) crash when given the 2-byte AAC config
                // that the codec has already been configured with, so skip it.
                timings.measure(Stage.EXTRACTOR) { extractor.advance() }
                totalSizeRead += sampleSize
                timings.measure(Stage.INPUT) { codec.queueInputBuffer(inputIndex, 0, 0, 0, 0) }
            }

            sampleSize < 0 -> {
                timings.measure(Stage.INPUT) {
                    codec.queueInputBuffer(
                        inputIndex,
                        0,
                        0,
                        -1,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                    )
                }
                doneReading = true
                inputDoneAt = SystemClock.uptimeMillis()
            }

            else -> {
                val time = timings.measure(Stage.EXTRACTOR) { extractor.sampleTime }
                timings.measure(Stage.INPUT) {
                    codec.queueInputBuffer(inputIndex, 0, sampleSize, time, 0)
                }
                timings.measure(Stage.EXTRACTOR) { extractor.advance() }
                totalSizeRead += sampleSize
                canceled = listener?.reportProgress(totalSizeRead.toDouble() / fileSize) == true
            }
        }
        firstSampleData = false
        return true
    }

    // Returns true at the end of the stream.
    private fun drainOutput(timeoutUs: Long): Boolean {
        var waitUs = timeoutUs
        var drained = 0
        var available = true
        var finished = false
        while (drained < MAX_OUTPUT_BATCH && available && !finished) {
            val outputIndex =
                timings.measure(Stage.OUTPUT) { codec.dequeueOutputBuffer(info, waitUs) }
            waitUs = 0L
            drained++
            when {
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = codec.outputFormat
                    outputFormat = format
                    Log.d(TAG, "Decoder output format: $format")
                }

                outputIndex >= 0 -> {
                    finished = readOutput(outputIndex)
                }

                // Some devices never flag the end of stream; stop once output dries up.
                else -> {
                    available = false
                    finished =
                        doneReading && SystemClock.uptimeMillis() - inputDoneAt > EOS_TIMEOUT_MS
                }
            }
        }
        return finished
    }

    private fun readOutput(outputIndex: Int): Boolean {
        // Release every buffer, including empty ones, or the codec runs out of them.
        try {
            val outputBuffer = timings.measure(Stage.OUTPUT) { codec.getOutputBuffer(outputIndex) }
            if (outputBuffer != null && info.size > 0) {
                outputBuffer.position(info.offset)
                outputBuffer.limit(info.offset + info.size)
                timings.measure(Stage.PCM) { write(outputBuffer) }
            }
        } finally {
            timings.measure(Stage.OUTPUT) { codec.releaseOutputBuffer(outputIndex, false) }
        }
        if (doneReading) {
            inputDoneAt = SystemClock.uptimeMillis()
        }
        return info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
    }

    private fun write(outputBuffer: ByteBuffer) {
        if (chunk.size < info.size) {
            chunk = ByteArray(info.size)
        }
        outputBuffer.get(chunk, 0, info.size)
        pcm.append(chunk, info.size)
    }

    private companion object {
        const val TAG = "AudioDecoder"
        const val IDLE_TIMEOUT_US = 1000L
        const val MAX_INPUT_BATCH = 16
        const val MAX_OUTPUT_BATCH = 16
        const val AAC_CONFIG_SIZE = 2
        const val EOS_TIMEOUT_MS = 2000L
    }
}
