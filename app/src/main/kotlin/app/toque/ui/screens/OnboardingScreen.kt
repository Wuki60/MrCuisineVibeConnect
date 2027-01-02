package app.toque.ui.screens

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.Prefs
import app.toque.R
import app.toque.SetupState
import app.toque.SetupStep
import app.toque.TimeSync
import app.toque.companion.LanAddress
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.look.ColourWheel
import app.toque.core.machine.Snapshot
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.McOnline
import app.toque.core.robot.RobotProfile
import app.toque.core.robot.RobotProfiles
import app.toque.core.time.ZoneLookup
import app.toque.recipes.OnlineSync
import app.toque.recipes.RecipeSyncJob
import app.toque.recipes.SyncProgress
import app.toque.ui.Icon
import app.toque.ui.MachineModeSetup
import app.toque.ui.MainActivity
import app.toque.ui.Screen
import app.toque.ui.Ui
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** The individual tools remain accessible in Settings. Only navigation belongs to this screen. */
class OnboardingScreen(a: MainActivity) : Screen(a) {
    override val title = tr("Assistant de configuration")
    override val keepAwake = true
    private val prefs = a.prefs
    private var step = prefs.setupStep
    private var working = false
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private lateinit var secondaryStatus: TextView
    private lateinit var next: View
    private var unsubscribe: (() -> Unit)? = null
    private val detect get() = a.detectedRobot
    private var selectedMode = initialMode()
    private var chosenRobot = initialRobot(selectedMode)
    private var modeHost = prefs.twinHost
    private var modePort = prefs.twinPort.toString()
    private var hostField: EditText? = null
    private var portField: EditText? = null
    private var manualRobotChoice = false
    private var relearnKnob = false
    private var knobCue: ImageView? = null
    private var knobDots: LinearLayout? = null
    private var knobAsk: TextView? = null
    private val knob = KnobLearner(a, { knobChanged() }) {
        relearnKnob = false
        if (a.current === this) render()
    }
    private var recipeLanguageButton: View? = null
    private lateinit var recipeNotice: LinearLayout
    private lateinit var recipeIcon: Icon
    private var finishReady = false
    private var finishOnline = false
    private val tick = object : Runnable {
        override fun run() {
            if (step == SetupStep.FINISH && (finishReady != readyToFinish() || finishOnline != TimeSync.online(a))) {
                render()
            } else refreshStatus()
            root.postDelayed(this, 1000)
        }
    }

    override fun build(): View {
        root = Ui.vertical(c)
        root.setPadding(Ui.u(32), Ui.u(if (prefs.reviewingSetup) 8 else 28), Ui.u(32), Ui.u(20))
        render()
        return root
    }

    private fun usableMode() = if (prefs.mode == Prefs.Mode.HARDWARE && !prefs.robotConfirmed) Prefs.Mode.DEMO else prefs.mode

    /** On a recognised robot a fresh setup proposes the real machine; a reviewed setup keeps its choice. */
    private fun initialMode() =
        if (prefs.mode == Prefs.Mode.DEMO && !prefs.reviewingSetup && !prefs.setupDemoSelected && detect.profile != null)
            Prefs.Mode.HARDWARE else usableMode()

    private fun hardwareCandidate(): RobotProfile? = prefs.confirmedRobot ?: detect.profile

    private fun initialRobot(mode: Prefs.Mode): RobotProfile? =
        if (mode == Prefs.Mode.HARDWARE) hardwareCandidate() else prefs.simulationRobot ?: hardwareCandidate()

    private fun steps() = when (step) {
        SetupStep.WELCOME -> SetupStep.sequence(initialMode(), hardwareCandidate() != null)
        SetupStep.ROBOT -> SetupStep.sequence(selectedMode, hardwareCandidate() != null ||
            (selectedMode == Prefs.Mode.HARDWARE && chosenRobot != null))
        else -> SetupStep.sequence(prefs.mode, prefs.robotConfirmed || detect.profile != null)
    }

    private fun render() {
        hostField?.let { modeHost = it.text.toString() }
        portField?.let { modePort = it.text.toString() }
        hostField = null
        portField = null
        root.removeAllViews()
        recipeLanguageButton = null
        val sequence = steps()
        if (step !in sequence) {
            step = sequence.firstOrNull { it.ordinal >= step.ordinal } ?: sequence.last()
            prefs.setupStep = step
        }
        if (step != SetupStep.KNOB) knob.stop()
        val count = sequence.indexOf(step) + 1
        val header = Ui.horizontal(c)
        header.addView(Ui.text(c, heading(step), 30f, Ui.TEXT, Ui.MEDIUM), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        header.addView(Ui.text(c, tr("Étape %d sur %d", count, sequence.size), 18f, Ui.TEXT2))
        root.addView(header, Ui.lp(b = 12))
        val progress = Ui.horizontal(c)
        for (i in sequence.indices) {
            val segment = View(c).apply { background = Ui.round(if (i < count) Ui.ACCENT else Ui.STROKE, 4f) }
            progress.addView(segment, LinearLayout.LayoutParams(0, Ui.u(5), 1f).apply { if (i > 0) leftMargin = Ui.u(5) })
        }
        root.addView(progress, Ui.lp(b = 14))
        val body = if (step == SetupStep.ROBOT) Ui.vertical(c) else Ui.card(c, 24f).apply { Ui.pad(this, 24, 10) }
        body.gravity = Gravity.CENTER_VERTICAL
        status = Ui.text(c, "", 18f, Ui.TEXT2).apply { setLineSpacing(0f, 1.15f) }
        secondaryStatus = Ui.text(c, "", 18f, Ui.TEXT2).apply { setLineSpacing(0f, 1.15f) }
        when (step) {
            SetupStep.WELCOME -> welcome(body)
            SetupStep.ROBOT -> robot(body)
            SetupStep.CHECK -> check(body)
            SetupStep.KNOB -> knob(body)
            SetupStep.WIFI -> wifi(body)
            SetupStep.RECIPES -> recipes(body)
            SetupStep.CONNECTIONS -> connections(body)
            SetupStep.FINISH -> finish(body)
        }
        root.addView(Ui.scroll(c, body), LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        // Leaving sits apart on the left so that it is never hit instead of Back or Next.
        val nav = Ui.horizontal(c)
        if (step != SetupStep.FINISH || prefs.reviewingSetup) {
            val leaveLabel = if (prefs.reviewingSetup) tr("Fermer") else tr("Passer la configuration")
            nav.addView(Ui.button(c, leaveLabel, Ui.Style.GHOST, height = 56) { a.back() }, Ui.lp(Ui.WRAP, Ui.WRAP))
        }
        nav.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f))
        if (count > 1) nav.addView(Ui.button(c, tr("Retour"), Ui.Style.SECONDARY, height = 56) { move(-1) }, Ui.lp(Ui.WRAP, Ui.WRAP, r = 12))
        val nextLabel = when (step) {
            SetupStep.FINISH -> if (prefs.reviewingSetup) tr("Terminer") else tr("C'est parti !")
            SetupStep.ROBOT -> when {
                selectedMode == Prefs.Mode.HARDWARE && (prefs.mode != Prefs.Mode.HARDWARE || robotChanges()) -> tr("Confirmer et connecter")
                selectedMode != prefs.mode || robotChanges() -> tr("Appliquer")
                else -> tr("Continuer")
            }
            SetupStep.KNOB -> if (prefs.knobReady) tr("Continuer") else tr("Passer")
            else -> tr("Continuer")
        }
        next = Ui.button(c, nextLabel, Ui.Style.PRIMARY, height = 56) { advance() }
        nav.addView(next, Ui.lp(Ui.WRAP, Ui.WRAP))
        root.addView(nav, Ui.lp(t = 12))
        Ui.setButtonEnabled(next, !working)
        refreshStatus()
    }

    private fun heading(s: SetupStep) = when (s) {
        SetupStep.WELCOME -> tr("Bienvenue dans Toque")
        SetupStep.ROBOT -> if (detect.profile != null) tr("Quel est votre robot ?") else tr("Comment souhaitez-vous utiliser Toque ?")
        SetupStep.CHECK -> tr("Vérification facultative de la machine")
        SetupStep.KNOB -> if (prefs.knobReady && !relearnKnob) tr("Bouton rotatif") else tr("Réglage du bouton")
        SetupStep.WIFI -> tr("Wi-Fi et heure")
        SetupStep.RECIPES -> tr("Vos recettes")
        SetupStep.CONNECTIONS -> tr("Téléphone et compte Toque")
        SetupStep.FINISH -> tr("Votre configuration")
    }

    private fun note(body: LinearLayout, text: String) {
        body.addView(Ui.text(c, text, 19f, Ui.TEXT2).apply { setLineSpacing(0f, 1.2f) }, Ui.lp(b = 12))
    }

    private fun action(body: LinearLayout, label: String, icon: Icon.Kind? = null, click: () -> Unit) {
        val button = Ui.button(c, label, Ui.Style.SECONDARY, icon, height = 52, textSize = 18f, padH = 14) {
            if (!working) click()
        }
        body.addView(button, Ui.lp(t = 8))
    }

    private fun columns(body: LinearLayout, leftWeight: Float = 0.5f, align: Int = Gravity.TOP,
                        divider: Boolean = true): Pair<LinearLayout, LinearLayout> {
        val row = Ui.horizontal(c, align)
        val left = Ui.vertical(c)
        val right = Ui.vertical(c)
        row.addView(left, Ui.lp(0, Ui.WRAP, leftWeight, r = 24))
        if (divider) row.addView(Ui.divider(c), Ui.lp(maxOf(1, Ui.u(1)), Ui.MATCH))
        row.addView(right, Ui.lp(0, Ui.WRAP, 1f - leftWeight, l = 24))
        body.addView(row)
        return left to right
    }

    private fun illustration(image: Int) = ImageView(c).apply {
        setImageResource(image)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun selectionButton(label: String, selected: Boolean, click: () -> Unit): View =
        Ui.button(c, label, if (selected) Ui.Style.PRIMARY else Ui.Style.SECONDARY,
            if (selected) Icon.Kind.CHECK else null, height = 50, textSize = 18f) {
            if (!working) click()
        }.apply { isSelected = selected }

    private fun choose(body: LinearLayout, label: String, options: List<Pair<String, String>>, selected: String,
                       current: String = options.firstOrNull { it.first == selected }?.second ?: selected,
                       pick: (String) -> Unit): View {
        body.addView(Ui.text(c, label, 18f, Ui.TEXT2), Ui.lp(b = 6))
        val field = Ui.horizontal(c)
        field.setPadding(Ui.u(18), 0, Ui.u(16), 0)
        field.minimumHeight = Ui.u(54)
        field.background = Ui.pressable(Ui.round(Ui.SURFACE2, 16f, Ui.STROKE, 1f), 16f)
        field.addView(Ui.text(c, current, 20f, Ui.TEXT, Ui.MEDIUM), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        field.addView(Icon(c, Icon.Kind.CHEVRON, Ui.TEXT2).apply { rotation = 90f }, Ui.lp(Ui.u(24), Ui.u(24)))
        field.isFocusable = true
        field.contentDescription = "$label : $current"
        field.setOnClickListener { if (!working) showChoices(label, options, selected, pick) }
        body.addView(field, Ui.lp(Ui.MATCH, Ui.WRAP, b = 12))
        return field
    }

    private fun showChoices(label: String, options: List<Pair<String, String>>, selected: String, pick: (String) -> Unit) {
        val card = Ui.card(c, 24f, Ui.SURFACE2)
        card.setPadding(Ui.u(20), Ui.u(16), Ui.u(20), Ui.u(16))
        card.addView(Ui.text(c, label, 24f, Ui.TEXT, Ui.MEDIUM), Ui.lp(b = 12))
        val list = Ui.vertical(c)
        for ((code, name) in options) list.addView(selectionButton(name, code == selected) {
            a.closeOverlay()
            pick(code)
        }, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))
        card.addView(Ui.scroll(c, list), Ui.lp(Ui.MATCH, Ui.u(minOf(320, options.size * 58))))
        action(card, tr("Annuler")) { a.closeOverlay() }
        a.showOverlay(card, 680)
    }

    private fun welcome(body: LinearLayout) {
        body.gravity = Gravity.TOP
        val intro = Ui.horizontal(c)
        intro.addView(illustration(R.drawable.ic_launcher), Ui.lp(Ui.u(64), Ui.u(64), r = 16))
        val words = Ui.vertical(c)
        words.addView(Ui.text(c, tr("Configurez votre robot en quelques étapes."), 22f, Ui.TEXT, Ui.MEDIUM))
        words.addView(Ui.text(c, tr("Vous pourrez reprendre la configuration plus tard dans les Réglages."), 18f, Ui.TEXT2), Ui.lp(t = 6))
        intro.addView(words, Ui.lp(0, Ui.WRAP, 1f))
        body.addView(intro, Ui.lp(t = 8, b = 16))
        val languageTitle = if (I18n.code == "en") "Language" else tr("Langue") + " · Language"
        body.addView(Ui.text(c, languageTitle, 21f, Ui.TEXT, Ui.MEDIUM), Ui.lp(b = 8))
        fun select(code: String) {
            if (prefs.language != code) {
                prefs.language = code
                a.applyLanguage(fromSetup = true)
            }
        }
        val systemLanguage = I18n.resolve(I18n.AUTO, Locale.getDefault().language).name
        body.addView(selectionButton(tr("Automatique (langue du système)") + " · " + systemLanguage,
            prefs.language == I18n.AUTO) { select(I18n.AUTO) }, Ui.lp(Ui.MATCH, Ui.WRAP, 1f))
        for (languages in I18n.languages.chunked(3)) {
            val row = Ui.horizontal(c)
            for ((index, language) in languages.withIndex()) {
                row.addView(selectionButton(language.name, prefs.language == language.code) { select(language.code) },
                    Ui.lp(0, Ui.MATCH, 1f, l = if (index > 0) 8 else 0))
            }
            repeat(3 - languages.size) { row.addView(View(c), LinearLayout.LayoutParams(0, Ui.u(48), 1f).apply { leftMargin = Ui.u(8) }) }
            body.addView(row, Ui.lp(Ui.MATCH, Ui.u(50), 1f, t = 8))
        }
    }

    /** The model is confirmed when the real machine is chosen, or when one was picked by hand. */
    private fun robotChanges(): Boolean {
        val robot = chosenRobot ?: return false
        return if (selectedMode == Prefs.Mode.HARDWARE) prefs.confirmedRobot != robot
        else manualRobotChoice && prefs.simulationRobot != robot
    }

    private fun modelNumbers(profile: RobotProfile) =
        profile.models.joinToString(", ") + if (profile.tested) "" else " · " + tr("en test")

    private fun chooseRobot(mode: Prefs.Mode) {
        val found = detect.profile
        val order = listOfNotNull(found) + RobotProfiles.ALL.filter { it !== found }
        val models = order.map { it.id to "${it.displayName} (${modelNumbers(it)})" }
        val title = if (mode == Prefs.Mode.HARDWARE) tr("Vérifiez le modèle sur l'étiquette sous le robot.")
            else tr("Choisissez le modèle indiqué sur l'étiquette de votre robot ou celui que vous souhaitez simuler.")
        showChoices(title, models, chosenRobot?.id.orEmpty()) { id ->
            chosenRobot = order.first { it.id == id }
            manualRobotChoice = true
            selectedMode = mode
            render()
        }
    }

    private fun deviceChoice(mode: Prefs.Mode, image: Int, title: String, detail: String): View {
        val selected = selectedMode == mode
        val choice = Ui.vertical(c, Gravity.CENTER)
        Ui.pad(choice, 16, 18)
        choice.background = Ui.pressable(if (selected) Ui.round(Ui.ACCENT_DIM, 16f, Ui.ACCENT_INK, 2f)
            else Ui.round(Ui.SURFACE, 16f, Ui.STROKE, 1f), 16f)
        val art = FrameLayout(c)
        art.addView(illustration(image))
        if (selected) art.addView(Icon(c, Icon.Kind.CHECK, Ui.ON_ACCENT).apply {
            background = Ui.round(Ui.ACCENT, 18f)
            Ui.pad(this, 6)
        }, Ui.flp(Ui.u(36), Ui.u(36), Gravity.TOP or Gravity.END))
        val artHeight = when {
            selectedMode == Prefs.Mode.TWIN -> 108
            prefs.reviewingSetup -> 146
            else -> 172
        }
        choice.addView(art, Ui.lp(Ui.MATCH, Ui.u(artHeight)))
        choice.addView(Ui.text(c, title, 22f, Ui.TEXT, Ui.MEDIUM).apply { gravity = Gravity.CENTER }, Ui.lp(t = 12))
        choice.addView(Ui.text(c, detail, 18f, Ui.TEXT2).apply { gravity = Gravity.CENTER }, Ui.lp(t = 6))
        choice.isSelected = selected
        choice.isFocusable = true
        choice.contentDescription = "$title. $detail"
        choice.setOnClickListener {
            if (working) return@setOnClickListener
            a.hideKeyboard()
            if (mode == Prefs.Mode.HARDWARE && selectedMode != mode && hardwareCandidate() == null) chooseRobot(mode)
            else {
                if (!prefs.reviewingSetup) prefs.setupDemoSelected = mode == Prefs.Mode.DEMO
                if (mode != selectedMode && (mode == Prefs.Mode.HARDWARE || !manualRobotChoice)) {
                    chosenRobot = initialRobot(mode)
                    manualRobotChoice = false
                }
                selectedMode = mode
                render()
            }
        }
        return choice
    }

    private fun advancedModes() {
        val card = Ui.card(c, 24f, Ui.SURFACE2)
        detect.profile?.let {
            note(card, tr("Toque a reconnu ce robot : %s (%s). Vérifiez le modèle sur l'étiquette sous le robot.", it.displayName, detect.reason))
        }
        if (selectedMode == Prefs.Mode.HARDWARE) {
            note(card, tr("Pilote le vrai moteur par le port série. Exige le root. L'appli d'origine est coupée du moteur (réversible)."))
        } else {
            note(card, tr("Robot : %s", (chosenRobot ?: prefs.robot).displayName))
            action(card, tr("Autre modèle")) { a.closeOverlay(); chooseRobot(selectedMode) }
        }
        note(card, tr("Jumeau numérique du SDK lancé sur un PC (tools/twin.py). Avec « adb reverse tcp:8765 tcp:8765 », gardez 127.0.0.1."))
        if (selectedMode != Prefs.Mode.TWIN) action(card, tr("Utiliser le jumeau numérique")) {
            a.closeOverlay()
            selectedMode = Prefs.Mode.TWIN
            render()
        }
        action(card, tr("Fermer")) { a.closeOverlay() }
        a.showOverlay(Ui.scroll(c, card), 720)
    }

    private fun robotArt(robot: RobotProfile?) = when (robot) {
        RobotProfiles.MC_SMART, RobotProfiles.MC_SMART_R818 -> R.drawable.setup_smart
        else -> R.drawable.setup_robot
    }

    private fun robot(body: LinearLayout) {
        val robot = if (selectedMode == Prefs.Mode.HARDWARE) chosenRobot else hardwareCandidate()
        val choices = Ui.horizontal(c)
        choices.addView(deviceChoice(Prefs.Mode.HARDWARE, robotArt(robot),
            if (robot != null) tr("Piloter mon %s", robot.displayName) else tr("Avec mon robot"),
            if (robot != null) modelNumbers(robot) else "Monsieur Cuisine Connect / Smart"), Ui.lp(0, Ui.MATCH, 1f, r = 8))
        choices.addView(deviceChoice(Prefs.Mode.DEMO, R.drawable.setup_demo, tr("Essayer Toque"),
            tr("Mode démo sans robot")), Ui.lp(0, Ui.MATCH, 1f, l = 8))
        body.addView(choices, Ui.lp(b = 12))
        val controls = Ui.horizontal(c)
        controls.addView(Ui.button(c, tr("Avancé"), Ui.Style.GHOST, Icon.Kind.SETTINGS, height = 50, textSize = 18f) {
            if (!working) advancedModes()
        }, Ui.lp(Ui.WRAP, Ui.WRAP))
        if (selectedMode == Prefs.Mode.HARDWARE) {
            controls.addView(Ui.text(c, tr("Vérifiez le modèle sur l'étiquette sous le robot."), 18f, Ui.TEXT), Ui.lp(0, Ui.WRAP, 1f, l = 18, r = 12))
            controls.addView(Ui.button(c, tr("Autre modèle"), height = 50, textSize = 18f) {
                if (!working) chooseRobot(selectedMode)
            }, Ui.lp(Ui.WRAP, Ui.WRAP))
        } else if (selectedMode == Prefs.Mode.TWIN) {
            controls.addView(Ui.text(c, Prefs.Mode.TWIN.label, 20f, Ui.ACCENT_INK, Ui.MEDIUM), Ui.lp(l = 18))
        }
        body.addView(controls)
        if (selectedMode == Prefs.Mode.TWIN) {
            val row = Ui.horizontal(c)
            hostField = EditText(c).apply { setSingleLine(); setText(modeHost); hint = "127.0.0.1"; setTextColor(Ui.TEXT) }
            portField = EditText(c).apply { setSingleLine(); inputType = InputType.TYPE_CLASS_NUMBER; setText(modePort); hint = "Port"; setTextColor(Ui.TEXT) }
            row.addView(hostField, LinearLayout.LayoutParams(0, Ui.u(54), 1f))
            row.addView(portField, LinearLayout.LayoutParams(Ui.u(120), Ui.u(54)))
            body.addView(row, Ui.lp(t = 8))
        }
        body.addView(status, Ui.lp(t = 10))
    }

    private fun check(body: LinearLayout) {
        note(body, tr("Vérifiez les indications en ouvrant et fermant le couvercle, en retirant et replaçant le bol vide. Posez le robot à plat sur ses pieds."))
        val (sensors, trial) = columns(body, align = Gravity.CENTER_VERTICAL)
        status.typeface = Ui.MEDIUM
        status.setTextColor(Ui.TEXT)
        sensors.addView(status, Ui.lp(b = 6))
        sensors.addView(secondaryStatus)
        sensors.addView(MachineModeSetup.bowlSwitch(a, invert = true, pending = ::machinePending), Ui.lp(t = 14))
        sensors.addView(MachineModeSetup.bowlSwitch(a, invert = false, pending = ::machinePending))
        trial.addView(illustration(robotArt(prefs.robot)), Ui.lp(Ui.MATCH, Ui.u(96), b = 8))
        trial.addView(Ui.text(c, tr("Premier essai : bol vide, couvercle fermé, interrupteur à portée. Lancez manuellement 10 s à vitesse 2, sans chauffe."),
            18f, Ui.TEXT).apply { setLineSpacing(0f, 1.1f) })
        val (diagnostics, manual) = columns(body, divider = false)
        action(diagnostics, tr("Diagnostic de la base moteur"), Icon.Kind.INFO) { a.push(DiagnosticsScreen(a)) }
        action(manual, tr("Cuisson manuelle"), Icon.Kind.KNOB) {
            if (realLinkReady(a.snapshot)) a.push(ManualScreen(a, preset = StepMachine(seconds = 10, speed = 2)))
            else a.toast(tr("Base non connectée"), Ui.WARN)
        }
    }

    private fun knobChanged() {
        knobCue?.apply {
            setImageResource(if (knob.step == 2) R.drawable.setup_press else R.drawable.setup_turn)
            scaleX = if (knob.step == 1) -1f else 1f
        }
        knobDots?.apply {
            contentDescription = knob.progress
            for (i in 0 until childCount) {
                getChildAt(i).background = Ui.round(if (i <= knob.step) Ui.ACCENT_INK else Ui.STROKE, 6f)
            }
        }
        knobAsk?.text = knob.prompt
    }

    private fun knob(body: LinearLayout) {
        body.gravity = Gravity.CENTER
        val learning = !prefs.knobReady || relearnKnob
        if (learning) {
            val hint = tr("Le bouton rotatif du robot règle les durées, les vitesses et les températures. Ce réglage ne se fait qu'une fois.")
            body.addView(Ui.text(c, hint, 18f, Ui.TEXT2).apply { gravity = Gravity.CENTER }, Ui.lp(Ui.u(700), Ui.WRAP, b = 10))
        }
        knobCue = null
        knobDots = null
        knobAsk = null
        val art = FrameLayout(c)
        art.addView(illustration(R.drawable.setup_knob))
        body.addView(art, Ui.lp(Ui.u(190), Ui.u(148)))
        if (!learning) {
            knob.stop()
            if (!prefs.knobAbsent) {
                art.addView(Icon(c, Icon.Kind.CHECK, ColourWheel.onAccent(Ui.OK)).apply {
                    background = Ui.round(Ui.OK, 23f, Ui.SURFACE, 3f)
                    Ui.pad(this, 9)
                }, Ui.flp(Ui.u(46), Ui.u(46), Gravity.BOTTOM or Gravity.END).apply { rightMargin = Ui.u(26) })
            }
            body.addView(Ui.text(c, knobStatus(), 26f, Ui.TEXT, Ui.MEDIUM).apply { gravity = Gravity.CENTER }, Ui.lp(t = 10))
            if (!prefs.knobAbsent) {
                body.addView(Ui.text(c, tr("Vous pouvez maintenant utiliser le bouton dans Toque."), 18f, Ui.TEXT2)
                    .apply { gravity = Gravity.CENTER }, Ui.lp(t = 6))
            }
            val label = if (prefs.knobAbsent) tr("Réglage du bouton") else tr("Régler à nouveau")
            body.addView(Ui.button(c, label, Ui.Style.GHOST, height = 48, textSize = 17f) {
                relearnKnob = true
                knob.restart()
                render()
            }, Ui.lp(Ui.WRAP, Ui.WRAP, t = 18))
        } else {
            knobCue = illustration(R.drawable.setup_turn)
            art.addView(knobCue)
            knobAsk = Ui.text(c, "", 32f, Ui.TEXT, Ui.MEDIUM).apply { gravity = Gravity.CENTER }
            body.addView(knobAsk, Ui.lp(t = 4))
            knobDots = Ui.horizontal(c, Gravity.CENTER).apply {
                repeat(3) { addView(View(c), Ui.lp(Ui.u(11), Ui.u(11), l = 5, r = 5)) }
            }
            body.addView(knobDots, Ui.lp(t = 12, b = 16))
            body.addView(Ui.button(c, tr("Pas de bouton sur cet appareil"), Ui.Style.GHOST, height = 48, textSize = 17f) {
                knob.finish(-1)
            }, Ui.lp(Ui.WRAP, Ui.WRAP))
            knobChanged()
            knob.start()
        }
    }

    private fun wifi(body: LinearLayout) {
        val (network, clock) = columns(body)
        fun header(column: LinearLayout, icon: Icon.Kind, title: String) {
            val line = Ui.horizontal(c)
            line.addView(Icon(c, icon, Ui.ACCENT_INK), Ui.lp(Ui.u(32), Ui.u(32), r = 12))
            line.addView(Ui.text(c, title, 24f, Ui.TEXT, Ui.MEDIUM))
            column.addView(line, Ui.lp(b = 14))
        }
        header(network, Icon.Kind.GLOBE, tr("Wi-Fi"))
        status.typeface = Ui.MEDIUM
        network.addView(status, Ui.lp(b = 16))
        note(network, tr("Connectez le robot au Wi-Fi pour recevoir les recettes et utiliser votre téléphone. Toque fonctionne aussi hors ligne."))
        header(clock, Icon.Kind.CLOCK, tr("Date et heure"))
        secondaryStatus.setTextColor(Ui.TEXT)
        clock.addView(secondaryStatus, Ui.lp(b = 16))
        val zones = listOf(ZoneLookup.AUTO to tr("Automatique (d'après la connexion Internet)")) +
            (ZoneLookup.COMMON + listOf(TimeSync.current(), prefs.timeZone)).distinct().filter { it != ZoneLookup.AUTO }.map { it to it.replace('_', ' ') }
        val zone = if (prefs.timeZone == ZoneLookup.AUTO) tr("Automatique") else prefs.timeZone.replace('_', ' ')
        choose(clock, tr("Fuseau horaire"), zones, prefs.timeZone, zone) {
            prefs.timeZone = it
            if (it != ZoneLookup.AUTO || TimeSync.online(a)) setClock() else render()
        }
        val (wifiAction, clockAction) = columns(body, divider = false)
        action(wifiAction, tr("Configurer le Wi-Fi"), Icon.Kind.SETTINGS) { a.push(WifiScreen(a)) }
        action(clockAction, tr("Mettre à l'heure"), Icon.Kind.SYNC) { setClock() }
    }

    private fun setClock() {
        working = true
        render()
        Thread {
            val result = try { TimeSync(a, prefs, a.app.log).run() } catch (e: Exception) {
                TimeSync.Result(false, TimeSync.current(), e.message.orEmpty())
            }
            a.runOnUiThread {
                working = false
                if (a.current === this) {
                    render()
                    a.toast(result.message, if (result.ok) Ui.OK else Ui.WARN)
                }
            }
        }.start()
    }

    private fun recipes(body: LinearLayout) {
        val row = Ui.horizontal(c)
        row.addView(illustration(R.drawable.setup_recipes), Ui.lp(0, Ui.u(304), 0.37f, r = 32))
        val sources = Ui.vertical(c)
        row.addView(sources, Ui.lp(0, Ui.WRAP, 0.63f))
        sources.addView(Ui.text(c, tr("Recettes Lidl officielles"), 26f, Ui.TEXT, Ui.MEDIUM), Ui.lp(b = 6))
        sources.addView(Ui.text(c, tr("Pour %s, sans compte sur monsieur-cuisine.com.", prefs.robot.displayName),
            18f, Ui.TEXT2).apply { setLineSpacing(0f, 1.1f) }, Ui.lp(b = 10))
        val languages = recipeLanguages()
        val selected = prefs.recipeLanguage.takeIf { it in McOnline.RECIPE_LANGUAGES } ?: "auto"
        val code = McOnline.recipeLanguage(I18n.code, selected)
        val effective = recipeLanguageName(code)
        val current = if (selected == "auto") "$effective · ${tr("Automatique")}" else effective
        recipeLanguageButton = choose(sources, tr("Langue des recettes"), languages, selected, current) {
            if (recipeSyncRunning()) a.toast(tr("Synchronisation déjà en cours"), Ui.WARN)
            else { prefs.recipeLanguage = it; render() }
        }
        recipeNotice = Ui.horizontal(c, Gravity.TOP)
        recipeIcon = Icon(c, Icon.Kind.DOWNLOAD, Ui.ACCENT_INK)
        recipeNotice.addView(recipeIcon, Ui.lp(Ui.u(22), Ui.u(22), r = 10))
        recipeNotice.addView(status, Ui.lp(0, Ui.WRAP, 1f))
        sources.addView(recipeNotice, Ui.lp(b = 14))
        sources.addView(Ui.divider(c))
        sources.addView(Ui.switchRow(c, tr("Recettes de la communauté"), prefs.siteCommunity) {
            a.app.site.setCommunity(it, syncOnEnable = prefs.setupSourcesReady)
        }, Ui.lp(t = 6, b = 4))
        sources.addView(Ui.text(c, tr("Les recettes partagées sur toqueapp.org, reçues sans compte."), 18f, Ui.TEXT2))
        body.addView(row)
    }

    private fun connections(body: LinearLayout) {
        val (phone, account) = columns(body)
        fun intro(column: LinearLayout, image: Int, text: TextView) {
            column.addView(illustration(image), Ui.lp(Ui.MATCH, Ui.u(104), b = 8))
            text.gravity = Gravity.CENTER
            text.setTextColor(Ui.TEXT)
            text.typeface = Ui.MEDIUM
            column.addView(text, Ui.lp(b = 4))
        }
        intro(phone, R.drawable.setup_phone, status)
        action(phone, tr("Appairer un téléphone")) {
            if (a.app.companion != null) a.push(PairingScreen(a, returnToCaller = true))
            else a.toast(tr("Compagnon indisponible : voyez le journal"), Ui.WARN)
        }
        phone.addView(Ui.switchRow(c, tr("Lancement depuis le téléphone"), prefs.remoteStart) { on ->
            a.app.companion?.setRemoteStart(on) ?: run { prefs.remoteStart = on }
        }, Ui.lp(t = 12, b = 6))
        phone.addView(Ui.text(c, tr("Un téléphone appairé peut lancer une cuisson manuelle, couvercle fermé et bol en place."), 17f, Ui.TEXT2))
        intro(account, R.drawable.setup_account, secondaryStatus)
        if (!prefs.siteLinked) action(account, tr("Relier un compte toqueapp.org")) { a.push(SiteLinkScreen(a)) }
        account.addView(Ui.text(c, tr("Ces options sont facultatives. Les recettes officielles et celles de la communauté sont disponibles sans compte."),
            17f, Ui.TEXT2).apply { setLineSpacing(0f, 1.15f) }, Ui.lp(t = 20))
    }

    private fun readyToFinish() = prefs.mode != Prefs.Mode.HARDWARE || realLinkReady(a.snapshot)

    private fun finish(body: LinearLayout) {
        val (summary, details) = columns(body, 0.34f, Gravity.CENTER_VERTICAL)
        summary.gravity = Gravity.CENTER
        finishReady = readyToFinish()
        finishOnline = TimeSync.online(a)
        val symbol = if (finishReady) Icon.Kind.CHECK else Icon.Kind.WARNING
        summary.addView(Icon(c, symbol, Ui.ACCENT_INK).apply {
            background = Ui.round(Ui.ACCENT_DIM, 42f)
            Ui.pad(this, 16)
        }, Ui.lp(Ui.u(84), Ui.u(84)))
        val title = if (finishReady) tr("Toque est prêt") else tr("Base non connectée")
        summary.addView(Ui.text(c, title, 26f, Ui.TEXT, Ui.MEDIUM).apply { gravity = Gravity.CENTER }, Ui.lp(t = 14, b = 8))
        summary.addView(Ui.text(c, tr("Vous pourrez modifier ces réglages à tout moment."), 18f, Ui.TEXT2).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.1f)
        })
        val entries = listOfNotNull(
            tr("Robot") to if (prefs.robotConfirmed || prefs.simulationRobot != null || prefs.mode == Prefs.Mode.DEMO)
                prefs.robot.displayName else tr("Pas encore choisi"),
            tr("Machine") to if (prefs.mode == Prefs.Mode.HARDWARE) prefs.mode.label + " · " +
                if (finishReady) tr("Base prête") else tr("Base non connectée") else prefs.mode.label,
            if (SetupStep.KNOB in steps()) tr("Bouton rotatif") to knobStatus().ifEmpty { tr("Plus tard") } else null,
            tr("Wi-Fi") to if (finishOnline) tr("Connecté") else tr("Wi-Fi déconnecté"),
            tr("Langue des recettes") to recipeLanguageName(McOnline.recipeLanguage(I18n.code, prefs.recipeLanguage)),
            tr("Téléphones appairés") to (a.app.companion?.hub?.pairing?.list?.size ?: 0).toString(),
            tr("Compte Toque") to if (prefs.siteLinked) prefs.siteUser else tr("Plus tard")
        )
        for ((index, entry) in entries.withIndex()) {
            val (key, value) = entry
            if (index > 0) details.addView(Ui.divider(c))
            val row = Ui.horizontal(c)
            row.addView(Ui.text(c, key, 18f, Ui.TEXT2), Ui.lp(0, Ui.WRAP, 0.4f, r = 8))
            row.addView(Ui.text(c, value, 18f, Ui.TEXT, Ui.MEDIUM).apply { gravity = Gravity.END }, Ui.lp(0, Ui.WRAP, 0.6f))
            details.addView(row, Ui.lp(t = 7, b = 7))
        }
    }

    private fun realLinkReady(s: Snapshot) = prefs.mode == Prefs.Mode.HARDWARE && s.ready && s.hasSample &&
        s.transportUp && s.rxFrames > 0 && s.sampleAgeMs in 0..prefs.robot.staleIdleMs &&
        s.transportName.contains(prefs.serialDevice) && !s.standby

    private fun recipeSyncRunning() = SyncProgress.running || OnlineSync.isRunning

    private fun knobStatus() = when {
        !prefs.knobReady -> ""
        prefs.knobAbsent -> tr("Pas de bouton sur cet appareil")
        else -> tr("Bouton rotatif réglé")
    }

    private fun refreshStatus() {
        if (!::status.isInitialized) return
        val message = when (step) {
            SetupStep.ROBOT -> when {
                working -> tr("Vérifications…")
                selectedMode == Prefs.Mode.HARDWARE && robotChanges() -> tr("Toque ne parle à la base qu'une fois le robot confirmé.")
                else -> ""
            }
            SetupStep.CHECK -> {
                val s = a.snapshot
                if (!realLinkReady(s)) {
                    Ui.setText(secondaryStatus, s.faultMessage)
                    tr("Base non connectée")
                } else {
                    val lid = if (s.lidOpen) tr("Couvercle ouvert") else tr("Couvercle fermé")
                    val bowl = if (s.bowlDetected) tr("Bol détecté") else tr("Bol non détecté")
                    val weight = if (s.weightValid) "${s.weightG} g" else "—"
                    Ui.setText(secondaryStatus, "$lid · $bowl\n${tr("Poids")} : $weight")
                    "${s.link.label} · ${s.transportName}"
                }
            }
            SetupStep.WIFI -> {
                val online = TimeSync.online(a)
                val ip = if (online) LanAddress.ipv4() else null
                status.setTextColor(if (online) Ui.inkOf(Ui.OK) else Ui.TEXT)
                val time = when {
                    working -> tr("Réglage de l'heure…")
                    !TimeSync.plausible() -> tr("Heure pas encore réglée : en attente du réseau.")
                    else -> DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, I18n.locale).format(Date()) + " · " + TimeSync.current()
                }
                Ui.setText(secondaryStatus, time)
                when {
                    !online -> tr("Wi-Fi déconnecté")
                    ip != null -> tr("Connecté") + " · $ip"
                    else -> tr("Connecté")
                }
            }
            SetupStep.CONNECTIONS -> {
                Ui.setText(secondaryStatus, if (prefs.siteLinked) prefs.siteUser else tr("Aucun compte relié"))
                tr("%d téléphone(s) appairé(s)", a.app.companion?.hub?.pairing?.list?.size ?: 0)
            }
            SetupStep.RECIPES -> {
                val syncing = recipeSyncRunning()
                recipeLanguageButton?.let { Ui.setButtonEnabled(it, !syncing) }
                val firstDownload = !prefs.setupSourcesReady && prefs.lastSyncMs == 0L
                recipeNotice.visibility = if (syncing || firstDownload) View.VISIBLE else View.GONE
                val offline = !syncing && firstDownload && !TimeSync.online(a)
                val icon = if (offline) Icon.Kind.INFO else Icon.Kind.DOWNLOAD
                if (recipeIcon.kind != icon) {
                    recipeIcon.kind = icon
                    recipeIcon.color = if (offline) Ui.TEXT2 else Ui.ACCENT_INK
                    recipeIcon.invalidate()
                }
                when {
                    syncing -> SyncProgress.message ?: tr("Synchronisation en cours…")
                    offline -> tr("Vous pourrez télécharger les recettes plus tard dans Réglages › Recettes.")
                    firstDownload -> tr("Les recettes seront téléchargées automatiquement après la configuration.")
                    else -> ""
                }
            }
            else -> ""
        }
        if (step == SetupStep.ROBOT)
            status.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
        if (status.text.toString() != message) status.text = message
    }

    private fun applyModel(robot: RobotProfile, then: () -> Unit) {
        if (a.snapshot.busy || recipeSyncRunning()) {
            a.toast(if (a.snapshot.busy) tr("Arrêtez d'abord le programme en cours") else tr("Synchronisation déjà en cours"), Ui.WARN)
            return
        }
        machinePending(true)
        a.setRobot(robot, simulation = selectedMode != Prefs.Mode.HARDWARE) { ok ->
            machinePending(false)
            if (ok) manualRobotChoice = false
            if (a.current === this) {
                if (ok) then() else render()
            }
        }
    }

    private fun machinePending(busy: Boolean) {
        working = busy
        Ui.setButtonEnabled(next, !busy)
        refreshStatus()
    }

    private fun advance() {
        if (working) return
        if (step == SetupStep.FINISH) {
            val first = !prefs.setupSourcesReady
            prefs.finishSetup()
            // Fetch the Lidl catalogue in the background once after setup if none was synced before.
            if (first && prefs.lastSyncMs == 0L && TimeSync.online(a)) RecipeSyncJob.start(a.app)
            if (first && (prefs.siteCommunity || prefs.siteLinked) && TimeSync.online(a)) a.app.site.sync()
            a.home()
            return
        }
        if (step == SetupStep.ROBOT) {
            advanceRobot()
            return
        }
        move(1)
    }

    private fun advanceRobot() {
        val twin = selectedMode == Prefs.Mode.TWIN
        val host = hostField?.text?.toString() ?: modeHost
        val port = if (twin) portField?.text?.toString()?.toIntOrNull() ?: 0 else prefs.twinPort
        if (twin && port !in 1..65535) { a.toast(tr("Port invalide"), Ui.WARN); return }
        val robot = chosenRobot?.takeIf { robotChanges() }
        val leavingHardware = prefs.mode == Prefs.Mode.HARDWARE && selectedMode != Prefs.Mode.HARDWARE
        fun applyMode() {
            if (selectedMode == prefs.mode && (!twin || (host == prefs.twinHost && port == prefs.twinPort))) {
                move(1)
                return
            }
            MachineModeSetup.apply(a, selectedMode, host, port, pending = ::machinePending) { ok ->
                if (a.current !== this) return@apply
                if (!ok) render()
                else if (leavingHardware && robot != null) applyModel(robot) { move(1) }
                else move(1)
            }
        }
        // Confirm a model before connecting, but disconnect hardware before changing its protocol.
        if (robot != null && !leavingHardware) applyModel(robot, ::applyMode) else applyMode()
    }

    private fun move(delta: Int) {
        if (working) return
        a.hideKeyboard()
        val sequence = steps()
        val target = sequence[(sequence.indexOf(step) + delta).coerceIn(0, sequence.lastIndex)]
        step = target
        prefs.setupStep = step
        if (step == SetupStep.ROBOT) {
            selectedMode = if (delta > 0) initialMode() else usableMode()
            chosenRobot = initialRobot(selectedMode)
            manualRobotChoice = false
        }
        relearnKnob = false
        render()
    }

    override fun onShow() {
        if (::root.isInitialized) render()
        unsubscribe = SyncProgress.onChange { refreshStatus() }
        root.removeCallbacks(tick)
        root.postDelayed(tick, 1000)
    }
    override fun onHide() {
        knob.stop()
        root.removeCallbacks(tick)
        unsubscribe?.invoke()
        unsubscribe = null
    }
    override fun onKnob(delta: Int): Boolean = if (step == SetupStep.KNOB && knobAsk != null) knob.onKnob() else super.onKnob(delta)
    override fun onSnapshot(s: Snapshot) { if (step == SetupStep.CHECK) refreshStatus() }
    override fun canLeave(proceed: () -> Unit): Boolean {
        if (working) return false
        if (prefs.setupState == SetupState.ACTIVE) prefs.pauseSetup()
        return true
    }
}
