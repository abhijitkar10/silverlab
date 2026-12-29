package app.silverlab

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.*
import android.provider.MediaStore.MediaColumns as MC
import android.provider.MediaStore.Images.Media as Photos
import android.provider.MediaStore.Video.Media as Videos
import android.util.Log
import android.view.*
import android.widget.*
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

private const val BG = 0xFF1C1C1E.toInt()
private const val SURFACE = 0xFF2C2C2E.toInt()
private const val LINE = 0xFF48484A.toInt()
private const val TEXT = 0xFFF2F2F7.toInt()
private const val MUTED = 0xFFAEAEB2.toInt()
private const val HINT = 0xFFFFD60A.toInt()
private const val RED = 0xFFFF453A.toInt()
private val KEEP = listOf("Make", "Model", "DateTime", "DateTimeOriginal", "ExposureTime", "FNumber", "ISOSpeedRatings", "FocalLength")

class MainActivity : Activity(), TextureView.SurfaceTextureListener {
    private val ui = Handler(Looper.getMainLooper())
    private val darkroom = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("app", MODE_PRIVATE) }
    private val preview = Preview()
    private val recorder by lazy { Recorder(this) }
    private lateinit var camera: Camera
    private lateinit var finder: TextureView
    private lateinit var thumb: ImageView
    private lateinit var busy: ProgressBar
    private lateinit var shutter: View
    private lateinit var lensButton: TextView
    private lateinit var rawButton: TextView
    private lateinit var modeButton: TextView
    private lateinit var topBar: View
    private lateinit var thumbBox: View
    private lateinit var player: View
    private lateinit var tape: VideoView
    private lateinit var guide: View
    private lateinit var review: View
    private lateinit var compare: View
    private lateinit var proofs: List<ImageView>
    private lateinit var marker: View
    private lateinit var hold: TextView
    private lateinit var reviewPhoto: ZoomView
    private lateinit var saveCopy: TextView
    private lateinit var shootStrip: Strip
    private lateinit var reviewStrip: Strip

    private var film = PORTRAIT
    private var ev = 0f
    private var light = 8f
    private var gain = 1f
    private var lens = 0
    private var turn = 0
    private var pending = 0
    private var saveRaw = false
    private var sound = true
    private var video = false
    private var rolling = 0L                        // when recording started, or 0
    private var clip: Uri? = null                   // the last thing made, if it was a video
    private var recipe: Look.Recipe? = null
    private var natural = false
    private var timer = 0
    private var left = 0
    @Volatile private var longEdge = 4080
    private var lately = emptyList<Film>()

    // The last shot, kept so it can be developed again on another film.
    private var shot: Frame? = null
    private var shotFilm = PORTRAIT
    private var shotEv = 0f
    private class Print(val bitmap: Bitmap, val frame: Frame, val film: Film, val ev: Float, var uri: Uri?)
    private var print: Print? = null
    @Volatile private var job = 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        film = LOOKS.find { it.name == prefs.getString("film", null) } ?: PORTRAIT
        saveRaw = prefs.getBoolean("raw", false); sound = prefs.getBoolean("sound", true)
        camera = Camera(this,
            onLight = { v, faces -> ui.post {
                light = v; val s = suggest(v, faces, natural)
                if (s == lately) shootStrip.hint(s) else lately = s         // wait for two in a row, so it doesn't flicker
            } },
            onShot = { first, rest -> ui.post { ready(); received(first, rest) } },
            onError = { ui.post { cut(); ready(); say(it) } })
        build()
        if (state == null) shared(intent)
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) { if (o != ORIENTATION_UNKNOWN) turn = (o + 45) / 90 % 4 * 90 }
        }.enable()
        if (!allowed()) requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
        ui.post(object : Runnable { override fun run() { meter(); ui.postDelayed(this, 250) } })
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); shared(intent) }
    private fun shared(i: Intent) { if (i.action == Intent.ACTION_SEND) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let(::load) }

    private fun allowed() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    override fun onRequestPermissionsResult(code: Int, p: Array<String>, r: IntArray) {
        if (code == 2) { if (p.isNotEmpty()) record(); return }         // with or without the microphone
        if (allowed()) start() else say("Silverlab needs the camera. Allow it in Settings, Apps, Silverlab.")
    }
    override fun onResume() { super.onResume(); start() }
    override fun onPause() { super.onPause(); cancelTimer(); cut(); camera.close() }
    override fun onDestroy() { super.onDestroy(); ui.removeCallbacksAndMessages(null) }
    override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) = start()
    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {}
    override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { camera.close(); return true }
    override fun onSurfaceTextureUpdated(t: SurfaceTexture) = look()

    private fun start() {
        val t = finder.surfaceTexture ?: return
        if (!allowed()) return
        val all = camera.lenses
        if (all.isEmpty()) return say("This phone doesn't share RAW photos with apps")
        ready(); lens %= all.size; lensButton.text = all[lens].label
        longEdge = all[lens].longEdge; val l = all[lens]
        if (!video) camera.open(l, t) else recorder.open { s -> ui.post { if (!video) return@post
            if (s == null) { mode(false); say("This phone can't record these looks") } else camera.open(l, t, s, fps()) } }
    }
    /** Film runs at 24 frames a second, and electronic cameras at 30. */
    private fun fps() = if (film.digital == null) 24 else 30

    /** Meters the viewfinder with the same rule as the final photo, so what you see is what you get. */
    private fun meter() {
        if (!finder.isAvailable || review.isShown || player.isShown) return
        val b = finder.getBitmap(48, 64) ?: return
        val px = IntArray(48 * 64); b.getPixels(px, 0, 48, 0, 0, 48, 64); b.recycle()
        natural = natural(px)
        fun lin(v: Int) = ((v / 255f + .055f) / 1.055f).pow(2.4f)
        val target = Engine.meter(FloatArray(px.size) { val c = px[it]
            .2126f * lin(c shr 16 and 255) + .7152f * lin(c shr 8 and 255) + .0722f * lin(c and 255) }, light, film)
        gain += (target - gain) * .5f; recorder.gain = gain * 2f.pow(ev)
    }
    private fun look() { recipe?.let { finder.setRenderEffect(preview.effect(it, gain * 2f.pow(ev), finder.width, finder.height, turn)) } }

    private val tick = object : Runnable { override fun run() {
        if (left == 0) return expose()
        hold.text = "${left--}"; hold.visibility = View.VISIBLE; ui.postDelayed(this, 1000)
    } }
    private fun counting() = ui.hasCallbacks(tick)
    private fun cancelTimer() { if (counting()) { ui.removeCallbacks(tick); hold.visibility = View.GONE } }
    private fun shoot() { if (rolling != 0L) cut() else if (counting()) cancelTimer() else if (shutter.isEnabled) { left = timer; tick.run() } }

    private fun expose() {
        hold.visibility = View.GONE
        if (video) return record()
        val frames = Merge.frames(light)
        if (pending >= if (frames > 1) 1 else 3) return say("Still developing. Try again in a moment.")   // bursts need a lot of memory
        if (frames > 1) { hold.text = "Hold still"; hold.visibility = View.VISIBLE }
        shutter.isEnabled = false; shutter.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        finder.animate().alpha(.3f).setDuration(60).withEndAction { finder.animate().alpha(1f).duration = 120 }
        camera.shoot(turn, frames, if (saveRaw) ({ create("dng", "image/x-adobe-dng")?.let { contentResolver.openOutputStream(it) } }) else null)
    }
    private fun ready() { shutter.isEnabled = true; if (rolling == 0L) hold.visibility = View.GONE }

    /** Starts a clip. The first time, this asks for the microphone, and records without sound if refused. */
    private fun record() {
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (sound && !mic && !prefs.getBoolean("asked", false)) { prefs.edit().putBoolean("asked", true).apply(); return requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2) }
        if (Recorder.room() < 5_000_000) return say("Not enough storage left to record")
        val uri = create("mp4", "video/mp4"); val file = uri?.let { runCatching { contentResolver.openFileDescriptor(it, "rw") }.getOrNull() } ?: return say("Couldn't start a video. Is storage full?")
        if (sound && !mic) say("No sound: the microphone isn't allowed. Change it in Settings, Apps, Silverlab.")
        rolling = SystemClock.elapsedRealtime(); val rate = if (film.digital?.tape != null) 32000 else 48000      // tape had a 32 kHz setting
        camera.roll(true, white = film.digital == null); recorder.gain = gain * 2f.pow(ev)
        val held = if (camera.lenses[lens].front) (360 - turn) % 360 else turn            // the front camera sees the phone from the other side
        recorder.start(file, held, fps(), if (sound && mic) rate else null) { good, full ->
            if (good) contentResolver.update(uri, ContentValues().apply { put(MC.IS_PENDING, 0) }, null, null) else contentResolver.delete(uri, null, null)
            val small = if (good) runCatching { contentResolver.loadThumbnail(uri, android.util.Size(320, 320), null) }.getOrNull() else null
            ui.post {
                rolling = 0; camera.roll(false, white = false); dress(); hold.visibility = View.GONE
                if (good) { clip = uri; thumb.setImageBitmap(small) } else say("Nothing was recorded")
                if (good && full) say("Stopped recording: storage is full, or the clip reached 4 GB")
            }
        }
        shutter.performHapticFeedback(HapticFeedbackConstants.CONFIRM); dress(); clock.run()
    }
    private val clock = object : Runnable { override fun run() {
        if (rolling == 0L) return
        val t = (SystemClock.elapsedRealtime() - rolling) / 1000; hold.text = String.format(Locale.US, "%d:%02d", t / 60, t % 60); hold.visibility = View.VISIBLE
        if (getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) { cut(); say("Stopped recording because the phone is too hot") }
        ui.removeCallbacks(this); ui.postDelayed(this, 500)
    } }
    /** Ends a clip, if there is one. */
    private fun cut() { if (rolling != 0L) recorder.stop() }

    private fun mode(v: Boolean) { video = v; cancelTimer(); dress(); start() }
    /** Matches the controls to photo mode, video mode or recording, when only stop, zoom and exposure stay. */
    private fun dress() {
        val on = rolling != 0L; finder.keepScreenOn = on
        listOf(topBar, shootStrip, thumbBox, modeButton).forEach { it.visibility = if (on) View.INVISIBLE else View.VISIBLE }
        shutter.background = GradientDrawable().apply { if (on) cornerRadius = dp(12).toFloat() else shape = GradientDrawable.OVAL; setColor(if (video) RED else TEXT); setStroke(dp(5), LINE) }
        shutter.contentDescription = if (on) "Stop recording" else if (video) "Start recording" else "Take photo"
        modeButton.text = if (video) "Photo" else "Video"; modeButton.contentDescription = "Switch to ${modeButton.text}"; showRaw()
    }
    /** The next lens. While recording, only zoom on the camera in use. */
    private fun nextLens() { val all = camera.lenses; if (all.isEmpty()) return; val id = all[lens % all.size].id; do lens = (lens + 1) % all.size while (rolling != 0L && all[lens].id != id); start() }
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (code != KeyEvent.KEYCODE_VOLUME_DOWN && code != KeyEvent.KEYCODE_VOLUME_UP || review.isShown || guide.isShown || player.isShown) return super.onKeyDown(code, e)
        if (e.repeatCount == 0) shoot(); return true
    }

    private fun wait(on: Boolean) { pending += if (on) 1 else -1; busy.visibility = if (pending > 0) View.VISIBLE else View.GONE; reviewBusy.visibility = busy.visibility }
    private fun <T> timed(what: String, work: () -> T): T { val t = SystemClock.elapsedRealtime(); return work().also { Log.d("Silverlab", "$what in ${SystemClock.elapsedRealtime() - t} ms") } }

    /** Merges a night burst, then develops it. */
    private fun received(first: RawFrame, rest: MutableList<ShortArray>) {
        if (rest.isEmpty()) return develop(first, film, ev, save = true)
        val film = film; val ev = ev; val n = rest.size + 1; wait(true)
        darkroom.execute {
            val f = runCatching { timed("Merged $n frames") {
                val m = Merge(first); m.addAll(rest); Log.d("Silverlab", "Used ${m.depth} frames per pixel"); m.result().also { it.exif = first.exif }
            } }.getOrDefault(first)
            ui.post { wait(false); develop(f, film, ev, save = true) }
        }
    }

    /** Opens a RAW file or ordinary picture to develop. */
    private fun load(uri: Uri) {
        if (uri.scheme != "content") return
        wait(true)
        darkroom.execute {
            val f = runCatching { contentResolver.openFileDescriptor(uri, "r")!!.use { fd -> java.io.FileInputStream(fd.fileDescriptor).channel.use { Dng.read(it.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, it.size())) } } }.getOrNull()
                ?: runCatching { picture(uri) }.getOrNull()
            val raw = f is RawFrame || contentResolver.getType(uri) != "image/x-adobe-dng"
            ui.post {
                wait(false)
                if (f == null) return@post say("Silverlab can't read that file")
                if (!raw) say("This kind of RAW can't be read, so its preview picture is used")
                develop(f, film, 0f, save = false); openReview()
            }
        }
    }
    private fun picture(uri: Uri): Frame {
        val b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val long = max(info.size.width, info.size.height); if (long > 4080) d.setTargetSize(info.size.width * 4080 / long, info.size.height * 4080 / long)
        }
        require(b.width >= 64 && b.height >= 64)
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return PictureFrame(px, b.width, b.height).also { f -> f.exif = runCatching {
            contentResolver.openInputStream(uri)!!.use { s -> val e = ExifInterface(s); KEEP.mapNotNull { k -> e.getAttribute(k)?.let { k to it } }.toMap() } }.getOrDefault(emptyMap()) }
    }
    @Deprecated("Fine for a plain Activity") override fun onActivityResult(code: Int, result: Int, data: Intent?) { data?.data?.let(::load) }

    /** Turns a developed photo the right way up, shrinking it if its long edge is over [size]. */
    private fun upright(px: IntArray, w: Int, h: Int, turn: Int, size: Int = max(w, h)): Bitmap {
        val flat = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888); val k = min(1f, size.toFloat() / max(w, h))
        return if (turn == 0 && k == 1f) flat else Bitmap.createBitmap(flat, 0, 0, w, h, Matrix().apply { setScale(k, k); postRotate(turn.toFloat()) }, k < 1f)
    }

    private fun develop(f: Frame, film: Film, ev: Float, save: Boolean) {
        shot = f; shotFilm = film; shotEv = ev; wait(true)
        val mine = ++job
        darkroom.execute {
            // Skip looks the user has already moved past; never skip a new photo.
            val done = if (!save && mine != job) null else runCatching {
                val (px, s) = timed("Developed ${f.width}x${f.height} EV ${f.ev} on ${film.name}") { val s = Engine.fit(f, film); Engine.develop(s, film, Engine.meter(f, film) * 2f.pow(ev)) to s }
                Print(upright(px, s.width, s.height, s.rotation, film.width), f, film, ev, null).also { if (save) it.uri = timed("Saved") { write(it) } }
            }
            ui.post {
                wait(false)
                done?.onSuccess { p ->
                    if (save && p.uri == null) say("Couldn't save the photo. Is storage full?")
                    if (mine == job) {
                        val bmp = p.bitmap; print = p; reviewPhoto.photo = bmp; saveCopy.visibility = if (save) View.INVISIBLE else View.VISIBLE
                        clip = null; thumb.setImageBitmap(Bitmap.createScaledBitmap(bmp, 160, 160 * bmp.height / bmp.width, true))
                    }
                }?.onFailure { say("Couldn't develop that photo") }
            }
        }
    }

    private fun create(ext: String, mime: String): Uri? = contentResolver.insert(if (ext == "mp4") Videos.EXTERNAL_CONTENT_URI else Photos.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MC.DISPLAY_NAME, "SL_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + "." + ext)
        put(MC.MIME_TYPE, mime); put(MC.RELATIVE_PATH, "Pictures/Silverlab"); put(MC.DATE_TAKEN, System.currentTimeMillis())
        if (ext == "mp4") put(MC.IS_PENDING, 1)               // hidden from the gallery until it's finished
    })
    private fun write(p: Print): Uri? {
        val uri = create("jpg", "image/jpeg") ?: return null
        val ok = runCatching { contentResolver.openOutputStream(uri)!!.use { p.bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) } }.getOrDefault(false)
        if (!ok) contentResolver.delete(uri, null, null)
        else runCatching { contentResolver.openFileDescriptor(uri, "rw")!!.use { fd -> ExifInterface(fd.fileDescriptor).apply {
            p.frame.exif.forEach(::setAttribute); setAttribute(ExifInterface.TAG_SOFTWARE, "Silverlab"); setAttribute(ExifInterface.TAG_ORIENTATION, "1")
            setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, p.film.name + if (p.ev == 0f) "" else String.format(Locale.US, ", %+.1f EV", p.ev)); saveAttributes()
        } } }.onFailure { Log.w("Silverlab", "No camera details saved", it) }
        return uri.takeIf { ok }
    }
    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ---- Interface ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun label(s: String, size: Float = 14f, colour: Int = TEXT, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(colour); if (bold) typeface = Typeface.create(Typeface.DEFAULT, 600, false)
    }
    private fun button(s: String, tap: () -> Unit) = label(s).apply {
        gravity = Gravity.CENTER; minWidth = dp(48); minHeight = dp(48); setPadding(dp(12), 0, dp(12), 0); clickable(tap)
    }
    private fun View.clickable(tap: () -> Unit) {
        val v = TypedArrayHelper.ripple(context); foreground = v; isFocusable = true; setOnClickListener { tap() }
    }
    private object TypedArrayHelper {
        fun ripple(c: android.content.Context) = c.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run { getDrawable(0).also { recycle() } }
    }
    private fun column(vararg v: View) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; v.forEach(::addView) }
    private fun bar(vararg v: View) = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; v.forEach(::addView) }
    private fun gap() = Space(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
    private fun <V : View> V.sized(w: Int, h: Int, weight: Float = 0f): V { layoutParams = LinearLayout.LayoutParams(w, h, weight); return this }

    /** Row of films. The second line says what each film resembles, or flags it when it suits the light. */
    private inner class Strip(val pick: (Film) -> Unit) : HorizontalScrollView(this@MainActivity) {
        private val row = bar()
        private var hinted = emptyList<Film>()
        init {
            isHorizontalScrollBarEnabled = false; setPadding(dp(8), 0, dp(8), 0); clipToPadding = false; addView(row)
            LOOKS.forEach { f ->
                row.addView(column(label(f.name, 15f, bold = true), label("Like ${f.like}", 12f, MUTED), View(context).sized(-1, dp(2)).apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(6) })
                    .apply { setPadding(dp(8), dp(8), dp(8), 0); clickable { pick(f) } })
            }
        }
        fun hint(f: List<Film>) { if (f != hinted) { hinted = f; LOOKS.forEachIndexed { i, x -> ((row.getChildAt(i) as ViewGroup).getChildAt(1) as TextView).apply {
            text = if (x in f) "Suits this light" else "Like ${x.like}"; setTextColor(if (x in f) HINT else MUTED) } } } }
        fun select(f: Film) = LOOKS.forEachIndexed { i, x ->
            val cell = row.getChildAt(i) as ViewGroup; cell.isSelected = x === f
            cell.getChildAt(2).setBackgroundColor(if (x === f) TEXT else Color.TRANSPARENT); (cell.getChildAt(0) as TextView).setTextColor(if (x === f) TEXT else MUTED)
            if (x === f) post { smoothScrollTo(cell.left - (width - cell.width) / 2, 0) }
        }
    }

    private fun exposure(onMove: (Float) -> Unit, onDone: (Float) -> Unit): Pair<View, SeekBar> {
        val value = label("0 EV", 13f, MUTED).apply { minWidth = dp(64); gravity = Gravity.END }
        val seek = SeekBar(this).apply {
            max = 40; progress = 20; contentDescription = "Exposure"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {
                    val v = (p - 20) / 10f; value.text = if (p == 20) "0 EV" else String.format(Locale.US, "%+.1f EV", v); if (user) onMove(v)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) = onDone((s.progress - 20) / 10f)
            })
        }
        return bar(label("Exposure", 13f, MUTED), seek.sized(0, dp(40), 1f), value).apply { setPadding(dp(16), 0, dp(16), 0) } to seek
    }

    private fun choose(f: Film) {
        val old = fps(); film = f; prefs.edit().putString("film", f.name).apply(); shootStrip.select(f)
        java.util.concurrent.ForkJoinPool.commonPool().execute { val r = Look.recipe(f); ui.post { if (f === film) { recipe = r; recorder.recipe = r; look() } } }
        if (video) { if (fps() != old) start() } else darkroom.execute { Engine.prepare(f, longEdge) }
    }

    private fun build() {
        finder = TextureView(this).apply {
            surfaceTextureListener = this@MainActivity; contentDescription = "Viewfinder. Tap to focus."
            setOnTouchListener { v, e -> if (e.action == MotionEvent.ACTION_UP) {
                camera.focusAt(e.x / v.width, e.y / v.height); v.performClick()
                marker.x = e.x - marker.width / 2; marker.y = e.y - marker.height / 2
                marker.animate().cancel(); marker.alpha = 1f; marker.animate().alpha(0f).setStartDelay(900).duration = 200
            }; true }
        }
        marker = View(this).apply { alpha = 0f; background = GradientDrawable().apply { cornerRadius = dp(4).toFloat(); setStroke(dp(2), HINT) } }
        hold = label("", 15f, bold = true).apply { visibility = View.GONE; setPadding(dp(12), dp(6), dp(12), dp(6)); background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(BG) }; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        rawButton = button("") { if (video) sound = !sound else saveRaw = !saveRaw; prefs.edit().putBoolean("raw", saveRaw).putBoolean("sound", sound).apply(); showRaw() }
        shootStrip = Strip(::choose)
        thumb = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(SURFACE); contentDescription = "Last photo or video"; clickable { clip.let { if (it != null) watch(it) else if (print != null) openReview() } } }
        busy = ProgressBar(this).apply { visibility = View.GONE }
        shutter = View(this).apply { setOnClickListener { shoot() } }
        lensButton = button("1x") { nextLens() }.apply { setPadding(0, 0, 0, 0); maxLines = 1; contentDescription = "Switch lens"; background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setStroke(dp(1), LINE) } }
        modeButton = button("") { mode(!video) }.apply { setPadding(0, 0, 0, 0) }

        thumbBox = FrameLayout(this).apply { addView(thumb, dp(56), dp(56)); addView(busy, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER)) }
        val finderBox = object : FrameLayout(this) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w) * 4 / 3, MeasureSpec.EXACTLY))
        }.apply { addView(finder); addView(marker, dp(64), dp(64)); addView(hold, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(16) }) }
        topBar = bar(rawButton, button("Timer off") {}.apply { setOnClickListener { cancelTimer(); timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 }; text = if (timer == 0) "Timer off" else "Timer $timer s" } }, gap(), button("Open") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 1) }, button("Film guide") { guide.visibility = View.VISIBLE })
        val main = column(
            topBar.sized(-1, dp(48)),
            finderBox.sized(-1, -2),
            exposure({ ev = it; recorder.gain = gain * 2f.pow(ev); look() }, {}).first.sized(-1, dp(40)),
            shootStrip.sized(-1, -2),
            bar(bar(thumbBox.sized(dp(56), dp(56))).sized(0, -2, 1f), shutter.sized(dp(72), dp(72)),
                bar(gap(), modeButton.sized(-2, dp(48)), gap(), lensButton.sized(dp(56), dp(48))).sized(0, -2, 1f)).apply { setPadding(dp(24), 0, dp(24), 0) }.sized(-1, 0, 1f),
        )
        guide = buildGuide(); review = buildReview(); compare = buildCompare(); player = buildPlayer(); dress()
        val root = FrameLayout(this).apply {
            setBackgroundColor(BG); addView(main); addView(player); addView(review); addView(compare); addView(guide)
            setOnApplyWindowInsetsListener { v, i -> val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()); v.setPadding(b.left, b.top, b.right, b.bottom); WindowInsets.CONSUMED }
        }
        // Screen readers should only find the top screen, not the ones behind it.
        val screens = listOf(main, player, review, compare, guide)
        root.viewTreeObserver.addOnGlobalLayoutListener {
            val top = screens.last { it.visibility == View.VISIBLE }
            screens.forEach { it.importantForAccessibility = if (it === top) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        }
        setContentView(root); choose(film)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(0) { when { guide.isShown -> guide.visibility = View.GONE; compare.isShown -> compare.visibility = View.GONE; review.isShown -> review.visibility = View.GONE; player.isShown -> unwatch(); else -> moveTaskToBack(true) } }
    }

    private fun showRaw() {
        rawButton.text = if (video) (if (sound) "Sound on" else "Sound off") else if (saveRaw) "RAW saved too" else "JPEG only"
        rawButton.contentDescription = if (video) rawButton.text else "File format: ${rawButton.text}"
    }

    /** Plays the last clip. */
    private fun buildPlayer(): View {
        tape = VideoView(this).apply { setMediaController(MediaController(this@MainActivity)); setOnErrorListener { _, _, _ -> say("Can't play that video"); true } }
        return column(bar(button("Close") { unwatch() }, gap(), button("Share") { clip?.let { share(it, "video/mp4") } }).sized(-1, dp(48)),
            FrameLayout(this).apply { addView(tape, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)) }.sized(-1, 0, 1f)).apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
    }
    private fun watch(u: Uri) { player.visibility = View.VISIBLE; tape.setVideoURI(u); tape.start() }
    private fun unwatch() { tape.stopPlayback(); player.visibility = View.GONE }

    private lateinit var reviewSeek: SeekBar
    private lateinit var reviewBusy: ProgressBar
    private fun buildReview(): View {
        reviewPhoto = ZoomView(this).apply { contentDescription = "Developed photo. Double-tap for full size." }
        reviewBusy = ProgressBar(this).apply { visibility = View.GONE }
        reviewStrip = Strip { f -> shot?.let { reviewStrip.select(f); develop(it, f, shotEv, save = false) } }
        saveCopy = button("Save copy") {
            val b = print ?: return@button; saveCopy.visibility = View.INVISIBLE
            darkroom.execute { b.uri = write(b); val u = b.uri; ui.post { say(if (u != null) "Saved to Pictures/Silverlab" else "Couldn't save the photo") } }
        }
        val (row, seek) = exposure({}, { v -> shot?.let { develop(it, shotFilm, v, save = false) } }); reviewSeek = seek
        return column(
            bar(button("Close") { review.visibility = View.GONE }, reviewBusy.sized(dp(24), dp(24)), gap(), saveCopy, button("Compare") { openCompare() }, button("Share") { print?.uri?.let { share(it, "image/jpeg") } ?: say("Save a copy first, then share it") }).sized(-1, dp(48)),
            reviewPhoto.sized(-1, 0, 1f), row.sized(-1, dp(48)), reviewStrip.sized(-1, -2), Space(this).sized(1, dp(16)),
        ).apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
    }
    private fun openReview() { reviewStrip.select(shotFilm); reviewSeek.progress = Math.round(shotEv * 10) + 20; reviewStrip.hint((shot as? RawFrame)?.let { suggest(it.ev) } ?: emptyList()); review.visibility = View.VISIBLE }
    private fun share(u: Uri, mime: String) =
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))

    /** The same photo in every look, side by side. */
    private fun buildCompare(): View {
        proofs = LOOKS.map { f -> ImageView(this).apply { adjustViewBounds = true; contentDescription = "Photo on ${f.name}" } }
        val rows = LOOKS.indices.chunked(2).map { pair -> LinearLayout(this).apply { pair.forEach { i ->
            addView(column(proofs[i].sized(-1, -2), label(LOOKS[i].name, 14f, bold = true).apply { setPadding(0, dp(6), 0, dp(12)) }).apply {
                setPadding(dp(4), 0, dp(4), 0); clickable { compare.visibility = View.GONE; shot?.let { reviewStrip.select(LOOKS[i]); develop(it, LOOKS[i], shotEv, save = false) } }
            }.sized(0, -2, 1f)) } } }
        return column(bar(button("Close") { compare.visibility = View.GONE }, gap(), label("Tap one to develop it", 14f, MUTED).apply { setPadding(0, 0, dp(16), 0) }).sized(-1, dp(48)),
            ScrollView(this).apply { addView(column(*rows.toTypedArray()).apply { setPadding(dp(8), 0, dp(8), dp(16)) }) }.sized(-1, 0, 1f)).apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
    }
    private fun openCompare() {
        val f = shot ?: return; val ev = shotEv; proofs.forEach { it.setImageDrawable(null) }; compare.visibility = View.VISIBLE; wait(true)
        darkroom.execute {
            LOOKS.forEachIndexed { i, film -> runCatching { upright(Engine.proof(f, film, Engine.meter(f, film) * 2f.pow(ev)), f.width / Q, f.height / Q, f.rotation) }
                .onSuccess { ui.post { if (shot === f) proofs[i].setImageBitmap(it) } } }
            ui.post { wait(false) }
        }
    }

    private fun buildGuide(): View {
        fun rule() = View(this).apply { setBackgroundColor(LINE) }.sized(-1, 1)
        val list = column().apply { setPadding(dp(16), 0, dp(16), dp(32)) }
        list.addView(label("Which look for which shot", 20f, bold = true).apply { setPadding(0, dp(8), 0, dp(4)) })
        list.addView(label("Tap a row to load it.", 14f, MUTED).apply { setPadding(0, 0, 0, dp(8)) })
        SHOTS.forEach { (what, f) ->
            list.addView(bar(label(what, 15f).sized(0, -2, 1f), label(f.name, 15f, bold = true)).apply { minimumHeight = dp(48); clickable { choose(f); guide.visibility = View.GONE } }); list.addView(rule())
        }
        list.addView(label("The films", 20f, bold = true).apply { setPadding(0, dp(32), 0, 0) })
        LOOKS.forEach { f ->
            if (f === DIGICAMS[0]) {
                list.addView(label("The digicams", 20f, bold = true).apply { setPadding(0, dp(32), 0, dp(4)) })
                list.addView(label("Early digital cameras, copied from the pictures they made: hard highlights, sharp edges, soft noise and fewer megapixels.", 14f, MUTED))
            }
            if (f === CAMCORDERS[0]) {
                list.addView(label("The camcorders", 20f, bold = true).apply { setPadding(0, dp(32), 0, dp(4)) })
                list.addView(label("Home movies on small film and three kinds of tape. They work for photos too. Video in any look records at 4:3 with sound: 24 frames a second for film, 30 for the rest.", 14f, MUTED))
            }
            list.addView(label(f.name, 16f, bold = true).apply { setPadding(0, dp(16), 0, 0) })
            list.addView(label("Like ${f.like}", 13f, MUTED))
            list.addView(label("Best for: ${f.best}\nAvoid: ${f.avoid}\nExposure: ${f.tip}", 14f).apply { setLineSpacing(dp(3).toFloat(), 1f); setPadding(0, dp(6), 0, dp(16)) }); list.addView(rule())
        }
        list.addView(label("In the viewfinder, films marked “Suits this light” fit how bright the scene is, whether it has faces, and whether it is mostly greens and blues. The app can't tell a street from a beach, so check this guide for those. In dim light it takes several photos and merges them, so hold still. Video can't do that, so it gets noisier, and bright skies wash out sooner than in photos.", 14f, MUTED).apply { setPadding(0, dp(16), 0, 0) })
        return column(bar(button("Close") { guide.visibility = View.GONE }).sized(-1, dp(48)), ScrollView(this).apply { addView(list) }.sized(-1, 0, 1f))
            .apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
    }
}
