/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.viper.dsp

import kotlin.math.pow

/**
 * Adds overtones of a band in a fixed proportion to it, however loud the music is. The band is brought to full
 * level by its own envelope, shaped by Chebyshev polynomials (each makes exactly one overtone of a pure tone)
 * and brought back.
 */
private class Overtones(attack: Float, release: Float) {
    private val envelope = Envelope(attack, release)
    private val weights = FloatArray(6) // index = overtone number, 2..5 used

    fun configure(sampleRate: Int, second: Float, third: Float, fourth: Float = 0f, fifth: Float = 0f) {
        envelope.configure(sampleRate)
        weights[2] = second
        weights[3] = third
        weights[4] = fourth
        weights[5] = fifth
    }

    fun next(x: Float): Float {
        val level = envelope.next(x)
        if (level < 1e-5f) return 0f
        val u = (x / level).coerceIn(-1f, 1f)
        var before = 1f
        var now = u
        var sum = 0f
        for (n in 2..5) {
            val next = 2f * u * now - before
            sum += weights[n] * next
            before = now
            now = next
        }
        return sum * level
    }

    fun reset() = envelope.reset()
}

/** Psychoacoustic Bass: the ear hears a low note from its overtones, even when the speaker cannot play the note. */
class PsychoacousticBass {
    private val split = Crossover(2)
    private val left = Overtones(0.002f, 0.12f)
    private val right = Overtones(0.002f, 0.12f)
    private val keepHigh = BiquadFilter()
    private val keepLow = BiquadFilter()
    private var amount = 0f
    private var original = 1f

    fun configure(sampleRate: Int, cutoffHz: Int, intensity: Float, order: Int, originalLevel: Float) {
        split.configure(sampleRate, cutoffHz)
        val n = order.coerceIn(2, 5)
        fun weight(k: Int) = if (k <= n) 0.8f.pow(k - 2) else 0f
        left.configure(sampleRate, weight(2), weight(3), weight(4), weight(5))
        right.configure(sampleRate, weight(2), weight(3), weight(4), weight(5))
        keepHigh.configure(BiquadFilter.Type.HIGH_PASS, sampleRate, cutoffHz.toFloat(), BUTTERWORTH)
        keepLow.configure(BiquadFilter.Type.LOW_PASS, sampleRate, cutoffHz * 6f, BUTTERWORTH)
        amount = intensity.coerceIn(0f, 1f)
        original = originalLevel.coerceIn(0f, 1f)
    }

    fun process(f: Frame) {
        split.process(f.left, f.right)
        val l = keepLow.processLeft(keepHigh.processLeft(left.next(split.left[0])))
        val r = keepLow.processRight(keepHigh.processRight(right.next(split.right[0])))
        f.left = split.left[1] + split.left[0] * original + l * amount
        f.right = split.right[1] + split.right[0] * original + r * amount
    }

    fun reset() {
        split.reset(); left.reset(); right.reset(); keepHigh.reset(); keepLow.reset()
    }
}

/**
 * Spectrum Extension: new treble made from the treble that is there, for recordings whose top end was cut away.
 * Strength lowers the frequency from which overtones are made, from 8200 Hz to 2200 Hz (ViPER's own range).
 */
class SpectrumExtension {
    private val from = BiquadFilter()
    private val second = BiquadFilter() // what doubles must stay below the highest frequency of the rate
    private val secondAgain = BiquadFilter()
    private val third = BiquadFilter()
    private val keepHigh = BiquadFilter()
    private val leftTwo = Overtones(0.0005f, 0.01f)
    private val rightTwo = Overtones(0.0005f, 0.01f)
    private val leftThree = Overtones(0.0005f, 0.01f)
    private val rightThree = Overtones(0.0005f, 0.01f)
    private var amount = 0f

    fun configure(sampleRate: Int, strength: Float, exciter: Float) {
        val reference = referenceHz(strength)
        from.configure(BiquadFilter.Type.HIGH_PASS, sampleRate, reference, BUTTERWORTH)
        val top = minOf(9_000f, sampleRate * 0.19f)
        second.configure(BiquadFilter.Type.LOW_PASS, sampleRate, top, 0.541f)
        secondAgain.configure(BiquadFilter.Type.LOW_PASS, sampleRate, top, 1.307f)
        third.configure(BiquadFilter.Type.LOW_PASS, sampleRate, minOf(6_500f, sampleRate * 0.14f), BUTTERWORTH)
        keepHigh.configure(BiquadFilter.Type.HIGH_PASS, sampleRate, reference, BUTTERWORTH)
        val thirdShare = ((6_000f - reference) / 4_000f).coerceIn(0f, 0.5f)
        leftTwo.configure(sampleRate, 1f, 0f)
        rightTwo.configure(sampleRate, 1f, 0f)
        leftThree.configure(sampleRate, 0f, thirdShare)
        rightThree.configure(sampleRate, 0f, thirdShare)
        amount = exciter.coerceIn(0f, 1f)
    }

    fun process(f: Frame) {
        val l = from.processLeft(f.left)
        val r = from.processRight(f.right)
        f.left += amount * keepHigh.processLeft(leftTwo.next(secondAgain.processLeft(second.processLeft(l))) + leftThree.next(third.processLeft(l)))
        f.right += amount * keepHigh.processRight(rightTwo.next(secondAgain.processRight(second.processRight(r))) + rightThree.next(third.processRight(r)))
    }

    fun reset() {
        from.reset(); second.reset(); secondAgain.reset(); third.reset(); keepHigh.reset()
        leftTwo.reset(); rightTwo.reset(); leftThree.reset(); rightThree.reset()
    }

    companion object {
        fun referenceHz(strength: Float): Float = 8_200f - 6_000f * strength.coerceIn(0f, 1f)
    }
}

/** AnalogX: a Class-A amplifier. Even overtones that grow with the level, and a top end that closes a little. */
class AnalogStage {
    private val highPass = BiquadFilter()
    private val lowPass = BiquadFilter()
    private val body = BiquadFilter()
    private val dc = DcBlock()
    private var amount = 0f

    fun configure(sampleRate: Int, mode: Int) {
        highPass.configure(BiquadFilter.Type.HIGH_PASS, sampleRate, 240f, 0.717f)
        body.configure(BiquadFilter.Type.PEAKING, sampleRate, 633f, 6.28f, 0.58f)
        val (gain, top) = when (mode) {
            0 -> 0.6f to 19_650f
            1 -> 1.2f to 18_233f
            else -> 2.4f to 16_307f
        }
        amount = gain
        lowPass.configure(BiquadFilter.Type.LOW_PASS, sampleRate, below(top, sampleRate), 0.717f)
        dc.configure(sampleRate)
    }

    private fun shape(x: Float): Float = 0.01f * x + 0.04f * x * x + 0.004f * x * x * x

    fun process(f: Frame) {
        val l = dc.left(shape(highPass.processLeft(f.left)))
        val r = dc.right(shape(highPass.processRight(f.right)))
        f.left = body.processLeft(lowPass.processLeft(f.left + amount * l))
        f.right = body.processRight(lowPass.processRight(f.right + amount * r))
    }

    fun reset() {
        highPass.reset(); lowPass.reset(); body.reset(); dc.reset()
    }
}

/** ViPER Clarity: three different ways to sharpen the top. At 0 dB every mode leaves the sound as it is. */
class ClarityStage {
    private val shelf = BiquadFilter()
    private val bands = Crossover(3)
    private val before = DelayLine()
    private val beforeRight = DelayLine()
    private var mode = 1
    private var extra = 0f
    private var tick = 1f

    fun configure(sampleRate: Int, mode: Int, gainDb: Float) {
        this.mode = mode
        extra = dbToGain(gainDb.coerceAtLeast(0f)) - 1f
        tick = sampleRate / 44_100f
        before.ensure(tick.toInt() + 2)
        beforeRight.ensure(tick.toInt() + 2)
        shelf.configure(BiquadFilter.Type.HIGH_SHELF, sampleRate, 8_250f, BUTTERWORTH, gainDb.coerceAtLeast(0f))
        bands.configure(sampleRate, 120, 1_200)
    }

    fun process(f: Frame) {
        when (mode) {
            0 -> { // Natural: adds the change from one 44.1 kHz sample to the next, which is what edges are made of
                before.write(f.left)
                beforeRight.write(f.right)
                f.left += extra * (f.left - before.read(tick))
                f.right += extra * (f.right - beforeRight.read(tick))
            }
            1 -> { // OZone+: a smooth treble shelf at 8250 Hz
                f.left = shelf.processLeft(f.left)
                f.right = shelf.processRight(f.right)
            }
            else -> { // XHiFi: mids and highs up, lows in place. ViPER also delays the lows; that cancels the crossover region
                bands.process(f.left, f.right)
                val gain = 1f + extra
                val top = gain * (1f + 0.2f * extra.coerceIn(0f, 1f))
                f.left = bands.left[0] + bands.left[1] * gain + bands.left[2] * top
                f.right = bands.right[0] + bands.right[1] * gain + bands.right[2] * top
            }
        }
    }

    fun reset() {
        shelf.reset(); bands.reset(); before.reset(); beforeRight.reset()
    }
}
