package app.toque

import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import app.toque.ai.AiKeyReceiver
import app.toque.companion.LanAddress
import app.toque.core.ai.AiKeyTransfer
import app.toque.core.i18n.I18n
import app.toque.core.machine.JobState
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeSource
import app.toque.machine.MachineService
import app.toque.ui.LargeClock
import app.toque.ui.MainActivity
import app.toque.ui.Standby
import app.toque.ui.Timers
import app.toque.ui.screens.ManualScreen
import app.toque.ui.screens.PhotoUrlScreen
import app.toque.ui.screens.ProgramsScreen
import app.toque.ui.screens.SettingsScreen
import app.toque.ui.screens.StandbyScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
 * L'écran pendant un programme. Sans rien régler, un programme qui tourne garde l'écran allumé en plein, comme
 * toujours. Au choix (Réglages › Écran › Veille de l'écran), sans geste : l'écran baisse d'abord sa luminosité,
 * sans rien cacher (un appui agit tout de suite) ; puis il passe au noir comme en veille, avec l'étape et son
 * décompte à la place de l'heure. Une pause, la fin ou un geste rallument.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w1024dp-h600dp-land-mdpi", application = ScreenshotApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StandbyDuringProgramTest {
    private val outDir = File(System.getProperty("toque.screenshots") ?: "build/screenshots").apply { mkdirs() }
    private lateinit var activity: MainActivity
    private var activityController: ActivityController<MainActivity>? = null
    private var serviceController: ServiceController<MachineService>? = null

    private val app get() = RuntimeEnvironment.getApplication() as ScreenshotApp

    @After fun tearDown() {
        try { app.machine.stop() } catch (_: Throwable) {}
        try { activityController?.pause()?.stop()?.destroy() } catch (_: Throwable) {}
        try { serviceController?.destroy() } catch (_: Throwable) {}
        idle(2)
        I18n.select("fr")
    }

    private fun idle(rounds: Int = 1) {
        repeat(rounds) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Le temps passe (horloge des essais) : la veille le compte. */
    private fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        idle()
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
        val service = Robolectric.buildService(MachineService::class.java).create().also { serviceController = it }.get()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java),
            service.onBind(Intent(app, MachineService::class.java)))
        activity = Robolectric.buildActivity(MainActivity::class.java).setup().also { activityController = it }.get()
        waitFor("base simulée prête") { app.machine.snapshot.ready }
        pass(1_000)
    }

    private val decor: View get() = activity.window.decorView

    private fun texts(v: View, out: MutableList<TextView> = ArrayList()): List<TextView> {
        if (v is TextView) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun shown(v: View): Boolean {
        var x: View? = v
        while (x != null) {
            if (x.visibility != View.VISIBLE) return false
            x = x.parent as? View
        }
        return true
    }

    private fun seen(text: String, root: View = decor) = texts(root).filter { it.text.toString() == text && shown(it) }

    private fun click(text: String, root: View = decor) {
        var v: View = seen(text, root).single()
        while (!v.isClickable) v = v.parent as View
        v.performClick()
        idle(2)
    }

    private fun touch() {
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 10f, 300f, 0)
        val up = MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, 10f, 300f, 0)
        activity.dispatchTouchEvent(down)
        activity.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
        idle(2)
    }

    private fun shot(name: String) {
        idle(2)
        decor.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 1024, 600)
        val bmp = Bitmap.createBitmap(1024, 600, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val brightness get() = activity.window.attributes.screenBrightness
    private val full = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE

    /** Une cuisson manuelle lancée sur la base simulée : elle tourne (une minute en temps réel, bien plus que l'essai). */
    private fun startCooking(): ManualScreen {
        val manual = ManualScreen(activity)
        activity.push(manual)
        idle(3)
        assertTrue(manual.onKnobPress())
        waitFor("en cours") { app.machine.snapshot.state == JobState.RUNNING }
        idle(3)
        return manual
    }

    /** Les grands chiffres de l'écran de veille : l'heure au repos, le décompte pendant un programme. */
    private fun bigDigits(): TextView = texts(decor).filter { shown(it) && it.textSize >= 140f }.single()

    @Test fun byDefaultARunningProgramKeepsTheScreenFullyOn() {
        start()
        app.prefs.standbyMinutes = 2
        assertEquals(0, app.prefs.jobDimMinutes)
        assertEquals(0, app.prefs.jobStandbyMinutes)
        startCooking()
        pass(40 * 60_000L)
        assertFalse("un programme tourne : pas de veille", activity.asleep)
        assertEquals(full, brightness, 0.001f)
    }

    /** D'abord la luminosité baisse, rien n'est caché, et un appui agit tout de suite. */
    @Test fun theScreenDimsDuringAProgramAndATouchStillActs() {
        start()
        app.prefs.standbyMinutes = 30
        app.prefs.jobDimMinutes = 2
        app.prefs.jobDimBrightness = 20
        val manual = startCooking()
        pass(60_000L)
        assertEquals("pas avant le délai", full, brightness, 0.001f)
        pass(90_000L)
        assertEquals("luminosité réduite", 0.20f, brightness, 0.001f)
        assertFalse("l'écran reste affiché", activity.asleep)
        assertEquals(JobState.RUNNING, app.machine.snapshot.state)
        shot("42-programme-luminosite-reduite")

        // Un appui sur Stop, dans la barre du bas : il arrête tout de suite, et la luminosité revient.
        val stop = texts(decor).first { shown(it) && it.text.toString() == "En cours" }.let { state ->
            var bar: View = state
            while (bar.parent is View && bar !is app.toque.ui.MachineBar) bar = bar.parent as View
            var found: View? = null
            fun walk(v: View) {
                if (found == null && v.hasOnClickListeners() && shown(v)) {
                    val xy = IntArray(2); v.getLocationOnScreen(xy)
                    if (xy[0] > 880) found = v
                }
                if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(bar)
            found!!
        }
        val xy = IntArray(2)
        stop.getLocationOnScreen(xy)
        val t = SystemClock.uptimeMillis()
        for (e in listOf(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, xy[0] + stop.width / 2f, xy[1] + stop.height / 2f, 0),
            MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, xy[0] + stop.width / 2f, xy[1] + stop.height / 2f, 0))) {
            activity.dispatchTouchEvent(e)
            e.recycle()
        }
        idle(2)
        assertEquals("un geste rétablit la luminosité", full, brightness, 0.001f)
        waitFor("arrêté du premier appui") { app.machine.snapshot.state == JobState.ABORTED }
        assertNotNull(manual)
    }

    /** Puis l'écran passe au noir comme en veille : l'étape et son décompte à la place de l'heure. */
    @Test fun theStandbyScreenOfAProgramShowsItsStepAndCountdownInsteadOfTheClock() {
        start()
        app.prefs.standbyMinutes = 30
        app.prefs.jobDimMinutes = 1
        app.prefs.jobDimBrightness = 35
        app.prefs.jobStandbyMinutes = 5
        startCooking()
        pass(90_000L)
        assertEquals(0.35f, brightness, 0.001f)
        assertFalse(activity.asleep)
        pass(4 * 60_000L)
        assertTrue("écran de veille pendant le programme", activity.asleep)
        assertEquals(JobState.RUNNING, app.machine.snapshot.state)
        assertEquals("au plus bas, comme la veille", Standby.level(0), brightness, 0.001f)
        // En grand, le décompte et non l'heure ; au-dessus, l'étape (ici le nom du programme).
        val digits = bigDigits()
        assertTrue("décompte : « ${digits.text} »", Regex("\\d\\d:\\d\\d").matches(digits.text))
        assertFalse("l'heure n'est plus affichée", digits.text.toString() == MainActivity.now())
        val step = seen("Cuisson manuelle").filter { it.parent === digits.parent }.single()
        assertTrue("l'étape au-dessus du décompte", step.bottom <= digits.top)
        assertEquals(1, seen("Touchez l'écran pour reprendre").size)
        shot("42b-veille-pendant-un-programme")

        // Le premier geste ne fait que rallumer : le programme tourne toujours.
        touch()
        assertFalse(activity.asleep)
        assertEquals(full, brightness, 0.001f)
        assertEquals(JobState.RUNNING, app.machine.snapshot.state)

        // De nouveau au noir ; une pause rallume d'elle-même, et l'écran reste alors allumé.
        pass(6 * 60_000L)
        assertTrue(activity.asleep)
        app.machine.pause { }
        waitFor("en pause") { app.machine.snapshot.state == JobState.PAUSED }
        idle(3)
        assertFalse("une pause rallume l'écran", activity.asleep)
        assertEquals(full, brightness, 0.001f)
        pass(20 * 60_000L)
        assertFalse("en pause, l'écran reste allumé", activity.asleep)
        assertEquals(full, brightness, 0.001f)
    }

    /** La base du Connect rend 0 g tant que la lame tourne : ce n'est pas un bol retiré, l'écran reste éteint. */
    @Test fun theZeroWeightOfARunningMotorDoesNotWakeTheScreen() {
        start()
        app.prefs.standbyMinutes = 30
        app.prefs.jobStandbyMinutes = 2
        app.machine.simulate(weight = 500)
        waitFor("bol chargé") { app.machine.snapshot.weightG >= 495 }
        pass(2_000)
        startCooking()
        waitFor("lame en marche") { app.machine.snapshot.motorOn }
        pass(150_000L)
        assertTrue(activity.asleep)
        app.machine.simulate(weight = 0)
        waitFor("0 g") { app.machine.snapshot.weightG < 5 }
        repeat(5) { pass(500); repeat(10) { idle() } }
        assertTrue("l'écran reste en veille", activity.asleep)
    }

    @Test fun theEndOfTheProgramTurnsTheScreenBackOn() {
        start()
        app.prefs.standbyMinutes = 30
        app.prefs.jobStandbyMinutes = 2
        startCooking()
        pass(150_000L)
        assertTrue("écran de veille sans passer par la luminosité réduite", activity.asleep)
        app.machine.stop()
        waitFor("arrêté") { app.machine.snapshot.state == JobState.ABORTED }
        idle(3)
        assertFalse("la fin du programme rallume l'écran", activity.asleep)
        assertEquals(full, brightness, 0.001f)
    }

    /** Au repos, rien ne change : la veille montre l'heure. */
    @Test fun atRestTheStandbyStillShowsTheClock() {
        start()
        app.prefs.standbyMinutes = 2
        app.prefs.jobDimMinutes = 1
        app.prefs.jobStandbyMinutes = 2
        pass(90_000L)
        assertEquals("pas de luminosité réduite au repos", full, brightness, 0.001f)
        pass(60_000L)
        assertTrue(activity.asleep)
        assertEquals(MainActivity.now(), bigDigits().text.toString())
        assertTrue(seen("Cuisson manuelle").isEmpty())
    }

    /**
     * Réglages › Écran › Veille de l'écran : deux blocs encadrés, « Au repos » et « Pendant un programme » ; le
     * même réglage y porte le même nom, avec en quelques mots ce qu'on verra. La page entière tient à l'écran.
     */
    @Test fun theStandbySettingsHaveTheirOwnScreen() {
        start()
        val settings = SettingsScreen(activity)
        activity.push(settings)
        idle(3)
        click("Écran")
        // Sous le lien, ce qui est réglé : une situation par ligne.
        assertEquals(1, seen("Au repos : après 10 min\nPendant un programme : jamais", settings.view).size)
        // L'extinction totale (#74, la base du Connect) se règle sur cette page, sous le lien : l'écran Veille de
        // l'écran garde sa taille et tient en entier.
        assertFalse(app.prefs.deepSleep)
        click("Extinction totale", settings.view)
        assertTrue(app.prefs.deepSleep)
        click("Extinction totale", settings.view)
        assertFalse(app.prefs.deepSleep)
        click("Veille de l'écran")
        val page = activity.current as StandbyScreen
        assertEquals("Veille de l'écran", page.title)

        fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
        // La page se redessine à chaque choix : un bloc se cherche au moment de s'en servir.
        fun page() = activity.current as StandbyScreen
        fun block(title: String) = all(page().view).single { it.contentDescription?.toString() == title }
        fun rowOf(title: String, label: String) = seen(label, block(title)).single().parent.parent as View
        for (title in listOf("Au repos", "Pendant un programme")) {
            assertEquals("titre du bloc « $title »", 1, seen(title, block(title)).size)
            assertEquals("« $title » : la mise en veille", 1, seen("Mise en veille après", block(title)).size)
        }
        assertTrue("« Au repos » au-dessus de « Pendant un programme »", block("Au repos").bottom <= block("Pendant un programme").top)
        assertEquals(1, seen("Écran de veille", block("Au repos")).size)
        assertEquals(1, seen("Écran noir avec l'étape et le temps restant.", block("Pendant un programme")).size)
        assertEquals(1, seen("L'écran reste affiché, moins lumineux.", block("Pendant un programme")).size)
        // Tant que la luminosité ne baisse pas, son niveau n'est pas proposé.
        assertTrue(seen("Luminosité réduite", page.view).isEmpty())
        // Les paragraphes d'avant ont laissé la place à une phrase par réglage et une ligne au bas de la page.
        val sentences = texts(page.view).filter { shown(it) && it.text.length > 60 }
        assertEquals(sentences.joinToString { it.text }, 1, sentences.size)
        assertTrue("au bas de la page", sentences.single().top >= block("Pendant un programme").bottom)
        shot("57b-reglages-veille-de-l-ecran-au-depart")

        click("5 min", rowOf("Au repos", "Mise en veille après"))
        assertEquals(5, app.prefs.standbyMinutes)
        assertEquals("le choix au repos ne touche pas celui d'un programme", 0, app.prefs.jobStandbyMinutes)
        click("2 min", rowOf("Pendant un programme", "Baisser la luminosité après"))
        assertEquals(2, app.prefs.jobDimMinutes)
        // Une luminosité choisie se montre un instant, puis l'écran reprend la sienne.
        click("35 %", rowOf("Pendant un programme", "Luminosité réduite"))
        assertEquals(35, app.prefs.jobDimBrightness)
        assertEquals(0.35f, brightness, 0.001f)
        pass(StandbyScreen.PREVIEW_MS + 100)
        assertEquals(full, brightness, 0.001f)
        // Pas encore de mise en veille pendant un programme : les réglages disent la luminosité qui baisse.
        activity.back()
        idle(3)
        assertEquals(1, seen("Au repos : après 5 min\nPendant un programme : luminosité réduite", settings.view).size)
        shot("50c-reglages-ecran-veille")
        click("Veille de l'écran")
        click("15 min", rowOf("Pendant un programme", "Mise en veille après"))
        assertEquals(15, app.prefs.jobStandbyMinutes)
        assertEquals(5, app.prefs.standbyMinutes)
        // Les pastilles ont toutes la même largeur : alignées à droite, leurs colonnes tombent les unes sous les autres.
        val pills = all(page().view).filter { it is TextView && it.isClickable && shown(it) }
        assertEquals("six réglages : 6 + 5 + 5 + 5 + 5 + 5 choix", 31, pills.size)
        assertEquals(pills.map { (it as TextView).text to it.width }.toString(), 1, pills.map { it.width }.distinct().size)
        val rights = pills.groupBy { v -> IntArray(2).also { v.getLocationOnScreen(it) }[1] }.values.map { line -> line.map { v -> IntArray(2).also { v.getLocationOnScreen(it) }[0] + v.width }.sorted() }
        assertEquals(6, rights.size)
        for (line in rights) assertEquals("colonnes alignées", rights.first().takeLast(minOf(5, line.size)), line.takeLast(5))
        shot("57-reglages-veille-de-l-ecran")

        // Rien n'est coupé en largeur (avec les réglages de la veille au repos, la page défile), y compris dans les langues aux mots longs.
        for (kind in listOf(Prefs.StandbyView.CLOCK, Prefs.StandbyView.PHOTOS)) for (lang in listOf("fr", "de", "uk", "es", "ca", "en", "pl", "it", "pt-PT")) {
            I18n.select(lang)
            app.prefs.standbyView = kind
            val p = StandbyScreen(activity)
            activity.push(p)
            idle(3)
            decor.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, 1024, 600)
            for (t in texts(p.view)) if (shown(t) && t.text.isNotEmpty()) {
                assertNotNull("$lang : « ${t.text} » sans mise en page", t.layout)
                assertTrue("$lang : « ${t.text} » dépasse à droite", t.right <= (t.parent as View).width)
                for (line in 0 until t.layout.lineCount) assertEquals("$lang : « ${t.text} » abrégé", 0, t.layout.getEllipsisCount(line))
            }
            if (lang == "de") shot("57c-reglages-veille-allemand-" + kind.key)
            if (lang == "pl") shot("57e-reglages-veille-polonais-" + kind.key)
            activity.back()
            idle(2)
        }
        I18n.select("fr")
        app.prefs.standbyView = Prefs.StandbyView.CLOCK

        // De retour dans les réglages : la page Écran dit ce qui est réglé.
        activity.back()
        idle(3)
        assertEquals(1, seen("Au repos : après 5 min\nPendant un programme : après 15 min", settings.view).size)
    }

    /** La luminosité choisie pour la veille au repos ; pendant un programme, elle reste au plus bas. */
    @Test fun theStandbyClockTakesTheChosenBrightness() {
        start()
        app.prefs.standbyMinutes = 2
        assertEquals(0, app.prefs.standbyBrightness)
        pass(150_000L)
        assertTrue(activity.asleep)
        assertEquals("sans rien régler, au plus bas", 0.02f, brightness, 0.001f)
        touch()
        assertEquals(full, brightness, 0.001f)
        app.prefs.standbyBrightness = 20
        pass(150_000L)
        assertEquals(0.20f, brightness, 0.001f)
        touch()
        app.prefs.jobStandbyMinutes = 2
        startCooking()
        pass(150_000L)
        assertTrue(activity.asleep)
        assertEquals("pendant un programme", 0.02f, brightness, 0.001f)
    }

    /** Une heure affichée ; la minute peut changer pendant l'essai. */
    private val CLOCK = Regex("\\d\\d?:\\d\\d")

    private fun images(v: View): List<android.widget.ImageView> =
        (if (v is android.widget.ImageView) listOf(v) else emptyList()) + if (v is ViewGroup) (0 until v.childCount).flatMap { images(v.getChildAt(it)) } else emptyList()

    private fun photoShown() = images(decor).any { shown(it) && it.scaleType == android.widget.ImageView.ScaleType.CENTER_CROP &&
        it.width == decor.width && it.drawable != null }

    private fun recipeWithPhoto() {
        val bmp = Bitmap.createBitmap(800, 500, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFB5651D.toInt()) }
        File(app.recipes.imagesDir, "veille.jpg").outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        app.recipes.photoSaved("veille.jpg")
        app.recipes.saveUser(Recipe(id = "perso-veille", title = "Tarte", category = "Divers",
            source = RecipeSource.USER, image = "veille.jpg"))
        waitFor("recette dans le catalogue") { app.recipes.index.entries.any { it.image == "veille.jpg" } }
    }

    /** Photos des recettes en veille : seulement si elles sont réglées, au repos et en journée. */
    @Test fun recipePhotosDuringStandby() {
        val hour = Standby.hourOfDay
        try {
            Standby.hourOfDay = { 12 }
            start()
            recipeWithPhoto()
            app.prefs.standbyMinutes = 2
            pass(150_000L)
            repeat(10) { idle() }
            assertTrue(activity.asleep)
            assertFalse("pas réglées : l'écran noir", photoShown())
            touch()

            app.prefs.standbyView = Prefs.StandbyView.RECIPES
            pass(150_000L)
            waitFor("photo affichée") { photoShown() }
            assertEquals("assez lumineux pour la voir", 0.35f, brightness, 0.001f)
            assertTrue("la photo seule, sans l'heure", texts(decor).none { shown(it) && it.textSize >= 140f })
            assertTrue(seen("Touchez l'écran pour reprendre").isEmpty())
            shot("42c-veille-photo")

            app.prefs.standbyFrom = 7
            app.prefs.standbyTo = 22
            // Le soir, retour à l'écran noir et à sa luminosité ; le matin, les photos reviennent.
            Standby.hourOfDay = { 22 }
            pass(61_000L)
            assertTrue(activity.asleep)
            assertFalse("la nuit, l'écran noir", photoShown())
            assertTrue(texts(decor).none { shown(it) && it.textSize >= 140f })
            assertEquals(0.02f, brightness, 0.001f)
            Standby.hourOfDay = { 7 }
            pass(61_000L)
            waitFor("photo le matin") { photoShown() }

            touch()
            assertFalse(activity.asleep)
            assertFalse(photoShown())
            assertEquals(full, brightness, 0.001f)

            // Pendant un programme : jamais de photo.
            app.prefs.jobStandbyMinutes = 2
            startCooking()
            pass(150_000L)
            repeat(10) { idle() }
            assertTrue(activity.asleep)
            assertFalse("pendant un programme", photoShown())
            assertEquals(0.02f, brightness, 0.001f)
        } finally {
            Standby.hourOfDay = hour
        }
    }

    /** Un serveur de photos de la maison : l'image de l'adresse, seule ; s'il ne répond pas, l'heure. */
    @Test fun photosFromAnAddressDuringStandby() {
        val hour = Standby.hourOfDay
        val server = PhotoServer { "200 OK" to jpeg(1600, 1000) }
        try {
            Standby.hourOfDay = { 12 }
            start()
            app.prefs.standbyMinutes = 2
            app.prefs.standbyView = Prefs.StandbyView.PHOTOS
            app.prefs.standbyPhotoUrl = server.url
            pass(150_000L)
            waitFor("photo du serveur") { photoShown() }
            assertEquals(0.35f, brightness, 0.001f)
            touch()
            assertFalse(activity.asleep)

            server.close()
            pass(150_000L)
            repeat(20) { idle() }
            assertTrue(activity.asleep)
            assertFalse("serveur absent : l'écran noir avec l'heure", photoShown())
            assertTrue(CLOCK.matches(bigDigits().text))
            assertEquals(0.02f, brightness, 0.001f)
        } finally {
            server.close()
            Standby.hourOfDay = hour
        }
    }

    /** Un serveur qui rend [answer] (type, octets) à chaque demande ; compte les demandes. */
    private class PhotoServer(val delayMs: Long = 0, val answer: () -> Pair<String, ByteArray>) : java.io.Closeable {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        private val server = java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())
        val url get() = "http://127.0.0.1:${server.localPort}/image"
        init {
            Thread {
                try {
                    while (true) server.accept().use { s ->
                        val r = s.getInputStream().bufferedReader()
                        while (!r.readLine().isNullOrEmpty()) { }
                        asked.incrementAndGet()
                        Thread.sleep(delayMs)
                        val (status, body) = answer()
                        try {
                            s.getOutputStream().apply {
                                write("HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                write(body)
                                flush()
                            }
                        } catch (_: java.io.IOException) { }
                    }
                } catch (_: java.io.IOException) { }
            }.apply { isDaemon = true; start() }
        }
        override fun close() = server.close()
    }

    private fun jpeg(w: Int, h: Int): ByteArray = java.io.ByteArrayOutputStream().also {
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF2E7D32.toInt()) }.compress(Bitmap.CompressFormat.JPEG, 90, it)
    }.toByteArray()

    /** Le serveur répond autre chose qu'une image, une erreur, ou trop gros : l'écran noir, et Toque continue. */
    @Test fun aBadAnswerFromThePhotoAddressLeavesTheClock() {
        val hour = Standby.hourOfDay
        var answer = "200 OK" to "<html>connexion</html>".toByteArray()
        PhotoServer { answer }.use { server ->
            try {
                Standby.hourOfDay = { 12 }
                start()
                app.prefs.standbyMinutes = 2
                app.prefs.standbyView = Prefs.StandbyView.PHOTOS
                app.prefs.standbyPhotoUrl = server.url
                for (bad in listOf(answer, "500 Error" to ByteArray(10), "200 OK" to jpeg(800, 500).copyOf(300), "200 OK" to ByteArray(7 * 1024 * 1024))) {
                    answer = bad
                    val before = server.asked.get()
                    pass(150_000L)
                    waitFor("demandée") { server.asked.get() > before }
                    repeat(15) { idle() }
                    assertTrue(activity.asleep)
                    assertFalse(photoShown())
                    assertTrue(CLOCK.matches(bigDigits().text))
                    touch()
                    assertFalse(activity.asleep)
                }
                // Le serveur va mieux pendant la veille : la photo arrive à la minute suivante, sans rien toucher.
                pass(150_000L)
                repeat(10) { idle() }
                assertFalse(photoShown())
                answer = "200 OK" to jpeg(1600, 1000)
                pass(61_000L)
                waitFor("photo revenue") { photoShown() }
                for (url in listOf("", "bonjour", "ftp://x/y", "http://")) {
                    touch()
                    app.prefs.standbyPhotoUrl = url
                    pass(150_000L)
                    repeat(10) { idle() }
                    assertTrue("adresse « $url »", activity.asleep)
                    assertFalse(photoShown())
                }
            } finally { Standby.hourOfDay = hour }
        }
    }

    /** Réveil pendant qu'une photo arrive : elle ne revient pas sur l'écran rallumé et ne baisse pas sa luminosité. */
    @Test fun aPhotoArrivingAfterTheWakeIsDropped() {
        val hour = Standby.hourOfDay
        PhotoServer(delayMs = 700) { "200 OK" to jpeg(1600, 1000) }.use { server ->
            try {
                Standby.hourOfDay = { 12 }
                start()
                app.prefs.standbyMinutes = 2
                app.prefs.standbyView = Prefs.StandbyView.PHOTOS
                app.prefs.standbyPhotoUrl = server.url
                pass(150_000L)
                waitFor("demandée") { server.asked.get() > 0 }
                touch()
                assertFalse(activity.asleep)
                Thread.sleep(1_200)
                repeat(20) { idle() }
                assertFalse(photoShown())
                assertEquals(full, brightness, 0.001f)
            } finally { Standby.hourOfDay = hour }
        }
    }

    /** Une journée entière : une demande toutes les cinq minutes, et la mémoire ne grossit pas. */
    @Test fun aWholeDayOfPhotos() {
        val hour = Standby.hourOfDay
        PhotoServer { "200 OK" to jpeg(1600, 1000) }.use { server ->
            try {
                Standby.hourOfDay = { 12 }
                start()
                app.prefs.standbyMinutes = 2
                app.prefs.standbyView = Prefs.StandbyView.PHOTOS
                app.prefs.standbyPhotoUrl = server.url
                app.prefs.standbyPhotoSeconds = 300
                pass(150_000L)
                waitFor("première photo") { photoShown() }
                for (i in 1..180) {
                    val before = server.asked.get()
                    repeat(5) { pass(60_000L) }
                    waitFor("photo $i") { server.asked.get() > before }
                    repeat(6) { idle() }
                    assertTrue(activity.asleep)
                    assertTrue(photoShown())
                    images(decor).firstOrNull { it.width == decor.width && it.drawable != null }?.let {
                        val b = (it.drawable as android.graphics.drawable.BitmapDrawable).bitmap
                        assertTrue("photo trop grande en mémoire : ${b.width}x${b.height}", b.byteCount <= 12 * 1024 * 1024)
                    }
                }
                assertTrue("une demande par cinq minutes : ${server.asked.get()}", server.asked.get() in 178..184)
                touch()
                assertEquals(full, brightness, 0.001f)
            } finally { Standby.hourOfDay = hour }
        }
    }

    private fun photoView() = images(decor).first { it.width == decor.width && it.height == decor.height }

    private fun knobTurn(code: Int = KeyEvent.KEYCODE_DPAD_RIGHT) {
        val t = SystemClock.uptimeMillis()
        activity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        activity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
        idle(3)
    }

    /** Le rythme choisi ; tourner la molette montre la suivante sans réveiller, l'appui réveille. */
    @Test fun thePhotoChangesAtTheChosenPaceAndWithTheKnob() {
        var ok = true
        PhotoServer { if (ok) "200 OK" to jpeg(1600, 1000) else "500 Error" to ByteArray(0) }.use { server ->
            start()
            app.prefs.standbyMinutes = 2
            app.prefs.standbyView = Prefs.StandbyView.PHOTOS
            app.prefs.standbyPhotoUrl = server.url
            assertEquals("par défaut, une minute", 60, app.prefs.standbyPhotoSeconds)
            fun loaded(n: Int) { waitFor("demande $n") { server.asked.get() >= n }; repeat(10) { idle(); Thread.sleep(5) }; assertEquals(n, server.asked.get()) }
            app.prefs.standbyPhotoSeconds = 30
            pass(150_000L)
            waitFor("première photo") { photoShown() }
            var n = server.asked.get()
            repeat(4) { pass(30_500L); loaded(++n) }
            // Un tour de molette, à gauche ou à droite : la suivante, l'écran reste en veille et le délai repart.
            app.prefs.standbyPhotoSeconds = 600
            for (code in listOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT)) {
                val before = photoView().drawable
                knobTurn(code)
                loaded(++n)
                waitFor("une autre photo") { photoView().drawable !== before }
                assertTrue(activity.asleep)
            }
            pass(590_000L)
            assertEquals("dix minutes, pas avant", n, server.asked.get())
            pass(11_000L)
            loaded(++n)
            // Le serveur tombe : la photo reste, nouvel essai dans la minute et non dix minutes plus tard.
            ok = false
            knobTurn()
            loaded(++n)
            assertTrue(photoShown())
            pass(61_000L)
            loaded(++n)
            ok = true
            val old = photoView().drawable
            pass(61_000L)
            loaded(++n)
            waitFor("revenue") { photoView().drawable !== old }
            knobPress()
            assertFalse("l'appui réveille", activity.asleep)
            pass(700_000L - 600_000L)
            assertEquals("plus rien après le réveil", n, server.asked.get())
            // Sans photo à l'écran, tourner réveille comme avant.
            app.prefs.standbyView = Prefs.StandbyView.CLOCK
            pass(150_000L)
            assertTrue(activity.asleep)
            knobTurn()
            assertFalse(activity.asleep)
        }
    }

    /** L'heure dans un coin de la photo, sur un fond sombre ; avec un minuteur, au-dessus de lui. Et le cadrage. */
    @Test fun theSmallClockAndTheFramingOfThePhoto() {
        var size = 1600 to 1000
        var white = true
        fun photo() = java.io.ByteArrayOutputStream().also {
            Bitmap.createBitmap(size.first, size.second, Bitmap.Config.ARGB_8888).apply { eraseColor(if (white) -1 else 0xFF000000.toInt()) }.compress(Bitmap.CompressFormat.JPEG, 90, it)
        }.toByteArray()
        PhotoServer { "200 OK" to photo() }.use { server ->
            start()
            app.prefs.standbyMinutes = 2
            app.prefs.standbyView = Prefs.StandbyView.PHOTOS
            app.prefs.standbyPhotoUrl = server.url
            fun clock() = texts(decor).filter { shown(it) && CLOCK.matches(it.text) && it.textSize in 50f..54f }
            pass(150_000L)
            waitFor("photo") { photoShown() }
            assertTrue("pas demandée", clock().isEmpty())
            touch()
            app.prefs.standbyPhotoClock = true
            pass(150_000L)
            waitFor("photo") { photoShown() }
            for (w in listOf(true, false)) {
                white = w
                knobTurn()
                repeat(20) { idle(); Thread.sleep(10) }
                shot("42i-veille-photo-heure-" + if (w) "claire" else "sombre")
                val t = clock().single()
                val b = t.parent as View
                assertTrue("son cadre", b.background != null)
                assertTrue("dans le coin", b.x > 700 && b.y > 450 && b.x + b.width <= 1024 && b.y + b.height <= 600)
            }
            assertTrue(seen("Touchez l'écran pour reprendre").isEmpty())
            touch()
            Timers.of(activity).start("Riz", 60 * 60_000L)
            pass(150_000L)
            waitFor("photo") { photoShown() }
            idle(5)
            shot("42j-veille-photo-heure-minuteur")
            assertTrue("avec le minuteur", clock().single().parent === generateSequence(seen("Riz").single().parent) { it.parent }.first { it is View && it.background != null })

            // Cadrage : en hauteur, entière ; sinon remplie ; ou toujours l'un ou l'autre.
            val fit = android.widget.ImageView.ScaleType.FIT_CENTER
            val crop = android.widget.ImageView.ScaleType.CENTER_CROP
            for ((mode, wide, tall) in listOf(Triple(Prefs.PhotoFit.AUTO, crop, fit), Triple(Prefs.PhotoFit.FILL, crop, crop), Triple(Prefs.PhotoFit.WHOLE, fit, fit))) {
                app.prefs.standbyPhotoFit = mode
                for ((s, want) in listOf((1600 to 1000) to wide, (1000 to 1600) to tall)) {
                    size = s
                    val before = photoView().drawable
                    knobTurn()
                    waitFor("$mode $s") { photoView().drawable !== before }
                    assertEquals("$mode $s", want, photoView().scaleType)
                }
            }
        }
    }

    /** Un minuteur de cuisine reste visible devant la photo ; sa fin rallume l'écran. */
    @Test fun aKitchenTimerStaysVisibleInFrontOfThePhoto() {
        val hour = Standby.hourOfDay
        try {
            Standby.hourOfDay = { 12 }
            start()
            recipeWithPhoto()
            app.prefs.standbyMinutes = 2
            app.prefs.standbyView = Prefs.StandbyView.RECIPES
            Timers.of(activity).start("Riz", 10 * 60_000L)
            pass(150_000L)
            waitFor("photo affichée") { photoShown() }
            assertEquals(1, seen("Riz").size)
            assertTrue("le minuteur sans l'heure", texts(decor).none { shown(it) && it.textSize >= 140f })
            shot("42e-veille-photo-minuteur")
        } finally { Standby.hourOfDay = hour }
    }

    /** L'heure en grand, dans l'habit de l'accueil : au milieu, sans rien qui se chevauche ni dépasse, avec trois minuteurs, dans toutes les langues. */
    @Test fun theLargeClockLooksLikeHome() {
        start()
        app.prefs.standbyMinutes = 2
        app.prefs.standbyBrightness = 20
        app.prefs.greetingName = "Anna"
        app.prefs.standbyView = Prefs.StandbyView.BIG_CLOCK
        fun box(v: View) = android.graphics.Rect().also { assertTrue(v.getGlobalVisibleRect(it)); assertEquals("coupé en largeur", v.width, it.width()); assertEquals("coupé en hauteur", v.height, it.height()) }
        fun fits() {
            val d = bigDigits()
            // L'accueil, dessous, a le même salut.
            val own = texts(generateSequence(d.parent) { it.parent }.first { it is LargeClock } as View)
            assertTrue(CLOCK.matches(d.text))
            assertEquals("sur une ligne", 1, d.lineCount)
            val clock = box(d)
            assertTrue("au milieu : $clock", Math.abs(clock.centerX() - 512) <= 16 && Math.abs(clock.centerY() - 300) <= 16)
            assertTrue("les chiffres sont grands", d.layout.getLineWidth(0) in 780f..1000f)
            val date = box(own.single { shown(it) && it.text.toString() == MainActivity.today(year = true) && it.textSize < 40f })
            val hello = box(own.single { shown(it) && it.text.toString() == MainActivity.greeting("Anna") && it.textSize in 35f..37f })
            assertTrue("le salut à gauche de la date", hello.right <= date.left)
            // Les chiffres sont plus bas que le haut de leur ligne.
            assertTrue("la date au-dessus des chiffres", date.bottom < d.baseline + clock.top - d.textSize * 0.72f)
            for (t in own) if (shown(t) && t.text.toString() in listOf("Riz", "Sauce", "Œufs"))
                assertTrue("le minuteur sous les chiffres", box(t).top > clock.top + d.baseline)
        }
        pass(150_000L)
        assertTrue(activity.asleep)
        assertEquals(0.20f, brightness, 0.001f)
        fits()
        assertTrue(seen("Touchez l'écran pour reprendre").isEmpty())
        shot("42f-veille-grande-heure")
        repeat(20) { pass(60_000L); fits() }
        touch()
        assertFalse(activity.asleep)
        assertEquals(full, brightness, 0.001f)
        val timers = Timers.of(activity)
        for (n in listOf("Riz", "Sauce", "Œufs")) timers.start(n, 190 * 60_000L)
        for (lang in listOf("fr", "de", "uk", "es", "ca", "en", "it", "pt-PT", "pl")) {
            I18n.select(lang)
            pass(150_000L)
            assertEquals(1, seen("Riz").size)
            repeat(3) { pass(60_000L); fits() }
            shot("42g-veille-grande-heure-minuteurs-$lang")
            touch()
        }
        I18n.select("fr")
        // Pendant un programme : l'étape et le décompte, comme toujours.
        app.prefs.jobStandbyMinutes = 2
        startCooking()
        pass(150_000L)
        assertTrue(activity.asleep)
        assertEquals(1, seen("Cuisson manuelle").filter { it.parent === bigDigits().parent }.size)
        assertEquals(150f, bigDigits().textSize, 1f)
    }

    /** « Rien » : l'écran noir, sauf un minuteur ; pendant un programme, son décompte. */
    @Test fun nothingLeavesTheScreenBlack() {
        start()
        app.prefs.standbyMinutes = 2
        app.prefs.standbyBrightness = 50
        app.prefs.standbyView = Prefs.StandbyView.NONE
        pass(150_000L)
        assertTrue(activity.asleep)
        assertEquals(0.02f, brightness, 0.001f)
        assertTrue(texts(decor).none { shown(it) && it.textSize >= 140f })
        assertTrue(seen("Touchez l'écran pour reprendre").isEmpty())
        shot("42h-veille-rien")
        touch()
        assertFalse(activity.asleep)
        assertEquals(full, brightness, 0.001f)
        Timers.of(activity).start("Riz", 60 * 60_000L)
        pass(150_000L)
        assertEquals("un minuteur reste visible", 1, seen("Riz").size)
        touch()
        app.prefs.jobStandbyMinutes = 2
        startCooking()
        pass(150_000L)
        assertTrue("décompte", Regex("\\d\\d:\\d\\d").matches(bigDigits().text))
    }

    /** Les horaires valent pour tous les écrans de veille, aussi en passant minuit ; par défaut, toute la journée. */
    @Test fun theScreensaverKeepsItsHours() {
        for (h in 0..23) {
            assertTrue(Standby.inHours(0, 0, h))
            assertEquals(h in 6..22, Standby.inHours(6, 23, h))
            assertEquals(h >= 20 || h < 2, Standby.inHours(20, 2, h))
            assertEquals(h >= 6, Standby.inHours(6, 0, h))
        }
        val hour = Standby.hourOfDay
        try {
            Standby.hourOfDay = { 22 }
            start()
            app.prefs.standbyMinutes = 2
            app.prefs.standbyBrightness = 50
            app.prefs.standbyFrom = 6
            app.prefs.standbyTo = 23
            for (kind in listOf(Prefs.StandbyView.CLOCK, Prefs.StandbyView.BIG_CLOCK)) {
                app.prefs.standbyView = kind
                Standby.hourOfDay = { 22 }
                pass(150_000L)
                assertTrue(CLOCK.matches(bigDigits().text))
                assertEquals(0.50f, brightness, 0.001f)
                Standby.hourOfDay = { 23 }
                pass(61_000L)
                assertTrue(activity.asleep)
                assertTrue("$kind : noir la nuit", texts(decor).none { shown(it) && it.textSize >= 140f })
                assertEquals(0.02f, brightness, 0.001f)
                Standby.hourOfDay = { 6 }
                pass(61_000L)
                assertTrue("$kind : revient le matin", CLOCK.matches(bigDigits().text))
                assertEquals(0.50f, brightness, 0.001f)
                touch()
            }
            // La nuit, un geste rallume comme d'habitude.
            Standby.hourOfDay = { 3 }
            pass(150_000L)
            assertEquals(0.02f, brightness, 0.001f)
            touch()
            assertFalse(activity.asleep)
            assertEquals(full, brightness, 0.001f)
            // Réglées sur la page : un appui, une heure.
            activity.push(StandbyScreen(activity))
            idle(3)
            fun steps(v: View = decor): List<View> = if (v is ViewGroup && v.isClickable && v.width == v.height && v.height in 50..54) listOf(v) else if (v is ViewGroup) (0 until v.childCount).flatMap { steps(v.getChildAt(it)) } else emptyList()
            shot("57f-horaires")
            assertEquals(1, seen("6:00").size)
            val s = steps().takeLast(4)
            s[0].performClick(); idle(2)
            assertEquals(5, app.prefs.standbyFrom)
            steps().takeLast(4)[3].performClick(); idle(2)
            assertEquals("après 23 h, minuit", 0, app.prefs.standbyTo)
        } finally { Standby.hourOfDay = hour }
    }

    private fun input(v: View = decor): android.widget.EditText? =
        if (v is android.widget.EditText) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { input(g.getChildAt(it)) } }

    /** L'adresse est essayée avant d'être gardée. */
    @Test fun theAddressIsTriedBeforeItIsKept() {
        AiKeyReceiver.enabled = false
        try {
            PhotoServer { "200 OK" to jpeg(1600, 1000) }.use { server ->
                start()
                activity.push(StandbyScreen(activity))
                idle(3)
                click("Photos")
                assertTrue(activity.current is PhotoUrlScreen)
                input()!!.setText("http://127.0.0.1:1/rien")
                click("Enregistrer")
                waitFor("refusée") { seen("Pas d'image à cette adresse.").isNotEmpty() }
                assertEquals(Prefs.StandbyView.CLOCK, app.prefs.standbyView)
                assertEquals("", app.prefs.standbyPhotoUrl)
                // « http:// » s'ajoute tout seul.
                input()!!.setText(server.url.removePrefix("http://"))
                click("Enregistrer")
                waitFor("gardée") { app.prefs.standbyView == Prefs.StandbyView.PHOTOS }
                assertEquals(server.url, app.prefs.standbyPhotoUrl)
                idle(5)
                assertTrue(activity.current is StandbyScreen)
                assertTrue(seen("Photos").any { it.isSelected })
            }
        } finally { AiKeyReceiver.enabled = true }
    }

    /** L'adresse collée sur le téléphone : refusée si elle ne rend pas d'image, et corrigée avec le même code. */
    @Test fun theAddressComesFromThePhone() {
        org.junit.Assume.assumeTrue("pas de réseau local", LanAddress.ipv4() != null)
        PhotoServer { "200 OK" to jpeg(1600, 1000) }.use { server ->
            start()
            activity.push(StandbyScreen(activity))
            idle(3)
            click("Photos")
            val screen = activity.current as PhotoUrlScreen
            waitFor("le code") { screen.phoneUrl != null }
            shot("57d-adresse-des-photos")
            val (page, secret) = screen.phoneUrl!!.split("#")
            /** Ce que fait la page du téléphone ; rend le statut. */
            fun send(text: String): Int {
                var status = 0
                Thread {
                    val nonce = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
                    val conn = java.net.URL(page).openConnection() as java.net.HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.outputStream.use { it.write(AiKeyTransfer.seal(AiKeyTransfer.decode(secret)!!, nonce, text).toByteArray()) }
                    status = conn.responseCode
                }.start()
                waitFor("la réponse au téléphone") { status != 0 }
                return status
            }
            assertEquals(422, send("http://127.0.0.1:1/rien"))
            waitFor("dit aussi sur le robot") { seen("Pas d'image à cette adresse.").isNotEmpty() }
            assertEquals("", app.prefs.standbyPhotoUrl)
            assertEquals(Prefs.StandbyView.CLOCK, app.prefs.standbyView)
            assertEquals(200, send(server.url))
            waitFor("gardée") { app.prefs.standbyView == Prefs.StandbyView.PHOTOS }
            assertEquals(server.url, app.prefs.standbyPhotoUrl)
            idle(3)
            assertTrue(activity.current is StandbyScreen)
        }
    }

    /** La base simulée répond en temps réel : le temps qu'une commande partie à tort se voie. */
    private fun settle() = repeat(40) { idle() }

    private fun knobPress() {
        val t = SystemClock.uptimeMillis()
        activity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        activity.dispatchKeyEvent(KeyEvent(t, t + 60, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        idle(3)
    }

    /** Programmes agit au relâchement du bouton : l'appui qui rallume l'écran ne lance rien, le suivant oui. */
    @Test fun theKnobPressThatWakesTheScreenStartsNoProgram() {
        start()
        app.prefs.standbyMinutes = 2
        activity.push(ProgramsScreen(activity))
        idle(3)
        // Premier appui : la durée se règle ; un second lancerait le programme.
        knobPress()
        pass(150_000L)
        assertTrue(activity.asleep)
        assertTrue(activity.current is ProgramsScreen)

        knobPress()
        assertFalse("l'appui rallume l'écran", activity.asleep)
        pass(1_000)
        settle()
        assertFalse("rien n'est lancé dans le noir", app.machine.snapshot.jobActive)

        knobPress()
        waitFor("lancé par l'appui suivant") { app.machine.snapshot.jobActive }
    }

    /** De même pendant un programme : l'appui qui rallume l'écran ne le met pas en pause. */
    @Test fun theKnobPressThatWakesTheScreenPausesNoProgram() {
        start()
        app.prefs.standbyMinutes = 30
        app.prefs.jobStandbyMinutes = 2
        activity.push(ProgramsScreen(activity))
        idle(3)
        knobPress()
        pass(400)
        knobPress()
        waitFor("en cours") { app.machine.snapshot.state == JobState.RUNNING }
        pass(150_000L)
        assertTrue(activity.asleep)

        knobPress()
        assertFalse(activity.asleep)
        pass(1_000)
        settle()
        assertEquals("le programme continue", JobState.RUNNING, app.machine.snapshot.state)

        knobPress()
        waitFor("en pause à l'appui suivant") { app.machine.snapshot.state == JobState.PAUSED }
    }

    /** L'appui qui rallume l'écran, gardé enfoncé : ses répétitions ne lancent rien non plus. */
    @Test fun holdingTheKnobThatWakesTheScreenStartsNothing() {
        start()
        app.prefs.standbyMinutes = 2
        activity.push(ManualScreen(activity))
        pass(150_000L)
        assertTrue(activity.asleep)

        val t = SystemClock.uptimeMillis()
        activity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        assertFalse(activity.asleep)
        pass(1_000)
        activity.dispatchKeyEvent(KeyEvent(t, t + 1_000, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 1))
        activity.dispatchKeyEvent(KeyEvent(t, t + 1_050, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        settle()
        assertFalse(app.machine.snapshot.jobActive)

        knobPress()
        waitFor("lancé par l'appui suivant") { app.machine.snapshot.jobActive }
    }

    /** Deux touches d'appui qui se chevauchent au réveil : le relâchement de l'une ne libère pas l'autre. */
    @Test fun overlappingPressKeysThatWakeTheScreenStartNothing() {
        start()
        app.prefs.standbyMinutes = 2
        activity.push(ProgramsScreen(activity))
        idle(3)
        knobPress()
        pass(150_000L)
        assertTrue(activity.asleep)

        val t = SystemClock.uptimeMillis()
        fun key(action: Int, code: Int) = activity.dispatchKeyEvent(KeyEvent(t, t, action, code, 0))
        key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
        key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)
        key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)
        pass(1_000)
        settle()
        assertFalse(app.machine.snapshot.jobActive)
    }
}
