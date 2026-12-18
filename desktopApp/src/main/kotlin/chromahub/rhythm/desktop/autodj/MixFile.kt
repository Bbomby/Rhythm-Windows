// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.autodj

import chromahub.rhythm.app.autodj.MixPlan
import chromahub.rhythm.app.visualizer.SongMap
import chromahub.rhythm.desktop.data.SavedMixes
import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import java.io.File

/**
 * Writes a generated mix in the phone's saved-mix format (autodj/SavedMixes.kt MixRecord, version 1), so the file
 * reads the same here, on the phone, and in the Mixes page. Generated mixes are "recent-<ms>.json"; like the phone,
 * the newest [RECENT] of them are kept, and mixes saved on the phone ("saved-*") are never removed.
 */
object MixFile {
    private const val VERSION = 1
    private const val RECENT = 20

    @Synchronized
    fun save(r: AutoDj.Result, now: Long = System.currentTimeMillis()): File {
        val dir = SavedMixes.dir
        val ids = r.mix.order.map { it.songId }
        val cues = ids.map { Analysis.cached(it) }
        val text = json(ids, r, cues)
        val last = dir.listFiles().orEmpty().mapNotNull { it.nameWithoutExtension.substringAfterLast('-').toLongOrNull() }.maxOrNull() ?: 0L
        val f = File(dir, "recent-${maxOf(now, last + 1).toString().padStart(15, '0')}.json")
        val half = File(dir, f.name + ".part")
        try {
            half.writeText(text)
            // what was written is read back before it counts
            check(SavedMixes.load(half).songIds == ids) { "the mix was not written completely" }
            if (!half.renameTo(f)) throw java.io.IOException("could not write the mix")
        } finally {
            half.delete()
        }
        dir.listFiles { x -> x.name.startsWith("recent-") && x.extension == "json" }.orEmpty()
            .sortedByDescending { it.name }.drop(RECENT).forEach { it.delete() }
        return f
    }

    private fun json(ids: List<String>, r: AutoDj.Result, cues: List<SongMap?>): String = JsonObject().apply {
        addProperty("version", VERSION)
        add("cues", JsonArray().also { a -> cues.forEach { a.add(it?.let(::cue) ?: JsonNull.INSTANCE) } })
        add("songs", JsonArray().also { a -> ids.forEach(a::add) })
        add("energy", JsonArray().also { a -> r.mix.energy.forEach(a::add) })
        r.mix.arc?.let { addProperty("arc", it.name) }
        add("blends", JsonArray().also { a -> r.mix.blends.forEach { a.add(blend(it)) } })
        val s = r.set
        add("set", JsonObject().apply {
            add("plan", s.plan.toJson())
            add("songs", JsonArray().also { a ->
                s.songs.forEach { x ->
                    a.add(JsonObject().apply {
                        addProperty("from", x.from); addProperty("to", x.to)
                        addProperty("songSeconds", x.songSeconds); addProperty("speed", x.speed)
                    })
                }
            })
            add("blends", JsonArray().also { a ->
                s.blends.forEach { x ->
                    a.add(JsonObject().apply {
                        addProperty("outMs", x.outMs); addProperty("inMs", x.inMs); addProperty("bars", x.bars)
                        addProperty("doubleDrop", x.doubleDrop); addProperty("matched", x.matched); addProperty("speed", x.speed)
                    })
                }
            })
        })
    }.toString()

    private fun cue(m: SongMap) = JsonObject().apply {
        addProperty("bpm", m.bpm); addProperty("duration", m.duration); addProperty("version", m.version)
        add("phrases", JsonArray().also { a -> m.phrases.forEach(a::add) })
        add("sections", JsonArray().also { a ->
            m.sections.forEach { s ->
                a.add(JsonObject().apply { addProperty("start", s.start); addProperty("end", s.end); addProperty("energy", s.energy); addProperty("kind", s.kind) })
            }
        })
    }

    private fun blend(p: MixPlan) = JsonObject().apply {
        addProperty("transitionPointMs", p.transitionPointMs); addProperty("startPositionMs", p.startPositionMs)
        addProperty("durationMs", p.durationMs); addProperty("tempoRatio", p.tempoRatio); addProperty("bassSwap", p.bassSwap)
        addProperty("bars", p.bars); addProperty("layered", p.layered); addProperty("fx", p.fx.name)
        addProperty("beatMs", p.beatMs); addProperty("mashup", p.mashup)
        p.pairing?.let { x ->
            add("pairing", JsonObject().apply {
                addProperty("ratio", x.ratio); addProperty("sub", x.sub); addProperty("rhythm", x.rhythm); addProperty("spectrum", x.spectrum)
                addProperty("lows", x.lowsFromOutgoing); addProperty("mids", x.midsFromOutgoing); addProperty("highs", x.highsFromOutgoing)
            })
        }
    }
}
