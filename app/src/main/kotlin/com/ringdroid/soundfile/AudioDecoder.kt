package com.ringdroid.soundfile

import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import com.ringdroid.util.LoadTimings
import com.ringdroid.util.LoadTimings.Stage
import com.ringdroid.util.measure
import java.nio.ByteBuffer
import java.util.ArrayDeque

/** Feeds an extractor's selected track through a codec into a [PcmFile]. */
internal class AudioDecoder(
    private val extractor: MediaExtractor,
    private val codec: MediaCodec,
    private val isAac: Boolean,
    private val fileSize: Long,
    private val listener: SoundFile.ProgressListener?,
    pcm: PcmFile,
) {
    /** The decoder's output format, if it reported one. */
    var outputFormat: MediaFormat? = null

    private val info = MediaCodec.BufferInfo()
    private val output = DecodedPcmOutput(codec, pcm)
    private var batch: AacInputBatch? = null
    private var totalSizeRead = 0L
    var doneReading = false
        private set
    private var firstSampleData = true
    private var inputDoneAt = 0L
    var canceled = false
        private set
    private var timings: LoadTimings? = null

    /** Decodes to the end of the stream. Returns false if the listener canceled. */
    fun run(
        format: MediaFormat,
        timings: LoadTimings? = null,
        mode: DecodeMode = DecodeMode.BATCHED,
    ): Boolean {
        this.timings = timings
        output.timings = timings
        val useCallbacks = isAac && mode != DecodeMode.POLLING
        timings?.decoderMode = if (useCallbacks) "Asynchronous callbacks" else "Polling"
        return if (useCallbacks) {
            if (mode == DecodeMode.BATCHED &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
            ) {
                val groupedOutput = codec.codecInfo.getCapabilitiesForType(AAC_MIME)
                    .isFeatureSupported(CodecCapabilities.FEATURE_MultipleFrames)
                AacInputBatch.configure(format, groupedOutput)
                batch = AacInputBatch(extractor)
                timings?.decoderMode = "Asynchronous AAC batches (up to 32 packets)"
                timings?.groupedOutputRequested = groupedOutput
            }
            AsyncDecodeSession(codec, this).run(format, timings)
        } else {
            timings.measure(Stage.SETUP) {
                codec.configure(format, null, null, 0)
                codec.start()
            }
            runPolling()
        }
    }

    private fun runPolling(): Boolean {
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
        return inputIndex >= 0 && feedInput(inputIndex)
    }

    /** Uses an owned buffer supplied by polling or an asynchronous callback. */
    fun feedInput(inputIndex: Int): Boolean {
        val inputBuffer =
            timings.measure(Stage.INPUT_ACCESS) { codec.getInputBuffer(inputIndex) } ?: return false
        val batch = batch
        if (batch != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            feedBatch(inputIndex, inputBuffer, batch)
        } else {
            feedSingle(inputIndex, inputBuffer)
        }
        return true
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun feedBatch(inputIndex: Int, buffer: ByteBuffer, batch: AacInputBatch) {
        val result = batch.fill(buffer, timings) { bytes ->
            totalSizeRead += bytes
            checkCanceled()
        }
        if (!result.canceled) {
            timings.measure(Stage.INPUT_QUEUE) { codec.queueInputBuffers(inputIndex, batch.infos) }
            timings?.recordInput(result.packets)
        }
        doneReading = result.ended
    }

    private fun feedSingle(inputIndex: Int, inputBuffer: ByteBuffer) {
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
                timings.measure(Stage.INPUT_QUEUE) {
                    codec.queueInputBuffer(inputIndex, 0, 0, 0, 0)
                }
            }

            sampleSize < 0 -> {
                timings.measure(Stage.INPUT_QUEUE) {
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
                timings.measure(Stage.INPUT_QUEUE) {
                    codec.queueInputBuffer(inputIndex, 0, sampleSize, time, 0)
                }
                timings.measure(Stage.EXTRACTOR) { extractor.advance() }
                totalSizeRead += sampleSize
                checkCanceled()
            }
        }
        timings?.recordInput(if (sampleSize > 0) 1 else 0)
        firstSampleData = false
    }

    fun checkCanceled(): Boolean {
        canceled = canceled || listener?.reportProgress(totalSizeRead.toDouble() / fileSize) == true
        return canceled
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

    fun readOutput(outputIndex: Int, bufferInfo: MediaCodec.BufferInfo = info): Boolean {
        val ended = output.read(outputIndex, bufferInfo)
        if (doneReading) {
            inputDoneAt = SystemClock.uptimeMillis()
        }
        return ended
    }

    fun readOutput(outputIndex: Int, infos: ArrayDeque<MediaCodec.BufferInfo>): Boolean =
        output.read(outputIndex, infos)

    private companion object {
        const val TAG = "AudioDecoder"
        const val IDLE_TIMEOUT_US = 1000L
        const val MAX_INPUT_BATCH = 16
        const val MAX_OUTPUT_BATCH = 16
        const val AAC_CONFIG_SIZE = 2
        const val EOS_TIMEOUT_MS = 2000L
        const val AAC_MIME = "audio/mp4a-latm"
    }
}
