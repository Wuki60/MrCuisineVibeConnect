package app.toque

import android.content.ComponentName
import android.content.Intent
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Rect
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.machine.LinkState
import app.toque.core.machine.Snapshot
import app.toque.core.machine.Verdict
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.Step
import app.toque.machine.Ipc
import app.toque.machine.MachineService
import app.toque.core.robot.RobotProfiles
import app.toque.recipes.LidlSync
import app.toque.recipes.SyncProgress
import app.toque.ui.MachineModeSetup
import app.toque.ui.MainActivity
import app.toque.ui.TopBar
import app.toque.ui.screens.HomeScreen
import app.toque.ui.screens.OnboardingScreen
import app.toque.ui.screens.SettingsScreen
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w1024dp-h600dp-land-mdpi", application = ScreenshotApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingScreenTest {
    private fun findText(view: View, text: String): View? {
        if (view is TextView && view.text.toString() == text) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findText(view.getChildAt(i), text)?.let { return it }
        return null
    }

    private fun topBar(view: View): TopBar? {
        if (view is TopBar) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) topBar(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun layout(view: View) {
        view.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1024, 600)
    }

    /** Robolectric reports a connected network: cut it so that no sync is started behind the test. */
    private fun offline(app: ScreenshotApp) {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(cm).setActiveNetworkInfo(null)
    }

    /** A real-mode UI with a fake service: no machine loop, root access or serial port. */
    private fun withHardwareStep(step: SetupStep, snapshot: Snapshot? = null,
                                 onRequest: (Prefs) -> Unit = {}, test: (MainActivity, () -> Message) -> Unit) {
        val app = RuntimeEnvironment.getApplication() as ScreenshotApp
        app.getSharedPreferences("toque", Context.MODE_PRIVATE).edit().clear().commit()
        app.prefs.initializeSetup(updated = false)
        app.prefs.robotId = RobotProfiles.MC_CONNECT.id
        app.prefs.mode = Prefs.Mode.HARDWARE
        app.prefs.twinPort = 0
        app.prefs.setupStep = step
        offline(app)
        val requests = ArrayList<Message>()
        val service = Messenger(Handler(Looper.getMainLooper()) { msg ->
            if (msg.what == Ipc.RECONFIGURE) {
                onRequest(app.prefs)
                requests.add(Message.obtain(msg))
            }
            if (msg.what == Ipc.REGISTER && snapshot != null) msg.replyTo.send(Message.obtain(null, Ipc.SNAPSHOT).apply {
                data = Ipc.snapshotToBundle(snapshot)
            })
            true
        })
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java), service.binder)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            test(controller.get()) { requests.removeAt(0) }
        } finally {
            controller.pause().stop().destroy()
            RobotProfiles.active = RobotProfiles.MC_CONNECT
            I18n.select("fr")
        }
    }

    private fun reply(request: Message, verdict: Verdict) {
        request.replyTo.send(Message.obtain(null, Ipc.REPLY, request.arg1, 0).apply {
            data = Ipc.verdictToBundle(verdict)
        })
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun click(view: View, text: String) {
        layout(view)
        var target = findText(view, text) ?: error("Missing: $text")
        while (!target.isClickable) target = target.parent as? View ?: error("Not clickable: $text")
        assertTrue("Button outside the visible screen: $text", target.getGlobalVisibleRect(Rect()))
        assertTrue(target.performClick())
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun shot(a: MainActivity, filename: String) {
        val root = a.window.decorView
        layout(root)
        val bitmap = Bitmap.createBitmap(1024, 600, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val dir = File(System.getProperty("toque.screenshots") ?: "build/screenshots").apply { mkdirs() }
        File(dir, filename).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun setupFitsRobotScreenWithAndWithoutSettingsBar() {
        val snapshot = Snapshot(link = LinkState.READY, transportUp = true, hasSample = true,
            transportName = "Motorbasis (${RobotProfiles.MC_CONNECT.serialDevice})", rxFrames = 10,
            sampleAgeMs = 20, scaleState = "normal", bowlDetected = true)
        withHardwareStep(SetupStep.WELCOME, snapshot) { a, _ ->
            val overflow = mutableListOf<String>()
            for (review in listOf(false, true)) {
                if (review) {
                    a.prefs.finishSetup()
                    a.prefs.startSetup()
                }
                for (language in I18n.languages) {
                    I18n.select(language.code)
                    for (step in SetupStep.values()) {
                        a.prefs.setupStep = step
                        val page = OnboardingScreen(a)
                        a.replace(page)
                        layout(a.window.decorView)
                        val root = page.view as ViewGroup
                        val scroll = (0 until root.childCount).map(root::getChildAt).filterIsInstance<ScrollView>().single()
                        val extra = scroll.getChildAt(0).height - scroll.height
                        if (extra > 0) overflow += "${language.code} $step review=$review: $extra px"
                        fun checkBounds(view: View) {
                            if (view.visibility != View.VISIBLE) return
                            if (view.isClickable || (view is TextView && view.text.isNotEmpty())) {
                                val bounds = Rect()
                                if (!view.getLocalVisibleRect(bounds) || bounds.height() != view.height || bounds.width() != view.width)
                                    overflow += "${language.code} $step review=$review: clipped ${(view as? TextView)?.text ?: view.javaClass.simpleName}"
                            }
                            if (view is ViewGroup) for (i in 0 until view.childCount) checkBounds(view.getChildAt(i))
                        }
                        checkBounds(root)
                        if (language.code == "de") {
                            val mode = if (review) "review" else "first"
                            shot(a, "onboarding-$mode-${step.ordinal + 1}-de.png")
                        }
                    }
                }
            }
            assertTrue(overflow.joinToString("\n"), overflow.isEmpty())
        }
    }

    @Test fun freshInstallationCannotSelectRealMachineBeforeModelConfirmation() {
        val app = RuntimeEnvironment.getApplication() as ScreenshotApp
        app.getSharedPreferences("toque", Context.MODE_PRIVATE).edit().clear().commit()
        app.prefs.siteCommunity = false
        val machine = Robolectric.buildService(MachineService::class.java).create()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java),
            machine.get().onBind(Intent(app, MachineService::class.java)))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val a = controller.get()
            assertTrue(a.current is OnboardingScreen)
            assertEquals(SetupState.ACTIVE, app.prefs.setupState)
            assertFalse(app.prefs.robotConfirmed)
            assertFalse(app.prefs.remoteStart)
            assertEquals(View.GONE, topBar(a.window.decorView)?.visibility)
            // Explicitly skipping the first screen leaves setup resumable on Home.
            click(a.window.decorView, "Passer la configuration")
            assertEquals(SetupState.PAUSED, app.prefs.setupState)
            assertTrue(a.current is HomeScreen)
            assertEquals(View.VISIBLE, topBar(a.window.decorView)?.visibility)
            click(a.window.decorView, "Reprendre la configuration")
            assertEquals(SetupStep.WELCOME, app.prefs.setupStep)
            assertEquals(View.GONE, topBar(a.window.decorView)?.visibility)
            layout(a.window.decorView)
            val autoLabel = tr("Automatique (langue du système)") + " · " + I18n.current.name
            val automatic = findText(a.current!!.view, autoLabel) ?: error("Missing selected language")
            assertTrue((automatic.parent as View).isSelected)
            val german = findText(a.current!!.view, "Deutsch") ?: error("Missing German language option")
            assertFalse((german.parent as View).isSelected)
            assertTrue(german.getGlobalVisibleRect(Rect()))
            // Choosing a language redraws the assistant in place, without recreating the activity.
            click(a.window.decorView, "Deutsch")
            assertSame(a, controller.get())
            assertTrue(a.current is OnboardingScreen)
            assertNotNull(findText(a.current!!.view, "Willkommen bei Toque"))
            shot(a, "onboarding-welcome-de.png")
            click(a.window.decorView, tr("Continuer"))
            shot(a, "onboarding-device-de.png")
            click(a.window.decorView, tr("Continuer"))
            click(a.window.decorView, tr("Continuer"))
            val firstDownload = tr("Les recettes seront téléchargées automatiquement après la configuration.")
            assertNotNull(findText(a.current!!.view, firstDownload))
            val lastResult = "02/01 um 10:47 : 1772 Lidl-Rezepte auf dem neuesten Stand"
            app.prefs.lastSyncResult = lastResult
            repeat(2) { click(a.window.decorView, tr("Continuer")) }
            assertEquals(SetupStep.FINISH, app.prefs.setupStep)
            assertNull(findText(a.current!!.view, firstDownload))
            assertNull(findText(a.current!!.view, tr("Jamais synchronisé")))
            assertNull(findText(a.current!!.view, lastResult))
            SyncProgress.start("Sync in progress")
            try {
                assertNull(findText(a.current!!.view, "Sync in progress"))
            } finally {
                SyncProgress.finished()
                shadowOf(Looper.getMainLooper()).idle()
            }
            assertNull(findText(a.current!!.view, lastResult))
            repeat(2) { click(a.window.decorView, tr("Retour")) }
            offline(app)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
            assertEquals(SetupStep.RECIPES, app.prefs.setupStep)
            shot(a, "onboarding-recipes-de.png")
            click(a.window.decorView, tr("Retour"))
            click(a.window.decorView, tr("Retour"))
            click(a.window.decorView, tr("Retour"))
            click(a.window.decorView, "Français")
            assertNotNull(findText(a.current!!.view, "Bienvenue dans Toque"))
            click(a.window.decorView, "Continuer")
            val robot = RobotProfiles.MC_CONNECT
            val robotLabel = robot.displayName + " (" + robot.models.joinToString(", ") + ")"
            // Without detection the robot tile opens the model picker, never the motor link.
            assertNull(findText(a.current!!.view, robotLabel))
            click(a.window.decorView, tr("Avec mon robot"))
            assertNotNull(findText(a.window.decorView, robotLabel))
            click(a.window.decorView, tr("Annuler"))
            assertNotNull(findText(a.current!!.view, "Continuer"))
            click(a.window.decorView, tr("Avec mon robot"))
            click(a.window.decorView, robotLabel)
            assertNotNull(findText(a.current!!.view, tr("Confirmer et connecter")))
            assertFalse(app.prefs.robotConfirmed)
            assertEquals(Prefs.Mode.DEMO, app.prefs.mode)
            click(a.window.decorView, tr("Retour"))
            click(a.window.decorView, "Continuer")
            val useTwin = tr("Utiliser le jumeau numérique")
            assertNull(findText(a.window.decorView, useTwin))
            click(a.window.decorView, tr("Avancé"))
            click(a.window.decorView, useTwin)
            assertTrue(findText(a.current!!.view, app.prefs.twinHost) is EditText)
            assertNotNull(findText(a.current!!.view, "Appliquer"))
            assertEquals(Prefs.Mode.DEMO, app.prefs.mode)
            click(a.window.decorView, tr("Essayer Toque"))
            click(a.window.decorView, "Continuer")
            assertEquals(SetupStep.WIFI, app.prefs.setupStep) // no knob without a robot
            assertEquals(Prefs.Mode.DEMO, app.prefs.mode)
            click(a.window.decorView, "Retour")
            assertEquals(SetupStep.ROBOT, app.prefs.setupStep)
            // Leaving sits on the far left, away from Back and Next.
            layout(a.window.decorView)
            fun left(text: String) = Rect().also { findText(a.current!!.view, text)!!.getGlobalVisibleRect(it) }.left
            assertTrue(left("Passer la configuration") < left("Retour"))
            assertTrue(left("Retour") < left("Continuer"))
            click(a.window.decorView, tr("Avancé"))
            click(a.window.decorView, tr("Autre modèle"))
            click(a.window.decorView, robotLabel)
            assertNull(app.prefs.simulationRobot)
            assertNull(findText(a.current!!.view, tr("Piloter mon %s", robot.displayName)))
            click(a.window.decorView, "Appliquer")
            val until = System.currentTimeMillis() + 5_000
            while (app.prefs.setupStep == SetupStep.ROBOT && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertFalse(app.prefs.robotConfirmed)
            assertEquals(robot, app.prefs.simulationRobot)
            assertEquals(Prefs.Mode.DEMO, app.prefs.mode)
            assertEquals(SetupStep.WIFI, app.prefs.setupStep)
            // A completed demo setup without a confirmed model must not trigger the legacy question.
            app.prefs.finishSetup()
            a.home()
            controller.recreate()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(controller.get().current is HomeScreen)
            assertFalse(controller.get().overlayShown)
        } finally {
            controller.pause().stop().destroy()
            machine.destroy()
        }
    }

    @Test fun reopeningCompletedSetupAndClosingDoesNotShowResume() {
        val app = RuntimeEnvironment.getApplication() as ScreenshotApp
        app.prefs.finishSetup()
        val machine = Robolectric.buildService(MachineService::class.java).create()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java),
            machine.get().onBind(Intent(app, MachineService::class.java)))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val a = controller.get()
            val settings = SettingsScreen(a)
            a.push(settings)
            val entry = findText(settings.view, tr("Assistant de configuration")) ?: error("Setup entry missing")
            assertFalse(entry.isShown) // Screen settings no longer contain the entry.
            click(a.window.decorView, tr("Avancé"))
            assertTrue(entry.isShown)
            click(a.window.decorView, tr("Assistant de configuration"))
            assertTrue(a.current is OnboardingScreen)
            assertEquals(View.VISIBLE, topBar(a.window.decorView)?.visibility)
            assertNotNull(findText(a.current!!.view, tr("Fermer")))
            assertNull(findText(a.current!!.view, tr("Passer la configuration")))
            a.onBackPressed()
            assertTrue(a.current is HomeScreen)
            assertEquals(SetupState.COMPLETE, app.prefs.setupState)
            assertNull(findText(a.current!!.view, tr("Reprendre la configuration")))
            a.openSetup()
            click(a.window.decorView, tr("Fermer"))
            assertTrue(a.current is HomeScreen)
            assertEquals(SetupState.COMPLETE, app.prefs.setupState)
            assertNull(findText(a.current!!.view, tr("Reprendre la configuration")))
        } finally {
            controller.pause().stop().destroy()
            machine.destroy()
        }
    }

    @Test fun recognisedRobotReasonUsesTheLanguageChosenInSetup() {
        val app = RuntimeEnvironment.getApplication() as ScreenshotApp
        app.getSharedPreferences("toque", Context.MODE_PRIVATE).edit().clear().commit()
        app.prefs.siteCommunity = false
        val robot = RobotProfiles.MC_CONNECT
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = robot.vendorPackage })
        val machine = Robolectric.buildService(MachineService::class.java).create()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java),
            machine.get().onBind(Intent(app, MachineService::class.java)))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val a = controller.get()
            val before = a.detectedRobot.reason
            click(a.window.decorView, "Deutsch")
            assertNotNull(findText(a.current!!.view, "Schritt 1 von 8"))
            click(a.window.decorView, tr("Continuer"))
            assertNotNull(findText(a.current!!.view, "Schritt 2 von 8"))
            shot(a, "onboarding-recognised-de.png")
            assertNotNull(findText(a.current!!.view, tr("Piloter mon %s", robot.displayName)))
            assertNotNull(findText(a.current!!.view, tr("Confirmer et connecter")))
            assertFalse(app.prefs.robotConfirmed)
            assertEquals(Prefs.Mode.DEMO, app.prefs.mode)
            assertNotNull(findText(a.current!!.view, tr("Vérifiez le modèle sur l'étiquette sous le robot.")))
            click(a.window.decorView, tr("Autre modèle"))
            val smart = RobotProfiles.MC_SMART
            click(a.window.decorView, "${smart.displayName} (${smart.models.single()} · ${tr("en test")})")
            shot(a, "onboarding-smart-de.png")
            assertNotNull(findText(a.current!!.view, tr("Piloter mon %s", smart.displayName)))
            assertFalse(app.prefs.robotConfirmed)
            val reason = tr("appli d'origine %s installée", robot.vendorPackage)
            assertNotEquals(before, reason)
            click(a.window.decorView, tr("Avancé"))
            assertNotNull(findText(a.window.decorView,
                tr("Toque a reconnu ce robot : %s (%s). Vérifiez le modèle sur l'étiquette sous le robot.", robot.displayName, reason)))
            a.closeOverlay()
            click(a.window.decorView, tr("Essayer Toque"))
            click(a.window.decorView, tr("Retour"))
            assertNotNull(findText(a.current!!.view, "Schritt 1 von 6"))
            click(a.window.decorView, "Français")
            click(a.window.decorView, tr("Continuer"))
            assertNotNull(findText(a.current!!.view, tr("Étape %d sur %d", 2, 6)))
            click(a.window.decorView, tr("Continuer"))
            assertEquals(SetupStep.WIFI, app.prefs.setupStep)
            assertFalse(app.prefs.robotConfirmed)
        } finally {
            controller.pause().stop().destroy()
            machine.destroy()
            I18n.select("fr")
        }
    }

    @Test fun changeModelOnlyAfterLeavingHardwareEvenWithInvalidSavedTwinPort() =
        withHardwareStep(SetupStep.ROBOT) { a, request ->
            val view = a.window.decorView
            val smart = RobotProfiles.MC_SMART
            click(view, tr("Autre modèle"))
            click(view, "${smart.displayName} (${smart.models.single()} · ${tr("en test")})")
            click(view, tr("Essayer Toque"))
            click(view, tr("Appliquer"))
            assertEquals(RobotProfiles.MC_CONNECT, a.prefs.robot)
            val change = request()
            assertEquals(Prefs.Mode.DEMO.key, change.data.getString("mode"))
            assertEquals(Prefs.Mode.HARDWARE, Prefs(a).mode)
            reply(change, Verdict.refuse("busy", "busy"))
            assertEquals(Prefs.Mode.HARDWARE, a.prefs.mode)
            assertEquals(RobotProfiles.MC_CONNECT, a.prefs.robot)
            click(view, tr("Appliquer"))
            reply(request(), Verdict.OK)
            assertEquals(Prefs.Mode.DEMO, a.prefs.mode)
            val model = request()
            assertEquals(smart.id, model.data.getString("robotId"))
            assertEquals(SetupStep.ROBOT, a.prefs.setupStep)
            assertEquals(RobotProfiles.MC_CONNECT, a.prefs.robot)
            reply(model, Verdict.refuse("busy", "busy"))
            assertEquals(SetupStep.ROBOT, a.prefs.setupStep)
            assertEquals(RobotProfiles.MC_CONNECT, a.prefs.robot)
            assertEquals(RobotProfiles.MC_CONNECT, RobotProfiles.active)
            click(view, tr("Appliquer"))
            reply(request(), Verdict.OK)
            assertEquals(smart, a.prefs.robot)
            assertEquals(smart, a.prefs.simulationRobot)
            assertEquals(RobotProfiles.MC_CONNECT, a.prefs.confirmedRobot)
            assertEquals(smart, RobotProfiles.active)
            assertEquals(SetupStep.WIFI, a.prefs.setupStep)
        }

    @Test fun aSimulationModelCannotConfirmTheFirstRealMachine() =
        withHardwareStep(SetupStep.ROBOT) { a, request ->
            a.prefs.mode = Prefs.Mode.DEMO
            a.prefs.robotId = ""
            val smart = RobotProfiles.MC_SMART
            a.setRobot(smart, simulation = true)
            shadowOf(Looper.getMainLooper()).idle()
            reply(request(), Verdict.OK)
            assertEquals(smart, Prefs(a).robot)
            assertFalse(Prefs(a).robotConfirmed)
            var result: Boolean? = null
            MachineModeSetup.apply(a, Prefs.Mode.HARDWARE, a.prefs.twinHost, 8765) { result = it }
            assertEquals(false, result)
            assertEquals(Prefs.Mode.DEMO, a.prefs.mode)
        }

    @Test fun settingsCannotReplaceAnActiveHardwareProfileButCanConfirmTheFirstOne() =
        withHardwareStep(SetupStep.ROBOT) { a, request ->
            var result: Boolean? = null
            a.setRobot(RobotProfiles.MC_SMART) { result = it }
            assertEquals(false, result)
            assertEquals(RobotProfiles.MC_CONNECT, a.prefs.robot)
            assertFalse(MachineModeSetup.applying)
            a.prefs.robotId = ""
            a.setRobot(RobotProfiles.MC_CONNECT) { result = it }
            shadowOf(Looper.getMainLooper()).idle()
            val first = request()
            assertFalse(first.data.containsKey("robotId"))
            reply(first, Verdict.OK)
            assertEquals(true, result)
            assertTrue(a.prefs.robotConfirmed)
        }

    @Test fun twinAndBootPreferencesChangeTogetherOnlyAfterAcceptance() =
        withHardwareStep(SetupStep.ROBOT) { a, request ->
            a.prefs.bootLaunch = false
            val oldHost = a.prefs.twinHost
            var result: Boolean? = null
            fun apply() {
                MachineModeSetup.apply(a, Prefs.Mode.TWIN, " kitchen.local ", 9020) { result = it }
                shadowOf(Looper.getMainLooper()).idle()
            }
            apply()
            val change = request()
            assertEquals(Prefs.Mode.TWIN.key, change.data.getString("mode"))
            assertEquals("kitchen.local", change.data.getString("twinHost"))
            assertEquals(9020, change.data.getInt("twinPort"))
            assertNull(result)
            assertEquals(Prefs.Mode.HARDWARE, Prefs(a).mode)
            assertEquals(oldHost, a.prefs.twinHost)
            assertEquals(0, a.prefs.twinPort)
            assertFalse(a.prefs.bootLaunch)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
            val restore = request()
            assertFalse(restore.data.containsKey("mode"))
            reply(restore, Verdict.OK)
            reply(change, Verdict.OK)
            assertEquals(false, result)
            assertEquals(Prefs.Mode.HARDWARE, Prefs(a).mode)
            assertFalse(a.prefs.bootLaunch)
            apply()
            reply(request(), Verdict.OK)
            assertEquals(true, result)
            val saved = Prefs(a)
            assertEquals(Prefs.Mode.TWIN, saved.mode)
            assertEquals("kitchen.local", saved.twinHost)
            assertEquals(9020, saved.twinPort)
            assertTrue(saved.bootLaunch)
        }

    @Test fun stockAppHandoffStopsIfTheMachineRefusesToDisconnect() =
        withHardwareStep(SetupStep.ROBOT) { a, request ->
            var result: Boolean? = null
            MachineModeSetup.restoreVendor(a) { result = it }
            shadowOf(Looper.getMainLooper()).idle()
            val change = request()
            assertEquals(Prefs.Mode.DEMO.key, change.data.getString("mode"))
            assertEquals(Prefs.Mode.HARDWARE, a.prefs.mode)
            assertTrue(a.prefs.bootLaunch)
            reply(change, Verdict.refuse("busy", "busy"))
            assertEquals(false, result)
            assertFalse(MachineModeSetup.applying)
            assertEquals(Prefs.Mode.HARDWARE, a.prefs.mode)
            assertTrue(a.prefs.bootLaunch)
            assertNull(shadowOf(a).nextStartedActivity)
        }

    @Test fun interruptedScrollLearningStillRequiresThePress() =
        withHardwareStep(SetupStep.KNOB) { a, _ ->
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
            val scroll = MotionEvent.obtain(0, 1000, MotionEvent.ACTION_SCROLL, 1,
                arrayOf(MotionEvent.PointerProperties().apply { id = 0 }),
                arrayOf(MotionEvent.PointerCoords().apply { setAxisValue(MotionEvent.AXIS_VSCROLL, -1f) }),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
            try {
                assertTrue(a.dispatchGenericMotionEvent(scroll))
            } finally {
                scroll.recycle()
            }
            assertNotNull(findText(a.current!!.view, tr("Tournez le bouton vers la gauche")))
            assertFalse(a.prefs.knobReady)
            click(a.window.decorView, tr("Passer la configuration"))
            click(a.window.decorView, tr("Reprendre la configuration"))
            assertNotNull(findText(a.current!!.view, tr("Tournez le bouton vers la droite")))
            assertFalse(a.prefs.knobReady)
        }

    @Test fun timedOutModelChangeStaysOnSelectionEvenAfterLateReply() =
        withHardwareStep(SetupStep.ROBOT) { a, request ->
            val view = a.window.decorView
            click(view, tr("Essayer Toque"))
            click(view, tr("Appliquer"))
            reply(request(), Verdict.OK)
            click(view, tr("Retour"))
            click(view, tr("Avancé"))
            click(view, tr("Autre modèle"))
            val smart = RobotProfiles.MC_SMART
            click(view, "${smart.displayName} (${smart.models.single()} · ${tr("en test")})")
            click(view, tr("Appliquer"))
            val delayed = request()
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
            val restore = request()
            assertFalse(restore.data.containsKey("robotId"))
            reply(restore, Verdict.OK)
            reply(delayed, Verdict.OK)
            assertEquals(SetupStep.ROBOT, a.prefs.setupStep)
            assertEquals(RobotProfiles.MC_CONNECT, a.prefs.robot)
            assertEquals(RobotProfiles.MC_CONNECT, RobotProfiles.active)
        }

    @Test fun nextConfigurationReadsTheAcknowledgedBowlSetting() {
        val savedAtRequest = mutableListOf<Boolean>()
        withHardwareStep(SetupStep.CHECK, onRequest = { savedAtRequest.add(it.requireBowl) }) { a, request ->
            click(a.window.decorView, tr("Exiger la détection du bol"))
            var completed = false
            a.machine.reconfigure { completed = it.ok }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(false), savedAtRequest)
            reply(request(), Verdict.OK)
            assertEquals(listOf(false, true), savedAtRequest)
            reply(request(), Verdict.OK)
            assertTrue(completed)
        }
    }

    @Test fun twinDraftSurvivesModelPickerAndModeSwitchWithoutSaving() =
        withHardwareStep(SetupStep.ROBOT) { a, _ ->
            val view = a.window.decorView
            val original = a.prefs.twinHost
            fun useTwin() {
                click(view, tr("Avancé"))
                click(view, tr("Utiliser le jumeau numérique"))
            }
            useTwin()
            (findText(view, original) as EditText).setText("kitchen.local")
            (findText(view, "0") as EditText).setText("0099")
            click(view, tr("Avancé"))
            click(view, tr("Autre modèle"))
            val robot = RobotProfiles.MC_CONNECT
            click(view, "${robot.displayName} (${robot.models.joinToString(", ")})")
            assertTrue(findText(view, "kitchen.local") is EditText)
            assertTrue(findText(view, "0099") is EditText)
            click(view, tr("Essayer Toque"))
            useTwin()
            assertTrue(findText(view, "kitchen.local") is EditText)
            assertTrue(findText(view, "0099") is EditText)
            assertEquals(original, a.prefs.twinHost)
            assertEquals(0, a.prefs.twinPort)
        }

    @Test fun bowlSettingsAreOnlySavedAfterTheMachineAcceptsThem() =
        withHardwareStep(SetupStep.CHECK) { a, request ->
            val view = a.window.decorView
            click(view, tr("Exiger la détection du bol"))
            val rejected = request()
            assertTrue(rejected.data.getBoolean("requireBowl"))
            assertFalse(a.prefs.requireBowl)
            reply(rejected, Verdict.refuse("busy", "busy"))
            assertFalse(a.prefs.requireBowl)
            click(view, tr("Exiger la détection du bol"))
            val accepted = request()
            assertTrue(accepted.data.getBoolean("requireBowl"))
            reply(accepted, Verdict.OK)
            assertTrue(a.prefs.requireBowl)
            click(view, tr("Inverser le capteur du bol"))
            val invert = request()
            assertTrue(invert.data.getBoolean("requireBowl"))
            assertTrue(invert.data.getBoolean("invertBowl"))
            reply(invert, Verdict.refuse("busy", "busy"))
            assertFalse(a.prefs.invertBowl)
            click(view, tr("Inverser le capteur du bol"))
            val delayed = request()
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
            val restore = request()
            assertFalse(restore.data.containsKey("invertBowl"))
            reply(restore, Verdict.OK)
            reply(delayed, Verdict.OK)
            assertFalse(a.prefs.invertBowl)
        }

    @Test fun configuredKnobOffersAnExplicitRetryAndKeepsThePreviousMapping() =
        withHardwareStep(SetupStep.KNOB) { a, _ ->
            I18n.select("de")
            a.prefs.knobPress = android.view.KeyEvent.KEYCODE_F5
            a.replace(OnboardingScreen(a))
            val view = a.window.decorView
            assertNotNull(findText(view, "Drehknopf eingerichtet"))
            assertNull(findText(view, "Drehknopf einrichten"))
            shot(a, "onboarding-knob-ready-de.png")
            click(view, "Erneut einrichten")
            assertNotNull(findText(view, tr("Tournez le bouton vers la droite")))
            assertNull(findText(view, "Drehknopf eingerichtet"))
            click(view, tr("Continuer"))
            assertEquals(android.view.KeyEvent.KEYCODE_F5, a.prefs.knobPress)
        }

    @Test fun configuredRecipesOnlyShowLiveProgress() =
        withHardwareStep(SetupStep.RECIPES) { a, _ ->
            a.prefs.finishSetup()
            a.prefs.startSetup()
            a.prefs.setupStep = SetupStep.RECIPES
            I18n.select("de")
            a.replace(OnboardingScreen(a))
            val view = a.window.decorView
            assertNull(findText(view, tr("Vous pourrez télécharger les recettes plus tard dans Réglages › Recettes.")))
            shot(a, "onboarding-recipes-review-de.png")
            SyncProgress.start("Sync in progress")
            try {
                layout(view)
                assertTrue(findText(view, "Sync in progress")?.isShown == true)
            } finally {
                SyncProgress.finished()
                shadowOf(Looper.getMainLooper()).idle()
            }
            assertNull(findText(view, "Sync in progress"))
        }

    @Test fun absentKnobIsNotReportedAsLearned() =
        withHardwareStep(SetupStep.KNOB) { a, _ ->
            val view = a.window.decorView
            click(view, tr("Pas de bouton sur cet appareil"))
            assertNull(findText(view, tr("Régler à nouveau")))
            click(view, tr("Réglage du bouton"))
            assertNotNull(findText(view, tr("Tournez le bouton vers la droite")))
            click(view, tr("Pas de bouton sur cet appareil"))
            repeat(4) { click(view, tr("Continuer")) }
            assertEquals(SetupStep.FINISH, a.prefs.setupStep)
            assertNotNull(findText(view, tr("Pas de bouton sur cet appareil")))
            assertNull(findText(view, tr("Bouton rotatif réglé")))
            assertNull(findText(view, tr("Toque est prêt")))
            assertNotNull(findText(view, tr("Base non connectée")))
        }

    @Test fun stockServiceRollbackPreservesItsPreviousOverride() {
        val app = RuntimeEnvironment.getApplication() as ScreenshotApp
        val robot = RobotProfiles.MC_CONNECT
        val component = ComponentName(robot.vendorPackage, "${robot.vendorPackage}.${robot.vendorHardwareService}")
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = component.packageName
            services = arrayOf(ServiceInfo().apply { packageName = component.packageName; name = component.className })
        })
        val sync = LidlSync(app, app.prefs, app.recipes, app.log)
        val commands = ArrayList<String>()
        sync.disableForSetup {
            assertEquals(component, Prefs(app).vendorSetupRollback?.component)
            commands.add(it)
        }
        val restarted = LidlSync(app, Prefs(app), app.recipes, app.log)
        assertFalse(restarted.restoreAfterSetup { false })
        assertNotNull(Prefs(app).vendorSetupRollback)
        assertTrue(restarted.restoreAfterSetup { commands.add(it) })
        assertNull(Prefs(app).vendorSetupRollback)
        val name = "'${component.flattenToString()}'"
        assertEquals(listOf("pm disable $name", "pm default-state $name"), commands)
        app.packageManager.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0)
        sync.disableForSetup { error("Already disabled") }
        assertNull(Prefs(app).vendorSetupRollback)
        app.packageManager.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, 0)
        sync.disableForSetup { commands.add(it) }
        assertTrue(restarted.restoreAfterSetup { commands.add(it) })
        assertEquals("pm enable $name", commands.last())
        sync.disableForSetup { commands.add(it) }
        assertTrue(app.prefs.saveMachineMode(Prefs.Mode.HARDWARE, "127.0.0.1", 8765, launch = true))
        assertTrue(restarted.restoreAfterSetup { error("Hardware was committed") })
    }

    @Test fun demoSetupCanBePausedResumedAndCompletedOffline() {
        val app = RuntimeEnvironment.getApplication() as ScreenshotApp
        app.getSharedPreferences("toque", Context.MODE_PRIVATE).edit().clear().commit()
        app.prefs.initializeSetup(updated = false)
        app.prefs.robotId = RobotProfiles.MC_CONNECT.id
        app.prefs.siteCommunity = false
        // Offline: finishing the setup must not start the automatic recipe sync (it would outlive the test).
        offline(app)
        val machine = Robolectric.buildService(MachineService::class.java).create()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java),
            machine.get().onBind(Intent(app, MachineService::class.java)))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        var a = controller.get()
        try {
            I18n.select("fr")
            var view = a.window.decorView
            assertTrue(a.current is OnboardingScreen)
            shot(a, "onboarding-welcome.png")
            click(view, "Continuer")
            assertEquals(SetupStep.ROBOT, app.prefs.setupStep)
            click(view, tr("Essayer Toque"))
            click(view, "Continuer")
            assertEquals(SetupStep.WIFI, app.prefs.setupStep)
            assertNotNull(findText(view, tr("Étape %d sur %d", 3, 6)))
            click(view, "Passer la configuration")
            assertTrue(a.current is HomeScreen)
            assertEquals(SetupState.PAUSED, app.prefs.setupState)
            click(view, "Reprendre la configuration")
            assertEquals(SetupStep.WIFI, app.prefs.setupStep)
            assertTrue(a.current is OnboardingScreen)
            // An older build may have saved the now-inapplicable knob step in demo mode.
            app.prefs.setupStep = SetupStep.KNOB
            app.prefs.language = "de"
            I18n.select("de")
            controller.recreate()
            a = controller.get()
            view = a.window.decorView
            assertEquals(SetupStep.WIFI, app.prefs.setupStep)
            assertTrue(a.current is OnboardingScreen)
            shot(a, "onboarding-resume-de.png")
            assertFalse(app.prefs.knobReady)
            click(view, tr("Continuer"))
            assertEquals(SetupStep.RECIPES, app.prefs.setupStep)
            assertNotNull(findText(view, "Deutsch · ${tr("Automatique")}"))
            assertNotNull(findText(view, tr("Vous pourrez télécharger les recettes plus tard dans Réglages › Recettes.")))
            assertNull(findText(view, tr("Synchroniser")))
            assertNull(findText(view, tr("Synchro automatique chaque nuit")))
            click(view, tr("Recettes de la communauté"))
            assertTrue(app.prefs.siteCommunity)
            assertFalse(app.prefs.setupSourcesReady)
            shot(a, "onboarding-recipes.png")
            click(view, "Deutsch · ${tr("Automatique")}")
            click(view, "Español")
            assertEquals("es-ES", app.prefs.recipeLanguage)
            assertTrue(app.prefs.siteCommunity)
            val shared = listOf("toqueapp-12", "toqueapp-13").map {
                Recipe(it, it, source = RecipeSource.COMMUNITY, steps = listOf(Step("Servir.")))
            }
            app.recipes.upsertAll(shared)
            app.recipes.setFavorites(mapOf("toqueapp-13" to true))
            click(view, tr("Recettes de la communauté"))
            assertFalse(app.prefs.siteCommunity)
            val deadline = System.currentTimeMillis() + 5_000
            while ("toqueapp-12" in app.recipes.communityIds() && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertEquals(setOf("toqueapp-13"), app.recipes.communityIds())
            assertNotNull(findText(a.current!!.view, "Español"))
            SyncProgress.start("Sync in progress")
            try {
                click(view, tr("Continuer"))
                assertEquals(SetupStep.CONNECTIONS, app.prefs.setupStep)
                assertNull(findText(view, tr("Recettes de la communauté")))
                click(view, tr("Retour"))
                assertEquals(SetupStep.RECIPES, app.prefs.setupStep)
                val change = findText(view, "Español") ?: error("Recipe language field missing")
                assertFalse((change.parent as View).isEnabled)
                assertNotNull(findText(view, "Sync in progress"))
            } finally {
                SyncProgress.finished()
                shadowOf(Looper.getMainLooper()).idle()
            }
            click(view, tr("Continuer"))
            assertEquals(SetupStep.CONNECTIONS, app.prefs.setupStep)
            click(view, tr("Continuer"))
            assertEquals(SetupStep.FINISH, app.prefs.setupStep)
            assertNull(findText(view, tr("Réglage du bouton")))
            assertNull(findText(view, tr("Passer la configuration")))
            assertNotNull(findText(view, "Toque ist bereit"))
            assertNotNull(findText(view, "WLAN"))
            assertNotNull(findText(view, tr("Wi-Fi déconnecté")))
            assertNull(findText(view, tr("Vous pourrez télécharger les recettes plus tard dans Réglages › Recettes.")))
            assertNotNull(findText(view, "Español"))
            shot(a, "onboarding-finish.png")
            click(view, tr("C'est parti !"))
            assertTrue(a.current is HomeScreen)
            assertEquals(SetupState.COMPLETE, app.prefs.setupState)
            assertFalse(findText(view, tr("Bouton rotatif à régler"))?.isShown == true)
        } finally {
            controller.pause().stop().destroy()
            machine.destroy()
            I18n.select("fr")
        }
    }
}
