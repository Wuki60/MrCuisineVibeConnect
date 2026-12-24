package app.toque

import android.content.ComponentName
import android.content.Intent
import app.toque.core.recipes.Step
import app.toque.core.recipes.Weigh
import app.toque.machine.MachineService
import app.toque.ui.MainActivity
import app.toque.ui.screens.StepEditScreen
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** L'éditeur d'étape ne montre que le poids : le nom de ce qu'on pèse doit survivre à l'enregistrement. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w1024dp-h600dp-land-mdpi", application = ScreenshotApp::class)
class StepEditWeighTest {
    private fun edited(start: Step, text: String = start.text, grams: Int = start.weigh?.grams ?: 0): Step {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as ScreenshotApp
        val service = Robolectric.buildService(MachineService::class.java).create()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java),
            service.get().onBind(Intent(app, MachineService::class.java)))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            var out: Step? = null
            val screen = StepEditScreen(controller.get(), start, 1, isNew = false) { out = it }
            controller.get().push(screen)
            fun set(name: String, v: Any) = StepEditScreen::class.java.getDeclaredField(name).apply { isAccessible = true }.set(screen, v)
            set("text", text)
            set("grams", grams)
            StepEditScreen::class.java.getDeclaredMethod("done").apply { isAccessible = true }.invoke(screen)
            return out!!
        } finally {
            controller.pause().stop().destroy()
            service.destroy()
        }
    }

    private val flour = Step("Ajouter la farine.", weigh = Weigh("farine", 500))

    @Test fun theNameOfWhatIsWeighedStays() {
        assertEquals(Weigh("farine", 450), edited(flour, grams = 450).weigh)
        assertEquals(Weigh("farine T65", 500), edited(flour.copy(weigh = Weigh("farine T65", 500)), text = "Verser.").weigh)
    }

    @Test fun aNameTheTextNoLongerMentionsGoesAway() {
        assertEquals(Weigh("", 500), edited(flour, text = "Ajouter le sucre.").weigh)
        val garlic = Step("Ajouter l'ail.", weigh = Weigh("ail", 10))
        assertEquals(Weigh("", 10), edited(garlic, text = "Détailler les poireaux.").weigh)
    }

    @Test fun removingTheWeighingRemovesIt() {
        assertEquals(null, edited(flour, grams = 0).weigh)
    }
}
