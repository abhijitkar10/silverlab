package app.silverlab

import java.nio.ByteBuffer
import kotlin.math.min

/** Undoes the lossless JPEG most phones pack RAW files with (ITU T.81, process 14). It has nothing to do with ordinary JPEG photos. */
internal class Ljpeg private constructor(private val file: ByteBuffer) {
    private var at = 0; private var bits = 0L; private var have = 0
    // A piece of the file at a time, as one photo can be 100 MB.
    private val size = file.remaining(); private val part = ByteArray(min(size, 1 shl 16)); private var base = 0; private var end = 0
    private fun u8(i: Int): Int { if (i < base || i >= end) { base = i; end = min(size, i + part.size); file.position(i); file.get(part, 0, end - i) }; return part[i - base].toInt() and 255 }
    private fun u16(i: Int) = u8(i) shl 8 or u8(i + 1)

    /** Which bit pattern stands for which size of step. Codes up to [FAST] bits are looked up in one go. */
    private inner class Codes(from: Int) {
        val fast = ShortArray(1 shl FAST); val end = IntArray(18) { Int.MAX_VALUE }; val shift = IntArray(17); val sizes: IntArray
        init {
            var code = 0; var k = 0; sizes = IntArray((1..16).sumOf { u8(from + it - 1) }) { u8(from + 16 + it) }
            for (len in 1..16) { shift[len] = k - code
                repeat(u8(from + len - 1)) { if (len <= FAST) for (i in 0 until (1 shl FAST - len)) fast[(code shl FAST - len) + i] = (len shl 8 or sizes[k]).toShort(); code++; k++ }
                end[len] = code shl 16 - len; code = code shl 1 }
        }
    }

    private fun fill() { while (have <= 48) {
        var b = if (at < size) u8(at) else 0
        if (b == 255) { if (at + 1 < size && u8(at + 1) == 0) at += 2 else b = 0 } else at++      // a real marker ends the data: carry on with zeros
        bits = bits shl 8 or b.toLong(); have += 8 } }
    private fun step(c: Codes): Int {
        if (have < 32) fill()
        val v = c.fast[(bits ushr have - FAST).toInt() and (1 shl FAST) - 1].toInt(); val size: Int
        if (v != 0) { have -= v shr 8; size = v and 255 } else { val peek = (bits ushr have - 16).toInt() and 0xffff; var len = FAST + 1; while (peek >= c.end[len]) len++; have -= len; size = c.sizes[(peek shr 16 - len) + c.shift[len]] }
        if (size == 0) return 0; if (size >= 16) return 32768
        have -= size; val x = (bits ushr have).toInt() and (1 shl size) - 1; return if (x < 1 shl size - 1) x - (1 shl size) + 1 else x
    }

    private fun decode(wide: Int, row: (ShortArray) -> Unit) {
        val codes = arrayOfNulls<Codes>(4); var deep = 0; var h = 0; var w = 0; var n = 0; var every = 0; at = 2; val use: Array<Codes>; val guess: Int; val low: Int
        while (true) {
            while (u8(at) != 255 || u8(at + 1) == 255) at++
            val kind = u8(at + 1); at += 2; val size = u16(at)
            when (kind) {
                0xc3 -> { deep = u8(at + 2); h = u16(at + 3); w = u16(at + 5); n = u8(at + 7) }
                0xc4 -> { var p = at + 2; while (p < at + size) { val c = Codes(p + 1); codes[u8(p) and 3] = c; p += 17 + c.sizes.size } }
                0xdd -> every = u16(at + 2)
                0xda -> { val m = u8(at + 2); require(n > 0 && m == n); use = Array(n) { codes[u8(at + 4 + it * 2) shr 4 and 3]!! }; guess = u8(at + 3 + m * 2); low = u8(at + 5 + m * 2) and 15; at += size; break }
                0xc0, 0xc1, 0xc2, 0xd9 -> throw IllegalArgumentException("Not lossless JPEG")
            }
            at += size
        }
        require(deep in 2..16 && low < deep && guess in 1..7 && w * n <= wide * 4 && every % w == 0)
        var last = IntArray(w * n); var now = IntArray(w * n); val out = ShortArray(wide); var o = 0
        for (y in 0 until h) {
            val fresh = y == 0 || every > 0 && y % (every / w) == 0
            if (fresh && y > 0) { have = 0; bits = 0; while (u8(at) != 255 || u8(at + 1) !in 0xd0..0xd7) at++; at += 2 }
            for (x in 0 until w * n) {
                val left = if (x >= n) now[x - n] else 0
                val from = if (fresh) { if (x < n) 1 shl deep - low - 1 else left } else if (x < n) last[x] else when (guess) { 1 -> left; 2 -> last[x]; 3 -> last[x - n]
                    4 -> left + last[x] - last[x - n]; 5 -> left + (last[x] - last[x - n] shr 1); 6 -> last[x] + (left - last[x - n] shr 1); else -> left + last[x] shr 1 }
                val v = from + step(use[if (n == 1) 0 else x % n]) and 0xffff; now[x] = v; out[o++] = (v shl low).toShort()
                if (o == wide) { row(out); o = 0 }
            }
            now = last.also { last = now }
        }
    }

    companion object {
        private const val FAST = 11
        /** Unpacks [file] and hands over [wide] values at a time, always in the same array. */
        fun read(file: ByteBuffer, wide: Int, row: (ShortArray) -> Unit) = Ljpeg(file.slice()).decode(wide, row)
    }
}
