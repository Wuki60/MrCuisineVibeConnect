/*
 * Serial protocol of the motor base of the Carbone K3502 kitchen robot (Tuya, "K30" family).
 *
 * Source: the stock app com.kitchenidea.k31 0.3.39 (decompiled) and real captures of 2026-12-11
 * (core/src/test/resources/k3502/), taken from the frames the stock app writes to its log.
 *
 * Link: /dev/ttyS1, 9600 baud 8N1, raw. Unlike the Lidl robots the K3502 base speaks on its own:
 * it sends a status frame about once a second whatever Android does, and Android sends a command
 * only when something changes, plus a heartbeat once a second while the base runs. The base does
 * not count the programme duration either: the app sends the reset when the time is up.
 *
 * Frame: A5 5A <cmd> <len> <len data bytes> <checksum = sum of all previous bytes, modulo 256>.
 *
 * Two commands of the stock app must never be produced: FD (firmware update of the base) and
 * 06 01 02 (scale calibration). [frame] refuses both, so no code path can build them.
 */
package app.toque.core.protocol

import app.toque.core.i18n.tr

object K3502 {
    const val HEAD0 = 0xA5
    const val HEAD1 = 0x5A

    /** Start, pause, reset, sleep, wake: one data byte, see the RUN_* values. */
    const val CMD_RUN = 0x01
    /** Scale: 00 = leave, 01 = enter and tare. 02 (calibration) is refused by [frame]. */
    const val CMD_SCALE = 0x06
    /** Status sent by the base, 17 data bytes. */
    const val CMD_STATUS = 0x07
    /** All cooking parameters: h m s (always 0, the app keeps the time), speed byte, celsius, power. */
    const val CMD_PARAMS = 0x08
    /** Weight sent by the base while the scale is open, 4 data bytes. */
    const val CMD_WEIGHT = 0x09
    /** Heartbeat, data 01: the base stops by itself (error 19) after ~10 s without it while running. */
    const val CMD_HEARTBEAT = 0x0E
    /** Firmware update of the base: never sent. */
    const val CMD_FIRMWARE = 0xFD

    const val RUN_RESET = 0x00
    const val RUN_START = 0x01
    const val RUN_PAUSE = 0x02
    const val RUN_SLEEP = 0x03
    const val RUN_WAKE = 0x04

    const val SCALE_LEAVE = 0x00
    const val SCALE_ENTER = 0x01
    const val SCALE_CALIBRATE = 0x02

    const val STATUS_LEN = 17
    const val WEIGHT_LEN = 4
    const val PARAMS_LEN = 6

    /** Longest frame accepted by the parser (5 bytes of framing + data). */
    const val MAX_DATA = 32

    /** Base states (status byte 0). */
    const val STATE_IDLE = 0
    const val STATE_RUNNING = 1
    const val STATE_PAUSED = 2
    /** The base stopped by itself: lid open, bowl removed, heartbeat missing. */
    const val STATE_SAFETY_STOP = 5
    /** Seen right after a start; the stock app treats it as running. */
    const val STATE_STARTING = 6

    const val ERR_LID_OPEN = 0x01
    const val ERR_BOWL_REMOVED = 0x02
    const val ERR_HEARTBEAT = 0x13

    /**
     * While this file is missing Toque only listens to the K3502 base and writes nothing (trials on a
     * real robot start that way). Creating it allows commands; removing it stops them, and the base
     * then stops by itself within ~10 s for lack of heartbeat.
     */
    const val COMMANDS_FLAG = "/sdcard/toque-k3502-commands"
    /** Same switch in Toque's own external folder: readable without the storage permission. */
    const val COMMANDS_FLAG_APP = "/sdcard/Android/data/app.toque/files/toque-k3502-commands"
    /** True when either switch file exists. */
    fun commandsSwitchOn(): Boolean =
        listOf(COMMANDS_FLAG_APP, COMMANDS_FLAG).any { try { java.io.File(it).exists() } catch (_: SecurityException) { false } }

    /** Highest temperature the stock app offers (its config: maxTemp 120). */
    const val MAX_CELSIUS = 120
    /** Lowest manual temperature offered: Toque's lowest level (the stock app recipes start at 38 °C). */
    const val MIN_CELSIUS = 37
    /** Heating intensity ("power" in the stock app) set by hand, with heating only. */
    const val MIN_INTENSITY = 1
    const val MAX_INTENSITY = 10
    const val MAX_POWER = 10
    /** Speed byte = Toque speed + 1 (the stock app hides the slow "L" speed, byte 1); 0 = blade still. */
    const val MAX_SPEED_BYTE = 11

    /** Product number in the status frame (bytes 8-9), 3502. */
    const val PRODUCT = 3502

    /** Weight the base reports when the bowl is not on the scale. */
    const val WEIGHT_NO_BOWL = -999

    fun checksum(bytes: ByteArray, end: Int = bytes.size): Int {
        var total = 0
        for (i in 0 until end) total = (total + (bytes[i].toInt() and 0xFF)) and 0xFF
        return total
    }

    /** Builds a command frame. Refuses the firmware update and the scale calibration. */
    fun frame(cmd: Int, vararg data: Int): ByteArray {
        require(cmd in 0..0xFF) { "command out of range" }
        require(cmd != CMD_FIRMWARE) { "firmware update of the base: never sent" }
        require(!(cmd == CMD_SCALE && data.isNotEmpty() && data[0] == SCALE_CALIBRATE)) { "scale calibration: never sent" }
        require(cmd in SENDABLE) { "command not sent by Toque: $cmd" }
        require(data.size <= MAX_DATA) { "frame too long" }
        val raw = ByteArray(5 + data.size)
        raw[0] = HEAD0.toByte()
        raw[1] = HEAD1.toByte()
        raw[2] = cmd.toByte()
        raw[3] = data.size.toByte()
        for ((i, d) in data.withIndex()) {
            require(d in 0..0xFF) { "data byte out of range" }
            raw[4 + i] = d.toByte()
        }
        raw[raw.size - 1] = checksum(raw, raw.size - 1).toByte()
        return raw
    }

    /** Commands Toque may write. Everything else (FD, 0A-0D, 10...) is refused by [frame]. */
    private val SENDABLE = setOf(CMD_RUN, CMD_SCALE, CMD_PARAMS, CMD_HEARTBEAT)

    fun run(value: Int): ByteArray {
        require(value in RUN_RESET..RUN_WAKE) { "run value out of range" }
        return frame(CMD_RUN, value)
    }

    fun heartbeat(): ByteArray = frame(CMD_HEARTBEAT, 0x01)

    fun scale(enter: Boolean): ByteArray = frame(CMD_SCALE, if (enter) SCALE_ENTER else SCALE_LEAVE)

    /** Parameters: speed byte 0..11, temperature in °C 0..120, power 0..10. The time is always 0. */
    fun params(speedByte: Int, celsius: Int, power: Int): ByteArray {
        require(speedByte in 0..MAX_SPEED_BYTE) { "speed byte out of range 0..$MAX_SPEED_BYTE" }
        require(celsius in 0..MAX_CELSIUS) { "temperature out of range 0..$MAX_CELSIUS" }
        require(power in 0..MAX_POWER) { "power out of range 0..$MAX_POWER" }
        return frame(CMD_PARAMS, 0, 0, 0, speedByte, celsius, power)
    }

    fun speedByte(toqueSpeed: Int): Int {
        require(toqueSpeed in 0..10) { "speed out of range 0..10" }
        return if (toqueSpeed == 0) 0 else toqueSpeed + 1
    }

    fun toqueSpeed(speedByte: Int): Int = (speedByte - 1).coerceIn(0, 10)

    /**
     * Power the stock app proposes for a temperature (changeTemperatureReturnPower). The heater has
     * no thermostat of its own on this robot: the power decides how hard it heats.
     */
    fun powerFor(celsius: Int): Int = when {
        celsius <= 0 -> 0
        celsius < 40 -> 2
        celsius < 50 -> 4
        celsius < 60 -> 5
        celsius < 70 -> 6
        celsius < 80 -> 7
        celsius < 90 -> 8
        else -> 10
    }

    fun validate(raw: ByteArray) {
        if (raw.size < 5) throw MccProtocolException("frame too short")
        if ((raw[0].toInt() and 0xFF) != HEAD0 || (raw[1].toInt() and 0xFF) != HEAD1) throw MccProtocolException("header")
        val len = raw[3].toInt() and 0xFF
        if (raw.size != 5 + len) throw MccProtocolException("length byte")
        if ((raw[raw.size - 1].toInt() and 0xFF) != checksum(raw, raw.size - 1)) throw MccProtocolException("checksum")
    }

    fun command(raw: ByteArray): Int = raw[2].toInt() and 0xFF

    private fun u(raw: ByteArray, i: Int): Int = raw[i].toInt() and 0xFF

    /** Status frame (07), fields as the stock app decodes them (decodeCommandByK30). */
    class Status(
        val state: Int,
        val hours: Int,
        val minutes: Int,
        val seconds: Int,
        val speedByte: Int,
        val celsius: Int,
        val power: Int,
        val bowlCelsius: Int,
        val product: Int,
        val vendorVersion: Int,
        val version: Int,
        val softwareVersion: Int,
        val voltage: Int,
        val bowlPresent: Boolean,
        val bowlLocked: Boolean,
        val error: Int,
    ) {
        val running: Boolean get() = state == STATE_RUNNING || state == STATE_STARTING
        val elapsedS: Int get() = hours * 3600 + minutes * 60 + seconds
    }

    fun decodeStatus(raw: ByteArray): Status {
        validate(raw)
        if (command(raw) != CMD_STATUS || raw.size != 5 + STATUS_LEN) throw MccProtocolException("not a status frame")
        val d = 4
        return Status(
            state = u(raw, d),
            hours = u(raw, d + 1),
            minutes = u(raw, d + 2),
            seconds = u(raw, d + 3),
            speedByte = u(raw, d + 4),
            celsius = u(raw, d + 5),
            power = u(raw, d + 6),
            bowlCelsius = u(raw, d + 7),
            product = (u(raw, d + 8) shl 8) or u(raw, d + 9),
            vendorVersion = u(raw, d + 10),
            version = u(raw, d + 11),
            softwareVersion = u(raw, d + 12),
            voltage = u(raw, d + 13),
            bowlPresent = u(raw, d + 14) != 0,
            bowlLocked = u(raw, d + 15) != 0,
            error = u(raw, d + 16),
        )
    }

    /** Weight frame (09): bowl present, sign, grams (decodeWeightByK25). */
    class Weight(val bowlPresent: Boolean, val grams: Int)

    fun decodeWeight(raw: ByteArray): Weight {
        validate(raw)
        if (command(raw) != CMD_WEIGHT || raw.size != 5 + WEIGHT_LEN) throw MccProtocolException("not a weight frame")
        val grams = (u(raw, 6) shl 8) or u(raw, 7)
        return Weight(bowlPresent = u(raw, 4) != 0, grams = if (u(raw, 5) != 0) -grams else grams)
    }

    fun errorMessage(code: Int): String = when (code) {
        // The error byte is the E number of the manual and of the stock app (E01, E02… E19).
        ERR_LID_OPEN -> tr("E01 Couvercle ouvert : la base s'est arrêtée")
        ERR_BOWL_REMOVED -> tr("E02 Bol retiré ou capteur de température non détecté : la base s'est arrêtée")
        3 -> tr("E03 Moteur bloqué : trop de contenu dans le bol. Réduisez la quantité ou coupez plus petit, puis relancez.")
        4 -> tr("E04 Température trop haute : bol vide ou trop peu de contenu. Ajoutez des aliments.")
        5 -> tr("E05 Moteur trop chaud : laissez-le refroidir avant de relancer.")
        7 -> tr("E07 Changement de vitesse bloqué : arrêtez puis relancez.")
        8 -> tr("E08 Capteur de température du moteur non détecté : arrêtez puis relancez.")
        11 -> tr("E11 Vitesse au-dessus de 4 avec une température trop haute")
        12 -> tr("E12 Balance en surcharge : plus de 5 kg sur la base à l'allumage. Allégez puis rallumez.")
        ERR_HEARTBEAT -> tr("E19 La base n'a plus reçu de signe de vie de Toque : elle s'est arrêtée")
        else -> tr("Erreur de la base E%02d", code)
    }
}

/**
 * Splits the byte stream of the K3502 into frames. The frames have different lengths (the length
 * byte says how many data bytes follow), so [FixedFrameParser] does not fit. Reassembles fragments,
 * accepts glued frames, resynchronises after corrupted bytes.
 */
class K3502StreamParser : FrameParser {
    private val buffer = ByteArray(5 + K3502.MAX_DATA)
    private var count = 0
    override var discardedBytes = 0L
        private set
    override var invalidFrames = 0L
        private set

    override fun reset() {
        count = 0
    }

    private fun dropFirst() {
        System.arraycopy(buffer, 1, buffer, 0, count - 1)
        count--
        discardedBytes++
    }

    override fun feed(data: ByteArray, length: Int, out: MutableList<ByteArray>): MutableList<ByteArray> {
        for (i in 0 until length) {
            buffer[count++] = data[i]
            while (count > 0) {
                if ((buffer[0].toInt() and 0xFF) != K3502.HEAD0) { dropFirst(); continue }
                if (count < 2) break
                if ((buffer[1].toInt() and 0xFF) != K3502.HEAD1) { invalidFrames++; dropFirst(); continue }
                if (count < 4) break
                val len = buffer[3].toInt() and 0xFF
                if (len > K3502.MAX_DATA) { invalidFrames++; dropFirst(); continue }
                val size = 5 + len
                if (count < size) break
                val candidate = buffer.copyOf(size)
                try {
                    K3502.validate(candidate)
                } catch (_: MccProtocolException) {
                    invalidFrames++
                    dropFirst()
                    continue
                }
                out.add(candidate)
                System.arraycopy(buffer, size, buffer, 0, count - size)
                count -= size
            }
        }
        return out
    }
}

/**
 * Codec of the Carbone K3502. Toque's controller asks, every [framePeriodMs], for the frame that
 * expresses the wanted setting (like the Lidl robots). The K3502 base wants separate commands
 * instead, so this codec keeps state and translates:
 *  - a new active setting -> parameters (08), then start (01 01 01) if the base is not running;
 *  - the same active setting -> heartbeat (0E 01 01) once a second, and the parameters again
 *    once a second while the base status does not show them yet (as the stock app does);
 *  - rest -> reset (01 01 00) once a second while the base still runs or is paused, else nothing;
 *  - tare at rest -> scale enter/tare (06 01 01).
 * [encodeTx] may thus return several frames glued together, or no byte at all.
 *
 * The base sends its status once a second; the weight comes in its own frame, and only while the
 * scale is open. [decodeRx] keeps the last of each and returns them merged.
 */
/** Telemetry scale state while the K3502 scale is closed: the weight shown is meaningless. */
const val SCALE_CLOSED = "closed"

class K3502Codec(
    private val framePeriodMs: Long = 200,
    /**
     * False: listen only, nothing is ever written to the base (first trials on a real robot).
     * Read at every frame, so the switch can change while Toque runs.
     */
    private val commandsEnabled: () -> Boolean = { true },
) : BoardCodec {
    /** True once a command has been written: from then on a stop is always sent. */
    private var everSent = false
    private val ticksPerSecond = (1000 / framePeriodMs).toInt().coerceAtLeast(1)

    private var lastStatus: K3502.Status? = null
    private var lastWeight: K3502.Weight? = null
    private var scaleOpen = false
    /** Asked by the scale screen when it closes: sent at the next frame at rest. */
    private var leaveScalePending = false

    /** Parameters last sent (speed byte, celsius, power), null at rest. */
    private var sentParams: Triple<Int, Int, Int>? = null
    private var ticksSinceHeartbeat = 0
    private var ticksSinceResend = 0

    override val id: String get() = "k3502"
    override fun newRxParser(): FrameParser = K3502StreamParser()

    @Synchronized
    override fun decodeRx(raw: ByteArray): Telemetry {
        K3502.validate(raw)
        when (K3502.command(raw)) {
            K3502.CMD_STATUS -> lastStatus = K3502.decodeStatus(raw)
            K3502.CMD_WEIGHT -> lastWeight = K3502.decodeWeight(raw)
            else -> throw MccProtocolException("unknown frame from the base: ${K3502.command(raw)}")
        }
        return telemetry(raw)
    }

    private fun telemetry(raw: ByteArray): Telemetry {
        val s = lastStatus
        val warnings = ArrayList<String>(1)
        if (s == null) warnings.add("Poids reçu avant le premier état de la base")
        if (s != null && s.product != K3502.PRODUCT) warnings.add("Numéro de produit inattendu")
        val running = s?.running == true
        val speedByte = s?.speedByte ?: 0
        val motorOn = running && speedByte > 0
        val heaterOn = running && (s?.celsius ?: 0) > 0 && (s?.power ?: 0) > 0
        val error = s?.error ?: 0
        val stopped = s?.state == K3502.STATE_SAFETY_STOP
        val speed = K3502.toqueSpeed(speedByte)
        val celsius = s?.celsius ?: 0
        return Telemetry(
            raw = raw.copyOf(),
            status = s?.state ?: 0,
            motorHeaterState = when {
                motorOn && heaterOn -> 1
                heaterOn -> 2
                motorOn -> 3
                else -> 0
            },
            motorOn = motorOn,
            heaterOn = heaterOn,
            // The base does not say whether the weight is stable: always usable, like the Smart.
            scaleStable = true,
            direction = Direction.CLOCKWISE,
            errorDetected = error != 0 || stopped,
            errorCode = error,
            androidErrorCode = error,
            aboveTargetTemperature = false,
            bowlNtcDetected = s?.bowlPresent ?: (lastWeight?.bowlPresent ?: false),
            lidOpen = error == K3502.ERR_LID_OPEN || (s != null && !s.bowlLocked),
            extendedState = s?.state ?: 0,
            targetSpeedLevel = speed,
            targetRpm = 0,
            actualRpm = 0,
            targetTemperatureLevel = Mcc.levelAtMost(celsius),
            targetTemperature = celsius,
            actualTemperature = s?.bowlCelsius ?: 0,
            // Weight frames come only while the scale is open: the last one is stale once it closes.
            weight = if (scaleOpen) lastWeight?.grams?.takeIf { it != K3502.WEIGHT_NO_BOWL } ?: 0 else 0,
            firmwareVersion = ((s?.version ?: 0) shl 8) or (s?.softwareVersion ?: 0),
            scaleStateRaw = if (scaleOpen) 2 else 0,
            scaleState = if (scaleOpen) "normal" else SCALE_CLOSED,
            calibrationStep = 0,
            unknownByte24 = 0,
            warnings = warnings,
            reportedSpeedLevel = speed,
        )
    }

    override fun supports(operation: Operation): Boolean = operation in SUPPORTED

    override fun accepts(
        operation: Operation, speed: Int, temperatureLevel: Int, direction: Direction,
        program: SmartProgram?, smartLevel: Int?, programCelsius: Int?, heatIntensity: Int?,
    ): Boolean = refusal(operation, speed, temperatureLevel, direction, program, smartLevel, programCelsius, heatIntensity) == null

    private fun refusal(
        operation: Operation, speed: Int, temperatureLevel: Int, direction: Direction,
        program: SmartProgram? = null, smartLevel: Int? = null, programCelsius: Int? = null,
        heatIntensity: Int? = null,
    ): String? {
        if (program != null || smartLevel != null) return "réglage propre au Monsieur Cuisine Smart"
        if (operation !in SUPPORTED) return "opération non prise en charge par le K3502 : $operation"
        if (speed !in 0..10) return "vitesse hors plage 0..10"
        if (temperatureLevel !in 0..19) return "niveau de température hors plage 0..19"
        if (operation == Operation.STOP) return null
        // Toque sends manual heating without stirring as STEAM at speed 0 (Programs.manualOperation).
        if (operation == Operation.STEAM && speed != 0) return "vapeur : seulement la chauffe lame à l'arrêt sur le K3502"
        val celsius = programCelsius ?: Mcc.celsiusForLevel(temperatureLevel)
        if (celsius > K3502.MAX_CELSIUS) return "${celsius} °C : ${K3502.MAX_CELSIUS} °C au plus sur le K3502"
        if (programCelsius != null && programCelsius < 0) return "température hors plage"
        // Reverse rotation exists in the stock app (2-byte speed command) but was never captured.
        if (direction == Direction.COUNTER_CLOCKWISE && speed > 0) return "sens inverse pas encore relevé sur le K3502"
        if (speed == 0 && celsius == 0) return "réglage sans effet"
        if (heatIntensity != null) {
            if (celsius == 0) return "intensité de chauffe sans température"
            if (heatIntensity !in K3502.MIN_INTENSITY..K3502.MAX_INTENSITY)
                return "intensité de chauffe hors plage ${K3502.MIN_INTENSITY}..${K3502.MAX_INTENSITY}"
        }
        return null
    }

    /** No speed measurement: let the blade stop before starting again. */
    override val stopSettleMs: Long get() = 2_000
    /** With the scale open the base sends weights instead of its status: tare only at rest. */
    override val tareOnlyAtRest: Boolean get() = true

    @Synchronized
    override fun leaveScale() {
        if (scaleOpen) leaveScalePending = true
    }
    override fun errorMessage(code: Int): String = K3502.errorMessage(code)

    @Synchronized
    override fun encodeTx(
        operation: Operation, speed: Int, temperatureLevel: Int, direction: Direction, tare: Boolean, durationS: Int,
        program: SmartProgram?, smartLevel: Int?, programCelsius: Int?, heatIntensity: Int?,
    ): ByteArray {
        refusal(operation, speed, temperatureLevel, direction, program, smartLevel, programCelsius, heatIntensity)?.let { throw IllegalArgumentException(it) }
        if (!commandsEnabled()) return ByteArray(0)
        ticksSinceHeartbeat++
        ticksSinceResend++
        val s = lastStatus
        if (operation == Operation.STOP) {
            sentParams = null
            val out = ArrayList<ByteArray>(2)
            val baseBusy = s != null && (s.running || s.state == K3502.STATE_PAUSED)
            if (baseBusy && ticksSinceResend >= ticksPerSecond) {
                out.add(K3502.run(K3502.RUN_RESET))
                ticksSinceResend = 0
            }
            if (tare) {
                out.add(K3502.scale(true))
                scaleOpen = true
            } else if (leaveScalePending && scaleOpen) {
                // Like the stock app: leave the scale, then reset, or the next start lags 2-3 s.
                out.add(K3502.scale(false))
                out.add(K3502.run(K3502.RUN_RESET))
                scaleOpen = false
                lastWeight = null
            }
            leaveScalePending = false
            return join(out)
        }
        require(!tare) { "tare seulement au repos" }
        val celsius = programCelsius ?: Mcc.celsiusForLevel(temperatureLevel)
        val power = if (celsius == 0) 0 else heatIntensity ?: K3502.powerFor(celsius)
        val wanted = Triple(K3502.speedByte(speed), celsius, power)
        val out = ArrayList<ByteArray>(3)
        if (scaleOpen) {
            // The base reports weights instead of its status while the scale is open.
            out.add(K3502.scale(false))
            out.add(K3502.run(K3502.RUN_RESET))
            scaleOpen = false
            lastWeight = null
        }
        leaveScalePending = false
        val baseMatches = s != null && s.running &&
            s.speedByte == wanted.first && s.celsius == wanted.second && s.power == wanted.third
        if (wanted != sentParams || (!baseMatches && ticksSinceResend >= ticksPerSecond)) {
            out.add(K3502.params(wanted.first, wanted.second, wanted.third))
            if (s == null || !s.running) out.add(K3502.run(K3502.RUN_START))
            sentParams = wanted
            ticksSinceResend = 0
        }
        if (ticksSinceHeartbeat >= ticksPerSecond) {
            out.add(K3502.heartbeat())
            ticksSinceHeartbeat = 0
        }
        return join(out)
    }

    @Synchronized
    override fun stopFrame(direction: Direction): ByteArray {
        sentParams = null
        if (!everSent && !commandsEnabled()) return ByteArray(0)
        everSent = true
        return K3502.run(K3502.RUN_RESET)
    }

    private fun join(frames: List<ByteArray>): ByteArray {
        if (frames.isNotEmpty()) everSent = true
        if (frames.size == 1) return frames[0]
        val out = ByteArray(frames.sumOf { it.size })
        var at = 0
        for (f in frames) {
            System.arraycopy(f, 0, out, at, f.size)
            at += f.size
        }
        return out
    }

    companion object {
        private val SUPPORTED = setOf(Operation.STOP, Operation.STANDARD, Operation.STEAM)
    }
}
