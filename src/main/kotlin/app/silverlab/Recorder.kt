package app.silverlab

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaRecorder
import android.opengl.*
import android.opengl.EGL14.*
import android.opengl.GLES20.*
import android.os.*
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Takes a camera stream, gives every frame a look on the graphics chip, and records it with sound. Works on its own thread. */
class Recorder(private val context: Context) {
    private val handler = Handler(HandlerThread("video").apply { start() }.looper)
    private var display = EGL_NO_DISPLAY; private var egl = EGL_NO_CONTEXT; private lateinit var config: EGLConfig
    private lateinit var idle: EGLSurface; private var target: EGLSurface? = null
    private lateinit var texture: SurfaceTexture; private var input: Surface? = null
    private var program = 0; private val names = IntArray(2); private val places = HashMap<String, Int>()
    private val corners = ByteBuffer.allocateDirect(24).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f)); position(0) }

    private class Clip(val file: ParcelFileDescriptor, val turn: Int, val fps: Int, val rate: Int?, val done: (Boolean, Boolean) -> Unit)
    private var next: Clip? = null; private var clip: Clip? = null; private var media: MediaRecorder? = null
    private var now = 1f; private var shown: Look.Recipe? = null
    @Volatile var recipe: Look.Recipe? = null
    @Volatile var gain = 1f

    /** Hands [ready] the surface the camera should fill, on the video thread. Null if this phone's graphics can't do it. */
    fun open(ready: (Surface?) -> Unit) = handler.post { ready(input ?: runCatching(::prepare).onFailure { Log.w("Silverlab", "No video", it) }.getOrNull()) }

    private fun prepare(): Surface {
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY); val v = IntArray(2); eglInitialize(display, v, 0, v, 1)
        val found = arrayOfNulls<EGLConfig>(1); val bits = intArrayOf(EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT, EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL_NONE)
        eglChooseConfig(display, bits, 0, found, 0, 1, v, 0); config = found[0]!!
        egl = eglCreateContext(display, config, EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE), 0)
        idle = eglCreatePbufferSurface(display, config, intArrayOf(EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE), 0)
        eglMakeCurrent(display, idle, idle, egl)
        program = glCreateProgram()
        for ((type, text) in listOf(GL_VERTEX_SHADER to "attribute vec2 at; void main() { gl_Position = vec4(at, 0.0, 1.0); }", GL_FRAGMENT_SHADER to
            "#extension GL_OES_EGL_image_external : require\nprecision highp float;\nuniform samplerExternalOES camera; uniform sampler2D grains; uniform mat4 place; uniform vec2 size;\n" +
            "vec3 cam(vec2 p) { return texture2D(camera, (place * vec4(p / size, 0.0, 1.0)).xy).rgb; }\nvec3 speck(vec2 p) { return texture2D(grains, (floor(p) + 0.5) / ${Look.TILE}.0).rgb; }\n" + Look.MATHS +
            "\nvoid main() { gl_FragColor = vec4(look(vec2(gl_FragCoord.x, size.y - gl_FragCoord.y)), 1.0); }")) {
            val s = glCreateShader(type); glShaderSource(s, text); glCompileShader(s)
            glGetShaderiv(s, GL_COMPILE_STATUS, v, 0); check(v[0] != 0) { glGetShaderInfoLog(s) }
            glAttachShader(program, s)
        }
        glBindAttribLocation(program, 0, "at"); glLinkProgram(program); glGetProgramiv(program, GL_LINK_STATUS, v, 0); check(v[0] != 0) { glGetProgramInfoLog(program) }
        glUseProgram(program); glUniform1i(at("grains"), 1); glUniform1i(at("camera"), 0)
        glGenTextures(2, names, 0)
        glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, names[1]); for (p in listOf(GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER)) glTexParameteri(GL_TEXTURE_2D, p, GL_NEAREST)
        glActiveTexture(GL_TEXTURE0); glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, corners)
        texture = SurfaceTexture(names[0]).apply { setDefaultBufferSize(Look.WIDTH, Look.HEIGHT); setOnFrameAvailableListener({ frame() }, handler) }
        return Surface(texture).also { input = it }
    }
    private fun at(name: String) = places.getOrPut(name) { glGetUniformLocation(program, name) }
    private fun set(name: String, v: FloatArray) = when (v.size) { 1 -> glUniform1f(at(name), v[0]); 2 -> glUniform2fv(at(name), 1, v, 0); else -> glUniform3fv(at(name), 1, v, 0) }

    private fun frame() {
        next?.let { next = null; begin(it) }
        val out = target ?: idle; val r = recipe
        eglMakeCurrent(display, out, out, egl); texture.updateTexImage()
        val c = clip; if (c == null || r == null) return
        if (r !== shown) { r.numbers.forEach(::set); glActiveTexture(GL_TEXTURE1); GLUtils.texImage2D(GL_TEXTURE_2D, 0, r.grain, 0); glActiveTexture(GL_TEXTURE0); shown = r }
        val (w, h) = shape(c.turn); val camera = FloatArray(16); val whole = FloatArray(16); texture.getTransformMatrix(camera); Matrix.multiplyMM(whole, 0, camera, 0, hold(c.turn), 0)
        glViewport(0, 0, w, h); glUniformMatrix4fv(at("place"), 1, false, whole, 0); set("size", floatArrayOf(w.toFloat(), h.toFloat())); set("along", Look.along(0)); set("unit", floatArrayOf(1f))
        now += (gain - now) * .1f; set("gain", floatArrayOf(now)); Look.moment(r.film).forEach(::set)       // eased, so brightness never jumps
        glDrawArrays(GL_TRIANGLES, 0, 3)
        EGLExt.eglPresentationTimeANDROID(display, out, texture.timestamp); eglSwapBuffers(display, out)
    }

    /** Records to [file] from the next frame. [turn] is how the phone is held and [rate] the sound's samples a second, or null for none. [done] says whether the clip is any good, and whether it stopped at its size limit. */
    fun start(file: ParcelFileDescriptor, turn: Int, fps: Int, rate: Int?, done: (Boolean, Boolean) -> Unit) = handler.post { next = Clip(file, turn, fps, rate, done) }

    private fun begin(c: Clip) {
        clip = c; now = gain; val (w, h) = shape(c.turn); val m = MediaRecorder(context); media = m
        try {
            if (c.rate != null) m.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            m.setVideoSource(MediaRecorder.VideoSource.SURFACE); m.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            m.setVideoEncoder(MediaRecorder.VideoEncoder.H264); m.setVideoSize(w, h); m.setVideoFrameRate(c.fps); m.setVideoEncodingBitRate(20_000_000)
            if (c.rate != null) { m.setAudioEncoder(MediaRecorder.AudioEncoder.AAC); m.setAudioChannels(2); m.setAudioSamplingRate(c.rate); m.setAudioEncodingBitRate(192_000) }
            m.setMaxFileSize(room())
            m.setOnInfoListener { _, what, _ -> if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) finish(full = true) }
            m.setOnErrorListener { _, what, extra -> Log.w("Silverlab", "Recorder error $what $extra"); stop() }
            m.setOutputFile(c.file.fileDescriptor); m.prepare()
            target = eglCreateWindowSurface(display, config, m.surface, intArrayOf(EGL_NONE), 0); m.start()
        } catch (e: Exception) { Log.w("Silverlab", "Couldn't record", e); finish() }
    }

    fun stop() = handler.post { finish() }
    private fun finish(full: Boolean = false) {
        val c = clip ?: next ?: return; clip = null; next = null
        target?.let { eglMakeCurrent(display, idle, idle, egl); eglDestroySurface(display, it) }; target = null
        val good = runCatching { media!!.stop() }.isSuccess          // throws if not a single frame was recorded
        media?.release(); media = null; c.file.close(); c.done(good, full)
    }

    companion object {
        /** Width and height of a clip, for how the phone is held. */
        fun shape(turn: Int) = if (turn % 180 == 0) Look.HEIGHT to Look.WIDTH else Look.WIDTH to Look.HEIGHT
        /** Turns places in the finished picture (y down) into places in the upright phone's view (y up), as an OpenGL matrix. */
        fun hold(turn: Int) = when (turn) { 90 -> floatArrayOf(0f, 1f, 1f, 0f, 0f, 0f); 180 -> floatArrayOf(-1f, 0f, 0f, 1f, 1f, 0f); 270 -> floatArrayOf(0f, -1f, -1f, 0f, 1f, 1f); else -> floatArrayOf(1f, 0f, 0f, -1f, 0f, 1f) }
            .let { floatArrayOf(it[0], it[1], 0f, 0f, it[2], it[3], 0f, 0f, 0f, 0f, 1f, 0f, it[4], it[5], 0f, 1f) }
        /** Biggest clip in bytes: leaves the phone 300 MB, and MP4 files can't pass 4 GB. */
        fun limit(free: Long) = (free - 300_000_000).coerceIn(1, 3_900_000_000)
        /** [limit] for the space there is now. */
        fun room() = limit(StatFs(Environment.getExternalStorageDirectory().path).availableBytes)
    }
}
