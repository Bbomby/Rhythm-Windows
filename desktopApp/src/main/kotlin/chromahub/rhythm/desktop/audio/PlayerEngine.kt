// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.audio

import chromahub.rhythm.desktop.data.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Desktop playback, in the phone's order: native decoder (file's own rate and bit depth) ->
 * crossfade -> EQ -> ViPER -> skip silence -> Sonic speed/pitch -> WASAPI output (exclusive when allowed).
 * Gapless between tracks with the same sample rate; the output is reopened when the rate changes.
 * Saved mixes get speed only, as on the phone.
 */
class PlayerEngine(private val open: suspend (Track) -> FrameSource) {

    data class State(
        val queue: List<Track> = emptyList(),
        val index: Int = -1,
        val playing: Boolean = false,
        val loading: Boolean = false,
        val positionMs: Long = 0,
        val durationMs: Long = 0,
        val speed: Float = 1f,
        val pitch: Float = 1f,
        val volume: Float = 1f,
        /** Pitch follows speed (the phone's "sync speed and pitch"). */
        val linkPitch: Boolean = false,
        /** Seconds of crossfade between songs; 0 = off (gapless). */
        val crossfadeSec: Float = 0f,
        val crossfadeOnSkip: Boolean = true,
        val skipSilence: Boolean = false,
        val repeatAll: Boolean = false,
        val exclusive: Boolean = true,
        val output: String = "",
        val format: String = "",
        val error: String? = null,
    ) {
        val current: Track? get() = queue.getOrNull(index)
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val lock = Object()
    @Volatile private var playRequest: Int? = null
    @Volatile private var seekRequestMs: Long? = null
    @Volatile private var paramsChanged = false
    @Volatile private var reopenOutput = false
    @Volatile private var stopRequested = false
    @Volatile private var skipRequested = false

    val viper = ViperStage()
    val eq = EqStage()
    private val silence = SilenceSkipper()

    // output and the position map (written by the player thread, read by the UI poller)
    @Volatile private var out = 0L
    private class Segment(val outStart: Long, val index: Int, val srcStartFrame: Long, val rate: Int, val speed: Float)
    private val segments = ArrayList<Segment>()

    init {
        Thread(::run, "rhythm-player").apply { isDaemon = true; start() }
        Thread(::poll, "rhythm-position").apply { isDaemon = true; start() }
    }

    // ---------------------------------------------------------------- commands (any thread)

    fun setQueue(tracks: List<Track>, start: Int = 0) {
        _state.update { it.copy(queue = tracks, index = start.coerceIn(0, (tracks.size - 1).coerceAtLeast(0))) }
        play(start)
    }

    fun appendToQueue(tracks: List<Track>) = _state.update { it.copy(queue = it.queue + tracks) }

    fun playNext(track: Track) = _state.update {
        val at = (it.index + 1).coerceIn(0, it.queue.size)
        it.copy(queue = it.queue.toMutableList().apply { add(at, track) })
    }

    fun play(index: Int) = play(index, manual = false)

    private fun play(index: Int, manual: Boolean) {
        if (index !in _state.value.queue.indices) return
        synchronized(lock) { playRequest = index; skipRequested = manual }
        stopRequested = false
        _state.update { it.copy(index = index, playing = true, positionMs = 0, error = null) }
        out.takeIf { it != 0L }?.let { NativeAudio.outputSetPaused(it, false) }
        synchronized(lock) { lock.notifyAll() }
    }

    fun togglePause() = setPaused(_state.value.playing)

    fun setPaused(paused: Boolean) {
        val s = _state.value
        // nothing to play: leave the button as it is (the app tells the user)
        if (!paused && s.queue.isEmpty()) return
        if (!paused && s.index < 0) { play(0); return }
        // the queue ran out (output closed): Play starts the current song again
        if (!paused && out == 0L && !s.loading && s.index in s.queue.indices) { play(s.index); return }
        _state.update { it.copy(playing = !paused) }
        out.takeIf { it != 0L }?.let { NativeAudio.outputSetPaused(it, paused) }
        synchronized(lock) { lock.notifyAll() }
    }

    private fun nextIndex(i: Int): Int {
        val s = _state.value
        return when {
            i + 1 < s.queue.size -> i + 1
            s.repeatAll && s.queue.isNotEmpty() -> 0
            else -> -1
        }
    }

    fun next() { val n = nextIndex(_state.value.index); if (n >= 0) play(n, manual = true) }

    fun previous() {
        val s = _state.value
        when {
            s.positionMs > 3000 -> seekTo(0)
            s.index > 0 -> play(s.index - 1, manual = true)
            s.repeatAll && s.queue.isNotEmpty() -> play(s.queue.size - 1, manual = true)
            else -> seekTo(0)
        }
    }

    fun seekTo(ms: Long) = synchronized(lock) { seekRequestMs = ms.coerceAtLeast(0); lock.notifyAll() }

    fun setSpeed(speed: Float) {
        val v = speed.coerceIn(0.5f, 2f)
        _state.update { if (it.linkPitch) it.copy(speed = v, pitch = v) else it.copy(speed = v) }
        paramsChanged = true
    }
    fun setLinkPitch(on: Boolean) { _state.update { if (on) it.copy(linkPitch = true, pitch = it.speed) else it.copy(linkPitch = false) }; paramsChanged = true }
    fun setCrossfade(sec: Float) = _state.update { it.copy(crossfadeSec = sec.coerceIn(0f, 15f)) }
    fun setCrossfadeOnSkip(on: Boolean) = _state.update { it.copy(crossfadeOnSkip = on) }
    fun setSkipSilence(on: Boolean) { _state.update { it.copy(skipSilence = on) }; silence.enabled = on }
    fun setRepeatAll(on: Boolean) = _state.update { it.copy(repeatAll = on) }
    fun setPitch(pitch: Float) { _state.update { it.copy(pitch = pitch.coerceIn(0.5f, 2f)) }; paramsChanged = true }

    fun setVolume(v: Float) {
        _state.update { it.copy(volume = v.coerceIn(0f, 1f)) }
        out.takeIf { it != 0L }?.let { NativeAudio.outputSetVolume(it, v.coerceIn(0f, 1f)) }
    }

    fun setExclusive(on: Boolean) { _state.update { it.copy(exclusive = on) }; reopenOutput = true }

    fun stop() = synchronized(lock) { stopRequested = true; _state.update { it.copy(playing = false) }; lock.notifyAll() }

    // ---------------------------------------------------------------- player thread

    private var outRate = 0
    private val chunkFrames = 4096

    private fun closeOutput() {
        if (out != 0L) { NativeAudio.outputClose(out); out = 0L }
        synchronized(segments) { segments.clear() }
        outRate = 0
    }

    private fun ensureOutput(rate: Int): Boolean {
        if (out != 0L && rate == outRate && !reopenOutput) return true
        if (out != 0L) {
            // let the previous song finish before switching the device rate
            var guard = 0
            while (NativeAudio.outputBufferedFrames(out) > 0 && guard++ < 400 && playRequest == null) Thread.sleep(10)
            closeOutput()
        }
        reopenOutput = false
        val s = _state.value
        val h = NativeAudio.outputOpen(rate, 2, s.exclusive, 400)
        if (h == 0L) {
            _state.update { it.copy(error = "Audio output: " + NativeAudio.lastError(), playing = false) }
            return false
        }
        out = h
        outRate = rate
        Tap.rate = rate
        NativeAudio.outputSetVolume(h, s.volume)
        NativeAudio.outputSetPaused(h, !s.playing)
        _state.update { it.copy(output = NativeAudio.outputDescription(h)) }
        return true
    }

    /** Blocks until everything is queued; false if a new command interrupted it. */
    private fun writeAll(buf: FloatArray, samples: Int): Boolean {
        var off = 0
        while (off < samples) {
            if (playRequest != null || seekRequestMs != null || stopRequested || paramsChanged) return false
            val w = NativeAudio.outputWrite(out, buf, off, samples - off, 100)
            if (w > 0) Tap.push(buf, off, w)
            off += w
        }
        return true
    }

    /** Frames written to the device but not heard yet (for audio-reactive UI). */
    fun heardBehind(): Int = out.let { if (it == 0L) 0 else NativeAudio.outputBufferedFrames(it) }

    private fun isMix(t: Track?) = t?.source is Track.Source.Mix

    private fun run() {
        var index = -1
        var src: FrameSource? = null
        var srcTrack: Track? = null
        var raw = FloatArray(chunkFrames * 2)
        val stereo = FloatArray(chunkFrames * 2)
        var sonic: Sonic? = null
        var sonicIn: ByteBuffer? = null
        var sonicOut: ByteBuffer? = null
        var ch = 2
        var rate = 0
        var srcFrame = 0L
        var gapless = false
        // the song going out during a crossfade
        var fading: FrameSource? = null
        var fadeCh = 2
        var fadeRate = 0
        var fadeLen = 1L
        var fadePos = 0L
        var fadeAcc = FloatArray(0)
        var fadeTmp = FloatArray(0)
        var xfChecked = false

        fun newSonic() {
            val s = _state.value
            sonic = if (s.speed == 1f && s.pitch == 1f) null else Sonic(rate, 2, s.speed, s.pitch, rate, true)
            sonicIn = ByteBuffer.allocateDirect(chunkFrames * 2 * 4).order(ByteOrder.nativeOrder())
            sonicOut = ByteBuffer.allocateDirect(chunkFrames * 2 * 4 * 4).order(ByteOrder.nativeOrder())
        }

        fun markSegment(at: Long) {
            synchronized(segments) {
                segments.add(Segment(at, index, srcFrame, rate, _state.value.speed.takeIf { sonic != null } ?: 1f))
                segments.sortBy { it.outStart }
                if (segments.size > 64) segments.removeAt(0)
            }
        }

        fun outPos() = NativeAudio.outputPlayedFrames(out) + NativeAudio.outputBufferedFrames(out)
        fun endFade() { fading?.close(); fading = null }

        /** Sends [n] samples on through Sonic (or straight) to the output; false if interrupted. */
        fun emit(b: FloatArray, n: Int): Boolean {
            val s = sonic ?: return writeAll(b, n)
            var off = 0
            while (off < n) {
                val k = minOf(n - off, chunkFrames * 2)
                val inBuf = sonicIn!!
                inBuf.clear(); inBuf.asFloatBuffer().put(b, off, k); inBuf.limit(k * 4)
                s.queueInput(inBuf)
                var ok = true
                drainSonic(s, sonicOut!!) { buf, m -> writeAll(buf, m).also { ok = it } }
                if (!ok) return false
                off += k
            }
            return true
        }

        /** [frames] frames of the outgoing song (fewer only at its end), as stereo, into fadeAcc. */
        var fadeRaw = FloatArray(0)
        fun readFading(frames: Int): Int {
            val f = fading ?: return 0
            val want = frames * fadeCh
            if (fadeRaw.size < want) fadeRaw = FloatArray(want)
            if (fadeAcc.size < frames * 2) fadeAcc = FloatArray(frames * 2)
            var have = 0
            while (have < want) {
                val need = want - have
                if (fadeTmp.size != need) fadeTmp = FloatArray(need)
                val n = runCatching { f.read(fadeTmp) }.getOrDefault(-1)
                if (n <= 0) break
                System.arraycopy(fadeTmp, 0, fadeRaw, have, n)
                have += n
            }
            val got = have / fadeCh
            for (i in 0 until got) {
                val l = fadeRaw[i * fadeCh]
                fadeAcc[i * 2] = l; fadeAcc[i * 2 + 1] = if (fadeCh >= 2) fadeRaw[i * fadeCh + 1] else l
            }
            return got
        }

        while (true) {
            // wait for something to play
            synchronized(lock) {
                while (playRequest == null && !gapless && (src == null || stopRequested)) {
                    if (stopRequested && src != null) {
                        src?.close(); src = null; endFade()
                        out.takeIf { it != 0L }?.let { NativeAudio.outputFlush(it, 0) }
                    }
                    lock.wait(500)
                }
            }
            playRequest?.let { req ->
                // forget the old song's position map first, so the poller can't switch back to it
                synchronized(segments) { segments.clear() }
                playRequest = null
                val st = _state.value
                val fadeOut = skipRequested && st.crossfadeOnSkip && st.crossfadeSec > 0f && src != null &&
                    !isMix(srcTrack) && !isMix(st.queue.getOrNull(req)) && out != 0L
                skipRequested = false
                endFade()
                if (fadeOut) {
                    val old = src!!
                    fading = old; fadeCh = ch; fadeRate = rate; fadePos = 0
                    val left = if (old.totalFrames > 0) old.totalFrames - srcFrame else Long.MAX_VALUE
                    fadeLen = minOf((st.crossfadeSec * rate).toLong(), left).coerceAtLeast(1)
                } else src?.close()
                src = null
                index = req
                gapless = false
            }
            if (src == null) {
                val track = _state.value.queue.getOrNull(index) ?: run { endFade(); continue }
                if (!gapless) _state.update { it.copy(loading = true, error = null, index = index, durationMs = track.durationMs) }
                val opened = runCatching { runBlocking { open(track) } }.getOrElse {
                    endFade()
                    _state.update { s -> s.copy(loading = false, error = "Could not play ${track.title}: ${it.message}") }
                    val n = nextIndex(index)
                    if (n >= 0 && n != index && playRequest == null) { index = n; gapless = false; playRequest = index }
                    else _state.update { s -> s.copy(playing = false) }
                    continue
                }
                if (playRequest != null) { opened.close(); continue }
                src = opened
                srcTrack = track
                xfChecked = false
                rate = opened.sampleRate; ch = opened.channels
                if (fading != null && (fadeRate != rate || isMix(track))) endFade()
                if (raw.size != chunkFrames * ch) raw = FloatArray(chunkFrames * ch)
                val bits = opened.bitsPerSample
                val durMs = if (opened.totalFrames > 0) opened.totalFrames * 1000 / rate else track.durationMs
                _state.update {
                    it.copy(loading = false, durationMs = if (gapless) it.durationMs else durMs,
                        format = listOfNotNull(track.codec?.uppercase(), if (bits > 0) "$bits-bit" else null, "%.1f kHz".format(rate / 1000.0).replace(".0 ", " ")).joinToString(" · "))
                }
                val sameRate = gapless && out != 0L && rate == outRate && !reopenOutput
                if (!sameRate && !ensureOutput(rate)) { src?.close(); src = null; endFade(); continue }
                if (!gapless) { NativeAudio.outputFlush(out, 0); viper.reset() }
                silence.reset(rate)
                srcFrame = 0
                newSonic()
                val at = if (gapless) outPos() else 0L
                if (!gapless) synchronized(segments) { segments.clear() }
                markSegment(at)
                paramsChanged = false
            }

            // seek
            seekRequestMs?.let { ms ->
                seekRequestMs = null
                endFade()
                val target = ms * rate / 1000
                if (src!!.seek(target)) {
                    srcFrame = target
                    xfChecked = false
                    NativeAudio.outputFlush(out, 0)
                    synchronized(segments) { segments.clear() }
                    sonic?.flush()
                    viper.reset()
                    silence.reset(rate)
                    markSegment(0)
                }
            }
            if (paramsChanged) {
                paramsChanged = false
                newSonic()
                markSegment(outPos())
            }
            if (reopenOutput && out != 0L) {
                closeOutput()
                if (!ensureOutput(rate)) continue
                markSegment(0)
            }

            // crossfade into the next song when this one is close to its end
            val st = _state.value
            if (fading == null && !xfChecked && st.crossfadeSec > 0f && !isMix(srcTrack) && playRequest == null) {
                val tot = src!!.totalFrames
                val xf = (st.crossfadeSec * rate).toLong()
                if (tot > 0 && tot - srcFrame <= xf) {
                    xfChecked = true
                    val ni = nextIndex(index)
                    val nt = st.queue.getOrNull(ni)
                    if (nt != null && !isMix(nt)) {
                        val nx = runCatching { runBlocking { open(nt) } }.getOrNull()
                        if (nx != null && nx.sampleRate == rate && playRequest == null) {
                            fading = src; fadeCh = ch; fadeRate = rate; fadePos = 0
                            fadeLen = (tot - srcFrame).coerceAtLeast(1)
                            src = nx; srcTrack = nt; index = ni; ch = nx.channels; srcFrame = 0
                            if (raw.size != chunkFrames * ch) raw = FloatArray(chunkFrames * ch)
                            val bits = nx.bitsPerSample
                            _state.update {
                                it.copy(format = listOfNotNull(nt.codec?.uppercase(), if (bits > 0) "$bits-bit" else null, "%.1f kHz".format(rate / 1000.0).replace(".0 ", " ")).joinToString(" · "))
                            }
                            markSegment(outPos())
                        } else nx?.close()
                    }
                }
            }

            // decode one chunk
            val got = runCatching { src!!.read(raw) }.getOrElse { e ->
                _state.update { it.copy(error = "Playback stopped: ${e.message}") }
                -1
            }
            if (got < 0) {
                endFade()
                // end of song: let out held-back silence, drain Sonic, then go straight on (gapless)
                if (silence.enabled && !isMix(srcTrack)) {
                    val n = silence.finish()
                    if (n > 0 && !emit(silence.out, n)) continue
                }
                sonic?.let { s ->
                    s.queueEndOfStream()
                    drainSonic(s, sonicOut!!) { buf, n -> writeAll(buf, n) }
                }
                src?.close(); src = null
                val n = nextIndex(index)
                if (n >= 0) { index = n; gapless = true }
                else {
                    // wait for the tail to play out, then stop
                    while (out != 0L && NativeAudio.outputBufferedFrames(out) > 0 && playRequest == null) Thread.sleep(20)
                    if (playRequest == null) _state.update { it.copy(playing = false) }
                    stopRequested = playRequest == null
                }
                continue
            }
            val frames = got / ch
            // to stereo
            for (f in 0 until frames) {
                val l = raw[f * ch]
                val r = if (ch >= 2) raw[f * ch + 1] else l
                stereo[f * 2] = l; stereo[f * 2 + 1] = r
            }
            srcFrame += frames
            // equal-power crossfade with the outgoing song
            if (fading != null) {
                val have = readFading(frames)
                for (f in 0 until frames) {
                    val p = ((fadePos + f).toDouble() / fadeLen).coerceIn(0.0, 1.0)
                    val gIn = sin(p * Math.PI / 2).toFloat()
                    val gOut = cos(p * Math.PI / 2).toFloat()
                    val ol = if (f < have) fadeAcc[f * 2] else 0f
                    val or = if (f < have) fadeAcc[f * 2 + 1] else 0f
                    stereo[f * 2] = stereo[f * 2] * gIn + ol * gOut
                    stereo[f * 2 + 1] = stereo[f * 2 + 1] * gIn + or * gOut
                }
                fadePos += frames
                if (have < frames || fadePos >= fadeLen) endFade()
            }
            var buf = stereo
            var n = frames * 2
            eq.process(buf, n, rate)
            if (!isMix(srcTrack)) {
                viper.process(buf, n, rate)
                if (silence.enabled) { n = silence.process(buf, n); buf = silence.out }
            }
            if (!emit(buf, n)) continue
            if (silence.dropped > 0) { silence.dropped = 0; markSegment(outPos()) }
        }
    }

    private var drainFloats = FloatArray(0)
    private inline fun drainSonic(s: Sonic, outBuf: ByteBuffer, write: (FloatArray, Int) -> Boolean) {
        while (s.outputSize > 0) {
            outBuf.clear()
            s.getOutput(outBuf)
            val n = outBuf.position() / 4
            if (n == 0) break
            if (drainFloats.size < n) drainFloats = FloatArray(n)
            outBuf.flip(); outBuf.asFloatBuffer().get(drainFloats, 0, n)
            if (!write(drainFloats, n)) return
        }
    }

    // ---------------------------------------------------------------- position poller

    private fun poll() {
        while (true) {
            Thread.sleep(100)
            val h = out
            if (h == 0L) continue
            val played = NativeAudio.outputPlayedFrames(h)
            val seg = synchronized(segments) { segments.lastOrNull { it.outStart <= played } } ?: continue
            val src = seg.srcStartFrame + ((played - seg.outStart) * seg.speed).roundToLong()
            val ms = src * 1000 / seg.rate.coerceAtLeast(1)
            _state.update { s ->
                if (seg.index != s.index && seg.index in s.queue.indices && playRequest == null)
                    s.copy(index = seg.index, positionMs = ms, durationMs = s.queue[seg.index].durationMs)
                else s.copy(positionMs = ms.coerceAtMost(s.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE))
            }
        }
    }
}
