package app.toque.core

import app.toque.core.machine.ControllerConfig
import app.toque.core.machine.JobState
import app.toque.core.machine.LinkState
import app.toque.core.machine.MachineController
import app.toque.core.machine.Programs
import app.toque.core.protocol.Direction
import app.toque.core.protocol.K3502
import app.toque.core.protocol.K3502Codec
import app.toque.core.protocol.K3502StreamParser
import app.toque.core.robot.RobotProfiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K3502 base simulated after the captures: a status once a second whatever happens, parameters
 * and start/reset as separate commands, and its own safety stops (lid, missing heartbeat).
 */
class K3502SimBoard(private val clock: FakeClock) {
    private val parser = K3502StreamParser()
    var state = K3502.STATE_IDLE
    var speedByte = 0
    var celsius = 0
    var power = 0
    var error = 0
    var lidOpen = false
    /** Bowl temperature the base reports (°C). */
    var actualC = 31
    var lastHeartbeatMs = 0L
    private var nextStatusMs = 0L
    val received = ArrayList<ByteArray>()

    fun feed(bytes: ByteArray): List<ByteArray> {
        for (f in parser.feed(bytes)) {
            received += f
            val d = f[4].toInt() and 0xFF
            when (K3502.command(f)) {
                K3502.CMD_PARAMS -> {
                    speedByte = f[7].toInt() and 0xFF; celsius = f[8].toInt() and 0xFF; power = f[9].toInt() and 0xFF
                }
                K3502.CMD_RUN -> when (d) {
                    K3502.RUN_START -> if (!lidOpen) { state = K3502.STATE_RUNNING; error = 0; lastHeartbeatMs = clock.now }
                    K3502.RUN_PAUSE -> state = K3502.STATE_PAUSED
                    K3502.RUN_RESET -> { state = K3502.STATE_IDLE; error = 0 }
                }
                K3502.CMD_HEARTBEAT -> lastHeartbeatMs = clock.now
            }
        }
        if (state == K3502.STATE_RUNNING && lidOpen) { state = K3502.STATE_SAFETY_STOP; error = K3502.ERR_LID_OPEN }
        if (state == K3502.STATE_RUNNING && clock.now - lastHeartbeatMs > 9_000) {
            state = K3502.STATE_SAFETY_STOP; error = K3502.ERR_HEARTBEAT
        }
        if (clock.now < nextStatusMs) return emptyList()
        nextStatusMs = clock.now + 1_000
        return listOf(K3502ProtocolTest.status(state, speedByte, celsius, power, error, locked = if (lidOpen) 0 else 1, actualC = actualC))
    }

    val running: Boolean get() = state == K3502.STATE_RUNNING
    fun count(cmd: Int, data: Int? = null) = received.count {
        K3502.command(it) == cmd && (data == null || (it[4].toInt() and 0xFF) == data)
    }
}

class K3502Bench {
    val clock = FakeClock()
    val board = K3502SimBoard(clock)
    val c = MachineController(clock, ControllerConfig(
        freshMs = RobotProfiles.K3502_PROFILE.freshMs, staleMs = RobotProfiles.K3502_PROFILE.staleMs))

    init {
        c.onTransportUp("banc", K3502Codec(framePeriodMs = 200))
    }

    fun step(ms: Long) {
        var left = ms
        while (left > 0) {
            clock.now += 200
            left -= 200
            for (r in board.feed(c.tick())) c.onBytes(r)
        }
    }

    fun ready(): K3502Bench {
        step(5_000)
        assertEquals(LinkState.READY, c.link)
        return this
    }

    val snap get() = c.snapshot()
}

class K3502ControllerTest {

    @Test fun oneStatusASecondKeepsTheLinkUp() {
        val b = K3502Bench().ready()
        b.step(60_000)
        assertEquals(LinkState.READY, b.c.link)
        // Nothing sent to an idle base.
        assertTrue(b.board.received.isEmpty())
    }

    @Test fun manualJobRunsWithHeartbeatsAndEndsWithAReset() {
        val b = K3502Bench().ready()
        val v = b.c.startJob(Programs.manual(5, 0, Direction.CLOCKWISE, 20_000))
        assertTrue(v.message, v.ok)
        b.step(3_000)
        assertTrue(b.board.running)
        assertEquals(K3502.speedByte(5), b.board.speedByte)
        b.step(15_000)
        assertTrue("the base must never miss the heartbeat", b.board.running)
        assertTrue(b.board.count(K3502.CMD_HEARTBEAT) in 15..21)
        b.step(10_000)
        assertFalse(b.board.running)
        assertEquals(JobState.FINISHED.name, b.snap.jobState)
        assertTrue(b.board.count(K3502.CMD_RUN, K3502.RUN_RESET) >= 1)
        // One start, and the parameters only when they changed or the base did not show them yet.
        assertEquals(1, b.board.count(K3502.CMD_RUN, K3502.RUN_START))
        assertTrue(b.board.count(K3502.CMD_PARAMS) <= 3)
    }

    @Test fun heatedJobSendsCelsiusAndPower() {
        val b = K3502Bench().ready()
        assertTrue(b.c.startJob(Programs.manual(1, Mcc45, Direction.CLOCKWISE, 10_000)).ok)
        b.step(3_000)
        assertEquals(45, b.board.celsius)
        assertEquals(K3502.powerFor(45), b.board.power)
    }

    @Test fun heatingWithoutStirringKeepsTheBladeStill() {
        val b = K3502Bench().ready()
        val v = b.c.startJob(Programs.manual(0, app.toque.core.protocol.Mcc.levelForCelsius(80), Direction.CLOCKWISE, 10_000))
        assertTrue(v.message, v.ok)
        b.step(3_000)
        assertTrue(b.board.running)
        assertEquals(0, b.board.speedByte)
        assertEquals(80, b.board.celsius)
    }

    @Test fun openingTheLidStopsTheJob() {
        val b = K3502Bench().ready()
        assertTrue(b.c.startJob(Programs.manual(3, 0, Direction.CLOCKWISE, 60_000)).ok)
        b.step(4_000)
        b.board.lidOpen = true
        b.step(4_000)
        assertFalse(b.board.running)
        assertTrue(b.snap.jobState != JobState.RUNNING.name)
    }

    companion object {
        val Mcc45 = app.toque.core.protocol.Mcc.levelForCelsius(45)
    }
}
