package app.toque

import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import app.toque.core.protocol.Direction
import app.toque.core.machine.JobState
import app.toque.core.machine.Programs
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.StepProgram
import app.toque.machine.MachineService
import app.toque.ui.MainActivity
import app.toque.ui.screens.CookScreen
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

/** Arrêter la recette arrête son programme, même lancé à l'instant, et lui seul. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w1024dp-h600dp-land-mdpi", application = ScreenshotApp::class)
class StopWhileStartingTest {
    private lateinit var activity: MainActivity
    private var activityController: ActivityController<MainActivity>? = null
    private var serviceController: ServiceController<MachineService>? = null
    private val app get() = RuntimeEnvironment.getApplication() as ScreenshotApp

    private val pain = Recipe(
        id = "perso-arret-essai", title = "Pain d'essai", servings = 4, source = RecipeSource.USER,
        steps = listOf(
            Step("Pétrir.", StepMachine(StepProgram.KNEAD, 120)),
            Step("Laisser reposer."),
            Step("Façonner."),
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

    /** Un téléphone arrête la recette à l'instant du lancement : la commande est partie, la réponse pas encore revenue. */
    @Test fun stoppingWhileTheStartIsOnItsWayStopsTheProgram() {
        val cook = start(pain)
        assertTrue(cook.onKnobPress())
        assertFalse("pas encore de réponse", app.machine.snapshot.jobActive)
        cook.stopRecipe()
        repeat(60) { idle() }
        assertFalse("rien ne tourne pour une recette arrêtée", app.machine.snapshot.busy)
    }

    /** La réponse est arrivée, l'état affiché ne montre pas encore le programme. */
    @Test fun stoppingRightAfterTheStartIsAcceptedStopsTheProgram() {
        val cook = start(pain)
        val launched = CookScreen::class.java.getDeclaredField("launchedStep").apply { isAccessible = true }
        assertTrue(cook.onKnobPress())
        val end = System.currentTimeMillis() + 5_000
        // Sans pause entre deux regards : la réponse précède l'état qui montre le programme.
        while (launched.getInt(cook) < 0) {
            assertTrue("réponse attendue", System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
        cook.stopRecipe()
        repeat(60) { idle() }
        assertFalse("rien ne tourne pour une recette arrêtée", app.machine.snapshot.busy)
    }

    /** Étape arrêtée, puis un autre programme lancé d'ailleurs : arrêter la recette ne le touche pas. */
    @Test fun stoppingTheRecipeLeavesAnotherProgramAlone() {
        val cook = start(pain)
        assertTrue(cook.onKnobPress())
        waitFor("pétrissage en cours") { app.machine.snapshot.state == JobState.RUNNING }
        idle(3)
        app.machine.stop()
        waitFor("pétrissage arrêté") { app.machine.snapshot.state == JobState.ABORTED }
        app.machine.clearFinished()
        waitFor("arrêt effacé") { !app.machine.snapshot.jobActive }
        app.machine.start(Programs.manual(2, 0, Direction.CLOCKWISE, 60_000)) { v -> assertTrue(v.ok) }
        assertFalse("pas encore dans l'état affiché", app.machine.snapshot.busy)
        cook.stopRecipe()
        waitFor("cuisson à la main en cours") { app.machine.snapshot.state == JobState.RUNNING }
        repeat(20) { idle() }
        assertEquals(JobState.RUNNING, app.machine.snapshot.state)
    }
}
