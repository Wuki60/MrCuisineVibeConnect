package app.toque

import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import app.toque.core.machine.JobState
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
import app.toque.ui.screens.ScaleScreen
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

    private fun armed(cook: CookScreen) =
        CookScreen::class.java.getDeclaredField("weighArmed").apply { isAccessible = true }.getBoolean(cook)

    @Suppress("UNCHECKED_CAST")
    private fun weighed(cook: CookScreen) =
        (CookScreen::class.java.getDeclaredField("weighed").apply { isAccessible = true }.get(cook) as Map<Int, Int>).getValue(0)

    /** 310 g pesés, puis la lame tourne et la base rend 0 g, comme celle du Connect. */
    private fun mixAfterWeighing(): CookScreen {
        val cook = start(eau)
        app.machine.simulate(weight = 310)
        waitFor("eau versée") { app.machine.snapshot.weightG >= 305 }
        idle(3)
        assertFalse("bip déjà donné", armed(cook))
        assertTrue(cook.onKnobPress())
        waitFor("en cours") { app.machine.snapshot.motorOn }
        assertTrue(weighed(cook) >= 305)
        app.machine.simulate(weight = 0)
        waitFor("0 g pendant le mélange") { app.machine.snapshot.weightG < 5 }
        idle(3)
        return cook
    }

    @Test fun changingStepWhileMixingKeepsTheWeight() {
        val cook = mixAfterWeighing()
        cook.onKnob(1)
        idle(2)
        assertTrue("poids gardé : ${weighed(cook)}", weighed(cook) >= 305)
    }

    @Test fun mixingDoesNotRepeatTheQuantityReachedSound() {
        val cook = mixAfterWeighing()
        assertFalse(armed(cook))
        // Arrêt, puis le vrai poids revient : toujours rien à signaler.
        app.machine.stop()
        waitFor("lame arrêtée, poids revenu") {
            assertFalse("le bip se prépare à sonner une seconde fois", armed(cook))
            if (!app.machine.snapshot.motorOn) app.machine.simulate(weight = 310)
            app.machine.snapshot.let { it.weightValid && it.weightG >= 305 }
        }
        idle(3)
        assertFalse(armed(cook))
    }

    /** Balance ouverte pendant un programme : le même contenu n'est pas enregistré à nouveau après chaque arrêt de la lame. */
    @Test fun mixingDoesNotRecordTheSameContentTwice() {
        start(eau)
        ScaleScreen.history.clear()
        activity.push(ScaleScreen(activity))
        app.machine.simulate(weight = 310)
        waitFor("pesée enregistrée") { ScaleScreen.history.size == 1 }
        app.machine.start(Programs.manual(3, 0, Direction.CLOCKWISE, 60_000)) { v -> assertTrue(v.ok) }
        waitFor("en cours") { app.machine.snapshot.motorOn }
        app.machine.simulate(weight = 0)
        waitFor("0 g pendant le mélange") { app.machine.snapshot.weightG < 5 }
        idle(3)
        app.machine.pause {}
        waitFor("lame arrêtée, poids revenu") {
            if (!app.machine.snapshot.motorOn) app.machine.simulate(weight = 310)
            app.machine.snapshot.let { it.weightValid && it.weightG >= 305 }
        }
        // Plus que les 5 s de repos qui enregistrent une pesée.
        val end = System.currentTimeMillis() + 6_500
        while (System.currentTimeMillis() < end) idle()
        assertEquals("une seule pesée", 1, ScaleScreen.history.size)

        // Un ajout, lui, est bien enregistré.
        app.machine.simulate(weight = 400)
        waitFor("ajout enregistré") { ScaleScreen.history.size == 2 }
    }

    /** Étape de pesée choisie dès la fin du mélange, puis couvercle ôté aussitôt : la tare du couvercle se fait quand même. */
    @Test fun theLidIsStillTaredRightAfterMixing() {
        app.prefs.autoTareSteps = true
        val cook = start(eau.copy(steps = listOf(
            Step("Mélanger l'eau.", StepMachine(StepProgram.MANUAL, 5, speed = 2), Weigh("eau", 300)),
            Step("Ajouter la farine.", weigh = Weigh("farine", 200)),
        )))
        app.machine.simulate(weight = 310)
        waitFor("eau versée") { app.machine.snapshot.weightG >= 305 }
        idle(3)
        assertTrue(cook.onKnobPress())
        waitFor("mélange fini") { app.machine.snapshot.state == JobState.FINISHED }
        cook.onKnob(1)
        waitFor("tare de l'étape") { app.machine.snapshot.weightG in -5..5 }
        idle(2)
        // Le couvercle pèse 400 g.
        app.machine.simulate(lid = true, weight = -90)
        waitFor("couvercle ôté") { app.machine.snapshot.weightG < -200 }
        waitFor("tare du couvercle", 6_000) { app.machine.snapshot.weightG in -5..5 }
    }

    /** Farine versée couvercle fermé avant de l'ôter : pas de tare, elle l'effacerait. */
    @Test fun whatWasAddedBeforeOpeningIsNotTared() {
        app.prefs.autoTareSteps = true
        val cook = start(eau.copy(steps = listOf(
            Step("Mélanger l'eau.", StepMachine(StepProgram.MANUAL, 5, speed = 2), Weigh("eau", 300)),
            Step("Ajouter la farine.", weigh = Weigh("farine", 200)),
        )))
        app.machine.simulate(weight = 310)
        waitFor("eau versée") { app.machine.snapshot.weightG >= 305 }
        idle(3)
        assertTrue(cook.onKnobPress())
        waitFor("mélange fini") { app.machine.snapshot.state == JobState.FINISHED }
        cook.onKnob(1)
        waitFor("tare de l'étape") { app.machine.snapshot.weightG in -5..5 }
        app.machine.simulate(weight = 410)
        waitFor("farine versée") { app.machine.snapshot.weightG >= 95 }
        idle(2)
        app.machine.simulate(lid = true, weight = 10)
        waitFor("couvercle ôté") { app.machine.snapshot.weightG < -290 }
        val end = System.currentTimeMillis() + 2_500
        while (System.currentTimeMillis() < end) idle()
        assertTrue("pas de tare", app.machine.snapshot.weightG < -290)
    }

    /** Le Smart pèse aussi lame en marche : ce qui est ajouté pendant le mélange ne doit pas être effacé en ôtant le couvercle. */
    @Test fun whatWasAddedWhileMixingIsNotTared() {
        app.prefs.autoTareSteps = true
        val cook = start(eau)
        assertTrue(cook.onKnobPress())
        waitFor("en cours") { app.machine.snapshot.motorOn }
        app.machine.simulate(weight = 100)
        waitFor("ajout pendant le mélange") { app.machine.snapshot.let { it.motorOn && it.weightG >= 95 } }
        idle(2)
        // Le couvercle pèse 400 g.
        app.machine.simulate(lid = true, weight = -300)
        waitFor("pause, couvercle ôté") { app.machine.snapshot.let { !it.motorOn && it.weightG < -290 } }
        app.machine.stop()
        val end = System.currentTimeMillis() + 2_500
        while (System.currentTimeMillis() < end) idle()
        assertTrue("pas de tare", app.machine.snapshot.weightG < -290)
    }
}
