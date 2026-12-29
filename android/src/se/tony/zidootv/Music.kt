package se.tony.zidootv

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.nio.ByteOrder

/* ---------- The music library ----------
   Zidoo's music app has already scanned the music (albums, artists, covers), and it plays multichannel audio as it is.
   Android's own player mixes down to stereo. So the music app plays the sound, while Biograf shows
   the lists and the oscilloscope and controls playback through the player's API. None of Zidoo's pages document
   the album calls; they come from Zidoo's remote control app (the same ones the Home Assistant integration uses). */

class Album(val id: Int, val name: String, val count: Int) {
    val cover get() = "ZidooMusicControl/v2/getImage?id=$id&music_type=1&type=1&target=16&w=400"
}

class Track(val id: Int, val title: String, val artist: String, val duration: Long, val ext: String, val channels: Int, val number: Int)

class Music {
    @Volatile var albums: List<Album> = emptyList()
        private set
    @Volatile var scanned = false
        private set
    private val tracks = HashMap<Int, List<Track>>()

    /** All albums in the music app. Background thread. */
    fun scan(): List<Album> {
        val list = Api.get("MusicControl/v2/getAlbums?start=0&count=2000").optJSONArray("array").objects()
            .map { Album(it.optInt("id"), it.text("name"), it.optInt("count")) }
            .sortedBy { it.name.lowercase() }
        synchronized(tracks) { tracks.clear() }
        albums = list
        scanned = true
        return list
    }

    fun cachedTracks(album: Album): List<Track>? = synchronized(tracks) { tracks[album.id] }

    /** The tracks of an album, in the order of the record. Background thread. */
    fun tracks(album: Album): List<Track> {
        cachedTracks(album)?.let { return it }
        val list = Api.get("MusicControl/v2/getAlbumMusics?id=${album.id}&start=0&count=2000").optJSONArray("array").objects().map {
            Track(it.optInt("id"), it.text("title").ifEmpty { it.text("fileName") }, it.text("artist"), it.optLong("duration"),
                it.text("extension"), it.optInt("channels"), it.optInt("number"))
        }
        synchronized(tracks) { tracks[album.id] = list }
        return list
    }

    companion object {
        fun ext(name: String) = name.substringAfterLast('.', "").lowercase()
        fun channels(n: Int) = when (n) { 0 -> ""; 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "$n ch" }
    }
}

/* ---------- Playback in the music app ----------
   The state is fetched twice a second while Biograf is visible. Between answers the position is worked out from the clock. */
class MusicPlayer(private val onChange: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var polling = false
    private var thread: Thread? = null

    var playing = false
        private set
    /** The music app has something going (playing or paused). */
    var active = false
        private set
    var trackId = -1
        private set
    var title = ""
        private set
    var artist = ""
        private set
    var albumName = ""
        private set
    var albumId = -1
        private set
    /** The full path of the file, for the oscilloscope. */
    var path: String? = null
        private set
    /** "FLAC · 48 kHz · 24 bit · 5.1". */
    var format = ""
        private set
    var duration = 0L
        private set
    /** The artist, album and path of the track could not be fetched yet. */
    @Volatile private var missingInfo = false
    private var reported = 0L
    private var reportedAt = 0L

    val position: Long get() = if (playing) (reported + SystemClock.uptimeMillis() - reportedAt).coerceAtMost(duration.takeIf { it > 0 } ?: Long.MAX_VALUE) else reported

    fun start() {
        if (polling) return
        polling = true
        thread = Thread {
            while (polling) {
                try { poll() } catch (e: Exception) { }
                try { Thread.sleep(500) } catch (e: InterruptedException) { break }
            }
        }.apply { start() }
    }

    fun stop() {
        polling = false
        thread?.interrupt()
        thread = null
    }

    private fun poll() {
        val s = Api.get("ZidooMusicControl/v2/getState")
        val state = s.optInt("state", 0)
        val m = s.obj("playingMusic")
        val id = if (m.has("id")) m.optInt("id", -1) else -1
        val pos = s.optLong("position")
        val dur = s.optLong("duration")
        var newPath: String? = null
        var info: org.json.JSONObject? = null
        if (id != -1 && (id != trackId || missingInfo)) {
            // New track: the path, artist and album are in the older call.
            info = try { Api.get("ZidooMusicControl/getPlayStatus").obj("music") } catch (e: Exception) { null }
            newPath = info?.text("path")?.ifEmpty { null } ?: info?.text("url")?.ifEmpty { null }
        }
        val fmt = listOf(m.text("extension").uppercase(), m.text("sampleRate").replace("KHz", "kHz"),
            m.text("bits").let { if (it.isEmpty() || it == "0") "" else "$it bit" }, Music.channels(m.optInt("channels"))
        ).filter { it.isNotEmpty() }.joinToString("  ·  ")
        main.post {
            val wasPlaying = playing
            val wasActive = active
            val wasTrack = trackId
            playing = state == 3
            active = state == 3 || state == 4
            reported = pos
            reportedAt = SystemClock.uptimeMillis()
            duration = dur
            val late = missingInfo && info != null
            if (id != wasTrack || late) {
                trackId = id
                title = m.text("title")
                format = fmt
                missingInfo = id != -1 && info == null
                if (info != null) {
                    artist = info.text("artist")
                    albumName = info.text("album")
                    albumId = info.optInt("albumId", -1)
                    path = newPath
                } else {
                    artist = ""; albumName = ""; albumId = -1; path = null
                }
            }
            if (wasPlaying != playing || wasActive != active || wasTrack != trackId || late) onChange()
        }
    }

    private fun send(path: String, after: () -> Unit = {}) {
        Thread {
            // Never twice: "next track" would then skip one.
            try { Api.get(path, retry = false) } catch (e: Exception) { }
            main.post(after)
        }.start()
    }

    /** Plays the album from [track]. */
    fun play(album: Album, track: Track) {
        send("MusicControl/v2/playMusic?type=4&id=${album.id}&musicId=${track.id}&music_type=0&trackIndex=1&sort=0")
    }

    fun toggle() {
        // Respond to the button at once; the next read confirms.
        playing = !playing
        reported = position
        reportedAt = SystemClock.uptimeMillis()
        onChange()
        send("MusicControl/v2/playOrPause")
    }

    fun next() = send("MusicControl/v2/playNext")
    fun previous() = send("MusicControl/v2/playLast")

    fun seek(ms: Long) {
        val to = ms.coerceIn(0, (duration - 1000).coerceAtLeast(0))
        reported = to
        reportedAt = SystemClock.uptimeMillis()
        send("ZidooMusicControl/seekTo?time=$to")
    }
}

/* ---------- The oscilloscope ----------
   The same file is decoded once more here, just for the picture. The sound is played by Zidoo's music app, so no
   permission to record audio is needed. Decoding stays a few seconds ahead of the player; on a seek or a new track
   it starts over where the player is. The channels are mixed to left and right (centre and surround included). */
class Waveform(private val path: String) {
    /** Frames (left/right) in a ring. Frame f is at position f % CAP. */
    private val left = FloatArray(CAP)
    private val right = FloatArray(CAP)
    @Volatile var rate = 48000
        private set
    /** The time (µs) of frame 0 after the latest seek, and how many frames have been decoded since then. */
    @Volatile private var baseUs = 0L
    @Volatile private var frames = 0L
    @Volatile private var want = 0L
    @Volatile private var running = true
    @Volatile var failed = false
        private set
    /** "FLAC · 48 kHz · 5.1", once the file is open. */
    @Volatile var info: String? = null
        private set
    private val lock = Object()
    private val thread = Thread({ run() }, "waveform")

    init { thread.start() }

    fun stop() {
        running = false
        thread.interrupt()
    }

    /**
     * Copies [n] frames from the time [us] into [l]/[r]. False if they haven't been decoded yet.
     * Also records where the player is, so that decoding stays just ahead.
     */
    fun read(us: Long, n: Int, l: FloatArray, r: FloatArray): Boolean {
        want = us
        synchronized(lock) {
            val start = (us - baseUs) * rate / 1_000_000L
            if (start < 0 || start + n > frames || start < frames - CAP) return false
            for (i in 0 until n) {
                val p = ((start + i) % CAP).toInt()
                l[i] = left[p]
                r[i] = right[p]
            }
            return true
        }
    }

    private fun oldestUs() = baseUs + (frames - CAP).coerceAtLeast(0) * 1_000_000L / rate
    private fun newestUs() = baseUs + frames * 1_000_000L / rate

    private fun run() {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(path)
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw IllegalStateException("no audio")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val c = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(fmt, null, null, 0)
            c.start()
            rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val layout = when (channels) { 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "$channels ch" }
            val khz = if (rate % 1000 == 0) "${rate / 1000}" else String.format(java.util.Locale.ROOT, "%.1f", rate / 1000f)
            info = listOf(Music.ext(path).uppercase(), "$khz kHz", layout).joinToString("  ·  ")
            var float = false
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var resync = true

            while (running) {
                val w = want
                // The player jumped (seek) or decoding has fallen behind: start over where the player is.
                if (resync || w < oldestUs() - 300_000 || w > newestUs() + 1_500_000) {
                    ex.seekTo(w, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    c.flush()
                    inputDone = false
                    synchronized(lock) {
                        baseUs = ex.sampleTime.coerceAtLeast(0)
                        frames = 0
                    }
                    resync = false
                }
                // Far enough ahead of the player: wait.
                if (newestUs() > want + AHEAD_US) {
                    Thread.sleep(15)
                    continue
                }
                if (!inputDone) {
                    val i = c.dequeueInputBuffer(5000)
                    if (i >= 0) {
                        val buf = c.getInputBuffer(i)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = c.dequeueOutputBuffer(info, 5000)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = c.outputFormat
                        channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        float = of.containsKey(MediaFormat.KEY_PCM_ENCODING) && of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    o >= 0 -> {
                        if (info.size > 0) {
                            val buf = c.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            store(buf, channels, float)
                        }
                        c.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            // The end: wait until the player seeks backwards or the track changes.
                            while (running) {
                                if (want < oldestUs() - 300_000) { resync = true; break }
                                Thread.sleep(50)
                            }
                        }
                    }
                }
            }
        } catch (e: InterruptedException) {
        } catch (e: Exception) {
            failed = true
        } finally {
            try { codec?.stop() } catch (e: Exception) { }
            try { codec?.release() } catch (e: Exception) { }
            ex.release()
        }
    }

    /** Mixes down to two channels. The order in 5.1 and 7.1: FL, FR, C, LFE, BL, BR (SL, SR). */
    private fun store(buf: java.nio.ByteBuffer, channels: Int, float: Boolean) {
        val ch = channels.coerceAtLeast(1)
        val count = buf.remaining() / (ch * if (float) 4 else 2)
        val fb = if (float) buf.asFloatBuffer() else null
        val sb = if (float) null else buf.asShortBuffer()
        fun s(i: Int): Float = if (fb != null) fb.get(i) else sb!!.get(i) / 32768f
        synchronized(lock) {
            for (f in 0 until count) {
                val b = f * ch
                var l: Float
                var r: Float
                when {
                    ch == 1 -> { l = s(b); r = l }
                    ch < 6 -> { l = s(b); r = s(b + 1) }
                    else -> {
                        val c = s(b + 2) * .7f
                        l = (s(b) + c + s(b + 4) * .5f) * .6f
                        r = (s(b + 1) + c + s(b + 5) * .5f) * .6f
                    }
                }
                val p = ((frames + f) % CAP).toInt()
                left[p] = l
                right[p] = r
            }
            frames += count
        }
    }

    private companion object {
        /** Four seconds at 48 kHz, just over two at 96 kHz. */
        const val CAP = 192_000
        const val AHEAD_US = 1_000_000L
    }
}
