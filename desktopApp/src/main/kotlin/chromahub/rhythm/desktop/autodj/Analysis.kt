// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.autodj

import chromahub.rhythm.app.autodj.MixPoints
import chromahub.rhythm.app.autodj.SongGrid
import chromahub.rhythm.app.autodj.TrackProfile
import chromahub.rhythm.app.visualizer.SongMap
import chromahub.rhythm.desktop.audio.FileSource
import chromahub.rhythm.desktop.audio.NativeAudio
import chromahub.rhythm.desktop.audio.NativePcmStream
import chromahub.rhythm.desktop.platform.AppDirs
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The desktop side of the phone's TrackAnalysis and SongGrids: song maps, Auto DJ profiles and beat grids, kept in
 * %APPDATA%\Rhythm\analysis in the phone's own file layout (one SUBSONIC__<id>.json per song, grid\ beside them), so
 * the phone's analysis folder can be copied in as it is. Songs are keyed by the phone's song id, "SUBSONIC::<id>".
 */
object Analysis {
    /** Maps older than this lack the drop profile Auto DJ pairs songs with (as on the phone). */
    private const val MIN_VERSION = 4
    const val MIN_DURATION_MS = 45_000L
    const val MAX_DURATION_MS = 15 * 60_000L
    private const val PROFILE_FORMAT = 7

    val dir: File get() = File(AppDirs.config, "analysis").apply { mkdirs() }

    fun songId(navidromeId: String) = "SUBSONIC::$navidromeId"
    fun mapFile(id: String) = File(dir, id.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json")
    private fun gridFile(id: String) = File(File(dir, "grid").apply { mkdirs() }, mapFile(id).name)

    fun isCached(id: String) = mapFile(id).exists()

    fun cached(id: String): SongMap? {
        val f = mapFile(id)
        if (!f.exists()) return null
        return runCatching { SongMap.parse(f.readText()) }.getOrNull()?.takeIf { it.version >= MIN_VERSION }
    }

    /**
     * Analyses an audio file with the visualizer's song analyser (the phone's offline analysis, same native code) and
     * keeps the map when it found a beat. Null when the file cannot be read or has no usable structure.
     */
    fun analyse(id: String, file: File, cancelled: () -> Boolean = { false }): SongMap? {
        val src = FileSource.open(file)
        val h = NativeAudio.analysisBegin(src.sampleRate)
        var ok = false
        try {
            val buf = FloatArray(4096 * src.channels)
            while (!cancelled()) {
                val n = src.read(buf)
                if (n < 0) { ok = true; break }
                if (n > 0) NativeAudio.analysisPush(h, buf, n / src.channels, src.channels)
            }
        } finally {
            src.close()
        }
        val json = NativeAudio.analysisFinish(h, ok)
        if (!ok || json.isEmpty()) return null
        val map = SongMap.parse(json) ?: return null
        if (map.beats.size >= 16) runCatching { mapFile(id).writeText(json) }
        return map.takeIf { it.version >= MIN_VERSION }
    }

    // ------------------------------------------------------------------ profiles

    /**
     * The phone's autodj_profiles.json (copied in with its analysis), read once. Its profiles carry the key from the
     * song's tags where the phone could read them, which a Navidrome stream does not give us; they are used as they
     * are (the phone made them from the same analysis and the same server's song lengths).
     */
    private val phoneProfiles: Map<String, TrackProfile> by lazy { readProfiles(File(dir, "autodj_profiles.json")) }
    private val made = ConcurrentHashMap<String, TrackProfile>()

    /** Profile for mixing from the cached analysis; null when the song has none or it is unusable. */
    fun profileFor(id: String, artist: String, durationMs: Long): TrackProfile? {
        phoneProfiles[id]?.let { return it.copy(artist = artist) }
        made[id]?.let { return it.copy(artist = artist) }
        val map = cached(id) ?: return null
        return MixPoints.profile(id, artist, durationMs, map, null)?.also { made[id] = it }
    }

    private fun readProfiles(f: File): Map<String, TrackProfile> = runCatching {
        val root = JSONObject(f.readText())
        if (root.optInt("format") != PROFILE_FORMAT) return emptyMap()
        val items = root.getJSONObject("items")
        val out = HashMap<String, TrackProfile>()
        for (id in items.keys()) {
            val o = items.getJSONObject(id)
            val ph = o.getJSONArray("out")
            val inPh = o.getJSONArray("inPhrases")
            out[id] = TrackProfile(
                songId = id,
                artist = "",
                durationMs = o.getLong("dur"),
                bpm = o.getDouble("bpm").toFloat(),
                camelot = o.optString("camelot").takeIf { it.isNotEmpty() },
                keyName = o.optString("key").takeIf { it.isNotEmpty() },
                rms = o.getDouble("rms").toFloat(),
                flux = o.getDouble("flux").toFloat(),
                bright = o.getDouble("bright").toFloat(),
                mixInMs = o.getLong("in"),
                introEndMs = o.getLong("introEnd"),
                mixOutMs = o.getLong("mixOut"),
                endMs = o.getLong("end"),
                outPhrasesMs = List(ph.length()) { ph.getLong(it) },
                inPhrasesMs = List(inPh.length()) { inPh.getLong(it) },
                hasOutro = o.getBoolean("hasOutro"),
                riddim = o.optDouble("riddim", 0.0).toFloat(),
                mashOutMs = o.optLong("mashOut", -1),
                dropInMs = o.optLong("dropIn", -1),
                dropOutMs = o.optLong("dropOut", -1),
                dropStartMs = o.optLong("dropStart", -1),
                dropShare = o.optDouble("dropShare", 0.0).toFloat(),
                mix = o.optJSONObject("mix")?.let { m ->
                    fun grid(k: String) = m.getJSONArray(k).let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
                    SongMap.Mix(
                        bands = grid("bands"), low = grid("low"), mid = grid("mid"), high = grid("high"),
                        repetition = m.getDouble("rep").toFloat(),
                        sparse = m.getDouble("sparse").toFloat(),
                        stab = m.getDouble("stab").toFloat(),
                        subNote = m.getInt("sub"),
                        subSteady = m.getDouble("subSteady").toFloat(),
                        atonal = m.optDouble("atonal", 0.0).toFloat(),
                        bright = m.optDouble("bright", 0.0).toFloat(),
                    )
                },
            )
        }
        out
    }.getOrElse { emptyMap() }

    // ------------------------------------------------------------------ grids

    fun cachedGrid(id: String): SongGrid? {
        val f = gridFile(id)
        if (!f.exists()) return null
        return runCatching { SongGrid.fromJson(JSONObject(f.readText())) }.getOrNull()
    }

    /** The song's beat grid for the DJ engine: cached, or measured on [file] (the song in full quality). */
    fun gridFor(id: String, file: () -> File, cancelled: () -> Boolean = { false }): SongGrid? {
        cachedGrid(id)?.let { return it }
        val map = cached(id) ?: return null
        val grid = NativePcmStream(file()).use { SongGrid.measure(it, map, cancelled) } ?: return null
        runCatching { gridFile(id).writeText(grid.toJson().toString()) }
        return grid
    }
}
