package app.silverlab

import android.graphics.PixelFormat
import android.opengl.*
import android.opengl.EGL14.*
import android.opengl.GLES30.*
import android.view.Surface
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.*

/** What the camera was doing for one frame. */
class Sight(
    /** When it started, in nanoseconds on the camera's clock. */
    val time: Long,
    /** Seconds times ISO: how much light the sensor gathered. */
    val light: Float,
    /** How bright the scene is. */
    val ev: Float,
    /** Noise in one sensor pixel: its variance is [shot] x light + [read], where 1 is full. */
    val shot: Float, val read: Float,
    /** The sensor's own numbers, for a RAW frame: black for each place in the mosaic, white, and the order of its colours. */
    val black: FloatArray = FloatArray(4), val white: Float = 1023f, val cfa: Int = 0,
    /** Null if the phone has already worked out the colours. */
    val eye: Eye? = null,
    /** What evens out the lens's dark corners, if the RAW still has them. */
    val shade: Shade? = null,
    /** What the phone took for grey, as [Eye.shot]. */
    val grey: FloatArray? = null,
)

/** The log curve a negative is stored on. It spreads the numbers evenly over the stops, and keeps a little below black so noise still averages out. */
object Curve {
    private const val K = 255f; private const val FLOOR = .008f; private val TOP = log2(1 + K * (1 + FLOOR)) / .9f       // room at the top, as some decoders overshoot bright colours
    fun code(x: Float) = log2(1 + K * max(0f, x + FLOOR)) / TOP
    fun light(y: Float) = (2f.pow(y * TOP) - 1) / K - FLOOR
    val GLSL = """
        vec3 code(vec3 x) { return log2(1.0 + $K * max(x + $FLOOR, 0.0)) / $TOP; }
        vec3 light0(vec3 y) { return (exp2(y * $TOP) - 1.0) / $K - $FLOOR; }
        vec3 srgb(vec3 x) { return mix(x * 12.92, 1.055 * pow(max(x, vec3(1e-6)), vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), x)); }
        vec3 linear(vec3 c) { return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c)); }
    """
    /** The codes in a 48 x 36 picture that [Chip.grid] made. */
    fun codes(b: ByteBuffer) = b.order(ByteOrder.nativeOrder()).asIntBuffer().let { v -> FloatArray(48 * 36 * 3) { (v[it / 3] ushr it % 3 * 10 and 1023) / 1023f } }
    fun read(b: ByteBuffer) = codes(b).also { for (i in it.indices) it[i] = light(it[i]) }
}

/**
 * Twelve known colours, stored as the first frame of every negative. Phones don't all agree on how video turns into colour and back, so
 * whatever happened to these is undone for the whole clip.
 */
object Chart {
    val SPOTS = Array(12) { i -> if (i < 8) FloatArray(3) { c -> if (i shr c and 1 == 1) .75f else .25f } else FloatArray(3) { .1f + .25f * (i - 8) } }
    /** The change, as a 3 x 3 matrix and three offsets, that best turns the colours [seen] back into the ones they were. No change if that would be a wild one. */
    fun mend(seen: Array<FloatArray>): FloatArray {
        val none = FloatArray(12) { if (it < 9 && it % 4 == 0) 1f else 0f }; val out = FloatArray(12)
        for (c in 0..2) {
            val m = Array(4) { DoubleArray(5) }        // least squares, solved by elimination
            for ((i, s) in seen.withIndex()) { val v = doubleArrayOf(s[0].toDouble(), s[1].toDouble(), s[2].toDouble(), 1.0, SPOTS[i][c].toDouble()); for (y in 0..3) for (x in 0..4) m[y][x] += v[y] * v[x] }
            for (k in 0..3) { val p = (k..3).maxBy { abs(m[it][k]) }; m[k] = m[p].also { m[p] = m[k] }; if (abs(m[k][k]) < 1e-9) return none
                for (y in 0..3) if (y != k) { val f = m[y][k] / m[k][k]; for (x in k..4) m[y][x] -= f * m[k][x] } }
            for (k in 0..2) out[c * 3 + k] = (m[k][4] / m[k][k]).toFloat(); out[9 + c] = (m[3][4] / m[3][3]).toFloat()
        }
        return if (out.indices.all { abs(out[it] - none[it]) < .4f }) out else none
    }
    /** The colours in a [Chip.grid] of the chart, from the middle of each spot. */
    fun read(codes: FloatArray) = Array(12) { i -> FloatArray(3) { c -> var v = 0f; for (y in 3..8) for (x in 3..8) v += codes[((i / 4 * 12 + y) * 48 + i % 4 * 12 + x) * 3 + c]; v / 36 } }
}

/**
 * Every step of a moving picture, drawn by the graphics chip: sensor to negative, negative to scene, scene to look. The viewfinder, recording and
 * developing all use these, so they can't disagree. Belongs to the thread that makes it. [deep] asks for surfaces with 10 bits a colour.
 */
class Chip(deep: Boolean) : Closeable {
    private val display = eglGetDisplay(EGL_DEFAULT_DISPLAY); private val config: EGLConfig; private val egl: EGLContext; private val idle: EGLSurface
    /** Whether surfaces really have 10 bits a colour. */
    val ten: Boolean

    /** A picture kept on the chip, 10 bits a colour. Its first row is the top. */
    class Sheet(val w: Int, val h: Int, val texture: Int, val frame: Int)
    /** A surface that something else shows or records. */
    class Window(val w: Int, val h: Int, val egl: EGLSurface)

    init {
        val v = IntArray(2); eglInitialize(display, v, 0, v, 1); val all = arrayOfNulls<EGLConfig>(128)
        // Asking for a number of bits also finds bigger and stranger kinds, so check for the exact one.
        fun find(bits: Int, alpha: Int): EGLConfig? {
            eglChooseConfig(display, intArrayOf(EGL_RED_SIZE, bits, EGL_GREEN_SIZE, bits, EGL_BLUE_SIZE, bits, EGL_ALPHA_SIZE, alpha, EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL_SURFACE_TYPE, EGL_WINDOW_BIT or EGL_PBUFFER_BIT, EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL_NONE), 0, all, 0, all.size, v, 0)
            fun of(c: EGLConfig, what: Int) = IntArray(1).also { eglGetConfigAttrib(display, c, what, it, 0) }[0]
            return all.take(v[0]).find { it != null && of(it, EGL_RED_SIZE) == bits && of(it, EGL_ALPHA_SIZE) == alpha && of(it, EGL_NATIVE_VISUAL_ID) == if (bits == 10) PixelFormat.RGBA_1010102 else PixelFormat.RGBA_8888 }
        }
        val best = if (deep) find(10, 2) else null; ten = best != null; config = checkNotNull(best ?: find(8, 8)) { "No surfaces to draw on" }
        egl = eglCreateContext(display, config, EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE), 0)
        idle = eglCreatePbufferSurface(display, config, intArrayOf(EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE), 0); rest()
    }
    private fun rest() = check(eglMakeCurrent(display, idle, idle, egl)) { "Graphics error ${eglGetError()}" }

    fun window(s: Surface, w: Int, h: Int) = Window(w, h, eglCreateWindowSurface(display, config, s, intArrayOf(EGL_NONE), 0).also { check(it != EGL_NO_SURFACE) { "Graphics error ${eglGetError()}" } })
    fun drop(w: Window) { rest(); eglDestroySurface(display, w.egl) }
    /** Draws on [w] and hands it over. False if whatever was showing it has gone. With [all], waits until the last picture has been taken, so none is lost, and otherwise a new one may replace it. */
    fun show(w: Window, time: Long, all: Boolean = false, draw: () -> Unit): Boolean {
        if (!eglMakeCurrent(display, w.egl, w.egl, egl)) { rest(); return false }
        eglSwapInterval(display, if (all) 1 else 0)          // never wait for the screen
        glBindFramebuffer(GL_FRAMEBUFFER, 0); draw(); EGLExt.eglPresentationTimeANDROID(display, w.egl, time); return eglSwapBuffers(display, w.egl).also { rest() }
    }

    private fun texture(kind: Int, filter: Int): Int { val t = IntArray(1); glGenTextures(1, t, 0); glBindTexture(kind, t[0])
        for (p in listOf(GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER)) glTexParameteri(kind, p, filter)
        for (p in listOf(GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T)) glTexParameteri(kind, p, GL_CLAMP_TO_EDGE); return t[0] }
    fun sheet(w: Int, h: Int, deep: Boolean = true): Sheet {
        glActiveTexture(GL_TEXTURE0); val t = texture(GL_TEXTURE_2D, GL_LINEAR); glTexStorage2D(GL_TEXTURE_2D, 1, if (deep) GL_RGB10_A2 else GL_RGBA8, w, h)
        val f = IntArray(1); glGenFramebuffers(1, f, 0); glBindFramebuffer(GL_FRAMEBUFFER, f[0]); glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, t, 0)
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) { "No room for a ${w}x$h picture" }
        return Sheet(w, h, t, f[0])
    }
    fun drop(s: Sheet) { glDeleteTextures(1, intArrayOf(s.texture), 0); glDeleteFramebuffers(1, intArrayOf(s.frame), 0) }
    /** A texture for a camera or decoder to fill. */
    val outside by lazy { glActiveTexture(GL_TEXTURE0); texture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL_LINEAR) }

    private inner class Step(text: String, external: Boolean = false) {
        private val id = glCreateProgram(); private val places = HashMap<String, Int>()
        init {
            val v = IntArray(1)
            for ((type, body) in listOf(GL_VERTEX_SHADER to "#version 300 es\nvoid main() { gl_Position = vec4(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0, 0.0, 1.0); }", GL_FRAGMENT_SHADER to
                "#version 300 es\n" + (if (external) "#extension GL_OES_EGL_image_external_essl3 : require\n" else "") + "precision highp float; precision highp int; precision highp sampler2D; precision highp usampler2D;\n" + Curve.GLSL + "out vec4 ink;\n" + text)) {
                val s = glCreateShader(type); glShaderSource(s, body); glCompileShader(s); glGetShaderiv(s, GL_COMPILE_STATUS, v, 0); check(v[0] != 0) { glGetShaderInfoLog(s) }; glAttachShader(id, s)
            }
            glLinkProgram(id); glGetProgramiv(id, GL_LINK_STATUS, v, 0); check(v[0] != 0) { glGetProgramInfoLog(id) }
        }
        fun use() = apply { glUseProgram(id) }
        private fun at(name: String) = places.getOrPut(name) { glGetUniformLocation(id, name) }
        operator fun set(name: String, v: Int) = glUniform1i(at(name), v)
        operator fun set(name: String, v: Float) = glUniform1f(at(name), v)
        operator fun set(name: String, v: FloatArray) = when (v.size) { 1 -> glUniform1f(at(name), v[0]); 2 -> glUniform2fv(at(name), 1, v, 0); 3 -> glUniform3fv(at(name), 1, v, 0); 4 -> glUniform4fv(at(name), 1, v, 0)
            9 -> glUniformMatrix3fv(at(name), 1, true, v, 0); else -> glUniformMatrix4fv(at(name), 1, false, v, 0) }
        fun draw(w: Int, h: Int) { glViewport(0, 0, w, h); glDrawArrays(GL_TRIANGLES, 0, 3) }
        fun draw(to: Sheet) { glBindFramebuffer(GL_FRAMEBUFFER, to.frame); draw(to.w, to.h); glBindFramebuffer(GL_FRAMEBUFFER, 0) }
    }
    private fun bind(unit: Int, t: Int, kind: Int = GL_TEXTURE_2D) { glActiveTexture(GL_TEXTURE0 + unit); glBindTexture(kind, t) }

    // ---- Sensor to negative ----

    private val expose by lazy { Step("""
        uniform usampler2D raw;                              // each point is two sensor pixels side by side
        uniform vec2 from, span;                             // the first 2x2 cell used, and how many cells make a point
        uniform vec4 black, red, green, blue; uniform float white; uniform vec3 lift;
        uniform sampler2D shade; uniform vec4 at;            // as Shade, or all 0 without one
        vec3 cell(ivec2 c, vec4 up) {
            vec4 v = (vec4(texelFetch(raw, ivec2(c.x, c.y * 2), 0).rg, texelFetch(raw, ivec2(c.x, c.y * 2 + 1), 0).rg) - black) / (white - black);
            if (at.z > 0.0) v = min(v * up, 1.0);
            return vec3(dot(v, red), dot(v, green), dot(v, blue));
        }
        void main() {
            vec2 a = from + floor(gl_FragCoord.xy) * span, b = a + span; ivec2 c0 = ivec2(floor(a)), c1 = ivec2(ceil(b)); vec3 sum = vec3(0.0);
            vec4 up = texture(shade, (at.xy + at.zw * (a + b - 0.5) + 0.5) / vec2(textureSize(shade, 0)));       // changes too slowly to matter inside a point
            for (int y = c0.y; y < c1.y; y++) for (int x = c0.x; x < c1.x; x++) { vec2 k = min(b, vec2(x + 1, y + 1)) - max(a, vec2(x, y)); sum += k.x * k.y * cell(ivec2(x, y), up); }
            sum /= span.x * span.y;
            // Phones that cut noise off at black leave deep shadows too bright by up to .4 of the noise.
            vec3 s = max(lift, vec3(1e-6)); sum -= 0.4 * lift * exp(-2.2 * max(sum / s - 0.4, 0.0));
            ink = vec4(code(sum), 1.0);
        }""") }
    private var plate = 0; private var plateW = 0; private var plateH = 0; private var crate = 0; private var crateSize = 0; private val veil by lazy { glActiveTexture(GL_TEXTURE3); texture(GL_TEXTURE_2D, GL_LINEAR) }
    /** Takes black off a RAW frame, joins each 2x2 mosaic cell into one point, shrinks that to fit [to], and stores it on the log curve. Nothing else. */
    fun expose(data: ByteBuffer, stride: Int, w: Int, h: Int, s: Sight, to: Sheet) {
        check(stride % 4 == 0) { "Rows of $stride bytes" }
        if (plateW != w || plateH != h) { if (plate != 0) glDeleteTextures(1, intArrayOf(plate), 0); glActiveTexture(GL_TEXTURE0); plate = texture(GL_TEXTURE_2D, GL_NEAREST); plateW = 0; glGetError()
            glTexStorage2D(GL_TEXTURE_2D, 1, GL_RG16UI, w / 2, h); check(glGetError() == GL_NO_ERROR) { "A ${w}x$h frame is too big" }; plateW = w; plateH = h }
        // Copied to the chip's own memory first, so the driver can fetch it while we carry on.
        val size = min(data.remaining(), stride * h); if (crate == 0) { val b = IntArray(1); glGenBuffers(1, b, 0); crate = b[0] }
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, crate); if (crateSize != size) { glBufferData(GL_PIXEL_UNPACK_BUFFER, size, null, GL_STREAM_DRAW); crateSize = size }
        try {
            (glMapBufferRange(GL_PIXEL_UNPACK_BUFFER, 0, size, GL_MAP_WRITE_BIT or GL_MAP_INVALIDATE_BUFFER_BIT) as ByteBuffer).put(data.duplicate().limit(data.position() + size) as ByteBuffer); glUnmapBuffer(GL_PIXEL_UNPACK_BUFFER)
            bind(0, plate); glPixelStorei(GL_UNPACK_ROW_LENGTH, stride / 4); glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w / 2, h, GL_RG_INTEGER, GL_UNSIGNED_SHORT, null)
        } finally { glPixelStorei(GL_UNPACK_ROW_LENGTH, 0); glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0) }
        val p = expose.use(); val k = span(w, h, to.w, to.h); val order = RawFrame.MOSAIC[s.cfa]
        p["raw"] = 0; p["span"] = floatArrayOf(k, k); p["from"] = floatArrayOf((w / 2 - to.w * k) / 2, (h / 2 - to.h * k) / 2); p["black"] = s.black; p["white"] = s.white
        listOf("red", "green", "blue").forEachIndexed { c, name -> p[name] = FloatArray(4) { if (order[it] == c) (if (c == 1) .5f else 1f) else 0f } }
        p["lift"] = FloatArray(3) { if (s.black[order.indexOf(it)] > 0) 0f else sqrt(s.read) }
        bind(3, veil); s.shade?.let { glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA16F, it.over, it.down, 0, GL_RGBA, GL_FLOAT, FloatBuffer.wrap(it.gains)) }; p["shade"] = 3; p["at"] = s.shade?.at ?: FloatArray(4); p.draw(to)
    }

    private val receive by lazy { Step("""
        uniform samplerExternalOES film; uniform mat4 place; uniform vec2 size; uniform float phone; uniform mat3 mend; uniform vec3 shift;
        void main() { vec3 c = texture(film, (place * vec4(gl_FragCoord.xy / size, 0.0, 1.0)).xy).rgb; ink = vec4(phone > 0.0 ? code(pow(linear(c), vec3(phone))) : mend * c + shift, 1.0); }""", external = true) }
    /**
     * Copies a frame from [outside]: a stored negative, or if [phone] is above 0 the phone's own processed picture, which is put back on the log curve. Below 1, [phone] also takes out
     * some of the contrast the phone added. [place] is where each point comes from.
     */
    fun receive(place: FloatArray, phone: Float, to: Sheet) {
        val p = receive.use(); bind(0, outside, GLES11Ext.GL_TEXTURE_EXTERNAL_OES); p["film"] = 0; p["place"] = place; p["size"] = floatArrayOf(to.w.toFloat(), to.h.toFloat()); p["phone"] = phone
        p["mend"] = mend.copyOf(9); p["shift"] = mend.copyOfRange(9, 12); p.draw(to)
    }
    /** What to do to a stored negative's colours, from [Chart.mend]. */
    private var mend = FloatArray(12) { if (it < 9 && it % 4 == 0) 1f else 0f }
    /** Measures the chart at the start of a negative, just received from [place], for all the frames after it. */
    fun check(place: FloatArray, on: Sheet) { receive(place, 0f, on); grid(on, Sight(0, 1f, 0f, 0f, 0f)); collect()?.let { (b, _) -> mend = Chart.mend(Chart.read(Curve.codes(b))) } }
    /** Fills the window being shown with [Chart]. */
    fun chart(w: Int, h: Int) { glEnable(GL_SCISSOR_TEST); Chart.SPOTS.forEachIndexed { i, c -> glScissor(i % 4 * w / 4, (2 - i / 4) * h / 3, w / 4, h / 3); glClearColor(c[0], c[1], c[2], 1f); glClear(GL_COLOR_BUFFER_BIT) }; glDisable(GL_SCISSOR_TEST) }

    private val copy by lazy { Step("uniform sampler2D neg; uniform float top; void main() { ink = vec4(texelFetch(neg, ivec2(gl_FragCoord.x, top - gl_FragCoord.y), 0).rgb, 1.0); }") }
    /** Puts a sheet on the window being shown, as it is. */
    fun copy(from: Sheet) { val p = copy.use(); bind(0, from.texture); p["neg"] = 0; p["top"] = from.h.toFloat(); p.draw(from.w, from.h) }

    // ---- Negative to scene ----

    private val settle by lazy { Step("""
        uniform sampler2D now, before; uniform float ratio, shot, read;
        void main() {
            ivec2 p = ivec2(gl_FragCoord.xy), top = textureSize(now, 0) - 1; vec3 d = vec3(0.0);
            for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) { ivec2 q = clamp(p + ivec2(x, y), ivec2(0), top); d += light0(texelFetch(now, q, 0).rgb) - ratio * light0(texelFetch(before, q, 0).rgb); }
            vec3 a = light0(texelFetch(now, p, 0).rgb), noise = (shot * max(a, 0.0) + read) / 9.0 * 1.2;
            float moved = dot(d * d / 81.0 / noise, vec3(1.0 / 3.0));                 // about 1 where only noise changed
            ink = vec4(code(mix(a, ratio * light0(texelFetch(before, p, 0).rgb), 0.8 * exp(-0.5 * max(moved - 2.0, 0.0)))), 1.0);
        }""") }
    /** Averages a frame with the ones before it wherever nothing moved. [ratio] is how much more light it gathered than the last. ponytail: doesn't follow a moving camera, so pans keep their noise. */
    fun settle(now: Sheet, before: Sheet, ratio: Float, shot: Float, read: Float, to: Sheet) {
        val p = settle.use(); bind(0, now.texture); bind(2, before.texture); p["now"] = 0; p["before"] = 2; p["ratio"] = ratio; p["shot"] = shot; p["read"] = read; p.draw(to)
    }

    private val scene by lazy { Step("""
        uniform sampler2D neg; uniform mat4 place; uniform vec2 size; uniform vec3 gains, ease; uniform mat3 colours;
        void main() {
            vec2 p = gl_FragCoord.xy / size - 0.5; float r = length(p * size) / (0.5 * length(size));
            if (ease.x > 0.0 && r > 1e-4) p *= tan(ease.y * atan(r * ease.x)) / ease.z / r;             // as Look.bend
            vec3 c = min(light0(texture(neg, (place * vec4(p + 0.5, 0.0, 1.0)).xy).rgb) * gains, 1.0);
            ink = vec4(srgb(clamp(colours * c, 0.0, 1.0)), 1.0);
        }""") }
    /** Prints a negative upright in true colours: white-balanced, linear Rec.2020, stored on the sRGB curve. [ease] is from [Look.ease]. */
    fun scene(neg: Sheet, place: FloatArray, gains: FloatArray, colours: FloatArray, ease: FloatArray?, to: Sheet) {
        val p = scene.use(); bind(0, neg.texture); p["neg"] = 0; p["place"] = place; p["size"] = floatArrayOf(to.w.toFloat(), to.h.toFloat()); p["gains"] = gains; p["colours"] = colours; p["ease"] = ease ?: FloatArray(3); p.draw(to)
    }

    // ---- Scene to look ----

    private val look by lazy { Step("uniform sampler2D view, grains; uniform vec2 size; uniform float up;\nvec3 cam(vec2 p) { return texture(view, p / size).rgb; }\nvec3 speck(vec2 p) { return texelFetch(grains, ivec2(mod(floor(p), ${Look.TILE}.0)), 0).rgb; }\n" + Look.MATHS +
        "\nvoid main() { ink = vec4(look(vec2(gl_FragCoord.x, up > 0.5 ? size.y - gl_FragCoord.y : gl_FragCoord.y)), 1.0); }") }
    private var worn: Look.Recipe? = null; private val grains by lazy { glActiveTexture(GL_TEXTURE1); texture(GL_TEXTURE_2D, GL_NEAREST) }
    /** Gives a scene its look, on [to] or else the window being shown. [along] is which way is right and [seconds] the time in the clip. */
    fun look(view: Sheet, r: Look.Recipe, gain: Float, along: FloatArray, seconds: Float, to: Sheet? = null) {
        val p = look.use(); bind(1, grains)
        if (r !== worn) { r.numbers.forEach { (k, v) -> p[k] = v }; GLUtils.texImage2D(GL_TEXTURE_2D, 0, r.grain, 0); worn = r }
        bind(0, view.texture); p["view"] = 0; p["grains"] = 1; p["size"] = floatArrayOf(view.w.toFloat(), view.h.toFloat()); p["unit"] = max(view.w, view.h).toFloat() / Look.WIDTH
        p["gain"] = gain; p["along"] = along; Look.moment(r.film, seconds).forEach { (k, v) -> p[k] = v }; p["up"] = if (to == null) 1f else 0f
        if (to != null) p.draw(to) else p.draw(view.w, view.h)
    }

    // ---- Measuring ----

    private val shrink by lazy { Step("""
        uniform sampler2D neg;
        void main() { vec3 sum = vec3(0.0); for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) sum += light0(texture(neg, (floor(gl_FragCoord.xy) + (vec2(x, y) + 0.5) / 8.0) / vec2(48.0, 36.0)).rgb); ink = vec4(code(sum / 64.0), 1.0); }""") }
    private val tiny by lazy { sheet(48, 36) }; private var bucket = 0; private var of: Sight? = null
    /** Starts reading a 48 x 36 copy of a negative. It takes a few frames to arrive, without holding anything up. */
    fun grid(neg: Sheet, s: Sight) {
        val to = tiny; val p = shrink.use(); bind(0, neg.texture); p["neg"] = 0; p.draw(to)
        if (bucket == 0) { val b = IntArray(1); glGenBuffers(1, b, 0); bucket = b[0]; glBindBuffer(GL_PIXEL_PACK_BUFFER, bucket); glBufferData(GL_PIXEL_PACK_BUFFER, 48 * 36 * 4, null, GL_STREAM_READ) }
        glBindFramebuffer(GL_FRAMEBUFFER, to.frame); glBindBuffer(GL_PIXEL_PACK_BUFFER, bucket); glReadPixels(0, 0, 48, 36, GL_RGBA, GL_UNSIGNED_INT_2_10_10_10_REV, 0)
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0); glBindFramebuffer(GL_FRAMEBUFFER, 0); of = s
    }
    /** The last [grid] asked for, and the frame it is of. */
    fun collect(): Pair<ByteBuffer, Sight>? {
        val s = of ?: return null; of = null; glBindBuffer(GL_PIXEL_PACK_BUFFER, bucket)
        val b = glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, 48 * 36 * 4, GL_MAP_READ_BIT) as ByteBuffer?; val copy = b?.let { ByteBuffer.allocate(48 * 36 * 4).order(ByteOrder.nativeOrder()).put(it).flip() as ByteBuffer }
        glUnmapBuffer(GL_PIXEL_PACK_BUFFER); glBindBuffer(GL_PIXEL_PACK_BUFFER, 0); return copy?.let { it to s }
    }
    /** An 8-bit sheet's pixels, as Android's bitmaps want them. */
    fun pixels(s: Sheet): ByteBuffer = ByteBuffer.allocateDirect(s.w * s.h * 4).order(ByteOrder.nativeOrder()).also { glBindFramebuffer(GL_FRAMEBUFFER, s.frame); glReadPixels(0, 0, s.w, s.h, GL_RGBA, GL_UNSIGNED_BYTE, it); glBindFramebuffer(GL_FRAMEBUFFER, 0) }

    override fun close() { eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT); eglDestroySurface(display, idle); eglDestroyContext(display, egl); eglReleaseThread() }

    companion object {
        /** How many 2x2 cells of a [w] x [h] sensor make one point of a [tw] x [th] picture. Nearly one is taken as one, which crops a little but blurs nothing. */
        fun span(w: Int, h: Int, tw: Int, th: Int) = min(w / 2f / tw, h / 2f / th).let { if (it < 1.05f && it >= 1f) 1f else it }
    }
}
