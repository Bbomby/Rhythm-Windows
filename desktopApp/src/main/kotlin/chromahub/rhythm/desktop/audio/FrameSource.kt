// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.audio

import chromahub.rhythm.app.djmix.DjPlan
import chromahub.rhythm.app.djmix.DjSetAudio
import chromahub.rhythm.app.djmix.PcmStream
import java.io.Closeable
import java.io.File

/** What the player reads from: a song file, or a whole DJ mix rendered as it plays. */
interface FrameSource : Closeable {
    val sampleRate: Int
    val channels: Int
    val totalFrames: Long
    val bitsPerSample: Int
    /** Interleaved samples into [buf] (whole frames); -1 at the end. */
    fun read(buf: FloatArray): Int
    fun seek(frame: Long): Boolean
}

/** A song file through the native decoder (its own rate and bit depth). */
class FileSource private constructor(private val h: Long) : FrameSource {
    private val info = NativeAudio.decoderInfo(h)
    override val sampleRate = info[0].toInt()
    override val channels = info[1].toInt().coerceAtLeast(1)
    override val totalFrames = info[2]
    override val bitsPerSample = info[3].toInt()
    override fun read(buf: FloatArray) = NativeAudio.decoderRead(h, buf)
    override fun seek(frame: Long) = NativeAudio.decoderSeek(h, frame)
    override fun close() = NativeAudio.decoderClose(h)

    companion object {
        fun open(file: File): FileSource {
            val h = NativeAudio.decoderOpen(file.absolutePath)
            if (h == 0L) throw java.io.IOException(NativeAudio.lastError())
            return FileSource(h)
        }
    }
}

/** The same decoder as the DJ engine's input ([PcmStream]), for the decks of a mix. */
class NativePcmStream(file: File) : PcmStream, Closeable {
    private val src = FileSource.open(file)
    override val sampleRate get() = src.sampleRate
    override val channels get() = src.channels
    override fun read(out: FloatArray): Int {
        val n = src.read(out)
        return if (n < 0) -1 else n / channels
    }
    override fun close() = src.close()
}

/** A saved mix: the Android app's DJ renderer ([DjSetAudio]) produces the set's sound as it is read. */
class MixSource(private val plan: DjPlan, private val audio: DjSetAudio) : FrameSource {
    private var pos = 0L
    override val sampleRate = plan.sampleRate
    override val channels = 2
    override val totalFrames = plan.length
    override val bitsPerSample = 0
    override fun read(buf: FloatArray): Int {
        val n = audio.read(pos, buf, buf.size / 2)
        if (n <= 0) return -1
        pos += n
        return n * 2
    }
    override fun seek(frame: Long): Boolean { pos = frame.coerceIn(0, plan.length); return true }
    override fun close() = audio.close()
}
