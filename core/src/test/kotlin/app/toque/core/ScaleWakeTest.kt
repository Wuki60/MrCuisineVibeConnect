package app.toque.core

import app.toque.core.machine.ScaleWake
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScaleWakeTest {
    /** Mesures toutes les [stepMs] à partir de [fromMs] ; renvoie les instants où l'écran se réveille. */
    private fun ScaleWake.feed(weights: List<Int>, fromMs: Long = 0, stepMs: Long = 200): List<Long> =
        weights.mapIndexedNotNull { i, w -> val t = fromMs + i * stepMs; if (onWeight(w, t)) t else null }

    private fun repeat(w: Int, n: Int) = List(n) { w }

    @Test fun firstSettledWeightIsTheReferenceAndDoesNotWake() {
        val s = ScaleWake()
        assertEquals(emptyList<Long>(), s.feed(repeat(1200, 20)))
    }

    @Test fun aKnockOrAVibrationDoesNotWake() {
        val s = ScaleWake()
        // #170 : un échantillon qui saute de 60 g puis revient, plusieurs fois.
        val knocks = repeat(1200, 10) + listOf(1260) + repeat(1200, 5) + listOf(1140, 1230) + repeat(1200, 10) + listOf(1290, 1110, 1200, 1200)
        assertEquals(emptyList<Long>(), s.feed(knocks))
    }

    @Test fun anObjectPutOnTheScaleWakesOnceSettled() {
        val s = ScaleWake()
        s.feed(repeat(1200, 10))
        // On pose 300 g : quelques mesures qui oscillent, puis le poids se pose.
        val wakes = s.feed(listOf(1350, 1540, 1490, 1502) + repeat(1500, 10), fromMs = 2000)
        assertEquals(1, wakes.size)
        // Pas avant que le poids ait tenu 800 ms.
        assertTrue(wakes[0] >= 2000 + 3 * 200 + 800)
        // Retiré : un nouveau réveil.
        assertEquals(1, s.feed(repeat(1200, 10), fromMs = 10_000).size)
    }

    @Test fun smallChangesAndSlowDriftDoNotWake() {
        val s = ScaleWake()
        s.feed(repeat(1200, 10))
        // 15 g de plus (une pincée) : sous le seuil.
        assertEquals(emptyList<Long>(), s.feed(repeat(1215, 10), fromMs = 2000))
        // Dérive d'1 g toutes les 2 s sur 100 g : suivie sans réveil.
        val drift = (0 until 100).flatMap { repeat(1215 + it, 10) }
        assertEquals(emptyList<Long>(), s.feed(drift, fromMs = 4000))
    }

    @Test fun settlingDoesNotDependOnTheSampleRate() {
        val slow = ScaleWake()
        slow.feed(repeat(1200, 3), stepMs = 1000)
        assertFalse(slow.onWeight(1500, 5000))
        assertTrue(slow.onWeight(1500, 6000))
        val fast = ScaleWake()
        fast.feed(repeat(1200, 40), stepMs = 50)
        assertEquals(1, fast.feed(repeat(1500, 40), fromMs = 3000, stepMs = 50).size)
    }

    @Test fun resetTakesTheNextSettledWeightAsReference() {
        val s = ScaleWake()
        s.feed(repeat(1200, 10))
        s.reset()
        assertEquals(emptyList<Long>(), s.feed(repeat(0, 10), fromMs = 5000))
    }

    /** Lame en marche : le temps passé sans mesure ne compte pas, mais un contenu vraiment ajouté réveille. */
    @Test fun aPauseKeepsTheReferenceAndRestartsTheSettling() {
        val s = ScaleWake()
        s.feed(repeat(1200, 10))
        assertFalse(s.onWeight(1230, 2000))
        s.pause()
        assertFalse(s.onWeight(1230, 10_000))
        assertEquals(emptyList<Long>(), s.feed(repeat(1200, 10), fromMs = 10_200))
        s.pause()
        assertEquals(1, s.feed(repeat(1500, 10), fromMs = 20_000).size)
    }
}
