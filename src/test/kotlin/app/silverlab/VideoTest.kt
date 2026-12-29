package app.silverlab

import org.junit.Assert.*
import org.junit.Test

class VideoTest {
    @Test fun clipsAreTheWayUpThePhoneIsHeld() {
        assertEquals(1080 to 1440, Recorder.shape(0)); assertEquals(1440 to 1080, Recorder.shape(90)); assertEquals(1080 to 1440, Recorder.shape(180)); assertEquals(1440 to 1080, Recorder.shape(270))
        // Where the finished picture's top left corner comes from in the phone's own view (x right, y up).
        fun corner(turn: Int) = Recorder.hold(turn).let { it[12] to it[13] }
        assertEquals(0f to 1f, corner(0)); assertEquals(0f to 0f, corner(90)); assertEquals(1f to 0f, corner(180)); assertEquals(1f to 1f, corner(270))
    }

    @Test fun clipsLeaveRoomOnThePhone() {
        assertEquals(700_000_000, Recorder.limit(1_000_000_000)); assertEquals(1, Recorder.limit(0)); assertTrue(Recorder.limit(Long.MAX_VALUE) < 1L shl 32)
    }

    /** The live look must be sent every number it declares, or it would quietly use another film's. */
    @Test fun liveLookGetsEveryNumber() {
        val asked = Regex("uniform \\w+ ([^;]+);").findAll(Look.MATHS).flatMap { it.groupValues[1].split(", ") }.toSet()
        for (film in LOOKS) assertEquals(film.name, asked, Look.numbers(film).keys + listOf("bits", "gain", "unit", "along", "phase", "shake", "at0", "at1", "at2"))
    }
}
