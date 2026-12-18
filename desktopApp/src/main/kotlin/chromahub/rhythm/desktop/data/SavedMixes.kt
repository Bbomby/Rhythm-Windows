// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.data

import chromahub.rhythm.app.djmix.DjPlan
import chromahub.rhythm.app.djmix.DjSetAudio
import chromahub.rhythm.desktop.audio.NativePcmStream
import kotlinx.coroutines.runBlocking
import chromahub.rhythm.desktop.platform.AppDirs
import com.google.gson.JsonParser
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date

/**
 * Saved Auto DJ mixes, as the phone stores them (files/automixes/saved-*.json). They are copied into
 * %APPDATA%\Rhythm\mixes; the originals are never changed.
 */
object SavedMixes {
    val dir: File get() = File(AppDirs.config, "mixes").apply { mkdirs() }

    class Mix(val file: File, val plan: DjPlan, val songIds: List<String>) {
        val minutes get() = plan.length / plan.sampleRate / 60.0
        val name: String get() {
            // saved-<epoch ms, zero padded>.json
            val ms = file.nameWithoutExtension.substringAfterLast('-').toLongOrNull()
            val date = ms?.let { SimpleDateFormat("MMM d, yyyy h:mm a").format(Date(it)) }
            return "Mix" + (date?.let { " · $it" } ?: " · ${file.nameWithoutExtension}")
        }
        /** Navidrome song id of deck [i] ("SUBSONIC::id" in the file). */
        fun navidromeId(i: Int): String? = songIds.getOrNull(i)?.takeIf { it.startsWith("SUBSONIC::") }?.removePrefix("SUBSONIC::")
    }

    /** Newest first, by the time in the name (saved-* from the phone and recent-* generated here mixed). */
    fun list(): List<File> = dir.listFiles { f -> f.extension == "json" }.orEmpty()
        .sortedByDescending { it.nameWithoutExtension.substringAfterLast('-').toLongOrNull() ?: 0L }

    /** The set's sound through the DJ engine; the songs are fetched from Navidrome in full quality. [work] holds the decks. */
    fun audio(mix: Mix, work: File, library: NavidromeLibrary): DjSetAudio = DjSetAudio(mix.plan, work) { i ->
        val id = mix.navidromeId(i) ?: error("song ${i + 1} of the mix is not a Navidrome song")
        NativePcmStream(runBlocking { library.fileFor(Track.Source.Navidrome(id, null)) })
    }

    fun load(file: File): Mix {
        val o = JsonParser.parseString(file.readText()).asJsonObject
        val set = o.getAsJsonObject("set") ?: error("this mix was saved without its rendered set; open it once on the phone and save again")
        val plan = DjPlan.fromJson(set.getAsJsonObject("plan").toString())
        val ids = o.getAsJsonArray("songs").map { it.asString }
        require(plan.decks.map { it.trackId } == ids) { "the mix's songs and decks don't match" }
        return Mix(file, plan, ids)
    }

    /** Copy a mix file in (never moves or edits the original). */
    fun import(src: File): File {
        val dest = File(dir, src.name)
        if (!dest.exists()) src.copyTo(dest)
        return dest
    }
}
