package app.silverlab

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.CameraCharacteristics as CC
import android.hardware.camera2.CaptureRequest as CR
import android.hardware.camera2.CaptureResult as Res
import android.hardware.camera2.params.*
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.view.Surface
import java.util.Collections
import java.io.OutputStream
import kotlin.math.*

class Lens(val id: String, val physical: String?, val label: String, val info: CC, val zoom: Float = 1f) {
    val front get() = info[CC.LENS_FACING] == CC.LENS_FACING_FRONT
    val size get() = info[CC.SCALER_STREAM_CONFIGURATION_MAP]!!.getOutputSizes(ImageFormat.RAW_SENSOR).maxBy { it.width * it.height }
    val longEdge get() = max(size.width, size.height)
}

/** Camera2 wrapper: preview plus RAW photos, single or in a burst, or preview plus video. Callbacks arrive on the camera thread. */
class Camera(
    context: Context,
    /** Scene brightness and number of faces, a few times a second. */
    private val onLight: (Float, Int) -> Unit,
    /** The photo, plus the rest of the burst if there was one. */
    private val onShot: (RawFrame, MutableList<ShortArray>) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val handler = Handler(HandlerThread("camera").apply { start() }.looper)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var preview: Surface? = null
    private var lens: Lens? = null
    private lateinit var info: CC
    private var video: Surface? = null; private var fps = 30
    private var rolling = false; private var holdWhite = false
    private var focus: MeteringRectangle? = null
    private var image: Image? = null
    private var result: TotalCaptureResult? = null
    private var turn = 0
    private var rawOut: (() -> OutputStream?)? = null
    private var generation = 0
    private var waiting = 0                          // burst frames still to come
    private val burst = ArrayList<ShortArray>()
    private val unfocus = Runnable { focus = null; repeat() }
    private val giveUp = Runnable { waiting = 0; finish() }

    /** Every lens that offers RAW, main camera first. */
    val lenses: List<Lens> by lazy {
        val found = mutableListOf<Lens>()
        fun CC.raw() = get(CC.REQUEST_AVAILABLE_CAPABILITIES)?.contains(CC.REQUEST_AVAILABLE_CAPABILITIES_RAW) == true &&
            !get(CC.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.RAW_SENSOR).isNullOrEmpty()
        fun CC.reach(): Float { val s = get(CC.SENSOR_INFO_PHYSICAL_SIZE)!!; return get(CC.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)!![0] / hypot(s.width, s.height) }
        var main = 0f
        fun add(id: String, physical: String?, c: CC) {
            if (!c.raw()) return
            if (c[CC.LENS_FACING] == CC.LENS_FACING_FRONT) { if (found.none { it.front }) found += Lens(id, null, "Front", c); return }
            if (main == 0f) main = c.reach()
            val exact = c.reach() / main; val whole = exact.roundToInt()
            val zoom = if (abs(exact - whole) < .06f * whole) whole.toFloat() else (exact * 10).roundToInt() / 10f
            val label = (if (zoom == zoom.toInt().toFloat()) "${zoom.toInt()}" else "$zoom") + "x"
            if (found.none { it.label == label }) found += Lens(id, physical, label, c, zoom)
        }
        val all = manager.cameraIdList.associateWith { manager.getCameraCharacteristics(it) }
        all.forEach { (id, c) -> add(id, null, c) }
        all.forEach { (id, c) -> c.physicalCameraIds.forEach { p -> runCatching { add(id, p, manager.getCameraCharacteristics(p)) } } }
        found.sortedBy { it.front }
    }

    /** Opens [l] for photos, or to fill [film] with [rate] frames a second. Video zooms the whole camera, which picks its own lens, so it can change while recording. */
    @SuppressLint("MissingPermission")
    fun open(l: Lens, texture: SurfaceTexture, film: Surface? = null, rate: Int = 30) = handler.post {
        fps = rate
        if (film != null && film === video && session != null && l.id == lens?.id) { lens = l; focus = null; return@post repeat() }
        shut(); lens = l; focus = null; video = film; info = if (film == null) l.info else manager.getCameraCharacteristics(l.id)
        val mine = ++generation
        texture.setDefaultBufferSize(1440, 1080)
        val size = l.size
        val out = Surface(texture); preview = out
        val r = if (film != null) null else ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, 4); reader = r
        r?.setOnImageAvailableListener({ source ->
            val img = source.acquireNextImage()
            if (img != null && waiting <= 0) img.close() else if (img != null) { waiting--; if (image == null) image = img else { burst += pixels(img); img.close() }; finish() }
        }, handler)
        try {
            manager.openCamera(l.id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (mine != generation) return d.close()
                    device = d
                    val outs = if (r != null) listOf(out, r.surface).map { s -> OutputConfiguration(s).apply { l.physical?.let(::setPhysicalCameraId) } }
                        // Video frames need the recorder's clock, and mustn't be mirrored like the front camera's viewfinder.
                        else listOf(OutputConfiguration(out), OutputConfiguration(film!!).apply { timestampBase = OutputConfiguration.TIMESTAMP_BASE_MONOTONIC; mirrorMode = OutputConfiguration.MIRROR_MODE_NONE })
                    d.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outs, { handler.post(it) },
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) { if (mine == generation) { session = s; repeat() } }
                            override fun onConfigureFailed(s: CameraCaptureSession) = onError(if (r != null) "The ${l.label} lens won't share RAW photos" else "The ${l.label} lens won't record video")
                        }))
                }
                override fun onDisconnected(d: CameraDevice) { d.close(); if (mine == generation) onError("Another app took the camera") }
                override fun onError(d: CameraDevice, code: Int) { d.close(); if (mine == generation) onError("Camera error $code") }
            }, handler)
        } catch (e: Exception) { onError(e.message ?: "Camera unavailable") }
    }

    fun close() { handler.post { shut() } }

    private fun shut() {
        generation++; waiting = 0; burst.clear(); handler.removeCallbacks(unfocus); handler.removeCallbacks(giveUp)
        session = null; device?.close(); device = null; image?.close(); image = null; result = null
        reader?.close(); reader = null; preview?.release(); preview = null; video = null; rolling = false
    }

    private fun request(template: Int, target: Surface) = device!!.createCaptureRequest(template).apply {
        addTarget(target); video?.let(::addTarget)
        // Slightly under-expose: film rolls off highlights, but only if the sensor kept them.
        info[CC.CONTROL_AE_COMPENSATION_STEP]?.toFloat()?.takeIf { it > 0 }?.let { set(CR.CONTROL_AE_EXPOSURE_COMPENSATION, (-.7f / it).roundToInt()) }
        // Let the shutter run as long as the camera allows in the dark. Video keeps a steady pace, or the nearest this phone has.
        info[CC.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]?.let { all -> if (video != null) all.minByOrNull { abs(it.upper - fps) + abs(it.lower - fps) } else all.filter { it.upper == 30 }.minByOrNull { it.lower } }?.let { set(CR.CONTROL_AE_TARGET_FPS_RANGE, it) }
        // The looks add their own sharpening.
        if (info[CC.EDGE_AVAILABLE_EDGE_MODES]?.contains(CR.EDGE_MODE_OFF) == true) set(CR.EDGE_MODE, CR.EDGE_MODE_OFF)
        if (video != null) {
            info[CC.CONTROL_ZOOM_RATIO_RANGE]?.let { set(CR.CONTROL_ZOOM_RATIO, it.clamp(lens!!.zoom)) }
            set(CR.CONTROL_VIDEO_STABILIZATION_MODE, CR.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            if (info[CC.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION]?.contains(CR.LENS_OPTICAL_STABILIZATION_MODE_ON) == true) set(CR.LENS_OPTICAL_STABILIZATION_MODE, CR.LENS_OPTICAL_STABILIZATION_MODE_ON)
            if (rolling && holdWhite && info[CC.CONTROL_AWB_LOCK_AVAILABLE] == true) set(CR.CONTROL_AWB_LOCK, true)
        }
        // A plain sRGB curve makes the preview invertible back to scene light for the film shader.
        if (info[CC.TONEMAP_AVAILABLE_TONE_MAP_MODES]?.contains(CR.TONEMAP_MODE_PRESET_CURVE) == true) {
            set(CR.TONEMAP_MODE, CR.TONEMAP_MODE_PRESET_CURVE); set(CR.TONEMAP_PRESET_CURVE, CR.TONEMAP_PRESET_CURVE_SRGB)
        }
        if (info[CC.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES]?.contains(CR.STATISTICS_FACE_DETECT_MODE_SIMPLE) == true) set(CR.STATISTICS_FACE_DETECT_MODE, CR.STATISTICS_FACE_DETECT_MODE_SIMPLE)
        val f = focus
        set(CR.CONTROL_AF_MODE, if (f == null) (if (video != null) CR.CONTROL_AF_MODE_CONTINUOUS_VIDEO else CR.CONTROL_AF_MODE_CONTINUOUS_PICTURE) else CR.CONTROL_AF_MODE_AUTO)
        if (f != null) {
            if ((info[CC.CONTROL_MAX_REGIONS_AF] ?: 0) > 0) set(CR.CONTROL_AF_REGIONS, arrayOf(f))
            if ((info[CC.CONTROL_MAX_REGIONS_AE] ?: 0) > 0) set(CR.CONTROL_AE_REGIONS, arrayOf(f))
        }
    }

    private fun attempt(work: () -> Unit) = try { work() } catch (e: CameraAccessException) { onError("Camera interrupted") } catch (e: IllegalStateException) { }

    private var frames = 0
    private fun repeat() = attempt {
        session?.setRepeatingRequest(request(if (video != null) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW, preview!!).build(), object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, q: CR, r: TotalCaptureResult) { if (frames++ % 10 == 0) onLight(light(r), r[Res.STATISTICS_FACES]?.size ?: 0) }
        }, handler)
    }

    /** Holds a tapped focus, and white balance too if [white], until recording ends. */
    fun roll(on: Boolean, white: Boolean) = handler.post { if (video == null) return@post; rolling = on; holdWhite = white; handler.removeCallbacks(unfocus); if (!on) focus = null; repeat() }

    /** Tap to focus and meter, for five seconds or the rest of the recording. [x], [y] are 0..1 in the upright viewfinder. */
    fun focusAt(x: Float, y: Float) = handler.post {
        val l = lens ?: return@post; val s = session ?: return@post
        val a = info[CC.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: return@post
        val sx = y; val sy = if (l.front) x else 1 - x
        val half = a.width() / 16
        val cx = (sx * a.width()).toInt().coerceIn(half, a.width() - half); val cy = (sy * a.height()).toInt().coerceIn(half, a.height() - half)
        focus = MeteringRectangle(Rect(cx - half, cy - half, cx + half, cy + half), 1000)
        repeat()
        attempt { s.capture(request(if (video != null) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW, preview!!).apply { set(CR.CONTROL_AF_TRIGGER, CR.CONTROL_AF_TRIGGER_START) }.build(), null, handler) }
        handler.removeCallbacks(unfocus); if (!rolling) handler.postDelayed(unfocus, 5000)
    }

    /** Takes [frames] photos in a row. [deviceTurn] is how far the phone is rotated clockwise; [raw] opens a file for the DNG, or null to skip it. */
    fun shoot(deviceTurn: Int, frames: Int, raw: (() -> OutputStream?)?) = handler.post {
        val l = lens; val s = session; if (l == null || s == null) return@post onError("Camera isn't ready yet")
        val sensor = l.info[CC.SENSOR_ORIENTATION] ?: 90
        turn = (sensor + (if (l.front) -deviceTurn else deviceTurn) + 360) % 360; rawOut = raw; result = null; image?.close(); image = null; burst.clear(); waiting = frames
        handler.removeCallbacks(giveUp); handler.postDelayed(giveUp, 6000)
        attempt {
            val q = request(CameraDevice.TEMPLATE_STILL_CAPTURE, reader!!.surface).apply { if (frames > 1) set(CR.CONTROL_AE_LOCK, true) }.build()
            s.captureBurst(Collections.nCopies(frames, q), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, q: CR, r: TotalCaptureResult) { if (result == null) { result = r; finish() } }
                override fun onCaptureFailed(s: CameraCaptureSession, q: CR, f: CaptureFailure) { waiting--; finish() }
                override fun onCaptureBufferLost(s: CameraCaptureSession, q: CR, target: Surface, n: Long) { waiting--; finish() }
            }, handler)
        }
    }

    /** Hands the photo over once every frame has arrived or failed. */
    private fun finish() {
        if (waiting > 0) return
        val img = image; val total = result; val l = lens ?: return
        if (img == null || total == null) { if (handler.hasCallbacks(giveUp)) return; image?.close(); image = null; return onError("That photo didn't come through") }
        handler.removeCallbacks(giveUp); image = null; result = null; val rest = burst.toMutableList(); burst.clear()
        try {
            val r: Res = l.physical?.let { total.physicalCameraTotalResults[it] } ?: total
            rawOut?.let { open ->
                val exif = when (turn) { 90 -> 6; 180 -> 3; 270 -> 8; else -> 1 }
                runCatching { open()?.use { o -> DngCreator(l.info, r).setOrientation(exif).writeImage(o, img) } }.onFailure { onError("Couldn't save the RAW file") }
            }
            onShot(read(img, l.info, r), rest)
        } catch (e: Exception) { onError("Couldn't read that photo") } finally { img.close() }
    }

    private fun pixels(img: Image): ShortArray {
        val w = img.width; val h = img.height; val plane = img.planes[0]; val data = ShortArray(w * h)
        val row = plane.buffer.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
        for (y in 0 until h) { row.position(y * plane.rowStride / 2); row.get(data, y * w, w) }
        return data
    }

    private fun read(img: Image, c: CC, r: Res): RawFrame {
        val pattern = c[CC.SENSOR_BLACK_LEVEL_PATTERN]
        val black = r[Res.SENSOR_DYNAMIC_BLACK_LEVEL] ?: FloatArray(4) { pattern?.getOffsetForIndex(it % 2, it / 2)?.toFloat() ?: 0f }
        val white = (r[Res.SENSOR_DYNAMIC_WHITE_LEVEL] ?: c[CC.SENSOR_INFO_WHITE_LEVEL] ?: 1023).toFloat()
        val n = r[Res.SENSOR_NEUTRAL_COLOR_POINT]!!.map { it.toFloat() }
        return RawFrame(pixels(img), img.width, img.height, c[CC.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT] ?: 0, black, white,
            RawFrame.gains(n), RawFrame.colour(n, c[CC.SENSOR_REFERENCE_ILLUMINANT1] ?: 21, c[CC.SENSOR_FORWARD_MATRIX1]?.floats(), c[CC.SENSOR_FORWARD_MATRIX2]?.floats(),
                c[CC.SENSOR_COLOR_TRANSFORM1]?.floats(), c[CC.SENSOR_COLOR_TRANSFORM2]?.floats()), light(r), turn).apply { exif = buildMap {
            put("Make", android.os.Build.MANUFACTURER); put("Model", android.os.Build.MODEL)
            r[Res.SENSOR_EXPOSURE_TIME]?.let { put("ExposureTime", "${it / 1e9}") }; r[Res.LENS_APERTURE]?.let { put("FNumber", "$it") }
            r[Res.SENSOR_SENSITIVITY]?.let { put("ISOSpeedRatings", "$it") }; r[Res.LENS_FOCAL_LENGTH]?.let { put("FocalLength", "${(it * 1000).roundToInt()}/1000") }
            put("DateTimeOriginal", java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US).format(java.util.Date()))
        } }
    }

    private fun ColorSpaceTransform.floats() = FloatArray(9) { getElement(it % 3, it / 3).toFloat() }
    private fun light(r: Res): Float {
        val n = r[Res.LENS_APERTURE] ?: 1.8f; val t = (r[Res.SENSOR_EXPOSURE_TIME] ?: 10_000_000L) / 1e9f
        val iso = (r[Res.SENSOR_SENSITIVITY] ?: 100) * (r[Res.CONTROL_POST_RAW_SENSITIVITY_BOOST] ?: 100) / 100f
        return brightness(n.toDouble(), t.toDouble(), iso.toDouble())
    }
}
