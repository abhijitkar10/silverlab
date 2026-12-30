package app.silverlab

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Undoes JPEG XL, which newer phones pack their RAW files with. */
internal object Jxl {
    /** Unpacks [file], a picture of [w] x [h] pixels with [n] values each, and hands over a row at a time, always in the same array. */
    fun read(file: ByteBuffer, w: Int, h: Int, n: Int, row: (ShortArray) -> Unit) {
        val part = file.slice(); val out = requireNotNull(Native.unpack(part, part.remaining(), w, h, n)) { "Not a JPEG XL picture of this size" }
        try { val values = out.order(ByteOrder.nativeOrder()).asShortBuffer(); val line = ShortArray(w * n); repeat(h) { values.get(line); row(line) } } finally { Native.free(out) }
    }
}
