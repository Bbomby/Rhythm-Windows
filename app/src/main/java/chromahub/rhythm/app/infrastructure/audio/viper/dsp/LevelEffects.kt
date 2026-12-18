/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.viper.dsp

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Playback Gain Control: brings quiet and loud songs closer together. It listens around 2200 Hz, where the ear is
 * most sensitive, so a heavy bass line does not turn the song down. Strength is how much of the difference to
 * ViPER's reference level is evened out: a third, a half or three quarters.
 */
class AutoGain {
    private val listen = BiquadFilter()
    private val peak = Envelope(0.0005f, 0.5f)
    private var power = 0f
    private var heard = 0f
    private var gain = 1f
    private var share = 0.5f
    private var most = 1f
    private var ceiling = 1f
    private var powerStep = 0f
    private var upStep = 0f
    private var downStep = 0f

    fun configure(sampleRate: Int, strength: Int, maxGainDb: Float, ceilingDb: Float) {
        listen.configure(BiquadFilter.Type.BAND_PASS, sampleRate, 2_200f, 0.33f)
        peak.configure(sampleRate)
        share = when (strength) {
            1 -> 1f / 3f
            3 -> 0.75f
            else -> 0.5f
        }
        most = dbToGain(maxGainDb.coerceAtLeast(0f))
        ceiling = dbToGain(ceilingDb)
        powerStep = stepFor(0.8f, sampleRate)
        upStep = stepFor(1.5f, sampleRate)
        downStep = stepFor(0.15f, sampleRate)
    }

    fun process(f: Frame) {
        val l = listen.processLeft(f.left) * 0.33f
        val r = listen.processRight(f.right) * 0.33f
        val now = max(l * l, r * r)
        // At the start the average counts what has been heard so far, so the first seconds are not guessed
        heard = min(heard + 1f, 1e7f)
        power += (now - power) * max(powerStep, 1f / heard)
        val top = peak.next(loudest(f))
        val off = if (power > 1e-8f) (10f * log10(power) + 23f).coerceIn(-60f, 30f) else 0f
        val want = min(dbToGain(-off * share).coerceIn(0.1f, most), ceiling / max(top, 1e-4f))
        gain += (want - gain) * if (want > gain) upStep else downStep
        f.left *= gain
        f.right *= gain
    }

    fun reset() {
        listen.reset(); peak.reset()
        power = 0f; heard = 0f; gain = 1f
    }
}

/** Loudness target, measured like ITU-R BS.1770: treble slightly up, deepest bass out, both channels added. */
class LoudnessTarget {
    private val shelf = BiquadFilter()
    private val highPass = BiquadFilter()
    private var power = 0f
    private var heard = 0f
    private var gain = 1f
    private var target = -14f
    private var most = 6f
    private var step = 0f
    private var gainStep = 0f

    fun configure(sampleRate: Int, targetLufs: Float, maxGainDb: Float, speed: Int) {
        shelf.configure(BiquadFilter.Type.HIGH_SHELF, sampleRate, 1_682f, BUTTERWORTH, 4f)
        highPass.configure(BiquadFilter.Type.HIGH_PASS, sampleRate, 38f, 0.5f)
        target = targetLufs.coerceIn(-30f, -6f)
        most = maxGainDb.coerceIn(0f, 15f)
        step = stepFor(when (speed) { 0 -> 8f; 2 -> 1f; else -> 3f }, sampleRate)
        gainStep = stepFor(0.05f, sampleRate)
    }

    fun process(f: Frame) {
        val l = highPass.processLeft(shelf.processLeft(f.left))
        val r = highPass.processRight(shelf.processRight(f.right))
        val now = l * l + r * r
        if (now > 1e-8f || power > 0f) {
            heard = min(heard + 1f, 1e8f)
            power += (now - power) * max(step, 1f / heard)
        }
        val lufs = 10f * log10(max(power, 1e-9f)) - 0.691f
        // Below -60 it is a pause and not a quiet song: the gain stays where it is
        if (lufs > -60f) gain += (dbToGain((target - lufs).coerceIn(-24f, most)) - gain) * gainStep
        f.left *= gain
        f.right *= gain
    }

    fun reset() {
        shelf.reset(); highPass.reset()
        power = 0f; heard = 0f; gain = 1f
    }
}

/** Dynamic EQ: each band is boosted or cut only while that band is loud. Below its threshold nothing changes. */
class DynamicEqualizer(private val count: Int = 3) {
    private val bands = Array(count) { BiquadFilter() }
    private val levels = Array(count) { Envelope(0.010f, 0.100f) }
    private val change = FloatArray(count)
    private val threshold = FloatArray(count)

    fun configure(sampleRate: Int, band: Int, frequencyHz: Int, gainDb: Float, thresholdDb: Float) {
        bands[band].configure(BiquadFilter.Type.BAND_PASS, sampleRate, below(frequencyHz.toFloat(), sampleRate), 1f)
        levels[band].configure(sampleRate)
        change[band] = dbToGain(gainDb) - 1f
        threshold[band] = dbToGain(thresholdDb)
    }

    fun process(f: Frame) {
        val l = f.left
        val r = f.right
        var addL = 0f
        var addR = 0f
        for (b in 0 until count) {
            val bl = bands[b].processLeft(l)
            val br = bands[b].processRight(r)
            val level = levels[b].next(max(kotlin.math.abs(bl), kotlin.math.abs(br)))
            // Comes in over the 6 dB above the threshold
            val amount = (level / threshold[b] - 1f).coerceIn(0f, 1f)
            addL += bl * change[b] * amount
            addR += br * change[b] * amount
        }
        f.set(l + addL, r + addR)
    }

    fun reset() {
        for (b in bands) b.reset()
        for (e in levels) e.reset()
    }
}
