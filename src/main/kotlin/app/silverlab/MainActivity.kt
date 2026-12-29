package app.silverlab

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.media.FaceDetector
import android.net.Uri
import android.os.*
import android.provider.MediaStore.MediaColumns as MC
import android.provider.MediaStore.Images.Media as Photos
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
private val PLAIN = Grade("None", "Film only", { 0f }) {}
private val BEST = Grade("Auto", "Best match", { 0f }) {}
private val ADD = Grade("Add LUT", "Your .cube file", { 0f }) {}
private val KEEP = listOf("Make", "Model", "DateTime", "DateTimeOriginal", "ExposureTime", "FNumber", "ISOSpeedRatings", "FocalLength")

class MainActivity : Activity(), TextureView.SurfaceTextureListener {
    private val ui = Handler(Looper.getMainLooper())
    private val darkroom = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("app", MODE_PRIVATE) }
    private val preview = Preview()
    private lateinit var camera: Camera
    private lateinit var finder: TextureView
    private lateinit var thumb: ImageView
    private lateinit var busy: ProgressBar
    private lateinit var shutter: View
    private lateinit var lensButton: TextView
    private lateinit var rawButton: TextView
    private lateinit var guide: View
    private lateinit var review: View
    private lateinit var compare: View
    private lateinit var marker: View
    private lateinit var hold: TextView
    private lateinit var reviewPhoto: ZoomView
    private lateinit var saveCopy: TextView
    private lateinit var shootStrip: Strip<Film>
    private lateinit var reviewStrip: Strip<Film>
    private lateinit var gradeStrip: Strip<Grade>

    private var film = PORTRAIT
    private var ev = 0f
    private var light = 8f
    private var gain = 1f
    private var lens = 0
    private var turn = 0
    private var pending = 0
    private var saveRaw = false
    private var natural = false
    private var timer = 0
    private var left = 0
    @Volatile private var longEdge = 4080
    private var lately = emptyList<Film>()

    // The last shot, kept so it can be developed again on another film.
    private var shot: Frame? = null
    private var shotFilm = PORTRAIT
    private var shotEv = 0f
    private var shotGrade = PLAIN
    private var shotStrength = 1f
    private var autoEdit = false
    private var editing = false
    /** The user's own LUT files. */
    private val luts = java.util.concurrent.CopyOnWriteArrayList<Grade>()
    /** What editing one photo needs: evened-out light, what's in it, and the grades ranked for it. */
    private class Desk(val frame: Frame, val film: Film, val ev: Float, val known: Int, val light: FloatArray, val scene: Scene, val picks: List<Pick>)
    @Volatile private var desk: Desk? = null
    private class Print(val bitmap: Bitmap, val frame: Frame, val about: String, var uri: Uri?)
    private var print: Print? = null
    @Volatile private var job = 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        film = LOOKS.find { it.name == prefs.getString("film", null) } ?: PORTRAIT
        saveRaw = prefs.getBoolean("raw", false); autoEdit = prefs.getBoolean("edit", false)
        darkroom.execute { lutFiles().forEach { file -> runCatching { luts += lut(file.nameWithoutExtension, file.inputStream()) }.onFailure { Log.w("Silverlab", "Can't read ${file.name}", it) } } }
        camera = Camera(this,
            onLight = { v, faces -> ui.post {
                light = v; val s = suggest(v, faces, natural)
                if (s == lately) shootStrip.hint(s, "Suits this light") else lately = s         // wait for two in a row, so it doesn't flicker
            } },
            onShot = { first, rest -> ui.post { ready(); received(first, rest) } },
            onError = { ui.post { ready(); say(it) } })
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
        if (allowed()) start() else say("Silverlab needs the camera. Allow it in Settings, Apps, Silverlab.")
    }
    override fun onResume() { super.onResume(); start() }
    override fun onPause() { super.onPause(); cancelTimer(); camera.close() }
    override fun onDestroy() { super.onDestroy(); ui.removeCallbacksAndMessages(null) }
    override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) = start()
    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {}
    override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { camera.close(); return true }
    override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}

    private fun start() {
        val t = finder.surfaceTexture ?: return
        if (!allowed()) return
        val all = camera.lenses
        if (all.isEmpty()) return say("This phone doesn't share RAW photos with apps")
        ready(); lens %= all.size; lensButton.text = all[lens].label
        longEdge = all[lens].longEdge; camera.open(all[lens], t)
    }

    /** Meters the viewfinder with the same rule as the final photo, so what you see is what you get. */
    private fun meter() {
        if (!finder.isAvailable || review.isShown) return
        val b = finder.getBitmap(48, 64) ?: return
        val px = IntArray(48 * 64); b.getPixels(px, 0, 48, 0, 0, 48, 64); b.recycle()
        natural = natural(px)
        fun lin(v: Int) = ((v / 255f + .055f) / 1.055f).pow(2.4f)
        val target = Engine.meter(FloatArray(px.size) { val c = px[it]
            .2126f * lin(c shr 16 and 255) + .7152f * lin(c shr 8 and 255) + .0722f * lin(c and 255) }, light, film)
        gain += (target - gain) * .5f; look()
    }
    private fun look() = finder.setRenderEffect(preview.effect(film, gain * 2f.pow(ev)))

    private val tick = object : Runnable { override fun run() {
        if (left == 0) return expose()
        hold.text = "${left--}"; hold.visibility = View.VISIBLE; ui.postDelayed(this, 1000)
    } }
    private fun counting() = ui.hasCallbacks(tick)
    private fun cancelTimer() { if (counting()) { ui.removeCallbacks(tick); hold.visibility = View.GONE } }
    private fun shoot() { if (counting()) cancelTimer() else if (shutter.isEnabled) { left = timer; tick.run() } }

    private fun expose() {
        hold.visibility = View.GONE
        val frames = Merge.frames(light)
        if (pending >= if (frames > 1) 1 else 3) return say("Still developing. Try again in a moment.")   // bursts need a lot of memory
        if (frames > 1) { hold.text = "Hold still"; hold.visibility = View.VISIBLE }
        shutter.isEnabled = false; shutter.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        finder.animate().alpha(.3f).setDuration(60).withEndAction { finder.animate().alpha(1f).duration = 120 }
        camera.shoot(turn, frames, if (saveRaw) ({ create("dng", "image/x-adobe-dng")?.let { contentResolver.openOutputStream(it) } }) else null)
    }
    private fun ready() { shutter.isEnabled = true; hold.visibility = View.GONE }
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (code != KeyEvent.KEYCODE_VOLUME_DOWN && code != KeyEvent.KEYCODE_VOLUME_UP || review.isShown || guide.isShown) return super.onKeyDown(code, e)
        if (e.repeatCount == 0) shoot(); return true
    }

    private fun wait(on: Boolean) { pending += if (on) 1 else -1; busy.visibility = if (pending > 0) View.VISIBLE else View.GONE; reviewBusy.visibility = busy.visibility }
    private fun <T> timed(what: String, work: () -> T): T { val t = SystemClock.elapsedRealtime(); return work().also { Log.d("Silverlab", "$what in ${SystemClock.elapsedRealtime() - t} ms") } }

    /** Merges a night burst, then develops it. */
    private fun received(first: RawFrame, rest: MutableList<ShortArray>) {
        shotGrade = if (autoEdit) BEST else PLAIN; if (rest.isEmpty()) return develop(first, film, ev, save = true)
        val film = film; val ev = ev; val n = rest.size + 1; wait(true)
        darkroom.execute {
            val f = runCatching { timed("Merged $n frames") {
                val m = Merge(first); m.addAll(rest); Log.d("Silverlab", "Used ${m.depth} frames per pixel"); m.result().also { it.exif = first.exif }
            } }.getOrDefault(first)
            ui.post { wait(false); shotGrade = if (autoEdit) BEST else PLAIN; develop(f, film, ev, save = true) }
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
                shotGrade = if (autoEdit) BEST else PLAIN; develop(f, film, 0f, save = false); openReview()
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
    @Deprecated("Fine for a plain Activity") override fun onActivityResult(code: Int, result: Int, data: Intent?) { data?.data?.let { if (code == 2) addLut(it) else load(it) } }

    private fun lutFiles() = java.io.File(filesDir, "luts").apply { mkdirs() }.listFiles()!!.sortedBy { it.lastModified() }
    private fun lut(name: String, from: java.io.InputStream) = from.bufferedReader().useLines { Lut.read(it) }.let { t -> Grade(name, "Your LUT", { .3f }, t::paint) }
    /** Keeps a copy of a .cube file and uses it on the open photo. */
    private fun addLut(uri: Uri) {
        wait(true)
        darkroom.execute {
            val name = (contentResolver.query(uri, arrayOf(MC.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "My LUT").substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N} _.-]"), " ").trim().take(24).ifEmpty { "My LUT" }
            val file = java.io.File(filesDir, "luts/$name.cube")
            val new = runCatching {
                require(GRADES.none { it.name == name } && !file.exists()) { "You already have a LUT called $name" }
                lut(name, contentResolver.openInputStream(uri)!!).also { contentResolver.openInputStream(uri)!!.use { i -> file.outputStream().use { o -> i.copyTo(o) } } }
            }
            ui.post { wait(false); new.onSuccess { luts += it; shot?.let { f -> shotGrade = it; shotStrength = .8f; develop(f, shotFilm, shotEv, save = false) } }
                .onFailure { file.takeIf { f -> luts.none { l -> l.name == f.nameWithoutExtension } }?.delete(); say(if (it is IllegalArgumentException) it.message!! else "Couldn't open that LUT") } }
        }
    }
    private fun dropLut(g: Grade) {
        if (g !in luts) return
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setMessage("Remove ${g.name} from Silverlab? Your photos keep their look.")
            .setNegativeButton("Keep", null).setPositiveButton("Remove") { _, _ ->
                luts -= g; java.io.File(filesDir, "luts/${g.name}.cube").delete()
                if (shotGrade === g) { shotGrade = PLAIN; shot?.let { develop(it, shotFilm, shotEv, save = false) } } else showGrades()
            }.show()
    }

    /** Turns a developed photo the right way up, shrinking it if its long edge is over [size]. */
    private fun upright(px: IntArray, w: Int, h: Int, turn: Int, size: Int = max(w, h)): Bitmap {
        val flat = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888); val k = min(1f, size.toFloat() / max(w, h))
        return if (turn == 0 && k == 1f) flat else Bitmap.createBitmap(flat, 0, 0, w, h, Matrix().apply { setScale(k, k); postRotate(turn.toFloat()) }, k < 1f)
    }

    /** Gets a photo ready to edit, unless the last one still fits. Runs in the darkroom. */
    private fun desk(f: Frame, film: Film, ev: Float): Desk {
        val own = luts.toList(); desk?.let { if (it.frame === f && it.film === film && it.ev == ev && it.known == own.hashCode()) return it }
        val light = dodge(f); val px = Engine.proof(f, film, Engine.meter(f, film) * 2f.pow(ev), light)
        val small = upright(px, f.width / Q, f.height / Q, f.rotation, 480).let { Bitmap.createBitmap(it, 0, 0, it.width and -2, it.height) }.copy(Bitmap.Config.RGB_565, false)
        val people = runCatching { FaceDetector(small.width, small.height, 1).findFaces(small, arrayOfNulls(1)) > 0 }.getOrDefault(false)
        val s = Scene(px, f, people); return Desk(f, film, ev, own.hashCode(), light, s, recommend(s, GRADES + own)).also { desk = it }
    }

    private fun develop(f: Frame, film: Film, ev: Float, save: Boolean) {
        shot = f; shotFilm = film; shotEv = ev; val grade = shotGrade; val strength = shotStrength; wait(true)
        val mine = ++job
        darkroom.execute {
            // Skip looks the user has already moved past; never skip a new photo.
            val done = if (!save && mine != job) null else runCatching {
                val gain = Engine.meter(f, film) * 2f.pow(ev)
                val d = if (grade === PLAIN) null else timed("Read the scene") { desk(f, film, ev) }
                val pick = d?.let { if (grade === BEST) it.picks[0] else Pick(grade, strength, 0f) }
                val px = timed("Developed ${f.width}x${f.height} EV ${f.ev} on ${film.name}") { Engine.develop(f, film, gain, light = d?.light) }
                if (pick != null) timed("Edited as ${pick.grade.name} ${pick.strength}") { edit(d.scene, pick.grade, pick.strength).apply(px) }
                val about = film.name + (if (ev == 0f) "" else String.format(Locale.US, ", %+.1f EV", ev)) + (pick?.let { ", ${it.grade.name} ${Math.round(it.strength * 100)}%" } ?: "")
                pick to Print(upright(px, f.width, f.height, f.rotation, film.digital?.width ?: Int.MAX_VALUE), f, about, null).also { if (save) it.uri = timed("Saved") { write(it) } }
            }
            ui.post {
                wait(false)
                done?.onSuccess { (pick, p) ->
                    if (save && p.uri == null) say("Couldn't save the photo. Is storage full?")
                    if (mine == job) {
                        val bmp = p.bitmap; print = p; reviewPhoto.photo = bmp; saveCopy.visibility = if (save) View.INVISIBLE else View.VISIBLE
                        thumb.setImageBitmap(Bitmap.createScaledBitmap(bmp, 160, 160 * bmp.height / bmp.width, true))
                        if (pick != null) { shotGrade = pick.grade; shotStrength = pick.strength }; showGrades()
                    }
                }?.onFailure { Log.e("Silverlab", "Couldn't develop", it); say("Couldn't develop that photo") }
            }
        }
    }

    private fun create(ext: String, mime: String): Uri? = contentResolver.insert(Photos.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MC.DISPLAY_NAME, "SL_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + "." + ext)
        put(MC.MIME_TYPE, mime); put(MC.RELATIVE_PATH, "Pictures/Silverlab"); put(MC.DATE_TAKEN, System.currentTimeMillis())
    })
    private fun write(p: Print): Uri? {
        val uri = create("jpg", "image/jpeg") ?: return null
        val ok = runCatching { contentResolver.openOutputStream(uri)!!.use { p.bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) } }.getOrDefault(false)
        if (!ok) contentResolver.delete(uri, null, null)
        else runCatching { contentResolver.openFileDescriptor(uri, "rw")!!.use { fd -> ExifInterface(fd.fileDescriptor).apply {
            p.frame.exif.forEach(::setAttribute); setAttribute(ExifInterface.TAG_SOFTWARE, "Silverlab"); setAttribute(ExifInterface.TAG_ORIENTATION, "1")
            setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, p.about); saveAttributes()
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

    /** Row of things to pick from: a name, a line about it that [hint] can replace, and an underline on the chosen one. */
    private inner class Strip<T>(val name: (T) -> String, val about: (T) -> String, val hold: (T) -> Unit = {}, val pick: (T) -> Unit) : HorizontalScrollView(this@MainActivity) {
        private val row = bar()
        private var items = emptyList<T>()
        private var hinted = emptyList<T>()
        init { isHorizontalScrollBarEnabled = false; setPadding(dp(8), 0, dp(8), 0); clipToPadding = false; addView(row) }
        fun fill(new: List<T>) {
            if (new == items) return
            items = new; hinted = emptyList(); row.removeAllViews()
            new.forEach { f ->
                row.addView(column(label(name(f), 15f, bold = true), label(about(f), 12f, MUTED), View(context).sized(-1, dp(2)).apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(6) })
                    .apply { setPadding(dp(8), dp(8), dp(8), 0); clickable { pick(f) }; setOnLongClickListener { hold(f); true } })
            }
        }
        fun hint(f: List<T>, text: String) { if (f != hinted) { hinted = f; items.forEachIndexed { i, x -> ((row.getChildAt(i) as ViewGroup).getChildAt(1) as TextView).apply {
            this.text = if (x in f) text else about(x); setTextColor(if (x in f) HINT else MUTED) } } } }
        fun select(f: T) = items.forEachIndexed { i, x ->
            val cell = row.getChildAt(i) as ViewGroup; cell.isSelected = x === f
            cell.getChildAt(2).setBackgroundColor(if (x === f) TEXT else Color.TRANSPARENT); (cell.getChildAt(0) as TextView).setTextColor(if (x === f) TEXT else MUTED)
            if (x === f) post { smoothScrollTo(cell.left - (width - cell.width) / 2, 0) }
        }
    }
    private fun films(pick: (Film) -> Unit) = Strip({ it.name }, { "Like ${it.like}" }, pick = pick).apply { fill(LOOKS) }

    private fun slider(name: String, steps: Int, start: Int, text: (Int) -> String, onMove: (Int) -> Unit, onDone: (Int) -> Unit): Pair<View, SeekBar> {
        val value = label(text(start), 13f, MUTED).apply { minWidth = dp(64); gravity = Gravity.END }
        val seek = SeekBar(this).apply {
            max = steps; progress = start; contentDescription = name
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { value.text = text(p); if (user) onMove(p) }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) = onDone(s.progress)
            })
        }
        return bar(label(name, 13f, MUTED), seek.sized(0, dp(40), 1f), value).apply { setPadding(dp(16), 0, dp(16), 0) } to seek
    }
    private fun exposure(onMove: (Float) -> Unit, onDone: (Float) -> Unit) = slider("Exposure", 40, 20,
        { if (it == 20) "0 EV" else String.format(Locale.US, "%+.1f EV", (it - 20) / 10f) }, { onMove((it - 20) / 10f) }, { onDone((it - 20) / 10f) })

    private fun choose(f: Film) { film = f; prefs.edit().putString("film", f.name).apply(); shootStrip.select(f); look(); darkroom.execute { Engine.prepare(f, longEdge) } }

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
        rawButton = button("") { saveRaw = !saveRaw; prefs.edit().putBoolean("raw", saveRaw).apply(); showRaw() }; showRaw()
        shootStrip = films(::choose)
        thumb = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(SURFACE); contentDescription = "Last photo"; clickable { if (print != null) openReview() } }
        busy = ProgressBar(this).apply { visibility = View.GONE }
        shutter = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(TEXT); setStroke(dp(5), LINE) }
            contentDescription = "Take photo"; setOnClickListener { shoot() }
        }
        lensButton = button("1x") { lens++; start() }.apply { setPadding(0, 0, 0, 0); maxLines = 1; contentDescription = "Switch lens"; background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setStroke(dp(1), LINE) } }

        val thumbBox = FrameLayout(this).apply { addView(thumb, dp(56), dp(56)); addView(busy, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER)) }
        val finderBox = object : FrameLayout(this) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w) * 4 / 3, MeasureSpec.EXACTLY))
        }.apply { addView(finder); addView(marker, dp(64), dp(64)); addView(hold, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(16) }) }
        val main = column(
            bar(rawButton, button("Timer off") {}.apply { setOnClickListener { cancelTimer(); timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 }; text = if (timer == 0) "Timer off" else "Timer $timer s" } }, gap(), button("Open") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 1) }, button("Film guide") { guide.visibility = View.VISIBLE }).sized(-1, dp(48)),
            finderBox.sized(-1, -2),
            exposure({ ev = it; look() }, {}).first.sized(-1, dp(40)),
            shootStrip.sized(-1, -2),
            bar(thumbBox.sized(dp(56), dp(56)), gap(), shutter.sized(dp(72), dp(72)), gap(), lensButton.sized(dp(56), dp(48))).apply { setPadding(dp(24), 0, dp(24), 0) }.sized(-1, 0, 1f),
        )
        guide = buildGuide(); review = buildReview(); compare = buildCompare()
        val root = FrameLayout(this).apply {
            setBackgroundColor(BG); addView(main); addView(review); addView(compare); addView(guide)
            setOnApplyWindowInsetsListener { v, i -> val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()); v.setPadding(b.left, b.top, b.right, b.bottom); WindowInsets.CONSUMED }
        }
        // Screen readers should only find the top screen, not the ones behind it.
        val screens = listOf(main, review, compare, guide)
        root.viewTreeObserver.addOnGlobalLayoutListener {
            val top = screens.last { it.visibility == View.VISIBLE }
            screens.forEach { it.importantForAccessibility = if (it === top) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        }
        setContentView(root); choose(film)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(0) { when { guide.isShown -> guide.visibility = View.GONE; compare.isShown -> compare.visibility = View.GONE; review.isShown -> review.visibility = View.GONE; else -> moveTaskToBack(true) } }
    }

    private fun showRaw() { rawButton.text = if (saveRaw) "RAW saved too" else "JPEG only"; rawButton.contentDescription = "File format: ${rawButton.text}" }

    private lateinit var reviewSeek: SeekBar
    private lateinit var strengthSeek: SeekBar
    private lateinit var reviewBusy: ProgressBar
    private lateinit var tabs: (Boolean) -> Unit
    private fun buildReview(): View {
        reviewPhoto = ZoomView(this).apply { contentDescription = "Developed photo. Double-tap for full size." }
        reviewBusy = ProgressBar(this).apply { visibility = View.GONE }
        reviewStrip = films { f -> shot?.let { reviewStrip.select(f); develop(it, f, shotEv, save = false) } }
        gradeStrip = Strip({ it.name }, { it.about }, ::dropLut, ::grade)
        saveCopy = button("Save copy") {
            val b = print ?: return@button; saveCopy.visibility = View.INVISIBLE
            darkroom.execute { b.uri = write(b); val u = b.uri; ui.post { say(if (u != null) "Saved to Pictures/Silverlab" else "Couldn't save the photo") } }
        }
        val (row, seek) = exposure({}, { v -> shot?.let { develop(it, shotFilm, v, save = false) } }); reviewSeek = seek
        val (strength, amount) = slider("Strength", 100, 100, { "$it%" }, {}, { v -> shotStrength = v / 100f; if (shotGrade !== PLAIN) shot?.let { develop(it, shotFilm, shotEv, save = false) } }); strengthSeek = amount
        val film = button("Film") { tabs(false) }; val edit = button("Auto edit") { tabs(true) }
        val always = button("") {}; fun say() { always.text = if (autoEdit) "New photos: edited" else "New photos: film only" }; say()
        always.setOnClickListener { autoEdit = !autoEdit; prefs.edit().putBoolean("edit", autoEdit).apply(); say() }
        tabs = { on ->
            editing = on; film.setTextColor(if (on) MUTED else TEXT); edit.setTextColor(if (on) TEXT else MUTED); film.isSelected = !on; edit.isSelected = on
            for (v in listOf(row, reviewStrip)) v.visibility = if (on) View.GONE else View.VISIBLE
            for (v in listOf(strength, gradeStrip, always)) v.visibility = if (on) View.VISIBLE else View.GONE
            // The first look at a photo's edits applies the best one.
            if (on) { val f = shot; showGrades(); if (f != null && shotGrade === PLAIN && desk?.frame !== f) grade(BEST) }
        }
        return column(
            bar(button("Close") { review.visibility = View.GONE }, reviewBusy.sized(dp(24), dp(24)), gap(), saveCopy, button("Compare") { openCompare() }, button("Share") { share() }).sized(-1, dp(48)),
            reviewPhoto.sized(-1, 0, 1f), bar(film, edit, gap(), always).sized(-1, dp(48)), row.sized(-1, dp(48)), strength.sized(-1, dp(48)), reviewStrip.sized(-1, -2), gradeStrip.sized(-1, -2), Space(this).sized(1, dp(16)),
        ).apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
    }
    private fun openReview() {
        reviewStrip.select(shotFilm); reviewSeek.progress = Math.round(shotEv * 10) + 20; reviewStrip.hint((shot as? RawFrame)?.let { suggest(it.ev) } ?: emptyList(), "Suits this light")
        tabs(shotGrade !== PLAIN); review.visibility = View.VISIBLE
    }
    private fun grade(g: Grade) {
        if (g === ADD) return startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 2)
        shotGrade = g; desk?.takeIf { it.frame === shot }?.picks?.find { it.grade === g }?.let { shotStrength = it.strength }
        gradeStrip.select(g); shot?.let { develop(it, shotFilm, shotEv, save = false) }
    }
    /** Lists the grades, best first once the photo has been read. */
    private fun showGrades() {
        val picks = desk?.takeIf { it.frame === shot }?.picks?.map { it.grade }?.filter { it in GRADES || it in luts }; val all = picks ?: (GRADES + luts)
        gradeStrip.fill(listOf(PLAIN) + all + ADD); gradeStrip.hint(picks?.take(3) ?: emptyList(), "Suits this photo"); gradeStrip.select(shotGrade)
        strengthSeek.progress = Math.round(shotStrength * 100); strengthSeek.isEnabled = shotGrade !== PLAIN
    }
    private fun share() {
        val u = print?.uri ?: return say("Save a copy first, then share it")
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    }

    /** The same photo in every look, or every edit, side by side. */
    private lateinit var proofs: LinearLayout
    private fun buildCompare(): View {
        proofs = column().apply { setPadding(dp(8), 0, dp(8), dp(16)) }
        return column(bar(button("Close") { compare.visibility = View.GONE }, gap(), label("Tap one to develop it", 14f, MUTED).apply { setPadding(0, 0, dp(16), 0) }).sized(-1, dp(48)),
            ScrollView(this).apply { addView(proofs) }.sized(-1, 0, 1f)).apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
    }
    private fun openCompare() {
        val f = shot ?: return; val ev = shotEv; val film = shotFilm
        fun <T> show(all: List<T>, name: (T) -> String, pick: (T) -> Unit, proof: (T) -> IntArray) {
            val views = all.map { ImageView(this).apply { adjustViewBounds = true; contentDescription = "Photo as ${name(it)}" } }; proofs.removeAllViews(); proofs.tag = views
            all.indices.chunked(2).forEach { pair -> proofs.addView(LinearLayout(this).apply { (pair + listOf(-1)).take(2).forEach { i -> addView(if (i < 0) Space(context).sized(0, 1, 1f) else
                column(views[i].sized(-1, -2), label(name(all[i]), 14f, bold = true).apply { setPadding(0, dp(6), 0, dp(12)) }).apply {
                    setPadding(dp(4), 0, dp(4), 0); clickable { compare.visibility = View.GONE; pick(all[i]) } }.sized(0, -2, 1f)) } }) }
            darkroom.execute {
                all.forEachIndexed { i, x -> runCatching { upright(proof(x), f.width / Q, f.height / Q, f.rotation, 720) }.onSuccess { ui.post { if (proofs.tag === views) views[i].setImageBitmap(it) } } }
                ui.post { wait(false) }
            }
        }
        compare.visibility = View.VISIBLE; wait(true)
        if (!editing) return show(LOOKS, { it.name }, { l -> reviewStrip.select(l); develop(f, l, ev, save = false) }) { Engine.proof(f, it, Engine.meter(f, it) * 2f.pow(ev)) }
        darkroom.execute {
            val d = runCatching { desk(f, film, ev) }.getOrNull(); ui.post {
                if (d == null) { wait(false); return@post }
                val base = lazy { Engine.proof(f, film, Engine.meter(f, film) * 2f.pow(ev), d.light) }
                show(d.picks, { "${it.grade.name} ${Math.round(it.strength * 100)}%" }, { grade(it.grade) }) { base.value.clone().also { px -> edit(d.scene, it.grade, it.strength).apply(px) } }
            }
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
            list.addView(label(f.name, 16f, bold = true).apply { setPadding(0, dp(16), 0, 0) })
            list.addView(label("Like ${f.like}", 13f, MUTED))
            list.addView(label("Best for: ${f.best}\nAvoid: ${f.avoid}\nExposure: ${f.tip}", 14f).apply { setLineSpacing(dp(3).toFloat(), 1f); setPadding(0, dp(6), 0, dp(16)) }); list.addView(rule())
        }
        list.addView(label("Auto edit", 20f, bold = true).apply { setPadding(0, dp(32), 0, dp(4)) })
        list.addView(label("Open a photo and tap Auto edit. It evens out bright and dark areas, then colours the photo with a lookup table (LUT) made for it. The three styles that suit it best come first. To add a LUT you've downloaded, tap Add LUT and choose a 3D .cube file made for normal photos, not log video. Hold your own LUT to remove it.", 14f, MUTED).apply { setPadding(0, 0, 0, dp(8)) })
        GRADES.forEach { list.addView(bar(label(it.name, 15f, bold = true).sized(dp(96), -2), label(it.about, 14f, MUTED).sized(0, -2, 1f)).apply { minimumHeight = dp(40) }); list.addView(rule()) }
        list.addView(label("In the viewfinder, films marked “Suits this light” fit how bright the scene is, whether it has faces, and whether it is mostly greens and blues. The app can't tell a street from a beach, so check this guide for those. In dim light it takes several photos and merges them, so hold still.", 14f, MUTED).apply { setPadding(0, dp(16), 0, 0) })
        return column(bar(button("Close") { guide.visibility = View.GONE }).sized(-1, dp(48)), ScrollView(this).apply { addView(list) }.sized(-1, 0, 1f))
            .apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
    }
}
