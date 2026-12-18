// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.audio

import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The player's output as it is heard, for audio-reactive UI (the phone's AudioBands): the player copies what it writes
 * into [Tap]; [AudioBands.update] reads the stretch being heard now (written minus what the device still holds),
 * and gives 0..1 levels for bass, mids and highs plus a beat pulse, each normalised against its own recent peak.
 */
object Tap {
    private const val SIZE = 1 shl 14
    private val ring = FloatArray(SIZE)
    @Volatile var written = 0L; private set
    @Volatile var rate = 48_000

    /** [n] interleaved stereo samples of [buf]. */
    fun push(buf: FloatArray, off: Int, n: Int) {
        var w = written
        var i = off
        while (i + 1 < off + n) { ring[(w and (SIZE - 1).toLong()).toInt()] = (buf[i] + buf[i + 1]) * 0.5f; w++; i += 2 }
        written = w
    }

    /** The [out].size mono samples ending [behind] frames before the newest one. */
    fun read(out: FloatArray, behind: Int) {
        val end = written - behind.coerceIn(0, SIZE - out.size)
        for (k in out.indices) {
            val f = end - out.size + k
            out[k] = if (f < 0) 0f else ring[(f and (SIZE - 1).toLong()).toInt()]
        }
    }
}

class AudioBands {
    var low = 0f; private set
    var mid = 0f; private set
    var high = 0f; private set
    var beat = 0f; private set

    private val n = 2048
    private val buf = FloatArray(n)
    private val re = DoubleArray(n)
    private val im = DoubleArray(n)
    private val win = DoubleArray(n) { 0.5 - 0.5 * cos(2 * Math.PI * it / (n - 1)) }
    private val peak = FloatArray(3) { 1e-3f }
    private var lowAvg = 0f
    private var lastWritten = -1L

    /** [behindFrames]: frames written but not heard yet. Quiet or paused music eases everything to 0. */
    fun update(behindFrames: Int) {
        if (Tap.written == lastWritten) { low *= 0.85f; mid *= 0.85f; high *= 0.85f; beat *= 0.85f; return }
        lastWritten = Tap.written
        Tap.read(buf, behindFrames)
        for (i in 0 until n) { re[i] = buf[i] * win[i]; im[i] = 0.0 }
        fft(re, im)
        val hz = Tap.rate.toDouble() / n
        fun band(f0: Double, f1: Double): Float {
            var s = 0.0; var c = 0
            for (k in max(1, (f0 / hz).toInt())..minOf(n / 2 - 1, (f1 / hz).toInt())) { s += sqrt(re[k] * re[k] + im[k] * im[k]); c++ }
            return if (c == 0) 0f else ln(1.0 + s / c).toFloat()
        }
        val raw = floatArrayOf(band(20.0, 160.0), band(400.0, 2500.0), band(4000.0, 11000.0))
        val out = FloatArray(3)
        for (b in 0..2) {
            peak[b] = max(raw[b], peak[b] * 0.997f).coerceAtLeast(1e-3f) // ~10 s memory at 60 fps
            out[b] = (raw[b] / peak[b]).coerceIn(0f, 1f)
        }
        // only what stands out of the quiet floor moves the picture
        low = ((out[0] - 0.35f) / 0.65f).coerceIn(0f, 1f)
        mid = ((out[1] - 0.35f) / 0.65f).coerceIn(0f, 1f)
        high = ((out[2] - 0.35f) / 0.65f).coerceIn(0f, 1f)
        beat = if (low > 0.55f && low > lowAvg * 1.35f) 1f else beat * 0.82f
        lowAvg = lowAvg * 0.95f + low * 0.05f
    }

    private fun fft(x: DoubleArray, y: DoubleArray) {
        val m = x.size
        var j = 0
        for (i in 1 until m) {
            var bit = m shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = x[i]; x[i] = x[j]; x[j] = t; t = y[i]; y[i] = y[j]; y[j] = t }
        }
        var len = 2
        while (len <= m) {
            val a = -2 * Math.PI / len
            val wr = cos(a); val wi = sin(a)
            var i = 0
            while (i < m) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = x[i + k]; val ui = y[i + k]
                    val vr = x[i + k + len / 2] * cr - y[i + k + len / 2] * ci
                    val vi = x[i + k + len / 2] * ci + y[i + k + len / 2] * cr
                    x[i + k] = ur + vr; y[i + k] = ui + vi
                    x[i + k + len / 2] = ur - vr; y[i + k + len / 2] = ui - vi
                    val t = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = t
                }
                i += len
            }
            len = len shl 1
        }
    }
}
