package app.silverlab

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PosesTest {
    private val folder = File("src/main/assets/poses")
    private val all = poses(File(folder, "list.tsv").readText())

    @Test fun everyPoseHasAnOutlineAndAScene() {
        all.forEach { assertTrue(it.file, File(folder, "${it.file}.webp").length() > 500); assertTrue(it.name, it.tip.length in 10..60) }
        assertEquals(all.size, all.map { it.file }.toSet().size)
        assertEquals(all.size + 1, folder.list()!!.size)
        assertEquals(SCENES.map { it.first }.toSet(), all.map { it.scene }.toSet())
        SCENES.forEach { (s, _) -> assertTrue(s, all.count { it.scene == s } >= 4) }
    }

    @Test fun suggestsScenesForWhoIsInView() {
        assertEquals(emptyList<String>(), scenes(0, false).map { it.first })
        assertTrue(scenes(1, false).map { it.first }.containsAll(listOf("Men", "Women")))
        assertEquals(listOf("Couple"), scenes(2, false).map { it.first })
        assertEquals(listOf("Friends", "Family"), scenes(5, false).map { it.first })
        assertEquals(listOf("Selfie"), scenes(2, true).map { it.first })
    }
}
