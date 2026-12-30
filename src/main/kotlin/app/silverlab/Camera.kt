package app.silverlab

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.*
import android.hardware.camera2.CameraCharacteristics as CC
import android.hardware.camera2.CaptureRequest as CR
import android.hardware.camera2.CaptureResult as Res
import android.hardware.camera2.params.*
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import java.util.Collections
import java.io.OutputStream
import kotlin.math.*

/** A camera as its maker describes it. [reach] is its focal length over the size of its sensor, or 0 if that isn't given. */
class Seen(val front: Boolean, val reach: Float, val raw: Boolean)

/** Which of [all] to offer, and how far each zooms: the main camera first and the front one last. One that shares RAW is chosen over one that doesn't but sees about the same. */
fun choose(all: List<Seen>): List<Pair<Seen, Float>> {
    val main = all.firstOrNull { !it.front && it.reach > 0 }?.reach ?: 0f; val out = ArrayList<Pair<Seen, Float>>()
    for (c in all.sortedBy { !it.raw }) {
        val exact = if (c.front || c.reach <= 0 || main == 0f) 1f else c.reach / main; val whole = exact.roundToInt()
        val zoom = if (abs(exact - whole) < .06f * whole) whole.toFloat() else max(1, (exact * 10).roundToInt()) / 10f
        if (out.none { (o, z) -> o.front == c.front && (c.front || z == zoom || !c.raw && zoom / z in .8f..1.25f) }) out += c to zoom
    }
    return out.sortedWith(compareBy({ it.first.front }, { it.second != 1f }))
}

/** Which of a camera's picture [sizes] to ask for: 4:3 and nearest to [wide], or if its 4:3 ones are far too small, another shape to cut to 4:3. */
fun fit(sizes: List<Pair<Int, Int>>, wide: Int): Pair<Int, Int>? {
    fun used(s: Pair<Int, Int>) = min(s.first, s.second * 4 / 3)
    fun off(s: Pair<Int, Int>) = abs(used(s) - wide)
    val best = sizes.minWithOrNull(compareBy({ off(it) }, { it.first * it.second })) ?: return null
    return sizes.filter { abs(it.first * 3f / (it.second * 4) - 1) < .02f }.minByOrNull(::off)?.takeIf { used(it) * 3 >= used(best) * 2 } ?: best
}

/**
 * The part of a [w] x [h] RAW frame to use, as left, top, width and height. That leaves out the covered pixels round the edge that some sensors send, which are
 * outside [active] (left, top, right, bottom), and cuts other shapes to 4:3 like the viewfinder. Even numbers keep the mosaic in step.
 */
fun area(w: Int, h: Int, active: IntArray?): IntArray {
    var (x, y, r, b) = active?.takeIf { it[0] >= 0 && it[1] >= 0 && it[2] <= w && it[3] <= h && it[2] - it[0] > w / 2 && it[3] - it[1] > h / 2 } ?: intArrayOf(0, 0, w, h)
    if ((r - x) * 3 > (b - y) * 4.08f) { val cut = (r - x - (b - y) * 4 / 3) / 2; x += cut; r -= cut } else if ((b - y) * 4 > (r - x) * 3.06f) { val cut = (b - y - (r - x) * 3 / 4) / 2; y += cut; b -= cut }
    x = x + 1 and -2; y = y + 1 and -2; return intArrayOf(x, y, r - x and -2, b - y and -2)
}

/**
 * How much darker a lens leaves each part of the sensor, as the phone measured it: [gains] to brighten [over] x [down] points by, four for each, in the order of the mosaic.
 * [at] is where a frame's first pixel is among those points, across and down, and how far apart its pixels are.
 */
class Shade(val over: Int, val down: Int, val gains: FloatArray, val at: FloatArray) {
    /** Brightens a RAW frame to match its middle. Pixels that are already white stay white. ponytail: the corners' noise grows too, so a merged burst cleans them a little less. */
    fun even(data: ShortArray, w: Int, h: Int, black: FloatArray, white: Float) = strips(h, 32) { y0, y1 -> val line = FloatArray(over * 4)
        for (y in y0 until y1) {
            val v = (at[1] + y * at[3]).coerceIn(0f, down - 1f); val a = min(v.toInt(), down - 2) * over * 4; val f = v - a / (over * 4)
            for (i in line.indices) line[i] = gains[a + i] * (1 - f) + gains[a + over * 4 + i] * f
            for (x in 0 until w) {
                val u = (at[0] + x * at[2]).coerceIn(0f, over - 1f); val l = min(u.toInt(), over - 2); val s = y % 2 * 2 + x % 2; val g = line[l * 4 + s] + (line[l * 4 + 4 + s] - line[l * 4 + s]) * (u - l)
                val i = y * w + x; data[i] = (((data[i].toInt() and 0xffff) - black[s]) * g + black[s] + .5f).coerceIn(0f, white).toInt().toShort()
            }
        }
    }
    companion object {
        /** Android's own map: red, green of the even rows, green of the odd rows, blue. It covers [lit] from edge to edge, and [area] is the part of the frame in use, both as in [app.silverlab.area]. */
        fun of(over: Int, down: Int, map: FloatArray, mosaic: IntArray, area: IntArray, lit: IntArray): Shade? {
            if (over < 2 || down < 2 || map.all { it < 1.01f }) return null
            val from = IntArray(4) { s -> when (mosaic[s]) { 0 -> 0; 1 -> 1 + s / 2; else -> 3 } }; val dx = (over - 1f) / (lit[2] - lit[0] - 1); val dy = (down - 1f) / (lit[3] - lit[1] - 1)
            return Shade(over, down, FloatArray(map.size) { map[it / 4 * 4 + from[it % 4]] }, floatArrayOf((area[0] - lit[0]) * dx, (area[1] - lit[1]) * dy, dx, dy))
        }
    }
}

/** The same camera, with what the phone took for grey in one picture. */
fun Eye.with(shot: FloatArray?) = if (shot == null) this else Eye(light1, forward1, forward2, colour1, colour2, shot)

/** How many of [wanted] RAW frames, with this many [pixels], fit in an app's memory of [heap] bytes while they're merged. */
fun room(wanted: Int, pixels: Int, heap: Long) = min(wanted.toLong(), (heap - 40_000_000 - 15L * pixels) / (2L * pixels)).toInt().let { if (it < 2) 1 else it }

/** What turns white into white, or null for a matrix that doesn't: some phones leave theirs empty. */
private fun sound(m: FloatArray?) = m?.takeIf { (0..2).all { r -> abs(it[r * 3] + it[r * 3 + 1] + it[r * 3 + 2] - floatArrayOf(.964f, 1f, .825f)[r]) < .1f } }
private val CC.focal get() = get(CC.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
private val CC.reach get() = get(CC.SENSOR_INFO_PHYSICAL_SIZE)?.let { focal / hypot(it.width, it.height) }?.takeIf { it.isFinite() } ?: 0f
private fun CC.can(what: Int) = get(CC.REQUEST_AVAILABLE_CAPABILITIES)?.contains(what) == true
private fun CC.sizes(format: Int) = get(CC.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(format)?.map { it.width to it.height } ?: emptyList()
/** Whether it shares RAW that Silverlab can read: a mosaic of red, green and blue, and the numbers that turn it into real colours. */
private val CC.raw get() = can(CC.REQUEST_AVAILABLE_CAPABILITIES_RAW) && sizes(ImageFormat.RAW_SENSOR).isNotEmpty() && (get(CC.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT) ?: -1) in RawFrame.MOSAIC.indices &&
    (get(CC.SENSOR_INFO_WHITE_LEVEL) ?: 0) > 0 && get(CC.SENSOR_COLOR_TRANSFORM1)?.let { m -> (0..8).any { m.getElement(it % 3, it / 3).toFloat() != 0f } } == true

class Lens(val id: String, val physical: String?, val label: String, val info: CC, val flash: Boolean, val zoom: Float = 1f) {
    /** Whether photos start from RAW, and not from the phone's own picture. Turned off if RAW doesn't work after all. */
    @Volatile var raw = info.raw
    val front get() = info[CC.LENS_FACING] == CC.LENS_FACING_FRONT
    /** Its photos: the size nearest 12 megapixels, as bigger ones need more memory than most phones have to spare. */
    val size get() = (fit(info.sizes(if (raw) ImageFormat.RAW_SENSOR else ImageFormat.JPEG), 4080) ?: (640 to 480)).let { (w, h) -> Size(w, h) }
    val longEdge get() = max(size.width, size.height)
    val turn get() = info[CC.SENSOR_ORIENTATION] ?: 90
    val focal get() = info.focal
    /** Its focal length in 35 mm terms, or 0 if that isn't known: under 20 is very wide. */
    val mm get() = (info.reach * 43.27f).roundToInt()
    /** Whether it can send RAW frames at [rate] a second, by its maker's word. */
    fun keeps(rate: Int) = info[CC.SCALER_STREAM_CONFIGURATION_MAP]!!.getOutputMinFrameDuration(ImageFormat.RAW_SENSOR, size) in 1..(1.01e9 / rate).toLong()
    /** The size nearest [high] that the phone will process itself. Asking for one it doesn't list gets another shape without a word. */
    fun processed(high: Int) = (fit(info[CC.SCALER_STREAM_CONFIGURATION_MAP]?.getOutputSizes(android.graphics.SurfaceTexture::class.java)?.map { it.width to it.height } ?: emptyList(), high * 4 / 3) ?: (1440 to 1080)).let { (w, h) -> Size(w, h) }
    /** The part of a RAW frame that light reaches, if it says so. */
    private fun lit(w: Int, h: Int) = info[CC.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE]?.takeIf { info[CC.SENSOR_INFO_PIXEL_ARRAY_SIZE] == Size(w, h) }?.run { intArrayOf(left, top, right, bottom) }
    /** See [app.silverlab.area]. */
    fun area(w: Int, h: Int) = area(w, h, lit(w, h))
    /**
     * Whether its RAW still has the lens's dark corners, and the phone can say how dark. The S26's doesn't.
     * ponytail: a phone that evens out only part of it would need the rest from the same map, but that can't be told from one that repeats what it already did.
     */
    val uneven get() = raw && !S26 && info[CC.SENSOR_INFO_LENS_SHADING_APPLIED] == false && info[CC.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES]?.contains(CR.STATISTICS_LENS_SHADING_MAP_MODE_ON) == true
    fun shade(r: Res): Shade? {
        val m = r[Res.STATISTICS_LENS_SHADING_CORRECTION_MAP]?.takeIf { uneven } ?: return null; val (w, h) = size.width to size.height
        return Shade.of(m.columnCount, m.rowCount, FloatArray(m.gainFactorCount).also { m.copyGainFactors(it, 0) }, RawFrame.MOSAIC[info[CC.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT]!!], area(w, h), lit(w, h) ?: intArrayOf(0, 0, w, h))
    }
    /** Whether photos and sound share a clock that keeps going while the phone sleeps. */
    val realtime get() = info[CC.SENSOR_INFO_TIMESTAMP_SOURCE] == CC.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
    val manual get() = info.can(CC.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
    companion object { /** Silverlab was tuned on the S26 family, where RAW needs neither its corners nor its white checked. So nothing there may change. */ val S26 = android.os.Build.MODEL.startsWith("SM-S94") }
    val eye by lazy {
        fun ColorSpaceTransform.floats() = FloatArray(9) { getElement(it % 3, it / 3).toFloat() }
        fun colour(m: ColorSpaceTransform?, own: ColorSpaceTransform?) = m?.floats()?.let { if (own == null) it else RawFrame.times(own.floats(), it) }
        Eye(info[CC.SENSOR_REFERENCE_ILLUMINANT1] ?: 21, sound(info[CC.SENSOR_FORWARD_MATRIX1]?.floats()), sound(info[CC.SENSOR_FORWARD_MATRIX2]?.floats()),
            colour(info[CC.SENSOR_COLOR_TRANSFORM1], info[CC.SENSOR_CALIBRATION_TRANSFORM1])!!, colour(info[CC.SENSOR_COLOR_TRANSFORM2], info[CC.SENSOR_CALIBRATION_TRANSFORM2]))
    }
}

/**
 * Camera2 wrapper. RAW frames stream to the viewfinder and to video, and photos are taken from the same stream, single or in a burst.
 * Phones or lenses that can't keep that up send their own processed picture to the viewfinder instead, and ones that don't share RAW at all use it for photos too.
 * Callbacks arrive on the camera thread.
 */
class Camera(
    context: Context,
    /** Scene brightness and number of faces, a few times a second. */
    private val onLight: (Float, Int) -> Unit,
    /** The photo, plus the rest of the burst if there was one. */
    private val onShot: (RawFrame, MutableList<ShortArray>) -> Unit,
    /** The phone's own photo, as a JPEG file, from a lens that doesn't share RAW. */
    private val onPicture: (ByteArray, Lens) -> Unit,
    /** Gets each RAW frame that isn't a photo. */
    private val live: Live,
    /** This lens won't work the way it was opened, so try the next best. Also says whether the viewfinder was using the phone's own picture. */
    private val onRefused: (Lens, Boolean) -> Unit,
    /** RAW video comes in slower than asked for. */
    private val onSlow: () -> Unit,
    private val onError: (String) -> Unit,
) {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val handler = Handler(HandlerThread("camera").apply { start() }.looper)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var phone: Surface? = null               // where the phone's own picture goes, if RAW frames don't stream
    private var lens: Lens? = null
    private lateinit var info: CC
    private var video = false; private var fps = 30; private var pace = Pace(30)
    private var rolling = false; private var holdWhite = false
    private var lamp = false                         // the light for video
    private var flash = false                        // a flash photo is being taken
    private var trying = 0L; private var tried = false; private var clearing = false      // since when the phone has been trying the flash, whether it has begun, and whether the camera is finishing its other frames
    private var aimed = 0f                           // our own exposure as seconds times ISO, or 0 while the phone still meters
    private val frames = ArrayDeque<Image>(); private val sights = ArrayDeque<Sight>(); private val photos = ArrayDeque<Long>()
    private var focus: MeteringRectangle? = null
    private var image: Image? = null
    private var result: TotalCaptureResult? = null
    private var turn = 0
    private var rawOut: (() -> OutputStream?)? = null
    private var generation = 0
    private var waiting = 0                          // burst frames still to come
    private var shooting = false                     // from the shutter until its photo is handed over, or given up on
    private val burst = ArrayList<ShortArray>()
    private var onUnfocus = {}
    private val unfocus = Runnable { focus = null; onUnfocus(); repeat() }
    private val giveUp = Runnable { waiting = 0; finish() }
    /** Some phones accept everything asked of them and then send no picture. */
    private val watch = Runnable { lens?.let { if (!live.alive) onRefused(it, phone != null) } }
    private var missed = 0                           // RAW photos in a row that never came

    /** Every lens that works, main camera first. */
    var lenses = emptyList<Lens>(); private set
        get() { if (field.isEmpty()) field = try { find() } catch (e: Exception) { Log.w("Silverlab", "Can't list the cameras", e); emptyList() }; return field }
    fun drop(l: Lens) { lenses = lenses - l }
    private fun find(): List<Lens> {
        fun of(id: String) = runCatching { manager.getCameraCharacteristics(id) }.getOrNull()
        val all = manager.cameraIdList.mapNotNull { id -> of(id)?.let { id to it } }
        val found = all.map { (id, c) -> Triple(id, null, c) } + all.flatMap { (id, c) -> c.physicalCameraIds.mapNotNull { p -> of(p)?.let { Triple(id, p, it) } } }
        // Depth and black-and-white helpers aren't for taking pictures with. A camera on a cable counts as a back one.
        val seen = found.filter { (_, _, c) -> c.can(CC.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE) && !c.can(CC.REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME) }.associateBy { (_, _, c) -> Seen(c[CC.LENS_FACING] == CC.LENS_FACING_FRONT, c.reach, c.raw) }
        return choose(seen.keys.toList()).map { (s, zoom) -> val (id, physical, c) = seen[s]!!
            Lens(id, physical, if (s.front) "Front" else (if (zoom == zoom.toInt().toFloat()) "${zoom.toInt()}" else "$zoom") + "x", c, all.first { it.first == id }.second[CC.FLASH_INFO_AVAILABLE] == true, zoom) }
    }

    /** Opens [l] at [rate] frames a second. RAW frames stream to [live], unless [phone] is there to take the phone's own processed picture. */
    @SuppressLint("MissingPermission")
    fun open(l: Lens, rate: Int, video: Boolean, phone: Surface?) = handler.post {
        val roll = rolling; val white = holdWhite; shut(); rolling = roll; holdWhite = white
        lens = l; info = l.info; fps = rate; pace = Pace(rate); this.video = video; this.phone = phone; val mine = ++generation; val size = l.size
        val r = if (video && phone != null) null else if (!l.raw) ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)
            else ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, (150_000_000 / (size.width * size.height)).coerceIn(2, if (phone == null) 6 else 4)); reader = r       // huge frames get fewer places to wait
        r?.setOnImageAvailableListener({ source -> try { source.acquireNextImage()?.let { if (mine == generation) arrived(it) else it.close() } } catch (e: IllegalStateException) { } }, handler)       // all in use: the next one will do
        try {
            manager.openCamera(l.id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (mine != generation) return d.close()
                    device = d
                    val outs = listOfNotNull(phone, r?.surface).map { OutputConfiguration(it).apply { l.physical?.let(::setPhysicalCameraId) } }
                    try { d.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outs, { handler.post(it) },
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) { if (mine == generation) { session = s; repeat(); handler.postDelayed(watch, 5000) } }
                            override fun onReady(s: CameraCaptureSession) { if (s === session && clearing) { clearing = false; take(1) } }
                            override fun onConfigureFailed(s: CameraCaptureSession) { if (mine == generation) onRefused(l, phone != null) }
                        })) } catch (e: IllegalArgumentException) { onRefused(l, phone != null) } catch (e: Exception) { onError("Camera interrupted") }
                }
                override fun onDisconnected(d: CameraDevice) { d.close(); if (mine == generation) onError("Another app took the camera") }
                override fun onError(d: CameraDevice, code: Int) { d.close(); if (mine == generation) { if (code == ERROR_CAMERA_DEVICE && !live.alive) onRefused(l, phone != null) else onError("Camera error $code") } }
            }, handler)
        } catch (e: Exception) { onError(e.message ?: "Camera unavailable") }
    }

    /** Sorts photos from the frames for the viewfinder, which wait for their exposure to be reported. */
    private fun arrived(img: Image) {
        val photo = waiting > 0 && (phone != null || photos.any { abs(it - img.timestamp) < NEAR })
        if (photo) { waiting--; if (image == null) image = img else { try { burst += pixels(img, lens!!) } catch (e: OutOfMemoryError) { }; img.close() }; finish() }
        else if (phone != null) img.close() else { frames += img; pair() }
    }
    private fun pair() { while (frames.isNotEmpty()) {
        val img = frames.first(); val s = sights.lastOrNull { abs(it.time - img.timestamp) < NEAR } ?: if (frames.size > 2) sights.lastOrNull() else return
        frames.removeFirst(); if (s == null) img.close() else live.raw(img, lens!!.area(img.width, img.height), s)
    } }
    private fun sight(l: Lens, r: Res): Sight {
        val iso = r[Res.SENSOR_SENSITIVITY] ?: 100; val noise = r[Res.SENSOR_NOISE_PROFILE]?.let { n -> n.map { it.first }.average() to n.map { it.second }.average() }?.takeIf { it.first in 0.0..(.1) && it.second in 0.0..(.1) }      // some report other units
        return Sight(r[Res.SENSOR_TIMESTAMP] ?: 0, ((r[Res.SENSOR_EXPOSURE_TIME] ?: 10_000_000L) / 1e9 * iso).toFloat(), light(r), (noise?.first ?: (iso * 1.2e-6)).toFloat(), (noise?.second ?: (iso.toDouble().pow(2) * 1e-10)).toFloat(),
            black(l.info, r), white(l.info, r), l.info[CC.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT] ?: 0, l.eye, l.shade(r), grey(r))
    }

    /** Asks for an exposure, as seconds times ISO. Small changes are ignored and big ones made in steps, more slowly while recording, so brightness doesn't hunt. */
    fun expose(light: Float) = handler.post {
        if (phone != null || lens?.manual != true || session == null || flash) return@post
        val old = aimed; if (old > 0 && abs(log2(light / old)) < .12f) return@post
        aimed = if (old == 0f) light else old * (light / old).pow(if (rolling) .3f else .6f); repeat()
    }

    fun close() { handler.post { shut(); rolling = false } }

    private fun shut() {
        generation++; waiting = 0; shooting = false; burst.clear(); handler.removeCallbacks(unfocus); handler.removeCallbacks(giveUp); handler.removeCallbacks(watch); focus = null; aimed = 0f; flash = false; trying = 0; clearing = false
        session = null; device?.close(); device = null; image?.close(); image = null; result = null; frames.forEach(Image::close); frames.clear(); sights.clear(); photos.clear()
        reader?.let { old -> live.after { old.close() } }; reader = null; phone = null     // it may still be reading a frame
    }

    private fun request(template: Int, target: Surface) = device!!.createCaptureRequest(template).apply {
        addTarget(target); val range = info[CC.SENSOR_INFO_EXPOSURE_TIME_RANGE]; val isos = info[CC.SENSOR_INFO_SENSITIVITY_RANGE]
        if (aimed > 0 && range != null && isos != null && !flash) {
            // Our own exposure. Amplifying past what the sensor does itself would only throw highlights away.
            val top = min(isos.upper, info[CC.SENSOR_MAX_ANALOG_SENSITIVITY] ?: isos.upper); val beat = (result0?.get(Res.STATISTICS_SCENE_FLICKER)).let { if (it == Res.STATISTICS_SCENE_FLICKER_50HZ) .01 else if (it == Res.STATISTICS_SCENE_FLICKER_60HZ) 1 / 120.0 else Exposure.mains(java.util.TimeZone.getDefault().id) }
            val (t, iso) = Exposure.shutter(aimed.toDouble(), if (video) .5 / fps else 1 / 60.0, if (video) .98 / fps else 1 / 15.0, beat, range.lower / 1e9..range.upper / 1e9, isos.lower..top)
            set(CR.CONTROL_AE_MODE, CR.CONTROL_AE_MODE_OFF); set(CR.SENSOR_EXPOSURE_TIME, (t * 1e9).toLong()); set(CR.SENSOR_SENSITIVITY, iso); set(CR.SENSOR_FRAME_DURATION, (max(1.0 / fps, t) * 1e9).toLong())
        } else {
            // Slightly under-expose: film rolls off highlights, but only if the sensor kept them. A finished photo keeps the brightness the phone gave it.
            if (!finished) info[CC.CONTROL_AE_COMPENSATION_STEP]?.toFloat()?.takeIf { it > 0 }?.let { set(CR.CONTROL_AE_EXPOSURE_COMPENSATION, info[CC.CONTROL_AE_COMPENSATION_RANGE]?.clamp((-.7f / it).roundToInt()) ?: 0) }
            // Let the shutter run as long as the camera allows in the dark. Video keeps a steady pace, or the nearest this phone has.
            info[CC.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]?.let { all -> if (video) all.minByOrNull { abs(it.upper - fps) + abs(it.lower - fps) } else all.filter { it.upper == 30 }.minByOrNull { it.lower } }?.let { set(CR.CONTROL_AE_TARGET_FPS_RANGE, it) }
        }
        if (lens?.uneven == true) set(CR.STATISTICS_LENS_SHADING_MAP_MODE, CR.STATISTICS_LENS_SHADING_MAP_MODE_ON)
        if (flash) set(CR.CONTROL_AE_MODE, CR.CONTROL_AE_MODE_ON_ALWAYS_FLASH) else if (lamp) set(CR.FLASH_MODE, CR.FLASH_MODE_TORCH)
        if (phone != null) {
            // The looks add their own sharpening, and a plain sRGB curve can be turned back into light.
            if (info[CC.EDGE_AVAILABLE_EDGE_MODES]?.contains(CR.EDGE_MODE_OFF) == true) set(CR.EDGE_MODE, CR.EDGE_MODE_OFF)
            if (!finished && info[CC.TONEMAP_AVAILABLE_TONE_MAP_MODES]?.contains(CR.TONEMAP_MODE_PRESET_CURVE) == true) { set(CR.TONEMAP_MODE, CR.TONEMAP_MODE_PRESET_CURVE); set(CR.TONEMAP_PRESET_CURVE, CR.TONEMAP_PRESET_CURVE_SRGB) }
            if (rolling && holdWhite && info[CC.CONTROL_AWB_LOCK_AVAILABLE] == true) set(CR.CONTROL_AWB_LOCK, true)
        }
        if (video) {
            set(CR.CONTROL_VIDEO_STABILIZATION_MODE, CR.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            if (info[CC.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION]?.contains(CR.LENS_OPTICAL_STABILIZATION_MODE_ON) == true) set(CR.LENS_OPTICAL_STABILIZATION_MODE, CR.LENS_OPTICAL_STABILIZATION_MODE_ON)
        }
        if (info[CC.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES]?.contains(CR.STATISTICS_FACE_DETECT_MODE_SIMPLE) == true) set(CR.STATISTICS_FACE_DETECT_MODE, CR.STATISTICS_FACE_DETECT_MODE_SIMPLE)
        val f = focus; val how = if (f != null) CR.CONTROL_AF_MODE_AUTO else if (video) CR.CONTROL_AF_MODE_CONTINUOUS_VIDEO else CR.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        if (info[CC.CONTROL_AF_AVAILABLE_MODES]?.contains(how) == true) set(CR.CONTROL_AF_MODE, how)        // many front cameras can't focus
        if (f != null) {
            if ((info[CC.CONTROL_MAX_REGIONS_AF] ?: 0) > 0) set(CR.CONTROL_AF_REGIONS, arrayOf(f))
            if ((info[CC.CONTROL_MAX_REGIONS_AE] ?: 0) > 0) set(CR.CONTROL_AE_REGIONS, arrayOf(f))
        }
    }

    /** Whether photos are the phone's own, developed from the finished picture. */
    private val finished get() = !video && lens?.raw == false
    /** What the lens in use reported, which for one inside a bigger camera comes separately. */
    @Suppress("DEPRECATION") private fun own(l: Lens, total: TotalCaptureResult): Res = l.physical?.let { total.physicalCameraResults[it] } ?: total
    private fun attempt(work: () -> Unit) = try { work() } catch (e: CameraAccessException) { onError("Camera interrupted") } catch (e: IllegalStateException) { }

    private var count = 0; private var result0: Res? = null
    private fun moving() = request(if (video) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW, phone ?: reader!!.surface)
    private fun repeat() = attempt {
        session?.setRepeatingRequest(moving().build(), object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, q: CR, total: TotalCaptureResult) {
                if (s !== session) return                 // late news from a camera that's been closed
                if (trying != 0L) meter(total)
                val l = lens ?: return; val r = own(l, total)
                if (phone == null) { sights += sight(l, r); if (sights.size > 8) sights.removeFirst(); pair(); if (video && pace.slow(r[Res.SENSOR_TIMESTAMP] ?: 0)) onSlow() }
                if (count++ % 10 == 0) { result0 = total; onLight(light(r), total[Res.STATISTICS_FACES]?.size ?: 0) }
            }
        }, handler)
    }

    /** Holds a tapped focus, and the phone's white balance too if [white], until recording ends. */
    fun roll(on: Boolean, white: Boolean) = handler.post { if (rolling == on) return@post; rolling = on; holdWhite = white; handler.removeCallbacks(unfocus); if (!on) focus = null; repeat() }

    /** Tap to focus and meter, for five seconds or the rest of the recording. [x], [y] are 0 to 1 from the sensor's top left. [done] is called when it ends. */
    fun focusAt(x: Float, y: Float, done: () -> Unit) = handler.post {
        val s = session ?: return@post; val a = info[CC.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: return@post; val half = a.width() / 16
        val cx = (x * a.width()).toInt().coerceIn(half, a.width() - half); val cy = (y * a.height()).toInt().coerceIn(half, a.height() - half)
        focus = MeteringRectangle(Rect(cx - half, cy - half, cx + half, cy + half), 1000); onUnfocus = done
        repeat()
        attempt { s.capture(moving().apply { set(CR.CONTROL_AF_TRIGGER, CR.CONTROL_AF_TRIGGER_START) }.build(), null, handler) }
        handler.removeCallbacks(unfocus); if (!rolling) handler.postDelayed(unfocus, 5000)
    }

    /** Turns the video light on or off. */
    fun light(on: Boolean) = handler.post { if (lamp != on) { lamp = on; repeat() } }

    /** Takes [frames] photos in a row, or one with [flash]. [deviceTurn] is how far the phone is rotated clockwise; [raw] opens a file for the DNG, or null to skip it. */
    fun shoot(deviceTurn: Int, frames: Int, flash: Boolean, raw: (() -> OutputStream?)?) = handler.post {
        val l = lens; val s = session; if (l == null || s == null) return@post onError("Camera isn't ready yet")
        turn = upright(l, deviceTurn); rawOut = raw; result = null; image?.close(); image = null; burst.clear(); photos.clear(); shooting = true
        handler.removeCallbacks(giveUp); handler.postDelayed(giveUp, 6000)
        if (!flash) return@post take(frames)
        // How bright a flash has to be depends on what it hits, so the phone tries it first and picks the exposure.
        this.flash = true; trying = SystemClock.elapsedRealtime(); tried = false; repeat()
        attempt { s.capture(moving().apply { set(CR.CONTROL_AE_PRECAPTURE_TRIGGER, CR.CONTROL_AE_PRECAPTURE_TRIGGER_START) }.build(), null, handler) }
    }
    private fun meter(r: Res) {
        val busy = r[Res.CONTROL_AE_STATE] == Res.CONTROL_AE_STATE_PRECAPTURE; tried = tried || busy
        if (!(tried && !busy) && SystemClock.elapsedRealtime() - trying < 3000) return
        // With viewfinder frames still in the queue, a Galaxy S26 fires four frames too early. So let them finish first.
        trying = 0; clearing = true; attempt { session?.stopRepeating() }
    }
    private fun take(frames: Int) {
        val s = session ?: return; waiting = frames; var first = true
        attempt {
            val q = request(CameraDevice.TEMPLATE_STILL_CAPTURE, reader!!.surface).apply { if (frames > 1 && aimed == 0f) set(CR.CONTROL_AE_LOCK, true); if (finished) { set(CR.JPEG_ORIENTATION, turn); set(CR.JPEG_QUALITY, 97) } }.build()
            s.captureBurst(Collections.nCopies(frames, q), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(s: CameraCaptureSession, q: CR, time: Long, n: Long) { photos += time }
                override fun onCaptureCompleted(s: CameraCaptureSession, q: CR, r: TotalCaptureResult) { if (first) { first = false; result = r; finish() } }       // the others can come after the photo has been handed over
                override fun onCaptureFailed(s: CameraCaptureSession, q: CR, f: CaptureFailure) { waiting--; finish() }
                override fun onCaptureBufferLost(s: CameraCaptureSession, q: CR, target: Surface, n: Long) { waiting--; finish() }
            }, handler)
        }
    }

    /** Hands the photo over once every frame has arrived or failed. */
    private fun finish() {
        if (waiting > 0 || !shooting) return
        val img = image; val total = result; val l = lens ?: return
        if (img == null || total == null) { if (handler.hasCallbacks(giveUp)) return; shooting = false; flashed(); image?.close(); image = null; return if (img == null && phone != null && l.raw && ++missed >= 2) onRefused(l, phone != null) else onError("That photo didn't come through") }
        shooting = false; val lit = flashed(); handler.removeCallbacks(giveUp); image = null; result = null; val rest = burst.toMutableList(); burst.clear()
        missed = 0
        try {
            if (img.format == ImageFormat.JPEG) return onPicture(img.planes[0].buffer.let { b -> ByteArray(b.remaining()).also(b::get) }, l)
            val r = own(l, total)
            rawOut?.let { open ->
                val exif = when (turn) { 90 -> 6; 180 -> 3; 270 -> 8; else -> 1 }
                runCatching { open()?.use { o -> DngCreator(l.info, r).setOrientation(exif).writeImage(o, img) } }.onFailure { onError("Couldn't save the RAW file") }
            }
            l.shade(r)?.let { s -> val (_, _, w, h) = l.area(img.width, img.height); rest.forEach { s.even(it, w, h, black(l.info, r), white(l.info, r)) } }
            onShot(read(img, l, r, lit && total[Res.FLASH_STATE] == Res.FLASH_STATE_FIRED), rest)
        } catch (e: Throwable) { Log.w("Silverlab", "Lost a photo", e); onError("Couldn't read that photo") } finally { img.close() }        // even out of memory
    }

    /** Ends a flash photo, and says whether it was one. */
    private fun flashed() = flash.also { if (it) { flash = false; trying = 0; clearing = false; repeat() } }

    private fun pixels(img: Image, l: Lens): ShortArray {
        val (x, top, w, h) = l.area(img.width, img.height); val plane = img.planes[0]; val data = ShortArray(w * h)
        val row = plane.buffer.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
        for (y in 0 until h) { row.position((top + y) * plane.rowStride / 2 + x); row.get(data, y * w, w) }
        return data
    }

    /** What the phone took for grey, to check our own answer with, as some phones describe their colours wrongly. */
    private fun grey(r: Res) = if (Lens.S26) null else r[Res.SENSOR_NEUTRAL_COLOR_POINT]?.map { it.toFloat() }?.toFloatArray()?.takeIf { s -> s.size == 3 && s.all { it > 0 && it.isFinite() } }
    private fun black(c: CC, r: Res) = r[Res.SENSOR_DYNAMIC_BLACK_LEVEL] ?: FloatArray(4) { c[CC.SENSOR_BLACK_LEVEL_PATTERN]?.getOffsetForIndex(it % 2, it / 2)?.toFloat() ?: 0f }
    private fun white(c: CC, r: Res) = (r[Res.SENSOR_DYNAMIC_WHITE_LEVEL] ?: c[CC.SENSOR_INFO_WHITE_LEVEL] ?: 1023).toFloat()
    /** A flash lights its subject like daylight, however dark the room is. */
    private fun read(img: Image, l: Lens, r: Res, lit: Boolean): RawFrame {
        val (_, _, w, h) = l.area(img.width, img.height)
        val black = black(l.info, r); val white = white(l.info, r); val data = pixels(img, l); l.shade(r)?.even(data, w, h, black, white)
        return RawFrame.balanced(data, w, h, l.info[CC.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT] ?: 0, black, white, l.eye.with(grey(r)), if (lit) max(light(r), 10f) else light(r), turn).apply { exif = buildMap {
            put("Flash", if (lit) "1" else "0")
            put("Make", android.os.Build.MANUFACTURER); put("Model", android.os.Build.MODEL)
            r[Res.SENSOR_EXPOSURE_TIME]?.let { put("ExposureTime", "${it / 1e9}") }; r[Res.LENS_APERTURE]?.let { put("FNumber", "$it") }
            r[Res.SENSOR_SENSITIVITY]?.let { put("ISOSpeedRatings", "$it") }; r[Res.LENS_FOCAL_LENGTH]?.let { put("FocalLength", "${(it * 1000).roundToInt()}/1000") }
            put("FocalLengthIn35mmFilm", "${l.mm}")
            put("DateTimeOriginal", java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US).format(java.util.Date()))
        } }
    }

    private fun light(r: Res): Float {
        if (r[Res.SENSOR_EXPOSURE_TIME] == null) return if (r[Res.CONTROL_AE_STATE] == Res.CONTROL_AE_STATE_FLASH_REQUIRED) 3f else 9f         // simpler cameras only say when it's dark
        val n = r[Res.LENS_APERTURE] ?: 1.8f; val t = (r[Res.SENSOR_EXPOSURE_TIME] ?: 10_000_000L) / 1e9f
        val iso = (r[Res.SENSOR_SENSITIVITY] ?: 100) * (r[Res.CONTROL_POST_RAW_SENSITIVITY_BOOST] ?: 100) / 100f
        return brightness(n.toDouble(), t.toDouble(), iso.toDouble())
    }

    companion object {
        private const val NEAR = 8_000_000L          // frames this many nanoseconds apart are the same one, seen by two lenses
        /** How far to turn the sensor's picture clockwise, for a phone held turned by [turn]. The front camera sees the phone from the other side. */
        fun upright(l: Lens, turn: Int) = (l.turn + (if (l.front) -turn else turn) + 360) % 360
    }
}
