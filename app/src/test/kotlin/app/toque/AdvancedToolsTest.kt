package app.toque

import android.content.Intent
import android.view.View
import app.toque.core.i18n.I18n
import app.toque.machine.MachineService
import app.toque.ui.MainActivity
import app.toque.ui.Ui
import app.toque.ui.screens.SettingsScreen
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Réglages › Avancé : la case « Magisk », sur l'écran du robot (1024×600). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w1024dp-h600dp-land-mdpi", application = ScreenshotApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AdvancedToolsTest {
    private val outDir = File(System.getProperty("toque.screenshots") ?: "build/screenshots").apply { mkdirs() }
    private lateinit var activity: MainActivity
    private var activityController: ActivityController<MainActivity>? = null
    private var serviceController: ServiceController<MachineService>? = null

    @After fun tearDown() {
        I18n.select("fr")
        try { activityController?.pause()?.stop()?.destroy() } catch (_: Throwable) {}
        try { serviceController?.destroy() } catch (_: Throwable) {}
        activityController = null
        serviceController = null
        idle(2)
    }

    private fun shot(name: String) = captureShot(activity.window.decorView, outDir, name)

    private fun start(): ScreenshotApp {
        val app = screenshotApp()
        serviceController = bindMachineService(app)
        activity = Robolectric.buildActivity(MainActivity::class.java).setup().also { activityController = it }.get()
        waitFor("base simulée prête") { app.machine.snapshot.ready }
        return app
    }

    /** La case « Magisk » de Réglages › Avancé, et la fenêtre de Toque où chercher un message ou une question. */
    private fun magiskTile(): Pair<View, View> {
        val settings = SettingsScreen(activity)
        activity.push(settings)
        idle(3)
        click(settings.view, "Avancé")
        var tile: View = findText(settings.pane, "Magisk")!!
        while (!tile.isClickable) tile = tile.parent as View
        assertTrue("case de ${tile.height} px", tile.height >= Ui.u(48))
        assertFalse("la page tient à l'écran avec une case de plus", settings.pane.canScrollVertically(1))
        assertNothingCut(settings.view, "Avancé")
        return tile to activity.window.decorView
    }

    /** Réglages › Avancé › Magisk, sans Magisk sur le robot (désinstallé, ou masqué sous un autre nom) : un message, rien d'ouvert. */
    @Test fun magiskNotFoundSaysSo() {
        start()
        val (tile, window) = magiskTile()
        tile.performClick()
        idle(2)
        assertTrue(onScreen(window, "Magisk est introuvable sur ce robot : désinstallé, ou masqué sous un autre nom."))
        assertFalse(onScreen(window, "Ouvrir Magisk ?"))
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    /**
     * Magisk installé : trouvé par son lanceur, quel que soit le nom de son écran. Un rappel avant d'ouvrir
     * (ne jamais y lancer l'installation directe), et « Annuler » n'ouvre rien.
     */
    @Test fun magiskOpensFromAdvancedWithAReminder() {
        start()
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(MainActivity.MAGISK_PACKAGE)
        @Suppress("DEPRECATION")
        shadowOf(activity.packageManager).addResolveInfoForIntent(launcher, android.content.pm.ResolveInfo().apply {
            activityInfo = android.content.pm.ActivityInfo().apply {
                packageName = MainActivity.MAGISK_PACKAGE
                name = "un.ecran.dont.le.nom.change"
            }
        })
        val (tile, window) = magiskTile()
        shot("58b-reglages-avance-avec-magisk")
        tile.performClick()
        idle(2)
        assertTrue(onScreen(window, "Ouvrir Magisk ?"))
        assertTrue("le rappel sur l'installation directe", texts(window).any { shown(it) && it.text.toString().contains("« Installation directe »") })
        assertNothingCut(window, "Avancé, rappel avant Magisk")
        shot("58c-reglages-avance-ouvrir-magisk")
        // « Annuler » : rien n'est ouvert.
        var cancel: View = texts(window).last { it.text.toString() == "Annuler" && shown(it) }
        while (!cancel.isClickable) cancel = cancel.parent as View
        cancel.performClick()
        idle(2)
        assertFalse(onScreen(window, "Ouvrir Magisk ?"))
        assertNull(shadowOf(activity).nextStartedActivity)
    }
}
