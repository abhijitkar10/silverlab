package app.silverlab

import android.content.Context
import android.graphics.*
import android.view.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Shows a photo; double-tap for full size (grain), pinch to zoom, drag to pan, and swipe for the next one. */
class ZoomView(context: Context) : View(context) {
    var photo: Bitmap? = null
        set(v) { val same = field?.let { v != null && it.width == v.width && it.height == v.height } ?: false; field = v; if (!same) reset(); invalidate() }
    /** Hears a sideways swipe while the whole photo is in view: 1 for the next, -1 for the one before. */
    var onSwipe: ((Int) -> Unit)? = null
    private val m = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var scale = 1f; private var fit = 1f; private var x = 0f; private var y = 0f

    private fun reset() {
        val p = photo ?: return; if (width == 0) return
        fit = min(width / p.width.toFloat(), height / p.height.toFloat()); scale = fit; settle()
    }
    private fun settle() {
        val p = photo ?: return
        fun hold(pos: Float, view: Int, size: Float) = if (size <= view) (view - size) / 2 else pos.coerceIn(view - size, 0f)
        x = hold(x, width, p.width * scale); y = hold(y, height, p.height * scale); invalidate()
    }
    private fun zoom(to: Float, cx: Float, cy: Float) {
        val s = to.coerceIn(fit, max(4f, fit)); x = cx - (cx - x) * s / scale; y = cy - (cy - y) * s / scale; scale = s; settle()
    }
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean { zoom(if (scale > fit * 1.05f) fit else 1f, e.x, e.y); return true }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean { x -= dx; y -= dy; settle(); return true }
        override fun onFling(a: MotionEvent?, b: MotionEvent, vx: Float, vy: Float): Boolean { if (scale <= fit * 1.05f && abs(vx) > 2 * abs(vy)) onSwipe?.invoke(if (vx < 0) 1 else -1); return true }
    })
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoom(scale * d.scaleFactor, d.focusX, d.focusY); return true }
    })

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = reset()
    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean { pinch.onTouchEvent(e); if (!pinch.isInProgress) taps.onTouchEvent(e); return true }
    override fun onDraw(c: Canvas) { photo?.let { m.setScale(scale, scale); m.postTranslate(x, y); c.drawBitmap(it, m, paint) } }
}
