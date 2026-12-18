/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.viper.dsp

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Headphone correction from measured 10-band profiles (AutoEq) or from a ViPER `.vdc` file. */
class HeadphoneCorrection {
    /** Filters for one rate, swapped as a whole. */
    private class Chain(val sections: Array<DoubleArray>, val level: Double) {
        val memory = Array(sections.size) { DoubleArray(4) }
    }

    @Volatile private var chain: Chain? = null
    private var made: Any? = null

    fun configure(sampleRate: Int, bands: List<Float>, vdc: String?) {
        // Rebuilding starts from silence, so moving some other slider must not do it
        val wanted = Triple(sampleRate, bands, vdc)
        if (wanted == made) return
        made = wanted
        val sections = when {
            !vdc.isNullOrBlank() -> VdcFile.sections(vdc, sampleRate)
            bands.size == FREQUENCIES.size -> bands.indices
                .filter { FREQUENCIES[it] < sampleRate * 0.45 }
                .map { peak(FREQUENCIES[it], 1.414, bands[it].toDouble(), sampleRate) }
            else -> emptyList()
        }
        // The highest boost is taken off everywhere, so the correction itself can never clip
        var top = 0.0
        if (sections.isNotEmpty()) for (i in 0..200) {
            val hz = 20.0 * Math.pow(1000.0, i / 200.0)
            if (hz < sampleRate * 0.45) top = max(top, sections.sumOf { db(it, hz, sampleRate) })
        }
        chain = if (sections.isEmpty()) null else Chain(sections.toTypedArray(), Math.pow(10.0, -top / 20.0))
    }

    fun process(f: Frame) {
        val c = chain ?: return
        var l = f.left * c.level
        var r = f.right * c.level
        for (i in c.sections.indices) {
            val s = c.sections[i]
            val m = c.memory[i]
            val ol = s[0] * l + m[0]
            m[0] = s[1] * l - s[3] * ol + m[1]
            m[1] = s[2] * l - s[4] * ol
            val or = s[0] * r + m[2]
            m[2] = s[1] * r - s[3] * or + m[3]
            m[3] = s[2] * r - s[4] * or
            l = ol
            r = or
        }
        f.set(l.toFloat(), r.toFloat())
    }

    fun reset() {
        chain?.memory?.forEach { it.fill(0.0) }
    }

    companion object {
        private val FREQUENCIES = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)

        private fun peak(hz: Double, q: Double, gainDb: Double, rate: Int): DoubleArray {
            val w = 2 * PI * hz / rate
            val a = Math.pow(10.0, gainDb / 40.0)
            val alpha = sin(w) / (2 * q)
            val n = 1 + alpha / a
            return doubleArrayOf((1 + alpha * a) / n, -2 * cos(w) / n, (1 - alpha * a) / n, -2 * cos(w) / n, (1 - alpha / a) / n)
        }

        /** Level of a section (b0 b1 b2 a1 a2, a's as in y = b x - a y) at [hz]. */
        internal fun db(s: DoubleArray, hz: Double, rate: Int): Double {
            val w = 2 * PI * hz / rate
            fun size(x: Double, y: Double, z: Double) = hypot(x + y * cos(w) + z * cos(2 * w), y * sin(w) + z * sin(2 * w))
            return 20 * log10(max(1e-9, size(s[0], s[1], s[2])) / max(1e-9, size(1.0, s[3], s[4])))
        }
    }
}

/**
 * ViPER's `.vdc` headphone files: one line of filters for 44.1 kHz and one for 48 kHz. ViPER itself did nothing at
 * any other rate; here the filters are moved to the rate of the song.
 */
object VdcFile {
    private val LINE = Regex("""SR_(\d+)\s*:\s*([^\r\n]+)""")

    private fun lines(text: String): Map<Int, List<DoubleArray>> = LINE.findAll(text).mapNotNull { m ->
        val rate = m.groupValues[1].toIntOrNull()?.takeIf { it in 8_000..384_000 } ?: return@mapNotNull null
        val numbers = m.groupValues[2].split(',').map { it.trim().toDoubleOrNull() ?: return@mapNotNull null }
        if (numbers.isEmpty() || numbers.size % 5 != 0 || numbers.size > 500 || numbers.any { !it.isFinite() }) return@mapNotNull null
        // The file adds the last two, the usual form subtracts them
        rate to numbers.chunked(5).map { doubleArrayOf(it[0], it[1], it[2], -it[3], -it[4]) }
    }.toMap()

    /** Every filter must settle by itself, or it would howl. */
    private fun settles(s: DoubleArray) = kotlin.math.abs(s[4]) < 1.0 && kotlin.math.abs(s[3]) < 1.0 + s[4]

    fun isValid(text: String): Boolean = lines(text).let { l -> l.isNotEmpty() && l.values.all { it.all(::settles) } }

    fun sections(text: String, sampleRate: Int): List<DoubleArray> {
        val all = lines(text)
        all[sampleRate]?.let { exact -> return exact.filter(::settles) }
        val from = all.keys.maxOrNull() ?: return emptyList()
        return all.getValue(from).filter(::settles).map { move(it, from, sampleRate) }
    }

    /** The same filter at another rate: back to its analogue form and forth again, with its own frequency kept exact. */
    internal fun move(s: DoubleArray, from: Int, to: Int): DoubleArray {
        val radius = sqrt(s[4].coerceAtLeast(0.0))
        val angle = if (radius > 1e-6) acos((-s[3] / (2 * radius)).coerceIn(-1.0, 1.0)) else 0.0
        val hz = (angle * from / (2 * PI)).coerceIn(20.0, minOf(from, to) * 0.45)
        val ratio = tan(PI * hz / to) / tan(PI * hz / from)
        fun analogue(b0: Double, b1: Double, b2: Double) = doubleArrayOf(b0 + b1 + b2, 2 * (b0 - b2), b0 - b1 + b2)
        fun digital(c: DoubleArray): DoubleArray {
            val x = c[0] * ratio * ratio
            val y = c[1] * ratio
            return doubleArrayOf(x + y + c[2], 2 * (x - c[2]), x - y + c[2])
        }
        val b = digital(analogue(s[0], s[1], s[2]))
        val a = digital(analogue(1.0, s[3], s[4]))
        return doubleArrayOf(b[0] / a[0], b[1] / a[0], b[2] / a[0], a[1] / a[0], a[2] / a[0])
    }
}
