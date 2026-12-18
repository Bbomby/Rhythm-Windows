// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import chromahub.rhythm.app.infrastructure.audio.viper.ViperAudioProcessor
import chromahub.rhythm.app.infrastructure.audio.viper.ViperMasterConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min

/**
 * The phone's ViPER engine ([ViperAudioProcessor], shared unchanged) on stereo float frames.
 * Settings can change from any thread; they are applied on the player thread.
 */
class ViperStage {
    private val proc = ViperAudioProcessor()
    @Volatile private var pending: ViperMasterConfig? = null
    @Volatile private var hasPending = false
    private var active = false
    private var rate = 0
    private var bb: ByteBuffer = ByteBuffer.allocateDirect(0)

    /** null turns ViPER off. */
    fun setConfig(cfg: ViperMasterConfig?) { pending = cfg; hasPending = true }

    fun reset() { if (rate != 0) proc.flush() }

    /** [n] interleaved stereo samples of [buf], processed in place. */
    fun process(buf: FloatArray, n: Int, sampleRate: Int) {
        if (hasPending) {
            hasPending = false
            val c = pending
            active = c != null && c.masterEnabled
            if (c != null) proc.updateConfig(c)
        }
        if (!active || n <= 0) return
        if (sampleRate != rate) {
            proc.configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_FLOAT))
            proc.flush()
            rate = sampleRate
        }
        if (bb.capacity() < n * 4) bb = ByteBuffer.allocateDirect(n * 4 * 2).order(ByteOrder.nativeOrder())
        bb.clear(); bb.asFloatBuffer().put(buf, 0, n); bb.limit(n * 4)
        proc.queueInput(bb)
        val o = proc.getOutput()
        o.order(ByteOrder.nativeOrder())
        o.asFloatBuffer().get(buf, 0, min(n, o.remaining() / 4))
    }
}

/**
 * Skip silence, as the phone does it (Media3's SilenceSkippingAudioProcessor defaults): a quiet
 * stretch (both channels under 1024/32768) longer than 100 ms is shortened to 20% of the rest,
 * at most 2 s kept. Works on stereo float frames.
 */
class SilenceSkipper {
    @Volatile var enabled = false
    private val threshold = 1024f / 32768f
    private var rate = 0
    private var minFrames = 0L
    private var maxKeep = 0
    private var run = 0L
    private var extra = 0L
    private var ring = FloatArray(0)
    private var ringPos = 0
    private var ringCount = 0
    /** Output of the last [process]/[finish]. */
    var out = FloatArray(0); private set
    /** Frames removed since the caller last looked (it resets this). */
    var dropped = 0L

    fun reset(sampleRate: Int) {
        if (sampleRate != rate) {
            rate = sampleRate
            minFrames = sampleRate / 10L
            maxKeep = sampleRate * 2
            ring = FloatArray(maxKeep * 2)
        }
        run = 0; extra = 0; ringPos = 0; ringCount = 0; dropped = 0
    }

    private fun ensureOut(n: Int) { if (out.size < n) out = FloatArray(n) }

    /** [n] interleaved stereo samples in; returns the samples written to [out]. */
    fun process(buf: FloatArray, n: Int): Int {
        ensureOut(n * 2 + maxKeep * 2)
        var w = 0
        var i = 0
        while (i < n) {
            val l = buf[i]; val r = buf[i + 1]
            if (abs(l) < threshold && abs(r) < threshold) {
                run++
                if (run <= minFrames) { out[w++] = l; out[w++] = r }
                else {
                    ring[ringPos * 2] = l; ring[ringPos * 2 + 1] = r
                    ringPos = (ringPos + 1) % maxKeep
                    if (ringCount < maxKeep) ringCount++
                    extra++
                }
            } else {
                if (extra > 0) w = flushSilence(w)
                run = 0
                out[w++] = l; out[w++] = r
            }
            i += 2
        }
        return w
    }

    /** End of a song: let out what is held back. */
    fun finish(): Int {
        ensureOut(maxKeep * 2)
        val w = if (extra > 0) flushSilence(0) else 0
        run = 0
        return w
    }

    /** Keeps the last part of the long silence (next to the sound that follows), with a short fade in. */
    private fun flushSilence(start: Int): Int {
        var w = start
        val keep = min(min((extra * 0.2).toLong(), maxKeep.toLong()), ringCount.toLong()).toInt()
        val fade = min(keep, rate / 200).coerceAtLeast(1)
        var p = (ringPos - keep + maxKeep) % maxKeep
        for (k in 0 until keep) {
            val g = if (k < fade) k.toFloat() / fade else 1f
            out[w++] = ring[p * 2] * g; out[w++] = ring[p * 2 + 1] * g
            p = (p + 1) % maxKeep
        }
        dropped += extra - keep
        extra = 0; ringCount = 0
        return w
    }
}

/**
 * The phone's 10-band equalizer: the same double-precision parametric EQ ([ParametricEqProcessor]) fed the same way
 * the phone does it ([chromahub.rhythm.app.infrastructure.audio.peq.PeqFitter.from10BandDirect]), on stereo floats.
 * Runs before ViPER, as on the phone.
 */
class EqStage {
    private val proc = chromahub.rhythm.app.infrastructure.audio.peq.ParametricEqProcessor()
    @Volatile private var pending: List<Float>? = null
    @Volatile private var hasPending = false
    private var on = false
    private var rate = 0
    private var d = DoubleArray(0)

    /** null turns the EQ off; otherwise the 10 band gains in dB (31 Hz .. 16 kHz). */
    fun setBands(bands: List<Float>?) { pending = bands; hasPending = true }

    fun process(buf: FloatArray, n: Int, sampleRate: Int) {
        if (hasPending) {
            hasPending = false
            val b = pending
            on = b != null && b.any { abs(it) >= 0.01f }
            if (b != null) proc.updateSettings(chromahub.rhythm.app.infrastructure.audio.peq.PeqFitter.from10BandDirect(b))
            proc.setEnabled(on)
        }
        if (!on || n <= 0) return
        if (sampleRate != rate) { proc.configure(sampleRate, 2); proc.resetState(); rate = sampleRate }
        if (d.size < n) d = DoubleArray(n * 2)
        for (i in 0 until n) d[i] = buf[i].toDouble()
        proc.process(d, n)
        for (i in 0 until n) buf[i] = d[i].toFloat()
    }

    companion object {
        val FREQS = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
        /** The phone's built-in presets (EqualizerScreen). */
        val PRESETS: List<Pair<String, List<Float>>> = listOf(
            "Flat" to listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            "Rock" to listOf(4.5f, 3.8f, 2.5f, 0.5f, -1.5f, -0.8f, 2.2f, 3.5f, 5.5f, 4.0f),
            "Pop" to listOf(-1.5f, 0.5f, 2.8f, 4.2f, 3.5f, 2.0f, 0.5f, 1.5f, 2.5f, 1.0f),
            "Jazz" to listOf(3.5f, 2.8f, 1.5f, 0.5f, -1.5f, -0.5f, 1.8f, 2.5f, 4.0f, 3.0f),
            "Classical" to listOf(3.0f, 1.5f, -0.5f, -1.5f, -2.0f, -1.5f, 0.5f, 2.5f, 3.5f, 2.5f),
            "Electronic" to listOf(5.5f, 4.8f, 3.5f, 1.5f, 0.5f, 0f, 2.5f, 4.5f, 5.0f, 4.5f),
            "Hip Hop" to listOf(6.5f, 5.5f, 3.5f, 1.5f, -0.5f, -0.8f, 1.8f, 3.5f, 4.5f, 3.5f),
            "Vocal" to listOf(-1.0f, 0.5f, 1.5f, 2.8f, 4.5f, 5.0f, 4.0f, 2.5f, 1.5f, 0.5f),
            "Bass Boost" to listOf(6.0f, 5.0f, 3.5f, 1.5f, 0f, 0f, 0f, 0f, 0f, 0f),
            "Treble Boost" to listOf(0f, 0f, 0f, 0f, 0f, 0.5f, 1.5f, 3.0f, 5.0f, 6.0f),
            "V-Shape" to listOf(5.5f, 4.0f, 1.5f, -1.0f, -2.5f, -2.5f, -0.5f, 2.0f, 4.5f, 5.5f),
            "Harman" to listOf(3.5f, 2.0f, 0.5f, -1.0f, 0f, 0.5f, 1.5f, 2.5f, 2.5f, 1.0f),
        )
    }
}
