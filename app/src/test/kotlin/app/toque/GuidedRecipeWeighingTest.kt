package app.toque

import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.StepProgram
import app.toque.core.recipes.Weigh
import app.toque.machine.MachineService
import app.toque.ui.MainActivity
import app.toque.ui.screens.CookScreen
import org.junit.After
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

/** Pesée puis mélange dans la même étape : le 0 g rendu pendant que la lame tourne ne remplace pas la pesée. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w1024dp-h600dp-land-mdpi", application = ScreenshotApp::class)
class GuidedRecipeWeighingTest {
    private lateinit var activity: MainActivity
    private var activityController: ActivityController<MainActivity>? = null
    private var serviceController: ServiceController<MachineService>? = null
    private val app get() = RuntimeEnvironment.getApplication() as ScreenshotApp

    private val eau = Recipe(
        id = "perso-pesee-essai", title = "Pâte d'essai", servings = 4, source = RecipeSource.USER,
        steps = listOf(
            Step("Verser 300 g d'eau et mixer.", StepMachine(StepProgram.MANUAL, 60, speed = 2), Weigh("eau", 300)),
            Step("Laisser reposer."),
        ),
    )

    @After fun tearDown() {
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

    /** La base du Connect rend 0 g tant que la lame tourne : ce n'est pas une pesée. */
    @Test fun aRunningMotorDoesNotReplaceTheWeight() {
        val cook = start(eau)
        app.machine.simulate(weight = 310)
        waitFor("eau versée") { app.machine.snapshot.weightG >= 305 }
        idle(3)
        fun armed() = CookScreen::class.java.getDeclaredField("weighArmed").apply { isAccessible = true }.getBoolean(cook)
        @Suppress("UNCHECKED_CAST")
        fun weighed() = CookScreen::class.java.getDeclaredField("weighed").apply { isAccessible = true }.get(cook) as Map<Int, Int>
        assertFalse("bip déjà donné", armed())
        assertTrue(cook.onKnobPress())
        waitFor("en cours") { app.machine.snapshot.motorOn }
        assertTrue(weighed().getValue(0) >= 305)
        app.machine.simulate(weight = 0)
        waitFor("0 g pendant le mélange") { app.machine.snapshot.weightG < 5 }
        idle(3)
        assertFalse("pas de second bip à l'arrêt de la lame", armed())
        // Arrêt, puis le vrai poids revient : toujours rien à signaler.
        app.machine.stop()
        waitFor("lame arrêtée") { app.machine.snapshot.weightValid.also { if (app.machine.snapshot.bladeMoving) app.machine.simulate(weight = 310) } }
        waitFor("poids revenu") { app.machine.snapshot.weightG >= 305 }
        idle(3)
        assertFalse(armed())
        cook.onKnob(1)
        idle(2)
        assertTrue("poids gardé : ${weighed()}", weighed().getValue(0) >= 305)
    }
}
