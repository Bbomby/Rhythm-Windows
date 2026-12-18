/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.infrastructure.audio.viper

import chromahub.rhythm.app.infrastructure.audio.viper.dsp.DynamicSystem

/**
 * ViPER4Android DSP audio configurations and parameter states for Rhythm.
 * Covers all ViPER modules, UI complexity levels (Simple, Moderate, Expert),
 * auto-device profiles (Speaker, Bluetooth, Headset, USB), DDC, and engine telemetry.
 */

enum class ViperUiMode {
    SIMPLE,
    MODERATE,
    EXPERT
}

enum class ViperOutputDevice(val displayName: String) {
    HEADSET("Wired Headset"),
    BLUETOOTH("Bluetooth Device"),
    SPEAKER("Phone Speaker"),
    USB("USB DAC / Audio")
}

data class MasterGateConfig(
    val limiterEnabled: Boolean = true,
    val limiterThresholdDb: Float = -0.5f, // -6.0dB to 0.0dB
    val outputVolumeDb: Float = 0.0f,     // -20.0dB to +6.0dB
    val channelPan: Float = 0.0f          // -1.0f (full left) to +1.0f (full right)
)

data class PlaybackGainConfig(
    val enabled: Boolean = false,
    val strength: Int = 2,                // 1 (Subtle), 2 (Moderate), 3 (Aggressive)
    val maxGainDb: Float = 6.0f,          // 0.0dB to 18.0dB
    val outputThresholdDb: Float = -1.0f  // -6.0dB to 0.0dB
)

data class FetCompressorConfig(
    val enabled: Boolean = false,
    val thresholdDb: Float = -18.0f,      // -40.0dB to 0.0dB
    val ratio: Float = 2.5f,              // 1.0 to 10.0
    val attackMs: Float = 15.0f,          // 0.1ms to 60.0ms
    val releaseMs: Float = 60.0f,         // 10.0ms to 500.0ms
    val makeupGainDb: Float = 0.0f,       // 0.0dB to 15.0dB
    val noClip: Boolean = true
)

data class FireEqualizerConfig(
    val enabled: Boolean = false,
    val bandCount: Int = 10,
    val presetName: String = "Flat",
    val bands: List<Float> = List(10) { 0.0f }
) {
    companion object {
        val FREQUENCIES_10 = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
        val BUILTIN_PRESETS = mapOf(
            "Flat" to List(10) { 0.0f },
            "Acoustic" to listOf(4.5f, 4.5f, 3.5f, 1.2f, 1.0f, 0.5f, 1.4f, 1.7f, 3.5f, 2.5f),
            "Bass Booster" to listOf(6.0f, 4.0f, 2.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f),
            "Bass Reducer" to listOf(-6.0f, -4.0f, -2.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f),
            "Classical" to listOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, -3.0f, -3.0f, -3.0f, -5.0f),
            "Deep" to listOf(3.0f, 2.0f, 1.0f, 0.5f, 0.5f, 0.0f, -1.0f, -2.0f, -3.0f, -3.5f),
            "R&B" to listOf(3.0f, 6.0f, 4.0f, 1.0f, -1.0f, -0.5f, 1.0f, 1.5f, 2.5f, 3.0f),
            "Rock" to listOf(4.0f, 3.0f, 1.0f, 0.0f, -0.5f, 0.0f, 1.5f, 2.5f, 3.5f, 4.0f),
            "Small Speakers" to listOf(3.0f, 2.0f, 1.5f, 1.0f, 0.5f, -0.5f, -1.5f, -2.0f, -3.0f, -3.5f),
            "Treble Booster" to listOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f, 2.0f, 3.0f, 4.0f, 5.0f),
            "Treble Reducer" to listOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, -1.0f, -2.0f, -3.0f, -4.0f, -5.0f),
            "Vocal Booster" to listOf(-1.0f, -0.5f, 0.5f, 2.5f, 3.5f, 3.5f, 2.0f, 1.0f, 0.0f, -1.0f)
        )
    }
}

/**
 * Headphone correction. [bands] is the measured curve of the chosen headphone (AutoEq, 31 Hz to 16 kHz);
 * [vdc] is the text of an imported ViPER `.vdc` file and goes first.
 */
data class ViperDdcConfig(
    val enabled: Boolean = false,
    val deviceName: String = "None",
    val bands: List<Float> = emptyList(),
    val vdc: String? = null
) {
    /** The curve to play; names saved by earlier versions find theirs here. */
    fun curve(): List<Float> = bands.ifEmpty { KNOWN[deviceName].orEmpty() }

    companion object {
        /** From AutoEq (https://github.com/jaakkopasanen/AutoEq, MIT), as in autoeq_profiles.json. */
        val KNOWN: Map<String, List<Float>> = mapOf(
            "Apple AirPods Pro" to listOf(2.9f, 1.7f, 1.8f, 0.3f, -4.7f, -0.8f, -1.5f, 2.3f, 5.3f, 0.4f),
            "Apple AirPods Max" to listOf(-4.1f, -0.9f, -1.6f, -2.1f, -0.4f, -2.9f, 1.6f, 2.9f, 4.3f, -10.6f),
            "Sony WH-1000XM4" to listOf(-4.3f, -1.8f, -5.8f, -1.4f, 0.5f, -0.6f, 6.0f, -0.8f, 1.0f, -2.2f),
            "Sony WH-1000XM5" to listOf(-3.7f, -1.6f, -5.2f, -3.3f, 1.3f, 1.8f, 5.3f, -2.4f, 1.3f, 9.0f),
            "Sennheiser HD 650" to listOf(7.0f, 2.6f, -1.2f, -2.2f, 0.5f, -1.0f, 0.7f, -1.2f, 5.1f, -3.6f),
            "Audio-Technica ATH-M50x" to listOf(0.0f, 0.4f, -5.3f, 0.7f, 1.9f, -1.0f, 0.6f, 0.4f, 2.8f, -9.3f),
            "Beyerdynamic DT 770 Pro" to listOf(-4.1f, -1.4f, -1.8f, 2.6f, -0.4f, -0.5f, 0.1f, 3.2f, -4.1f, -10.2f),
            "Beyerdynamic DT 990 Pro" to listOf(6.0f, 0.6f, -1.8f, -1.3f, 3.4f, 1.0f, 0.9f, 0.3f, -5.4f, -12.0f),
            "Samsung Galaxy Buds Pro" to listOf(0.2f, 0.0f, -2.3f, -2.2f, -0.1f, 2.7f, 1.7f, 0.7f, -1.4f, -10.5f),
            "Moondrop Aria" to listOf(-0.6f, 0.4f, -2.4f, -1.7f, 1.0f, 0.5f, -0.3f, 1.0f, 2.9f, -10.9f),
            "KZ ZSN Pro X" to listOf(0.6f, 0.1f, -2.4f, -2.4f, 2.2f, 3.6f, -2.2f, 1.7f, -0.1f, -9.0f)
        )
        val BUILTIN_DEVICES = listOf("None") + KNOWN.keys
    }
}

data class SpectrumExtensionConfig(
    val enabled: Boolean = false,
    val strength: Float = 0.5f,           // 0.0 to 1.0
    val exciter: Float = 0.3f             // 0.0 to 1.0
)

data class ConvolverConfig(
    val enabled: Boolean = false,
    val kernelName: String = "Studio Master",
    val crossChannel: Float = 0.0f,
    val irUri: String? = null,
    val mixPercent: Float = 1.0f
)

data class FieldSurroundConfig(
    val enabled: Boolean = false,
    val widening: Float = 0.4f,           // 0.0 to 1.0
    val midImage: Float = 1.0f,           // 0.5 to 2.0
    val depthMs: Float = 15.0f            // 0 to MAX_DEPTH: strength of the crossed echoes (the name is older)
) {
    companion object {
        const val MAX_DEPTH = 40f
    }
}

data class DiffSurroundConfig(
    val enabled: Boolean = false,
    val delayMs: Float = 6.0f,            // 1.0ms to 25.0ms
    val reversePhase: Boolean = false,    // true: the left ear hears later
    val wetDryMix: Float = 1.0f,          // 0.0 to 1.0
    val lpCutoffHz: Int = 0               // 0: off, else 1000Hz to 12000Hz
)

data class HeadphoneSurroundConfig(
    val enabled: Boolean = false,
    val quality: Int = 1                  // 0: Level 1, 1: Level 2 (VHS+)
)

data class ReverberationConfig(
    val enabled: Boolean = false,
    val roomSize: Float = 0.35f,          // 0.0 to 1.0
    val width: Float = 0.5f,              // 0.0 to 1.0
    val damp: Float = 0.4f,               // 0.0 to 1.0
    val wet: Float = 0.15f,               // 0.0 to 1.0
    val dry: Float = 0.9f                 // 0.0 to 1.0
)

data class DynamicSystemConfig(
    val enabled: Boolean = false,
    val device: Int = 1,                  // index into DynamicSystem.HEADPHONES
    val strength: Float = 0.4f
)

data class TubeSimulatorConfig(
    val enabled: Boolean = false,
    val model: Int = 0,                   // 0: 6N1P triode, 1: 12AX7 triode, 2: FET
    val drive: Float = 0.4f,              // 0.0 to 1.0
    val mix: Float = 0.3f                 // 0.0 to 1.0
)

data class AnalogXConfig(
    val enabled: Boolean = false,
    val mode: Int = 1                     // 0: Light, 1: Moderate, 2: Warm / Vintage
)

data class ViperBassConfig(
    val enabled: Boolean = false,
    val mode: Int = 0,                    // 0: Natural Bass, 1: Pure Bass, 2: Subwoofer
    val frequencyHz: Int = 60,            // 30Hz to 200Hz
    val gainDb: Float = 4.0f,             // 0.0dB to 18.0dB
    val antiPop: Boolean = true
)

data class ViperClarityConfig(
    val enabled: Boolean = false,
    val mode: Int = 1,                    // 0: Natural, 1: Ozone+, 2: X-HiFi
    val gainDb: Float = 3.5f              // 0.0dB to 12.0dB
)

data class BassMonoConfig(
    val enabled: Boolean = false,
    val frequencyHz: Int = 80             // 40Hz to 200Hz
)

data class PsychoacousticBassConfig(
    val enabled: Boolean = false,
    val cutoffHz: Int = 80,
    val intensity: Float = 0.5f,
    val harmonicOrder: Int = 3,
    val originalLevel: Float = 0.8f
)

data class StereoImagerConfig(
    val enabled: Boolean = false,
    val lowWidth: Float = 0.7f,
    val midWidth: Float = 1.2f,
    val highWidth: Float = 1.4f,
    val lowCrossoverHz: Int = 250,
    val highCrossoverHz: Int = 4000
)

data class CureCrossfeedConfig(
    val enabled: Boolean = false,
    val preset: Int = 1                   // 0: Slight, 1: Moderate, 2: Strong
)

data class DynamicEqConfig(
    val enabled: Boolean = false,
    val band1Freq: Int = 80,
    val band1GainDb: Float = 0.0f,
    val band2Freq: Int = 1000,
    val band2GainDb: Float = 0.0f,
    val band3Freq: Int = 8000,
    val band3GainDb: Float = 0.0f,
    val thresholdDb: Float = -20.0f       // -40.0dB to -6.0dB: a quieter band is left alone
)

data class SpeakerOptConfig(
    val enabled: Boolean = false
)

data class LufsConfig(
    val enabled: Boolean = false,
    val targetLufs: Float = -14.0f,
    val maxGainDb: Float = 6.0f,
    val speed: Int = 1
)

data class MultibandCompressorConfig(
    val enabled: Boolean = false,
    val crossover1: Int = 120,
    val crossover2: Int = 500,
    val crossover3: Int = 4000,
    val crossover4: Int = 8000,
    val bandEnables: List<Boolean> = listOf(true, true, true, true, true),
    val thresholdsDb: List<Float> = listOf(-18f, -18f, -16f, -14f, -12f),
    val ratios: List<Float> = listOf(2.5f, 2.0f, 1.8f, 1.8f, 1.5f),
    val gainsDb: List<Float> = listOf(0f, 0f, 0f, 0f, 0f)
)

data class ViperMasterConfig(
    val masterEnabled: Boolean = false,
    val uiMode: ViperUiMode = ViperUiMode.MODERATE,
    val activeOutputDevice: ViperOutputDevice = ViperOutputDevice.SPEAKER,
    val autoDeviceProfileEnabled: Boolean = true,
    val bindToSystemEffect: Boolean = false,
    val masterGate: MasterGateConfig = MasterGateConfig(),
    val playbackGain: PlaybackGainConfig = PlaybackGainConfig(),
    val fetCompressor: FetCompressorConfig = FetCompressorConfig(),
    val fireEqualizer: FireEqualizerConfig = FireEqualizerConfig(),
    val viperDdc: ViperDdcConfig = ViperDdcConfig(),
    val spectrumExtension: SpectrumExtensionConfig = SpectrumExtensionConfig(),
    val convolver: ConvolverConfig = ConvolverConfig(),
    val fieldSurround: FieldSurroundConfig = FieldSurroundConfig(),
    val diffSurround: DiffSurroundConfig = DiffSurroundConfig(),
    val headphoneSurround: HeadphoneSurroundConfig = HeadphoneSurroundConfig(),
    val reverberation: ReverberationConfig = ReverberationConfig(),
    val dynamicSystem: DynamicSystemConfig = DynamicSystemConfig(),
    val tubeSimulator: TubeSimulatorConfig = TubeSimulatorConfig(),
    val analogX: AnalogXConfig = AnalogXConfig(),
    val viperBass: ViperBassConfig = ViperBassConfig(),
    val viperClarity: ViperClarityConfig = ViperClarityConfig(),
    val bassMono: BassMonoConfig = BassMonoConfig(),
    val psychoacousticBass: PsychoacousticBassConfig = PsychoacousticBassConfig(),
    val stereoImager: StereoImagerConfig = StereoImagerConfig(),
    val cureCrossfeed: CureCrossfeedConfig = CureCrossfeedConfig(),
    val dynamicEq: DynamicEqConfig = DynamicEqConfig(),
    val speakerOpt: SpeakerOptConfig = SpeakerOptConfig(),
    val lufs: LufsConfig = LufsConfig(),
    val multibandCompressor: MultibandCompressorConfig = MultibandCompressorConfig()
)

data class ViperEngineTelemetry(
    val isProcessing: Boolean = false,
    val sampleRate: Int = 44100,
    val channelCount: Int = 2,
    val bufferFrames: Int = 1024,
    val activeEffectsCount: Int = 0,
    val currentDevice: ViperOutputDevice = ViperOutputDevice.SPEAKER,
    val peakOutputL: Float = 0.0f,
    val peakOutputR: Float = 0.0f
)

/** A saved number that is not one is replaced, anything else is brought into the range of its control. */
private fun Float.within(low: Float, high: Float, otherwise: Float) = if (isFinite()) coerceIn(low, high) else otherwise

/**
 * These settings with every value inside the range of its control. An option saved by an earlier version can point
 * past the end of its list; nothing on the screen would be selected then and the effect would hang on to it.
 */
fun ViperMasterConfig.inRange(): ViperMasterConfig = copy(
    masterGate = masterGate.copy(
        limiterThresholdDb = masterGate.limiterThresholdDb.within(-6f, 0f, -0.5f),
        outputVolumeDb = masterGate.outputVolumeDb.within(-20f, 6f, 0f),
        channelPan = masterGate.channelPan.within(-1f, 1f, 0f)
    ),
    playbackGain = playbackGain.copy(
        strength = playbackGain.strength.coerceIn(1, 3),
        maxGainDb = playbackGain.maxGainDb.within(0f, 18f, 6f),
        outputThresholdDb = playbackGain.outputThresholdDb.within(-6f, 0f, -1f)
    ),
    fetCompressor = fetCompressor.copy(
        thresholdDb = fetCompressor.thresholdDb.within(-40f, 0f, -18f),
        ratio = fetCompressor.ratio.within(1f, 10f, 2.5f),
        attackMs = fetCompressor.attackMs.within(0.1f, 60f, 15f),
        releaseMs = fetCompressor.releaseMs.within(10f, 500f, 60f),
        makeupGainDb = fetCompressor.makeupGainDb.within(0f, 15f, 0f)
    ),
    fireEqualizer = fireEqualizer.copy(bands = fireEqualizer.bands.map { it.within(-15f, 15f, 0f) }),
    viperDdc = viperDdc.copy(bands = if (viperDdc.bands.size == 10) viperDdc.bands.map { it.within(-20f, 20f, 0f) } else emptyList()),
    spectrumExtension = spectrumExtension.copy(
        strength = spectrumExtension.strength.within(0f, 1f, 0.5f),
        exciter = spectrumExtension.exciter.within(0f, 1f, 0.3f)
    ),
    fieldSurround = fieldSurround.copy(
        widening = fieldSurround.widening.within(0f, 1f, 0.4f),
        midImage = fieldSurround.midImage.within(0.5f, 2f, 1f),
        depthMs = fieldSurround.depthMs.within(0f, FieldSurroundConfig.MAX_DEPTH, 15f)
    ),
    // Mix and lowpass had no control before; with the old fixed values the effect could hardly be heard
    diffSurround = (if (diffSurround.lpCutoffHz == 6000 && diffSurround.wetDryMix == 0.5f) diffSurround.copy(lpCutoffHz = 0, wetDryMix = 1f) else diffSurround).let {
        it.copy(
            delayMs = it.delayMs.within(1f, 25f, 6f),
            wetDryMix = it.wetDryMix.within(0f, 1f, 1f),
            lpCutoffHz = if (it.lpCutoffHz < 500) 0 else it.lpCutoffHz.coerceAtMost(16_000)
        )
    },
    headphoneSurround = headphoneSurround.copy(quality = headphoneSurround.quality.coerceIn(0, 1)),
    reverberation = reverberation.copy(
        roomSize = reverberation.roomSize.within(0f, 1f, 0.35f),
        width = reverberation.width.within(0f, 1f, 0.5f),
        damp = reverberation.damp.within(0f, 1f, 0.4f),
        wet = reverberation.wet.within(0f, 1f, 0.15f),
        dry = reverberation.dry.within(0f, 1f, 0.9f)
    ),
    dynamicSystem = dynamicSystem.copy(
        device = dynamicSystem.device.let { if (it in DynamicSystem.HEADPHONES.indices) it else 1 },
        strength = dynamicSystem.strength.within(0f, 1f, 0.4f)
    ),
    tubeSimulator = tubeSimulator.copy(
        model = tubeSimulator.model.let { if (it in 0..2) it else 0 },
        drive = tubeSimulator.drive.within(0f, 1f, 0.4f),
        mix = tubeSimulator.mix.within(0f, 1f, 0.3f)
    ),
    analogX = analogX.copy(mode = analogX.mode.let { if (it in 0..2) it else 1 }),
    viperBass = viperBass.copy(
        mode = viperBass.mode.let { if (it in 0..2) it else 0 },
        frequencyHz = viperBass.frequencyHz.coerceIn(30, 200),
        gainDb = viperBass.gainDb.within(0f, 18f, 4f)
    ),
    viperClarity = viperClarity.copy(
        mode = viperClarity.mode.let { if (it in 0..2) it else 1 },
        gainDb = viperClarity.gainDb.within(0f, 12f, 3.5f)
    ),
    bassMono = bassMono.copy(frequencyHz = bassMono.frequencyHz.coerceIn(40, 200)),
    psychoacousticBass = psychoacousticBass.copy(
        cutoffHz = psychoacousticBass.cutoffHz.coerceIn(40, 200),
        intensity = psychoacousticBass.intensity.within(0f, 1f, 0.5f),
        harmonicOrder = psychoacousticBass.harmonicOrder.coerceIn(2, 5),
        originalLevel = psychoacousticBass.originalLevel.within(0f, 1f, 0.8f)
    ),
    stereoImager = stereoImager.copy(
        lowWidth = stereoImager.lowWidth.within(0f, 2f, 0.7f),
        midWidth = stereoImager.midWidth.within(0f, 2f, 1.2f),
        highWidth = stereoImager.highWidth.within(0f, 2f, 1.4f)
    ),
    cureCrossfeed = cureCrossfeed.copy(preset = cureCrossfeed.preset.let { if (it in 0..2) it else 1 }),
    dynamicEq = dynamicEq.copy(
        band1GainDb = dynamicEq.band1GainDb.within(-12f, 12f, 0f),
        band2GainDb = dynamicEq.band2GainDb.within(-12f, 12f, 0f),
        band3GainDb = dynamicEq.band3GainDb.within(-12f, 12f, 0f),
        thresholdDb = dynamicEq.thresholdDb.within(-40f, -6f, -20f)
    ),
    lufs = lufs.copy(
        targetLufs = lufs.targetLufs.within(-30f, -6f, -14f),
        maxGainDb = lufs.maxGainDb.within(0f, 15f, 6f),
        speed = lufs.speed.coerceIn(0, 2)
    ),
    multibandCompressor = MultibandCompressorConfig().let { d ->
        multibandCompressor.copy(
            bandEnables = multibandCompressor.bandEnables.takeIf { it.size == 5 } ?: d.bandEnables,
            thresholdsDb = multibandCompressor.thresholdsDb.takeIf { it.size == 5 && it.all(Float::isFinite) } ?: d.thresholdsDb,
            ratios = multibandCompressor.ratios.takeIf { it.size == 5 && it.all(Float::isFinite) } ?: d.ratios,
            gainsDb = multibandCompressor.gainsDb.takeIf { it.size == 5 && it.all(Float::isFinite) } ?: d.gainsDb
        )
    }
)
