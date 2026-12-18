// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File

/** Lyrics for the desktop: from Navidrome (as on the phone) or from the file (tag or a .lrc beside it). */
object Lyrics {
    data class Line(val ms: Long, val text: String)
    class Result(val synced: List<Line>?, val plain: String?, val source: String)

    private val time = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val wordTag = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")
    private val offsetTag = Regex("""^\[offset:\s*([+-]?\d+)]""", RegexOption.IGNORE_CASE)

    /** LRC to timed lines; null if the text has no time tags. Word timings are dropped (line level). */
    fun parseLrc(text: String): List<Line>? {
        var offset = 0L
        val lines = ArrayList<Line>()
        for (raw in text.lineSequence()) {
            val l = raw.trim()
            offsetTag.find(l)?.let { offset = it.groupValues[1].toLongOrNull() ?: 0; return@let }
            val stamps = time.findAll(l).toList()
            if (stamps.isEmpty() || stamps.first().range.first != 0) continue
            val words = l.substring(stamps.last().range.last + 1).replace(wordTag, "").replace(Regex("\\s+"), " ").trim()
            for (m in stamps) {
                val (mm, ss, frac) = m.destructured
                val f = when (frac.length) { 0 -> 0L; 1 -> frac.toLong() * 100; 2 -> frac.toLong() * 10; else -> frac.take(3).toLong() }
                lines += Line(mm.toLong() * 60_000 + ss.toLong() * 1000 + f - offset, words)
            }
        }
        return lines.sortedBy { it.ms }.takeIf { it.isNotEmpty() }
    }

    private fun result(text: String?, source: String): Result? {
        if (text.isNullOrBlank()) return null
        val synced = parseLrc(text)
        return Result(synced, if (synced == null) text.trim() else null, source)
    }

    suspend fun forTrack(t: Track, lib: NavidromeLibrary): Result? = withContext(Dispatchers.IO) {
        when (val s = t.source) {
            is Track.Source.Navidrome -> {
                val d = lib.client.getLyrics(s.songId, t.artist, t.title).getOrNull() ?: return@withContext null
                result(d.getSyncedLyricsOrNull(), "Navidrome") ?: result(d.getPlainLyricsOrNull(), "Navidrome")
            }
            is Track.Source.LocalFile -> {
                val f = File(s.path)
                val lrc = File(f.parentFile, f.nameWithoutExtension + ".lrc")
                (if (lrc.isFile) result(lrc.readText(), "LRC file") else null)
                    ?: result(runCatching { AudioFileIO.read(f).tag?.getFirst(FieldKey.LYRICS) }.getOrNull(), "File tag")
            }
            is Track.Source.Mix -> null
        }
    }
}
