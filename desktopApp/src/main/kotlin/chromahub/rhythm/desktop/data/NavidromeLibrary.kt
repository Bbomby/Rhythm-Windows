// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.data

import chromahub.rhythm.app.features.streaming.data.provider.ProviderAlbum
import chromahub.rhythm.app.features.streaming.data.provider.ProviderPlaylist
import chromahub.rhythm.app.features.streaming.data.provider.ProviderSong
import chromahub.rhythm.app.features.streaming.data.provider.SubsonicApiClient
import chromahub.rhythm.desktop.platform.AppDirs
import chromahub.rhythm.desktop.platform.DesktopContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Navidrome through the Android app's own Subsonic client; songs are cached as original files. */
class NavidromeLibrary {
    val client = SubsonicApiClient(DesktopContext)
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val inFlight = ConcurrentHashMap<String, Any>()

    fun isConnected() = client.isConnected()
    fun serverUrl() = client.getServerUrl()
    fun username() = client.getUsername()

    suspend fun login(url: String, user: String, password: String) = client.login(url, user, password, saveCredentials = true)
    fun logout() = client.logout()

    suspend fun playlists(): List<ProviderPlaylist> = client.getPlaylists(500).getOrThrow()
    suspend fun playlistTracks(id: String): List<Track> = client.getPlaylistSongs(id, 5000).getOrThrow().map(::toTrack)
    suspend fun albums(type: String = "newest", limit: Int = 200): List<ProviderAlbum> = client.getAlbumList(type, limit).getOrThrow()
    suspend fun albumTracks(id: String): List<Track> = client.getAlbumSongs(id, 500).getOrThrow().map(::toTrack)
    suspend fun search(q: String): List<Track> = client.searchSongs(q, 100).getOrThrow().map(::toTrack)
    suspend fun searchAlbums(q: String): List<ProviderAlbum> = client.searchAlbums(q, 50).getOrThrow()
    suspend fun random(n: Int = 100): List<Track> = client.getRandomSongs(n).getOrThrow().map(::toTrack)
    suspend fun starred(): List<Track> = client.getStarredSongs().getOrThrow().map(::toTrack)

    private val infoCache = ConcurrentHashMap<String, Track>()

    /** One song's details by id (getSong), cached. Built from the client's signed stream URL. */
    suspend fun songInfo(id: String): Track? = infoCache[id] ?: withContext(Dispatchers.IO) {
        runCatching {
            val url = client.buildStreamUrl(id)?.replace("/rest/stream.view", "/rest/getSong.view") ?: return@runCatching null
            val body = http.newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }
            val song = org.json.JSONObject(body).getJSONObject("subsonic-response").getJSONObject("song")
            Track(
                id = "nd:$id", title = song.optString("title"), artist = song.optString("artist"), album = song.optString("album"),
                durationMs = song.optLong("duration") * 1000,
                artUrl = song.optString("coverArt").takeIf { it.isNotEmpty() }?.let { client.buildCoverArtUrl(it) },
                source = Track.Source.Navidrome(id, song.optString("suffix").ifEmpty { null }),
                sampleRate = song.optInt("samplingRate").takeIf { it > 0 }, codec = song.optString("suffix").ifEmpty { null },
                genre = song.optString("genre").ifEmpty { null }, year = song.optInt("year").takeIf { it > 0 },
            ).also { infoCache[id] = it }
        }.getOrNull()
    }

    fun toTrack(p: ProviderSong) = Track(
        id = "nd:" + p.providerId,
        title = p.title,
        artist = p.artist,
        album = p.album,
        durationMs = p.durationMs,
        artUrl = p.artworkUrl,
        source = Track.Source.Navidrome(p.providerId, p.codec),
        sampleRate = p.sampleRate,
        codec = p.codec,
        genre = p.genre,
        year = p.year,
    )

    /** Every song on the server (album by album, as the phone syncs its library). */
    suspend fun allSongs(): List<Track> = client.fetchLibrarySongs(limit = 100_000).getOrThrow().map(::toTrack)

    /**
     * A small transcode (128 kbps MP3) of a song into [dir], for analysis: the analyser works at a low rate anyway and
     * a lossless file is tens of megabytes. The caller deletes it.
     */
    suspend fun lightFile(songId: String, dir: File): File = withContext(Dispatchers.IO) {
        val url = client.buildStreamUrl(songId, maxBitRateKbps = 128, format = "mp3") ?: error("not signed in to Navidrome")
        val dest = File(dir.apply { mkdirs() }, songId.filter { it.isLetterOrDigit() || it == '-' || it == '_' } + ".mp3")
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) error("Navidrome returned HTTP ${r.code}")
            val ct = r.header("Content-Type").orEmpty()
            if (ct.contains("xml") || ct.contains("json")) error("Navidrome refused the stream: " + r.body.string().take(200))
            dest.outputStream().use { o -> r.body.byteStream().copyTo(o, 1 shl 16) }
        }
        dest
    }

    /** The original file (no transcoding: format "raw"), downloaded once into %LOCALAPPDATA%\Rhythm\cache\songs. */
    suspend fun fileFor(src: Track.Source.Navidrome): File = withContext(Dispatchers.IO) {
        val ext = (src.suffix ?: "audio").lowercase().filter { it.isLetterOrDigit() }.ifEmpty { "audio" }
        val safeId = src.songId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        val dest = File(AppDirs.songs, "$safeId.$ext")
        if (dest.isFile && dest.length() > 0) return@withContext dest
        val lock = inFlight.computeIfAbsent(safeId) { Any() }
        synchronized(lock) {
            if (dest.isFile && dest.length() > 0) return@synchronized
            val url = client.buildStreamUrl(src.songId, maxBitRateKbps = 0, format = "raw") ?: error("not signed in to Navidrome")
            val part = File(dest.path + ".part")
            http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) error("Navidrome returned HTTP ${r.code}")
                val ct = r.header("Content-Type").orEmpty()
                if (ct.contains("xml") || ct.contains("json")) error("Navidrome refused the stream: " + r.body.string().take(200))
                part.outputStream().use { o -> r.body.byteStream().copyTo(o, 1 shl 16) }
            }
            if (!part.renameTo(dest)) { dest.delete(); part.renameTo(dest) }
        }
        inFlight.remove(safeId)
        dest
    }
}
