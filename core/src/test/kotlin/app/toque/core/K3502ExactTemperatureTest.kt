package app.toque.core

import app.toque.core.machine.JobKind
import app.toque.core.machine.ManualLimits
import app.toque.core.machine.ManualSettings
import app.toque.core.machine.Programs
import app.toque.core.machine.SafetyPolicy
import app.toque.core.protocol.Direction
import app.toque.core.protocol.K3502
import app.toque.core.protocol.K3502Codec
import app.toque.core.protocol.K3502StreamParser
import app.toque.core.protocol.Mcc
import app.toque.core.protocol.Operation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** K3502: manual temperatures to the degree, like the stock app. */
class K3502ExactTemperatureTest {
    private val limits = ManualLimits(temperaturesC = (K3502.MIN_CELSIUS..K3502.MAX_CELSIUS).toList(),
        heatIntensityFor = K3502::powerFor, exactCelsius = true)

    @Test fun temperatureStepsOneDegreeAtATime() {
        var s = ManualSettings(speed = 1, limits = limits).withCelsius(37)
        assertEquals(37, s.tempC)
        assertNull(s.exactC)
        s = s.change(ManualSettings.CARD_TEMP, 1).settings
        assertEquals(38, s.tempC)
        assertEquals(38, s.exactC)
        assertEquals(Mcc.levelAtMost(38), s.tempLevel)
        assertNull(s.smartLevel)
        // 40 °C is the Smart's level elsewhere: on the K3502 it is an exact temperature.
        s = s.withCelsius(40)
        assertEquals(40, s.exactC)
        assertNull(s.smartLevel)
        assertNull(s.outOfBounds())
    }

    @Test fun anExactTemperatureReachesTheSettingAndPassesTheSafetyRules() {
        val spec = ManualSettings(speed = 1, limits = limits).withCelsius(43).spec()
        val setting = spec.phases[0].setting
        assertEquals(43, setting.programCelsius)
        assertEquals(43, setting.temperatureC)
        assertTrue(SafetyPolicy.checkJob(spec, null).isEmpty())
    }

    @Test fun anExactTemperatureMustMatchItsLevel() {
        val wrong = Programs.manual(1, Mcc.levelAtMost(90), Direction.CLOCKWISE, 60_000, exactCelsius = 43)
        assertFalse(SafetyPolicy.checkJob(wrong, null).isEmpty())
        val noHeat = Programs.manual(1, 0, Direction.CLOCKWISE, 60_000, exactCelsius = 43)
        assertNull(noHeat.phases[0].setting.programCelsius)
        assertEquals(JobKind.MANUAL, noHeat.kind)
    }

    @Test fun theCodecSendsTheExactTemperature() {
        val c = K3502Codec()
        val out = K3502StreamParser().feed(
            c.encodeTx(Operation.STANDARD, 1, Mcc.levelAtMost(43), Direction.CLOCKWISE, false, 60, null, null, 43, null))
            .map { Mcc.hex(it) }
        assertEquals(Mcc.hex(K3502.params(K3502.speedByte(1), 43, K3502.powerFor(43))), out[0])
    }
}
