package app.toque

import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.toque.core.machine.Programs
import app.toque.core.protocol.Direction
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.StepProgram
import app.toque.core.recipes.Weigh
import app.toque.machine.MachineService
import app.toque.ui.MainActivity
import app.toque.ui.screens.CookScreen
import app.toque.ui.screens.ManualScreen
import app.toque.ui.screens.ScaleScreen
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.time.Duration

/**
 * Lame en marche, la base du Connect rend 0 g : cuisson guidée, Balance et Cuisson manuelle affichent « — »,
 * puis le poids dès qu'il revient. Un vrai poids lu en mélangeant (Smart) reste affiché.
 * Rendus en PNG (app/build/screenshots/140-… à 143-…).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w1024dp-h600dp-land-mdpi", application = ScreenshotApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WeightWhileMixingDisplayTest {
    private lateinit var activity: MainActivity
    private var activityController: ActivityController<MainActivity>? = null
    private var serviceController: ServiceController<MachineService>? = null
    private val app get() = RuntimeEnvironment.getApplication() as ScreenshotApp

    private val outDir = File(System.getProperty("toque.screenshots") ?: "build/screenshots").apply { mkdirs() }

    private val eau = Recipe(
        id = "perso-pesee-essai", title = "Pâte d'essai", servings = 4, source = RecipeSource.USER,
        steps = listOf(
            Step("Verser 300 g d'eau et mixer.", StepMachine(StepProgram.MANUAL, 60, speed = 2), Weigh("eau", 300)),
            Step("Laisser reposer."),
        ),
    )

    @After fun tearDown() {
        ScaleScreen.history.clear()
        try { app.machine.stop() } catch (_: Throwable) {}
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

    private fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        idle(2)
    }

    private fun waitFor(what: String, timeoutMs: Long = 15_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            assertTrue("attente trop longue : $what", System.currentTimeMillis() < end)
            idle()
            Thread.sleep(30)
        }
    }

    private fun start(r: Recipe): CookScreen {
        val service = Robolectric.buildService(MachineService::class.java).create().also { serviceController = it }.get()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java),
            service.onBind(Intent(app, MachineService::class.java)))
        activity = Robolectric.buildActivity(MainActivity::class.java).setup().also { activityController = it }.get()
        waitFor("base simulée prête") { app.machine.snapshot.ready }
        app.recipes.saveUser(r)
        pass(1_000)
        return CookScreen(activity, app.recipes.getAdjusted(r.id)!!, 0).also { activity.push(it); idle(3) }
    }

    private fun texts(v: View): List<String> = when {
        v.visibility != View.VISIBLE -> emptyList()
        v is TextView -> listOf(v.text.toString())
        v is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun shown() = texts(activity.current!!.view)

    /** Un poids affiché de 305 à 310 g (la balance simulée s'en approche petit à petit), écrit comme [format]. */
    private fun weighs(format: String) = (305..310).any { format.format(it) in shown() }

    private fun shot(name: String) {
        idle(3)
        val root = activity.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1024, 600)
        val bmp = Bitmap.createBitmap(1024, 600, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun mix() {
        app.machine.start(Programs.manual(3, 0, Direction.CLOCKWISE, 60_000)) { v -> assertTrue(v.ok) }
        waitFor("en cours") { app.machine.snapshot.motorOn }
        app.machine.simulate(weight = 0)
        waitFor("0 g pendant le mélange") { app.machine.snapshot.weightG == 0 }
        idle(3)
    }

    /** Lame arrêtée, le poids revient. */
    private fun stopMixing() {
        app.machine.stop()
        waitFor("lame arrêtée, poids revenu") {
            if (!app.machine.snapshot.motorOn) app.machine.simulate(weight = 310)
            app.machine.snapshot.let { it.weightValid && it.weightG >= 305 }
        }
        idle(3)
    }

    @Test fun theGuidedStepShowsNoWeightWhileMixing() {
        val cook = start(eau)
        app.machine.simulate(weight = 310)
        waitFor("eau versée") { app.machine.snapshot.weightG >= 305 }
        idle(3)
        assertTrue(shown().toString(), weighs("%d g"))
        assertTrue(cook.onKnobPress())
        waitFor("en cours") { app.machine.snapshot.motorOn }
        // Une base qui pèse en mélangeant (Smart) : son poids reste affiché.
        assertTrue(shown().toString(), weighs("%d g"))
        app.machine.simulate(weight = 0)
        waitFor("0 g pendant le mélange") { app.machine.snapshot.weightG == 0 }
        shot("140-pesee-en-melangeant")
        assertTrue(shown().toString(), "—" in shown() && "0 g" !in shown())
        stopMixing()
        assertTrue(shown().toString(), weighs("%d g"))
    }

    @Test fun theScaleShowsNoWeightWhileMixing() {
        start(eau)
        activity.push(ScaleScreen(activity))
        app.machine.simulate(weight = 310)
        waitFor("pesée affichée") { weighs("%d") }
        shot("141-balance")
        mix()
        shot("142-balance-en-melangeant")
        assertTrue(shown().toString(), "—" in shown() && "0" !in shown() && "g" !in shown() && "Stable" !in shown())
        stopMixing()
        assertTrue(shown().toString(), weighs("%d"))
    }

    @Test fun manualCookingShowsNoWeightWhileMixing() {
        start(eau)
        activity.push(ManualScreen(activity))
        app.machine.simulate(weight = 310)
        waitFor("poids affiché") { weighs("Balance : %d g") }
        mix()
        shot("143-cuisson-manuelle-en-melangeant")
        assertTrue(shown().toString(), "Balance : —" in shown())
        stopMixing()
        assertTrue(shown().toString(), weighs("Balance : %d g"))
    }
}
