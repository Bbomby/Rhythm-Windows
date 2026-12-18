// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.autodj

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import chromahub.rhythm.app.autodj.AutoDjOptions
import chromahub.rhythm.app.autodj.BlendFxChoice
import chromahub.rhythm.app.autodj.EnergyArc
import chromahub.rhythm.app.autodj.Pick
import chromahub.rhythm.app.shared.data.model.BlendFx
import chromahub.rhythm.app.features.streaming.data.provider.ProviderPlaylist
import chromahub.rhythm.desktop.AppModel
import chromahub.rhythm.desktop.data.SavedMixes
import chromahub.rhythm.desktop.data.Track
import chromahub.rhythm.desktop.platform.DesktopContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

/** The Auto DJ page: options as on the phone's Auto DJ screen, the mix being built, and the last one made. */
class AutoDjModel(private val app: AppModel) {
    private val prefs = DesktopContext.getSharedPreferences("desktop_autodj", 0)

    private var minutesState by mutableStateOf(prefs.getInt("minutes", 60))
    private var harmonicState by mutableStateOf(prefs.getBoolean("harmonic", true))

    // As on the phone, every option is left to Auto, asked for, or ruled out; kept by name ("WAVE=INCLUDE").
    // The first run after the single-choice page starts from what was chosen there.
    private var arcPicksState by mutableStateOf(loadPicks("arc_picks") ?: mapOf((prefs.getString("arc", null) ?: EnergyArc.WAVE.name) to Pick.INCLUDE))
    private var barPicksState by mutableStateOf(loadPicks("bar_picks")
        ?: mapOf((prefs.getInt("max_blend_bars", 8).takeIf { it in BLEND_BARS } ?: 8).toString() to Pick.INCLUDE))
    private var fxPicksState by mutableStateOf(loadPicks("fx_picks") ?: emptyMap())

    /** Options, kept between runs. */
    var minutes: Int get() = minutesState; set(v) { minutesState = v; prefs.edit().putInt("minutes", v).apply() }
    var harmonic: Boolean get() = harmonicState; set(v) { harmonicState = v; prefs.edit().putBoolean("harmonic", v).apply() }
    val arcPicks: Map<String, Pick> get() = arcPicksState
    val barPicks: Map<String, Pick> get() = barPicksState
    val fxPicks: Map<String, Pick> get() = fxPicksState

    fun cycleArc(a: EnergyArc) { arcPicksState = cycle(arcPicksState, a.name).also { savePicks("arc_picks", it) } }
    fun cycleBars(b: Int) { barPicksState = cycle(barPicksState, b.toString()).also { savePicks("bar_picks", it) } }
    fun cycleFx(f: BlendFx) { fxPicksState = cycle(fxPicksState, f.name).also { savePicks("fx_picks", it) } }

    private fun cycle(picks: Map<String, Pick>, key: String): Map<String, Pick> {
        val next = (picks[key] ?: Pick.ANY).next()
        return if (next == Pick.ANY) picks - key else picks + (key to next)
    }

    private fun loadPicks(key: String): Map<String, Pick>? = prefs.getString(key, null)?.let { s ->
        s.split(',').filter { '=' in it }.mapNotNull { e ->
            val (k, v) = e.split('=', limit = 2)
            runCatching { Pick.valueOf(v) }.getOrNull()?.let { k to it }
        }.toMap()
    }

    private fun savePicks(key: String, picks: Map<String, Pick>) =
        prefs.edit().putString(key, picks.entries.joinToString(",") { "${it.key}=${it.value.name}" }).apply()

    /** The phone's options from the picks: everything ruled out leaves nothing to choose from, so the usual is used. */
    fun options(): AutoDjOptions = AutoDjOptions(
        targetMinutes = minutes,
        harmonic = harmonic,
        arcs = Pick.candidates(EnergyArc.entries, EnergyArc.entries.associateWith { arcPicks[it.name] ?: Pick.ANY }),
        blendBarsChoices = Pick.candidates(BLEND_BARS, BLEND_BARS.associateWith { barPicks[it.toString()] ?: Pick.ANY }),
        blendFx = BlendFxChoice.AUTO,
        fxInclude = BlendFx.entries.filterTo(HashSet()) { fxPicks[it.name] == Pick.INCLUDE },
        fxExclude = BlendFx.entries.filterTo(HashSet()) { fxPicks[it.name] == Pick.EXCLUDE },
        trueDoubleDrops = true,
    )

    /** Null: the whole library. */
    var playlist by mutableStateOf<ProviderPlaylist?>(null)
    /** Start the mix from the song playing now (a Navidrome song). */
    var fromCurrent by mutableStateOf(false)

    var progress by mutableStateOf<AutoDj.Progress?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var last by mutableStateOf<Made?>(null)
        private set

    class Made(val result: AutoDj.Result, val file: File) {
        val minutes get() = result.set.plan.length / result.set.plan.sampleRate / 60.0
        val doubleDrops get() = result.set.blends.count { it.doubleDrop }
    }

    var building by mutableStateOf(false)
        private set
    private var job: Job? = null
    private var library: List<Track>? = null

    /** Builds a mix; with [play] (Magic DJ) it starts playing as soon as it is ready. */
    fun build(play: Boolean) {
        if (building) return
        error = null
        building = true
        job = app.scope.launch {
            try {
                check(app.library.isConnected()) { "sign in to Navidrome first: Auto DJ mixes the songs on your server" }
                val pl = playlist
                progress = AutoDj.Progress(if (pl != null) "Opening ${pl.name}" else "Listing your library", 0, 0)
                val source = if (pl != null) app.library.playlistTracks(pl.providerId)
                    else library ?: app.library.allSongs().also { library = it }
                val seed = app.player.state.value.current?.takeIf { fromCurrent && it.source is Track.Source.Navidrome }
                val options = options()
                val r = AutoDj.generate(app.library, seed, source, options, analyseAll = pl != null) { progress = it }
                progress = AutoDj.Progress("Saving", 0, 0)
                val f = MixFile.save(r)
                last = Made(r, f)
                app.refreshMixes()
                if (play) app.playMix(SavedMixes.load(f))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            } finally {
                progress = null
                building = false
            }
        }
    }

    fun cancel() { job?.cancel() }

    fun playLast() { last?.let { app.playMix(SavedMixes.load(it.file)) } }

    companion object {
        /** The phone's longest-blend choices. */
        val BLEND_BARS = listOf(4, 8, 16)
        /** The effects offered on the phone (Auto picks among these). */
        val FX = listOf(BlendFx.ECHO, BlendFx.REVERB, BlendFx.LOW_SWAP, BlendFx.BAND_SWAP, BlendFx.FILTER_OUT)
    }
}
