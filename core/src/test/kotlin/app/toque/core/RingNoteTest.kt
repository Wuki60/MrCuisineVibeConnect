package app.toque.core

import app.toque.core.ring.Rgb
import app.toque.core.ring.RingNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** État propre de l'anneau : la note de Toque quand elle se lit, sinon les LED. */
class RingNoteTest {
    @Test fun theNoteWinsOverTheLeds() {
        assertEquals(Rgb(0, 0, 50), RingNote.parse("note 0 0 50\nleds 79 0 0\n"))
    }

    @Test fun withoutANoteTheLedsAreRead() {
        assertEquals(Rgb(0, 0, 45), RingNote.parse("leds 0 0 45\n"))
    }

    /** Coupure de courant juste après l'écriture : la note existe, vide ou tronquée. */
    @Test fun anUnreadableNoteDoesNotHideTheLeds() {
        for (note in listOf("", "0 0", "0 0 x", "\u0000\u0000\u0000"))
            assertEquals("note « $note »", Rgb(0, 0, 50), RingNote.parse("note $note\nleds 0 0 50\n"))
    }

    @Test fun nothingReadableGivesNothing() {
        assertNull(RingNote.parse(""))
        assertNull(RingNote.parse("note \nleds  0 50\n"))
    }

    // ------------------------------------------------------------------ le script, sur de fausses LED

    /** Lance le script sur de fausses LED (0 0 50) ; [note] null : pas de note. [missing] : une LED absente. */
    private fun run(note: String?, missing: String? = null): Pair<Int, Rgb?> {
        assumeTrue("pas de sh ici", File("/bin/sh").canExecute())
        val root = Files.createTempDirectory("toque-ring").toFile()
        try {
            for ((name, value) in listOf("red" to 0, "green" to 0, "blue" to 50)) {
                if (name != missing) File(root, name).apply { mkdirs() }.resolve("brightness").writeText("$value\n")
            }
            val saved = File(root, "saved")
            if (note != null) saved.writeText(note)
            val p = ProcessBuilder("/bin/sh", "-c", RingNote.script(root.path, saved.path)).start()
            p.outputStream.close()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor(20, TimeUnit.SECONDS)
            return p.exitValue() to RingNote.parse(out)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun theScriptReadsTheNoteThenTheLeds() {
        assertEquals(0 to Rgb(0, 0, 40), run("0 0 40\n"))
        assertEquals(0 to Rgb(0, 0, 50), run(null))
        assertEquals(0 to Rgb(0, 0, 50), run(""))
    }

    @Test fun theScriptRefusesAMissingLed() {
        assertEquals(3, run("0 0 40\n", missing = "green").first)
    }
}
