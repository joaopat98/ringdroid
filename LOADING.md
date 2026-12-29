# Long audio loading

## Batched AAC test

The `batch-aac-loading` branch builds **Ringdroid Batched AAC**, a separate app
(`org.thayyil.ringdroid.batchdiagnostic`). On Android 15/API 35 and newer it packs
up to 32 complete AAC access units into one `queueInputBuffers` call. Packet
boundaries and timestamps are retained. The final partial batch includes an EOS
marker, and packets never span input buffers. The requested input buffer size
is at least 64 KiB; the actual capacity determines how many packets fit.

When the codec advertises multiple-frame support, output batching is requested
with a 256 KiB maximum and 128 KiB threshold. A grouped output buffer is obtained
and released once, while each access unit's valid bytes are copied in order.
The report includes packet, submission and output-buffer counts to confirm that
batching actually happened. Older Android versions keep single-packet callbacks.

Android 14 and 16 emulator tests cover both paths. They compare PCM and waveform
data with polling for M4A and raw ADTS AAC, exercise buffer-capacity boundaries,
check final partial batches, and verify cancellation and failure cleanup.

## Asynchronous AAC test

The `async-aac-loading` branch builds **Ringdroid Async AAC**, a separate app
(`org.thayyil.ringdroid.asyncdiagnostic`). AAC input/output buffers arrive through
callbacks on a dedicated handler thread, instead of repeated dequeue calls.
Other audio formats retain the polling decoder. The default AAC codec is unchanged.

The timing dialog identifies the buffer mode and separates polling for input,
getting an input buffer, and submitting compressed packets. Callback waits and
codec work between callbacks appear under "Other / scheduling". Timings are wall
time in application calls, not a CPU profile of the decoder.

The callback thread serializes input, output, progress and PCM writes. On success,
cancellation or failure it is joined before the codec, extractor or PCM file is
released. A watchdog checks cancellation even if no more buffers arrive, and a
30-second stall fails rather than silently accepting an incomplete decode.

The Android 16 emulator job compares every PCM sample and waveform frame with
the polling path, checks cancellation and failure cleanup, and runs the existing
AAC export/round-trip tests. The performance impact on the Phone (2a) still needs
measurement with the same 20-minute file.

## Diagnostic APK

The `diagnose-aac-loading` branch builds a separate **Ringdroid Diagnostics** app
(`org.thayyil.ringdroid.diagnostic`). After a file loads, a dialog shows the
decoder name and wall time spent resolving the source, reading metadata,
opening the decoder, reading packets, calling decoder input/output, copying and
writing PCM, scanning the waveform, creating playback, and building the display.
Use **Copy** in that dialog to share the report. No file names or audio are
included, and the app does not upload the report.

These are elapsed call times, including time blocked waiting for the codec, not
CPU usage inside codec worker threads. Small measurement overhead is included
in the total. The diagnostic build does not change codec selection or promise a
speedup. Release builds do not collect or display this detailed report.

## Loading optimizations

This fork experiments with reducing the time needed to open long AAC recordings.
It batches available decoder input and output buffers rather than waiting for an
output after each compressed packet, and combines small PCM writes into 256 KiB
writes. Decoder output buffers are always released, including when a write fails.

The editor still waits for the full file to decode. Progressive waveform display
and editing during loading are not implemented. Performance on a Nothing Phone
(2a) has not yet been measured, so no particular speedup is promised.

## Verify on a phone

1. Build the original upstream commit `a48032f` and time opening the same local
   20-minute AAC file. Keep the original file unchanged for both measurements.
2. Install this branch's debug APK. Its separate application ID lets it coexist
   with the released application.
3. Time opening that same file, repeat several times, and compare the medians.
   Keep the source location and phone conditions the same for both builds.
4. Check playback near the beginning and end, export a short selection, and try
   canceling a load. Check that the full recording duration is preserved.
5. To inspect the stages separately, run `adb logcat -s SoundFile:D AudioDecoder:D`.
   Successful loads log decode time (including PCM writes) and waveform time
   (including the final buffered write and memory mapping).

The existing GitHub build workflow checks formatting, static analysis, JVM tests,
lint, and compilation of the app and Android tests. Its `apks` artifact includes
the installable debug APK. Android codec regression tests require a device or
emulator; run `./gradlew connectedDebugAndroidTest` with one connected.

The PCM tests cover partial buffers, writes larger than the buffer, byte order,
and mapping before further appends. The AAC round-trip test decodes over a minute
of stereo AAC and checks that its format, duration, and waveform length survive
multiple batches and flushes.
