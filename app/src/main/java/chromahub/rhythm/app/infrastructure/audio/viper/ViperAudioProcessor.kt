/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.viper

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import chromahub.rhythm.app.infrastructure.audio.RhythmAudioProcessor
import chromahub.rhythm.app.infrastructure.audio.viper.dsp.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.*

/**
 * ViPER4Android DSP Engine for Rhythm.
 * Executes all ViPER4Android audio enhancement algorithms natively inside ExoPlayer's
 * real-time PCM pipeline without requiring root or system drivers.
 */
@OptIn(UnstableApi::class)
class ViperAudioProcessor : RhythmAudioProcessor() {

    companion object {
        private const val TAG = "ViperAudioProcessor"

        private val _globalTelemetry = MutableStateFlow(ViperEngineTelemetry())
        val globalTelemetry: StateFlow<ViperEngineTelemetry> = _globalTelemetry.asStateFlow()

        fun countActiveEffects(cfg: ViperMasterConfig): Int {
            var count = 0
            if (cfg.playbackGain.enabled) count++
            if (cfg.fetCompressor.enabled) count++
            if (cfg.fireEqualizer.enabled) count++
            if (cfg.viperDdc.enabled) count++
            if (cfg.viperBass.enabled) count++
            if (cfg.bassMono.enabled) count++
            if (cfg.psychoacousticBass.enabled) count++
            if (cfg.spectrumExtension.enabled) count++
            if (cfg.viperClarity.enabled) count++
            if (cfg.tubeSimulator.enabled) count++
            if (cfg.analogX.enabled) count++
            if (cfg.dynamicSystem.enabled) count++
            if (cfg.convolver.enabled) count++
            if (cfg.fieldSurround.enabled) count++
            if (cfg.diffSurround.enabled) count++
            if (cfg.headphoneSurround.enabled) count++
            if (cfg.stereoImager.enabled) count++
            if (cfg.cureCrossfeed.enabled) count++
            if (cfg.reverberation.enabled) count++
            if (cfg.speakerOpt.enabled) count++
            if (cfg.dynamicEq.enabled) count++
            if (cfg.lufs.enabled) count++
            if (cfg.multibandCompressor.enabled) count++
            if (cfg.masterGate.limiterEnabled) count++
            return count
        }
    }

    // Dynamic synchronization parent for ExoPlayer A/B crossfading
    @Volatile
    private var parentProcessor: ViperAudioProcessor? = null

    @Volatile
    private var config: ViperMasterConfig = ViperMasterConfig()

    // Transient bypass (e.g., Bit-Perfect routing mode) without overwriting saved user config
    @Volatile
    private var forcedBypass: Boolean = false

    // Telemetry flow for the live Audio Engine Status Dialog
    private val _telemetry = MutableStateFlow(ViperEngineTelemetry())
    val telemetry: StateFlow<ViperEngineTelemetry> = _telemetry.asStateFlow()

    // DSP Stages & Filters
    private val convolver = FastConvolver()

    // FireEqualizer 10-band filter bank
    private val fireEqFilters = Array(10) { BiquadFilter() }

    private val bassMono = Crossover(2)
    private val mbCrossover = Crossover(5)
    private val imagerCrossover = Crossover(3)
    private val masterLimiter = PeakLimiter()
    private val mbEnvelopes = FloatArray(5)
    private var fetEnvelope = 0.0f

    private val autoGain = AutoGain()
    private val headphoneCorrection = HeadphoneCorrection()
    private val bass = BassStage()
    private val psychoBass = PsychoacousticBass()
    private val spectrum = SpectrumExtension()
    private val clarity = ClarityStage()
    private val tube = TubeStage()
    private val analog = AnalogStage()
    private val dynamicSystem = DynamicSystem()
    private val fieldSurround = FieldSurround()
    private val diffSurround = DifferentialSurround()
    private val crossfeed = Crossfeed()
    private val reverb = RoomReverb()
    private val speaker = SpeakerStage()
    private val dynamicEq = DynamicEqualizer()
    private val headphoneSurround = HeadphoneSurround()
    private val loudness = LoudnessTarget()

    /** A stage that was off still holds the sound from when it was last on: it starts empty. */
    private inner class Switch(val on: (ViperMasterConfig) -> Boolean, val clear: () -> Unit) {
        var was = false
        fun check(cfg: ViperMasterConfig) {
            val now = on(cfg)
            if (now && !was) clear()
            was = now
        }
    }

    private val switches = arrayOf(
        Switch({ it.playbackGain.enabled }, autoGain::reset),
        Switch({ it.viperDdc.enabled }, headphoneCorrection::reset),
        Switch({ it.viperBass.enabled }, bass::reset),
        Switch({ it.bassMono.enabled }, bassMono::reset),
        Switch({ it.psychoacousticBass.enabled }, psychoBass::reset),
        Switch({ it.spectrumExtension.enabled }, spectrum::reset),
        Switch({ it.viperClarity.enabled }, clarity::reset),
        Switch({ it.tubeSimulator.enabled }, tube::reset),
        Switch({ it.analogX.enabled }, analog::reset),
        Switch({ it.dynamicSystem.enabled }, dynamicSystem::reset),
        Switch({ it.fieldSurround.enabled }, fieldSurround::reset),
        Switch({ it.diffSurround.enabled }, diffSurround::reset),
        Switch({ it.stereoImager.enabled }, imagerCrossover::reset),
        Switch({ it.cureCrossfeed.enabled }, crossfeed::reset),
        Switch({ it.reverberation.enabled }, reverb::reset),
        Switch({ it.speakerOpt.enabled }, speaker::reset),
        Switch({ it.dynamicEq.enabled }, dynamicEq::reset),
        Switch({ it.multibandCompressor.enabled }, mbCrossover::reset),
        Switch({ it.headphoneSurround.enabled }, headphoneSurround::reset),
        Switch({ it.lufs.enabled }, loudness::reset),
    )

    private val frame = Frame()
    private var telemetryUpdateCounter = 0

    // Dynamic list of child processors registered to this parent
    private val childProcessors = java.util.concurrent.CopyOnWriteArrayList<ViperAudioProcessor>()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var lastAppliedConfig: ViperMasterConfig? = null

    @Volatile
    private var lastAppliedSampleRate: Int = 0

    fun setApplicationContext(context: Context) {
        val appCtx = context.applicationContext
        this.appContext = appCtx
        for (child in childProcessors) {
            child.setApplicationContext(appCtx)
        }
    }

    fun setParent(parent: ViperAudioProcessor?) {
        this.parentProcessor?.childProcessors?.remove(this)
        this.parentProcessor = parent
        parent?.childProcessors?.add(this)
        if (parent != null) {
            (parent.appContext ?: parentProcessor?.appContext)?.let { setApplicationContext(it) }
            updateConfig(parent.getConfig())
            setForcedBypass(parent.isForcedBypassed())
        }
    }

    fun setForcedBypass(bypass: Boolean) {
        this.forcedBypass = bypass
        if (bypass) {
            resetDspStates()
        }
        for (child in childProcessors) {
            child.setForcedBypass(bypass)
        }
    }

    fun isForcedBypassed(): Boolean = forcedBypass || (parentProcessor?.isForcedBypassed() == true)

    fun updateConfig(newConfig: ViperMasterConfig) {
        this.config = newConfig
        reconfigureFilters()
        lastAppliedConfig = newConfig
        lastAppliedSampleRate = sampleRate
        _globalTelemetry.value = _globalTelemetry.value.copy(
            currentDevice = newConfig.activeOutputDevice,
            activeEffectsCount = countActiveEffects(newConfig)
        )
        for (child in childProcessors) {
            child.updateConfig(newConfig)
        }
    }

    fun getConfig(): ViperMasterConfig = parentProcessor?.getConfig() ?: config

    override fun isEnabled(): Boolean {
        if (isForcedBypassed()) return false
        val activeConfig = getConfig()
        return activeConfig.masterEnabled
    }

    override fun needs16BitDither(): Boolean = true

    override fun isBypassed(): Boolean {
        return !isEnabled() || channelCount != 2
    }

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val outputFormat = super.configure(inputAudioFormat)
        reconfigureFilters()
        lastAppliedConfig = getConfig()
        lastAppliedSampleRate = sampleRate
        return outputFormat
    }

    override fun flush() {
        super.flush()
        resetDspStates()
        val cfg = getConfig()
        val telem = ViperEngineTelemetry(
            isProcessing = false,
            sampleRate = sampleRate,
            channelCount = channelCount,
            activeEffectsCount = countActiveEffects(cfg),
            currentDevice = cfg.activeOutputDevice,
            peakOutputL = 0.0f,
            peakOutputR = 0.0f
        )
        _telemetry.value = telem
        _globalTelemetry.value = telem
    }

    private fun resetDspStates() {
        convolver.reset()
        for (f in fireEqFilters) f.reset()
        for (stage in switches) stage.clear()
        fetEnvelope = 0.0f
        mbEnvelopes.fill(0f)
        masterLimiter.reset()
    }

    private fun reconfigureFilters() {
        val fs = sampleRate.coerceAtLeast(8000)
        val cfg = getConfig()

        // 1. FireEqualizer (10 Peaking Bands)
        val freqs = FireEqualizerConfig.FREQUENCIES_10
        val bands = cfg.fireEqualizer.bands
        for (i in 0 until min(10, min(freqs.size, bands.size))) {
            val gain = if (cfg.fireEqualizer.enabled) bands[i] else 0.0f
            fireEqFilters[i].configure(BiquadFilter.Type.PEAKING, fs, freqs[i].toFloat(), 1.414f, gain)
        }

        autoGain.configure(fs, cfg.playbackGain.strength, cfg.playbackGain.maxGainDb, cfg.playbackGain.outputThresholdDb)
        headphoneCorrection.configure(fs, cfg.viperDdc.curve(), cfg.viperDdc.vdc)
        bass.configure(fs, cfg.viperBass.mode, cfg.viperBass.frequencyHz, cfg.viperBass.gainDb, cfg.viperBass.antiPop)
        bassMono.configure(fs, cfg.bassMono.frequencyHz)
        psychoBass.configure(fs, cfg.psychoacousticBass.cutoffHz, cfg.psychoacousticBass.intensity, cfg.psychoacousticBass.harmonicOrder, cfg.psychoacousticBass.originalLevel)
        spectrum.configure(fs, cfg.spectrumExtension.strength, cfg.spectrumExtension.exciter)
        clarity.configure(fs, cfg.viperClarity.mode, cfg.viperClarity.gainDb)
        tube.configure(fs, cfg.tubeSimulator.model, cfg.tubeSimulator.drive, cfg.tubeSimulator.mix)
        analog.configure(fs, cfg.analogX.mode)
        dynamicSystem.configure(fs, cfg.dynamicSystem.device, cfg.dynamicSystem.strength)
        fieldSurround.configure(fs, cfg.fieldSurround.widening, cfg.fieldSurround.midImage, cfg.fieldSurround.depthMs / FieldSurroundConfig.MAX_DEPTH)
        diffSurround.configure(fs, cfg.diffSurround.delayMs, cfg.diffSurround.reversePhase, cfg.diffSurround.wetDryMix, cfg.diffSurround.lpCutoffHz)
        imagerCrossover.configure(fs, cfg.stereoImager.lowCrossoverHz, cfg.stereoImager.highCrossoverHz)
        crossfeed.configure(fs, cfg.cureCrossfeed.preset)
        val rev = cfg.reverberation
        reverb.configure(fs, rev.roomSize, rev.width, rev.damp, rev.wet, rev.dry)
        speaker.configure(fs)
        val deq = cfg.dynamicEq
        dynamicEq.configure(fs, 0, deq.band1Freq.coerceIn(30, 400), deq.band1GainDb, deq.thresholdDb)
        dynamicEq.configure(fs, 1, deq.band2Freq.coerceIn(300, 3000), deq.band2GainDb, deq.thresholdDb)
        dynamicEq.configure(fs, 2, deq.band3Freq.coerceIn(3000, 16000), deq.band3GainDb, deq.thresholdDb)
        val mb = cfg.multibandCompressor
        mbCrossover.configure(fs, mb.crossover1, mb.crossover2, mb.crossover3, mb.crossover4)
        headphoneSurround.configure(fs, cfg.headphoneSurround.quality)
        loudness.configure(fs, cfg.lufs.targetLufs, cfg.lufs.maxGainDb, cfg.lufs.speed)
        masterLimiter.configure(fs)

        // 11. Convolver (preset FIR or FFT Overlap-Add custom WAV/IRS impulse)
        convolver.select(
            context = appContext ?: parentProcessor?.appContext,
            irUri = cfg.convolver.irUri,
            preset = cfg.convolver.kernelName,
            sampleRate = fs,
            mix = cfg.convolver.mixPercent
        )
    }

    override fun processSamples(samples: ShortArray, sampleCount: Int) {
        val cfg = getConfig()
        if (!cfg.masterEnabled || channelCount != 2) return
        val doubles = acquireDoubleArray(sampleCount)
        try {
            for (i in 0 until sampleCount) doubles[i] = samples[i].toDouble() / 32768.0
            processDoubleSamples(doubles, sampleCount)
            for (i in 0 until sampleCount) {
                samples[i] = (doubles[i].coerceIn(-1.0, 1.0) * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            }
        } finally {
            releaseDoubleArray(doubles)
        }
    }

    override fun processDoubleSamples(samples: DoubleArray, sampleCount: Int) {
        val cfg = getConfig()
        if (cfg !== lastAppliedConfig && cfg != lastAppliedConfig || sampleRate != lastAppliedSampleRate) {
            reconfigureFilters()
            lastAppliedConfig = cfg
            lastAppliedSampleRate = sampleRate
        }
        if (!cfg.masterEnabled || channelCount != 2) return

        val fs = sampleRate.coerceAtLeast(8000).toFloat()
        val numFrames = sampleCount / 2

        // Precalculate master output volume and pan multipliers
        val masterGainLinear = 10.0f.pow(cfg.masterGate.outputVolumeDb / 20.0f)
        val pan = cfg.masterGate.channelPan.coerceIn(-1.0f, 1.0f)
        val panL = if (pan > 0f) 1.0f - pan else 1.0f
        val panR = if (pan < 0f) 1.0f + pan else 1.0f

        val limiterThresholdLinear = 10.0f.pow(cfg.masterGate.limiterThresholdDb / 20.0f)
        val isLimiterEnabled = cfg.masterGate.limiterEnabled

        // FireEqualizer
        val fireEqEnabled = cfg.fireEqualizer.enabled

        for (stage in switches) stage.check(cfg)
        val f = frame

        // FET Compressor state
        val fetEnabled = cfg.fetCompressor.enabled
        val fetThresh = 10.0f.pow(cfg.fetCompressor.thresholdDb / 20.0f)
        val fetRatio = cfg.fetCompressor.ratio.coerceAtLeast(1.0f)
        val fetMakeup = 10.0f.pow(cfg.fetCompressor.makeupGainDb / 20.0f)
        val fetAttackCoeff = exp(-1.0f / (cfg.fetCompressor.attackMs * 0.001f * fs))
        val fetReleaseCoeff = exp(-1.0f / (cfg.fetCompressor.releaseMs * 0.001f * fs))

        // Convolver
        val convEnabled = cfg.convolver.enabled
        val convCross = cfg.convolver.crossChannel

        // Stereo Imager
        val imagerEnabled = cfg.stereoImager.enabled
        val imLowW = cfg.stereoImager.lowWidth
        val imMidW = cfg.stereoImager.midWidth
        val imHighW = cfg.stereoImager.highWidth

        val mbAttackStep = 1.0f - exp(-1.0f / (0.005f * fs))
        val mbReleaseStep = 1.0f - exp(-1.0f / (0.150f * fs))
        val mbEnabled = cfg.multibandCompressor.enabled
        val mbCfg = cfg.multibandCompressor
        val mbLinearGains = FloatArray(5) { idx ->
            10.0f.pow(mbCfg.gainsDb.getOrElse(idx) { 0f } / 20.0f)
        }
        val mbThreshLinear = FloatArray(5) { idx ->
            10.0f.pow(mbCfg.thresholdsDb.getOrElse(idx) { -16f } / 20.0f)
        }

        var peakL = 0.0f
        var peakR = 0.0f

        var sampleIdx = 0
        while (sampleIdx < sampleCount) {
            var left = samples[sampleIdx].toFloat()
            var right = samples[sampleIdx + 1].toFloat()

            // 1. Playback Gain Control
            if (cfg.playbackGain.enabled) {
                f.set(left, right)
                autoGain.process(f)
                left = f.left
                right = f.right
            }

            // 2. FET Compressor
            if (fetEnabled) {
                val peak = max(abs(left), abs(right))
                val coeff = if (peak > fetEnvelope) fetAttackCoeff else fetReleaseCoeff
                fetEnvelope = (peak * (1.0f - coeff)) + (fetEnvelope * coeff)
                if (fetEnvelope > fetThresh) {
                    val excess = fetEnvelope / fetThresh
                    val gainReduction = excess.pow(1.0f / fetRatio - 1.0f)
                    left *= gainReduction * fetMakeup
                    right *= gainReduction * fetMakeup
                } else {
                    left *= fetMakeup
                    right *= fetMakeup
                }
            }

            // 3. FireEqualizer
            if (fireEqEnabled) {
                for (i in 0 until 10) {
                    left = fireEqFilters[i].processLeft(left)
                    right = fireEqFilters[i].processRight(right)
                }
            }

            f.set(left, right)
            if (cfg.viperDdc.enabled) headphoneCorrection.process(f)
            if (cfg.viperBass.enabled) bass.process(f)
            if (cfg.bassMono.enabled) {
                bassMono.process(f.left, f.right)
                val low = (bassMono.left[0] + bassMono.right[0]) * 0.5f
                f.set(low + bassMono.left[1], low + bassMono.right[1])
            }
            if (cfg.psychoacousticBass.enabled) psychoBass.process(f)
            if (cfg.spectrumExtension.enabled) spectrum.process(f)
            if (cfg.viperClarity.enabled) clarity.process(f)
            if (cfg.tubeSimulator.enabled) tube.process(f)
            if (cfg.analogX.enabled) analog.process(f)
            if (cfg.dynamicSystem.enabled) dynamicSystem.process(f)
            left = f.left
            right = f.right

            // 13. Convolver (Zero-allocation Impulse Response Engine)
            if (convEnabled) {
                convolver.process(left, right, convCross)
                left = convolver.outLeft
                right = convolver.outRight
            }

            f.set(left, right)
            if (cfg.fieldSurround.enabled) fieldSurround.process(f)
            if (cfg.diffSurround.enabled) diffSurround.process(f)
            left = f.left
            right = f.right

            // 16. Stereo Imager (3-Band Stereo Width via Phase-Preserving Crossover)
            if (imagerEnabled) {
                imagerCrossover.process(left, right)
                val lowL = imagerCrossover.left[0]
                val lowR = imagerCrossover.right[0]
                val midL = imagerCrossover.left[1]
                val midR = imagerCrossover.right[1]
                val highL = imagerCrossover.left[2]
                val highR = imagerCrossover.right[2]

                val lowMid = (lowL + lowR) * 0.5f
                val lowSide = (lowL - lowR) * 0.5f * imLowW
                val mM = (midL + midR) * 0.5f
                val mS = (midL - midR) * 0.5f * imMidW
                val hM = (highL + highR) * 0.5f
                val hS = (highL - highR) * 0.5f * imHighW

                left = (lowMid + lowSide) + (mM + mS) + (hM + hS)
                right = (lowMid - lowSide) + (mM - mS) + (hM - hS)
            }

            f.set(left, right)
            if (cfg.cureCrossfeed.enabled) crossfeed.process(f)
            if (cfg.reverberation.enabled) reverb.process(f)
            if (cfg.speakerOpt.enabled) speaker.process(f)
            if (cfg.dynamicEq.enabled) dynamicEq.process(f)
            left = f.left
            right = f.right

            // Multiband Compressor (5 crossover bands)
            if (mbEnabled) {
                mbCrossover.process(left, right)
                var sumL = 0.0f
                var sumR = 0.0f
                for (b in 0 until 5) {
                    var bl = mbCrossover.left[b]
                    var br = mbCrossover.right[b]
                    if (mbCfg.bandEnables.getOrElse(b) { true }) {
                        val bPeak = max(abs(bl), abs(br))
                        val step = if (bPeak > mbEnvelopes[b]) mbAttackStep else mbReleaseStep
                        mbEnvelopes[b] += (bPeak - mbEnvelopes[b]) * step
                        val thresh = mbThreshLinear[b]
                        val ratio = mbCfg.ratios.getOrElse(b) { 1.8f }.coerceAtLeast(1.0f)
                        val compGain = if (mbEnvelopes[b] > thresh && thresh > 1e-4f) {
                            (mbEnvelopes[b] / thresh).pow(1.0f / ratio - 1.0f)
                        } else 1.0f
                        bl *= compGain * mbLinearGains[b]
                        br *= compGain * mbLinearGains[b]
                    }
                    sumL += bl
                    sumR += br
                }
                left = sumL
                right = sumR
            }

            f.set(left, right)
            if (cfg.headphoneSurround.enabled) headphoneSurround.process(f)
            if (cfg.lufs.enabled) loudness.process(f)
            left = f.left
            right = f.right

            // 20. Master Pan & Volume
            left = left * masterGainLinear * panL
            right = right * masterGainLinear * panR

            // 21. Master Limiter
            if (isLimiterEnabled) {
                val gain = masterLimiter.next(left, right, limiterThresholdLinear)
                left *= gain
                right *= gain
            }

            // Track peaks for telemetry
            if (abs(left) > peakL) peakL = abs(left)
            if (abs(right) > peakR) peakR = abs(right)

            // Store full normalized dynamic range (TPDF dither / bit-depth quantization runs in RhythmAudioProcessor sink)
            samples[sampleIdx] = left.toDouble()
            samples[sampleIdx + 1] = right.toDouble()

            sampleIdx += 2
        }

        // Periodically update telemetry (every ~20 buffers = ~0.5s)
        telemetryUpdateCounter++
        if (telemetryUpdateCounter >= 20) {
            telemetryUpdateCounter = 0
            val telem = ViperEngineTelemetry(
                isProcessing = true,
                sampleRate = sampleRate,
                channelCount = channelCount,
                bufferFrames = numFrames,
                activeEffectsCount = countActiveEffects(cfg),
                currentDevice = cfg.activeOutputDevice,
                peakOutputL = peakL,
                peakOutputR = peakR
            )
            _telemetry.value = telem
            _globalTelemetry.value = telem
        }
    }
}
