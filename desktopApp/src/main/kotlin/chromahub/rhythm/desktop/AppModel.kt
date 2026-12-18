// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import chromahub.rhythm.app.features.streaming.data.provider.ProviderAlbum
import chromahub.rhythm.app.features.streaming.data.provider.ProviderPlaylist
import chromahub.rhythm.app.djmix.DjSetAudio
import chromahub.rhythm.desktop.audio.FileSource
import chromahub.rhythm.desktop.audio.FrameSource
import chromahub.rhythm.desktop.audio.MixSource
import chromahub.rhythm.desktop.audio.NativePcmStream
import chromahub.rhythm.desktop.audio.PlayerEngine
import chromahub.rhythm.desktop.data.SavedMixes
import chromahub.rhythm.desktop.platform.AppDirs
import kotlinx.coroutines.runBlocking
import chromahub.rhythm.desktop.data.LocalLibrary
import chromahub.rhythm.desktop.data.NavidromeLibrary
import chromahub.rhythm.desktop.data.Track
import chromahub.rhythm.desktop.platform.DesktopContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

enum class Section(val label: String) { Folders("Folders"), Playlists("Playlists"), Mixes("Mixes"), AutoDj("Auto DJ"), Layers("Layers"), Albums("Albums"), Search("Search"), Mix("Random"), Starred("Favorites"), Queue("Queue"), Lyrics("Lyrics"), Settings("Settings") }

/** Everything the window shows; one per app. */
class AppModel {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val library = NavidromeLibrary()
    private val prefs = DesktopContext.getSharedPreferences("desktop_player", 0)

    val player = PlayerEngine { t ->
        when (val s = t.source) {
            is Track.Source.Navidrome -> FileSource.open(library.fileFor(s))
            is Track.Source.LocalFile -> FileSource.open(File(s.path))
            is Track.Source.Mix -> openMix(File(s.path))
        }
    }

    private fun openMix(file: File): FrameSource {
        val mix = SavedMixes.load(file)
        loadedMix = mix
        if (!library.isConnected()) error("sign in to Navidrome first: the mix's songs are on your server")
        val work = File(AppDirs.cache, "djset").apply { deleteRecursively(); mkdirs() }
        val audio = SavedMixes.audio(mix, work, library)
        return MixSource(mix.plan, audio)
    }

    // ---- ViPER: profiles copied from the phone into %APPDATA%\Rhythm\viper\<device>.json
    var lastCrossfadeSec = 6f
    // ---- chromatic aberration over the window, driven by the music (the phone's player effect)
    var chromaticOn by mutableStateOf(false); private set
    var chromaticIntensity by mutableStateOf(0.75f); private set
    fun setChromatic(on: Boolean, intensity: Float = chromaticIntensity) {
        chromaticOn = on; chromaticIntensity = intensity.coerceIn(0f, 1.5f)
        prefs.edit().putBoolean("chromatic", on).putFloat("chromatic_intensity", chromaticIntensity).apply()
    }

    // ---- equalizer (the phone's 10 bands and presets)
    var eqOn by mutableStateOf(false); private set
    var eqBands by mutableStateOf(List(10) { 0f }); private set
    var eqPreset by mutableStateOf("Flat"); private set
    fun setEq(on: Boolean, bands: List<Float> = eqBands, preset: String = eqPreset) {
        eqOn = on; eqBands = bands.map { it.coerceIn(-12f, 12f) }; eqPreset = preset
        player.eq.setBands(if (on) eqBands else null)
        prefs.edit().putBoolean("eq_enabled", on).putString("eq_bands", eqBands.joinToString(",")).putString("eq_preset", preset).apply()
    }
    fun setEqBand(i: Int, db: Float) = setEq(eqOn, eqBands.toMutableList().also { it[i] = Math.round(db * 2) / 2f }, "Custom")

    var viperOn by mutableStateOf(false)
    var viperProfile by mutableStateOf("bluetooth")
    var viperSummary by mutableStateOf("")
    val viperProfiles: List<String> get() =
        File(AppDirs.config, "viper").listFiles { f -> f.extension == "json" }.orEmpty().map { it.nameWithoutExtension }.sorted()

    fun setViper(on: Boolean, profile: String) {
        viperProfile = profile
        val cfg = if (!on) null else runCatching {
            chromahub.rhythm.app.util.GsonUtils.gson.fromJson(File(AppDirs.config, "viper/$profile.json").readText(),
                chromahub.rhythm.app.infrastructure.audio.viper.ViperMasterConfig::class.java)
        }.onFailure { System.err.println("W/Rhythm: ViPER profile $profile: ${it.message}") }.getOrNull()
        viperOn = cfg != null
        player.viper.setConfig(cfg)
        viperSummary = cfg?.let { c ->
            val on = listOf(
                "AnalogX" to c.analogX.enabled, "Spectrum Extension" to c.spectrumExtension.enabled, "Tube Simulator" to c.tubeSimulator.enabled,
                "ViPER Bass" to c.viperBass.enabled, "ViPER Clarity" to c.viperClarity.enabled, "FireEqualizer" to c.fireEqualizer.enabled,
                "Convolver" to c.convolver.enabled, "Reverb" to c.reverberation.enabled, "Field Surround" to c.fieldSurround.enabled,
                "Dynamic System" to c.dynamicSystem.enabled, "FET Compressor" to c.fetCompressor.enabled, "Headphone DDC" to c.viperDdc.enabled,
            ).filter { it.second }.joinToString(", ") { it.first }
            "On: " + on.ifEmpty { "nothing besides the output limiter" }
        }.orEmpty()
        prefs.edit().putBoolean("viper_enabled", viperOn).putString("viper_profile", profile).apply()
    }

    // ---- lyrics of what is heard now (inside a mix: that song's, untimed)
    var lyrics by mutableStateOf<chromahub.rhythm.desktop.data.Lyrics.Result?>(null)
    var lyricsFor by mutableStateOf<String?>(null)

    /** The song being heard inside a playing mix (null when no mix plays), and its number in the mix. */
    var mixSong by mutableStateOf<Track?>(null)
    var mixSongNumber by mutableStateOf(0)
    /** Where the song heard inside the mix came in, in ms of the mix (for the visualizer's layer entry rules). */
    var mixSongStartMs by mutableStateOf(0L)
    private var loadedMix: SavedMixes.Mix? = null
    /** The saved mix being played (its DJ plan), for the visualizer's blend effects. */
    val currentMix: SavedMixes.Mix? get() = loadedMix

    /** Deck heard at [frame]: the most recent one to come in that has not stopped. */
    private fun deckAt(m: SavedMixes.Mix, frame: Long): Int {
        var best = -1; var bestStart = -1L
        m.plan.decks.forEachIndexed { i, d ->
            val start = d.events.first().at
            val stop = d.events.lastOrNull { it.op == chromahub.rhythm.app.djmix.DjPlan.Op.STOP }?.at ?: Long.MAX_VALUE
            if (frame in start until stop && start >= bestStart) { best = i; bestStart = start }
        }
        return best
    }

    private suspend fun loadLyrics(t: Track, timed: Boolean = true) {
        lyricsFor = t.id; lyrics = null
        val r = runCatching { chromahub.rhythm.desktop.data.Lyrics.forTrack(t, library) }.getOrNull()
        if (lyricsFor != t.id) return
        lyrics = if (timed || r?.synced == null) r
            else chromahub.rhythm.desktop.data.Lyrics.Result(null, r.synced.joinToString("\n") { it.text }, r.source)
    }

    var mixes by mutableStateOf<List<SavedMixes.Mix>>(emptyList())
    /** The Auto DJ page (the phone's Auto DJ and Magic DJ). */
    val autoDj = chromahub.rhythm.desktop.autodj.AutoDjModel(this)
    // ---- play / pause, and the queue kept across restarts (%APPDATA%\\Rhythm\\session.json)
    /** A short message under the player (cleared after a few seconds). */
    var notice by mutableStateOf<String?>(null)
    private val sessionFile get() = File(AppDirs.config, "session.json")

    private fun note(msg: String) {
        notice = msg
        scope.launch { kotlinx.coroutines.delay(6000); if (notice == msg) notice = null }
    }

    /** The player's Play/Pause button: with nothing queued it brings back the last session, or says so. */
    fun playPause() {
        if (player.state.value.queue.isNotEmpty()) { player.togglePause(); return }
        if (!restoreSession()) note("Nothing queued: pick a playlist, mix or Auto DJ")
    }

    fun saveSession() = runCatching {
        val s = player.state.value
        if (s.queue.isEmpty()) return@runCatching
        val arr = org.json.JSONArray()
        s.queue.take(2000).forEach { t ->
            val o = org.json.JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artist).put("album", t.album)
                .put("durationMs", t.durationMs).put("artUrl", t.artUrl ?: "").put("genre", t.genre ?: "").put("year", t.year ?: 0)
            when (val src = t.source) {
                is Track.Source.Navidrome -> o.put("kind", "navidrome").put("songId", src.songId).put("suffix", src.suffix ?: "")
                is Track.Source.LocalFile -> o.put("kind", "file").put("path", src.path)
                is Track.Source.Mix -> o.put("kind", "mix").put("path", src.path)
            }
            arr.put(o)
        }
        val o = org.json.JSONObject().put("queue", arr).put("index", s.index).put("positionMs", s.positionMs)
        val tmp = File(sessionFile.path + ".tmp"); tmp.writeText(o.toString())
        java.nio.file.Files.move(tmp.toPath(), sessionFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    private fun restoreSession(): Boolean = runCatching {
        if (!sessionFile.isFile) return false
        val o = org.json.JSONObject(sessionFile.readText())
        val a = o.getJSONArray("queue")
        val tracks = (0 until a.length()).mapNotNull { i ->
            val t = a.getJSONObject(i)
            val src = when (t.optString("kind")) {
                "navidrome" -> Track.Source.Navidrome(t.getString("songId"), t.optString("suffix").ifBlank { null })
                "file" -> Track.Source.LocalFile(t.getString("path"))
                "mix" -> Track.Source.Mix(t.getString("path"))
                else -> return@mapNotNull null
            }
            Track(t.getString("id"), t.optString("title"), t.optString("artist"), t.optString("album"), t.optLong("durationMs"),
                t.optString("artUrl").ifBlank { null }, src, genre = t.optString("genre").ifBlank { null }, year = t.optInt("year").takeIf { it > 0 })
        }
        if (tracks.isEmpty()) return false
        if (tracks.any { it.source is Track.Source.Navidrome || it.source is Track.Source.Mix } && !library.isConnected()) {
            note("Sign in to Navidrome to play your last queue")
            return true
        }
        val index = o.optInt("index").coerceIn(0, tracks.lastIndex)
        player.setQueue(tracks, index)
        val pos = o.optLong("positionMs")
        if (pos > 3000) player.seekTo(pos)
        note("Picked up where you left off")
        true
    }.getOrElse { false }

    /** The phone's visualizer scenes and layers, followed by every visualizer window (live.txt). */
    /** The visualizer add-on, when it is built in (null in the core build). */
    val viz: chromahub.rhythm.desktop.addon.VisualizerAddon? = chromahub.rhythm.desktop.addon.VisualizerAddon.load(this)
    fun refreshMixes() = task { mixes = SavedMixes.list().mapNotNull { f -> runCatching { SavedMixes.load(f) }.getOrNull() } }
    fun importMix(f: File) = task { SavedMixes.import(f); mixes = SavedMixes.list().mapNotNull { runCatching { SavedMixes.load(it) }.getOrNull() } }
    fun playMix(m: SavedMixes.Mix) = player.setQueue(listOf(Track(
        id = "mix:" + m.file.name, title = m.name, artist = "${m.songIds.size} songs · Auto DJ", album = "Saved mix",
        durationMs = (m.plan.length * 1000 / m.plan.sampleRate), artUrl = null, source = Track.Source.Mix(m.file.absolutePath),
    )))

    var connected by mutableStateOf(library.isConnected())
    /** Signed in to Navidrome, or chose to use local files only. */
    var ready by mutableStateOf(connected || prefs.getBoolean("local_only", false))
    var section by mutableStateOf(if (connected) Section.Playlists else Section.Folders)
    var folder by mutableStateOf<LocalLibrary.Listing?>(null)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    var playlists by mutableStateOf<List<ProviderPlaylist>>(emptyList())
    var albums by mutableStateOf<List<ProviderAlbum>>(emptyList())
    /** An opened playlist/album or a search result. */
    var detailTitle by mutableStateOf<String?>(null)
    var detailTracks by mutableStateOf<List<Track>>(emptyList())
    var searchQuery by mutableStateOf("")
    var searchResults by mutableStateOf<List<Track>>(emptyList())
    var mixTracks by mutableStateOf<List<Track>>(emptyList())
    var starredTracks by mutableStateOf<List<Track>>(emptyList())

    init {
        viz?.start()
        // keep the queue for the next start: on song changes and every 15 s while playing
        scope.launch {
            player.state.map { it.queue.size to it.index }.distinctUntilChanged().collect { saveSession() }
        }
        scope.launch {
            while (true) { kotlinx.coroutines.delay(15_000); if (player.state.value.playing) saveSession() }
        }
        // restore the sound settings (speed 0.85-0.9 is the usual)
        player.setSpeed(prefs.getFloat("speed", 1f))
        player.setPitch(prefs.getFloat("pitch", 1f))
        player.setVolume(prefs.getFloat("volume", 0.8f))
        player.setExclusive(prefs.getBoolean("exclusive", true))
        player.setLinkPitch(prefs.getBoolean("link_pitch", false))
        if (player.state.value.linkPitch) player.setSpeed(prefs.getFloat("speed", 1f))
        lastCrossfadeSec = prefs.getFloat("crossfade_sec", 6f)
        player.setCrossfade(if (prefs.getBoolean("crossfade", false)) lastCrossfadeSec else 0f)
        player.setCrossfadeOnSkip(prefs.getBoolean("crossfade_on_skip", true))
        player.setSkipSilence(prefs.getBoolean("skip_silence", false))
        player.setRepeatAll(prefs.getBoolean("repeat_all", false))
        setViper(prefs.getBoolean("viper_enabled", false), prefs.getString("viper_profile", null) ?: "bluetooth")
        setChromatic(prefs.getBoolean("chromatic", false), prefs.getFloat("chromatic_intensity", 0.75f))
        setEq(prefs.getBoolean("eq_enabled", false),
            prefs.getString("eq_bands", null)?.split(',')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 10 } ?: List(10) { 0f },
            prefs.getString("eq_preset", null) ?: "Flat")
        // fetch the next song while this one plays, so the change is gapless
        scope.launch {
            player.state.map { it.queue.getOrNull(it.index + 1) }.distinctUntilChanged().collect { next ->
                (next?.source as? Track.Source.Navidrome)?.let { runCatching { library.fileFor(it) } }
            }
        }
        scope.launch {
            player.state.map { listOf(it.speed, it.pitch, it.volume, it.crossfadeSec) to listOf(it.exclusive, it.linkPitch, it.crossfadeOnSkip, it.skipSilence, it.repeatAll) }
                .distinctUntilChanged().collect { (v, b) ->
                    prefs.edit().putFloat("speed", v[0]).putFloat("pitch", v[1]).putFloat("volume", v[2])
                        .putBoolean("crossfade", v[3] > 0f).putFloat("crossfade_sec", if (v[3] > 0f) v[3] else lastCrossfadeSec)
                        .putBoolean("exclusive", b[0]).putBoolean("link_pitch", b[1]).putBoolean("crossfade_on_skip", b[2])
                        .putBoolean("skip_silence", b[3]).putBoolean("repeat_all", b[4]).apply()
                }
        }
        if (connected) refreshHome() else if (ready) openFolder(null)
        // now playing for other local tools (a stream overlay, for example): %LOCALAPPDATA%\Rhythm\nowplaying.json
        scope.launch {
            val f = File(AppDirs.cache.parentFile, "nowplaying.json")
            while (true) {
                val s = player.state.value
                val t = if (s.current?.source is Track.Source.Mix) mixSong ?: s.current else s.current
                runCatching {
                    val o = org.json.JSONObject()
                        .put("app", "Rhythm for Windows").put("playing", s.playing && t != null)
                        .put("title", t?.title.orEmpty()).put("artist", t?.artist.orEmpty()).put("album", t?.album.orEmpty())
                        .put("position_ms", s.positionMs).put("updated", System.currentTimeMillis())
                    val tmp = File(f.path + ".tmp"); tmp.writeText(o.toString()); java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }
                kotlinx.coroutines.delay(3000)
            }
        }
        // lyrics follow the song being heard
        scope.launch {
            player.state.map { s -> if (s.current?.source is Track.Source.Mix) null else s.current }.distinctUntilChanged { a, b -> a?.id == b?.id }
                .collect { t -> if (t != null) loadLyrics(t) }
        }
        scope.launch {
            snapshotFlow { mixSong }.collect { t -> if (t != null) loadLyrics(t, timed = false) }
        }
        // inside a mix: which song is on now
        scope.launch {
            player.state.map { s -> (s.current?.source as? Track.Source.Mix)?.let { s.positionMs } }.distinctUntilChanged().collect { pos ->
                val m = loadedMix
                if (pos == null || m == null) { mixSong = null; return@collect }
                val i = deckAt(m, pos * m.plan.sampleRate / 1000)
                if (i < 0 || i + 1 == mixSongNumber) return@collect
                mixSongNumber = i + 1
                mixSongStartMs = m.plan.decks[i].events.first().at * 1000 / m.plan.sampleRate
                mixSong = m.navidromeId(i)?.let { library.songInfo(it) }
            }
        }
    }

    private fun task(block: suspend () -> Unit): Job = scope.launch {
        busy = true; error = null
        try { block() } catch (e: Exception) { error = e.message ?: e.toString() } finally { busy = false }
    }

    fun login(url: String, user: String, password: String) = task {
        library.login(url, user, password).getOrThrow()
        connected = true; ready = true; section = Section.Playlists
        refreshHome()
    }

    fun logout() { library.logout(); connected = false; playlists = emptyList(); albums = emptyList(); section = Section.Folders }

    fun useLocalOnly() { prefs.edit().putBoolean("local_only", true).apply(); ready = true; section = Section.Folders; openFolder(null) }
    fun showSignIn() { ready = false }

    /** Default: the music share (X:\) if mapped, else the user's Music folder. */
    fun openFolder(dir: File?) = task {
        val d = dir ?: File(prefs.getString("last_folder", null) ?: "X:\\").takeIf { it.isDirectory }
            ?: File(System.getProperty("user.home"), "Music")
        folder = LocalLibrary.list(d)
        prefs.edit().putString("last_folder", d.absolutePath).apply()
    }

    fun refreshHome() = if (!connected) null else task {
        playlists = library.playlists()
        albums = library.albums("newest", 300)
    }

    fun open(section: Section) {
        this.section = section
        detailTitle = null
        when (section) {
            Section.Mix -> if (mixTracks.isEmpty() && connected) newMix()
            Section.Starred -> if (connected) task { starredTracks = library.starred() }
            Section.Folders -> if (folder == null) openFolder(null)
            Section.Mixes -> refreshMixes()
            else -> {}
        }
    }

    fun openPlaylist(p: ProviderPlaylist) = task { detailTracks = library.playlistTracks(p.providerId); detailTitle = p.name }
    fun openAlbum(a: ProviderAlbum) = task { detailTracks = library.albumTracks(a.providerId); detailTitle = "${a.title} · ${a.artist}" }
    fun closeDetail() { detailTitle = null }
    fun search(q: String) { searchQuery = q; if (q.isNotBlank()) task { searchResults = library.search(q) } }
    fun newMix() = task { mixTracks = library.random(150) }

    fun playAll(tracks: List<Track>, start: Int = 0, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        if (shuffle) player.setQueue(tracks.shuffled(), 0) else player.setQueue(tracks, start)
    }

    /** `Rhythm.exe --play <file or folder>`: open the folder and play from that file (or the folder's first song). */
    fun playPath(f: File) = task {
        val dir = if (f.isDirectory) f else f.parentFile ?: return@task
        val l = LocalLibrary.list(dir)
        folder = l; section = Section.Folders
        val start = l.tracks.indexOfFirst { (it.source as? Track.Source.LocalFile)?.path?.let { p -> File(p) } == f }.coerceAtLeast(0)
        playAll(l.tracks, start)
    }

    fun enqueue(t: Track) {
        val s = player.state.value
        if (s.queue.isEmpty()) player.setQueue(listOf(t)) else player.appendToQueue(listOf(t))
    }
}
