/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.visualizer

import org.json.JSONObject

/** A song's analysed structure (all times in seconds of song position). */
data class SongMap(
    val bpm: Float,
    val duration: Float,
    val beats: FloatArray,
    val downbeats: FloatArray,
    val phrases: FloatArray,
    val sections: List<Section>,
    /** Analysis format: 3 and later carry key, tempo track and loudness. */
    val version: Int = 2,
    /** Key as a note name ("Am") and Camelot code ("8A"); null when the song has no clear key. */
    val key: String? = null,
    val camelot: String? = null,
    /** How clearly the key beat the runner-up (0..1). Below ~0.1 it is a guess. */
    val keyConfidence: Float = 0f,
    /** Key over time; a single entry unless the song changes key. */
    val keys: List<KeyChange> = emptyList(),
    /** Tempo over time; a single entry unless the tempo shifts. */
    val tempos: List<TempoChange> = emptyList(),
    /** Raw loudness, onset rate and high-band share: inputs for an energy rating. */
    val rms: Float = 0f,
    val flux: Float = 0f,
    val bright: Float = 0f,
    /** 0..1: how much the song behaves like riddim (format 4 and later). */
    val riddim: Float = 0f,
    /** How the loud sections use the spectrum and the bar; null when not measured. */
    val mix: Mix? = null,
) {
    /**
     * The loud sections (drops) of a song, measured bar by bar.
     * @param bands balance between sub, bass, low-mid, mid, high-mid and high (sums to 1).
     * @param low where in the bar the sub and bass are busy, per 16th note (0..1); [mid] and [high] likewise.
     * @param repetition how alike consecutive bars are.
     * @param sparse share of 16ths where bass and mids are nearly silent.
     * @param stab how sharply the average bar switches between hit and gap.
     * @param subNote MIDI note of the most common sub-bass note, or -1.
     * @param subSteady share of the loud sections spent on that note.
     * @param atonal how evenly the notes are spread (growls high, chords low).
     * @param bright share of the level above 1.6 kHz.
     */
    data class Mix(
        val bands: FloatArray,
        val low: FloatArray,
        val mid: FloatArray,
        val high: FloatArray,
        val repetition: Float,
        val sparse: Float,
        val stab: Float,
        val subNote: Int,
        val subSteady: Float,
        val atonal: Float = 0f,
        val bright: Float = 0f,
    )
    data class Section(val start: Float, val end: Float, val energy: Float, val kind: String)
    data class KeyChange(val t: Float, val key: String, val camelot: String)
    data class TempoChange(val t: Float, val bpm: Float)

    companion object {
        fun parse(json: String): SongMap? = runCatching {
            val o = JSONObject(json)
            // v1 maps came from an older section detector: re-learn them
            if (o.optInt("version", 1) < 2) return null
            fun arr(k: String): FloatArray {
                val a = o.optJSONArray(k) ?: return FloatArray(0)
                return FloatArray(a.length()) { a.getDouble(it).toFloat() }
            }
            val secs = o.optJSONArray("sections")
            SongMap(
                bpm = o.optDouble("bpm").toFloat(),
                duration = o.optDouble("duration").toFloat(),
                beats = arr("beats"),
                downbeats = arr("downbeats"),
                phrases = arr("phrases"),
                sections = (0 until (secs?.length() ?: 0)).map {
                    val s = secs!!.getJSONObject(it)
                    Section(s.getDouble("start").toFloat(), s.getDouble("end").toFloat(), s.getDouble("energy").toFloat(), s.getString("kind"))
                },
                version = o.optInt("version", 2),
                key = o.optString("key").takeIf { it.isNotEmpty() },
                camelot = o.optString("camelot").takeIf { it.isNotEmpty() },
                keyConfidence = o.optDouble("keyConf", 0.0).toFloat(),
                keys = o.optJSONArray("keys")?.let { a ->
                    (0 until a.length()).map { i ->
                        val k = a.getJSONObject(i)
                        KeyChange(k.getDouble("t").toFloat(), k.getString("key"), k.getString("camelot"))
                    }
                } ?: emptyList(),
                tempos = o.optJSONArray("tempos")?.let { a ->
                    (0 until a.length()).map { i ->
                        val k = a.getJSONObject(i)
                        TempoChange(k.getDouble("t").toFloat(), k.getDouble("bpm").toFloat())
                    }
                } ?: emptyList(),
                rms = o.optDouble("rms", 0.0).toFloat(),
                flux = o.optDouble("flux", 0.0).toFloat(),
                bright = o.optDouble("bright", 0.0).toFloat(),
                riddim = o.optDouble("riddim", 0.0).toFloat(),
                mix = o.optJSONObject("mix")?.let { m ->
                    fun grid(k: String): FloatArray {
                        val a = m.optJSONArray(k) ?: return FloatArray(0)
                        return FloatArray(a.length()) { a.getDouble(it).toFloat() }
                    }
                    Mix(
                        bands = grid("bands"),
                        low = grid("low"),
                        mid = grid("mid"),
                        high = grid("high"),
                        repetition = m.optDouble("rep", 0.0).toFloat(),
                        sparse = m.optDouble("sparse", 0.0).toFloat(),
                        stab = m.optDouble("stab", 0.0).toFloat(),
                        subNote = m.optInt("sub", -1),
                        subSteady = m.optDouble("subSteady", 0.0).toFloat(),
                        atonal = m.optDouble("atonal", 0.0).toFloat(),
                        bright = m.optDouble("bright", 0.0).toFloat(),
                    ).takeIf { it.bands.size == 6 && it.low.size == 16 && it.mid.size == 16 && it.high.size == 16 }
                },
            )
        }.getOrNull()
    }
}
