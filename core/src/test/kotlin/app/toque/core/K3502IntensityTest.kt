package app.toque.core

import app.toque.core.machine.ManualLimits
import app.toque.core.machine.ManualSettings
import app.toque.core.machine.Programs
import app.toque.core.protocol.ConnectCodec
import app.toque.core.protocol.Direction
import app.toque.core.protocol.K3502
import app.toque.core.protocol.K3502Codec
import app.toque.core.protocol.K3502StreamParser
import app.toque.core.protocol.Mcc
import app.toque.core.protocol.Operation
import app.toque.core.robot.RobotProfiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Heating intensity ("power" in the stock app), set by hand on the K3502 only. */
class K3502IntensityTest {
    private val level45 = Mcc.levelForCelsius(45)
    private fun frames(b: ByteArray) = K3502StreamParser().feed(b).map { Mcc.hex(it) }

    @Test fun handPickedIntensityGoesIntoTheParameterFrame() {
        val c = K3502Codec(framePeriodMs = 200)
        val sent = frames(c.encodeTx(Operation.STANDARD, 1, level45, Direction.CLOCKWISE, false, 0, null, null, null, 9))
        assertEquals(Mcc.hex(K3502.params(2, 45, 9)), sent.first())
    }

    @Test fun withoutAnIntensityTheStockTableIsUsed() {
        val c = K3502Codec(framePeriodMs = 200)
        val sent = frames(c.encodeTx(Operation.STANDARD, 1, level45, Direction.CLOCKWISE, false, 0, null, null, null, null))
        assertEquals(Mcc.hex(K3502.params(2, 45, K3502.powerFor(45))), sent.first())
    }

    @Test fun intensityChangeAloneSendsNewParameters() {
        val c = K3502Codec(framePeriodMs = 200)
        c.encodeTx(Operation.STANDARD, 1, level45, Direction.CLOCKWISE, false, 0, null, null, null, 3)
        val next = frames(c.encodeTx(Operation.STANDARD, 1, level45, Direction.CLOCKWISE, false, 0, null, null, null, 7))
        assertTrue(next.contains(Mcc.hex(K3502.params(2, 45, 7))))
    }

    @Test fun intensityIsRefusedWithoutHeatOrOutOfRange() {
        val c = K3502Codec()
        assertFalse(c.accepts(Operation.STANDARD, 2, 0, Direction.CLOCKWISE, null, null, null, 5))
        assertFalse(c.accepts(Operation.STANDARD, 1, level45, Direction.CLOCKWISE, null, null, null, 0))
        assertFalse(c.accepts(Operation.STANDARD, 1, level45, Direction.CLOCKWISE, null, null, null, 11))
        assertTrue(c.accepts(Operation.STANDARD, 1, level45, Direction.CLOCKWISE, null, null, null, 10))
        // Other boards have no intensity at all.
        assertFalse(ConnectCodec.accepts(Operation.STANDARD, 1, level45, Direction.CLOCKWISE, null, null, null, 5))
    }

    @Test fun manualSettingsFollowTheStockApp() {
        val limits = ManualLimits(temperaturesC = RobotProfiles.K3502_PROFILE.capabilities.temperaturesC,
            heatIntensityFor = RobotProfiles.K3502_PROFILE.capabilities.heatIntensityFor,
            exactCelsius = RobotProfiles.K3502_PROFILE.capabilities.exactCelsius)
        var s = ManualSettings(limits = limits).withCelsius(45)
        assertEquals(K3502.powerFor(45), s.heatIntensity)
        s = s.change(ManualSettings.CARD_INTENSITY, 1).settings
        assertEquals(K3502.powerFor(45) + 1, s.heatIntensity)
        // A new temperature brings back the suggested intensity, like the stock app.
        s = s.change(ManualSettings.CARD_TEMP, 1).settings
        assertEquals(K3502.powerFor(s.tempC), s.heatIntensity)
        // Clamped to 1..10.
        repeat(20) { s = s.change(ManualSettings.CARD_INTENSITY, 1).settings }
        assertEquals(10, s.heatIntensity)
        assertEquals(10, s.spec().phases.single().setting.heatIntensity)
        // No heating, no intensity.
        assertNull(ManualSettings(limits = limits).withCelsius(0).heatIntensity)
        assertNull(s.outOfBounds())
    }

    @Test fun robotsWithoutIntensityNeverGetOne() {
        var s = ManualSettings().withCelsius(45)
        assertNull(s.heatIntensity)
        s = s.change(ManualSettings.CARD_INTENSITY, 1).settings
        assertNull(s.heatIntensity)
        assertNull(Programs.manual(1, level45, Direction.CLOCKWISE, 60_000L).phases.single().setting.heatIntensity)
    }
}
