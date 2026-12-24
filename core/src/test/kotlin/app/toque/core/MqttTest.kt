package app.toque.core

import app.toque.core.json.Json
import app.toque.core.json.obj
import app.toque.core.json.str
import app.toque.core.machine.JobState
import app.toque.core.machine.LinkState
import app.toque.core.machine.Snapshot
import app.toque.core.mqtt.MiniMqtt
import app.toque.core.mqtt.RobotStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MqttTest {
    @Test fun connectPacketEncodesWillAndCredentials() {
        val m = MiniMqtt("192.0.2.10", 1883, "toque-test", "ha", "secret", "toque/availability", "offline", 60)
        val p = m.connectPacket()
        assertEquals(0x10, p[0].toInt() and 0xFF)
        val ascii = String(p, Charsets.UTF_8)
        assertTrue(ascii.contains("MQTT"))
        assertTrue(ascii.contains("toque-test"))
        assertTrue(ascii.contains("toque/availability"))
        assertTrue(ascii.contains("offline"))
        assertTrue(ascii.contains("ha"))
        assertTrue(ascii.contains("secret"))
    }

    @Test fun statusAndDiscoveryMatchHomeAssistantSchemaForDefaultAndCustomPrefixes() {
        val s = Snapshot(
            link = LinkState.READY,
            jobState = JobState.RUNNING.name,
            jobLabel = "Manual",
            actualTempC = 85,
            targetTempC = 100,
            jobTempC = 120,
            speedLevel = 2,
            weightG = 420,
            remainingMs = 45_200,
            lidOpen = false,
        )
        val vals = RobotStatus.values(s)
        assertEquals("running", vals["status"])
        assertEquals("Manual", vals["program"])
        assertEquals("85", vals["temperature"])
        assertEquals("100", vals["target_temperature"]) // matches reported target (M3)
        assertEquals("2", vals["speed"])
        assertEquals("420", vals["weight"])
        assertEquals("46", vals["remaining"])
        assertEquals("OFF", vals["lid"])
        assertEquals("none", vals["fault"])

        val disc = RobotStatus.discovery("toque", "0.15.0", "Monsieur Cuisine Smart")
        assertEquals(14, disc.size)
        val statusCfg = Json.parse(disc["homeassistant/sensor/toque/status/config"]!!).obj()
        assertEquals("toque/status", statusCfg.str("state_topic"))
        assertEquals("toque/availability", statusCfg.str("availability_topic"))

        // Drop-in Camybrith compatibility when prefix is set to "camybrith"
        val camy = RobotStatus.discovery("camybrith", "0.15.0", "Monsieur Cuisine Smart")
        val camyCfg = Json.parse(camy["homeassistant/sensor/camybrith_camybrith/status/config"]!!).obj()
        assertEquals("camybrith/status", camyCfg.str("state_topic"))
        assertEquals("camybrith_camybrith_status", camyCfg.str("unique_id"))

        // Custom prefix
        val custom = RobotStatus.discovery("kitchen/robot", "0.15.0", "Monsieur Cuisine Smart")
        assertTrue(custom.containsKey("homeassistant/sensor/toque_kitchen_robot/status/config"))
        val customCfg = Json.parse(custom["homeassistant/sensor/toque_kitchen_robot/status/config"]!!).obj()
        assertEquals("toque_kitchen_robot_status", customCfg.str("unique_id"))

        val imgCfg = Json.parse(disc["homeassistant/image/toque/recipe_image/config"]!!).obj()
        assertEquals("toque/recipe_image", imgCfg.str("image_topic"))
        assertEquals("b64", imgCfg.str("image_encoding"))

        // M8: topic sanitization & publish validation
        assertEquals("kitchen/robot", RobotStatus.sanitizeBaseTopic(" /kitchen//robot+#/ "))
        assertEquals(RobotStatus.DEFAULT_TOPIC, RobotStatus.sanitizeBaseTopic("+#/"))
        try {
            MiniMqtt.validatePublishTopic("bad/+/topic")
            fail("wildcard + must be rejected")
        } catch (_: IllegalArgumentException) {}
        try {
            MiniMqtt.validatePublishTopic("bad/#")
            fail("wildcard # must be rejected")
        } catch (_: IllegalArgumentException) {}
    }

    @Test fun liveBrokerPingRespAndGracefulVsAbortDisconnect() {
        val seenTypes = CopyOnWriteArrayList<Int>()
        val respondPing = java.util.concurrent.atomic.AtomicBoolean(true)
        val done = CountDownLatch(1)
        val srv = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val t = Thread {
            try {
                while (!srv.isClosed) {
                    val sock = srv.accept()
                    Thread {
                        try {
                            val inp = DataInputStream(sock.getInputStream())
                            val out = sock.getOutputStream()
                            while (true) {
                                val h = inp.readUnsignedByte()
                                seenTypes += h
                                var mult = 1
                                var rem = 0
                                while (true) {
                                    val b = inp.readUnsignedByte()
                                    rem += (b and 0x7F) * mult
                                    if (b and 0x80 == 0) break
                                    mult *= 128
                                }
                                if (rem > 0) inp.readFully(ByteArray(rem))
                                when (h) {
                                    0x10 -> { out.write(byteArrayOf(0x20, 0x02, 0x00, 0x00)); out.flush() }
                                    0xC0 -> if (respondPing.get()) { out.write(byteArrayOf(0xD0.toByte(), 0x00)); out.flush() }
                                    0xE0 -> { done.countDown(); break }
                                }
                            }
                        } catch (_: Exception) {
                        } finally {
                            try { sock.close() } catch (_: Exception) {}
                        }
                    }.start()
                }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }

        try {
            // 1. Healthy broker: connect, publish, ping (consumes PINGRESP), graceful close sends DISCONNECT (0xE0)
            val m1 = MiniMqtt("127.0.0.1", srv.localPort, "test-1", willTopic = "camybrith/availability")
            m1.connect(2_000)
            m1.publish("camybrith/status", "idle")
            m1.ping(1_000)
            m1.close()
            assertTrue("graceful close must send DISCONNECT", done.await(2, TimeUnit.SECONDS))
            assertTrue(0xC0 in seenTypes)
            assertTrue(0xE0 in seenTypes)

            // 2. Stalled broker ignoring PINGREQ -> ping() throws IOException, abort() drops socket without DISCONNECT
            seenTypes.clear()
            respondPing.set(false)
            val m2 = MiniMqtt("127.0.0.1", srv.localPort, "test-2", willTopic = "camybrith/availability")
            m2.connect(2_000)
            try {
                m2.ping(250)
                fail("missing PINGRESP must fail")
            } catch (_: IOException) {}
            m2.abort()
            Thread.sleep(150)
            assertFalse("abort must NOT send DISCONNECT so Last Will fires", 0xE0 in seenTypes)
        } finally {
            srv.close()
            t.interrupt()
        }
    }
}
