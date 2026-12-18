/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.viper.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow

/** One stereo frame on its way through the effects. */
class Frame {
    @JvmField var left = 0f
    @JvmField var right = 0f

    fun set(l: Float, r: Float) {
        left = l
        right = r
    }
}

internal const val BUTTERWORTH = 0.70710678f

/** Share of the way a value moves towards its target per frame, to get there with this time constant. */
internal fun stepFor(seconds: Float, sampleRate: Int): Float = 1f - exp(-1f / (seconds * sampleRate))

internal fun dbToGain(db: Float): Float = 10f.pow(db / 20f)

/** Highest frequency a filter is asked for, safely inside what the rate can carry. */
internal fun below(frequency: Float, sampleRate: Int): Float = minOf(frequency, sampleRate * 0.45f)

/** Follows the peaks of a signal: up quickly, down slowly, so that single bass waves are not followed. */
internal class Envelope(private val attack: Float, private val release: Float) {
    private var up = 0f
    private var down = 0f
    @JvmField var value = 0f

    fun configure(sampleRate: Int) {
        up = stepFor(attack, sampleRate)
        down = stepFor(release, sampleRate)
    }

    fun next(x: Float): Float {
        val level = abs(x)
        value += (level - value) * if (level > value) up else down
        return value
    }

    fun reset() {
        value = 0f
    }
}

/** A delay line for one channel. Grows only when it has to, so changing a setting does not allocate while playing. */
internal class DelayLine {
    @Volatile private var data = FloatArray(1)
    private var at = 0

    fun ensure(frames: Int) {
        if (data.size < frames + 2) data = FloatArray(frames + 2)
    }

    fun write(x: Float) {
        val d = data
        at = if (at + 1 >= d.size) 0 else at + 1
        d[at] = x
    }

    /** The sample written [frames] writes ago, 0 being the newest. */
    fun read(frames: Int): Float {
        val d = data
        var i = minOf(at, d.size - 1) - frames.coerceIn(0, d.size - 1)
        if (i < 0) i += d.size
        return d[i]
    }

    fun read(frames: Float): Float {
        val whole = frames.toInt()
        val part = frames - whole
        return read(whole) * (1f - part) + read(whole + 1) * part
    }

    fun reset() {
        data.fill(0f)
    }
}

/** Removes the standing offset that uneven distortion leaves behind. */
internal class DcBlock {
    private var keep = 0.0
    private var xL = 0.0
    private var yL = 0.0
    private var xR = 0.0
    private var yR = 0.0

    fun configure(sampleRate: Int) {
        keep = exp(-2.0 * PI * 10.0 / sampleRate)
    }

    fun left(x: Float): Float {
        yL = x - xL + keep * yL
        xL = x.toDouble()
        return yL.toFloat()
    }

    fun right(x: Float): Float {
        yR = x - xR + keep * yR
        xR = x.toDouble()
        return yR.toFloat()
    }

    fun reset() {
        xL = 0.0; yL = 0.0; xR = 0.0; yR = 0.0
    }
}

internal fun loudest(f: Frame): Float = max(abs(f.left), abs(f.right))
