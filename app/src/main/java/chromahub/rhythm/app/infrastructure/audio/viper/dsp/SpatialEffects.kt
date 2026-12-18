/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.viper.dsp

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

/** Field Surround: wider sides, a centre of its own level, and short crossed echoes that give depth. */
class FieldSurround {
    private val lateL = DelayLine()
    private val lateR = DelayLine()
    private var framesL = 1
    private var framesR = 1
    private var echo = 0f
    private var flip = 1f
    private var centre = 1f
    private var side = 1f

    /** [depth] 0..1; from the middle up the echoes turn diffuse. */
    fun configure(sampleRate: Int, widening: Float, midImage: Float, depth: Float) {
        framesL = (sampleRate * 0.020f).toInt()
        framesR = (sampleRate * 0.014f).toInt()
        lateL.ensure(framesL)
        lateR.ensure(framesR)
        val d = depth.coerceIn(0f, 1f)
        echo = if (d <= 0f) 0f else dbToGain(d * 10f - 15f) * (d * 10f).coerceAtMost(1f)
        flip = if (d >= 0.5f) -1f else 1f
        val wide = 1f + 2f * widening.coerceIn(0f, 1f)
        val level = 2f / (wide + 1f) // centre and sides together keep the loudness
        centre = level * midImage
        side = level * wide
    }

    fun process(f: Frame) {
        var l = f.left
        var r = f.right
        if (echo > 0f) {
            val fromR = lateR.read(framesR - 1)
            val fromL = lateL.read(framesL - 1)
            val addL = echo * fromL
            val addR = echo * flip * fromR
            lateL.write(l + addR)
            lateR.write(r + addL)
            l += addL
            r += addR
        }
        val m = (l + r) * 0.5f * centre
        val s = (l - r) * 0.5f * side
        f.set(m + s, m - s)
    }

    fun reset() {
        lateL.reset(); lateR.reset()
    }
}

/** Differential Surround: one ear hears the music a few milliseconds later (Haas effect). */
class DifferentialSurround {
    private val late = DelayLine()
    private val soften = BiquadFilter()
    private var frames = 1
    private var mix = 1f
    private var leftLate = false
    private var softened = false

    fun configure(sampleRate: Int, delayMs: Float, leftLate: Boolean, mix: Float, lowPassHz: Int) {
        frames = (sampleRate * delayMs.coerceIn(0f, 25f) / 1000f).toInt()
        late.ensure((sampleRate * 0.025f).toInt())
        this.mix = mix.coerceIn(0f, 1f)
        this.leftLate = leftLate
        softened = lowPassHz >= 500
        soften.configure(BiquadFilter.Type.LOW_PASS, sampleRate, below(lowPassHz.coerceAtLeast(500).toFloat(), sampleRate), BUTTERWORTH)
    }

    fun process(f: Frame) {
        val dry = if (leftLate) f.left else f.right
        late.write(dry)
        var wet = late.read(frames)
        if (softened) wet = soften.processLeft(wet)
        val out = dry + (wet - dry) * mix
        if (leftLate) f.left = out else f.right = out
    }

    fun reset() {
        late.reset(); soften.reset()
    }
}

/**
 * Cure: lets each ear hear a little of the other side's lows, as with loudspeakers. Formulas of the
 * Bauer stereophonic-to-binaural filter (bs2b.sourceforge.net) with ViPER's three settings.
 */
class Crossfeed {
    private var lowGain = 0.0
    private var lowKeep = 0.0
    private var highNow = 1.0
    private var highBefore = 0.0
    private var highKeep = 0.0
    private var level = 1.0
    private var lowL = 0.0
    private var lowR = 0.0
    private var highL = 0.0
    private var highR = 0.0
    private var inL = 0.0
    private var inR = 0.0

    fun configure(sampleRate: Int, preset: Int) {
        val (cutoff, feed) = when (preset) {
            0 -> 650.0 to 9.5 // a larger number lets less through
            1 -> 700.0 to 6.0
            else -> 700.0 to 4.5
        }
        val lowDb = feed * -5.0 / 6.0 - 3.0
        val low = 10.0.pow(lowDb / 20.0)
        val high = 1.0 - 10.0.pow((feed / 6.0 - 3.0) / 20.0)
        val highHz = cutoff * 2.0.pow((lowDb - 20.0 * log10(high)) / 12.0)
        val a = exp(-2.0 * PI * cutoff / sampleRate)
        lowKeep = a
        lowGain = low * (1.0 - a)
        val b = exp(-2.0 * PI * highHz / sampleRate)
        highKeep = b
        highNow = 1.0 - high * (1.0 - b)
        highBefore = -b
        level = 1.0 / (1.0 - high + low)
    }

    fun process(f: Frame) {
        val l = f.left.toDouble()
        val r = f.right.toDouble()
        lowL = lowGain * l + lowKeep * lowL
        lowR = lowGain * r + lowKeep * lowR
        highL = highNow * l + highBefore * inL + highKeep * highL
        highR = highNow * r + highBefore * inR + highKeep * highR
        inL = l
        inR = r
        f.set(((highL + lowR) * level).toFloat(), ((highR + lowL) * level).toFloat())
    }

    fun reset() {
        lowL = 0.0; lowR = 0.0; highL = 0.0; highR = 0.0; inL = 0.0; inR = 0.0
    }
}

/**
 * Headphone Surround: two loudspeakers in front of the listener. The far ear hears each speaker later and duller
 * because the head is in between; VHS+ adds the first reflections of a room, which move the sound out of the head.
 * A simple model of a head, not ViPER's measured one.
 */
class HeadphoneSurround {
    private val lineL = DelayLine()
    private val lineR = DelayLine()
    private val shadow = BiquadFilter()
    private val walls = BiquadFilter()
    private var far = 0f
    private var level = 1f
    private var room = false
    private val sameAt = FloatArray(SAME_MS.size)
    private val crossAt = FloatArray(CROSS_MS.size)

    fun configure(sampleRate: Int, quality: Int) {
        far = sampleRate * 0.00026f // 30 degrees, 17.5 cm between the ears
        room = quality > 0
        lineL.ensure((sampleRate * 0.03f).toInt())
        lineR.ensure((sampleRate * 0.03f).toInt())
        shadow.configure(BiquadFilter.Type.HIGH_SHELF, sampleRate, 1_500f, 0.5f, -14f)
        walls.configure(BiquadFilter.Type.LOW_PASS, sampleRate, 5_000f, 0.5f)
        for (i in SAME_MS.indices) sameAt[i] = SAME_MS[i] * sampleRate / 1000f
        for (i in CROSS_MS.indices) crossAt[i] = CROSS_MS[i] * sampleRate / 1000f
        level = if (room) 0.72f else 0.78f
    }

    fun process(f: Frame) {
        lineL.write(f.left)
        lineR.write(f.right)
        var l = f.left + FAR * shadow.processLeft(lineR.read(far))
        var r = f.right + FAR * shadow.processRight(lineL.read(far))
        if (room) {
            var a = 0f
            var b = 0f
            for (i in sameAt.indices) {
                val t = sameAt[i].toInt()
                a += SAME[i] * lineL.read(t)
                b += SAME[i] * lineR.read(t)
            }
            for (i in crossAt.indices) {
                val t = crossAt[i].toInt()
                a += CROSS[i] * lineR.read(t)
                b += CROSS[i] * lineL.read(t)
            }
            l += walls.processLeft(a)
            r += walls.processRight(b)
        }
        f.set(l * level, r * level)
    }

    fun reset() {
        lineL.reset(); lineR.reset(); shadow.reset(); walls.reset()
    }

    private companion object {
        const val FAR = 0.55f
        val SAME_MS = floatArrayOf(6.1f, 11.3f, 17.9f)
        val SAME = floatArrayOf(0.17f, 0.11f, 0.08f)
        val CROSS_MS = floatArrayOf(8.7f, 14.2f, 22.7f)
        val CROSS = floatArrayOf(0.15f, 0.10f, 0.06f)
    }
}

/** Reverberation: the public-domain Freeverb design ViPER uses, with the same room at every sample rate. */
class RoomReverb {
    private class Lines(val sampleRate: Int) {
        private fun lines(sizes: IntArray, spread: Int) =
            Array(sizes.size) { FloatArray(((sizes[it] + spread).toLong() * sampleRate / 44_100L).toInt().coerceAtLeast(1)) }

        val combs = arrayOf(lines(COMBS, 0), lines(COMBS, SPREAD))
        val passes = arrayOf(lines(PASSES, 0), lines(PASSES, SPREAD))
        val combAt = Array(2) { IntArray(COMBS.size) }
        val passAt = Array(2) { IntArray(PASSES.size) }
        val soft = Array(2) { FloatArray(COMBS.size) }

        fun clear() {
            for (side in combs) for (line in side) line.fill(0f)
            for (side in passes) for (line in side) line.fill(0f)
            for (side in soft) side.fill(0f)
        }
    }

    @Volatile private var lines = Lines(44_100)
    private var feedback = 0.5f
    private var damp = 0f
    private var own = 0f
    private var other = 0f
    private var dry = 1f

    fun configure(sampleRate: Int, room: Float, width: Float, damp: Float, wet: Float, dry: Float) {
        if (lines.sampleRate != sampleRate) lines = Lines(sampleRate)
        feedback = 0.7f + 0.28f * room.coerceIn(0f, 1f)
        this.damp = (0.4f * damp.coerceIn(0f, 1f)).pow(44_100f / sampleRate)
        val w = 3f * wet.coerceIn(0f, 1f)
        own = w * (width.coerceIn(0f, 1f) / 2f + 0.5f)
        other = w * (1f - width.coerceIn(0f, 1f)) / 2f
        this.dry = dry.coerceIn(0f, 1f)
    }

    fun process(f: Frame) {
        val s = lines
        val input = (f.left + f.right) * 0.015f
        val l = side(s, 0, input)
        val r = side(s, 1, input)
        f.set(l * own + r * other + f.left * dry, r * own + l * other + f.right * dry)
    }

    private fun side(s: Lines, channel: Int, input: Float): Float {
        var sum = 0f
        val at = s.combAt[channel]
        val soft = s.soft[channel]
        for (i in COMBS.indices) {
            val line = s.combs[channel][i]
            val out = line[at[i]]
            soft[i] = out * (1f - damp) + soft[i] * damp
            line[at[i]] = input + soft[i] * feedback
            at[i] = if (at[i] + 1 >= line.size) 0 else at[i] + 1
            sum += out
        }
        val pass = s.passAt[channel]
        for (i in PASSES.indices) {
            val line = s.passes[channel][i]
            val out = line[pass[i]]
            line[pass[i]] = sum + out * 0.5f
            pass[i] = if (pass[i] + 1 >= line.size) 0 else pass[i] + 1
            sum = out - sum
        }
        return sum
    }

    fun reset() = lines.clear()

    private companion object {
        const val SPREAD = 23
        val COMBS = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        val PASSES = intArrayOf(556, 441, 341, 225)
    }
}
