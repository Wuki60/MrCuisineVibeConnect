package app.toque

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.toque.core.i18n.I18n
import app.toque.core.machine.JobState
import app.toque.core.robot.RobotProfiles
import app.toque.core.time.KitchenTimerList
import app.toque.machine.MachineService
import app.toque.ui.MainActivity
import app.toque.ui.Timers
import app.toque.ui.Ui
import app.toque.ui.screens.ManualScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import org.robolectric.shadows.ShadowPowerManager
import java.io.File
import java.time.Duration

/**
 * Les minuteurs de cuisine sur l'écran de veille. L'écran passe au noir avec l'heure pendant qu'un minuteur
 * court : il reste dessous, son nom et ce qui lui reste, à la seconde. Ils sont trois au plus, une ligne
 * chacun, celui qui finit le premier en haut. Pendant un programme, ils se rangent sous son décompte. La fin
 * d'un minuteur rallume l'écran ; sur le Connect, un minuteur qui court retient l'extinction totale.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w1024dp-h600dp-land-mdpi", application = ScreenshotApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StandbyTimersTest {
    private val outDir = File(System.getProperty("toque.screenshots") ?: "build/screenshots").apply { mkdirs() }
    private lateinit var activity: MainActivity
    private var activityController: ActivityController<MainActivity>? = null
    private var serviceController: ServiceController<MachineService>? = null

    private val app get() = RuntimeEnvironment.getApplication() as ScreenshotApp
    private val timers get() = Timers.of(activity)

    @After fun tearDown() {
        try { for (t in timers.running) timers.cancel(t.id); timers.acknowledge() } catch (_: Throwable) {}
        try { app.machine.stop() } catch (_: Throwable) {}
        try { activityController?.pause()?.stop()?.destroy() } catch (_: Throwable) {}
        try { serviceController?.destroy() } catch (_: Throwable) {}
        idle(2)
        RobotProfiles.active = RobotProfiles.MC_CONNECT
        I18n.select("fr")
    }

    private fun idle(rounds: Int = 1) {
        repeat(rounds) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Le temps passe (horloge des essais) : la veille et les minuteurs le comptent. */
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

    private fun layout() {
        idle(2)
        decor.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 1024, 600)
    }

    private fun shot(name: String) {
        layout()
        val bmp = Bitmap.createBitmap(1024, 600, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Les grands chiffres de l'écran de veille : l'heure au repos, le décompte pendant un programme. */
    private fun bigDigits(): TextView = texts(decor).filter { shown(it) && it.textSize >= 140f }.single()

    private val hint get() = seen("Touchez l'écran pour reprendre")

    private fun onScreen(v: View): IntArray = IntArray(2).also { v.getLocationOnScreen(it) }

    /** La ligne d'un minuteur sur l'écran de veille : son nom et, à droite, ce qui lui reste. */
    private class Line(val name: TextView, val time: TextView)

    private fun line(label: String): Line {
        // Le nom se trouve aussi ailleurs (message de fin sous la veille) : la ligne est celle qui porte un temps.
        val name = seen(label).single { n -> (n.parent as ViewGroup).let { row -> texts(row).any { it !== n && Regex("[\\d:]+").matches(it.text) } } }
        val time = texts(name.parent as View).single { it !== name }
        return Line(name, time)
    }

    /** La ligne suit son minuteur à la seconde : elle est réécrite une fois par seconde, comme la barre du haut. */
    private fun assertFollows(label: String, l: Line) {
        val t = timers.running.single { it.label == label }
        val shown = l.time.text.split(":").fold(0) { all, part -> all * 60 + part.toInt() }
        val real = ((t.remaining(timers.now()) + 999) / 1000).toInt()
        assertTrue("« ${l.time.text} » affiché, $real s restantes", shown - real in 0..1)
    }

    /** Une cuisson manuelle lancée sur la base simulée : elle tourne (une minute en temps réel, bien plus que l'essai). */
    private fun startCooking() {
        val manual = ManualScreen(activity)
        activity.push(manual)
        idle(3)
        assertTrue(manual.onKnobPress())
        waitFor("en cours") { app.machine.snapshot.state == JobState.RUNNING }
        idle(3)
    }

    @Test fun aRunningTimerStaysUnderTheClockOfTheStandbyScreen() {
        start()
        app.prefs.standbyMinutes = 2
        timers.start("Nouilles", 10 * 60_000L)
        pass(2 * 60_000L + 15_000L)
        assertTrue("un minuteur qui court ne retient pas la veille", activity.asleep)
        layout()

        val l = line("Nouilles")
        assertFollows("Nouilles", l)
        assertTrue("moins de 8 minutes : « ${l.time.text} »", l.time.text.startsWith("07:"))
        // Sous l'heure, au-dessus de la phrase du bas.
        val clock = bigDigits()
        assertEquals("l'heure reste en grand", MainActivity.now(), clock.text.toString())
        assertTrue("sous l'heure", onScreen(clock)[1] + clock.height <= onScreen(l.name)[1])
        assertTrue("au-dessus de la phrase du bas", onScreen(l.name)[1] + l.name.height <= onScreen(hint.single())[1])
        assertTrue("le temps à droite du nom", onScreen(l.name)[0] + l.name.width <= onScreen(l.time)[0])
        shot("veille-minuteurs-1-un-minuteur")

        // Il avance à la seconde, sans attendre la minute de l'heure.
        val before = l.time.text.toString()
        pass(3_000L)
        assertTrue(activity.asleep)
        assertFalse("le décompte avance : « $before »", line("Nouilles").time.text.toString() == before)

        // Le premier geste ne fait que rallumer : le minuteur court toujours, dans la barre du haut.
        touch()
        assertFalse(activity.asleep)
        assertTrue(hint.isEmpty())
        assertEquals(1, timers.running.size)
    }

    @Test fun withoutATimerTheStandbyScreenIsAsBefore() {
        start()
        app.prefs.standbyMinutes = 2
        pass(2 * 60_000L + 15_000L)
        assertTrue(activity.asleep)
        layout()
        assertEquals(MainActivity.now(), bigDigits().text.toString())
        // L'heure, la phrase du bas, et rien d'autre.
        assertEquals(listOf(MainActivity.now(), "Touchez l'écran pour reprendre"),
            texts(hint.single().parent as View).filter { shown(it) }.map { it.text.toString() })
    }

    @Test fun threeTimersTakeOneLineEachTheSoonestFirst() {
        start()
        app.prefs.standbyMinutes = 2
        // Lancés dans le désordre ; un nom plus long que la place (le nom d'une étape de recette peut l'être).
        val long = "Laisser reposer la pâte à brioche sous un linge humide près du four tiède"
        timers.start("Sauce", 25 * 60_000L)
        timers.start("Œufs", 7 * 60_000L)
        timers.start(long, 90 * 60_000L)
        assertEquals(KitchenTimerList.MAX, timers.running.size)
        pass(2 * 60_000L + 15_000L)
        assertTrue(activity.asleep)
        layout()

        val lines = listOf(line("Œufs"), line("Sauce"), line(long))
        val tops = lines.map { onScreen(it.name)[1] }
        assertEquals("celui qui finit le premier en haut : $tops", tops.sorted(), tops)
        assertEquals("une ligne chacun", 3, tops.distinct().size)
        // Les temps l'un sous l'autre, alignés à droite ; les noms alignés à gauche.
        assertEquals("temps alignés à droite", 1, lines.map { onScreen(it.time)[0] + it.time.width }.distinct().size)
        assertEquals("noms alignés à gauche", 1, lines.map { onScreen(it.name)[0] }.distinct().size)
        assertTrue("plus d'une heure : « ${lines[2].time.text} »", Regex("1:\\d\\d:\\d\\d").matches(lines[2].time.text))
        // Le nom trop long est coupé, sa ligne tient dans l'écran et ne recouvre pas son temps.
        val cut = lines[2].name
        assertTrue("nom coupé", cut.layout.getEllipsisCount(cut.lineCount - 1) > 0)
        assertEquals(1, cut.lineCount)
        assertTrue(onScreen(cut)[0] >= 0 && onScreen(lines[2].time)[0] + lines[2].time.width <= 1024)
        assertTrue(onScreen(cut)[0] + cut.width <= onScreen(lines[2].time)[0])
        // Tout tient : l'heure au-dessus, la phrase du bas dessous, dans l'écran.
        val clock = bigDigits()
        assertTrue(onScreen(clock)[1] >= 0)
        assertTrue(onScreen(clock)[1] + clock.height <= tops.first())
        assertTrue(onScreen(hint.single())[1] + hint.single().height <= 600)
        shot("veille-minuteurs-2-trois-minuteurs")
    }

    @Test fun duringAProgramTheTimersGoUnderItsCountdown() {
        start()
        app.prefs.standbyMinutes = 30
        app.prefs.jobStandbyMinutes = 2
        startCooking()
        timers.start("Riz", 12 * 60_000L)
        pass(2 * 60_000L + 15_000L)
        assertTrue("écran de veille pendant le programme", activity.asleep)
        assertEquals(JobState.RUNNING, app.machine.snapshot.state)
        layout()

        // En grand, le décompte du programme, son nom au-dessus ; le minuteur dessous, avec le sien.
        val countdown = bigDigits()
        assertFalse("le décompte et non l'heure", countdown.text.toString() == MainActivity.now())
        val step = seen("Cuisson manuelle").single { it.parent === countdown.parent }
        assertTrue(onScreen(step)[1] + step.height <= onScreen(countdown)[1])
        val l = line("Riz")
        assertTrue("sous le décompte", onScreen(countdown)[1] + countdown.height <= onScreen(l.name)[1])
        assertFollows("Riz", l)
        shot("veille-minuteurs-3-pendant-un-programme")
    }

    /** La fin d'un minuteur rallume l'écran ; laissé sans « OK », il reste sur la veille suivante, à 00:00. */
    @Test fun theEndOfATimerLightsTheScreenAndAnUnansweredOneStaysOnTheNextStandby() {
        start()
        app.prefs.standbyMinutes = 2
        app.prefs.sound = false
        timers.start("Thé", 4 * 60_000L)
        timers.start("Gratin", 40 * 60_000L)
        pass(2 * 60_000L + 15_000L)
        assertTrue(activity.asleep)
        pass(2 * 60_000L)
        assertFalse("la fin d'un minuteur rallume", activity.asleep)
        assertEquals(1, seen("Minuteur terminé").size)

        // Personne ne répond : la sonnerie s'arrête après deux minutes, puis la veille revient.
        pass(Timers.RING_MS + 2 * 60_000L + 15_000L)
        assertTrue(activity.asleep)
        layout()
        val done = line("Thé")
        val next = line("Gratin")
        assertEquals("00:00", done.time.text.toString())
        assertEquals("fini sans « OK » : la teinte de l'avertissement", Ui.WARN_ON_DARK, done.time.currentTextColor)
        assertFalse(next.time.currentTextColor == Ui.WARN_ON_DARK)
        assertTrue("le minuteur fini en haut", onScreen(done.name)[1] < onScreen(next.name)[1])
        shot("veille-minuteurs-4-un-minuteur-fini")

        // Un geste rallume : le message de fin attend toujours son « OK ».
        touch()
        assertFalse(activity.asleep)
        assertEquals(1, seen("Minuteur terminé").size)
        click("OK")
        assertTrue(timers.ringing.isEmpty())
        assertEquals(listOf("Gratin"), timers.running.map { it.label })
    }

    /**
     * Extinction totale (Connect relié à sa vraie base) : écran éteint, on ne verrait plus le minuteur. Tant
     * qu'un minuteur court, la veille reste donc l'écran noir ordinaire ; sans minuteur, l'extinction revient.
     */
    @Test fun aRunningTimerHoldsBackDeepSleep() {
        start()
        RobotProfiles.active = RobotProfiles.MC_CONNECT
        app.prefs.mode = Prefs.Mode.HARDWARE
        app.prefs.deepSleep = true
        app.prefs.standbyMinutes = 2
        app.prefs.sound = false

        pass(2 * 60_000L + 15_000L)
        assertTrue(activity.asleep)
        layout()
        assertTrue("extinction totale : rien à l'écran", hint.isEmpty())
        touch()
        assertFalse(activity.asleep)

        timers.start("Nouilles", 5 * 60_000L)
        pass(2 * 60_000L + 15_000L)
        assertTrue(activity.asleep)
        layout()
        assertEquals("un minuteur court : l'écran noir ordinaire", 1, hint.size)
        assertFollows("Nouilles", line("Nouilles"))
        assertFalse("la base n'est pas mise en veille", app.machine.snapshot.standby)

        // Le minuteur finit, on répond : la veille suivante est de nouveau l'extinction totale.
        pass(3 * 60_000L)
        assertFalse(activity.asleep)
        click("OK")
        assertTrue(timers.running.isEmpty() && timers.ringing.isEmpty())
        pass(2 * 60_000L + 15_000L)
        assertTrue(activity.asleep)
        layout()
        assertTrue("plus de minuteur : extinction totale", hint.isEmpty())
    }

    /**
     * Extinction totale : le noyau du Connect envoie la touche POWER quand la molette est pressée rétroéclairage
     * à 0. Android, resté allumé, s'endort : l'écran s'allumait un instant puis s'éteignait, et il fallait un
     * second appui. Toque rallume Android, que POWER arrive seul ou juste après la touche de la molette ; un
     * sommeil d'Android qui ne vient pas de là n'est pas touché. Dans les deux cas Toque laisse Android
     * rallumer le rétroéclairage et n'écrit le sien qu'après : écrit tout de suite, l'écran clignotait. Une
     * molette qui n'endort pas Android, ou un doigt sur l'écran, le remettent sans attendre Android.
     * (Sans le fichier du rétroéclairage, l'essai suit son écriture au drapeau « extinction totale en cours ».)
     */
    @Test fun aKnobPressOutOfDeepSleepDoesNotLeaveAndroidAsleep() {
        start()
        RobotProfiles.active = RobotProfiles.MC_CONNECT
        app.prefs.mode = Prefs.Mode.HARDWARE
        app.prefs.deepSleep = true
        app.prefs.standbyMinutes = 2
        app.prefs.sound = false
        val power = shadowOf(activity.getSystemService(Context.POWER_SERVICE) as PowerManager)
        val controller = activityController!!
        // Android s'endort : il n'est plus « interactif », et l'activité au premier plan est mise en pause.
        fun androidSleeps() {
            ShadowPowerManager.clearWakeLocks()
            power.setIsInteractive(false)
            controller.pause()
            idle(2)
        }
        fun androidWakes() {
            power.setIsInteractive(true)
            controller.resume()
            idle(2)
        }
        fun wokenByToque() = ShadowPowerManager.getLatestWakeLock()?.isHeld == true

        // Toque allumé, sans extinction totale : ce sommeil n'est pas le sien, il n'y touche pas.
        androidSleeps()
        assertNull(ShadowPowerManager.getLatestWakeLock())
        androidWakes()

        // POWER seul pendant l'extinction totale : l'appui réveille Toque et la base, Android est rallumé.
        pass(2 * 60_000L + 15_000L)
        assertTrue(activity.asleep)
        waitFor("base en veille") { app.machine.snapshot.standby }
        app.prefs.deepSleepActive = true
        androidSleeps()
        assertFalse("l'appui a réveillé Toque", activity.asleep)
        assertTrue("Android est rallumé", wokenByToque())
        waitFor("base réveillée") { !app.machine.snapshot.standby }
        Thread.sleep(100)
        assertTrue("le rétroéclairage attend Android", app.prefs.deepSleepActive)
        // Le sommeil avait eu le temps d'arrêter l'activité : elle repart comme après tout réveil, sans l'écrire non plus.
        controller.stop()
        power.setIsInteractive(true)
        controller.restart().resume()
        idle(2)
        assertFalse(activity.asleep)
        Thread.sleep(100)
        assertTrue("le rétroéclairage attend toujours Android", app.prefs.deepSleepActive)
        pass(1_500)
        waitFor("rétroéclairage remis par Toque, après Android") { !app.prefs.deepSleepActive }

        // La touche de la molette arrive d'abord et réveille Toque ; le POWER du même appui endort Android après.
        pass(2 * 60_000L + 15_000L)
        assertTrue(activity.asleep)
        app.prefs.deepSleepActive = true
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F5))
        idle()
        assertFalse(activity.asleep)
        pass(90)
        androidSleeps()
        assertTrue("Android est rallumé", wokenByToque())
        androidWakes()
        pass(600)
        Thread.sleep(100)
        assertTrue("le rétroéclairage attend Android, bien après le délai de la molette", app.prefs.deepSleepActive)
        pass(1_500)
        waitFor("rétroéclairage remis par Toque, après Android") { !app.prefs.deepSleepActive }

        // La molette réveille sans qu'Android s'endorme (pas de POWER) : Toque remet le rétroéclairage peu après.
        pass(2 * 60_000L + 15_000L)
        assertTrue(activity.asleep)
        app.prefs.deepSleepActive = true
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F5))
        idle()
        assertFalse(activity.asleep)
        Thread.sleep(100)
        assertTrue("le rétroéclairage attend de savoir si Android s'endort", app.prefs.deepSleepActive)
        pass(300)
        waitFor("rétroéclairage remis sans Android") { !app.prefs.deepSleepActive }

        // Un doigt sur l'écran : aucun POWER à attendre, le rétroéclairage est remis tout de suite.
        pass(2 * 60_000L + 15_000L)
        assertTrue(activity.asleep)
        app.prefs.deepSleepActive = true
        touch()
        assertFalse(activity.asleep)
        waitFor("rétroéclairage remis tout de suite") { !app.prefs.deepSleepActive }

        // Quelques secondes plus tard, un sommeil d'Android ne vient plus de cet appui.
        pass(5_000)
        androidSleeps()
        assertNull(ShadowPowerManager.getLatestWakeLock())
        androidWakes()
        assertFalse(activity.asleep)
    }
}
