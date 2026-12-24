package app.toque.core.mqtt

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Client MQTT 3.1.1 minimal, en publication seule (QoS 0). Toque n'écoute aucun sujet : rien
 * de ce qui arrive du réseau ne peut commander le robot par MQTT.
 *
 * - [ping] attend activement le PINGRESP du courtier (détecte un courtier figé ou coupé).
 * - [abort] ferme la socket sans verrou ni paquet DISCONNECT : débloque toute écriture figée
 *   et laisse le courtier publier le testament « offline ».
 * - [close] envoie DISCONNECT avant de fermer (arrêt volontaire après publication de « offline »).
 */
class MiniMqtt(
    private val host: String,
    private val port: Int,
    private val clientId: String,
    private val user: String? = null,
    private val password: String? = null,
    private val willTopic: String? = null,
    private val willPayload: String = "offline",
    val keepAliveSec: Int = 60,
) {
    private val writeLock = Any()
    @Volatile private var socket: Socket? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var inp: DataInputStream? = null

    val connected: Boolean get() = socket?.isConnected == true && socket?.isClosed == false

    fun connect(timeoutMs: Int = 5_000) {
        abort()
        if (willTopic != null) validatePublishTopic(willTopic)
        val packetBytes = connectPacket()
        val s = Socket()
        socket = s // immédiatement annulable par abort() pendant la connexion TCP / CONNACK
        try {
            s.connect(InetSocketAddress(host, port), timeoutMs)
            s.soTimeout = timeoutMs
            s.tcpNoDelay = true
            val o = s.getOutputStream()
            val input = DataInputStream(s.getInputStream())
            o.write(packetBytes)
            o.flush()
            val head = input.readUnsignedByte()
            val remLen = readRemainingLength(input)
            if (head != 0x20 || remLen != 2) throw IOException("réponse inattendue du courtier")
            val body = ByteArray(2).also { input.readFully(it) }
            when (body[1].toInt() and 0xFF) {
                0 -> Unit
                4, 5 -> throw IOException("identifiant ou mot de passe refusé")
                else -> throw IOException("connexion refusée (code ${body[1].toInt() and 0xFF})")
            }
            if (socket !== s) throw IOException("connexion annulée")
            out = o
            inp = input
        } catch (e: Exception) {
            if (socket === s) socket = null
            try { s.close() } catch (_: Exception) {}
            throw e
        }
    }

    fun publish(topic: String, payload: String, retain: Boolean = true, writeTimeoutMs: Long = 10_000) {
        validatePublishTopic(topic)
        val body = ByteArrayOutputStream()
        writeString(body, topic)
        body.write(payload.toByteArray(Charsets.UTF_8))
        val bytes = packet(0x30 or (if (retain) 1 else 0), body.toByteArray())
        val guard = watchdog.schedule({ abort() }, writeTimeoutMs, TimeUnit.MILLISECONDS)
        try {
            synchronized(writeLock) {
                val o = out ?: throw IOException("non connecté")
                o.write(bytes)
                o.flush()
            }
        } finally {
            guard.cancel(false)
        }
    }

    /** Envoie PINGREQ et attend PINGRESP dans [ackTimeoutMs] (horloge monotone). */
    fun ping(ackTimeoutMs: Int = 5_000) {
        synchronized(writeLock) {
            val s = socket ?: throw IOException("non connecté")
            val o = out ?: throw IOException("non connecté")
            val input = inp ?: throw IOException("non connecté")
            o.write(byteArrayOf(0xC0.toByte(), 0))
            o.flush()
            val deadlineNs = System.nanoTime() + ackTimeoutMs * 1_000_000L
            while (true) {
                val remainMs = ((deadlineNs - System.nanoTime()) / 1_000_000L).toInt()
                if (remainMs <= 0) throw IOException("délai PINGRESP dépassé")
                s.soTimeout = remainMs.coerceAtLeast(1)
                val head = input.readUnsignedByte()
                val remLen = readRemainingLength(input)
                if (remLen > MAX_INCOMING_PACKET) throw IOException("paquet courtier trop grand")
                if (remLen > 0) skipFully(input, remLen)
                if (head == 0xD0 && remLen == 0) return
            }
        }
    }

    /** Arrêt volontaire propre : envoie DISCONNECT (le testament n'est pas publié). */
    fun close() {
        val s = socket
        val o = out
        socket = null
        out = null
        inp = null
        try { o?.write(byteArrayOf(0xE0.toByte(), 0)); o?.flush() } catch (_: Exception) {}
        try { s?.close() } catch (_: Exception) {}
    }

    /** Rupture immédiate sans verrou ni DISCONNECT : débloque toute I/O et déclenche le testament. */
    fun abort() {
        val s = socket
        socket = null
        out = null
        inp = null
        try { s?.close() } catch (_: Exception) {}
    }

    internal fun connectPacket(): ByteArray {
        val b = ByteArrayOutputStream()
        writeString(b, "MQTT")
        b.write(4) // MQTT 3.1.1
        var flags = 0x02 // session propre
        if (willTopic != null) flags = flags or 0x04 or 0x20 // testament conservé, QoS 0
        if (!user.isNullOrEmpty()) flags = flags or 0x80
        if (!user.isNullOrEmpty() && !password.isNullOrEmpty()) flags = flags or 0x40
        b.write(flags)
        b.write(keepAliveSec ushr 8); b.write(keepAliveSec and 0xFF)
        writeString(b, clientId)
        if (willTopic != null) { writeString(b, willTopic); writeString(b, willPayload) }
        if (!user.isNullOrEmpty()) writeString(b, user)
        if (!user.isNullOrEmpty() && !password.isNullOrEmpty()) writeString(b, password)
        return packet(0x10, b.toByteArray())
    }

    companion object {
        const val MAX_UTF8_BYTES = 65_535
        const val MAX_REMAINING_LENGTH = 268_435_455
        private const val MAX_INCOMING_PACKET = 65_536
        private val watchdog = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "toque-mqtt-watchdog").apply { isDaemon = true }
        }

        fun validatePublishTopic(topic: String) {
            if (topic.isEmpty()) throw IllegalArgumentException("sujet MQTT vide")
            if (topic.any { it < ' ' || it == '\u007F' || it == '#' || it == '+' })
                throw IllegalArgumentException("caractère interdit dans le sujet MQTT")
            val bytes = topic.toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_UTF8_BYTES) throw IllegalArgumentException("sujet MQTT trop long")
        }

        internal fun packet(type: Int, body: ByteArray): ByteArray {
            if (body.size > MAX_REMAINING_LENGTH) throw IllegalArgumentException("paquet MQTT trop grand")
            val b = ByteArrayOutputStream(body.size + 5)
            b.write(type)
            var n = body.size
            do {
                var d = n % 128
                n /= 128
                if (n > 0) d = d or 0x80
                b.write(d)
            } while (n > 0)
            b.write(body)
            return b.toByteArray()
        }

        private fun readRemainingLength(input: DataInputStream): Int {
            var mult = 1
            var value = 0
            for (i in 0 until 4) {
                val encoded = input.readUnsignedByte()
                value += (encoded and 0x7F) * mult
                if (encoded and 0x80 == 0) return value
                mult *= 128
            }
            throw IOException("longueur MQTT invalide")
        }

        private fun skipFully(input: DataInputStream, count: Int) {
            var left = count
            val buf = ByteArray(minOf(count, 1024))
            while (left > 0) {
                val n = input.read(buf, 0, minOf(left, buf.size))
                if (n < 0) throw EOFException("fin de flux MQTT")
                left -= n
            }
        }

        private fun writeString(b: ByteArrayOutputStream, s: String) {
            if ('\u0000' in s) throw IllegalArgumentException("caractère nul interdit en MQTT")
            val bytes = s.toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_UTF8_BYTES) throw IllegalArgumentException("champ MQTT trop long (${bytes.size} octets)")
            b.write(bytes.size ushr 8); b.write(bytes.size and 0xFF)
            b.write(bytes)
        }
    }
}
