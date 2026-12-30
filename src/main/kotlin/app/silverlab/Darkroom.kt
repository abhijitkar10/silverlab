package app.silverlab

import android.app.*
import android.app.job.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.*
import android.net.Uri
import android.opengl.Matrix
import android.os.*
import android.provider.MediaStore.MediaColumns as MC
import android.provider.MediaStore.Video.Media as Videos
import android.util.Log
import android.view.Surface
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.*
import kotlin.math.*

/** Brightness and white balance for a whole clip, worked out from its small pictures all at once, so both glide instead of hunting. */
class Print(moments: List<Moment>, eyes: List<Eye?>, film: Film) {
    /** A small picture taken while recording: when, how much light it gathered, how bright the scene was, and which lens. */
    class Moment(val time: Long, val light: Float, val ev: Float, val eye: Int, val grid: FloatArray, val grey: FloatArray? = null)
    private val times = LongArray(moments.size) { moments[it].time }; private val lens = IntArray(moments.size) { moments[it].eye }
    private val red: FloatArray; private val blue: FloatArray; private val gain: FloatArray

    init {
        val n = moments.map { m -> eyes[m.eye]?.let { White.estimate(m.grid, m.ev, it.with(m.grey)) } ?: floatArrayOf(1f, 1f, 1f) }
        fun even(v: FloatArray, seconds: Float): FloatArray = FloatArray(v.size) { i -> var sum = 0f; var all = 0f; val reach = (seconds * 3e9).toLong()
            for (d in intArrayOf(-1, 1)) { var j = if (d < 0) i else i + 1; while (j in v.indices && abs(times[j] - times[i]) < reach && lens[j] == lens[i]) { val w = exp(-((times[j] - times[i]) / 1e9f / seconds).pow(2) / 2); sum += w * v[j]; all += w; j += d } }
            sum / all }
        // Film has one balance, so each lens keeps its middle value for the whole clip. Electronic cameras follow the light.
        fun balance(c: Int): FloatArray { val v = FloatArray(n.size) { ln(n[it][c]) }; if (film.digital != null) return even(v, 1.5f)
            val middle = lens.distinct().associateWith { l -> v.filterIndexed { i, _ -> lens[i] == l }.sorted().let { it[it.size / 2] } }; return FloatArray(n.size) { middle[lens[it]]!! } }
        red = balance(0); blue = balance(2)
        gain = even(FloatArray(n.size) { val m = moments[it]; val w = floatArrayOf(exp(red[it]), 1f, exp(blue[it])); ln(level(m.grid, RawFrame.gains(w.toList()), eyes[m.eye]?.matrix(w) ?: Live.PHONE, m.ev, film) * m.light) }, .8f)
    }
    /** What grey looks like at a [time], and the gain for light gathered by one second at ISO 1. */
    fun at(time: Long): Pair<FloatArray, Float> {
        val k = times.binarySearch(time).let { if (it < 0) -it - 1 else it }; val b = k.coerceIn(times.indices); val a = (k - 1).coerceAtLeast(0).let { if (lens[it] == lens[b]) it else b }
        val t = if (times[a] == times[b]) 0f else ((time - times[a]).toFloat() / (times[b] - times[a])).coerceIn(0f, 1f); fun mid(v: FloatArray) = exp(v[a] * (1 - t) + v[b] * t)
        return floatArrayOf(mid(red), 1f, mid(blue)) to mid(gain)
    }
    companion object {
        /** A small picture in linear Rec.2020, white-balanced. */
        fun colours(grid: FloatArray, gains: FloatArray, m: FloatArray) = FloatArray(grid.size) { i -> val p = i / 3 * 3; val r = i % 3 * 3; var v = 0f; for (c in 0..2) v += m[r + c] * min(grid[p + c] * gains[c], 1f); max(v, 0f) }
        fun level(grid: FloatArray, gains: FloatArray, m: FloatArray, ev: Float, film: Film) = colours(grid, gains, m).let { c -> Engine.meter(FloatArray(c.size / 3) { .2627f * c[it * 3] + .678f * c[it * 3 + 1] + .0593f * c[it * 3 + 2] }, ev, film) }
    }
}

/** Turns a negative into a finished clip, or one frame of it into a picture. */
class Developer(private val n: Negative) {
    private val w = n["width"]!!.toInt(); private val h = n["height"]!!.toInt(); private val rotation = n["rotation"]!!.toInt(); private val ease = Look.ease(n["ease"]?.toInt() ?: 0)
    private val eyes = generateSequence(0) { it + 1 }.map { n["eye$it"] }.takeWhile { it != null }.map { if (it!!.isEmpty()) null else Eye.of(it) }.toList()
    private class Lit(val light: Float, val ev: Float, val shot: Float, val read: Float, val eye: Int, val grey: FloatArray?)
    private val lights = TreeMapOf(n.all(Negative.LIGHT).map { p -> val b = ByteBuffer.wrap(p.data); p.time / 1000 to Lit(b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat(), b.getFloat().toInt(), if (b.remaining() < 12) null else FloatArray(3) { b.getFloat() }) })
    private val moments = n.all(Negative.GRID).mapNotNull { p -> lights.near(p.time / 1000)?.let { Print.Moment(p.time, it.light, it.ev, it.eye, Curve.read(ByteBuffer.wrap(p.data)), it.grey) } }
    val seconds get() = (lights.last - lights.first) / 1e6
    /** How much of it [clip] has turned into film. Less than [seconds] if a crash lost the end. */
    var made = 0.0; private set
    /** Whether anything usable was recorded. */
    val worth get() = moments.isNotEmpty() && n.all(Negative.SETUP).isNotEmpty()
    private class TreeMapOf<T>(pairs: List<Pair<Long, T>>) { private val m = java.util.TreeMap<Long, T>().apply { putAll(pairs) }; val first get() = m.firstKey()!!; val last get() = m.lastKey()!!
        fun near(t: Long) = (m.floorEntry(t) ?: m.ceilingEntry(t))?.value }

    /** Sends [packets] through a decoder and calls [each] with the time of every picture that comes out, once it's on the chip. Stops early if that says false. */
    private fun play(chip: Chip, packets: () -> Negative.Packet?, each: (Long, FloatArray) -> Boolean) {
        val ear = HandlerThread("frames").apply { start() }; val here = Semaphore(0); val screen = SurfaceTexture(chip.outside).apply { setOnFrameAvailableListener({ here.release() }, Handler(ear.looper)) }
        val out = Surface(screen); val mime = n["mime"]!!; val d = MediaCodec.createDecoderByType(mime); val info = MediaCodec.BufferInfo(); var fed = false
        try {
            d.configure(MediaFormat.createVideoFormat(mime, w, h).apply { setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, w * h * 3); n.all(Negative.SETUP).forEachIndexed { i, p -> setByteBuffer("csd-$i", ByteBuffer.wrap(p.data)) } }, out, null, 0); d.start()
            while (true) {
                if (!fed) { val i = d.dequeueInputBuffer(0); if (i >= 0) { val p = packets(); if (p == null) { d.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true } else { d.getInputBuffer(i)!!.put(p.data); d.queueInputBuffer(i, 0, p.data.size, p.time / 1000, 0) } } }
                val i = d.dequeueOutputBuffer(info, 3000); if (i < 0) continue
                val picture = info.size > 0; d.releaseOutputBuffer(i, picture)
                if (picture) { check(here.tryAcquire(5, TimeUnit.SECONDS)) { "A frame went missing" }; screen.updateTexImage(); val m = FloatArray(16); val up = FloatArray(16); screen.getTransformMatrix(m); Matrix.multiplyMM(up, 0, m, 0, Live.FLIP, 0); if (!each(info.presentationTimeUs, up)) return }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        } finally { runCatching { d.stop() }; d.release(); out.release(); screen.release(); ear.quitSafely() }
    }
    private val tall = rotation % 180 != 0; private val outW = if (tall) h else w; private val outH = if (tall) w else h

    /** One frame, [part] of the way through, in a [film]'s look. */
    fun still(film: Film, ev: Float, part: Float): Bitmap = Chip(false).use { c ->
        // The chart, then the last frame before that place that can stand alone, or the very first frame.
        val aim = (lights.first + part * (lights.last - lights.first)) * 1000; val need = ArrayDeque<Negative.Packet>()
        n.Reader(Negative.KEY, Negative.FRAME).use { r -> while (true) { val p = r.next() ?: break; if (need.size < 2) need += p else if (p.time > aim) break else if (p.kind == Negative.KEY) need[1] = p } }
        val neg = c.sheet(w, h); val view = c.sheet(outW, outH); val done = c.sheet(outW, outH, deep = false); val print = Print(moments, eyes, film)
        play(c, need::removeFirstOrNull) { us, up -> if (us < lights.first) { c.check(up, neg); return@play true }; val l = lights.near(us)!!; val (white, gain) = print.at(us * 1000)
            c.receive(up, 0f, neg); c.scene(neg, Look.place(rotation), RawFrame.gains(white.toList()), eyes[l.eye]?.matrix(white) ?: Live.PHONE, ease, view); c.look(view, Look.recipe(film), gain / l.light * 2f.pow(ev), Look.along(0), 0f, done); true }
        Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(c.pixels(done)) }
    }

    /** Writes the whole clip to [file] as H.264 with AAC sound. [step] hears how far it has got, from 0 to 1, and stops it by answering false. True if it finished. */
    fun clip(file: FileDescriptor, film: Film, ev: Float, bits: Int, step: (Float) -> Boolean): Boolean = Chip(false).use { c ->
        val start = lights.first; val long = max(1L, lights.last - start); val recipe = Look.recipe(film); val print = Print(moments, eyes, film)
        val tape = Tape(file, n.Reader(Negative.SOUND), start, n["fps"]!!.toInt(), min(bits.toLong(), 3_800_000_000L * 8_000_000 / long).toInt())       // MP4 files can't pass 4 GB
        val neg = c.sheet(w, h); var calm = c.sheet(w, h); var spare = c.sheet(w, h); val view = c.sheet(outW, outH); var before: Lit? = null; var whole = true
        tape.use { val window = c.window(tape.surface, outW, outH)
            n.Reader(Negative.KEY, Negative.FRAME).use { r -> play(c, r::next) { us, up -> if (us < start) { c.check(up, neg); return@play true }
                val l = lights.near(us)!!; val (white, gain) = print.at(us * 1000); c.receive(up, 0f, neg)
                c.settle(neg, if (before?.eye == l.eye) calm else neg, if (before?.eye == l.eye) l.light / before!!.light else 1f, l.shot, l.read, spare); calm = spare.also { spare = calm }; before = l
                c.scene(calm, Look.place(rotation), RawFrame.gains(white.toList()), eyes[l.eye]?.matrix(white) ?: Live.PHONE, ease, view)
                check(c.show(window, (us - start) * 1000, all = true) { c.look(view, recipe, gain / l.light * 2f.pow(ev), Look.along(0), (us - start) / 1e6f) }) { "The video encoder stopped" }
                tape.catchUp(us - start); made = (us - start) / 1e6; whole = step((us - start).toFloat() / long); whole
            } }
            if (whole) tape.finish((made * 1e6).toLong()); c.drop(window) }
        whole
    }

    /** Encodes picture and sound and puts them together. */
    /** Microseconds of silence that Android's AAC encoder puts before the sound: 2048 samples. Without this, sound is late by as much. */
    private val LEAD = 2048 * 1_000_000L / Live.RATE
    private inner class Tape(file: FileDescriptor, private val sound: Negative.Reader, private val start: Long, fps: Int, bits: Int) : java.io.Closeable {
        private val muxer = MediaMuxer(file, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4); private var rolling = false; private val early = ArrayList<Triple<MediaCodec, ByteBuffer, MediaCodec.BufferInfo>>(); private val tracks = HashMap<MediaCodec, Int>()
        private val video = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC); val surface: Surface
        private var next = sound.next(); private val voice = if (next == null) null else MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC); private var used = 0; private val info = MediaCodec.BufferInfo()
        init {
            video.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface); setInteger(MediaFormat.KEY_BIT_RATE, bits); setInteger(MediaFormat.KEY_FRAME_RATE, fps); setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709); setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED); setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); surface = video.createInputSurface(); video.start()
            voice?.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, Live.RATE, 2).apply { setInteger(MediaFormat.KEY_BIT_RATE, 192_000); setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC) }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); voice?.start()
        }
        /** Encodes sound up to a little past [us], and stores whatever is ready. */
        fun catchUp(us: Long) {
            while (voice != null) {
                val p = next ?: break; val at = p.time / 1000 + used / 4 * 1_000_000L / Live.RATE - start - LEAD; if (at > us + 300_000) break
                if (at < 0) { used = min(p.data.size.toLong(), used + (-at * Live.RATE / 1_000_000 + 1) * 4).toInt(); if (used >= p.data.size) { next = sound.next(); used = 0 }; continue }      // from before the first frame
                val i = voice.dequeueInputBuffer(0); if (i < 0) { drain(voice, 1000); continue }
                val b = voice.getInputBuffer(i)!!; val size = min(b.remaining() / 4 * 4, p.data.size - used); b.put(p.data, used, size); voice.queueInputBuffer(i, 0, size, at, 0); used += size; if (used >= p.data.size) { next = sound.next(); used = 0 }
            }
            voice?.let { drain(it, 0) }; drain(video, 0)
        }
        fun finish(long: Long) {
            catchUp(long); video.signalEndOfInputStream(); val until = SystemClock.elapsedRealtime() + 10_000
            voice?.let { v -> var i = v.dequeueInputBuffer(0); while (i < 0) { drain(v, 1000); i = v.dequeueInputBuffer(0) }; v.queueInputBuffer(i, 0, 0, long, MediaCodec.BUFFER_FLAG_END_OF_STREAM); while (!drain(v, 5000)) check(SystemClock.elapsedRealtime() < until) { "The sound didn't finish" } }
            while (!drain(video, 5000)) check(SystemClock.elapsedRealtime() < until) { "The picture didn't finish" }
            check(rolling) { "Nothing to save" }; muxer.stop()
        }
        /** Stores what [c] has ready. True at the end of its stream. */
        private fun drain(c: MediaCodec, wait: Long): Boolean { while (true) {
            val i = c.dequeueOutputBuffer(info, wait)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { tracks[c] = muxer.addTrack(c.outputFormat); if (tracks.size == if (voice == null) 1 else 2) { muxer.start(); rolling = true; early.forEach { (from, b, at) -> muxer.writeSampleData(tracks[from]!!, b, at) }; early.clear() } }
            if (i < 0) { if (i == MediaCodec.INFO_TRY_AGAIN_LATER) return false; continue }
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) { val b = c.getOutputBuffer(i)!!
                if (rolling) muxer.writeSampleData(tracks[c]!!, b, info) else early += Triple(c, ByteBuffer.allocateDirect(info.size).put(b.position(info.offset).limit(info.offset + info.size) as ByteBuffer).flip() as ByteBuffer, MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) }) }
            c.releaseOutputBuffer(i, false); if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
        } }
        override fun close() { sound.close(); for (c in listOfNotNull(video, voice)) { runCatching { c.stop() }; c.release() }; surface.release(); runCatching { muxer.release() } }
    }
}

/**
 * Develops negatives in the background, one at a time: as a visible service while the app has just been used, or as a scheduled job that waits for
 * the charger. A negative stays marked "todo" until its clip is safely saved, so one that was interrupted is picked up next time.
 */
class Darkroom : JobService() {
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        startForeground(1, note(this, null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC); val app = applicationContext; stop = false
        worker.execute { work(app); Handler(mainLooper).post { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(id) } }; return START_NOT_STICKY
    }
    override fun onTimeout(id: Int, type: Int) { stop = true; stopSelf() }
    override fun onStartJob(p: JobParameters): Boolean { stop = false; val app = applicationContext; worker.execute { work(app); jobFinished(p, todo(app).isNotEmpty()) }; return true }
    override fun onStopJob(p: JobParameters): Boolean { stop = true; return true }

    companion object {
        private val worker = Executors.newSingleThreadExecutor(); @Volatile private var stop = false; private const val COOL = "Paused to cool down"
        /** The negative being developed, how far it has got, and why it's waiting, if it is. */
        @Volatile var busy: Negative? = null; private set
        @Volatile var progress = 0f; private set
        @Volatile var pause: String? = null; private set
        /** Set while the camera records, which must have the phone to itself. */
        @Volatile var rolling = false
        /** Hears about each negative that is finished, or that failed, on the main thread. */
        @Volatile var onDone: ((Negative) -> Unit)? = null

        // Outside the app's private folder only because it's bigger on some phones. Other apps can't read it, and it goes when the app is removed.
        fun folder(c: Context) = File(c.getExternalFilesDir(null) ?: c.filesDir, "negatives").apply { mkdirs() }
        fun negatives(c: Context) = Negative.list(folder(c))
        private fun patient(c: Context) = c.getSharedPreferences("app", Context.MODE_PRIVATE).getBoolean("patient", false)
        fun charging(c: Context) = c.getSystemService(BatteryManager::class.java).isCharging
        fun heat(c: Context) = c.getSystemService(PowerManager::class.java).let { it.currentThermalStatus to it.getThermalHeadroom(10) }
        private fun todo(c: Context) = negatives(c).filter { it["todo"] != null }

        /** Starts on whatever is waiting to be developed, now or when the phone next charges, as the settings say. Call while the app is on screen. */
        fun go(c: Context) {
            val all = todo(c); if (all.isEmpty() || busy != null) return                            // it takes the next one itself
            if (!patient(c) || charging(c) || all.any { it["todo"] == "now" }) runCatching { c.startForegroundService(Intent(c, Darkroom::class.java)) }.onFailure { Log.w("Silverlab", "Can't develop in the background", it) }
            else c.getSystemService(JobScheduler::class.java).schedule(JobInfo.Builder(1, ComponentName(c, Darkroom::class.java)).setRequiresCharging(true).setPersisted(false).build())
        }

        private fun work(c: Context) { while (!stop) {
            val n = todo(c).lastOrNull { it["todo"] == "now" || !patient(c) || charging(c) } ?: break; busy = n; progress = 0f
            val tries = (n["tries"]?.toInt() ?: 0) + 1; n.set("tries" to tries)                  // counted first, in case it takes the app down with it
            val lock = c.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "silverlab:darkroom").apply { setReferenceCounted(false) }
            val done = runCatching { check(tries <= 3) { "It failed three times" }; develop(c, n, lock) }.onFailure { Log.w("Silverlab", "Couldn't develop ${n.name}", it) }; if (lock.isHeld) lock.release()
            if (done.isFailure && File(n.file.path).exists()) n.set("todo" to null, "tries" to null, "failed" to (done.exceptionOrNull()?.takeIf { it.javaClass == IllegalStateException::class.java }?.message?.ifBlank { null } ?: "Something went wrong"))      // only the reasons written for people
            busy = null; pause = null; if (done.getOrNull() == false) { n.set("tries" to null); if (stop) break }
            Handler(Looper.getMainLooper()).post { onDone?.invoke(n) }
        }; busy = null }

        /** False if it was asked to stop, so the negative keeps its place in the queue. */
        private fun develop(c: Context, n: Negative, lock: PowerManager.WakeLock): Boolean {
            val file = c.contentResolver; n["part"]?.let { file.delete(Uri.parse(it), null, null) }              // a clip that was cut off last time
            val d = Developer(n); if (!d.worth) { n.delete(); return true }
            val film = LOOKS.find { it.name == n["film"] } ?: PORTRAIT; val ev = n["ev"]?.toFloat() ?: 0f; val begun = SystemClock.elapsedRealtime(); var told = 0L; val order = n["order"]
            val uri = checkNotNull(file.insert(Videos.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MC.DISPLAY_NAME, n.name + (if (n["clip"] == null) "" else "_" + film.name.replace(' ', '_') + "_" + System.currentTimeMillis() / 1000 % 100_000) + ".mp4"); put(MC.MIME_TYPE, "video/mp4"); put(MC.RELATIVE_PATH, "Pictures/Silverlab"); put(MC.DATE_TAKEN, n["taken"]?.toLong() ?: System.currentTimeMillis()); put(MC.IS_PENDING, 1)
            })) { "No room for the clip" }
            n.set("part" to uri); val bits = Quality.entries.find { it.name == n["quality"] }?.finished ?: 20_000_000
            val whole = try { file.openFileDescriptor(uri, "rw")!!.use { fd -> check(StatFs(folder(c).path).availableBytes > d.seconds * bits / 8 + 200_000_000) { "Not enough storage for the clip" }; d.clip(fd.fileDescriptor, film, ev, bits) { p ->
                val now = SystemClock.elapsedRealtime()
                if (now - told > 1000) { told = now; lock.acquire(600_000); progress = p; c.getSystemService(NotificationManager::class.java).notify(1, note(c, n)); wait(c, n, lock) }
                !stop && n.file.exists() && n["order"] == order
            } } } catch (e: Exception) { file.delete(uri, null, null); n.set("part" to null); throw e }
            // The negative is only let go once the gallery really has the clip.
            val saved = whole && plays(c, uri, if (n["seconds"] == null) d.made else d.seconds) && file.update(uri, ContentValues().apply { put(MC.IS_PENDING, 0) }, null, null) == 1
            if (!saved) { file.delete(uri, null, null); if (n.file.exists()) n.set("part" to null); check(!whole) { "The gallery didn't take the clip" }; return false }
            val took = (SystemClock.elapsedRealtime() - begun) / 1000f; Log.i("Silverlab", "Developed ${n.name} (${n["seconds"]} s, ${n["width"]}x${n["height"]}) on ${film.name} in $took s")
            n.set("part" to null, "clip" to uri, "todo" to null, "tries" to null, "failed" to null, "took" to took, "seconds" to (n["seconds"] ?: d.made))
            if (!c.getSharedPreferences("app", Context.MODE_PRIVATE).getBoolean("keep", true)) n.delete()
            return true
        }
        private fun plays(c: Context, uri: Uri, seconds: Double) = runCatching { MediaMetadataRetriever().use { it.setDataSource(c, uri); it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() > seconds * 900 } }.getOrDefault(false)
        /** Holds on while the camera is recording or the phone is hot. */
        private fun wait(c: Context, n: Negative, lock: PowerManager.WakeLock) { while (!stop) {
            val (now, soon) = heat(c); val why = if (rolling) "Waiting for the camera" else if (now >= 3 || soon >= 1 || pause == COOL && now >= 2) COOL else null
            pause = why; if (why == null) return
            c.getSystemService(NotificationManager::class.java).notify(1, note(c, n)); lock.acquire(600_000); SystemClock.sleep(1000)
        } }

        private fun note(c: Context, n: Negative?): Notification {
            c.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("darkroom", "Developing videos", NotificationManager.IMPORTANCE_LOW))
            return Notification.Builder(c, "darkroom").setSmallIcon(R.drawable.icon_fg).setContentTitle("Developing your video").setContentText(pause ?: n?.let { "${(progress * 100).toInt()}% done" }).setProgress(100, (progress * 100).toInt(), n == null).setOngoing(true).setOnlyAlertOnce(true)
                .setContentIntent(PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
        }
    }
}
