package app.toque

import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import app.toque.core.machine.Accessory
import app.toque.core.machine.Verdict
import app.toque.machine.MachineClient
import app.toque.machine.MachineService
import app.toque.ui.MainActivity
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket

/**
 * L'interface meurt après avoir libéré le port (mise à jour en cours de téléchargement) ; le processus machine
 * continue. L'interface relancée reprend le port, sauf si l'appli d'origine a la main.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w1024dp-h600dp-land-mdpi", application = ScreenshotApp::class)
class ResumePortAfterRestartTest {
    private var serviceController: ServiceController<MachineService>? = null
    private val app get() = RuntimeEnvironment.getApplication() as ScreenshotApp

    @After fun tearDown() {
        app.prefs.vendorSession = false
        try { serviceController?.destroy() } catch (_: Throwable) {}
        idle(2)
    }

    private fun idle(rounds: Int = 1) {
        repeat(rounds) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun waitFor(what: String, timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            assertTrue("attente trop longue : $what", System.currentTimeMillis() < end)
            idle()
        }
    }

    /** Une interface qui libère le port puis disparaît sans le rendre. */
    private fun suspendThenDie() {
        val service = Robolectric.buildService(MachineService::class.java).create().also { serviceController = it }.get()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java),
            service.onBind(Intent(app, MachineService::class.java)))
        val before = MachineClient(app).apply { connect() }
        waitFor("base simulée prête") { before.snapshot.ready }
        var released = false
        before.suspendPort { released = it.ok }
        waitFor("port libéré") { released && !before.snapshot.transportUp }
    }

    @Test fun aRestartedInterfaceTakesThePortBack() {
        suspendThenDie()
        val after = MachineClient(app).apply { connect() }
        waitFor("liaison rétablie") { after.snapshot.ready }
    }

    @Test fun aRestartedInterfaceRecoversTheLastCommittedMode() {
        val service = Robolectric.buildService(MachineService::class.java).create().also { serviceController = it }.get()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java),
            service.onBind(Intent(app, MachineService::class.java)))
        val before = MachineClient(app).apply { connect() }
        waitFor("base simulée prête") { before.snapshot.ready }
        val demoName = before.snapshot.transportName
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            var accepted = false
            // Simulate a lost UI process: the service accepts the request, but nobody saves it.
            before.reconfigureMode(Prefs.Mode.TWIN, "127.0.0.1", server.localPort) { accepted = it.ok }
            waitFor("jumeau provisoire") {
                accepted && before.snapshot.transportUp && before.snapshot.transportName.contains(":${server.localPort}")
            }
            var blocked: Verdict? = null
            before.turboDown(Accessory.BLADE) { blocked = it }
            waitFor("refus avant validation") { blocked != null }
            assertTrue(blocked?.has("configuring") == true)
            val after = MachineClient(app).apply { connect() }
            waitFor("retour à la démo") { after.snapshot.ready && after.snapshot.transportName == demoName }
        }
    }

    @Test fun aRestartedInterfaceRecoversTheLastCommittedBowlSettings() {
        val service = Robolectric.buildService(MachineService::class.java).create().also { serviceController = it }.get()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java),
            service.onBind(Intent(app, MachineService::class.java)))
        val before = MachineClient(app).apply { connect() }
        waitFor("bol détecté") { before.snapshot.ready && before.snapshot.bowlDetected }
        var accepted = false
        before.reconfigureBowl(requireBowl = true, invertBowl = true) { accepted = it.ok }
        waitFor("lecture inversée provisoire") { accepted && before.snapshot.ready && !before.snapshot.bowlDetected }
        var denied: Verdict? = null
        before.turboDown(Accessory.BLADE) { denied = it }
        waitFor("refus avant validation") { denied?.has("configuring") == true }
        val after = MachineClient(app).apply { connect() }
        waitFor("lecture du bol rétablie") { after.snapshot.ready && after.snapshot.bowlDetected }
    }

    @Test fun thePortStaysFreeWhileTheOriginalAppHasIt() {
        suspendThenDie()
        app.prefs.vendorSession = true
        val after = MachineClient(app).apply { connect() }
        waitFor("état reçu") { after.heard }
        val end = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < end) idle()
        assertFalse(after.snapshot.transportUp)
    }

    /** Retour de l'appli d'origine : elle garde le port jusqu'à ce qu'elle soit vraiment arrêtée. */
    @Test fun thePortComesBackOnceTheOriginalAppIsStopped() {
        suspendThenDie()
        app.prefs.vendorSession = true
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().postCreate(null).resume()
        try {
            assertTrue("l'appli d'origine n'est pas encore arrêtée", app.prefs.vendorSession)
            waitFor("reprise") { !app.prefs.vendorSession }
            waitFor("liaison rétablie") { app.machine.snapshot.ready }
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
