package com.ringdroid.util

import java.util.Locale

/** Wall time spent in loading calls. Codec work on other threads is not CPU-profiled. */
internal class LoadTimings(private val clock: () -> Long = System::nanoTime) {
    enum class Stage(val label: String) {
        SOURCE("Resolve/copy source"),
        METADATA("Read metadata"),
        SETUP("Open track and decoder"),
        EXTRACTOR("Read compressed packets"),
        INPUT("Decoder input calls"),
        INPUT_ACCESS("Get input buffers"),
        INPUT_QUEUE("Submit compressed packets"),
        OUTPUT("Decoder output calls / waiting"),
        PCM("Copy/write decoded audio"),
        WAVEFORM("Map audio and scan waveform"),
        PLAYER("Create playback"),
        DISPLAY("Build waveform display"),
    }

    private val started = clock()
    private var finished: Long? = null
    private val nanos = LongArray(Stage.entries.size)
    var codecName = "Unknown"
    var decoderMode = "Polling"
    var groupedOutputRequested = false
    var inputPackets = 0L
        private set
    var inputSubmissions = 0L
        private set
    var maxInputPackets = 0
        private set
    var outputBuffers = 0L
        private set
    var groupedOutputBuffers = 0L
        private set

    fun recordInput(packets: Int) {
        inputPackets += packets
        inputSubmissions++
        maxInputPackets = maxOf(maxInputPackets, packets)
    }

    fun recordOutput(grouped: Boolean) {
        outputBuffers++
        if (grouped) groupedOutputBuffers++
    }

    fun now(): Long = clock()

    fun record(stage: Stage, since: Long) {
        nanos[stage.ordinal] += clock() - since
    }

    fun finish() {
        if (finished == null) {
            finished = clock()
        }
    }

    fun report(): String {
        val total = (finished ?: clock()) - started
        return buildString {
            appendLine("Total: ${seconds(total)} s")
            appendLine("Decoder: $codecName")
            appendLine("Buffer mode: $decoderMode")
            appendLine("Input packets: $inputPackets; submissions: $inputSubmissions")
            appendLine("Largest input batch: $maxInputPackets packets")
            appendLine("Grouped output requested: $groupedOutputRequested")
            appendLine("Output buffers: $outputBuffers; grouped: $groupedOutputBuffers")
            appendLine()
            for (stage in Stage.entries) {
                appendLine("${stage.label}: ${seconds(nanos[stage.ordinal])} s")
            }
            append("Other / scheduling: ${seconds(maxOf(0L, total - nanos.sum()))} s")
        }
    }

    private fun seconds(value: Long): String =
        String.format(Locale.US, "%.3f", value.toDouble() / NANOS_PER_SECOND)

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000
    }
}

/** No clock reads or lambda allocation when instrumentation is disabled. */
internal inline fun <T> LoadTimings?.measure(stage: LoadTimings.Stage, block: () -> T): T {
    val started = this?.now() ?: 0L
    try {
        return block()
    } finally {
        this?.record(stage, started)
    }
}
