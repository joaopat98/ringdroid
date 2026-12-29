package com.ringdroid.soundfile

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import androidx.annotation.RequiresApi
import com.ringdroid.util.LoadTimings
import com.ringdroid.util.LoadTimings.Stage
import com.ringdroid.util.measure
import java.io.IOException
import java.nio.ByteBuffer
import java.util.ArrayDeque

/** Packs complete access units contiguously, retaining each unit's timestamp and size. */
@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
internal class AacInputBatch(private val extractor: MediaExtractor) {
    data class Result(val packets: Int, val ended: Boolean, val canceled: Boolean)

    val infos = ArrayDeque<MediaCodec.BufferInfo>(MAX_PACKETS + 1)
    private val infoPool = Array(MAX_PACKETS + 1) { MediaCodec.BufferInfo() }
    private var firstPacket = true
    private var lastTimeUs = 0L

    fun fill(buffer: ByteBuffer, timings: LoadTimings?, onPacket: (Int) -> Boolean): Result {
        infos.clear()
        var offset = 0
        var packets = 0
        var ended = false
        var canceled = false
        while (packets < MAX_PACKETS && !ended && !canceled) {
            val size = timings.measure(Stage.EXTRACTOR) { extractor.sampleSize }
            when {
                size < 0 -> {
                    addInfo(offset, 0, lastTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    ended = true
                }

                size > buffer.capacity() - offset -> {
                    if (infos.isEmpty()) throw IOException("AAC packet exceeds decoder buffer")
                    break
                }

                else -> {
                    buffer.clear() // Restore the limit changed by readSampleData; preserve bytes.
                    val read = timings.measure(Stage.EXTRACTOR) {
                        extractor.readSampleData(buffer, offset)
                    }
                    if (read.toLong() != size) throw IOException("Incomplete AAC packet")
                    lastTimeUs = timings.measure(Stage.EXTRACTOR) { extractor.sampleTime }
                    if (!(firstPacket && read == AAC_CONFIG_SIZE)) {
                        addInfo(offset, read, lastTimeUs, 0)
                        offset += read
                        packets++
                    }
                    firstPacket = false
                    timings.measure(Stage.EXTRACTOR) { extractor.advance() }
                    canceled = onPacket(read)
                }
            }
        }
        buffer.clear()
        return Result(packets, ended, canceled)
    }

    private fun addInfo(offset: Int, size: Int, timeUs: Long, flags: Int) {
        val info = infoPool[infos.size]
        info.set(offset, size, timeUs, flags)
        infos.addLast(info)
    }

    companion object {
        const val MAX_PACKETS = 32
        private const val AAC_CONFIG_SIZE = 2
        private const val INPUT_BYTES = 64 * 1024
        private const val OUTPUT_BYTES = 256 * 1024
        private const val OUTPUT_THRESHOLD_BYTES = 128 * 1024

        fun configure(format: MediaFormat, groupedOutput: Boolean) {
            val inputSize =
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                } else {
                    0
                }
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(inputSize, INPUT_BYTES))
            if (groupedOutput) {
                format.setInteger(MediaFormat.KEY_BUFFER_BATCH_MAX_OUTPUT_SIZE, OUTPUT_BYTES)
                format.setInteger(
                    MediaFormat.KEY_BUFFER_BATCH_THRESHOLD_OUTPUT_SIZE,
                    OUTPUT_THRESHOLD_BYTES,
                )
            }
        }
    }
}
