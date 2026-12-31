package app.toque.core

import app.toque.core.machine.Programs
import app.toque.core.machine.SafetyPolicy
import app.toque.core.protocol.Direction
import app.toque.core.protocol.K3502
import app.toque.core.robot.RobotProfiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class K3502LimitsTest {
    @After fun reset() { RobotProfiles.active = RobotProfiles.MC_CONNECT }

    private fun max(speed: Int) = SafetyPolicy.maxDurationMs(Programs.manual(speed, 0, Direction.CLOCKWISE, 30 * 60_000L))

    @Test fun fastestSpeedsLastTwoMinutesOnTheK3502() {
        RobotProfiles.active = RobotProfiles.K3502_PROFILE
        assertEquals(2 * 60_000L, max(8))
        assertEquals(2 * 60_000L, max(10))
        // Speed 7 keeps Toque's own limit, speed 5 the default one.
        assertEquals(15 * 60_000L, max(7))
        assertEquals(99 * 60_000L, max(5))
        // A 3-minute job at speed 9 is refused, a 2-minute one is fine.
        assertTrue(SafetyPolicy.checkJob(Programs.manual(9, 0, Direction.CLOCKWISE, 3 * 60_000L), null).any { it.code == "too_long" })
        assertTrue(SafetyPolicy.checkJob(Programs.manual(9, 0, Direction.CLOCKWISE, 2 * 60_000L), null).none { it.code == "too_long" })
    }

    @Test fun otherRobotsKeepFifteenMinutes() {
        assertEquals(15 * 60_000L, max(10))
    }

    @Test fun errorMessagesCarryTheManualCode() {
        assertTrue(K3502.errorMessage(1).startsWith("E01"))
        assertTrue(K3502.errorMessage(3).startsWith("E03"))
        assertTrue(K3502.errorMessage(19).startsWith("E19"))
        assertTrue(K3502.errorMessage(9).contains("E09"))
    }
}
