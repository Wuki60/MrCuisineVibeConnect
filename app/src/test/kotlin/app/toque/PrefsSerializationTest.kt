package app.toque

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import app.toque.core.json.Json
import app.toque.core.machine.JobKind
import app.toque.core.machine.Phase
import app.toque.core.machine.Setting
import app.toque.core.machine.JobSpec
import app.toque.core.machine.Verdict
import app.toque.core.protocol.Direction
import app.toque.core.protocol.Operation
import app.toque.core.robot.RobotProfiles
import app.toque.machine.Ipc
import app.toque.machine.MachineClient
import app.toque.machine.MachineConfig
import app.toque.machine.MachineService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

/**
 * Essais de sérialisation des préférences ([Prefs]) et de propagation IPC vers [MachineService] :
 * allers-retours avec caractères délimiteurs (`=`, `\n`, `,`, `\t`), relecture rétrocompatible
 * des anciens formats et remplacement de `MODE_MULTI_PROCESS` par des messages IPC explicites.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PrefsSerializationTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val raw get() = context.getSharedPreferences("toque", Context.MODE_PRIVATE)
    private var serviceController: ServiceController<MachineService>? = null

    @Before
    fun clearPrefs() {
        raw.edit().clear().commit()
        context.getSharedPreferences("base", Context.MODE_PRIVATE).edit().clear().commit()
        RobotProfiles.active = RobotProfiles.MC_CONNECT
    }

    @After
    fun tearDown() {
        try {
            serviceController?.destroy()
        } catch (_: Throwable) {
        }
        serviceController = null
        clearPrefs()
    }

    @Test
    fun programOrderRoundTripsDelimitersAndEmptyCases() {
        val prefs = Prefs(context)
        assertEquals(emptyList<String>(), prefs.programOrder)

        prefs.programOrder = emptyList()
        assertEquals(emptyList<String>(), Prefs(context).programOrder)

        val tricky = listOf(
            "STEAM",
            "a,b",
            "c\nd",
            "e=f",
            "g\th",
            "\"quoted\"\\slash",
            "[brackets]",
            "étuvée, à 100°C",
            "",
        )
        prefs.programOrder = tricky

        val stored = raw.getString("programOrder", null)
        assertNotNull(stored)
        assertTrue(stored!!.startsWith("["))
        assertTrue(Json.parse(stored) is List<*>)
        assertEquals(tricky, Prefs(context).programOrder)
    }

    @Test
    fun programOrderReadsLegacyCommaSeparatedFormat() {
        raw.edit().putString("programOrder", "STEAM,TOAST,KNEAD").commit()
        assertEquals(listOf("STEAM", "TOAST", "KNEAD"), Prefs(context).programOrder)

        raw.edit().putString("programOrder", "STEAM,,KNEAD,").commit()
        assertEquals(listOf("STEAM", "KNEAD"), Prefs(context).programOrder)

        raw.edit().putString("programOrder", "").commit()
        assertEquals(emptyList<String>(), Prefs(context).programOrder)

        // Chaîne héritée commençant par `[` mais non JSON : repli propre sur la virgule.
        raw.edit().putString("programOrder", "[a,b]").commit()
        assertEquals(listOf("[a", "b]"), Prefs(context).programOrder)
    }

    @Test
    fun sitePendingFavoritesRoundTripsDelimitersAndEmptyMap() {
        val prefs = Prefs(context)
        assertEquals(emptyMap<String, Boolean>(), prefs.sitePendingFavorites)

        prefs.sitePendingFavorites = emptyMap()
        assertEquals(emptyMap<String, Boolean>(), Prefs(context).sitePendingFavorites)

        val tricky = linkedMapOf(
            "toqueapp-12" to true,
            "a=b" to false,
            "c\nd\re" to true,
            "f,g\th" to false,
            "{k}\"\\v" to true,
        )
        prefs.sitePendingFavorites = tricky

        val stored = raw.getString("sitePendingFavorites", null)
        assertNotNull(stored)
        assertTrue(stored!!.startsWith("{"))
        assertTrue(Json.parse(stored) is Map<*, *>)
        assertEquals(tricky, Prefs(context).sitePendingFavorites)
    }

    @Test
    fun sitePendingFavoritesReadsLegacyNewlineEqualsFormat() {
        raw.edit()
            .putString("sitePendingFavorites", "toqueapp-12=1\ntoqueapp-7=0\n=1\ninvalide\ntoqueapp-9=autre")
            .commit()
        assertEquals(
            mapOf("toqueapp-12" to true, "toqueapp-7" to false, "toqueapp-9" to false),
            Prefs(context).sitePendingFavorites,
        )

        raw.edit().putString("sitePendingFavorites", "").commit()
        assertEquals(emptyMap<String, Boolean>(), Prefs(context).sitePendingFavorites)

        // Chaîne non JSON commençant par `{` : repli sur l'ancien format.
        raw.edit().putString("sitePendingFavorites", "{legacy=1").commit()
        assertEquals(mapOf("{legacy" to true), Prefs(context).sitePendingFavorites)
    }

    @Test
    fun siteLinksRoundTripsDelimitersAndLargeLongs() {
        val prefs = Prefs(context)
        assertEquals(emptyMap<String, Long>(), prefs.siteLinks)

        prefs.siteLinks = emptyMap()
        assertEquals(emptyMap<String, Long>(), Prefs(context).siteLinks)

        val tricky = linkedMapOf(
            "perso-1" to 42L,
            "clé=1\n2,3\t4" to 9_000_000_000L,
            "{x}\"\\y" to 0L,
            "max" to Long.MAX_VALUE,
            "min" to Long.MIN_VALUE,
        )
        prefs.siteLinks = tricky

        val stored = raw.getString("siteLinks", null)
        assertNotNull(stored)
        assertTrue(stored!!.startsWith("{"))
        assertTrue(Json.parse(stored) is Map<*, *>)
        assertEquals(tricky, Prefs(context).siteLinks)
    }

    @Test
    fun siteLinksReadsLegacyNewlineEqualsFormat() {
        raw.edit()
            .putString("siteLinks", "perso-1=42\nperso-2=99\nperso-bad=abc\n")
            .commit()
        assertEquals(
            mapOf("perso-1" to 42L, "perso-2" to 99L),
            Prefs(context).siteLinks,
        )

        raw.edit().putString("siteLinks", "").commit()
        assertEquals(emptyMap<String, Long>(), Prefs(context).siteLinks)

        raw.edit().putString("siteLinks", "{legacy=77").commit()
        assertEquals(mapOf("{legacy" to 77L), Prefs(context).siteLinks)
    }

    @Test
    fun stringSetsAndGuidedTitlePreserveDelimiters() {
        val prefs = Prefs(context)
        val trickySet = setOf("a=b", "c\nd", "e,f", "g\th", "id|0|m>p")
        prefs.hiddenPrograms = trickySet
        prefs.reviewedSteps = trickySet
        prefs.adaptedSteps = trickySet
        prefs.sitePublic = trickySet
        prefs.siteKeepLocal = trickySet
        prefs.guidedTitle = "perso-1\tSoupe = légumes, maison\n2"

        val reopened = Prefs(context)
        assertEquals(trickySet, reopened.hiddenPrograms)
        assertEquals(trickySet, reopened.reviewedSteps)
        assertEquals(trickySet, reopened.adaptedSteps)
        assertEquals(trickySet, reopened.sitePublic)
        assertEquals(trickySet, reopened.siteKeepLocal)
        assertEquals("perso-1\tSoupe = légumes, maison\n2", reopened.guidedTitle)
    }

    @Test
    fun machineConfigBundleRoundTripPreservesAllFields() {
        val original = MachineConfig(
            mode = Prefs.Mode.TWIN,
            language = "en",
            twinHost = "10.0.2.2",
            twinPort = 9999,
            robotId = RobotProfiles.MC_SMART.id,
            serialDevice = "/dev/ttyMT1",
            vendorPackage = "com.tecpal.device.mc30",
            requireBowl = true,
            invertBowl = true,
            hotRamp = false,
            bowlAutoZero = false,
            emptyBowlG = 1234,
        )
        val decoded = Ipc.bundleToConfig(Ipc.configToBundle(original))
        assertEquals(original, decoded)
        assertNull(Ipc.bundleToConfig(null))
        assertNull(Ipc.bundleToConfig(Bundle()))
    }

    @Test
    fun machineClientPropagatesPrefsChangesOverIpcWithoutMultiProcessPrefs() {
        val prefs = Prefs(context)
        prefs.mode = Prefs.Mode.DEMO
        prefs.robotId = RobotProfiles.MC_CONNECT.id
        prefs.requireBowl = false
        prefs.invertBowl = false

        serviceController = bindMachineService(context)
        val client = MachineClient(context)
        client.connect()
        waitFor("base simulée prête") { client.snapshot.ready }
        assertTrue(client.snapshot.bowlDetected)

        // 1. Changement explicite avec reconfigure : invertBowl + requireBowl propagés via Ipc.RECONFIGURE.
        prefs.requireBowl = true
        prefs.invertBowl = true
        var reconfigVerdict: Verdict? = null
        client.reconfigure { reconfigVerdict = it }
        waitFor("reconfigure accepté") { reconfigVerdict != null }
        assertTrue(reconfigVerdict!!.ok)
        waitFor("bol vu absent après inversion") { client.snapshot.ready && !client.snapshot.bowlDetected }

        val job = JobSpec(
            kind = JobKind.MANUAL,
            label = "Essai",
            phases = listOf(Phase(Setting(Operation.STANDARD, speed = 1, temperatureLevel = 0, direction = Direction.CLOCKWISE), 5_000)),
            totalMs = 5_000,
            cyclic = false,
        )
        var refused: Verdict? = null
        client.start(job) { refused = it }
        waitFor("démarrage refusé sans bol") { refused != null }
        assertFalse(refused!!.ok)
        assertTrue(refused!!.has("bowl"))

        // 2. Changement de préférence sans appeler reconfigure : propagé par Ipc.UPDATE_CONFIG à chaud.
        prefs.invertBowl = false
        waitFor("bol détecté après mise à jour IPC") { client.snapshot.bowlDetected }

        var accepted: Verdict? = null
        client.start(job) { accepted = it }
        waitFor("démarrage accepté avec bol détecté") { accepted != null }
        assertTrue(accepted!!.ok)

        var stopped: Verdict? = null
        client.stop { stopped = it }
        waitFor("arrêt terminé") { stopped != null && !client.snapshot.busy }

        // 3. Changement de robot propagé par IPC vers :machine sans relire SharedPreferences.
        prefs.robotId = RobotProfiles.MC_SMART.id
        waitFor("profil Smart actif dans le service machine") { RobotProfiles.active === RobotProfiles.MC_SMART }
        prefs.robotId = RobotProfiles.MC_CONNECT.id
        waitFor("retour au profil Connect dans le service machine") { RobotProfiles.active === RobotProfiles.MC_CONNECT }
    }

    @Test
    fun basePrefsRemainsIsolatedFromToquePrefs() {
        val base = context.getSharedPreferences("base", Context.MODE_PRIVATE)
        base.edit().putBoolean("bowlBitSeated", false).commit()
        val prefs = Prefs(context)
        prefs.invertBowl = true

        assertFalse(raw.contains("bowlBitSeated"))
        assertFalse(base.contains("invertBowl"))
        assertFalse(base.getBoolean("bowlBitSeated", true))
    }

    @Test
    fun machineServiceAppliesConfigFromStartIntentExtrasOverStoredPrefs() {
        val prefs = Prefs(context)
        prefs.mode = Prefs.Mode.DEMO
        prefs.robotId = RobotProfiles.MC_CONNECT.id
        prefs.invertBowl = false

        serviceController = bindMachineService(context)
        val service = serviceController!!.get()
        val client = MachineClient(context)
        client.connect()
        waitFor("base simulée prête") { client.snapshot.ready }
        assertTrue(client.snapshot.bowlDetected)

        // L'Intent de démarrage porte invertBowl=true alors que SharedPreferences a toujours false :
        // preuve que :machine prend sa configuration de l'IPC sans relire le fichier XML.
        val overrideConfig = MachineConfig.fromPrefs(prefs).copy(invertBowl = true)
        service.onStartCommand(
            Intent(context, MachineService::class.java).putExtra(Ipc.EXTRA_CONFIG, Ipc.configToBundle(overrideConfig)),
            0,
            1,
        )
        waitFor("inversion appliquée via Intent IPC") { !client.snapshot.bowlDetected }
    }
}
