package app.toque

import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.toque.core.machine.JobState
import app.toque.core.machine.Programs
import app.toque.core.machine.SimBoard
import app.toque.core.protocol.Direction
import app.toque.machine.MachineService
import app.toque.ui.MainActivity
import app.toque.ui.screens.ManualScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.time.Duration

/** « Contenu chaud », demandé quand la vitesse monte pendant une cuisson manuelle : la question ne vaut que pour cette cuisson. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w1024dp-h600dp-land-mdpi", application = ScreenshotApp::class)
class HotSpeedQuestionTest {
    private lateinit var activity: MainActivity
    private var activityController: ActivityController<MainActivity>? = null
    private var serviceController: ServiceController<MachineService>? = null

    private fun app() = RuntimeEnvironment.getApplication() as ScreenshotApp

    @After fun tearDown() {
        try { app().machine.stop() } catch (_: Throwable) {}
        try { activityController?.pause()?.stop()?.destroy() } catch (_: Throwable) {}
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
            Thread.sleep(30)
        }
    }

    private fun start() {
        val app = app()
        val service = Robolectric.buildService(MachineService::class.java).create().also { serviceController = it }.get()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java),
            service.onBind(Intent(app, MachineService::class.java)))
        activity = Robolectric.buildActivity(MainActivity::class.java).setup().also { activityController = it }.get()
        waitFor("base simulée prête") { app.machine.snapshot.ready }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
    }

    /** Vitesse montée bol à 80 °C pendant une cuisson manuelle : la question part avec cette cuisson. */
    @Test fun stoppingTheProgramClosesTheQuestionAboutItsSpeed() {
        start()
        askHotSpeed()
        val app = app()
        app.machine.stop()
        waitFor("cuisson arrêtée") { app.machine.snapshot.state == JobState.ABORTED || !app.machine.snapshot.jobActive }
        idle(3)
        val asked = activity.overlayShown

        // Une autre cuisson, puis un appui sur l'ancienne question : elle ne change pas la nouvelle.
        app.machine.clearFinished()
        waitFor("robot libre") { !app.machine.snapshot.busy }
        app.machine.start(mixing(60_000)) { }
        waitFor("autre cuisson en cours") { app.machine.snapshot.state == JobState.RUNNING }
        button(activity.window.decorView, "Confirmer")?.performClick()
        repeat(20) { idle() }
        assertEquals("l'autre cuisson garde sa vitesse", 2, app.machine.snapshot.jobSpeed)
        assertFalse("la question part avec sa cuisson", asked)
    }

    /** Toque quitté puis repris : la cuisson a pu changer entre-temps, la question ne revient pas. */
    @Test fun leavingToqueClosesTheQuestionAboutTheSpeed() {
        start()
        askHotSpeed()
        activityController!!.pause().stop()
        idle(2)
        activityController!!.start().resume()
        idle(3)
        assertFalse(activity.overlayShown)
        assertEquals(2, app().machine.snapshot.jobSpeed)
    }

    /** Tant que la cuisson tourne, la confirmation applique toujours la vitesse demandée. */
    @Test fun theQuestionAboutTheSpeedStillAppliesIt() {
        start()
        val speed = askHotSpeed()
        button(activity.window.decorView, "Confirmer")!!.performClick()
        waitFor("vitesse appliquée") { app().machine.snapshot.jobSpeed == speed }
    }

    /** Reprise d'une cuisson en pause bol à 80 °C : sa question part aussi quand elle est arrêtée. */
    @Test fun stoppingAPausedProgramClosesTheQuestionAboutResuming() {
        start()
        val app = app()
        app.machine.start(Programs.manual(6, 0, Direction.CLOCKWISE, 120_000)) { }
        waitFor("cuisson en cours") { app.machine.snapshot.state == JobState.RUNNING }
        app.machine.pause { }
        waitFor("en pause") { app.machine.snapshot.state == JobState.PAUSED }
        hotBowl()
        idle(3)
        val bar = MainActivity::class.java.getDeclaredField("machineBar").apply { isAccessible = true }.get(activity)
        bar.javaClass.getDeclaredMethod("onPause").apply { isAccessible = true }.invoke(bar)
        waitFor("question posée") { activity.overlayShown }
        app.machine.stop()
        waitFor("question fermée") { !activity.overlayShown }
    }

    /** Une cuisson manuelle à la vitesse 2 bol à 80 °C, puis la vitesse montée sur l'écran : la vitesse demandée. */
    private fun askHotSpeed(): Int {
        val app = app()
        hotBowl()
        val manual = ManualScreen(activity)
        activity.push(manual)
        app.machine.start(mixing(120_000)) { }
        waitFor("cuisson en cours") { app.machine.snapshot.state == JobState.RUNNING }
        idle(5)
        ManualScreen::class.java.getDeclaredField("selected").apply { isAccessible = true }.setInt(manual, 2)
        repeat(4) { manual.onKnob(1) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        waitFor("question posée") { activity.overlayShown }
        assertEquals(2, app.machine.snapshot.jobSpeed)
        return 6
    }

    /** Cuisson manuelle sans chauffe, à la vitesse 2 : pas de question au démarrage. */
    private fun mixing(ms: Long) = Programs.manual(2, 0, Direction.CLOCKWISE, ms)

    private fun hotBowl() {
        val board = MachineService::class.java.getDeclaredField("sim").apply { isAccessible = true }.get(serviceController!!.get()) as SimBoard
        board.measuredC = 80
        waitFor("bol chaud") { app().machine.snapshot.actualTempC == 80 }
    }

    /** Le bouton (vue cliquable) qui porte [text]. */
    private fun button(v: View, text: String): View? {
        if (v is TextView && v.text.toString() == text) {
            var p: View? = v
            while (p != null && !p.hasOnClickListeners()) p = p.parent as? View
            return p
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) button(v.getChildAt(i), text)?.let { return it }
        return null
    }
}
