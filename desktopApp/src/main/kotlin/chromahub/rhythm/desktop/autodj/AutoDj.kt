// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.autodj

import chromahub.rhythm.app.autodj.AutoDjMix
import chromahub.rhythm.app.autodj.AutoDjOptions
import chromahub.rhythm.app.autodj.AutoDjPlanner
import chromahub.rhythm.app.autodj.SongGrid
import chromahub.rhythm.app.autodj.TrackProfile
import chromahub.rhythm.app.djmix.DjSetPlan
import chromahub.rhythm.app.djmix.DjSetPlanner
import chromahub.rhythm.desktop.data.NavidromeLibrary
import chromahub.rhythm.desktop.data.Track
import chromahub.rhythm.desktop.platform.AppDirs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Auto DJ for Windows: the phone's AutoDj.generate with true double drops. Songs are profiled from their analysis
 * (the phone's cache, or analysed here), ordered by the phone's AutoDjPlanner, measured into beat grids and planned
 * bar by bar by the phone's DjSetPlanner. The result plays through the same DJ engine as a saved mix.
 *
 * The Windows app always mixes with the DJ engine: it reads every Navidrome song in full, so every song the server
 * has can take part (the phone can only do this for songs stored on it).
 */
object AutoDj {
    data class Progress(val stage: String, val done: Int, val total: Int)

    class Result(val mix: AutoDjMix, val songs: List<Track>, val set: DjSetPlan, val analysed: Int, val skipped: Int)

    /** Songs analysed for the first time per run when picking from the whole library (as on the phone). */
    private const val NEW_ANALYSIS_BUDGET = 60
    private const val PARALLEL = 3

    private fun navId(t: Track) = (t.source as? Track.Source.Navidrome)?.songId
    private fun id(t: Track) = navId(t)?.let(Analysis::songId)

    /**
     * @param seed song to start from, or null to let the energy shape choose.
     * @param source songs the mix may use: a playlist, or the whole library.
     * @param analyseAll analyse every song of [source] (a playlist) instead of sampling (the library).
     * @throws IllegalStateException when too few songs can be mixed.
     */
    suspend fun generate(
        lib: NavidromeLibrary,
        seed: Track?,
        source: List<Track>,
        options: AutoDjOptions,
        analyseAll: Boolean,
        random: Random = Random.Default,
        onProgress: (Progress) -> Unit = {},
    ): Result = withContext(Dispatchers.IO) {
        val usable = (listOfNotNull(seed) + source).filter { id(it) != null }.distinctBy { id(it) }
            .filter { it.durationMs in Analysis.MIN_DURATION_MS..Analysis.MAX_DURATION_MS }
        val pick = if (analyseAll) usable else {
            // everything already analysed costs nothing; top up with songs not analysed yet
            val (known, unknown) = usable.partition { Analysis.isCached(id(it)!!) }
            val fresh = unknown.shuffled(random).take(NEW_ANALYSIS_BUDGET)
            (listOfNotNull(seed?.takeIf { s -> usable.any { id(it) == id(s) } }) + known + fresh).distinctBy { id(it) }
        }
        val work = File(AppDirs.cache, "autodj").apply { mkdirs() }
        val done = AtomicInteger(0)
        onProgress(Progress("Reading the songs", 0, pick.size))
        val gate = Semaphore(PARALLEL)
        val profiles = coroutineScope {
            pick.map { song ->
                async {
                    gate.withPermit {
                        ensureActive()
                        val p = profileFor(lib, song, work)
                        onProgress(Progress("Reading the songs", done.incrementAndGet(), pick.size))
                        p?.let { song to it }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        val seedProfile = seed?.let { s -> profiles.firstOrNull { id(it.first) == id(s) }?.second }
        djSet(lib, seedProfile, profiles, options, random, pick.size, onProgress)
            ?: error("too few of these songs could be mixed (${profiles.size} of ${pick.size} analysed)")
    }

    private suspend fun profileFor(lib: NavidromeLibrary, song: Track, work: File): TrackProfile? {
        val id = id(song)!!
        Analysis.profileFor(id, song.artist, song.durationMs)?.let { return it }
        if (Analysis.isCached(id) && Analysis.cached(id) != null) return null // analysed, but nothing to mix by
        val file = runCatching { lib.lightFile(navId(song)!!, work) }.getOrNull() ?: return null
        try {
            runCatching { Analysis.analyse(id, file) }.getOrNull() ?: return null
        } finally {
            file.delete()
        }
        return Analysis.profileFor(id, song.artist, song.durationMs)
    }

    /** The phone's AutoDj.djSet: a song the engine cannot read is taken out and the mix planned again without it. */
    private suspend fun djSet(
        lib: NavidromeLibrary,
        seed: TrackProfile?,
        profiles: List<Pair<Track, TrackProfile>>,
        options: AutoDjOptions,
        random: Random,
        picked: Int,
        onProgress: (Progress) -> Unit,
    ): Result? {
        val byId = profiles.associate { (s, p) -> p.songId to s }
        val grids = HashMap<String, SongGrid>()
        val unreadable = HashSet<String>()
        val gate = Semaphore(PARALLEL)
        val opts = options.copy(trueDoubleDrops = true)
        repeat(4) {
            val mix = AutoDjPlanner.generate(
                seed?.takeIf { it.songId !in unreadable },
                profiles.map { it.second }.filter { it.songId !in unreadable }, opts, random,
            )
            if (mix.order.size < 2) return null
            val missing = mix.order.filter { it.songId !in grids }
            val done = AtomicInteger(0)
            onProgress(Progress("Measuring beats", 0, missing.size))
            coroutineScope {
                missing.map { p ->
                    async {
                        gate.withPermit {
                            val g = runCatching {
                                Analysis.cachedGrid(p.songId) ?: run {
                                    val src = byId.getValue(p.songId).source as Track.Source.Navidrome
                                    val f = lib.fileFor(src)
                                    Analysis.gridFor(p.songId, { f })
                                }
                            }.getOrNull()
                            onProgress(Progress("Measuring beats", done.incrementAndGet(), missing.size))
                            p.songId to g
                        }
                    }
                }.awaitAll()
            }.forEach { (id, g) -> if (g != null) grids[id] = g else unreadable += id }
            if (mix.order.all { it.songId in grids }) {
                val plan = DjSetPlanner.plan(mix, mix.order.map { grids.getValue(it.songId) })
                return Result(mix, mix.order.map { byId.getValue(it.songId) }, plan,
                    analysed = profiles.size - unreadable.size, skipped = picked - profiles.size + unreadable.size)
            }
        }
        return null
    }
}
