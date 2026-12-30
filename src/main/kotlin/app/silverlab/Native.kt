package app.silverlab

import java.nio.ByteBuffer

/** The parts written in C++ (src/main/cpp): the loops that touch every pixel, for speed, and JPEG XL. */
internal object Native {
    /** False in tests on a computer, where the same loops run in Kotlin. */
    @JvmField var ready = runCatching { System.loadLibrary("silverlab") }.isSuccess

    external fun rows(data: ShortArray, w: Int, h: Int, y0: Int, y1: Int, mosaic: IntArray, zero: FloatArray, black: FloatArray, scale: FloatArray, m: FloatArray, out: FloatArray)
    external fun blur(src: FloatArray, out: FloatArray, w: Int, h: Int, k: FloatArray, across: Boolean, y0: Int, y1: Int)
    external fun film(rgb: FloatArray, out: IntArray, w: Int, h: Int, y0: Int, y1: Int, n: Int, clip: Float, maps: Array<FloatArray?>, tables: Array<FloatArray>, codes: IntArray, at: IntArray, p: FloatArray)

    external fun unpack(file: ByteBuffer, size: Int, w: Int, h: Int, n: Int): ByteBuffer?
    external fun free(out: ByteBuffer)
}
