/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.viper.dsp

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sqrt

/** ViPER Bass: three kinds of extra bass. [gainDb] is what the deepest notes gain in every mode. */
class BassStage {
    private val shelf = BiquadFilter()
    private val low = BiquadFilter()
    private val deep = BiquadFilter()
    private val punch = BiquadFilter()
    private val waitL = DelayLine()
    private val waitR = DelayLine()
    private var mode = 0
    private var extra = 0f
    private var late = 0f
    private var fade = 1f
    private var fadeStep = 1f

    fun configure(sampleRate: Int, mode: Int, frequencyHz: Int, gainDb: Float, fadeIn: Boolean) {
        val f = frequencyHz.toFloat().coerceIn(20f, 250f)
        val g = gainDb.coerceAtLeast(0f)
        extra = dbToGain(g) - 1f
        // Above the chosen frequency on purpose, so that the frequency itself still gets most of the gain
        shelf.configure(BiquadFilter.Type.LOW_SHELF, sampleRate, f * 1.6f, 0.6f, g)
        low.configure(BiquadFilter.Type.LOW_PASS, sampleRate, f, LOW_Q)
        deep.configure(BiquadFilter.Type.PEAKING, sampleRate, f * 44f / 60f, 0.75f, g)
        punch.configure(BiquadFilter.Type.PEAKING, sampleRate, f * 80f / 60f, 0.9f, g * 0.4f)
        waitL.ensure((sampleRate * 0.02f).toInt())
        waitR.ensure((sampleRate * 0.02f).toInt())
        // How late the filtered bass is: the original waits as long, so that both push in the same direction
        late = (sampleRate / (2.0 * PI * f * LOW_Q)).toFloat().coerceAtMost(sampleRate * 0.02f)
        fadeStep = if (fadeIn) 1f / (0.3f * sampleRate) else 1f
        this.mode = mode
    }

    fun process(f: Frame) {
        if (fade < 1f) fade = minOf(1f, fade + fadeStep)
        val l = f.left
        val r = f.right
        when (mode) {
            0 -> { // Natural: everything below the frequency, evenly
                val bl = shelf.processLeft(l)
                val br = shelf.processRight(r)
                f.set(l + (bl - l) * fade, r + (br - r) * fade)
            }
            1 -> { // Pure Bass+: the bass alone is added, on time
                waitL.write(l)
                waitR.write(r)
                f.set(waitL.read(late) + low.processLeft(l) * extra * fade, waitR.read(late) + low.processRight(r) * extra * fade)
            }
            else -> { // Subwoofer: deep bass with some punch above it
                val bl = punch.processLeft(deep.processLeft(l))
                val br = punch.processRight(deep.processRight(r))
                f.set(l + (bl - l) * fade, r + (br - r) * fade)
            }
        }
    }

    fun reset() {
        shelf.reset(); low.reset(); deep.reset(); punch.reset(); waitL.reset(); waitR.reset()
        fade = 0f
    }

    private companion object {
        const val LOW_Q = 0.53f
    }
}

/**
 * Dynamic System: bass tuned to the kind of headphone. Each kind has its own range that is raised most, and its
 * own shares for what lies below and above it; the numbers are those of ViPER's official control panel. ViPER
 * splits and adds the bands, which cancels some notes by up to 8 dB; here filters in a row give the same shape
 * without holes.
 */
class DynamicSystem {
    class Headphone(val xLow: Int, val xHigh: Int, val yLow: Int, val yHigh: Int, val above: Float, val below: Float)

    private val middle = BiquadFilter()
    private val lower = BiquadFilter()
    private val upper = BiquadFilter()

    fun configure(sampleRate: Int, device: Int, strength: Float) {
        val h = HEADPHONES[device.coerceIn(0, HEADPHONES.size - 1)]
        val most = 12f * strength.coerceIn(0f, 1f)
        fun share(part: Float) = 20f * log10(1f + (dbToGain(most) - 1f) * part)
        val centre = sqrt(h.yLow.toFloat() * h.yHigh)
        middle.configure(BiquadFilter.Type.PEAKING, sampleRate, centre, (centre / (h.yHigh - h.yLow)).coerceIn(0.6f, 1.8f), most)
        lower.configure(BiquadFilter.Type.LOW_SHELF, sampleRate, h.yLow * 0.8f, BUTTERWORTH, share(h.below))
        val end = maxOf(h.xLow.toFloat(), h.yHigh * 1.5f)
        upper.configure(BiquadFilter.Type.PEAKING, sampleRate, sqrt(h.yHigh * end), 0.6f, share(h.above))
    }

    fun process(f: Frame) {
        f.left = upper.processLeft(lower.processLeft(middle.processLeft(f.left)))
        f.right = upper.processRight(lower.processRight(middle.processRight(f.right)))
    }

    fun reset() {
        middle.reset(); lower.reset(); upper.reset()
    }

    companion object {
        /** The first five answer the settings saved by earlier versions. */
        val HEADPHONES = listOf(
            Headphone(100, 5600, 40, 80, .50f, .50f), // common earphone
            Headphone(180, 5800, 55, 80, .10f, .70f), // high-end headphone
            Headphone(1200, 6200, 50, 90, .15f, .10f), // Apple earphone
            Headphone(140, 6200, 40, 60, .10f, .80f), // extreme headphone
            Headphone(300, 5600, 60, 105, .10f, .50f), // common headphone
            Headphone(600, 5400, 60, 105, .10f, .20f), // low-end headphone
            Headphone(1000, 6200, 50, 90, .30f, .10f), // Monster earphone
            Headphone(1200, 6200, 50, 100, .10f, .50f), // Philips earphone
            Headphone(1200, 6200, 60, 100, .0f, .30f), // Philips SHP2000
            Headphone(1200, 6200, 40, 80, .0f, .30f) // Philips SHP9000
        )
    }
}

/** Speaker correction: keeps what a phone speaker cannot play away from it and fills its thin lower mids. */
class SpeakerStage {
    private val highPass = BiquadFilter()
    private val lowPass = BiquadFilter()
    private val body = BiquadFilter()

    fun configure(sampleRate: Int) {
        highPass.configure(BiquadFilter.Type.HIGH_PASS, sampleRate, 80f, 1f)
        lowPass.configure(BiquadFilter.Type.LOW_PASS, sampleRate, 13_500f, BUTTERWORTH)
        body.configure(BiquadFilter.Type.PEAKING, sampleRate, 420f, 1f, 3f)
    }

    fun process(f: Frame) {
        f.left = body.processLeft(lowPass.processLeft(highPass.processLeft(f.left)))
        f.right = body.processRight(lowPass.processRight(highPass.processRight(f.right)))
    }

    fun reset() {
        highPass.reset(); lowPass.reset(); body.reset()
    }
}
