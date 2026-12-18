// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop

import androidx.compose.ui.graphics.asSkiaBitmap
import chromahub.rhythm.desktop.audio.NativeAudio
import chromahub.rhythm.desktop.audio.PlayerEngine
import chromahub.rhythm.desktop.data.LocalLibrary
import chromahub.rhythm.desktop.data.Track
import java.io.File

/** Silent end-to-end player check: shared mode, volume 0. Prints what it sees; exit code 1 on failure. */
fun main(args: Array<String>) {
    check(NativeAudio.loaded) { "native library not loaded" }
    // the visualizer add-on's checks (-Pblendfx, -Pvizseed, -Pvizscene, -Pviz), when it is built in
    val addon = runCatching { Class.forName("chromahub.rhythm.desktop.viz.VizSelfTestKt").getMethod("vizSelfTest").invoke(null) as Boolean }.getOrDefault(false)
    if (addon) return
    System.getProperty("mix")?.let { path ->
        val m = chromahub.rhythm.desktop.data.SavedMixes.load(File(path))
        println("mix: ${m.name} | ${m.songIds.size} songs | ${m.plan.decks.size} decks | %.1f min at %d Hz | first id ${m.navidromeId(0)}".format(m.minutes, m.plan.sampleRate))
        System.exit(0)
    }
    System.getProperty("chromatest")?.let { out ->
        // the chromatic aberration shader compiles and splits a test picture; the bands follow a kick drum
        val bands = chromahub.rhythm.desktop.audio.AudioBands()
        val rate = 48_000; chromahub.rhythm.desktop.audio.Tap.rate = rate
        val chunk = FloatArray(800 * 2) // one 60 fps frame of audio
        var maxLow = 0f; var maxHigh = 0f; var beats = 0; var t = 0
        repeat(240) { fr ->
            for (i in 0 until 800) {
                val s = t + i; val inBeat = (s % (rate / 2)) < rate / 20 // a 50 ms 55 Hz kick twice a second
                val v = (if (inBeat) 0.6 * Math.sin(2 * Math.PI * 55 * s / rate) else 0.0) + 0.02 * Math.sin(2 * Math.PI * 6000 * s / rate)
                chunk[i * 2] = v.toFloat(); chunk[i * 2 + 1] = v.toFloat()
            }
            t += 800
            chromahub.rhythm.desktop.audio.Tap.push(chunk, 0, chunk.size)
            val before = bands.beat
            bands.update(0)
            if (fr > 60) { maxLow = maxOf(maxLow, bands.low); maxHigh = maxOf(maxHigh, bands.high); if (bands.beat == 1f && before < 1f) beats++ }
        }
        println("bands: bass peak %.2f, highs peak %.2f, beats seen %d in 3 s (kicks: 6)".format(maxLow, maxHigh, beats))
        val fx = org.jetbrains.skia.RuntimeEffect.makeForShader(chromahub.rhythm.desktop.ui.CHROMATIC_SKSL_FOR_TEST)
        val b = org.jetbrains.skia.RuntimeShaderBuilder(fx)
        val w = 480; val h = 270
        b.uniform("size", w.toFloat(), h.toFloat()); b.uniform("amp", 14f, 6f, 12f); b.uniform("time", 1f)
        val surf = org.jetbrains.skia.Surface.makeRasterN32Premul(w, h)
        val c = surf.canvas
        c.clear(0xFF101018.toInt())
        val src = org.jetbrains.skia.Surface.makeRasterN32Premul(w, h).also { s2 ->
            s2.canvas.clear(0xFF101018.toInt())
            val white = org.jetbrains.skia.Paint().apply { color = 0xFFFFFFFF.toInt() }
            s2.canvas.drawCircle(150f, 135f, 70f, white)
            s2.canvas.drawRect(org.jetbrains.skia.Rect.makeXYWH(280f, 70f, 120f, 130f), white)
        }.makeImageSnapshot()
        c.drawImage(src, 0f, 0f, org.jetbrains.skia.Paint().apply { imageFilter = org.jetbrains.skia.ImageFilter.makeRuntimeShader(b, "content", null) })
        File(out).writeBytes(surf.makeImageSnapshot().encodeToData()!!.bytes)
        val okBands = maxLow > 0.5f && beats in 4..8
        println(if (okBands) "CHROMATIC OK, picture: $out" else "CHROMATIC bands FAILED")
        System.exit(if (okBands) 0 else 1)
    }
    System.getProperty("eqtest")?.let { name ->
        // each band's gain with a preset (-Peqtest=<preset>): a tone at each band frequency through the EQ stage
        val bands = chromahub.rhythm.desktop.audio.EqStage.PRESETS.first { it.first.equals(name, true) }.second
        val rate = 48_000; var ok = true
        chromahub.rhythm.desktop.audio.EqStage.FREQS.forEachIndexed { i, hz ->
            val eq = chromahub.rhythm.desktop.audio.EqStage(); eq.setBands(bands)
            val n = rate; val buf = FloatArray(n * 2)
            for (f in 0 until n) { val v = (0.25 * Math.sin(2 * Math.PI * hz * f / rate)).toFloat(); buf[f * 2] = v; buf[f * 2 + 1] = v }
            eq.process(buf, n * 2, rate)
            var sIn = 0.0; var sOut = 0.0
            for (f in n / 2 until n) { val x = 0.25 * Math.sin(2 * Math.PI * hz * f / rate); sIn += x * x; sOut += buf[f * 2].toDouble().let { it * it } }
            val db = 10 * Math.log10(sOut / sIn)
            val finite = buf.all { it.isFinite() }
            if (!finite) ok = false
            println("%6d Hz  set %+5.1f dB  measured %+6.2f dB%s".format(hz, bands[i], db, if (finite) "" else "  NOT FINITE"))
        }
        System.exit(if (ok) 0 else 1)
    }
    System.getProperty("autodj")?.let { spec ->
        autoDjTest(spec)
        return
    }
    val tracks = args.map { LocalLibrary.track(File(it)) }
    require(tracks.size >= 2) { "give two audio files" }
    tracks.forEach { println("track: ${it.title} | ${it.artist} | ${it.durationMs} ms | ${it.sampleRate} Hz | art=${it.artUrl != null}") }
    val p = PlayerEngine { t -> chromahub.rhythm.desktop.audio.FileSource.open(File((t.source as Track.Source.LocalFile).path)) }
    p.setExclusive(false); p.setVolume(0f); p.setSpeed(0.85f)
    var ok = true
    fun expect(what: String, cond: Boolean) { println((if (cond) "PASS " else "FAIL ") + what); ok = ok && cond }

    p.setQueue(tracks, 0)
    Thread.sleep(3000)
    val s1 = p.state.value
    println("after 3 s: pos=${s1.positionMs} ms playing=${s1.playing} output='${s1.output}' format='${s1.format}' error=${s1.error}")
    expect("plays at 0.85x (about 2.5 s of song in 3 s)", s1.positionMs in 1800..2900)

    p.seekTo(10_000); Thread.sleep(1000)
    expect("seek to 10 s", p.state.value.positionMs in 10_000..11_500)

    p.setPaused(true); Thread.sleep(300); val a = p.state.value.positionMs; Thread.sleep(800)
    expect("pause holds position", p.state.value.positionMs - a < 100)
    p.setPaused(false)

    // jump near the end of track 1 and let it roll into track 2 without a gap
    val d1 = p.state.value.durationMs
    p.seekTo(d1 - 1500); Thread.sleep(3500)
    val s2 = p.state.value
    println("after end of track 1: index=${s2.index} pos=${s2.positionMs} ms")
    expect("rolled on to track 2", s2.index == 1 && s2.positionMs in 100..2500)
    if (System.getProperty("effects") != null) {
        // ViPER with the phone's profile on a test tone: changes the sound, stays finite and in range
        val prof = File(System.getenv("APPDATA"), "Rhythm/viper/bluetooth.json")
        val cfg = chromahub.rhythm.app.util.GsonUtils.gson.fromJson(prof.readText(), chromahub.rhythm.app.infrastructure.audio.viper.ViperMasterConfig::class.java)
        val v = chromahub.rhythm.desktop.audio.ViperStage(); v.setConfig(cfg)
        val buf = FloatArray(96000 * 2) { i -> (0.3 * Math.sin(2 * Math.PI * 440 * (i / 2) / 96000.0)).toFloat() }
        val orig = buf.copyOf()
        for (o in 0 until buf.size step 8192) {
            val n = minOf(8192, buf.size - o); val part = buf.copyOfRange(o, o + n); v.process(part, n, 96000); part.copyInto(buf, o)
        }
        val diff = buf.indices.maxOf { kotlin.math.abs(buf[it] - orig[it]) }
        expect("ViPER (phone profile) changes the sound, output finite and within ±1 (max diff %.3f)".format(diff),
            diff > 0.001f && buf.all { it.isFinite() && kotlin.math.abs(it) <= 1.0001f })
        // skip silence: 1 s tone, 3 s silence, 1 s tone -> about 0.1 + 0.2*2.9 = 0.68 s of the silence kept
        val sk = chromahub.rhythm.desktop.audio.SilenceSkipper(); sk.enabled = true; sk.reset(48000)
        val sig = FloatArray(48000 * 5 * 2) { i -> val t = (i / 2) / 48000.0; if (t < 1 || t >= 4) 0.3f else 0f }
        var outFrames = 0L
        for (o in 0 until sig.size step 8192) { val n = minOf(8192, sig.size - o); outFrames += sk.process(sig.copyOfRange(o, o + n), n) / 2 }
        outFrames += sk.finish() / 2
        val keptSilence = (outFrames - 2 * 48000) / 48000.0
        expect("skip silence keeps about 0.68 s of a 3 s gap (kept %.2f s)".format(keptSilence), keptSilence in 0.6..0.8)
        // crossfade: 3 s, the player moves to track 2 about 3 s before track 1 ends
        p.setCrossfade(3f); p.viper.setConfig(cfg)
        p.play(0); Thread.sleep(800)
        p.setSkipSilence(false)
        val d = p.state.value.durationMs
        p.seekTo(d - 6000); Thread.sleep(2000)
        val before = p.state.value.index
        Thread.sleep(2600)
        val s3 = p.state.value
        println("crossfade: index before=$before, 4.6 s later index=${s3.index} pos=${s3.positionMs} ms error=${s3.error}")
        expect("crossfade starts track 2 before track 1 ends", before == 0 && s3.index == 1 && s3.positionMs in 100..3000)
        p.setCrossfade(0f)
    }
    p.stop()
    println(if (ok) "SELF-TEST OK" else "SELF-TEST FAILED")
    System.exit(if (ok) 0 else 1)
}

/**
 * Auto DJ end to end, silent: -Pautodj="<minutes>[;playlist name][;arcs][;blend bars][;fx asked for][;fx ruled out]",
 * lists joined with '+' (e.g. "30;;NEVER_STOP+DROP_HEAVY;8+16;ECHO;REVERB"), as the Auto DJ page's chips give them. Takes the songs (a playlist, or the library),
 * builds a mix with true double drops, saves it in the saved-mix format, reads it back as the Mixes page does, and
 * renders 20 s across the first blend through the DJ engine (no audio output). Exit code 1 on failure.
 */
private fun autoDjTest(spec: String) = kotlinx.coroutines.runBlocking {
    val minutes = spec.substringBefore(';').toIntOrNull() ?: 20
    val parts = spec.split(';')
    val playlist = parts.getOrNull(1)?.ifBlank { null }
    fun list(i: Int) = parts.getOrNull(i)?.split('+')?.map { it.trim().uppercase() }?.filter { it.isNotEmpty() }.orEmpty()
    val arcs = list(2).map { chromahub.rhythm.app.autodj.EnergyArc.valueOf(it) }.ifEmpty { listOf(chromahub.rhythm.app.autodj.EnergyArc.WAVE) }
    val bars = list(3).map { it.toInt() }
    val fxIn = list(4).mapTo(HashSet()) { chromahub.rhythm.app.shared.data.model.BlendFx.valueOf(it) }
    val fxOut = list(5).mapTo(HashSet()) { chromahub.rhythm.app.shared.data.model.BlendFx.valueOf(it) }
    val options = chromahub.rhythm.app.autodj.AutoDjOptions(targetMinutes = minutes, arcs = arcs, blendBarsChoices = bars,
        fxInclude = fxIn, fxExclude = fxOut, trueDoubleDrops = true)
    val lib = chromahub.rhythm.desktop.data.NavidromeLibrary()
    check(lib.isConnected()) { "not signed in to Navidrome" }
    var ok = true
    fun expect(what: String, cond: Boolean) { println((if (cond) "PASS " else "FAIL ") + what); ok = ok && cond }
    val t0 = System.currentTimeMillis()
    val source = if (playlist != null) {
        val p = lib.playlists().firstOrNull { it.name.equals(playlist, true) } ?: error("no playlist '$playlist'")
        lib.playlistTracks(p.providerId)
    } else lib.allSongs()
    println("source: ${playlist ?: "library"} | ${source.size} songs | ${(System.currentTimeMillis() - t0) / 1000} s")
    var last = ""
    val r = chromahub.rhythm.desktop.autodj.AutoDj.generate(
        lib, null, source, options,
        analyseAll = playlist != null,
    ) { p -> if (p.stage != last || p.done == p.total) { last = p.stage; println("  ${p.stage} ${p.done}/${p.total}") } }
    val doubles = r.set.blends.count { it.doubleDrop }
    println("mix: ${r.songs.size} songs | %.1f min | %d double drops | arc %s | analysed %d skipped %d | %d s".format(
        r.set.plan.length / r.set.plan.sampleRate / 60.0, doubles, r.mix.arc, r.analysed, r.skipped, (System.currentTimeMillis() - t0) / 1000))
    r.songs.forEachIndexed { i, s ->
        val b = r.mix.blends.getOrNull(i)
        println("  %2d. %s - %s".format(i + 1, s.artist, s.title) + (b?.let { "   -> ${it.bars} bars, ${it.fx}" } ?: ""))
    }
    expect("mix has songs and a set plan", r.songs.size >= 2 && r.set.plan.decks.size == r.songs.size)
    expect("energy shape is one of $arcs", r.mix.arc in arcs)
    expect("no ruled-out effect used ($fxOut)", r.mix.blends.none { it.fx in fxOut })
    val f = chromahub.rhythm.desktop.autodj.MixFile.save(r)
    val m = chromahub.rhythm.desktop.data.SavedMixes.load(f)
    println("saved: ${f.absolutePath}")
    expect("saved mix reads back (same songs, %.1f min)".format(m.minutes), m.songIds == r.mix.order.map { it.songId })
    val work = File(chromahub.rhythm.desktop.platform.AppDirs.cache, "djset-selftest").apply { deleteRecursively(); mkdirs() }
    val audio = chromahub.rhythm.desktop.data.SavedMixes.audio(m, work, lib)
    try {
        val rate = m.plan.sampleRate
        val start = (r.set.songs[1].from - 10L * rate).coerceAtLeast(0)
        val buf = FloatArray(rate * 2)
        var sum = 0.0; var n = 0L; var finite = true; var frames = 0L
        for (sec in 0 until 20) {
            val got = audio.read(start + sec * rate.toLong(), buf, rate)
            if (got <= 0) break
            frames += got
            for (i in 0 until got * 2) { val v = buf[i]; if (!v.isFinite()) finite = false; sum += v * v; n++ }
        }
        val rmsDb = 10 * kotlin.math.log10(sum / n.coerceAtLeast(1) + 1e-12)
        println("rendered %.1f s across blend 1 from %.1f s | rms %.1f dB".format(frames.toDouble() / rate, start.toDouble() / rate, rmsDb))
        expect("20 s rendered across the first blend, audible and finite", frames >= 20L * rate - rate && finite && rmsDb > -40)
    } finally {
        audio.close(); work.deleteRecursively()
    }
    System.exit(if (ok) 0 else 1)
}
