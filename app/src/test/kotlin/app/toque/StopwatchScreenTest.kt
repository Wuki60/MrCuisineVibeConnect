package app.toque

import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.toque.core.machine.JobState
import app.toque.core.recipes.StepMachine
import app.toque.machine.MachineService
import app.toque.ui.MainActivity
import app.toque.ui.screens.ManualScreen
import app.toque.ui.screens.SettingsScreen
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
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Cuisson manuelle ouverte sur 0 : « Démarrer » lance un chronomètre, + ou − en refait un compte à rebours. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w1024dp-h600dp-land-mdpi", application = ScreenshotApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StopwatchScreenTest {
    private val outDir = File(System.getProperty("toque.screenshots") ?: "build/screenshots").apply { mkdirs() }
    private lateinit var activity: MainActivity
    private var activityController: ActivityController<MainActivity>? = null
    private var serviceController: ServiceController<MachineService>? = null
    private val app get() = RuntimeEnvironment.getApplication() as ScreenshotApp

    @After fun tearDown() {
        try { app.machine.stop() } catch (_: Throwable) {}
        try { activityController?.pause()?.stop()?.destroy() } catch (_: Throwable) {}
        try { serviceController?.destroy() } catch (_: Throwable) {}
        idle()
    }

    private fun idle() = repeat(2) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!cond()) {
            assertTrue("attente trop longue : $what", System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            Thread.sleep(30)
        }
    }

    private fun start(seconds: Int) {
        app.prefs.manualStartSeconds = seconds
        val service = Robolectric.buildService(MachineService::class.java).create().also { serviceController = it }.get()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java),
            service.onBind(Intent(app, MachineService::class.java)))
        activity = Robolectric.buildActivity(MainActivity::class.java).setup().also { activityController = it }.get()
        waitFor("base simulée prête") { app.machine.snapshot.ready }
    }

    private fun texts(v: View = activity.window.decorView): List<TextView> = when {
        v.visibility != View.VISIBLE -> emptyList()
        v is TextView -> listOf(v)
        v is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun seen(s: String) = texts().any { it.text.toString() == s }

    private fun click(s: String) {
        var v: View = texts().last { it.text.toString() == s }
        while (!v.hasOnClickListeners()) v = v.parent as View
        v.performClick()
        idle()
    }

    /** La carte Durée, déjà choisie, ouvre le pavé ; puis les touches et « Valider ». */
    private fun type(vararg keys: String) {
        click("DURÉE")
        for (k in keys) click(k)
        click("Valider")
    }

    private fun shot(name: String) {
        idle()
        val d = activity.window.decorView
        d.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        d.layout(0, 0, 1024, 600)
        val bmp = Bitmap.createBitmap(1024, 600, Bitmap.Config.ARGB_8888)
        d.draw(Canvas(bmp))
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun withoutTheSettingNothingChanges() {
        start(60)
        val m = ManualScreen(activity)
        activity.push(m)
        idle()
        assertTrue(seen("01:00"))
        repeat(40) { m.onKnob(-1) }
        idle()
        assertTrue(seen("00:05"))
        assertFalse(seen("Chronomètre"))
    }

    @Test fun startingAtZeroCountsUp() {
        start(0)
        val m = ManualScreen(activity)
        activity.push(m)
        idle()
        assertTrue(seen("00:00") && seen("Chronomètre"))
        shot("chronometre-1-depart")
        click("Démarrer")
        waitFor("cuisson en marche") { app.machine.snapshot.state == JobState.RUNNING }
        waitFor("le temps monte") { app.machine.snapshot.elapsedMs >= 2_000 && seen("écoulé") && seen("00:02") }
        assertFalse(seen("restant"))
        shot("chronometre-2-en-cours")

        // « + » : encore une minute, puis l'arrêt.
        m.onKnob(1)
        waitFor("compte à rebours") { app.machine.snapshot.let { it.jobActive && !it.jobStopwatch } }
        assertTrue(app.machine.snapshot.remainingMs in 50_000L..60_000L)
        waitFor("carte restant") { seen("restant") }
        // « − » seul ne remet jamais le chronomètre, qui tournerait bien plus longtemps…
        repeat(10) { m.onKnob(-1) }
        idle()
        assertFalse(seen("écoulé"))
        // … mais 0 tapé au pavé, oui.
        type("Effacer")
        waitFor("de nouveau un chronomètre") { app.machine.snapshot.jobStopwatch && seen("écoulé") }
        // Et une durée tapée en refait un compte à rebours.
        type("2", "0", "0")
        waitFor("deux minutes") { app.machine.snapshot.let { it.jobActive && !it.jobStopwatch && it.remainingMs in 100_000L..120_000L } }

        app.machine.stop()
        waitFor("arrêtée") { app.machine.snapshot.state == JobState.ABORTED || app.machine.snapshot.state == JobState.FINISHED }
        app.machine.clearFinished()
        waitFor("de nouveau prête") { seen("Chronomètre") }
    }

    @Test fun aRecipeStepAlwaysHasADuration() {
        start(0)
        var picked: StepMachine? = null
        val m = ManualScreen(activity, onPick = { picked = it })
        activity.push(m)
        idle()
        assertTrue(seen("01:00"))
        repeat(40) { m.onKnob(-1) }
        m.onKnobPress()
        assertEquals(5, picked!!.seconds)
    }

    @Test fun anyDurationCanBeTheStart() {
        start(300)
        activity.push(ManualScreen(activity))
        idle()
        assertTrue(seen("05:00"))
    }

    @Test fun zeroTypedBeforeStartingIsAStopwatchWhateverTheSetting() {
        start(300)
        activity.push(ManualScreen(activity))
        idle()
        type("0")
        assertTrue(seen("00:00") && seen("Chronomètre"))
        click("Démarrer")
        waitFor("chronomètre en marche") { app.machine.snapshot.jobStopwatch && seen("écoulé") }
        app.machine.stop()
        waitFor("arrêtée") { app.machine.snapshot.state == JobState.ABORTED }
        waitFor("prête à repartir") { seen("Chronomètre") }
        type("3", "0")
        assertTrue(seen("00:30"))
    }

    @Test fun theSettingIsInCookingAndScale() {
        start(60)
        activity.push(SettingsScreen(activity, SettingsScreen.Family.COOKING))
        idle()
        assertTrue(seen("Durée au départ") && seen("1 min"))
        app.prefs.manualStartSeconds = 0
        activity.back()
        activity.push(SettingsScreen(activity, SettingsScreen.Family.COOKING))
        idle()
        assertTrue(seen("0 · chronomètre"))
        click("0 · chronomètre")
        assertTrue(seen("De 5 s à 99 min, 0 : chronomètre"))
        shot("chronometre-3-reglage")
        for (k in listOf("2", "3", "0", "Valider")) click(k)
        assertEquals(150, app.prefs.manualStartSeconds)
        assertTrue(seen("2 min 30 s"))
        for (k in listOf("2 min 30 s", "0", "Valider")) click(k)
        assertEquals(0, app.prefs.manualStartSeconds)
    }
}
