// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger

/** Folders on disk or the network share (X:\ = \\techsyn\music), read with jaudiotagger. */
object LocalLibrary {
    val audioExt = setOf("flac", "mp3", "m4a", "aac", "alac", "wav", "ogg", "oga", "opus", "aiff", "aif")

    init { Logger.getLogger("org.jaudiotagger").level = Level.OFF }

    data class Listing(val dir: File, val folders: List<File>, val tracks: List<Track>)

    suspend fun list(dir: File): Listing = withContext(Dispatchers.IO) {
        val kids = dir.listFiles()?.toList().orEmpty()
        val folders = kids.filter { it.isDirectory && !it.isHidden }.sortedBy { it.name.lowercase() }
        val files = kids.filter { it.isFile && it.extension.lowercase() in audioExt }.sortedBy { it.name.lowercase() }
        Listing(dir, folders, files.map(::track))
    }

    fun track(f: File): Track {
        val fallbackTitle = f.nameWithoutExtension
        return runCatching {
            val af = AudioFileIO.read(f)
            val h = af.audioHeader
            val t = af.tag
            fun tag(k: FieldKey) = runCatching { t?.getFirst(k) }.getOrNull()?.takeIf { it.isNotBlank() }
            Track(
                id = "file:" + f.absolutePath,
                title = tag(FieldKey.TITLE) ?: fallbackTitle,
                artist = tag(FieldKey.ARTIST) ?: tag(FieldKey.ALBUM_ARTIST) ?: "Unknown artist",
                album = tag(FieldKey.ALBUM) ?: f.parentFile?.name.orEmpty(),
                durationMs = (h.preciseTrackLength * 1000).toLong(),
                artUrl = if (t?.firstArtwork != null) "local:" + f.absolutePath else null,
                source = Track.Source.LocalFile(f.absolutePath),
                sampleRate = h.sampleRateAsNumber,
                codec = f.extension.uppercase(),
                genre = tag(FieldKey.GENRE),
                year = tag(FieldKey.YEAR)?.take(4)?.toIntOrNull(),
            )
        }.getOrElse {
            Track("file:" + f.absolutePath, fallbackTitle, "Unknown artist", f.parentFile?.name.orEmpty(), 0, null,
                Track.Source.LocalFile(f.absolutePath), codec = f.extension.uppercase())
        }
    }

    /** Embedded cover art bytes, for ArtCache ("local:" URLs). */
    fun embeddedArt(path: String): ByteArray? = runCatching { AudioFileIO.read(File(path)).tag?.firstArtwork?.binaryData }.getOrNull()
}
