package app.silverlab

import java.io.*
import java.nio.ByteBuffer
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/**
 * A recorded clip before it has a look: the camera's light on a log curve, and its sound. [file] holds everything in the order it
 * came, so a crash loses only the last moment. A small text file beside it says how to develop it, and what has been done.
 */
class Negative private constructor(val file: File) {
    private val notes = File(file.path.removeSuffix(".neg") + ".txt")
    private val facts = Properties().apply { if (notes.exists()) notes.inputStream().use(::load) }
    val name get() = file.name.removeSuffix(".neg")

    @Synchronized operator fun get(key: String): String? = facts.getProperty(key)
    @Synchronized fun set(vararg pairs: Pair<String, Any?>) {
        if (gone) return
        for ((k, v) in pairs) if (v == null) facts.remove(k) else facts.setProperty(k, v.toString())
        val next = File(notes.path + ".new"); next.outputStream().use { facts.store(it, null) }; next.renameTo(notes)
    }
    private var gone = false
    @Synchronized fun delete() { gone = true; file.delete(); notes.delete(); known.remove(file) }

    /** One thing that arrived while recording. [time] is in nanoseconds on the camera's clock. */
    class Packet(val kind: Int, val time: Long, val data: ByteArray)

    /** Appends packets. Safe to use from several threads. */
    inner class Writer : Closeable {
        private val out = FileOutputStream(file).channel; private val head = ByteBuffer.allocate(HEAD)
        @Synchronized fun put(kind: Int, time: Long, data: ByteBuffer) {
            if (!out.isOpen) return
            head.clear(); head.put(kind.toByte()).putLong(time).putInt(data.remaining()).flip()
            val both = arrayOf(head, data); while (data.hasRemaining() || head.hasRemaining()) out.write(both)
        }
        @Synchronized override fun close() = out.close()
    }

    /** Reads packets of some [kinds], up to the end or the point where recording was cut off. */
    inner class Reader(private vararg val kinds: Int) : Closeable {
        private val f = RandomAccessFile(file, "r"); private val end = f.length(); private val head = ByteArray(HEAD)
        /** How far through the file this is, from 0 to 1. */
        val progress get() = f.filePointer.toFloat() / end
        fun next(): Packet? { while (true) {
            if (end - f.filePointer < HEAD) return null
            f.readFully(head); val b = ByteBuffer.wrap(head); val kind = b.get().toInt(); val time = b.getLong(); val size = b.getInt()
            if (kind !in SETUP..GRID || size < 0 || size > end - f.filePointer) return null
            if (kind in kinds) return Packet(kind, time, ByteArray(size).also(f::readFully))
            f.seek(f.filePointer + size)
        } }
        override fun close() = f.close()
    }
    fun all(vararg kinds: Int): List<Packet> = Reader(*kinds).use { r -> generateSequence { r.next() }.toList() }

    companion object {
        /** Kinds of packet: the video's setup, a frame that stands alone, any other frame, sound, a frame's exposure, and a tiny picture for metering. */
        const val SETUP = 0; const val KEY = 1; const val FRAME = 2; const val SOUND = 3; const val LIGHT = 4; const val GRID = 5
        private const val HEAD = 13
        private val known = ConcurrentHashMap<File, Negative>()
        fun at(folder: File, name: String) = known.getOrPut(File(folder, "$name.neg")) { Negative(File(folder, "$name.neg")) }
        /** Every negative in [folder], newest first. */
        fun list(folder: File) = folder.list().orEmpty().filter { it.endsWith(".neg") }.sortedDescending().map { at(folder, it.removeSuffix(".neg")) }
    }
}
