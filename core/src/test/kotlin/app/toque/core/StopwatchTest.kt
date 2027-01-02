package app.toque.core

import app.toque.core.machine.JobState
import app.toque.core.machine.Limits
import app.toque.core.machine.ManualLimits
import app.toque.core.machine.ManualSettings
import app.toque.core.machine.Programs
import app.toque.core.machine.SafetyPolicy
import app.toque.core.machine.Snapshot
import app.toque.core.mqtt.RobotStatus
import app.toque.core.companion.JobWire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cuisson manuelle sans durée : un chronomètre à l'écran, et toujours une vraie limite pour le moteur. */
class StopwatchTest {
    private val on = ManualLimits(stopwatch = true)
    private fun settings(speed: Int = 2, tempLevel: Int = 0) = ManualSettings(seconds = 0, speed = speed, tempLevel = tempLevel, limits = on)

    private fun running(speed: Int = 2): Bench {
        val b = Bench().ready()
        val v = b.c.startJob(settings(speed).spec())
        assertTrue(v.message, v.ok)
        b.step(300)
        assertEquals(JobState.RUNNING.name, b.snap.jobState)
        return b
    }

    @Test fun zeroIsOnlyReachableWhenAllowed() {
        assertEquals(5, ManualSettings(seconds = 5).nextSeconds(5, -1))
        assertEquals(5, ManualSettings(seconds = 5).withSeconds(0).settings.seconds)
        assertNotNull(ManualSettings(seconds = 0).outOfBounds())
        assertFalse(ManualSettings(seconds = 0).spec().stopwatch)

        val s = ManualSettings(seconds = 5, limits = on)
        assertEquals(0, s.nextSeconds(5, -1))
        assertEquals(0, s.nextSeconds(0, -1))
        assertEquals(5, s.nextSeconds(0, 1))
        assertEquals(0, s.withSeconds(0).settings.seconds)
        assertEquals(5, s.withSeconds(3).settings.seconds)
        assertNull(settings().outOfBounds())
    }

    @Test fun theMotorAlwaysHasALimit() {
        assertEquals(Limits.MAX_MS_DEFAULT, settings(6).spec().totalMs)
        assertEquals(Limits.MAX_MS_HIGH_SPEED, settings(7).spec().totalMs)
        for (speed in 1..10) assertTrue(SafetyPolicy.checkJob(settings(speed).spec(), 20).isEmpty())
        // Une durée choisie : le compte à rebours de toujours.
        assertFalse(ManualSettings(seconds = 30, limits = on).spec().stopwatch)
        // Le chronomètre ne sert à allonger aucun autre programme.
        assertFalse(SafetyPolicy.checkJob(Programs.knead().copy(stopwatch = true), 20).isEmpty())
        assertFalse(SafetyPolicy.checkJob(Programs.yogurt(6 * 3_600_000L).copy(stopwatch = true), 20).isEmpty())
    }

    @Test fun itCountsUpAndStopsByItself() {
        val b = running(speed = 7)
        assertTrue(b.snap.jobStopwatch)
        b.step(20_000)
        assertEquals(b.snap.elapsedMs / 1000 * 1000, b.snap.shownMs)
        assertTrue(b.snap.shownMs in 19_000L..21_000L)
        b.step(Limits.MAX_MS_HIGH_SPEED)
        assertEquals(JobState.FINISHED.name, b.snap.jobState)
        assertFalse(b.snap.motorOn)
    }

    @Test fun theLimitFollowsTheSpeed() {
        val b = running()
        b.step(60_000)
        assertTrue(b.c.adjust(speed = 8).ok)
        assertEquals(Limits.MAX_MS_HIGH_SPEED, b.snap.totalMs)
        assertTrue(b.c.adjust(speed = 3).ok)
        assertEquals(Limits.MAX_MS_DEFAULT, b.snap.totalMs)
        assertTrue(b.snap.jobStopwatch)
        // Déjà plus de 15 min : la vitesse 8 est refusée, la cuisson continue comme elle était.
        b.step(15 * 60_000L)
        val v = b.c.adjust(speed = 8)
        assertTrue(v.has("too_long"))
        assertEquals(3, b.snap.jobSpeed)
        assertEquals(JobState.RUNNING.name, b.snap.jobState)
    }

    @Test fun aDurationTurnsItIntoACountdown() {
        val b = running()
        b.step(30_000)
        assertTrue(b.c.adjust(totalMs = b.snap.elapsedMs + 60_000).ok)
        assertFalse(b.snap.jobStopwatch)
        assertEquals(b.snap.remainingMs, b.snap.shownMs)
        assertTrue(b.snap.remainingMs in 59_000L..60_000L)
        b.step(70_000)
        assertEquals(JobState.FINISHED.name, b.snap.jobState)
    }

    @Test fun aCountdownCanGoBackToTheStopwatch() {
        val b = Bench().ready()
        assertTrue(b.c.startJob(ManualSettings(seconds = 60, speed = 2).spec()).ok)
        b.step(20_000)
        assertTrue(b.c.adjust(stopwatch = true).ok)
        assertTrue(b.snap.jobStopwatch)
        assertEquals(Limits.MAX_MS_DEFAULT, b.snap.totalMs)
        assertTrue(b.snap.shownMs in 19_000L..20_000L)
        b.step(60_000)
        assertEquals(JobState.RUNNING.name, b.snap.jobState)
        // Un yaourt garde sa durée.
        val y = Bench().ready()
        assertTrue(y.c.startJob(Programs.yogurt(6 * 3_600_000L)).ok)
        y.step(300)
        assertFalse(y.c.adjust(stopwatch = true).ok)
        assertFalse(y.snap.jobStopwatch)
    }

    @Test fun aPauseDoesNotCount() {
        val b = running()
        b.step(10_000)
        assertTrue(b.c.pause().ok)
        b.step(5_000)
        val before = b.snap.shownMs
        b.step(30_000)
        assertEquals(before, b.snap.shownMs)
        assertTrue(b.snap.jobStopwatch)
    }

    @Test fun theStateTravels() {
        val s = running().snap
        assertTrue(Snapshot.fromMap(s.toMap()).jobStopwatch)
        assertEquals("0", RobotStatus.values(s)["remaining"])
        assertTrue(JobWire.fromMap(JobWire(stopwatch = true).toMap()).stopwatch)
        assertFalse(JobWire().toMap().containsKey("stopwatch"))
    }
}
