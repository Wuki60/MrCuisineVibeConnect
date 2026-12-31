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
import app.toque.core.recipes.Ingredient
import app.toque.core.recipes.IngredientGroup
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.Weigh
import app.toque.core.robot.RobotProfiles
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
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Recette guidée : la suite se lit pendant qu'une étape tourne, sans rien démarrer ni changer d'étape (#238). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w1024dp-h600dp-land-mdpi", application = ScreenshotApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NextStepsTest {
    private val outDir = File(System.getProperty("toque.screenshots") ?: "build/screenshots").apply { mkdirs() }
    private val app get() = RuntimeEnvironment.getApplication() as ScreenshotApp
    private lateinit var activity: MainActivity
    private var activityController: ActivityController<MainActivity>? = null
    private var serviceController: ServiceController<MachineService>? = null
    private val decor get() = activity.window.decorView

    @After fun tearDown() {
        try {
            activityController?.pause()?.stop()?.destroy()
        } catch (_: Throwable) {
        }
        try {
            serviceController?.destroy()
        } catch (_: Throwable) {
        }
        idle(2)
    }

    private fun idle(rounds: Int = 1) {
        repeat(rounds) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun start() {
        app.prefs.robotId = RobotProfiles.MC_CONNECT.id
        RobotProfiles.active = RobotProfiles.MC_CONNECT
        val service = Robolectric.buildService(MachineService::class.java).create().also { serviceController = it }.get()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java),
            service.onBind(Intent(app, MachineService::class.java)))
        activity = Robolectric.buildActivity(MainActivity::class.java).setup().also { activityController = it }.get()
        waitFor("base simulée prête") { app.machine.snapshot.ready }
    }

    private fun layout() {
        idle(2)
        repeat(3) {
            decor.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, 1024, 600)
            decor.viewTreeObserver.dispatchOnGlobalLayout()
            idle()
        }
    }

    private fun shot(name: String) {
        layout()
        val bmp = Bitmap.createBitmap(1024, 600, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    private fun all(v: View, out: ArrayList<TextView> = ArrayList()): List<TextView> {
        if (v is TextView) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out)
        return out
    }

    private fun shows(text: String) = all(decor).any { it.isShown && it.text.toString() == text }

    private fun press(text: String) {
        var v: View = all(decor).lastOrNull { it.isShown && it.text.toString() == text } ?: throw AssertionError("texte absent : $text")
        while (!v.isClickable) v = v.parent as View
        v.performClick()
        layout()
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!done()) {
            assertTrue("pas arrivé : $what", System.currentTimeMillis() < end)
            idle()
        }
        layout()
    }

    @Test fun theFollowingStepsCanBeReadWhileAStepRuns() {
        start()
        val steps = listOf(
            Step("Mettre les carottes dans le bol.", weigh = Weigh("carottes en morceaux", 500)),
            Step("Cuire doucement, puis racler les parois du bol avec la spatule pour ramener les morceaux vers la lame.",
                machine = StepMachine(seconds = 600, speed = 1, tempC = 100)),
            Step("Verser le bouillon.", weigh = Weigh("bouillon de légumes", 700)),
            Step("Mixer.", machine = StepMachine(seconds = 60, speed = 8)),
            Step("Servir avec un filet de crème."),
        )
        val cook = CookScreen(activity, Recipe(id = "perso-suite", title = "Soupe de carottes", servings = 4, source = RecipeSource.USER,
            ingredients = listOf(IngredientGroup(items = listOf(Ingredient("500", "g", "carottes")))), steps = steps), 1)
        activity.push(cook)
        layout()
        val next = "Ensuite : 700 g · bouillon de légumes"
        assertTrue(shows(next))
        shot("suite-1-etape")
        press("Lancer")
        waitFor("étape en cours") { app.machine.snapshot.state == JobState.RUNNING }
        shot("suite-2-en-cours")

        press(next)
        assertTrue(shows("Étapes suivantes"))
        assertTrue(shows("Verser le bouillon.") && shows("Servir avec un filet de crème."))
        assertFalse("une étape passée est dans la liste", shows("Mettre les carottes dans le bol."))
        shot("suite-3-liste")
        // Le bouton de la molette referme la liste : il n'arrête ni ne lance rien.
        val running = app.machine.snapshot
        activity.overlayKnob!!.press()
        layout()
        assertFalse(shows("Étapes suivantes"))
        assertTrue("même étape", shows(next))
        assertEquals(JobState.RUNNING, app.machine.snapshot.state)
        assertEquals(listOf(running.jobSpeed, running.jobTempC), app.machine.snapshot.let { listOf(it.jobSpeed, it.jobTempC) })
        app.machine.stop()
        waitFor("arrêt") { !app.machine.snapshot.running }
    }

    /** Recettes Lidl : l'étiquette de la pesée est le début de la phrase ; elle n'est pas écrite deux fois. */
    @Test fun aWeighLabelThatRepeatsTheStepIsNotWrittenTwice() {
        start()
        val text = "Verser 250 g de farine de blé tamisée dans le bol."
        activity.push(CookScreen(activity, Recipe(id = "web-1", title = "Pâte", source = RecipeSource.IMPORTED, steps = listOf(
            Step("Préparer le moule."), Step(text, weigh = Weigh(text.take(40), 250)), Step("Ajouter le sucre.", weigh = Weigh("sucre", 80)),
        )), 0))
        layout()
        press("Ensuite : $text")
        assertTrue(shows(text))
        assertTrue(shows("80 g · sucre"))
        assertFalse(all(decor).any { it.isShown && it.text.startsWith("250 g") })
    }

    @Test fun theLastStepHasNothingAfterIt() {
        start()
        activity.push(CookScreen(activity, Recipe(id = "perso-fin", title = "Thé", source = RecipeSource.USER,
            steps = listOf(Step("Verser l'eau."), Step("Servir."))), 0))
        layout()
        assertTrue(shows("Ensuite : Servir."))
        press("Suivant")
        assertTrue(shows("Servir."))
        assertFalse(all(decor).any { it.isShown && it.text.startsWith("Ensuite") })
    }
}
