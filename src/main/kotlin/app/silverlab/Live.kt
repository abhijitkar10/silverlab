package app.silverlab

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.media.*
import android.os.*
import android.util.Log
import android.util.Size
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.*

/**
 * Where the sensor's view, cut to 4:3, sits in a [w] x [h] picture that the phone processed, as an OpenGL matrix. [m] is the picture's own matrix. It turns and mirrors the
 * picture to suit a screen, which differs between Android versions, so all that's taken from it is which part of the buffer is in use.
 */
fun spread(m: FloatArray, w: Int, h: Int): FloatArray {
    val (a, b) = Look.move(m, 0f, 0f); val (c, d) = Look.move(m, 1f, 1f); val x = abs(c - a) * min(1f, h * 4f / 3 / w); val y = abs(d - b) * min(1f, w * .75f / h)
    return floatArrayOf(x, 0f, 0f, 0f, 0f, y, 0f, 0f, 0f, 0f, 1f, 0f, (a + c - x) / 2, (b + d - y) / 2, 0f, 1f)
}

/** The live picture: shows the camera's frames with a look, measures their light, and records them as a [Negative]. Works on its own thread. */
class Live(private val context: Context,
    /** The exposure we'd like, as seconds times ISO. */
    private val aim: (Float) -> Unit,
    /** Whether the scene is mostly greens and blues. */
    private val seen: (Boolean) -> Unit,
    /** The graphics chip can't do any of this. */
    private val onStuck: () -> Unit) {
    private val handler = Handler(HandlerThread("live", Process.THREAD_PRIORITY_DISPLAY).apply { start() }.looper)
    private val waiting = AtomicInteger()
    private var chip: Chip? = null; private var window: Chip.Window? = null; private var glass: SurfaceTexture? = null
    private lateinit var neg: Chip.Sheet; private lateinit var calm: Chip.Sheet; private lateinit var spare: Chip.Sheet; private var view: Chip.Sheet? = null
    private var phone: SurfaceTexture? = null; private var input: Surface? = null; private var processed: Size? = null; private var plain = false
    private var mirror = false; private var ease: FloatArray? = null; private var last: Sight? = null; private var count = 0

    // Brightness and white balance, eased from frame to frame.
    private var eye: Eye? = null; private var white: FloatArray? = null; private var gain = 0f; private var gains = floatArrayOf(1f, 1f, 1f); private var colours = PHONE

    @Volatile var recipe: Look.Recipe? = null
    /** Exposure chosen by hand, in stops. */
    @Volatile var ev = 0f
    /** How far the phone is turned clockwise from the way the screen is drawn. */
    @Volatile var turn = 0
    /** How far the sensor's picture must turn clockwise to be upright on the screen. */
    @Volatile var rotation = 90
    /** Whether any picture has arrived since the camera was opened. */
    @Volatile var alive = false; private set
    /** Scene brightness, for frames that don't bring their own. */
    @Volatile var light = 8f
    /** Where on the sensor to meter, 0 to 1, or null for all of it. */
    @Volatile var spot: Pair<Float, Float>? = null

    private fun chip() = chip ?: Chip(deep = STORES.any { it.ten && it.fast == STORES[0].fast }).also { chip = it }
    private fun safely(what: String, work: () -> Unit) = try { work() } catch (e: Exception) { Log.w("Silverlab", what, e); Unit }

    fun show(t: SurfaceTexture) = handler.post { safely("No viewfinder") { glass = t; window = try { chip().window(Surface(t), 720, 960) } catch (e: IllegalStateException) {
        if (::neg.isInitialized || !chip().ten) throw e; chip!!.close(); chip = Chip(false); chip().window(Surface(t), 720, 960) } } }        // some chips offer 10 bits a colour but can't show them
    /** Stops drawing to the viewfinder, and lets go of [t]. */
    fun hide(t: SurfaceTexture) = handler.post { window?.let { chip!!.drop(it) }; window = null; if (glass === t) glass = null; t.release() }

    /**
     * Gets ready for a camera with negatives [w] x [h], and [ease] from [Look.ease]. [ready] gets the surface to fill if the phone is to make the picture itself, at size [processed],
     * or null if RAW frames will come through [raw]. [plain] is for photos that start from the phone's picture too: they're shown as [PictureFrame] will develop them.
     */
    fun open(front: Boolean, ease: FloatArray?, w: Int, h: Int, processed: Size?, plain: Boolean, ready: (Surface?) -> Unit) = handler.post { safely("Couldn't open the live picture") {
        val c = try { chip() } catch (e: Exception) { onStuck(); throw e }; if (mirror != front || (this.processed == null) != (processed == null) || this.plain != plain) { white = null; gain = 0f }
        mirror = front; this.ease = ease; this.processed = processed; this.plain = plain; last = null; spot = null; alive = false
        if (roll == null && (!::neg.isInitialized || neg.w != w || neg.h != h)) { if (::neg.isInitialized) listOf(neg, calm, spare).forEach(c::drop); neg = c.sheet(w, h); calm = c.sheet(w, h); spare = c.sheet(w, h) }
        if (processed != null && phone == null) phone = SurfaceTexture(c.outside).apply { setOnFrameAvailableListener({ fromPhone(it) }, handler); input = Surface(this) }
        processed?.let { phone!!.setDefaultBufferSize(it.width, it.height) }
        ready(if (processed != null) input else null)
    } }

    /** Takes the [area] of a RAW frame, and closes it when done. Frames are left out if the phone falls behind. */
    fun raw(img: Image, area: IntArray, s: Sight) {
        if (waiting.get() >= 2) return img.close()
        waiting.incrementAndGet()
        handler.post {
            val good = try { val p = img.planes[0]; val (x, y, w, h) = area; if (processed == null) chip().expose(p.buffer.position(y * p.rowStride + x * 2) as ByteBuffer, p.rowStride, w, h, s, neg); processed == null } catch (e: Exception) { Log.w("Silverlab", "Lost a frame", e); false } finally { img.close(); waiting.decrementAndGet() }
            if (good) safely("Lost a frame") { frame(s) }
        }
    }
    /** Does [work] once the frames already handed over are finished with. */
    fun after(work: () -> Unit) = handler.post(work)
    private fun fromPhone(t: SurfaceTexture) = safely("Lost a frame") {
        chip(); t.updateTexImage(); val size = processed ?: return@safely; val m = FloatArray(16); t.getTransformMatrix(m)
        chip().receive(spread(m, size.width, size.height), if (plain) .8f else 1f, neg); frame(Sight(t.timestamp, 1f, light, 2e-4f, 2e-6f))
    }

    private fun frame(s: Sight) {
        val c = chip(); alive = true; roll?.frame(c, s)
        if (count++ % 4 == 0) { c.collect()?.let { (b, of) -> judge(b, of) }; c.grid(neg, s) }
        val w = window; val r = recipe; if (w == null || r == null || gain == 0f || waiting.get() > 0) return
        c.settle(neg, if (last == null) neg else calm, last?.let { s.light / it.light } ?: 1f, s.shot, s.read, spare); calm = spare.also { spare = calm }; last = s
        val to = rotation; val wide = if (to % 180 == 0) 960 else 720; val view = view?.takeIf { it.w == wide } ?: c.sheet(wide, 1680 - wide).also { view?.let(c::drop); view = it }
        c.scene(calm, Look.place(to, mirror), gains, colours, ease, view); glass?.setDefaultBufferSize(view.w, view.h)       // Android resets it when the app comes back
        if (!c.show(w, s.time) { c.look(view, r, gain / s.light * 2f.pow(ev), Look.along(turn), SystemClock.uptimeMillis() % 100_000 / 1000f) }) { c.drop(w); window = null }
    }

    /** Meters a frame with the same rules as the final photo, so what you see is what you get. */
    private fun judge(b: ByteBuffer, s: Sight) {
        val film = recipe?.film ?: return; val grid = Curve.read(b); if (s.eye !== eye) { eye = s.eye; white = null; gain = 0f }; val old = white
        roll?.grid(b, s)
        if (s.eye == null) white = floatArrayOf(1f, 1f, 1f)
        else if (old == null || roll == null || film.digital != null) White.estimate(grid, s.ev, s.eye.with(s.grey)).let { n -> white = if (old == null) n else FloatArray(3) { old[it] * (n[it] / old[it]).pow(.15f) } }      // held while filming
        val n = white!!; gains = RawFrame.gains(n.toList()); colours = s.eye?.matrix(n) ?: PHONE
        val want = if (plain) .75f else Print.level(grid, gains, colours, s.ev, film) * s.light; gain = if (gain == 0f) want else gain * (want / gain).pow(.3f)
        val px = Print.colours(grid, gains, colours).let { c -> IntArray(48 * 36) { i -> (0..2).fold(0) { v, k -> v shl 8 or ((c[i * 3 + k] * gain / s.light).coerceIn(0f, 1f).pow(1 / 2.2f) * 255).toInt() } } }
        seen(natural(px))
        val at = spot; if (s.eye != null) aim(s.light * Exposure.change(grid) { i -> if (at == null) 1f else 1 + 40 * exp(-((i % 48 / 48f - at.first).pow(2) + (i / 48 / 36f - at.second).pow(2)) / .01f) })
    }

    // ---- Recording ----

    @Volatile private var roll: Roll? = null
    /** Bytes a second since recording began, and the share of frames that were lost, both measured. */
    @Volatile var rate = 0L; private set
    @Volatile var lost = 0f; private set

    /** Records into [n] from the next frame, with sound if [mic]. [done] says how it went, once everything is written: false if there is nothing worth keeping. */
    fun start(n: Negative, fps: Int, bits: Int, mic: Boolean, realtime: Boolean, done: (Boolean) -> Unit) = handler.post {
        try { roll = Roll(n, fps, bits, mic, realtime, done) } catch (e: Exception) { Log.w("Silverlab", "Couldn't record", e); n.delete(); done(false) }
    }
    fun stop() = handler.post { roll?.end() }

    private inner class Roll(val n: Negative, val fps: Int, bits: Int, mic: Boolean, realtime: Boolean, val done: (Boolean) -> Unit) : MediaCodec.Callback() {
        private val thread = HandlerThread("store").apply { start() }; private val writer = n.Writer(); private val eyes = ArrayList<Eye?>()
        private var ending = false; private var over = false; private var first = 0L; private var before = 0L; private var latest = 0L; private var frames = 0; private var stored = 0; private var gaps = 0; private var bytes = 0L; private var slowest = 0L; private var spent = 0L
        private val codec: MediaCodec; private val surface: Chip.Window; private var ear: Thread? = null
        init {
            // Some encoders turn down what they say they can do, so then the next one gets a try.
            val (store, made) = STORES.filter { it.fits(neg.w, neg.h) }.sortedBy { !it.ten || !chip().ten }.firstNotNullOfOrNull { s -> encoder(s, bits)?.let { s to it } } ?: run { writer.close(); thread.quitSafely(); error("No encoder") }
            codec = made.first; surface = made.second
            n.set("mime" to store.mime, "width" to neg.w, "height" to neg.h, "fps" to fps, "codec" to store.name); rate = 0; lost = 0f
            if (mic) ear = listen(if (realtime) AudioTimestamp.TIMEBASE_BOOTTIME else AudioTimestamp.TIMEBASE_MONOTONIC)
        }

        private fun encoder(store: Store, bits: Int): Pair<MediaCodec, Chip.Window>? {
            val f = MediaFormat.createVideoFormat(store.mime, neg.w, neg.h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface); setInteger(MediaFormat.KEY_BIT_RATE, store.video.bitrateRange.clamp(bits)); setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1); setInteger(MediaFormat.KEY_PRIORITY, 0); setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0); if (chip().ten && store.ten) setInteger(MediaFormat.KEY_PROFILE, 2)       // Main10, for both HEVC and AV1
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709); setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED); setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }
            val c = MediaCodec.createByCodecName(store.name); var to: Chip.Window? = null
            return try { c.setCallback(this, Handler(thread.looper)); c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); to = chip().window(c.createInputSurface(), neg.w, neg.h); c.start(); c to to }
                catch (e: Exception) { Log.w("Silverlab", "${store.name} won't record", e); to?.let(chip()::drop); c.release(); null }
        }

        fun frame(c: Chip, s: Sight) {
            if (ending || s.time <= before) return
            if (first == 0L) { first = s.time; latest = first; c.show(surface, s.time - 1_000_000_000 / fps) { c.chart(neg.w, neg.h) } }
            before = s.time; frames++
            var k = eyes.indexOf(s.eye); if (k < 0) { k = eyes.size; eyes += s.eye; n.set("eye$k" to (s.eye ?: "")) }
            writer.put(Negative.LIGHT, s.time, ByteBuffer.allocate(32).putFloat(s.light).putFloat(s.ev).putFloat(s.shot).putFloat(s.read).putFloat(k.toFloat()).also { b -> s.grey?.forEach(b::putFloat) }.flip() as ByteBuffer)
            val t = System.nanoTime(); c.show(surface, s.time) { c.copy(neg) }; (System.nanoTime() - t).let { spent += it; slowest = max(slowest, it) }
        }
        fun grid(b: ByteBuffer, s: Sight) { if (!ending && s.time in first..before) safely("Storage trouble") { writer.put(Negative.GRID, s.time, b.duplicate()) } }

        override fun onInputBufferAvailable(c: MediaCodec, i: Int) {}
        override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) { for (i in 0..2) f.getByteBuffer("csd-$i")?.let { writer.put(Negative.SETUP, 0, it) } }
        override fun onOutputBufferAvailable(c: MediaCodec, i: Int, info: MediaCodec.BufferInfo) {
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val b = c.getOutputBuffer(i)!!; b.position(info.offset).limit(info.offset + info.size); bytes += info.size
                    // Counted here because an encoder that can't keep up drops frames without a word. The chart comes before the first one.
                    val t = info.presentationTimeUs * 1000; if (t + 1000 > first) { gaps += ((t - latest) * fps / 1e9).roundToInt().coerceAtLeast(1) - 1; latest = t; stored++; lost = gaps / (stored + gaps).toFloat() }
                    writer.put(if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) Negative.KEY else Negative.FRAME, info.presentationTimeUs * 1000, b)
                    if (before - first > 2_000_000_000L) rate = (bytes * 1e9 / (before - first)).toLong()
                }
                c.releaseOutputBuffer(i, false)
            } catch (e: Exception) { Log.w("Silverlab", "Storage trouble", e); stop() }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) handler.post(::close)
        }
        override fun onError(c: MediaCodec, e: MediaCodec.CodecException) { Log.w("Silverlab", "Encoder error", e); handler.post(::close) }

        /** Stores plain sound, stamped with the camera's own clock. */
        @SuppressLint("MissingPermission")
        private fun listen(clock: Int) = thread(name = "ear") { safely("No sound") {
            val both = AudioFormat.CHANNEL_IN_STEREO; val room = AudioRecord.getMinBufferSize(RATE, both, AudioFormat.ENCODING_PCM_16BIT)
            val mic = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, RATE, both, AudioFormat.ENCODING_PCM_16BIT, max(room, RATE)); val b = ByteBuffer.allocateDirect(8192).order(ByteOrder.nativeOrder()); val at = AudioTimestamp(); var done = 0L
            try { mic.startRecording(); while (!ending) {
                b.clear(); val got = mic.read(b, b.capacity()); if (got <= 0) break; b.limit(got)
                val time = if (mic.getTimestamp(at, clock) == AudioRecord.SUCCESS) at.nanoTime + (done - at.framePosition) * 1_000_000_000 / RATE
                    else (if (clock == AudioTimestamp.TIMEBASE_BOOTTIME) SystemClock.elapsedRealtimeNanos() else System.nanoTime()) - got / 4 * 1_000_000_000L / RATE
                writer.put(Negative.SOUND, time, b); done += got / 4
            } } finally { mic.release() }
        } }

        fun end() { if (ending) return; ending = true; ear?.join(1000); runCatching { codec.signalEndOfInputStream() }; handler.postDelayed(::close, 4000) }
        private fun close() {
            if (over) return; over = true; ending = true; roll = null
            runCatching { codec.stop() }; codec.release(); chip().drop(surface); writer.close(); thread.quitSafely(); val long = (before - first) / 1e9; gaps += ((before - latest) * fps / 1e9).roundToInt().coerceAtLeast(0)
            Log.i("Silverlab", "Recorded $stored frames in %.1f s, lost $gaps, %.1f MB a second, %.1f ms to hand over a frame, %.1f at worst".format(long, bytes / 1e6 / max(long, .1), spent / 1e6 / max(1, frames), slowest / 1e6))
            if (bytes == 0L) n.delete() else n.set("frames" to stored, "lost" to gaps, "seconds" to long.toFloat(), "bytes" to bytes)
            done(bytes > 0)
        }
    }

    /** One way this phone can store a negative. */
    class Store(val name: String, val mime: String, val ten: Boolean, val fast: Boolean, val video: MediaCodecInfo.VideoCapabilities) { fun fits(w: Int, h: Int) = video.isSizeSupported(w, h) }

    companion object {
        const val RATE = 48000
        /** Whether this phone can store negatives of this size, and make clips from them whichever way it's held. */
        fun fits(q: Quality) = (q.height * 4 / 3).let { w -> STORES.any { it.fits(w, q.height) } && CLIPS?.run { isSizeSupported(w, q.height) && isSizeSupported(q.height, w) } == true }
        private val CLIPS by lazy { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.find { it.isEncoder && MediaFormat.MIMETYPE_VIDEO_AVC in it.supportedTypes }?.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)?.videoCapabilities }
        /** Linear sRGB, which phones make, to linear Rec.2020. */
        val PHONE = floatArrayOf(.6274f, .3293f, .0433f, .0691f, .9195f, .0114f, .0164f, .0880f, .8956f)
        /** Android measures pictures from the bottom left. */
        val FLIP = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f)
        /** Best first: made for speed, then 10 bits a colour, then the smaller files. */
        val STORES by lazy {
            val kinds = listOf(MediaFormat.MIMETYPE_VIDEO_HEVC, MediaFormat.MIMETYPE_VIDEO_AV1, MediaFormat.MIMETYPE_VIDEO_AVC)
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }.flatMap { i -> kinds.filter { it in i.supportedTypes }.mapNotNull { mime ->
                val c = i.getCapabilitiesForType(mime); if (MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface !in c.colorFormats || Quality.entries.none { c.videoCapabilities.isSizeSupported(it.height * 4 / 3, it.height) }) null
                else Store(i.name, mime, mime != MediaFormat.MIMETYPE_VIDEO_AVC && c.profileLevels.any { it.profile == 2 }, i.isHardwareAccelerated, c.videoCapabilities)
            } }.sortedWith(compareBy({ !it.fast }, { !it.ten }, { kinds.indexOf(it.mime) }))
        }
    }
}
