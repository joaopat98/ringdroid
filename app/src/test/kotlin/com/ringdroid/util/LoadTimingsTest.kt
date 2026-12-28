package com.ringdroid.util

import com.ringdroid.util.LoadTimings.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoadTimingsTest {
    @Test
    fun reportAccumulatesCallsAndSeparatesUnmeasuredTime() {
        var clock = 0L
        val timings = LoadTimings { clock }
        timings.codecName = "test.decoder"
        repeat(2) {
            timings.measure(Stage.INPUT) { clock += 1_000_000_000 }
        }
        timings.measure(Stage.PCM) { clock += 500_000_000 }
        clock += 250_000_000
        timings.finish()

        val report = timings.report()
        assertTrue(report.contains("Total: 2.750 s"))
        assertTrue(report.contains("Decoder: test.decoder"))
        assertTrue(report.contains("Decoder input calls: 2.000 s"))
        assertTrue(report.contains("Copy/write decoded audio: 0.500 s"))
        assertTrue(report.contains("Other / scheduling: 0.250 s"))

        clock += 10_000_000_000
        timings.finish()
        assertEquals(report, timings.report())
    }

    @Test
    fun failedCallIsTimedAndExceptionIsPreserved() {
        var clock = 0L
        val timings = LoadTimings { clock }
        val failure = IllegalStateException("test")
        var caught: Exception? = null
        try {
            timings.measure(Stage.EXTRACTOR) {
                clock += 500_000_000
                throw failure
            }
        } catch (e: IllegalStateException) {
            caught = e
        }
        assertEquals(failure, caught)
        assertTrue(timings.report().contains("Read compressed packets: 0.500 s"))
    }
}
