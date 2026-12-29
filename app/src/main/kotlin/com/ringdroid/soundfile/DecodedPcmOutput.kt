package com.ringdroid.soundfile

import android.media.MediaCodec
import com.ringdroid.util.LoadTimings
import com.ringdroid.util.LoadTimings.Stage
import com.ringdroid.util.measure
import java.nio.ByteBuffer
import java.util.ArrayDeque

/** Owns each output buffer once, including buffers containing several access units. */
internal class DecodedPcmOutput(private val codec: MediaCodec, private val pcm: PcmFile) {
    var timings: LoadTimings? = null
    private var chunk = ByteArray(0)

    fun read(index: Int, info: MediaCodec.BufferInfo): Boolean = consume(index, grouped = false) {
        copy(it, info)
        info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
    }

    fun read(index: Int, infos: ArrayDeque<MediaCodec.BufferInfo>): Boolean =
        consume(index, grouped = true) { buffer ->
            var ended = false
            for (info in infos) {
                copy(buffer, info)
                ended = ended || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            }
            ended
        }

    private inline fun consume(
        index: Int,
        grouped: Boolean,
        block: (ByteBuffer?) -> Boolean,
    ): Boolean {
        timings?.recordOutput(grouped)
        try {
            val buffer = timings.measure(Stage.OUTPUT) { codec.getOutputBuffer(index) }
            return block(buffer)
        } finally {
            timings.measure(Stage.OUTPUT) { codec.releaseOutputBuffer(index, false) }
        }
    }

    private fun copy(buffer: ByteBuffer?, info: MediaCodec.BufferInfo) {
        if (buffer != null && info.size > 0) {
            timings.measure(Stage.PCM) {
                buffer.limit(buffer.capacity())
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                if (chunk.size < info.size) chunk = ByteArray(info.size)
                buffer.get(chunk, 0, info.size)
                pcm.append(chunk, info.size)
            }
        }
    }
}
