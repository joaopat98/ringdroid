package com.ringdroid.soundfile

/** Batched mode automatically uses single-packet callbacks on Android versions before API 35. */
internal enum class DecodeMode {
    POLLING,
    CALLBACKS,
    BATCHED,
}
