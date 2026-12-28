# Long audio loading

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
