package app.silverlab

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.media.AudioManager
import android.media.ExifInterface
import android.media.FaceDetector
import android.media.MediaActionSound
import android.media.ToneGenerator
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns as MC
import android.provider.MediaStore.Images.Media as Photos
import android.provider.MediaStore.Video.Media as Videos
import android.util.Log
import android.util.LruCache
import android.util.Size
import android.view.*
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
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
private val PLAIN = Grade("None", "Film only", { 0f }) {}
private val BEST = Grade("Auto", "Best match", { 0f }) {}
private val ADD = Grade("Add LUT", "Your .cube file", { 0f }) {}
private val KEEP = listOf("Make", "Model", "DateTime", "DateTimeOriginal", "ExposureTime", "FNumber", "ISOSpeedRatings", "FocalLength")

class MainActivity : Activity(), TextureView.SurfaceTextureListener {
    private val ui = Handler(Looper.getMainLooper())
    private val darkroom = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("app", MODE_PRIVATE) }
    private val live by lazy { Live(this, { camera.expose(it) }, { n -> ui.post { natural = n } }, { ui.post { say("This phone's graphics chip can't run Silverlab's viewfinder") } }) }
    private lateinit var camera: Camera
    private lateinit var finder: TextureView
    private lateinit var finderBox: View
    private lateinit var thumb: ImageView
    private lateinit var busy: ProgressBar
    private lateinit var shutter: View
    private lateinit var lensBar: LinearLayout
    private lateinit var blocked: LinearLayout
    private lateinit var count: TextView
    private lateinit var message: TextView
    private lateinit var flashButton: TextView
    private lateinit var grid: View
    private lateinit var outline: ImageView
    private lateinit var poseBar: LinearLayout
    private lateinit var photoTab: TextView
    private lateinit var videoTab: TextView
    private lateinit var modes: View
    private lateinit var tools: View
    private lateinit var looks: View
    private lateinit var thumbBox: View
    private lateinit var player: View
    private lateinit var tape: VideoView
    private lateinit var frame: ImageView
    private lateinit var redo: View
    private lateinit var redoText: TextView
    private lateinit var redoButton: TextView
    private lateinit var clipStrip: Strip<Film>
    private lateinit var clipSeek: SeekBar
    private lateinit var room: TextView
    private lateinit var gallery: View
    private lateinit var cells: GridView
    private lateinit var tally: TextView
    private lateinit var viewer: View
    private lateinit var viewed: ZoomView
    private lateinit var viewedWhen: TextView
    private lateinit var viewedLook: TextView
    private lateinit var viewerBusy: View
    private lateinit var play: View
    private lateinit var rework: TextView
    private lateinit var settings: FrameLayout
    private lateinit var costs: FrameLayout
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
    private var lens = 0
    private var turn = 0
    private var pending = 0
    private var saveRaw = false
    private var video = false
    private var rolling = 0L                        // when recording started, or 0
    private var clip: Uri? = null                   // the finished clip being shown, or last made
    private var reel: Negative? = null              // its negative, if there still is one
    private var notice: String? = null              // what to warn about while recording
    private val slow = HashSet<String>()            // lenses that turned out not to stream RAW
    private var late = false                        // whether RAW video is coming in slower than asked for
    private val states = ArrayList<Pair<Negative, TextView>>()
    private var natural = false
    private var covered = false; private var resting = false
    private var timer = 0
    private var flash = 0                           // off, auto or on
    private var lamp = false                        // the video light
    private var left = 0
    @Volatile private var longEdge = 4080
    private var lately = emptyList<Film>()

    // The last shot, kept so it can be developed again on another film.
    private var shot: Frame? = null
    private var shotUri: Uri? = null                // where that photo is saved
    private var shotFilm = PORTRAIT
    private var shotEv = 0f
    private var shotGrade = PLAIN
    private var shotStrength = 1f
    private var autoEdit = false
    private var editing = false
    private var changed = false                     // whether the open photo has edits that aren't saved
    private var catchBack: (Boolean) -> Unit = {}
    private var screens = emptyList<View>()         // the camera first, then what can cover it
    /** The user's own LUT files. */
    private val luts = java.util.concurrent.CopyOnWriteArrayList<Grade>()
    /** What editing one photo needs: evened-out light, what's in it, and the grades ranked for it. */
    private class Desk(val frame: Frame, val film: Film, val ev: Float, val known: Int, val light: FloatArray, val scene: Scene, val picks: List<Pick>)
    @Volatile private var desk: Desk? = null
    private class Print(val bitmap: Bitmap, val frame: Frame, val about: String, var uri: Uri?)
    private var print: Print? = null
    @Volatile private var job = 0
    private var fresh = false                       // whether the small picture shows a photo that isn't saved yet
    private var eager = false                       // whether to open that photo as soon as it is

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        film = LOOKS.find { it.name == prefs.getString("film", null) } ?: PORTRAIT
        saveRaw = prefs.getBoolean("raw", false); autoEdit = prefs.getBoolean("edit", false); flash = prefs.getInt("flash", 0)
        darkroom.execute { lutFiles().forEach { file -> runCatching { luts += lut(file.nameWithoutExtension, file.inputStream()) }.onFailure { Log.w("Silverlab", "Can't read ${file.name}", it) } } }
        camera = Camera(this,
            onLight = { v, faces -> ui.post {
                light = v; live.light = v; people = faces; val s = suggest(v, faces, natural)
                if (s == lately) shootStrip.hint(s, "Suits this light") else lately = s         // wait for two in a row, so it doesn't flicker
            } },
            onShot = { first, rest -> ui.post { ready(); received(first, rest) } },
            onPicture = { file, l -> ui.post { ready(); received(file, l) } },
            live = live,
            onRefused = { l, lighter -> ui.post { refused(l, lighter) } },
            onSlow = { ui.post(::steady) },
            onError = { ui.post { cut(); ready(); say(it) } })
        build(); glow()
        if (state == null) open(intent)
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) { if (o != ORIENTATION_UNKNOWN) { turn = (o + 45) / 90 % 4 * 90; face() } }
        }.enable()
        if (!allowed()) requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
        // Clips that were cut short, by a crash or an empty battery, never got marked for developing.
        if (state == null && rolling == 0L) Darkroom.negatives(this).filter { it["seconds"] == null && it["todo"] == null && it["failed"] == null }.let { if (it.isNotEmpty()) say("Found a clip that was cut short. Saving what there is."); it.forEach { n -> n.set("todo" to "1") } }
        ui.post(object : Runnable { override fun run() { status(); ui.postDelayed(this, 1000) } })
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); open(intent) }
    /** Starts where a shortcut, a shared picture or the phone's camera button asks. */
    @Suppress("DEPRECATION") private fun open(i: Intent) {
        if (rolling != 0L) return
        fun camera(go: () -> Unit) = leave { unwatch(); screens.drop(1).forEach { it.visibility = View.GONE }; go() }
        when (i.action) {
            Intent.ACTION_SEND -> i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { u -> leave { load(u) } }
            "app.silverlab.SELFIE" -> camera { mode(false); lens = max(0, camera.lenses.indexOfFirst { it.front }); start() }
            "app.silverlab.VIDEO", MediaStore.INTENT_ACTION_VIDEO_CAMERA -> camera { mode(true) }
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA -> camera { mode(false) }
            "app.silverlab.PHOTOS" -> camera { openGallery() }
        }
    }

    private fun allowed() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    override fun onRequestPermissionsResult(code: Int, p: Array<String>, r: IntArray) {
        if (code == 2) { if (p.isNotEmpty()) record(); return }         // with or without them
        start()
    }
    override fun onResume() { super.onResume(); start(); Darkroom.onDone = ::developed; Darkroom.go(this); refresh() }
    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); face() }
    override fun onPause() { super.onPause(); cancelTimer(); cut(); camera.close() }
    override fun onDestroy() { super.onDestroy(); Darkroom.onDone = null; ui.removeCallbacksAndMessages(null) }
    override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) { live.show(t); start() }
    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {}
    override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { camera.close(); live.hide(t); return false }
    override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}

    private fun start() {
        block(); if (!finder.isAvailable || !allowed() || resting) return
        val all = camera.lenses; if (all.isEmpty()) return
        ready(); lens %= all.size; showLenses(); showFlash()
        longEdge = all[lens].longEdge; val l = all[lens]; val video = video; val rate = if (video) fps() else 30; val h = if (video) quality.height else 720; face()
        val unable = l.raw && !l.keeps(if (video) rate else 15); val phone = !l.raw || video && lighter() || l.label in slow || unable; late = false
        if (unable && slow.add("${l.label} $rate")) lighter(l)
        if (!l.raw && l.label !in slow && !prefs.getBoolean("plain ${l.label}", false)) { prefs.edit().putBoolean("plain ${l.label}", true).apply(); say("The ${l.label} lens doesn't share RAW, so Silverlab starts from the phone's own picture") }
        live.open(l.front, Look.ease(easy(l)), h * 4 / 3, h, if (phone) l.processed(h) else null, !l.raw && !video) { s -> camera.open(l, rate, video, s) }
    }
    /** Says why there's no picture, where the picture would be. */
    private fun block() {
        val why = if (!allowed()) "Silverlab needs the camera to show and take pictures." else if (camera.lenses.isEmpty()) "Silverlab can't find a camera on this phone. You can still open photos and give them a film." else null
        blocked.visibility = if (why == null) View.GONE else View.VISIBLE; (blocked.getChildAt(0) as TextView).text = why; blocked.getChildAt(1).visibility = if (allowed()) View.GONE else View.VISIBLE
    }
    /** [l] didn't work as it was opened. First the viewfinder gives up RAW, then photos do, and then the lens itself goes. [lighter] is whether the viewfinder already had. */
    private fun refused(l: Lens, lighter: Boolean) {
        if (!lighter) { slow += l.label; lighter(l) }
        else if (video) { say("The ${l.label} lens can't film at this size"); return mode(false) }
        else if (l.raw) { l.raw = false; slow += l.label; say("RAW isn't working on the ${l.label} lens, so Silverlab starts from the phone's own picture") }
        else { say("The ${l.label} lens isn't sending a picture"); if (camera.lenses.size == 1) return; camera.drop(l); lens = 0 }
        start()
    }
    /** Keeps the viewfinder the right way up and the right shape. Tablets and open foldables turn the screen, even for apps that ask them not to. */
    private fun face() {
        val spun = (display?.rotation ?: 0) * 90; val was = live.rotation; live.turn = (turn + spun) % 360; stand()
        camera.lenses.getOrNull(lens)?.let { live.rotation = Camera.upright(it, -spun) }; if ((live.rotation - was) % 180 != 0) finderBox.requestLayout()
    }
    /** Whether video starts from the phone's own picture, by choice or because the lens has nothing else. */
    private fun lighter() = prefs.getBoolean("lighter", false) || camera.lenses.getOrNull(lens)?.raw == false
    /** How wide [l] is if the settings say to ease its edges, or 0. */
    private fun easy(l: Lens) = if (prefs.getBoolean("ease", true)) l.mm else 0
    private fun lighter(l: Lens) = say("The ${l.label} lens can't keep up in RAW, so it uses the phone's own processing")
    private val quality get() = (Quality.entries.find { it.name == prefs.getString("quality", null) } ?: Quality.STANDARD).let { q -> Quality.entries.lastOrNull { it <= q && Live.fits(it) } ?: q }
    /** Film runs at 24 frames a second, and electronic cameras at 30, unless the settings say otherwise. */
    private fun fps() = prefs.getInt("fps", 0).let { if (it > 0) it else if (prefs.getBoolean("steady", false) && !lighter()) Pace.STEADY else if (film.digital == null) 24 else 30 }
    /** RAW video can't hold its speed. An even, slower rate looks better than gaps, so use that unless a rate was picked by hand. A clip being recorded keeps the rate it began with. */
    private fun steady() {
        if (late || !video) return
        val asked = fps(); late = true; if (rolling != 0L) return
        if (prefs.getInt("fps", 0) == 0 && asked > Pace.STEADY) { prefs.edit().putBoolean("steady", true).apply(); start(); say("This phone can't keep up RAW video at $asked frames a second, so it now runs at a steady ${Pace.STEADY}. For smoother video, choose The phone in Settings.") }
        else say("RAW video is coming in slower than $asked frames a second, so clips will be uneven. ${easier(asked)}.")
    }
    private fun easier(asked: Int) = if (asked > Pace.STEADY) "Choose ${Pace.STEADY} frames a second, or The phone, in Settings" else "Choose The phone in Settings"

    private val tick = object : Runnable { override fun run() {
        if (left == 0) return expose()
        count.text = "${left--}"; count.visibility = View.VISIBLE; if (prefs.getBoolean("beep", true)) beeper?.startTone(ToneGenerator.TONE_PROP_BEEP); ui.postDelayed(this, 1000)
    } }
    private val beeper by lazy { runCatching { ToneGenerator(AudioManager.STREAM_SYSTEM, 70) }.getOrNull() }
    private val sounds by lazy { MediaActionSound() }
    /** The camera sounds, if they're turned on or the law where the phone was sold asks for them. */
    private fun click(what: Int) { if (prefs.getBoolean("click", false) || Build.VERSION.SDK_INT >= 33 && MediaActionSound.mustPlayShutterSound()) sounds.play(what) }
    private fun counting() = ui.hasCallbacks(tick)
    private fun cancelTimer() { if (counting()) { ui.removeCallbacks(tick); count.visibility = View.GONE } }
    private fun shoot() { if (rolling != 0L) cut() else if (counting()) cancelTimer() else if (shutter.isEnabled && allowed()) { left = timer; tick.run() } }

    private fun expose() {
        hold.visibility = View.GONE; count.visibility = View.GONE
        if (video) return record()
        val lit = lensFlash() && (flash == 2 || flash == 1 && light < 5); val frames = camera.lenses.getOrNull(lens)?.takeIf { it.raw && !lit }?.let { room(Merge.frames(light), it.size.width * it.size.height, Runtime.getRuntime().maxMemory()) } ?: 1
        if (pending >= if (frames > 1) 1 else 3) return say("Still developing. Try again in a moment.")   // bursts need a lot of memory
        if (frames > 1 || lit) { hold.text = "Hold still"; hold.visibility = View.VISIBLE }
        shutter.isEnabled = false; shutter.performHapticFeedback(HapticFeedbackConstants.CONFIRM); click(MediaActionSound.SHUTTER_CLICK)
        finder.animate().alpha(.3f).setDuration(60).withEndAction { finder.animate().alpha(1f).duration = 120 }
        camera.shoot(turn, frames, lit, if (saveRaw) ({ create("dng", "image/x-adobe-dng")?.let { contentResolver.openOutputStream(it) } }) else null)
    }
    private fun ready() { shutter.isEnabled = true; if (rolling == 0L) hold.visibility = View.GONE; rest() }
    /** Turns the camera off while another screen covers the viewfinder, once any photo is in, to save battery and heat. */
    private fun rest() { val off = covered && shutter.isEnabled; if (off != resting) { resting = off; if (off) camera.close() else start() } }

    /** Bytes a second that video takes: measured on this phone once there's a clip to go by. */
    private fun rate(q: Quality) = prefs.getLong("bytes_${q.name}_${lighter()}", 0).let { if (it > 0) it + q.finished / 8 + 200_000 else q.rate }
    private fun strain() = Darkroom.heat(this).let { (now, soon) -> Strain(StatFs(Darkroom.folder(this).path).availableBytes, getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), Darkroom.charging(this), now, soon) }

    /** Starts a clip. The first time, this asks for the microphone and to show progress in notifications, and carries on if refused. */
    private fun record() {
        fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        if (!Live.fits(quality)) return say("This phone can't record video in Silverlab")
        val sound = prefs.getBoolean("sound", true) && packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE); val mic = has(Manifest.permission.RECORD_AUDIO)
        val ask = listOfNotNull(Manifest.permission.RECORD_AUDIO.takeIf { sound }, if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null).filter { !has(it) && !prefs.getBoolean("asked $it", false) }
        if (ask.isNotEmpty()) { prefs.edit().apply { ask.forEach { putBoolean("asked $it", true) } }.apply(); return requestPermissions(ask.toTypedArray(), 2) }
        strain().stop()?.let { return say("Can't record: $it") }
        if (sound && !mic) say("No sound: the microphone isn't allowed. Change it in Settings, Apps, Silverlab.")
        val l = camera.lenses[lens]; val q = quality; val n = Negative.at(Darkroom.folder(this), "SL_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()))
        n.set("film" to film.name, "ev" to ev, "rotation" to Camera.upright(l, turn), "quality" to q.name, "ease" to easy(l), "taken" to System.currentTimeMillis())
        rolling = SystemClock.elapsedRealtime(); Darkroom.rolling = true; notice = null; camera.roll(true, white = film.digital == null)
        live.start(n, fps(), q.bits, sound && mic, l.realtime) { good ->
            if (good) { n.set("todo" to "1", "order" to n.name); val s = n["seconds"]!!.toFloat(); if (s > 5) prefs.edit().putLong("bytes_${q.name}_${lighter()}", (n["bytes"]!!.toLong() / s).toLong()).apply() }
            ui.post {
                rolling = 0; late = false; Darkroom.rolling = false; camera.roll(false, white = false); click(MediaActionSound.STOP_VIDEO_RECORDING); dress(); hold.visibility = View.GONE; if (!good) return@post say("Nothing was recorded")
                reel = n; clip = null; refresh(); Darkroom.go(this); status()
                if (prefs.getBoolean("patient", false) && !Darkroom.charging(this)) say("This clip will be developed when the phone is charging")
            }
        }
        shutter.performHapticFeedback(HapticFeedbackConstants.CONFIRM); click(MediaActionSound.START_VIDEO_RECORDING); dress(); clock.run()
    }
    private val clock = object : Runnable { override fun run() {
        if (rolling == 0L) return
        val t = (SystemClock.elapsedRealtime() - rolling) / 1000
        if (t % 2 == 0L) strain().let { s -> notice = s.warning(perSecond()) ?: if (t > 3 && live.lost > .05f) (if (late) "The camera can't send RAW this fast. ${easier(fps())}" else "Losing frames. Try a smaller size in Settings") else null; s.stop()?.let { cut(); say("Stopped and saved your clip: $it") } }
        hold.text = length(t.toInt()) + (notice?.let { "\n$it" } ?: ""); hold.visibility = View.VISIBLE
        ui.removeCallbacks(this); ui.postDelayed(this, 1000)
    } }
    private fun perSecond() = if (rolling != 0L && live.rate > 0) live.rate + quality.finished / 8 + 200_000 else rate(quality)
    /** Once a second: the time left beside the record button, and how developing is going. */
    private fun status() {
        val n = Darkroom.busy; val work = if (n == null) null else Darkroom.pause ?: "Developing ${(Darkroom.progress * 100).toInt()}%"
        val left = Strain.seconds(StatFs(Darkroom.folder(this).path).availableBytes, perSecond()) / 60
        room.text = listOfNotNull(if (video) (if (left < 1) "Under a minute left" else "$left min left") else null, work.takeIf { rolling == 0L }).joinToString("\n")
        if (settings.isShown) states.forEach { (x, v) -> v.text = state(x) }
        if (player.isShown) reel?.let { redoText.text = state(it) }
        if (viewer.isShown) at?.let { i -> i.reel?.let { viewedLook.text = state(it) } }
    }
    /** A clip has been developed, or couldn't be. */
    private fun developed(n: Negative) {
        if (n["failed"] != null) say("Couldn't develop a clip: ${n["failed"]}")
        if (n === reel) { clip = n["clip"]?.let(Uri::parse); if (!n.file.exists()) reel = null; if (player.isShown && clip != null) watch() }
        status(); refresh(); if (settings.isShown) openSettings()
    }
    /** Ends a clip, if there is one. */
    private fun cut() { if (rolling != 0L) live.stop() }

    private fun mode(v: Boolean) { if (v == video) return; video = v; lamp = false; camera.light(false); cancelTimer(); dress(); status(); start(); if (v && !prefs.getBoolean("told", false)) openCosts() }
    /** Matches the controls to photo mode, video mode or recording, when only stop, zoom and exposure stay. */
    private fun dress() {
        val on = rolling != 0L; awake()
        listOf(tools, looks, thumbBox, modes, poseBar).forEach { it.visibility = if (on) View.INVISIBLE else View.VISIBLE }
        shutter.background = GradientDrawable().apply { if (on) cornerRadius = dp(12).toFloat() else shape = GradientDrawable.OVAL; setColor(if (video) RED else TEXT); setStroke(dp(5), LINE) }
        shutter.contentDescription = if (on) "Stop recording" else if (video) "Start recording" else "Take photo"
        mark(photoTab, !video); mark(videoTab, video); showFlash(); showLenses()
    }
    /** Keeps the screen on for two minutes after the last touch, so it doesn't go dark while you arrange a pose. */
    private fun awake() { finder.keepScreenOn = true; ui.removeCallbacks(doze); ui.postDelayed(doze, 120_000) }
    private val doze = Runnable { finder.keepScreenOn = rolling != 0L }
    override fun onUserInteraction() { super.onUserInteraction(); awake() }
    private fun glow() { window.attributes = window.attributes.apply { screenBrightness = if (prefs.getBoolean("bright", false)) 1f else -1f } }
    /** A button for each lens, widest first. While recording, only those that need no other camera. */
    private fun showLenses() {
        val now = camera.lenses.getOrNull(lens) ?: return; val some = camera.lenses.filter { rolling == 0L || it.id == now.id }.sortedBy { if (it.front) 10_000 else it.mm }
        if (lensBar.tag != some) { lensBar.tag = some; lensBar.removeAllViews(); some.forEach { l -> lensBar.addView(tab(l.label) { if (camera.lenses.getOrNull(lens) !== l) { lens = camera.lenses.indexOf(l); start() } }.apply { contentDescription = "${l.label} lens" }) } }
        some.forEachIndexed { i, l -> (lensBar.getChildAt(i) as TextView).let { mark(it, l === now); it.setTextColor(TEXT) } }; lensBar.visibility = if (some.size > 1) View.VISIBLE else View.GONE
    }
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (code != KeyEvent.KEYCODE_VOLUME_DOWN && code != KeyEvent.KEYCODE_VOLUME_UP || covered) return super.onKeyDown(code, e)
        if (e.repeatCount == 0) shoot(); return true
    }

    private fun wait(on: Boolean) { pending += if (on) 1 else -1; busy.visibility = if (pending > 0) View.VISIBLE else View.GONE; reviewBusy.visibility = busy.visibility; viewerBusy.visibility = busy.visibility }
    private fun <T> timed(what: String, work: () -> T): T { val t = SystemClock.elapsedRealtime(); return work().also { Log.d("Silverlab", "$what in ${SystemClock.elapsedRealtime() - t} ms") } }

    /** Merges a night burst, then develops it. */
    private fun received(first: RawFrame, rest: MutableList<ShortArray>) {
        shotGrade = if (autoEdit) BEST else PLAIN; if (rest.isEmpty()) return develop(first, film, ev, save = true)
        val film = film; val ev = ev; val n = rest.size + 1; wait(true)
        darkroom.execute {
            peek(first, film, ev)
            val f = runCatching { timed("Merged $n frames") {
                val m = Merge(first); m.addAll(rest); Log.d("Silverlab", "Used ${m.depth} frames per pixel"); m.result().also { it.exif = first.exif }
            } }.getOrDefault(first)
            ui.post { wait(false); shotGrade = if (autoEdit) BEST else PLAIN; develop(f, film, ev, save = true) }
        }
    }

    /** Develops a photo that the phone made itself. */
    private fun received(file: ByteArray, l: Lens) {
        val film = film; val ev = ev; wait(true)
        darkroom.execute {
            val f = runCatching { picture(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(file)), cut = true) { file.inputStream() } }.onFailure { Log.w("Silverlab", "Can't read the photo", it) }.getOrNull()
            ui.post { wait(false); if (f == null) return@post say("Couldn't read that photo")
                f.exif += ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM to "${l.mm}"; shotGrade = if (autoEdit) BEST else PLAIN; develop(f, film, ev, save = true) }
        }
    }

    /** Opens a RAW file or ordinary picture to develop. */
    private fun load(uri: Uri) {
        if (uri.scheme != "content") return
        wait(true)
        darkroom.execute {
            val f = runCatching { contentResolver.openFileDescriptor(uri, "r")!!.use { fd -> java.io.FileInputStream(fd.fileDescriptor).channel.use { Dng.read(it.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, it.size())) } } }.getOrNull()
                ?: runCatching { picture(ImageDecoder.createSource(contentResolver, uri)) { contentResolver.openInputStream(uri)!! } }.getOrNull()
            val raw = f?.raw == true || contentResolver.getType(uri) != "image/x-adobe-dng"
            ui.post {
                wait(false)
                if (f == null) return@post say("Silverlab can't read that file")
                if (!raw) say("This kind of RAW can't be read, so its preview picture is used")
                // RAW files don't say how wide the lens was, but this phone's own can be matched to theirs.
                if (f is RawFrame && f.exif["Model"] == Build.MODEL) camera.lenses.find { it.longEdge == max(f.width, f.height) && abs(it.focal * 1000 - (f.exif["FocalLength"]?.substringBefore('/')?.toFloat() ?: 0f)) < 5 }?.let { f.exif += "FocalLengthIn35mmFilm" to "${it.mm}" }
                // A photo from this app already has its film, and perhaps its edit.
                val about = (f as? PictureFrame)?.about
                shotUri = uri; shotGrade = if (autoEdit && about?.endsWith("%") != true) BEST else PLAIN; develop(f, if (about != null) ORIGINAL else film, 0f, save = false); changed = false; openReview()
            }
        }
    }
    private fun shrink(d: ImageDecoder, info: ImageDecoder.ImageInfo) { val long = max(info.size.width, info.size.height); if (long > 4080) d.setTargetSize(info.size.width * 4080 / long, info.size.height * 4080 / long) }
    /** Reads an ordinary picture. [cut] makes it 4:3, for a camera that only takes other shapes. */
    private fun picture(from: ImageDecoder.Source, cut: Boolean = false, file: () -> java.io.InputStream): Frame {
        val b = ImageDecoder.decodeBitmap(from) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB)); shrink(d, info)
        }
        require(b.width >= 64 && b.height >= 64)
        val (x, y, w, h) = if (!cut) intArrayOf(0, 0, b.width, b.height) else if (b.width > b.height) area(b.width, b.height, null) else area(b.height, b.width, null).let { (y, x, h, w) -> intArrayOf(x, y, w, h) }
        val px = IntArray(w * h); b.getPixels(px, 0, w, x, y, w, h)
        return PictureFrame(px, w, h).also { f -> f.exif = runCatching {
            file().use { s -> val e = ExifInterface(s); if (e.getAttribute(ExifInterface.TAG_SOFTWARE) == "Silverlab") f.about = e.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION); KEEP.mapNotNull { k -> e.getAttribute(k)?.let { k to it } }.toMap() } }.getOrDefault(emptyMap()) }
    }
    @Deprecated("Fine for a plain Activity") override fun onActivityResult(code: Int, result: Int, data: Intent?) { if (code == 3) return binned(result == RESULT_OK); data?.data?.let { if (code == 2) addLut(it) else load(it) } }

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
    private fun upright(px: IntArray, w: Int, h: Int, turn: Int, size: Int = max(w, h), ease: FloatArray? = null): Bitmap {
        var flat = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888); val k = min(1f, size.toFloat() / max(w, h))
        // ponytail: this bends the finished photo, so a camcorder's scan lines curve with it. Bend the scene before the look if that shows.
        if (ease != null) flat = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { to ->
            val spots = FloatArray(65 * 49 * 2); for (j in 0..48) for (i in 0..64) { val (x, y) = Look.bend(ease, i / 64f, j / 48f, w.toFloat(), h.toFloat()); spots[(j * 65 + i) * 2] = x * w; spots[(j * 65 + i) * 2 + 1] = y * h }
            Canvas(to).drawBitmapMesh(flat, 64, 48, spots, 0, null, 0, Paint(Paint.FILTER_BITMAP_FLAG)); flat.recycle()
        }
        return if (turn == 0 && k == 1f) flat else Bitmap.createBitmap(flat, 0, 0, w, h, Matrix().apply { setScale(k, k); postRotate(turn.toFloat()) }, k < 1f)
    }

    /** How to ease the edges of [f], if a very wide lens took it and it hasn't been done. */
    private fun easing(f: Frame) = if (prefs.getBoolean("ease", true)) Look.ease(f.exif[ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM]?.toInt() ?: 0, back = false) else null

    /** Gets a photo ready to edit, unless the last one still fits. Runs in the darkroom. */
    private fun desk(f: Frame, film: Film, ev: Float): Desk {
        val own = luts.toList(); desk?.let { if (it.frame === f && it.film === film && it.ev == ev && it.known == own.hashCode()) return it }
        val light = dodge(f); val px = Engine.proof(f, film, Engine.meter(f, film) * 2f.pow(ev), light)
        // Two sizes, because each finds faces the other misses. ponytail: Android's own finder only knows faces turned to the camera; ML Kit also finds profiles, but adds a library.
        val people = intArrayOf(720, 1020).any { size -> runCatching {
            val small = upright(px, f.width / Q, f.height / Q, f.rotation, size).let { Bitmap.createBitmap(it, 0, 0, it.width and -2, it.height) }.copy(Bitmap.Config.RGB_565, false)
            FaceDetector(small.width, small.height, 1).findFaces(small, arrayOfNulls(1)) > 0 }.getOrDefault(false) }
        val s = Scene(px, f, people); return Desk(f, film, ev, own.hashCode(), light, s, recommend(s, GRADES + own)).also { desk = it }
    }

    /** Shows a small version of a new photo at once, because developing and saving it take about a second. Runs in the darkroom. */
    private fun peek(f: Frame, film: Film, ev: Float) = runCatching { upright(Engine.proof(f, film, Engine.meter(f, film) * 2f.pow(ev)), f.width / Q, f.height / Q, f.rotation, 512, easing(f)) }
        .onSuccess { ui.post { fresh = true; thumb.setImageBitmap(it) } }.onFailure { Log.w("Silverlab", "No quick look", it) }

    private fun develop(f: Frame, film: Film, ev: Float, save: Boolean) {
        shot = f; shotFilm = film; shotEv = ev; changed = !save; val grade = shotGrade; val strength = shotStrength; wait(true)
        val mine = ++job
        darkroom.execute {
            if (save) timed("Quick look") { peek(f, film, ev) }
            // Skip looks the user has already moved past; never skip a new photo.
            val done = if (!save && mine != job) null else runCatching {
                val gain = Engine.meter(f, film) * 2f.pow(ev)
                val d = if (grade === PLAIN) null else timed("Read the scene") { desk(f, film, ev) }
                val pick = d?.let { if (grade === BEST) it.picks[0] else Pick(grade, strength, 0f) }
                val (px, s) = timed("Developed ${f.width}x${f.height} EV ${f.ev} on ${film.name}") { val s = Engine.fit(f, film); Engine.develop(s, film, gain, light = d?.let { if (s === f) it.light else dodge(s) }) to s }
                if (pick != null) timed("Edited as ${pick.grade.name} ${pick.strength}") { edit(d.scene, pick.grade, pick.strength).apply(px) }
                val about = ((f as? PictureFrame)?.about?.takeIf { film === ORIGINAL } ?: film.name) + (if (ev == 0f) "" else String.format(Locale.US, ", %+.1f EV", ev)) + (pick?.let { ", ${it.grade.name} ${Math.round(it.strength * 100)}%" } ?: "")
                pick to Print(upright(px, s.width, s.height, s.rotation, film.width, easing(f)), f, about, null).also { if (save) it.uri = timed("Saved") { write(it) } }
            }
            ui.post {
                wait(false)
                done?.onSuccess { (pick, p) ->
                    if (save) { p.uri?.also { small.put("$it", Bitmap.createScaledBitmap(p.bitmap, 512, 512 * p.bitmap.height / p.bitmap.width, true)) } ?: run { eager = false; say("Couldn't save the photo. Is storage full?") }; shotUri = p.uri; refresh() }
                    if (mine == job) {
                        val bmp = p.bitmap; print = p; reviewPhoto.photo = bmp; if (save) changed = false
                        if (pick != null) { shotGrade = pick.grade; shotStrength = pick.strength }; showGrades(); showSave()
                    }
                }?.onFailure { Log.e("Silverlab", "Couldn't develop", it); say("Couldn't develop that photo"); eager = false; if (save) refresh() }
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
    /** Shows a message over whatever is open, for as long as it takes to read. Android's own pop-ups cut anything over two lines. */
    private fun say(s: String) {
        message.visibility = View.VISIBLE; message.text = s; ui.removeCallbacks(hush)
        ui.postDelayed(hush, getSystemService(AccessibilityManager::class.java).getRecommendedTimeoutMillis(2000 + 60 * s.length, AccessibilityManager.FLAG_CONTENT_TEXT).toLong())
    }
    private val hush = Runnable { message.visibility = View.GONE }

    // ---- Interface ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun label(s: String, size: Float = 14f, colour: Int = TEXT, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(colour); if (bold) typeface = Typeface.create(Typeface.DEFAULT, 600, false); isAccessibilityHeading = size == 20f
    }
    private fun button(s: String, tap: () -> Unit) = label(s).apply {
        gravity = Gravity.CENTER; minWidth = dp(48); minHeight = dp(48); setPadding(dp(12), 0, dp(12), 0); clickable(tap)
    }
    private fun View.clickable(tap: () -> Unit) {
        val v = TypedArrayHelper.ripple(context); foreground = v; isFocusable = true; setOnClickListener { tap() }
        accessibilityDelegate = object : View.AccessibilityDelegate() { override fun onInitializeAccessibilityNodeInfo(v: View, n: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(v, n); n.className = Button::class.java.name } }
    }
    /** One of a few choices side by side. [mark] underlines the one in use. */
    private fun tab(s: String, tap: () -> Unit) = button(s, tap).apply { setPadding(dp(8), 0, dp(8), 0); maxLines = 1 }
    private fun mark(v: TextView, on: Boolean) {
        v.isSelected = on; v.setTextColor(if (on) TEXT else MUTED)
        v.background = if (on) LayerDrawable(arrayOf(ColorDrawable(TEXT))).apply { setLayerGravity(0, Gravity.BOTTOM); setLayerHeight(0, dp(2)); setLayerInset(0, dp(8), 0, dp(8), dp(8)) } else null
    }
    private object TypedArrayHelper {
        fun ripple(c: android.content.Context) = c.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run { getDrawable(0).also { recycle() } }
    }
    private fun column(vararg v: View) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; v.forEach(::addView) }
    private fun bar(vararg v: View) = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; v.forEach(::addView) }
    private fun gap() = Space(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
    private fun <V : View> V.sized(w: Int, h: Int, weight: Float = 0f): V { layoutParams = LinearLayout.LayoutParams(w, h, weight); return this }

    /** Row of things to pick from: a name, a line about it that [hint] can replace, and an underline on the chosen one. */
    private inner class Strip<T>(val name: (T) -> String, val about: (T) -> String, val hold: ((T) -> Unit)? = null, val pick: (T) -> Unit) : HorizontalScrollView(this@MainActivity) {
        private val row = bar()
        private var items = emptyList<T>()
        private var hinted = emptyList<T>()
        init { isHorizontalScrollBarEnabled = false; setPadding(dp(8), 0, dp(8), 0); clipToPadding = false; addView(row) }
        fun fill(new: List<T>) {
            if (new == items) return
            items = new; hinted = emptyList(); row.removeAllViews()
            new.forEach { f ->
                row.addView(column(label(name(f), 15f, bold = true), label(about(f), 12f, MUTED), View(context).sized(-1, dp(2)).apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(6) })
                    .apply { setPadding(dp(8), dp(8), dp(8), 0); clickable { pick(f) }; hold?.let { h -> setOnLongClickListener { h(f); true } } })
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
    private fun films(pick: (Film) -> Unit) = Strip({ it.name }, { if (it === ORIGINAL) "No film added" else "Like ${it.like}" }, ::openGuide, pick).apply { fill(LOOKS) }

    private fun slider(name: String, steps: Int, start: Int, text: (Int) -> String, onMove: (Int) -> Unit, onDone: (Int) -> Unit): Pair<View, SeekBar> {
        val value = label(text(start), 13f, MUTED).apply { minWidth = dp(64); gravity = Gravity.END or Gravity.CENTER_VERTICAL; contentDescription = "Reset ${name.lowercase()}" }
        val seek = SeekBar(this).apply {
            max = steps; progress = start; contentDescription = name; stateDescription = text(start)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {
                    value.text = text(p); value.setTextColor(if (p == start) MUTED else TEXT); stateDescription = text(p); if (user) { if (p == start) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onMove(p) }
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) = onDone(s.progress)
            })
        }
        value.clickable { if (seek.progress != start) { seek.progress = start; onMove(start); onDone(start) } }
        return bar(label(name, 13f, MUTED), seek.sized(0, -1, 1f), value.sized(-2, -1)).apply { setPadding(dp(16), 0, dp(16), 0) } to seek
    }
    private fun exposure(onMove: (Float) -> Unit, onDone: (Float) -> Unit) = slider("Exposure", 40, 20,
        { if (it == 20) "0 EV" else String.format(Locale.US, "%+.1f EV", (it - 20) / 10f) }, { onMove((it - 20) / 10f) }, { onDone((it - 20) / 10f) })

    private fun choose(f: Film) {
        val old = fps(); film = f; prefs.edit().putString("film", f.name).apply(); shootStrip.select(f)
        java.util.concurrent.ForkJoinPool.commonPool().execute { val r = Look.recipe(f); ui.post { if (f === film) live.recipe = r } }
        if (video) { if (fps() != old) start() } else darkroom.execute { Engine.prepare(f, longEdge) }
    }

    private fun build() {
        finder = TextureView(this).apply {
            surfaceTextureListener = this@MainActivity; contentDescription = "Viewfinder. Tap to focus."; val from = PointF()
            fun focus(v: View, tx: Float, ty: Float) {
                camera.lenses.getOrNull(lens)?.let { l -> val (x, y) = (tx / v.width to ty / v.height).let { (x, y) -> Look.ease(easy(l))?.let { Look.bend(it, x, y, v.width.toFloat(), v.height.toFloat()) } ?: (x to y) }; val at = Look.move(Look.place(live.rotation, l.front), x, y); live.spot = at; camera.focusAt(at.first, at.second) { live.spot = null } }
                marker.x = tx - marker.width / 2; marker.y = ty - marker.height / 2
                marker.animate().cancel(); marker.alpha = 1f; marker.animate().alpha(0f).setStartDelay(900).duration = 200
            }
            setOnTouchListener { v, e ->
                if (e.action == MotionEvent.ACTION_DOWN) from.set(e.x, e.y)
                else if (e.action == MotionEvent.ACTION_UP) { val across = e.x - from.x; if (hypot(across, e.y - from.y) < dp(16)) { focus(v, e.x, e.y); v.performClick() } else if (pose != null && abs(across) > dp(56)) nextPose(if (across < 0) 1 else -1) }
                true
            }
        }
        // Yellow and white both vanish on a bright scene, so these have a dark edge.
        fun edge(wide: Int, colour: Int) = GradientDrawable().apply { cornerRadius = dp(4).toFloat(); setStroke(dp(wide), colour) }
        marker = View(this).apply { alpha = 0f; background = LayerDrawable(arrayOf(edge(4, 0x99000000.toInt()), edge(2, HINT))).apply { setLayerInset(1, dp(1), dp(1), dp(1), dp(1)) } }
        count = label("", 96f, bold = true).apply { visibility = View.GONE; setShadowLayer(dp(8).toFloat(), 0f, 0f, Color.BLACK); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE }
        blocked = column(label("", 15f).apply { gravity = Gravity.CENTER }, button("Allow camera") {
            // Android only asks twice. After that, the answer has to be changed in its settings.
            if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) requestPermissions(arrayOf(Manifest.permission.CAMERA), 1) else startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }.apply { background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(TEXT) }; setTextColor(BG) }.sized(-2, dp(48)).apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(16) })
            .apply { gravity = Gravity.CENTER; setPadding(dp(32), 0, dp(32), 0); setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
        hold = label("", 15f, bold = true).apply { visibility = View.GONE; setPadding(dp(12), dp(6), dp(12), dp(6)); background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(BG) }; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        flashButton = button("") { if (video) { lamp = !lamp; camera.light(lamp) } else { flash = (flash + 1) % 3; prefs.edit().putInt("flash", flash).apply() }; showFlash() }
        grid = object : View(this) {
            val dark = Paint().apply { color = 0x59000000; strokeWidth = dp(3).toFloat() }; val ink = Paint().apply { color = 0xB3FFFFFF.toInt(); strokeWidth = dp(1).toFloat() }
            override fun onDraw(c: Canvas) { for (p in listOf(dark, ink)) for (i in 1..2) { val x = width * i / 3f; val y = height * i / 3f; c.drawLine(x, 0f, x, height.toFloat(), p); c.drawLine(0f, y, width.toFloat(), y, p) } }
        }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; visibility = if (prefs.getBoolean("grid", false)) View.VISIBLE else View.GONE }
        shootStrip = films(::choose); buildPoses()
        thumb = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(SURFACE); contentDescription = "Last photo or video"; clickable { if (fresh) eager = true else items.firstOrNull()?.let(::view) ?: openGallery() } }
        room = label("", 12f, MUTED).apply { setPadding(dp(8), 0, dp(4), 0) }
        busy = ProgressBar(this).apply { visibility = View.GONE }
        shutter = View(this).apply {
            setOnClickListener { shoot() }; var stops = false
            // Photos are taken as the finger lands, to catch the moment. Stopping a video waits for it to lift.
            setOnTouchListener { v, e ->
                if (e.action == MotionEvent.ACTION_DOWN) { stops = rolling != 0L; v.alpha = .5f; v.animate().alpha(1f).duration = 200; if (!stops) v.performClick() }
                else if (e.action == MotionEvent.ACTION_UP && stops) v.performClick()
                true
            }
        }
        lensBar = bar().apply { setBackgroundColor(0x99000000.toInt()) }
        photoTab = tab("Photo") { mode(false) }; videoTab = tab("Video") { mode(true) }; modes = bar(photoTab, videoTab)

        thumbBox = FrameLayout(this).apply { addView(thumb, dp(56), dp(56)); addView(busy, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER)) }
        finderBox = object : FrameLayout(this) {
            /** As wide as the screen, unless that leaves no room for the buttons under it. */
            override fun onMeasure(w: Int, h: Int) {
                val wide = live.rotation % 180 == 0; looks.measure(w, 0); val top = max(dp(96), MeasureSpec.getSize(h) - looks.measuredHeight - dp(48 + 48 + 76)); var x = MeasureSpec.getSize(w); var y = if (wide) x * 3 / 4 else x * 4 / 3
                if (y > top) { y = top; x = if (wide) y * 4 / 3 else y * 3 / 4 }
                super.onMeasure(MeasureSpec.makeMeasureSpec(x, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(y, MeasureSpec.EXACTLY))
            }
            /** The outline starts below its tip, however many lines that takes. Poses moves up if the lenses leave no room beside them. */
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b); if (pose != null) outline.layout(0, max(dp(48), poseBar.height), width, height - dp(48))
                poseBar.translationY = if (pose == null && lensBar.visibility == View.VISIBLE && poseBar.right > lensBar.left) -lensBar.height.toFloat() else 0f
            }
        }.apply { addView(finder); addView(grid, -1, -1); addView(outline, FrameLayout.LayoutParams(-1, -1).apply { topMargin = dp(48); bottomMargin = dp(48) }); addView(marker, dp(64), dp(64))
            addView(poseBar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM)); addView(lensBar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END)); addView(hold, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(72) })
            addView(count, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)); addView(blocked, -1, -1) }
        tools = HorizontalScrollView(this).apply { isFillViewport = true; isHorizontalScrollBarEnabled = false; addView(bar(flashButton, button("Timer off") {}.apply { setOnClickListener { cancelTimer(); timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 }; text = if (timer == 0) "Timer off" else "Timer $timer s" } }, gap(), button("Photos") { openGallery() }, button("Settings") { openSettings() })) }
        looks = bar(button("All looks") { openGuide() }, View(this).apply { setBackgroundColor(LINE) }.sized(1, dp(32)), shootStrip.sized(0, -2, 1f))
        val main = column(
            finderBox.sized(-1, -2).apply { (layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL },
            tools.sized(-1, dp(48)), exposure({ ev = it; live.ev = it }, {}).first.sized(-1, dp(48)), looks.sized(-1, -2),
            bar(bar(thumbBox.sized(dp(56), dp(56)).apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8) }, room.sized(0, -2, 1f)).sized(0, -2, 1f), shutter.sized(dp(72), dp(72)), bar(gap(), modes).sized(0, dp(48), 1f)).apply { setPadding(dp(8), 0, dp(8), 0) }.sized(-1, 0, 1f),
        )
        message = label("", 15f).apply { visibility = View.GONE; setPadding(dp(16), dp(12), dp(16), dp(12)); background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(SURFACE); setStroke(dp(1), LINE) }; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; setOnClickListener { hush.run() } }
        guide = buildGuide(); review = buildReview(); compare = buildCompare(); player = buildPlayer(); settings = page(); costs = page(); gallery = buildGallery(); poser = buildPoser(); viewer = buildViewer(); dress()
        screens = listOf(main, settings, poser, gallery, viewer, player, costs, review, compare, guide)
        screens.zip(listOf("Camera", "Settings", "Poses", "Photos", "Photo", "Video", "Before you film", "Edit", "Compare", "Film guide")).forEach { (v, name) -> v.accessibilityPaneTitle = name }
        val root = FrameLayout(this).apply {
            setBackgroundColor(BG); screens.forEach(::addView); addView(message, FrameLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(56), dp(16), 0) })
            setOnApplyWindowInsetsListener { v, i -> val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()); v.setPadding(b.left, b.top, b.right, b.bottom); WindowInsets.CONSUMED }
        }
        // Screen readers should only find the top screen, not the ones behind it.
        root.viewTreeObserver.addOnGlobalLayoutListener {
            val top = screens.last { it.visibility == View.VISIBLE }
            if (covered != (top !== main)) { covered = !covered; catchBack(covered) }; rest()
            screens.forEach { it.importantForAccessibility = if (it === top) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        }
        setContentView(root); choose(film)
        // Only while something covers the camera, so that swiping back from the camera shows the home screen behind it.
        if (Build.VERSION.SDK_INT >= 33) { val go = android.window.OnBackInvokedCallback(::back); catchBack = { on -> if (on) onBackInvokedDispatcher.registerOnBackInvokedCallback(0, go) else onBackInvokedDispatcher.unregisterOnBackInvokedCallback(go) } }
    }
    @android.annotation.SuppressLint("GestureBackNavigation") @Deprecated("Only for Android 12 and older") override fun onBackPressed() = back()
    private fun back() { when { guide.isShown -> guide.visibility = View.GONE; compare.isShown -> compare.visibility = View.GONE; review.isShown -> leave(); costs.isShown -> costs.visibility = View.GONE; player.isShown -> unwatch(); viewer.isShown -> viewer.visibility = View.GONE; gallery.isShown -> if (picked.isEmpty()) gallery.visibility = View.GONE else unpick(); poser.isShown -> poser.visibility = View.GONE; settings.isShown -> closeSettings(); else -> moveTaskToBack(true) } }

    private fun lensFlash() = camera.lenses.getOrNull(lens)?.flash == true
    private fun showFlash() {
        flashButton.text = if (video) (if (lamp) "Light on" else "Light off") else "Flash " + listOf("off", "auto", "on")[flash]
        flashButton.visibility = if (allowed() && !lensFlash()) View.GONE else View.VISIBLE
    }

    private fun page() = FrameLayout(this).apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
    private fun taken(n: Negative) = n["taken"]?.toLong() ?: n.file.lastModified()
    private fun date(t: Long) = SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(t))
    private fun length(s: Int) = String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    private fun size(b: Long) = if (b >= 1_000_000_000) String.format(Locale.US, "%.1f GB", b / 1e9) else "${b / 1_000_000} MB"
    private fun state(n: Negative) = when { n === Darkroom.busy -> Darkroom.pause ?: "Developing ${(Darkroom.progress * 100).toInt()}%"; n["todo"] != null -> if (prefs.getBoolean("patient", false) && n["todo"] != "now" && !Darkroom.charging(this)) "Waiting for the charger" else "Waiting to be developed"
        n["failed"] != null -> "Not developed: ${n["failed"]}"; else -> "Developed on ${n["film"]}" }

    /** Plays a clip, and lets its look be changed while the negative is still there. */
    private fun buildPlayer(): View {
        tape = VideoView(this).apply { setMediaController(MediaController(this@MainActivity)); setOnErrorListener { _, _, _ -> if (reel == null) say("Can't play that video") else { visibility = View.GONE; tryOut() }; true }; setOnPreparedListener { frame.visibility = View.GONE } }
        frame = ImageView(this).apply { contentDescription = "A frame of the clip"; setBackgroundColor(BG) }
        clipStrip = films { f -> clipStrip.select(f); clipFilm = f; tryOut() }; val (row, seek) = exposure({}, { v -> clipEv = v; tryOut() }); clipSeek = seek
        redoText = label("", 13f, MUTED); redoButton = button("Develop") { reel?.let { n -> n.set("film" to clipFilm.name, "ev" to clipEv, "todo" to "now", "order" to System.nanoTime(), "failed" to null); Darkroom.go(this); redoButton.visibility = View.INVISIBLE; status() } }
        redo = column(bar(redoText.sized(0, -2, 1f), redoButton).apply { setPadding(dp(16), 0, dp(4), 0); minimumHeight = dp(48) }, row.sized(-1, dp(48)), clipStrip.sized(-1, -2), Space(this).sized(1, dp(16)))
        return column(bar(button("Close") { unwatch() }, gap(), button("Share") { clip?.let { share(it, "video/mp4") } ?: say("This clip isn't developed yet") }).sized(-1, dp(48)),
            FrameLayout(this).apply { addView(tape, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)); addView(frame, -1, -1) }.sized(-1, 0, 1f), redo).apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
    }
    private var clipFilm = PORTRAIT; private var clipEv = 0f
    private fun watch() {
        val n = reel; val u = clip; if (n == null && u == null) return; player.visibility = View.VISIBLE; redo.visibility = if (n == null) View.GONE else View.VISIBLE; redoButton.visibility = View.INVISIBLE; tape.stopPlayback(); frame.setImageDrawable(null); frame.visibility = View.VISIBLE
        if (n != null) { clipFilm = LOOKS.find { it.name == n["film"] } ?: PORTRAIT; clipEv = n["ev"]?.toFloat() ?: 0f; clipStrip.select(clipFilm); clipSeek.progress = Math.round(clipEv * 10) + 20; redoText.text = state(n) }
        if (u != null) { tape.visibility = View.VISIBLE; tape.setVideoURI(u); tape.start() } else { tape.visibility = View.GONE; tryOut() }
    }
    /** Shows a frame of the clip in the look being chosen. */
    private fun tryOut() { val n = reel ?: return; val f = clipFilm; val v = clipEv; val part = if (tape.duration > 0) tape.currentPosition / tape.duration.toFloat() else .3f; val mine = ++job
        if (f.name != n["film"] || abs(v - (n["ev"]?.toFloat() ?: 0f)) > .01f || n["failed"] != null) redoButton.visibility = View.VISIBLE else redoButton.visibility = View.INVISIBLE
        if (tape.isPlaying) tape.pause()
        darkroom.execute { if (mine == job) runCatching { Developer(n).still(f, v, part) }.onSuccess { b -> ui.post { if (mine == job && player.isShown) { frame.setImageBitmap(b); frame.visibility = View.VISIBLE } } }.onFailure { Log.w("Silverlab", "No still", it); ui.post { say("Can't read that negative") } } }
    }
    private fun unwatch() { job++; tape.stopPlayback(); tape.visibility = View.GONE; player.visibility = View.GONE }

    // ---- Settings ----

    private fun closeSettings() { settings.visibility = View.GONE; states.clear(); status(); start() }
    private fun openSettings() {
        val list = column().apply { setPadding(dp(16), 0, dp(16), dp(32)) }; val place = (settings.getChildAt(0) as? ViewGroup)?.getChildAt(1)?.scrollY ?: 0
        fun title(s: String) = list.addView(label(s, 20f, bold = true).apply { setPadding(0, dp(24), 0, dp(4)) })
        fun note(s: String) = list.addView(label(s, 14f, MUTED).apply { setPadding(0, 0, 0, dp(4)) })
        fun <T> choice(options: List<Triple<T, String, String>>, now: T, pick: (T) -> Unit) = list.addView(RadioGroup(this).apply { options.forEach { (v, name, about) -> addView(RadioButton(context).apply {
            id = View.generateViewId(); isChecked = v == now; textSize = 15f; setTextColor(TEXT); minHeight = dp(48); setPadding(dp(8), dp(6), 0, dp(6))
            text = if (about.isEmpty()) name else android.text.SpannableString("$name\n$about").apply { setSpan(android.text.style.ForegroundColorSpan(MUTED), name.length, length, 0); setSpan(android.text.style.RelativeSizeSpan(.87f), name.length, length, 0) }
            setOnClickListener { pick(v) } }, -1, -2) } })
        fun put(change: android.content.SharedPreferences.Editor.() -> Unit) { prefs.edit().apply(change).apply() }
        val lighter = prefs.getBoolean("lighter", false); val plain = camera.lenses.filter { !it.raw }.takeIf { it.isNotEmpty() }?.let { l -> (if (l.size == 1) "The ${l[0].label} lens doesn't" else "These lenses don't") + " share RAW, so Silverlab starts from the phone's own picture" + if (l.size == 1) "" else ": ${l.joinToString { it.label }}" }

        title("Photos"); choice(listOf(Triple(false, "JPEG only", ""), Triple(true, "JPEG and RAW", "Also keeps what the sensor saw, as a DNG file you can edit elsewhere. About 25 MB each" + if (plain == null) "" else ". Only for lenses that share RAW")), saveRaw) { saveRaw = it; put { putBoolean("raw", it) } }
        if (camera.lenses.any { Look.ease(it.mm) != null }) { title("Very wide lens"); choice(listOf(Triple(true, "Natural shapes", "People and faces near the edges aren't stretched. Straight lines there curve a little, and you see slightly less"), Triple(false, "Straight lines", "Better for buildings and rooms, but people near the edges look stretched")), prefs.getBoolean("ease", true)) { put { putBoolean("ease", it) } } }
        title("Grid lines"); choice(listOf(Triple(false, "Off", ""), Triple(true, "On", "")), grid.visibility == View.VISIBLE) { grid.visibility = if (it) View.VISIBLE else View.GONE; put { putBoolean("grid", it) } }
        title("Brighter screen"); choice(listOf(Triple(false, "Off", ""), Triple(true, "On", "Easier to see in the sun. Uses more battery and warms the phone")), prefs.getBoolean("bright", false)) { put { putBoolean("bright", it) }; glow() }
        title("Timer beep"); choice(listOf(Triple(true, "On", ""), Triple(false, "Off", "")), prefs.getBoolean("beep", true)) { put { putBoolean("beep", it) } }
        title("Shutter sound"); choice(listOf(Triple(false, "Off", "Some countries require it, so some phones play it anyway"), Triple(true, "On", "")), prefs.getBoolean("click", false)) { put { putBoolean("click", it) } }
        title("Video size"); note("Storage counts the negative and the finished clip together.")
        choice(Quality.entries.map { q -> val known = prefs.getLong("bytes_${q.name}_$lighter", 0) > 0; Triple(q, "${q.label}, ${q.height * 4 / 3} x ${q.height}", if (!Live.fits(q)) "This phone can't record video this big, so a smaller size is used" else if (known) "${size(rate(q) * 60)} a minute, going by your last clip" else "Aims for about ${size(rate(q) * 60)} a minute") }, quality) { put { putString("quality", it.name) } }
        title("Frames a second"); choice(listOf(Triple(0, "Match the look", "24 for film, 30 for digicams and camcorders" + if (prefs.getBoolean("steady", false) && !lighter) ". This phone can't keep that up in RAW, so it uses ${Pace.STEADY}" else ""), Triple(12, "12", "Easier on the phone, and choppy like an early digicam clip"), Triple(24, "24", ""), Triple(30, "30", "")), prefs.getInt("fps", 0)) { put { putInt("fps", it) } }
        title("Sound"); choice(listOf(Triple(true, "On", ""), Triple(false, "Off", "")), prefs.getBoolean("sound", true)) { put { putBoolean("sound", it) } }
        title("Where the picture comes from"); plain?.let { note("$it. Films still work, but very bright and very dark places keep less detail.") }; choice(listOf(Triple(false, "The sensor (RAW)", "Silverlab makes all the colour, exposure and noise decisions"), Triple(true, "The phone", "Less work for a phone that can't keep up. Uses the phone maker's processing: its colour, noise removal and white balance")), lighter) { put { putBoolean("lighter", it) }; openSettings() }
        title("Negatives"); note("A negative is what you filmed, before it gets a look. While you keep it, you can change the film and brightness of that clip.")
        choice(listOf(Triple(true, "Keep until I delete them", ""), Triple(false, "Delete once the clip is saved", "Saves storage, but that clip's look can't be changed any more")), prefs.getBoolean("keep", true)) { put { putBoolean("keep", it) } }
        title("Developing"); choice(listOf(Triple(false, "Straight away", ""), Triple(true, "Only while charging", "Saves battery and keeps the phone cooler. Long clips need Silverlab open while it charges")), prefs.getBoolean("patient", false)) { put { putBoolean("patient", it) }; Darkroom.go(this) }

        val all = negatives(); states.clear()
        title("Stored negatives"); note(if (all.isEmpty()) "None yet." else "${all.size} taking ${size(all.sumOf { it.file.length() })}. Tap one to change its look.")
        val loss = "Finished clips stay in your gallery, but you can't change their look any more. Clips that aren't developed yet are lost."
        for (n in all) {
            val now = label(state(n), 13f, MUTED); states += n to now; val s = n["seconds"]?.toFloat()?.toInt()
            list.addView(bar(column(label("${date(taken(n))}, ${n["film"]}", 15f), label(listOfNotNull(s?.let(::length), size(n.file.length())).joinToString(", "), 13f, MUTED), now).apply { setPadding(0, dp(8), 0, dp(8)); clickable { reel = n; clip = n["clip"]?.let(Uri::parse); watch() } }.sized(0, -2, 1f),
                button("Delete") { warn("Delete this negative?", loss) { remove(n); openSettings() } })); list.addView(View(this).apply { setBackgroundColor(LINE) }.sized(-1, 1))
        }
        if (all.size > 1) list.addView(button("Delete all ${all.size} negatives") { warn("Delete all ${all.size} negatives?", loss) { all.forEach(::remove); openSettings() } }.apply { setPadding(0, 0, 0, 0) }.sized(-2, dp(48)))
        title("What video costs"); list.addView(button("Read it again") { openCosts() }.apply { setPadding(0, 0, 0, 0) }.sized(-2, dp(48)))
        title("About Silverlab"); for ((name, file) in listOf("Privacy" to "PRIVACY.txt", "Licences" to "NOTICE.txt")) list.addView(button(name) { openText(file) }.apply { setPadding(0, 0, 0, 0) }.sized(-2, dp(48)))
        settings.removeAllViews(); settings.addView(column(bar(button("Close") { closeSettings() }).sized(-1, dp(48)), ScrollView(this).apply { addView(list); post { scrollTo(0, place) } }.sized(-1, 0, 1f))); settings.visibility = View.VISIBLE
    }

    /** Every negative that holds a clip, newest first. */
    private fun negatives() = Darkroom.negatives(this).filter { it["seconds"] != null || it["todo"] != null || it["failed"] != null }
    private fun warn(what: String, about: String, yes: () -> Unit) = AlertDialog.Builder(this).setTitle(what).setMessage(about).setPositiveButton("Delete") { _, _ -> yes() }.setNegativeButton("Keep", null).show()
    private fun remove(n: Negative) { if (n === reel) reel = null; n["part"]?.let { contentResolver.delete(Uri.parse(it), null, null) }; n.delete(); refresh() }

    // ---- Photos and videos ----

    /** A saved photo or clip, or a clip that's still only a negative. */
    private class Item(val uri: Uri?, val reel: Negative?, val type: String, val taken: Long, val seconds: Int, val turn: Int = 0) {
        val video get() = type.startsWith("video")
        val face get() = uri?.toString() ?: "${reel!!.name} ${reel["film"]} ${reel["ev"]}"
        override fun equals(other: Any?) = other is Item && hashCode() == other.hashCode()
        override fun hashCode() = (reel?.name ?: "$uri").hashCode()
    }
    private var items = emptyList<Item>()
    private var months = emptyList<Pair<Int, String>>()   // where each month starts in items
    private val picked = LinkedHashSet<Item>()
    private var binning = emptyList<Item>()
    private var at: Item? = null
    @Volatile private var visit = 0
    private val shelf = Executors.newFixedThreadPool(3)
    private val small = object : LruCache<String, Bitmap>(80_000_000) { override fun sizeOf(k: String, b: Bitmap) = b.allocationByteCount }

    /** Lists everything Silverlab has made, newest first. If a photo is open, [show] takes its place. */
    private fun refresh(show: Uri? = null) { val mine = ++visit; shelf.execute {
        val reels = negatives(); val all = ArrayList<Item>()
        runCatching { contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(MC._ID, MC.MIME_TYPE, MC.DATE_TAKEN, MC.DATE_ADDED, MC.DURATION, MC.ORIENTATION), "${MC.OWNER_PACKAGE_NAME} = ? AND ${MC.IS_PENDING} = 0", arrayOf(packageName), null)!!.use { c -> while (c.moveToNext()) {
            val type = c.getString(1) ?: continue; val u = ContentUris.withAppendedId(if (type.startsWith("video")) Videos.EXTERNAL_CONTENT_URI else Photos.EXTERNAL_CONTENT_URI, c.getLong(0))
            all += Item(u, reels.find { it["clip"] == "$u" }, type, if (c.isNull(2)) c.getLong(3) * 1000 else c.getLong(2), (c.getLong(4) / 1000).toInt(), c.getInt(5))
        } } }.onFailure { Log.w("Silverlab", "Can't list photos", it) }
        reels.filter { it["clip"] == null }.forEach { all += Item(null, it, "video/mp4", taken(it), it["seconds"]?.toFloat()?.toInt() ?: 0) }
        all.sortByDescending { it.taken }; val month = SimpleDateFormat("MMM yyyy", Locale.getDefault()); val starts = all.indices.map { it to month.format(Date(all[it].taken)) }.distinctBy { it.second }
        ui.post {
            if (mine != visit) return@post
            val was = items.indexOf(at); items = all; months = starts; picked.retainAll(all.toSet())
            showPicked()
            fresh = false; if (all.isEmpty()) thumb.setImageDrawable(null); all.firstOrNull()?.let { i -> face(i) { if (items.firstOrNull() == i && !fresh) thumb.setImageBitmap(it) }; if (eager && !covered) view(i) }; eager = false
            if (viewer.visibility == View.VISIBLE) (all.find { it.uri != null && it.uri == show } ?: all.find { it == at } ?: all.getOrNull(was.coerceIn(0, max(0, all.size - 1))))?.let { if (it != at || it.uri != at?.uri) view(it) else at = it } ?: run { viewer.visibility = View.GONE }
        }
    } }
    /** Android leaves the previews of some RAW files on their side. */
    private fun stand(b: Bitmap, i: Item) = if (i.type.endsWith("dng") && i.turn % 180 != 0 && b.width > b.height) Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(i.turn.toFloat()) }, true) else b
    /** Finds a small picture of [i], and hands it to [done] unless it can't be read. */
    private fun face(i: Item, done: (Bitmap) -> Unit) {
        small[i.face]?.let { return done(it) }
        shelf.execute {
            runCatching { if (i.uri != null) stand(contentResolver.loadThumbnail(i.uri, Size(512, 512), null), i) else i.reel!!.let { n -> Developer(n).still(LOOKS.find { it.name == n["film"] } ?: PORTRAIT, n["ev"]?.toFloat() ?: 0f, 0f) } }
                .onSuccess { b -> small.put(i.face, b); ui.post { done(b) } }.onFailure { Log.w("Silverlab", "No small picture", it) }
        }
    }

    private inner class Cell : FrameLayout(this@MainActivity) {
        private val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val note = label("", 12f, bold = true).apply { setPadding(dp(4), 0, dp(4), 0); setBackgroundColor(BG) }
        private var item: Item? = null
        init { setBackgroundColor(SURFACE); addView(picture, -1, -1); addView(note, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START)) }
        override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, w)
        fun show(i: Item) {
            if (i.face != item?.face) picture.setImageDrawable(null); item = i
            note.text = if (i.video) length(i.seconds) else "RAW"; note.visibility = if (i.video || i.type.endsWith("dng")) View.VISIBLE else View.GONE
            contentDescription = "${if (i.video) "Video" else if (i.type.endsWith("dng")) "RAW photo" else "Photo"}, ${date(i.taken)}"
            val on = i in picked; stateDescription = if (on) "Selected" else null; picture.alpha = if (on) .5f else 1f; foreground = if (on) GradientDrawable().apply { setStroke(dp(4), TEXT) } else null
            face(i) { if (item?.face == i.face) picture.setImageBitmap(it) }
        }
    }
    private fun buildGallery(): View {
        tally = label("", 14f, MUTED).apply { gravity = Gravity.CENTER }
        cells = GridView(this).apply {
            numColumns = 3; horizontalSpacing = dp(2); verticalSpacing = dp(2); isDrawSelectorOnTop = true; isFastScrollEnabled = true; clipToPadding = false; setPadding(0, 0, 0, dp(16))
            adapter = object : BaseAdapter(), SectionIndexer {
                override fun getSections() = months.map { it.second }.toTypedArray<Any>()
                override fun getPositionForSection(s: Int) = months.getOrNull(s)?.first ?: 0
                override fun getSectionForPosition(p: Int) = max(0, months.indexOfLast { it.first <= p })
                override fun getCount() = items.size
                override fun getItem(i: Int) = items[i]
                override fun getItemId(i: Int) = i.toLong()
                override fun getView(i: Int, old: View?, parent: ViewGroup) = (old as? Cell ?: Cell()).apply { show(items[i]) }
            }
            setOnItemClickListener { _, _, i, _ -> items.getOrNull(i)?.let { if (picked.isEmpty()) view(it) else pick(it) } }
            setOnItemLongClickListener { _, _, i, _ -> items.getOrNull(i)?.let(::pick); true }
        }
        plainBar = bar(button("Camera") { gallery.visibility = View.GONE }, tally.sized(0, -2, 1f), button("Open other") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 1) })
        chosen = label("", 15f, bold = true); pickedBar = bar(button("Cancel") { unpick() }, chosen.sized(0, -2, 1f), button("Share") { sharePicked() }, button("Delete") { bin(picked.toList()) }).apply { visibility = View.GONE }
        return column(plainBar.sized(-1, dp(48)), pickedBar.sized(-1, dp(48)), cells.sized(-1, 0, 1f)).apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
    }
    private lateinit var plainBar: View
    private lateinit var pickedBar: View
    private lateinit var chosen: TextView
    private fun pick(i: Item) { if (!picked.remove(i)) picked += i; showPicked() }
    private fun unpick() { picked.clear(); showPicked() }
    private fun showPicked() {
        tally.text = if (items.isEmpty()) "No photos yet" else (if (items.size == 1) "1 photo or video" else "${items.size} photos and videos") + "\nHold one to select"
        chosen.text = "${picked.size} selected"; pickedBar.visibility = if (picked.isEmpty()) View.GONE else View.VISIBLE; plainBar.visibility = if (picked.isEmpty()) View.VISIBLE else View.GONE; (cells.adapter as BaseAdapter).notifyDataSetChanged()
    }
    private fun sharePicked() {
        val ready = picked.filter { it.uri != null }; if (ready.size < picked.size) say(if (ready.isEmpty()) "These clips aren't developed yet" else "Clips that aren't developed yet are left out"); if (ready.isEmpty()) return
        val mime = if (ready.all { it.video }) "video/*" else if (ready.none { it.video }) "image/*" else "*/*"
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND_MULTIPLE).setType(mime).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(ready.map { it.uri!! })).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    }
    /** Moves [some] to the phone's bin, which asks first. Clips that aren't developed have nothing to put there, so those are deleted, after asking. */
    private fun bin(some: List<Item>) {
        val (raw, made) = some.partition { it.uri == null }
        fun rest() { if (made.isEmpty()) return unpick(); binning = made; startIntentSenderForResult(MediaStore.createTrashRequest(contentResolver, made.map { it.uri!! }, true).intentSender, 3, null, 0, 0, 0) }
        if (raw.isEmpty()) rest() else warn(if (raw.size == 1) "Delete the clip that isn't developed?" else "Delete ${raw.size} clips that aren't developed?", "There's no other copy.") { raw.forEach { remove(it.reel!!) }; rest() }
    }
    /** Shows every photo, with the one that was open in view. */
    private fun openGallery() {
        val i = items.indexOf(at); if (viewer.visibility == View.VISIBLE && i >= 0 && i !in cells.firstVisiblePosition..cells.lastVisiblePosition) cells.setSelection(i)
        gallery.visibility = View.VISIBLE; viewer.visibility = View.GONE
    }

    /** One photo or clip at a time. */
    private fun buildViewer(): View {
        viewed = ZoomView(this).apply {
            onSwipe = { step -> items.getOrNull(items.indexOf(at) + step)?.let(::view) }
            // For people who can't swipe, or can't see where.
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(v: View, n: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(v, n); n.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, "Next photo")); n.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, "Previous photo")) }
                override fun performAccessibilityAction(v: View, action: Int, args: Bundle?) = when (action) { AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> { onSwipe?.invoke(1); true }; AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> { onSwipe?.invoke(-1); true }; else -> super.performAccessibilityAction(v, action, args) }
            }
        }
        viewedWhen = label("", 15f, bold = true).apply { gravity = Gravity.CENTER }; viewedLook = label("", 13f, MUTED).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        viewerBusy = ProgressBar(this).apply { visibility = View.GONE }
        fun film() { at?.let { reel = it.reel; clip = it.uri; watch() } }
        play = button("Play") { film() }.apply { background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(BG); setStroke(dp(1), LINE) }; minWidth = dp(88) }
        rework = button("") { val i = at ?: return@button; if (i.video) film() else if (i.uri == shotUri && shot != null) openReview() else load(i.uri!!) }
        val send = button("Share") { at?.let { i -> i.uri?.let { share(it, i.type) } ?: say("This clip isn't developed yet") } }
        val bin = button("Delete") { at?.let { bin(listOf(it)) } }
        return column(bar(button("Camera") { viewer.visibility = View.GONE; gallery.visibility = View.GONE }, column(viewedWhen, viewedLook).sized(0, -2, 1f), button("All photos") { openGallery() }).sized(-1, dp(48)),
            FrameLayout(this).apply { addView(viewed, -1, -1); addView(play, FrameLayout.LayoutParams(-2, dp(48), Gravity.CENTER)); addView(viewerBusy, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER)) }.sized(-1, 0, 1f),
            bar(rework.sized(0, -1, 1f), send.sized(0, -1, 1f), bin.sized(0, -1, 1f)).sized(-1, dp(56))).apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
    }
    private fun view(i: Item) {
        at = i; viewer.visibility = View.VISIBLE; val raw = i.type.endsWith("dng"); var whole = false
        viewedWhen.text = date(i.taken); viewedLook.text = i.reel?.let(::state) ?: if (raw) "RAW" else ""
        viewed.contentDescription = "${if (i.video) "Video" else "Photo"} ${items.indexOf(i) + 1} of ${items.size}. Swipe for the next one${if (i.video) "." else ", or double-tap for full size."}"
        play.visibility = if (i.video && i.uri != null) View.VISIBLE else View.GONE; viewedLook.visibility = if (viewedLook.text.isEmpty()) View.GONE else View.VISIBLE; rework.text = if (i.video) "Change look" else "Edit"; rework.visibility = if (i.video && i.reel == null) View.GONE else View.VISIBLE
        viewed.photo = null; face(i) { if (at == i && !whole) viewed.photo = it }
        if (i.uri != null) shelf.execute {
            if (at != i) return@execute
            val big = runCatching { if (i.video) contentResolver.loadThumbnail(i.uri, Size(1440, 1440), null) else ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, i.uri)) { d, info, _ -> shrink(d, info) }.let { stand(it, i) } }.getOrNull()
            val look = if (i.video || raw) null else runCatching { contentResolver.openInputStream(i.uri)!!.use { ExifInterface(it).getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION) } }.getOrNull()
            ui.post { if (at == i) { if (big != null) { whole = true; viewed.photo = big }; if (look != null) { viewedLook.text = look; viewedLook.visibility = View.VISIBLE } } }
        }
    }
    /** The phone's own dialog has moved the open photo to the bin, or not. */
    private fun binned(done: Boolean) {
        if (!done) return; val reels = binning.mapNotNull { it.reel }; unpick(); refresh(); if (reels.isEmpty()) return; val one = reels.size == 1
        warn(if (one) "Delete its negative too?" else "Delete their ${reels.size} negatives too?", "That frees ${size(reels.sumOf { it.file.length() })}. If you keep ${if (one) "it, you can still make this clip" else "them, you can still make these clips"} again under Stored negatives in Settings.") { reels.forEach(::remove) }
    }

    /** Shown once, before the first video. */
    // ---- Poses ----

    private val poses by lazy { poses(assets.open("poses/list.tsv").bufferedReader().use { it.readText() }) }
    private var pose: Pose? = null
    private var scene = SCENES[0]
    private var people = 0                          // faces in view
    private var flipped = false
    private lateinit var poser: View
    private lateinit var poseCells: GridView
    private lateinit var sceneStrip: Strip<Pair<String, String>>
    private fun drawn(p: Pose, shrink: Int = 1) = assets.open("poses/${p.file}.webp").use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = shrink }) }

    private fun buildPoses() {
        outline = ImageView(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        poseBar = bar(column(label("", 14f, bold = true), label("", 13f)).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(48); minimumWidth = dp(48); setPadding(dp(12), dp(4), dp(12), dp(4)); clickable { openPoses() } }.sized(0, -2, 1f),
            button("Flip") { flipped = !flipped; stand() }, button("Hide") { strike(null) }).apply { setBackgroundColor(0x99000000.toInt()) }
        strike(null)
    }
    /** Shows the outline of [p] over the viewfinder, or nothing. */
    private fun strike(p: Pose?) {
        pose = p; flipped = false; outline.setImageBitmap(p?.let { drawn(it) }); stand()
        val words = poseBar.getChildAt(0) as ViewGroup; (words.getChildAt(0) as TextView).text = p?.name ?: "Poses"; (words.getChildAt(1) as TextView).text = p?.tip
        listOf(words.getChildAt(1), poseBar.getChildAt(1), poseBar.getChildAt(2)).forEach { it.visibility = if (p == null) View.GONE else View.VISIBLE }
        (poseBar.layoutParams as? FrameLayout.LayoutParams)?.let { it.width = if (p == null) -2 else -1; it.gravity = if (p == null) Gravity.BOTTOM else Gravity.TOP; poseBar.layoutParams = it }
    }
    /** Keeps the outline upright however the phone is held. */
    private fun stand() { val s = if (live.turn % 180 == 0) 1f else .85f; outline.rotation = -live.turn.toFloat(); outline.scaleY = s; outline.scaleX = if (flipped) -s else s }
    private fun nextPose(by: Int) { val now = pose ?: return; val set = poses.filter { it.scene == now.scene }; strike(set[(set.indexOf(now) + by).mod(set.size)]) }

    private fun buildPoser(): View {
        fun shown() = poses.filter { it.scene == scene.first }
        poseCells = GridView(this).apply {
            numColumns = 3; horizontalSpacing = dp(8); verticalSpacing = dp(8); isDrawSelectorOnTop = true; clipToPadding = false; setPadding(dp(16), dp(8), dp(16), dp(16))
            adapter = object : BaseAdapter() {
                override fun getCount() = shown().size
                override fun getItem(i: Int) = shown()[i]
                override fun getItemId(i: Int) = i.toLong()
                override fun getView(i: Int, old: View?, parent: ViewGroup) = (old as? LinearLayout ?: column(ImageView(context).apply { adjustViewBounds = true }, label("", 13f).apply { gravity = Gravity.CENTER; setLines(2) }).apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }).apply {
                    val p = shown()[i]; (getChildAt(0) as ImageView).setImageBitmap(small[p.file] ?: drawn(p, 2)?.also { small.put(p.file, it) }); (getChildAt(1) as TextView).text = p.name; contentDescription = "${p.name}. ${p.tip}"
                    background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(SURFACE); if (p === pose) setStroke(dp(2), TEXT) }
                }
            }
            setOnItemClickListener { _, _, i, _ -> strike(shown()[i]); poser.visibility = View.GONE }
        }
        sceneStrip = Strip({ it.first }, { it.second }) { scene = it; sceneStrip.select(it); (poseCells.adapter as BaseAdapter).notifyDataSetChanged(); poseCells.setSelection(0) }; sceneStrip.fill(SCENES)
        return column(bar(button("Camera") { poser.visibility = View.GONE }).sized(-1, dp(48)), sceneStrip.sized(-1, -2),
            label("Pick one to see its outline in the viewfinder, then swipe there for the next. The outline isn't in your photo.", 13f, MUTED).apply { setPadding(dp(16), dp(12), dp(16), dp(4)) }, poseCells.sized(-1, 0, 1f))
            .apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
    }
    /** Opens on the pose in use, or else on poses for who is in view. */
    private fun openPoses() {
        val fit = scenes(people, camera.lenses.getOrNull(lens)?.front == true); sceneStrip.hint(fit, "Suits who's in view")
        sceneStrip.pick(SCENES.find { it.first == pose?.scene } ?: fit.find { it == scene } ?: fit.firstOrNull() ?: scene); poser.visibility = View.VISIBLE
    }

    /** Shows one of the texts that come with the app. */
    private fun openText(file: String) {
        val text = label(assets.open(file).bufferedReader().use { it.readText() }, 14f).apply { setLineSpacing(dp(3).toFloat(), 1f); setPadding(dp(16), dp(8), dp(16), dp(32)) }
        costs.removeAllViews(); costs.addView(column(bar(button("Close") { costs.visibility = View.GONE }).sized(-1, dp(48)), ScrollView(this).apply { addView(text) }.sized(-1, 0, 1f))); costs.visibility = View.VISIBLE
    }
    private fun openCosts() {
        val list = column().apply { setPadding(dp(16), dp(24), dp(16), dp(24)) }; list.addView(label("Before you film", 20f, bold = true).apply { setPadding(0, 0, 0, dp(8)) })
        listOf("Silverlab records the light the sensor saw, as a negative, and develops it when you stop filming. That lets you change the look later, but it costs more than normal video.",
            "Storage: Silverlab aims for about ${size(quality.rate * 60)} a minute at the ${quality.label.lowercase()} size, and Settings shows the real figure once you've filmed a clip. The time left is shown beside the record button.",
            "Heat and battery: filming keeps the camera, graphics chip and storage all busy, so expect a warm phone and a faster drain. If the phone gets too hot, or storage or battery run out, Silverlab stops and saves what you have.",
            "Speed: RAW is a lot of data, and some phones can only send about 12 frames a second for long. Silverlab notices and switches to 12. For smoother video, choose The phone in Settings.",
            "Developing: the clip appears in Photos and in your gallery once it's done. You can leave the app while it works.",
            "Negatives stay inside Silverlab until you delete them in Settings. Removing the app deletes them. Finished clips in your gallery stay.")
            .forEach { list.addView(label(it, 15f).apply { setLineSpacing(dp(3).toFloat(), 1f); setPadding(0, dp(8), 0, dp(8)) }) }
        val ok = button("Got it") { prefs.edit().putBoolean("told", true).apply(); costs.visibility = View.GONE }.apply { background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(TEXT) }; setTextColor(BG) }
        costs.removeAllViews(); costs.addView(column(ScrollView(this).apply { addView(list) }.sized(-1, 0, 1f), column(ok.sized(-1, dp(48))).apply { setPadding(dp(16), 0, dp(16), dp(16)) })); costs.visibility = View.VISIBLE
    }

    private lateinit var reviewSeek: SeekBar
    private lateinit var strengthSeek: SeekBar
    private lateinit var reviewBusy: ProgressBar
    private lateinit var tabs: (Boolean) -> Unit
    private fun buildReview(): View {
        reviewPhoto = ZoomView(this).apply { contentDescription = "Developed photo. Double-tap for full size." }
        reviewBusy = ProgressBar(this).apply { visibility = View.GONE }
        reviewStrip = films { f -> shot?.let { reviewStrip.select(f); develop(it, f, shotEv, save = false) } }
        gradeStrip = Strip({ it.name }, { it.about }, ::dropLut, ::grade)
        saveCopy = button("Save copy") { keep { say("Saved as a new photo") } }.apply { background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(TEXT) }; setTextColor(BG); visibility = View.INVISIBLE }
        val (row, seek) = exposure({}, { v -> shot?.let { develop(it, shotFilm, v, save = false) } }); reviewSeek = seek
        val (strength, amount) = slider("Strength", 100, 100, { "$it%" }, {}, { v -> shotStrength = v / 100f; if (shotGrade !== PLAIN) shot?.let { develop(it, shotFilm, shotEv, save = false) } }); strengthSeek = amount
        val film = tab("Film") { tabs(false) }; val edit = tab("Auto edit") { tabs(true) }
        val always = button("") {}; fun say() { always.text = if (autoEdit) "New photos: edited" else "New photos: film only" }; say()
        always.setOnClickListener { autoEdit = !autoEdit; prefs.edit().putBoolean("edit", autoEdit).apply(); say() }
        tabs = { on ->
            editing = on; mark(film, !on); mark(edit, on)
            for (v in listOf(row, reviewStrip)) v.visibility = if (on) View.GONE else View.VISIBLE
            for (v in listOf(strength, gradeStrip, always)) v.visibility = if (on) View.VISIBLE else View.GONE
            // The first look at a photo's edits applies the best one.
            if (on) { val f = shot; showGrades(); if (f != null && shotGrade === PLAIN && desk?.frame !== f) grade(BEST) }
        }
        return column(
            bar(button("Close") { leave() }, reviewBusy.sized(dp(24), dp(24)), gap(), button("Compare") { openCompare() }, button("Share") { keep { share(it, "image/jpeg") } }).sized(-1, dp(48)),
            reviewPhoto.sized(-1, 0, 1f), bar(film, edit, gap(), always).apply { setPadding(dp(8), 0, 0, 0) }.sized(-1, dp(48)), row.sized(-1, dp(48)), strength.sized(-1, dp(48)), reviewStrip.sized(-1, -2), gradeStrip.sized(-1, -2), column(saveCopy.sized(-1, dp(48))).apply { setPadding(dp(16), dp(12), dp(16), dp(12)) },
        ).apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
    }
    /** Saves the open photo as a new one, unless it already is. */
    private fun keep(then: (Uri) -> Unit) {
        val b = print ?: return; saveCopy.visibility = View.INVISIBLE
        darkroom.execute { val new = b.uri == null; val u = b.uri ?: write(b); b.uri = u; ui.post { if (u == null) say("Couldn't save the photo. Is storage full?") else { if (print === b) changed = false; if (new) refresh(u); then(u) }; showSave() } }
    }
    private fun showSave() { saveCopy.visibility = if (print?.uri == null && (changed || shotFilm !== ORIGINAL || shotGrade !== PLAIN)) View.VISIBLE else View.INVISIBLE }
    /** Leaves the edit screen, but asks first if that would lose something. */
    private fun leave(then: () -> Unit = {}) {
        fun go() { changed = false; review.visibility = View.GONE; then() }
        if (!changed) return go()
        AlertDialog.Builder(this).setTitle("Save your edit as a copy?").setMessage("If you don't, these changes are lost.")
            .setPositiveButton("Save copy") { _, _ -> darkroom.execute { ui.post { keep { go() } } } }        // after any change still being developed
            .setNegativeButton("Discard") { _, _ -> go() }.setNeutralButton("Keep editing", null).show()
    }
    /** What the open photo can be developed as. Finished pictures can also stay as they are. */
    private fun looks() = if (shot is PictureFrame) listOf(ORIGINAL) + LOOKS else LOOKS
    private fun openReview() {
        reviewStrip.fill(looks())
        reviewStrip.select(shotFilm); reviewSeek.progress = Math.round(shotEv * 10) + 20; reviewStrip.hint(shot?.takeIf { it.raw }?.let { suggest(it.ev) } ?: emptyList(), "Suits this light")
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
    private fun share(u: Uri, mime: String) =
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))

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
                all.forEachIndexed { i, x -> runCatching { upright(proof(x), f.width / Q, f.height / Q, f.rotation, 720, easing(f)) }.onSuccess { ui.post { if (proofs.tag === views) views[i].setImageBitmap(it) } } }
                ui.post { wait(false) }
            }
        }
        compare.visibility = View.VISIBLE; wait(true)
        if (!editing) return show(looks(), { it.name }, { l -> reviewStrip.select(l); develop(f, l, ev, save = false) }) { Engine.proof(f, it, Engine.meter(f, it) * 2f.pow(ev)) }
        darkroom.execute {
            val d = runCatching { desk(f, film, ev) }.getOrNull(); ui.post {
                if (d == null) { wait(false); return@post }
                val base = lazy { Engine.proof(f, film, Engine.meter(f, film) * 2f.pow(ev), d.light) }
                show(d.picks, { "${it.grade.name} ${Math.round(it.strength * 100)}%" }, { grade(it.grade) }) { base.value.clone().also { px -> edit(d.scene, it.grade, it.strength).apply(px) } }
            }
        }
    }

    private val pages = HashMap<Film, View>()
    private fun openGuide(f: Film? = null) { guide.visibility = View.VISIBLE; val list = (guide as ViewGroup).getChildAt(1) as ScrollView; list.post { list.scrollTo(0, pages[f]?.top ?: 0) } }
    private fun buildGuide(): View {
        fun rule() = View(this).apply { setBackgroundColor(LINE) }.sized(-1, 1)
        val list = column().apply { setPadding(dp(16), 0, dp(16), dp(32)) }
        list.addView(label("Which look for which shot", 20f, bold = true).apply { setPadding(0, dp(8), 0, dp(4)) })
        list.addView(label("Tap a row to use that look. On the camera screen, hold a film to read about it.", 14f, MUTED).apply { setPadding(0, 0, 0, dp(8)) })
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
                list.addView(label("Home movies on small film and three kinds of tape. They work for photos too. Video in any look records at 4:3 with sound, and you can change its look afterwards.", 14f, MUTED))
            }
            list.addView(label(f.name, 16f, bold = true).apply { setPadding(0, dp(16), 0, 0); pages[f] = this })
            list.addView(label("Like ${f.like}", 13f, MUTED))
            list.addView(label("Best for: ${f.best}\nAvoid: ${f.avoid}\nExposure: ${f.tip}", 14f).apply { setLineSpacing(dp(3).toFloat(), 1f); setPadding(0, dp(6), 0, dp(16)) }); list.addView(rule())
        }
        list.addView(label("Auto edit", 20f, bold = true).apply { setPadding(0, dp(32), 0, dp(4)) })
        list.addView(label("Open a photo from Photos, tap Edit, then Auto edit. Photos made in Silverlab open as Original, so they don't get a second film. It evens out bright and dark areas, then colours the photo with a lookup table (LUT) made for it. The three styles that suit it best come first. To add a LUT you've downloaded, tap Add LUT and choose a 3D .cube file made for normal photos, not log video. Hold your own LUT to remove it.", 14f, MUTED).apply { setPadding(0, 0, 0, dp(8)) })
        GRADES.forEach { list.addView(bar(label(it.name, 15f, bold = true).sized(dp(96), -2), label(it.about, 14f, MUTED).sized(0, -2, 1f)).apply { minimumHeight = dp(40) }); list.addView(rule()) }
        list.addView(label("In the viewfinder, films marked “Suits this light” fit how bright the scene is, whether it has faces, and whether it is mostly greens and blues. The app can't tell a street from a beach, so check this guide for those. In dim light it takes several photos and merges them, so hold still. Video can't do that, so it gets noisier.", 14f, MUTED).apply { setPadding(0, dp(16), 0, 0) })
        return column(bar(button("Close") { guide.visibility = View.GONE }).sized(-1, dp(48)), ScrollView(this).apply { addView(list) }.sized(-1, 0, 1f))
            .apply { setBackgroundColor(BG); isClickable = true; visibility = View.GONE }
    }
}
