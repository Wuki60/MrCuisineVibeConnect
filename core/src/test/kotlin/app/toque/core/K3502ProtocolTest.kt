package app.toque.core

import app.toque.core.protocol.Direction
import app.toque.core.protocol.K3502
import app.toque.core.protocol.K3502Codec
import app.toque.core.protocol.K3502StreamParser
import app.toque.core.protocol.Mcc
import app.toque.core.protocol.MccProtocolException
import app.toque.core.protocol.Operation
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random

/**
 * Carbone K3502 protocol, checked on real frames captured on 2026-12-11 from the log of the stock
 * app (core/src/test/resources/k3502/, extracted by tools/k3502/extract_frames.py):
 * 01 manual speed 1 at 40 °C with a pause; 02 speeds up to 10, scale with a 1.5 l bottle, keep-warm
 * programme, 100 °C limit, lid opened and bowl removed while running; 03 the stock app frozen while
 * running (heartbeat missing, error 19); 04 a three-step programme; 05 boot; 06 the serial line
 * read directly while the app was frozen.
 */
class K3502ProtocolTest {
    class Row(val time: String, val dir: String, val raw: ByteArray)

    companion object {
        val CAPTURES = listOf(
            "01-manual-speed1-40C-pause", "02-speed-scale-program-lid", "03-missing-heartbeat-E19",
            "04-three-step-program", "05-startup", "06-serial-app-frozen-E19",
        )

        fun capture(name: String): List<Row> =
            java.util.zip.GZIPInputStream(K3502ProtocolTest::class.java.getResourceAsStream("/k3502/$name.tsv.gz")!!)
                .bufferedReader().use { r ->
                    r.readLines().filter { it.isNotBlank() }.map {
                        val c = it.split('\t')
                        Row(c[0], c[1], Mcc.parseHex(c[2]))
                    }
                }

        fun all(): List<Row> = CAPTURES.flatMap { capture(it) }

        fun h(s: String): ByteArray = Mcc.parseHex(s)

        fun frames(bytes: ByteArray): List<String> = K3502StreamParser().feed(bytes).map { Mcc.hex(it) }

        /** Status frame with the given state, speed byte, celsius, power and error (the rest as captured). */
        fun status(state: Int, speedByte: Int = 0, celsius: Int = 0, power: Int = 0, error: Int = 0, locked: Int = 1,
                   actualC: Int = 0x1F): ByteArray {
            val raw = byteArrayOf(0xA5.toByte(), 0x5A, 0x07, 0x11, state.toByte(), 0, 0, 0, speedByte.toByte(),
                celsius.toByte(), power.toByte(), actualC.toByte(), 0x0D, 0xAE.toByte(), 0x0C, 0x03, 0x28, 0x78,
                locked.toByte(), locked.toByte(), error.toByte(), 0)
            raw[raw.size - 1] = K3502.checksum(raw, raw.size - 1).toByte()
            return raw
        }
    }

    @Test fun capturesAreLoaded() {
        val rows = all()
        assertTrue(rows.count { it.dir == "TX" } > 900)
        assertTrue(rows.count { it.dir == "RX" } > 3_900)
    }

    @Test fun everyCapturedCommandIsRebuiltByteForByte() {
        val seen = HashSet<Int>()
        for (row in all().filter { it.dir == "TX" }) {
            K3502.validate(row.raw)
            val d = row.raw.copyOfRange(4, row.raw.size - 1).map { it.toInt() and 0xFF }
            val rebuilt = when (K3502.command(row.raw)) {
                K3502.CMD_PARAMS -> {
                    assertEquals(Mcc.hex(row.raw), listOf(0, 0, 0), d.subList(0, 3))
                    K3502.params(d[3], d[4], d[5])
                }
                K3502.CMD_RUN -> K3502.run(d[0])
                K3502.CMD_HEARTBEAT -> K3502.heartbeat()
                K3502.CMD_SCALE -> K3502.scale(d[0] == K3502.SCALE_ENTER)
                else -> { fail("command not expected from the stock app: ${Mcc.hex(row.raw)}"); null }
            }
            assertArrayEquals(Mcc.hex(row.raw), row.raw, rebuilt)
            seen.add(K3502.command(row.raw))
        }
        assertEquals(setOf(K3502.CMD_PARAMS, K3502.CMD_RUN, K3502.CMD_HEARTBEAT, K3502.CMD_SCALE), seen)
    }

    @Test fun everyCapturedReplyDecodes() {
        var statuses = 0
        var weights = 0
        for (row in all().filter { it.dir == "RX" }) {
            when (K3502.command(row.raw)) {
                K3502.CMD_STATUS -> {
                    val s = K3502.decodeStatus(row.raw)
                    assertEquals(K3502.PRODUCT, s.product)
                    assertTrue(Mcc.hex(row.raw), s.state in setOf(0, 1, 2, 5, 6))
                    statuses++
                }
                K3502.CMD_WEIGHT -> { K3502.decodeWeight(row.raw); weights++ }
                else -> fail("unexpected reply ${Mcc.hex(row.raw)}")
            }
        }
        assertTrue(statuses > 2_000)
        assertTrue(weights > 1_000)
    }

    @Test fun capturedValuesMeanWhatWasDone() {
        // 1.5 l bottle on the scale.
        assertEquals(1564, K3502.decodeWeight(h("A5 5A 09 04 01 00 06 1C 2F")).grams)
        val noBowl = K3502.decodeWeight(h("A5 5A 09 04 00 01 03 E7 F7"))
        assertFalse(noBowl.bowlPresent)
        assertEquals(K3502.WEIGHT_NO_BOWL, noBowl.grams)
        // Speed shown 1 = byte 2, 40 °C, power 2.
        assertArrayEquals(h("A5 5A 08 06 00 00 00 02 28 02 39"), K3502.params(K3502.speedByte(1), 40, 2))
        assertEquals(11, K3502.speedByte(10))
        assertEquals(0, K3502.speedByte(0))
        // The base stopped by itself ~9 s after the stock app was frozen (one status a second);
        // the app, unfrozen, then paused it.
        val passive = capture("06-serial-app-frozen-E19").map { K3502.decodeStatus(it.raw) }
        val firstError = passive.indexOfFirst { it.error != 0 }
        assertEquals(9, firstError)
        assertTrue(passive.take(firstError).all { it.state == K3502.STATE_RUNNING })
        assertEquals(K3502.STATE_SAFETY_STOP, passive[firstError].state)
        assertEquals(K3502.ERR_HEARTBEAT, passive[firstError].error)
    }

    @Test fun parserSplitsGluedAndFragmentedFrames() {
        val rows = all().filter { it.dir == "RX" }.take(400)
        val stream = java.io.ByteArrayOutputStream()
        val rnd = Random(7)
        for (r in rows) {
            if (rnd.nextInt(10) == 0) stream.write(byteArrayOf(0x12, 0xA5.toByte(), 0x00, 0x5A))
            stream.write(r.raw)
        }
        val bytes = stream.toByteArray()
        val p = K3502StreamParser()
        val out = ArrayList<ByteArray>()
        var i = 0
        while (i < bytes.size) {
            val n = minOf(1 + rnd.nextInt(13), bytes.size - i)
            p.feed(bytes.copyOfRange(i, i + n), n, out)
            i += n
        }
        assertEquals(rows.map { Mcc.hex(it.raw) }, out.map { Mcc.hex(it) })
        assertTrue(p.discardedBytes > 0)
    }

    @Test fun firmwareUpdateAndCalibrationCanNeverBeBuilt() {
        for (bad in listOf({ K3502.frame(0xFD, 0x04) }, { K3502.frame(K3502.CMD_SCALE, K3502.SCALE_CALIBRATE) },
            { K3502.frame(0x0B, 0x01) }, { K3502.frame(K3502.CMD_STATUS) })) {
            try {
                bad()
                fail("built a forbidden frame")
            } catch (_: IllegalArgumentException) {
            }
        }
        try { K3502.params(12, 40, 2); fail() } catch (_: IllegalArgumentException) {}
        try { K3502.params(2, 121, 2); fail() } catch (_: IllegalArgumentException) {}
        try { K3502.params(2, 40, 11); fail() } catch (_: IllegalArgumentException) {}
    }

    @Test fun badFramesAreRejected() {
        for (bad in listOf("A5 5A 09 04 01 00 06 1C 2E", "A5 5B 09 04 01 00 06 1C 2F", "A5 5A 09 05 01 00 06 1C 2F")) {
            try {
                K3502.validate(h(bad))
                fail(bad)
            } catch (_: MccProtocolException) {
            }
        }
    }

    // ---------------------------------------------------------------- codec

    /** 200 ms ticks: 5 ticks per second. */
    private fun ticks(c: K3502Codec, n: Int, speed: Int, level: Int): List<List<String>> =
        (1..n).map { frames(c.encodeTx(if (speed == 0 && level == 0) Operation.STOP else Operation.STANDARD,
            speed, level, Direction.CLOCKWISE, false, 0, null, null, null)) }

    private val level45 = Mcc.levelForCelsius(45)

    @Test fun codecStartsWithParametersThenStartThenHeartbeats() {
        val c = K3502Codec(framePeriodMs = 200)
        c.decodeRx(status(K3502.STATE_IDLE))
        val first = ticks(c, 1, 1, level45)[0]
        assertEquals(listOf(Mcc.hex(K3502.params(2, 45, 4)), Mcc.hex(K3502.run(K3502.RUN_START))), first)
        c.decodeRx(status(K3502.STATE_RUNNING, 2, 45, 4))
        val next = ticks(c, 10, 1, level45)
        // Nothing but one heartbeat a second once the base runs with the wanted parameters.
        assertEquals(2, next.flatten().size)
        assertTrue(next.flatten().all { it == Mcc.hex(K3502.heartbeat()) })
    }

    @Test fun codecResendsParametersWhileTheBaseDoesNotShowThem() {
        val c = K3502Codec(framePeriodMs = 200)
        c.decodeRx(status(K3502.STATE_IDLE))
        ticks(c, 1, 2, 0)
        // The base still reports idle: parameters and start again once a second, like the stock app.
        val next = ticks(c, 5, 2, 0).flatten()
        assertTrue(next.contains(Mcc.hex(K3502.params(3, 0, 0))))
        assertTrue(next.contains(Mcc.hex(K3502.run(K3502.RUN_START))))
        assertEquals(1, next.count { it == Mcc.hex(K3502.params(3, 0, 0)) })
    }

    @Test fun aNewStepSendsOnlyTheNewParameters() {
        val c = K3502Codec(framePeriodMs = 200)
        c.decodeRx(status(K3502.STATE_IDLE))
        ticks(c, 1, 1, 0)
        c.decodeRx(status(K3502.STATE_RUNNING, 2, 0, 0))
        val step = ticks(c, 1, 3, 0)[0]
        // As in the three-step capture: a new 08 while running, no new start.
        assertEquals(listOf(Mcc.hex(K3502.params(4, 0, 0))), step.filter { !it.startsWith("A5 5A 0E") })
    }

    @Test fun stopSendsResetOnlyWhileTheBaseIsBusy() {
        val c = K3502Codec(framePeriodMs = 200)
        c.decodeRx(status(K3502.STATE_RUNNING, 2, 0, 0))
        val busy = ticks(c, 5, 0, 0).flatten()
        assertEquals(listOf(Mcc.hex(K3502.run(K3502.RUN_RESET))), busy)
        c.decodeRx(status(K3502.STATE_IDLE))
        assertTrue(ticks(c, 10, 0, 0).flatten().isEmpty())
        assertArrayEquals(K3502.run(K3502.RUN_RESET), c.stopFrame(Direction.CLOCKWISE))
    }

    @Test fun tareOpensTheScaleAndStartingClosesIt() {
        val c = K3502Codec(framePeriodMs = 200)
        c.decodeRx(status(K3502.STATE_IDLE))
        val tare = frames(c.encodeTx(Operation.STOP, 0, 0, Direction.CLOCKWISE, true, 0, null, null, null))
        assertEquals(listOf(Mcc.hex(K3502.scale(true))), tare)
        val weight = c.decodeRx(h("A5 5A 09 04 01 00 06 1C 2F"))
        assertEquals(1564, weight.weight)
        val start = ticks(c, 1, 1, 0)[0]
        assertEquals(Mcc.hex(K3502.scale(false)), start[0])
        assertEquals(Mcc.hex(K3502.run(K3502.RUN_RESET)), start[1])
    }

    @Test fun leavingTheScaleScreenClosesTheScaleAndHidesTheOldWeight() {
        val c = K3502Codec()
        c.decodeRx(status(K3502.STATE_IDLE))
        val closed = c.decodeRx(status(K3502.STATE_IDLE))
        assertEquals(app.toque.core.protocol.SCALE_CLOSED, closed.scaleState)
        c.encodeTx(Operation.STOP, 0, 0, Direction.CLOCKWISE, true, 0, null, null, null)
        assertEquals(1564, c.decodeRx(h("A5 5A 09 04 01 00 06 1C 2F")).weight)
        c.leaveScale()
        val leave = frames(c.encodeTx(Operation.STOP, 0, 0, Direction.CLOCKWISE, false, 0, null, null, null))
        assertEquals(listOf(Mcc.hex(K3502.scale(false)), Mcc.hex(K3502.run(K3502.RUN_RESET))), leave)
        val after = c.decodeRx(status(K3502.STATE_IDLE))
        assertEquals(0, after.weight)
        assertEquals(app.toque.core.protocol.SCALE_CLOSED, after.scaleState)
        // Asked twice, sent once.
        c.leaveScale()
        assertEquals(0, c.encodeTx(Operation.STOP, 0, 0, Direction.CLOCKWISE, false, 0, null, null, null).size)
    }

    @Test fun telemetryReportsTheSafetyStops() {
        val c = K3502Codec()
        val lid = c.decodeRx(status(K3502.STATE_SAFETY_STOP, 2, 0, 0, K3502.ERR_LID_OPEN, locked = 0))
        assertTrue(lid.lidOpen)
        assertTrue(lid.errorDetected)
        assertFalse(lid.motorOn)
        val e19 = c.decodeRx(status(K3502.STATE_SAFETY_STOP, 2, 0, 0, K3502.ERR_HEARTBEAT))
        assertEquals(K3502.ERR_HEARTBEAT, e19.errorCode)
        val run = c.decodeRx(status(K3502.STATE_RUNNING, 4, 45, 4))
        assertTrue(run.motorOn)
        assertTrue(run.heaterOn)
        assertEquals(3, run.targetSpeedLevel)
        assertEquals(45, run.targetTemperature)
    }

    @Test fun codecRefusesWhatTheK3502WasNeverSeenDoing() {
        val c = K3502Codec()
        assertFalse(c.accepts(Operation.STANDARD, 2, Mcc.levelForCelsius(130), Direction.CLOCKWISE, null, null, null))
        assertFalse(c.accepts(Operation.STANDARD, 2, 0, Direction.COUNTER_CLOCKWISE, null, null, null))
        assertFalse(c.accepts(Operation.TURBO, 10, 0, Direction.CLOCKWISE, null, null, null))
        assertFalse(c.accepts(Operation.KNEAD, 4, 0, Direction.CLOCKWISE, null, null, null))
        assertTrue(c.accepts(Operation.STANDARD, 0, Mcc.levelForCelsius(120), Direction.CLOCKWISE, null, null, null))
        // Heating without stirring comes as STEAM at speed 0.
        assertTrue(c.accepts(Operation.STEAM, 0, Mcc.levelForCelsius(80), Direction.CLOCKWISE, null, null, null))
        assertFalse(c.accepts(Operation.STEAM, 1, Mcc.levelForCelsius(120), Direction.CLOCKWISE, null, null, null))
    }

    @Test fun listenOnlyWritesNothingButStillDecodes() {
        var allowed = false
        val c = K3502Codec(framePeriodMs = 200, commandsEnabled = { allowed })
        c.decodeRx(status(K3502.STATE_IDLE))
        assertTrue(ticks(c, 10, 3, level45).flatten().isEmpty())
        assertEquals(0, c.stopFrame(Direction.CLOCKWISE).size)
        assertEquals(3502, K3502.decodeStatus(status(K3502.STATE_IDLE)).product)
        allowed = true
        assertTrue(ticks(c, 1, 3, level45)[0].isNotEmpty())
        // Once something was sent, a stop is always written, even if commands were switched off.
        allowed = false
        assertArrayEquals(K3502.run(K3502.RUN_RESET), c.stopFrame(Direction.CLOCKWISE))
    }
}
