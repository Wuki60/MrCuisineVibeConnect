package app.toque

import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import app.toque.core.protocol.Direction
import app.toque.core.machine.Accessory
import app.toque.core.machine.JobState
import app.toque.core.machine.Programs
import app.toque.core.recipes.MachineChoice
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

/**
 * La recette guidée ne suit que le programme qu'elle a lancé : une fois arrêté, un autre ne valide pas ses
 * étapes. Quittée ou recouverte juste avant l'étape enchaînée, elle ne la lance pas.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w1024dp-h600dp-land-mdpi", application = ScreenshotApp::class)
class GuidedRecipeProgramTest {
    private lateinit var activity: MainActivity
    private var activityController: ActivityController<MainActivity>? = null
    private var serviceController: ServiceController<MachineService>? = null
    private val app get() = RuntimeEnvironment.getApplication() as ScreenshotApp

    private val pain = Recipe(
        id = "perso-programme-essai", title = "Pain d'essai", servings = 4, source = RecipeSource.USER,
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

    @Test fun anotherProgramDoesNotFinishTheStepThatWasStopped() {
        val cook = start(pain)
        assertTrue(cook.onKnobPress())
        waitFor("pétrissage en cours") { app.machine.snapshot.state == JobState.RUNNING }
        app.machine.stop()
        waitFor("pétrissage arrêté") { app.machine.snapshot.state == JobState.ABORTED }
        idle(3)

        // Une cuisson à la main, sans rapport avec l'étape.
        app.machine.clearFinished()
        waitFor("arrêt effacé") { !app.machine.snapshot.jobActive }
        app.machine.start(Programs.manual(2, 0, Direction.CLOCKWISE, 5_000)) { v -> assertTrue(v.ok) }
        waitFor("cuisson à la main en cours") { app.machine.snapshot.state == JobState.RUNNING }
        waitFor("cuisson à la main finie") { app.machine.snapshot.state == JobState.FINISHED }
        idle(3)
        pass(3_000)
        assertEquals("la recette attend toujours le pétrissage", 0, app.prefs.guidedStep)
    }

    @Test fun theStepsOwnProgramStillMovesOn() {
        val cook = start(pain.copy(steps = listOf(Step("Mixer.", StepMachine(StepProgram.MANUAL, 5, speed = 2))) + pain.steps.drop(1)))
        assertTrue(cook.onKnobPress())
        waitFor("étape finie") { app.machine.snapshot.state == JobState.FINISHED }
        idle(3)
        pass(3_000)
        assertEquals(1, app.prefs.guidedStep)
    }

    /** Lame puis fouet : pas réunissables, la seconde étape part seule un instant après la fin de la première. */
    private val chained = pain.copy(steps = listOf(
        Step("Mixer.", StepMachine(StepProgram.MANUAL, 5, speed = 2)),
        Step("", StepMachine(StepProgram.MANUAL, 60, speed = 2, accessory = Accessory.WHISK)),
    ))

    /** La première étape cuisinée jusqu'au bout ; l'étape enchaînée n'est pas encore partie. */
    private fun finishFirstStep(): CookScreen {
        val cook = start(chained)
        assertTrue(cook.onKnobPress())
        waitFor("première étape finie") { app.machine.snapshot.state == JobState.FINISHED }
        idle(3)
        return cook
    }

    private fun started() = app.machine.snapshot.let { it.jobActive && it.accessory == Accessory.WHISK.name }

    @Test fun aChainedStepStartsByItself() {
        finishFirstStep()
        pass(1_000)
        waitFor("étape enchaînée") { started() }
    }

    @Test fun leavingTheRecipeCancelsTheChainedStep() {
        finishFirstStep()
        activity.home()
        pass(1_000)
        repeat(40) { idle() }
        assertFalse("rien ne démarre après avoir quitté la recette", started())
    }

    @Test fun aChainedStepDoesNotStartUnderAnotherScreen() {
        finishFirstStep()
        activity.push(ScaleScreen(activity))
        pass(1_000)
        repeat(40) { idle() }
        assertFalse(started())
        assertEquals("l'étape attend un appui", 1, app.prefs.guidedStep)
    }

    @Test fun aChainedStepDoesNotStartBehindTheStopQuestion() {
        val cook = finishFirstStep()
        CookScreen::class.java.getDeclaredMethod("askStop").apply { isAccessible = true }.invoke(cook)
        assertTrue(activity.overlayShown)
        pass(1_000)
        repeat(40) { idle() }
        assertFalse("rien ne démarre pendant la question", started())
    }

    @Test fun aChainedStepDoesNotStartWhenToqueIsHidden() {
        finishFirstStep()
        activityController!!.pause()
        pass(1_000)
        repeat(40) { idle() }
        assertFalse(started())
        activityController!!.resume()
    }

    /** Suivant puis Précédent pendant l'attente : la personne a choisi son étape, la recette n'avance plus seule. */
    @Test fun choosingAStepCancelsTheChainedStep() {
        val cook = finishFirstStep()
        cook.onKnob(1)
        cook.onKnob(-1)
        pass(1_000)
        repeat(40) { idle() }
        assertFalse(started())
        assertEquals(0, app.prefs.guidedStep)
    }

    /** La balance est ouverte par-dessus la recette quand son programme finit : l'étape est faite au retour. */
    @Test fun aStepThatEndsUnderAnotherScreenIsDone() {
        val cook = start(chained)
        assertTrue(cook.onKnobPress())
        waitFor("en cours") { app.machine.snapshot.state == JobState.RUNNING }
        activity.push(ScaleScreen(activity))
        waitFor("première étape finie") { app.machine.snapshot.state == JobState.FINISHED }
        pass(3_000)
        repeat(20) { idle() }
        assertTrue(activity.current is ScaleScreen)
        assertFalse("rien ne démarre sous la balance", started())
        @Suppress("UNCHECKED_CAST")
        val done = CookScreen::class.java.getDeclaredField("done").apply { isAccessible = true }.get(cook) as Set<Int>
        assertEquals(setOf(0), done)
        activity.back()
        idle(3)
        assertTrue(activity.current === cook)
        assertEquals("l'étape suivante attend un appui", 0, app.prefs.guidedStep)
    }

    /** Quantité atteinte et programme fini sous la balance : le bip de la recette attend son retour à l'écran. */
    @Test fun nothingSoundsForTheRecipeUnderAnotherScreen() {
        val cook = start(pain.copy(steps = listOf(
            Step("Verser et mixer.", StepMachine(StepProgram.MANUAL, 5, speed = 2), Weigh("eau", 300)), Step("Servir."))))
        fun armed() = CookScreen::class.java.getDeclaredField("weighArmed").apply { isAccessible = true }.getBoolean(cook)
        assertTrue("sous la quantité", armed())
        assertTrue(cook.onKnobPress())
        waitFor("en cours") { app.machine.snapshot.state == JobState.RUNNING }
        idle(3)
        activity.push(ScaleScreen(activity))
        app.machine.simulate(weight = 320)
        waitFor("fini, bol chargé") { app.machine.snapshot.let { it.state == JobState.FINISHED && it.weightG >= 310 } }
        idle(5)
        assertTrue("le bip n'a pas sonné sous la balance", armed())
        activity.back()
        waitFor("bip au retour") { !armed() }
    }

    private fun findText(v: android.view.View, text: String): android.view.View? {
        if (v is android.widget.TextView && v.text.toString() == text) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findText(v.getChildAt(i), text)?.let { return it }
        return null
    }

    private fun click(text: String) {
        var v = findText(activity.window.decorView, text) ?: throw AssertionError("texte absent : $text")
        while (!v.isClickable) v = v.parent as android.view.View
        v.performClick()
        idle(3)
    }

    /** « Suivant » ne demande rien à qui feuillette ; il demande avant de passer une étape machine une fois la cuisson commencée. */
    @Test fun nextAsksOnlyOnceCookingHasBegun() {
        val knead = StepMachine(StepProgram.KNEAD, 120)
        val cook = start(pain.copy(steps = listOf(
            Step("Mixer.", StepMachine(StepProgram.MANUAL, 5, speed = 2)), Step("Pétrir.", knead), Step("Pétrir encore.", knead), Step("Servir."))))
        // Rien de cuit : on lit la recette d'un bout à l'autre.
        click("Suivant")
        click("Suivant")
        assertFalse(activity.overlayShown)
        assertEquals(2, app.prefs.guidedStep)
        // La molette va d'une étape à l'autre, sans question.
        cook.onKnob(-1)
        cook.onKnob(-1)
        assertTrue(cook.onKnobPress())
        waitFor("première étape finie") { app.machine.snapshot.state == JobState.FINISHED }
        idle(3)
        pass(3_000)
        assertEquals(1, app.prefs.guidedStep)
        // L'étape suivante n'a pas tourné : la question, « Rester » ne change rien.
        click("Suivant")
        assertTrue(activity.overlayShown)
        assertTrue(findText(activity.window.decorView, "Étape non lancée") != null)
        click("Rester")
        assertEquals(1, app.prefs.guidedStep)
        click("Suivant")
        click("Passer")
        assertEquals(2, app.prefs.guidedStep)
        // Passée exprès : la suite se feuillette sans question.
        click("Suivant")
        assertFalse(activity.overlayShown)
        assertEquals(3, app.prefs.guidedStep)
    }

    @Test fun nextAsksNothingWhenTheOptionIsOff() {
        app.prefs.warnSkipIncomplete = false
        val cook = start(pain)
        assertTrue(cook.onKnobPress())
        waitFor("pétrissage en cours") { app.machine.snapshot.state == JobState.RUNNING }
        idle(3)
        click("Suivant")
        assertFalse(activity.overlayShown)
        assertEquals(1, app.prefs.guidedStep)
    }

    /** « J'ai vérifié ce réglage » : au choix pour un réglage importé, toujours pour un réglage tapé sur un téléphone. */
    @Test fun importedSettingsAreCheckedUnlessTurnedOff() {
        val imported = Step("Pétrir.", StepMachine(StepProgram.KNEAD, 120), needsReview = true)
        fun asks() = findText(activity.window.decorView, "J'ai vérifié ce réglage") != null
        val r = pain.copy(steps = listOf(imported, imported.copy(reviewAlone = true)))
        start(r)
        assertTrue(asks())
        app.prefs.confirmImportedSteps = false
        activity.back()
        val cook = CookScreen(activity, r, 0).also { activity.push(it); idle(3) }
        assertFalse(asks())
        assertTrue("se lance sans la question", cook.onKnobPress())
        waitFor("pétrissage en cours") { app.machine.snapshot.state == JobState.RUNNING }
        app.machine.stop()
        waitFor("arrêté") { app.machine.snapshot.state == JobState.ABORTED }
        activity.back()
        CookScreen(activity, r, 1).also { activity.push(it); idle(3) }
        assertTrue("réglage du téléphone", asks())
    }
    @Test fun machineChoicesRequireSelectionBeforeStartAndPersistLocally() {
        val soft = MachineChoice("soft", "Mollet", StepMachine(StepProgram.MANUAL, 660, 1, 120))
        val firm = MachineChoice("firm", "Dur", StepMachine(StepProgram.MANUAL, 780, 1, 120))
        val unsafe = MachineChoice("bad", "Trop vite", StepMachine(StepProgram.MANUAL, 60, 8, 120))
        val r = pain.copy(
            id = "perso-eggs",
            source = RecipeSource.USER,
            steps = listOf(Step("Cuire les œufs.", machineChoices = listOf(soft, firm, unsafe), needsReview = true)),
        )
        app.prefs.confirmImportedSteps = false
        start(r)
        assertTrue("choix affiché sans valeur par défaut", findText(activity.window.decorView, "Choisissez le réglage") != null)
        // The unsafe choice card is shown as non-clickable with its safety violation.
        val unsafeCard = findText(activity.window.decorView, "Trop vite")!!.parent as android.view.View
        assertFalse("choix dangereux non cliquable", unsafeCard.isClickable)
        // Clicking a valid choice selects it and enables Start.
        click("Dur")
        assertTrue("réglage choisi affiché", findText(activity.window.decorView, "13 min") != null)
        // Persisted in local adjustments without mutating the recipe.
        assertEquals(firm, app.recipes.adjustmentsOf("perso-eggs").choiceFor(0, r.steps[0]))
        // Reopening restores the persisted choice.
        activity.back()
        CookScreen(activity, r, 0).also { activity.push(it); idle(3) }
        assertTrue("choix mémorisé restauré", findText(activity.window.decorView, "13 min") != null)
    }
}
