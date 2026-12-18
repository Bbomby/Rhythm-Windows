// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.audio

import java.io.File

/** JNI bindings to native/rhythm-desktop (rhythm_desktop.dll). Handles are opaque longs; 0 = failed. */
object NativeAudio {
    val loaded: Boolean = runCatching {
        val dirs = listOfNotNull(
            System.getProperty("rhythm.native.dir"),
            System.getProperty("compose.application.resources.dir"),
        )
        val dll = dirs.map { File(it, "rhythm_desktop.dll") }.firstOrNull { it.isFile }
        if (dll != null) System.load(dll.absolutePath) else System.loadLibrary("rhythm_desktop")
    }.onFailure { System.err.println("E/NativeAudio: could not load rhythm_desktop.dll: $it") }.isSuccess

    @JvmStatic external fun lastError(): String

    @JvmStatic external fun decoderOpen(path: String): Long
    /** [sampleRate, channels, totalFrames, bitsPerSample] */
    @JvmStatic external fun decoderInfo(h: Long): LongArray
    /** Interleaved samples written into [buf], or -1 at end of stream. */
    @JvmStatic external fun decoderRead(h: Long, buf: FloatArray): Int
    @JvmStatic external fun decoderSeek(h: Long, frame: Long): Boolean
    @JvmStatic external fun decoderClose(h: Long)

    @JvmStatic external fun outputOpen(rate: Int, channels: Int, exclusive: Boolean, bufferMs: Int): Long
    @JvmStatic external fun outputDescription(h: Long): String
    @JvmStatic external fun outputIsExclusive(h: Long): Boolean
    @JvmStatic external fun outputWrite(h: Long, buf: FloatArray, offset: Int, samples: Int, timeoutMs: Int): Int
    @JvmStatic external fun outputPlayedFrames(h: Long): Long
    @JvmStatic external fun outputBufferedFrames(h: Long): Int
    @JvmStatic external fun outputUnderruns(h: Long): Long
    @JvmStatic external fun outputSetPaused(h: Long, paused: Boolean)
    @JvmStatic external fun outputSetVolume(h: Long, volume: Float)
    @JvmStatic external fun outputFlush(h: Long, frame: Long)
    @JvmStatic external fun outputClose(h: Long)

    /** Rhythm's visualizer window, fed with what the player outputs (works in exclusive mode). */

    /** Windows media controls for the app window: media keys, volume flyout, lock screen. */
    @JvmStatic external fun smtcInit(hwnd: Long): Boolean
    /** Next button pressed: 0 play, 1 pause, 2 stop, 6 next, 7 previous; -1 none. */
    @JvmStatic external fun smtcPoll(): Int
    @JvmStatic external fun smtcUpdate(title: String, artist: String, album: String, playing: Boolean)

    /** Offline song analysis for Auto DJ (the phone's analyser): begin, push interleaved floats, finish -> map JSON or "". */
    @JvmStatic external fun analysisBegin(sampleRate: Int): Long
    @JvmStatic external fun analysisPush(h: Long, buf: FloatArray, frames: Int, channels: Int)
    @JvmStatic external fun analysisFinish(h: Long, analyse: Boolean): String

    /** Windows DPAPI for the current user. */
    @JvmStatic external fun protect(data: ByteArray): ByteArray?
    @JvmStatic external fun unprotect(data: ByteArray): ByteArray?
}
