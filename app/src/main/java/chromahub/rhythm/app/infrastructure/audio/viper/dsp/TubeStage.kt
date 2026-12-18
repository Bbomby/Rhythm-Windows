/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.viper.dsp

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * A single amplifier stage with a real device in it.
 *
 * Tubes follow Norman Koren's triode equation with published values for each type; the FET follows the square law.
 * The load resistor's voltage is solved once per device for every input voltage and read from a table while playing.
 * Quiet sound keeps its level whatever the drive, so the drive changes the character and not the volume.
 */
class TubeStage {
    /** Koren values: normankoren.com/Audio/Tubemodspice_article_2.html; 6N1P: fit of the Svetlana data sheet. */
    private class Triode(val mu: Double, val ex: Double, val kg1: Double, val kp: Double, val kvb: Double, val vct: Double = 0.0)

    /** [push]: how hard full scale drives this device, so that all three are heard at the same setting. */
    private class Curve(val table: FloatArray, val slope: Float, val bias: Float, val push: Float)

    @Volatile private var curve = curves[0]
    @Volatile private var swing = 1f
    @Volatile private var mix = 0f
    private val dc = DcBlock()

    fun configure(sampleRate: Int, model: Int, drive: Float, mix: Float) {
        val c = curves[model.coerceIn(0, curves.size - 1)]
        curve = c
        // Grid voltage of a full-scale signal: from a small part of the bias to well past it
        swing = c.push * c.bias * (0.10f + 1.9f * drive.coerceIn(0f, 1f).pow(1.5f))
        this.mix = mix.coerceIn(0f, 1f)
        dc.configure(sampleRate)
    }

    fun process(f: Frame) {
        val c = curve
        val s = swing
        val scale = 1f / (s * c.slope)
        val l = look(c, f.left * s) * scale
        val r = look(c, f.right * s) * scale
        f.left += (dc.left(l) - f.left) * mix
        f.right += (dc.right(r) - f.right) * mix
    }

    fun reset() = dc.reset()

    private fun look(c: Curve, volts: Float): Float {
        val x = ((volts / (RANGE * c.bias) + 1f) * 0.5f * (SIZE - 1)).coerceIn(0f, SIZE - 1.001f)
        val i = x.toInt()
        val p = x - i
        return c.table[i] * (1f - p) + c.table[i + 1] * p
    }

    companion object {
        private const val SIZE = 8193
        private const val RANGE = 8f // table half width, in bias voltages

        private val curves: Array<Curve> by lazy {
            arrayOf(
                triode(Triode(36.65, 1.537, 1020.2, 193.29, 300.0, 0.5), supply = 250.0, load = 15_000.0, bias = 4.0, push = 1.4f),
                triode(Triode(100.0, 1.4, 1060.0, 600.0, 300.0), supply = 300.0, load = 100_000.0, bias = 2.0, push = 1.4f),
                build(supply = 24.0, load = 2_700.0, bias = 1.2, push = 1.5f) { gate, drain -> fet(gate, drain) }
            )
        }

        private fun triode(t: Triode, supply: Double, load: Double, bias: Double, push: Float) = build(supply, load, bias, push) { grid, plate ->
            val v = plate.coerceAtLeast(0.0)
            val e = v / t.kp * ln(1.0 + exp((t.kp * (1.0 / t.mu + (grid + t.vct) / sqrt(t.kvb + v * v))).coerceAtMost(700.0)))
            2.0 * e.pow(t.ex) / t.kg1
        }

        /** 10 mA, 3 V pinch-off: an ordinary small-signal JFET. */
        private fun fet(gate: Double, drain: Double): Double {
            val over = (gate + 3.0).coerceAtLeast(0.0)
            val v = drain.coerceAtLeast(0.0)
            return 0.010 / 9.0 * if (v < over) 2.0 * over * v - v * v else over * over
        }

        private fun build(supply: Double, load: Double, bias: Double, push: Float, current: (Double, Double) -> Double): Curve {
            fun plate(signal: Double): Double {
                val raw = signal - bias
                // Past 0 V the grid draws current and the source in front can hardly push it further
                val knee = 0.1
                val grid = raw - 0.9 * knee * ln(1.0 + exp(raw / knee))
                var low = 0.0
                var high = supply
                repeat(50) {
                    val mid = (low + high) / 2
                    if (mid + load * current(grid, mid) > supply) high = mid else low = mid
                }
                return (low + high) / 2
            }
            val rest = plate(0.0)
            // The stage turns the wave upside down; the sign is put back so that mixing with the original adds up
            val table = FloatArray(SIZE) { (rest - plate((it.toDouble() / (SIZE - 1) * 2 - 1) * RANGE * bias)).toFloat() }
            val h = bias * 0.01
            return Curve(table, abs((plate(-h) - plate(h)) / (2 * h)).toFloat(), bias.toFloat(), push)
        }
    }
}
