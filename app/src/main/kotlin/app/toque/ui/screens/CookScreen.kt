package app.toque.ui.screens

import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.core.companion.WaitingFor
import app.toque.core.i18n.tr
import app.toque.core.machine.Accessory
import app.toque.core.machine.JobKind
import app.toque.core.machine.JobState
import app.toque.core.machine.MachineEvent
import app.toque.core.machine.Snapshot
import app.toque.core.protocol.Mcc
import app.toque.core.recipes.PermittedSetting
import app.toque.core.recipes.Portions
import app.toque.core.time.KitchenTimerList
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepDurations
import app.toque.core.recipes.StepIngredients
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.StepProgram
import app.toque.ui.HoldButton
import app.toque.ui.Icon
import app.toque.ui.IngredientsCard
import app.toque.ui.MainActivity
import app.toque.ui.ProgressLine
import app.toque.ui.Screen
import app.toque.ui.TimerPanel
import app.toque.ui.Timers
import app.toque.ui.Ui

/**
 * Cuisine pas à pas. Chaque étape « machine » se lance d'un appui ; à la fin du programme,
 * l'étape suivante s'affiche toute seule. Les réglages qui se suivent sans geste à faire entre
 * eux partent ensemble, en un seul programme : la machine passe de l'un à l'autre sans arrêter
 * la lame (sauf changement de sens). La progression est mémorisée (reprise après coupure).
 */
class CookScreen(a: MainActivity, private val recipe: Recipe, startStep: Int) : Screen(a) {
    companion object {
        /** Début des clés gardées pour l'étape [i] de la recette [id] (« J'ai vérifié ce réglage », « Utiliser … »). */
        fun stepKey(id: String, i: Int): String = CookSessionHelper.stepKey(id, i)

        /** Oublie les vérifications et adaptations gardées aux rangs [steps] de la recette [id]. */
        fun forgetConfirmations(prefs: app.toque.Prefs, id: String, steps: Collection<Int>) =
            CookSessionHelper.forgetConfirmations(prefs, id, steps)
    }

    override val title = recipe.title
    private var index = startStep.coerceIn(0, maxOf(0, recipe.steps.size - 1))
    /** Ouverture de l'écran, pour la durée affichée à la fin (seulement si la recette a été suivie depuis le début). */
    private val openedAt = SystemClock.elapsedRealtime()
    private val fromStart = index == 0
    private val helper = CookSessionHelper(recipe, a.prefs.reviewedSteps, a.prefs.adaptedSteps)

    private fun countCooked() {
        if (helper.counted) return
        helper.counted = true
        a.app.recipes.markCooked(recipe.id)
    }

    /** Message fixe de l'étape (vérification, refus), réaffiché hors cuisson. */
    private var panelInfo = ""

    private lateinit var segments: LinearLayout
    private lateinit var counter: TextView
    private lateinit var text: TextView
    private lateinit var weighBox: LinearLayout
    private lateinit var weighLabel: TextView
    private lateinit var weighValue: TextView
    private lateinit var weighBar: ProgressLine
    private lateinit var panel: LinearLayout
    private lateinit var prevBtn: LinearLayout
    private lateinit var nextBtn: LinearLayout
    private lateinit var nextLabel: TextView
    private lateinit var ingredientsBtn: View

    override fun build(): View {
        val root = Ui.vertical(c)
        root.setPadding(Ui.u(24), Ui.u(4), Ui.u(24), Ui.u(18))
        segments = Ui.horizontal(c)
        root.addView(segments, Ui.lp(Ui.MATCH, Ui.u(6), b = 14))

        val body = Ui.horizontal(c, Gravity.TOP)
        val left = Ui.vertical(c)
        counter = Ui.text(c, "", 17f, Ui.TEXT2, Ui.MEDIUM).apply { letterSpacing = 0.06f }
        // « Ingrédients » à côté du numéro d'étape, sur les étapes machine (le panneau d'une étape à la main a le sien).
        val counterRow = Ui.horizontal(c)
        counterRow.addView(counter, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        ingredientsBtn = Ui.button(c, tr("Ingrédients"), Ui.Style.GHOST, Icon.Kind.BOOK, height = 56, textSize = 17f) {
            IngredientsCard.show(a, recipe)
        }
        counterRow.addView(ingredientsBtn, Ui.lp(Ui.WRAP, Ui.WRAP, l = 12))
        counterRow.minimumHeight = Ui.u(56)
        left.addView(counterRow)
        text = Ui.text(c, "", 31f, Ui.TEXT, Ui.LIGHT).apply { setLineSpacing(0f, 1.18f) }
        left.addView(Ui.scroll(c, text), LinearLayout.LayoutParams(Ui.MATCH, 0, 1f).apply { topMargin = Ui.u(4) })

        weighBox = Ui.vertical(c)
        weighBox.background = Ui.cardSurface(22f)
        weighBox.setPadding(Ui.u(20), Ui.u(14), Ui.u(16), Ui.u(14))
        weighBox.isClickable = true
        weighBox.setOnClickListener {
            val ing = recipe.steps.getOrNull(index)?.weigh?.label ?: recipe.steps.getOrNull(index)?.text?.take(30)
            a.push(ScaleScreen(a, forcedIngredient = ing))
        }
        val wRow = Ui.horizontal(c)
        wRow.addView(Icon(c, Icon.Kind.SCALE, Ui.COOL), LinearLayout.LayoutParams(Ui.u(28), Ui.u(28)).apply { rightMargin = Ui.u(12) })
        weighLabel = Ui.ellipsize(Ui.text(c, "", 18f, Ui.TEXT, Ui.MEDIUM).apply { setLineSpacing(0f, 1.15f) }, lines = 3)
        wRow.addView(weighLabel, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(14) })
        weighValue = Ui.text(c, "", 30f, Ui.TEXT, Ui.LIGHT)
        wRow.addView(weighValue, Ui.lp(Ui.WRAP, Ui.WRAP, r = 14))
        wRow.addView(Ui.button(c, tr("Tare"), Ui.Style.SECONDARY, height = 52) {
            val curW = a.snapshot.weightG
            if (curW > 5) {
                val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
                val ing = recipe.steps.getOrNull(index)?.weigh?.label ?: recipe.steps.getOrNull(index)?.text?.take(30)
                ScaleScreen.recordHistory(ScaleScreen.WeightEntry(time, curW, ing))
            }
            a.machine.tare()
        })
        weighBox.addView(wRow)
        weighBar = ProgressLine(c).apply { color = Ui.COOL }
        weighBox.addView(weighBar, Ui.lp(Ui.MATCH, Ui.u(8), t = 10))
        left.addView(weighBox, Ui.lp(t = 12))

        val nav = Ui.horizontal(c)
        prevBtn = Ui.button(c, tr("Précédent"), Ui.Style.GHOST, Icon.Kind.BACK, height = 64, textSize = 20f, padH = 16) { go(index - 1) }
        nav.addView(prevBtn)
        // Au milieu, loin de « Suivant » et du Stop de la barre machine (à droite) ; demande confirmation.
        nav.addView(Ui.spacer(c, weight = 1f), LinearLayout.LayoutParams(0, 1, 1f))
        nav.addView(Ui.button(c, tr("Arrêter la recette"), Ui.Style.GHOST, Icon.Kind.STOP, height = 64, textSize = 20f, padH = 16) { askStop() })
        nav.addView(Ui.spacer(c, weight = 1f), LinearLayout.LayoutParams(0, 1, 1f))
        nextBtn = Ui.button(c, tr("Suivant"), Ui.Style.SECONDARY, Icon.Kind.CHEVRON, height = 64, textSize = 20f, padH = 16) { next() }
        nextLabel = Ui.buttonLabel(nextBtn)!!
        nav.addView(nextBtn)
        left.addView(nav, Ui.lp(t = 14))

        body.addView(left, LinearLayout.LayoutParams(0, Ui.MATCH, 1f).apply { rightMargin = Ui.u(22) })

        panel = Ui.vertical(c)
        panel.background = Ui.cardSurface(26f)
        panel.setPadding(Ui.u(22), Ui.u(18), Ui.u(22), Ui.u(16))
        body.addView(panel, LinearLayout.LayoutParams(Ui.u(340), Ui.MATCH))
        root.addView(body, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        render()
        return root
    }

    private fun next() {
        if (index >= recipe.steps.size - 1) {
            countCooked()
            noteWeighed(index)
            endSession(completed = true)
            a.prefs.guidedRecipe = ""
            a.chime(1)
            // « Bon appétit ! » et la suite : nettoyage, note, Terminer.
            val seconds = if (fromStart) ((SystemClock.elapsedRealtime() - openedAt) / 1000).toInt() else 0
            a.replace(RecipeDoneScreen(a, recipe.id, recipe.title, seconds))
        } else go(index + 1)
    }

    /** « Arrêter la recette » : confirmation d'abord (rouge), « Continuer » ne change rien. */
    private fun askStop() {
        val running = helper.launchedActive(a.snapshot)
        a.confirm(tr("Arrêter la recette ?"),
            if (running) tr("Le programme en cours s'arrête, et la recette ne sera plus proposée sur l'accueil.")
            else tr("La recette ne sera plus proposée sur l'accueil."),
            tr("Arrêter la recette"), no = tr("Continuer"), danger = true, icon = Icon.Kind.STOP, spareMachineBar = true) { stopRecipe() }
    }

    /**
     * Arrête la recette, sans confirmation (celle de l'écran est dans [askStop] ; un téléphone pourra
     * l'appeler après la sienne) : le programme lancé par cette recette s'arrête, la session se clôt
     * comme non terminée pour les téléphones, « Reprendre » disparaît de l'accueil et l'écran se ferme.
     * La recette n'est pas comptée comme cuisinée (sauf si un de ses programmes l'avait déjà été en démarrant).
     */
    fun stopRecipe() {
        if (helper.stopped) return
        helper.stopped = true
        if (helper.launchedActive(a.snapshot)) a.machine.stop()
        helper.clearLaunched()
        endSession(completed = false)
        a.prefs.guidedRecipe = ""
        a.toast(tr("Recette arrêtée"), Ui.TEXT2)
        if (a.current === this) a.back() else if (a.isOnStack(this)) a.home()
    }

    private fun go(i: Int) {
        if (i < 0 || i >= recipe.steps.size) return
        if (i > index) noteWeighed(index)
        helper.hotAsked.clear()
        index = i
        helper.resetWeighArmed()
        a.prefs.guidedRecipe = recipe.id
        a.prefs.guidedStep = index
        autoTare()
        render()
    }

    /** En arrivant sur une étape de pesée, remet la balance à zéro si les conditions de sécurité sont réunies. */
    private fun autoTare() {
        if (helper.shouldAutoTare(index, a.snapshot, a.prefs.autoTareSteps, a.prefs.requireBowl)) {
            a.machine.tare(auto = true)
        }
    }

    private fun render() {
        val n = recipe.steps.size
        segments.removeAllViews()
        for (i in 0 until n) {
            val v = View(c)
            v.background = Ui.round(if (i < index) Ui.ACCENT else if (i == index) Ui.TEXT else Ui.SURFACE3, 4f)
            segments.addView(v, LinearLayout.LayoutParams(0, Ui.MATCH, 1f).apply { if (i < n - 1) rightMargin = Ui.u(6) })
        }
        if (n == 0) {
            counter.text = ""
            ingredientsBtn.visibility = View.INVISIBLE
            text.text = tr("Cette recette ne contient pas d'étapes.")
            weighBox.visibility = View.GONE
            panel.removeAllViews()
            return
        }
        val step = recipe.steps[index]
        counter.text = tr("ÉTAPE %d SUR %d", index + 1, n)
        text.text = step.text.ifBlank { step.machine?.summary ?: "" }
        val w = step.weigh
        weighBox.visibility = if (w != null) View.VISIBLE else View.GONE
        if (w != null) {
            weighLabel.text = (if (w.originalGrams > 0) tr("Pesez %d g (recette : %d g)", w.grams, w.originalGrams) else tr("Pesez %d g", w.grams)) +
                if (w.label.isNotBlank()) " · ${w.label}" else ""
        }
        ingredientsBtn.visibility = if (step.machine != null && IngredientsCard.has(recipe)) View.VISIBLE else View.INVISIBLE
        Ui.setButtonEnabled(prevBtn, index > 0)
        nextLabel.text = if (index == n - 1) tr("Terminer") else tr("Suivant")
        buildPanel()
        onSnapshot(a.snapshot)
        publish()
    }

    private lateinit var startBtn: View
    /** Valeurs du réglage affiché : celles de l'étape, ou celles de la cuisson lancée (réglable depuis un téléphone). */
    private var lineTime: TextView? = null
    private var lineTemp: TextView? = null
    private var lineSpeed: TextView? = null
    private var lineDir: View? = null
    private var turboBtn: HoldButton? = null
    private var reviewBtn: View? = null
    private var panelState: TextView? = null

    private fun buildPanel() {
        panel.removeAllViews()
        turboBtn = null
        reviewBtn = null
        offerBox = null
        val orig = recipe.steps[index].machine
        if (orig == null) {
            handPanel(recipe.steps[index])
            return
        }
        val m = helper.machine(index)!!
        // Réglage refusé pour lequel un réglage permis existe, pas encore adopté.
        val proposal = if (index in helper.adopted) null else PermittedSetting.of(orig)
        val violations = m.violations()
        val step = recipe.steps[index]
        // Réglage importé, permis, pas encore vérifié ici : « J'ai vérifié ce réglage » avant « Lancer ».
        val toReview = step.needsReview && index !in helper.reviewed && violations.isEmpty()
        // En réglage manuel, le titre le dit, à la place de la pastille et de la phrase sous les réglages :
        // durée, température, vitesse et sens tiennent ainsi tous au-dessus des boutons, sans rien de coupé.
        val reviewTitle = toReview && m.program == StepProgram.MANUAL
        // Haut du panneau (titre, réglages, enchaînement, avertissement) : défile s'il manque de la
        // place (barre de programme en cours affichée), les boutons restent toujours visibles en bas.
        val info = Ui.vertical(c)
        val head = Ui.horizontal(c)
        val badge = FrameLayout(c)
        badge.background = Ui.round(Ui.ACCENT_DIM, 24f)
        val kindIcon = when (m.program) {
            StepProgram.KNEAD -> Icon.Kind.KNEAD
            StepProgram.STEAM -> Icon.Kind.STEAM
            StepProgram.TOAST -> Icon.Kind.FLAME
            StepProgram.TURBO -> Icon.Kind.BOLT
            StepProgram.MANUAL, StepProgram.SLOW_COOK -> Icon.Kind.POT
            StepProgram.MIXER -> Icon.Kind.SPEED
            StepProgram.SMOOTHIE -> Icon.Kind.DROP
            StepProgram.SOUS_VIDE -> Icon.Kind.THERMO
            StepProgram.FERMENT -> Icon.Kind.TIMER
        }
        badge.addView(Icon(c, kindIcon, Ui.ACCENT_INK), Ui.flp(Ui.u(28), Ui.u(28), Gravity.CENTER))
        head.addView(badge, LinearLayout.LayoutParams(Ui.u(48), Ui.u(48)).apply { rightMargin = Ui.u(12) })
        head.addView(Ui.text(c, when (m.program) {
            StepProgram.MANUAL -> tr("Réglage machine")
            StepProgram.KNEAD -> JobKind.KNEAD.label
            StepProgram.STEAM -> JobKind.STEAM.label
            StepProgram.TOAST -> JobKind.TOAST.label
            StepProgram.TURBO -> JobKind.TURBO.label
            StepProgram.MIXER, StepProgram.SMOOTHIE, StepProgram.SOUS_VIDE, StepProgram.SLOW_COOK, StepProgram.FERMENT -> m.program.label
        }, 22f, Ui.TEXT, Ui.MEDIUM))
        // À vérifier : le titre le dit. Proposition : sans titre, la place va à ce que demande la
        // recette, au refus et au bouton.
        if (reviewTitle) info.addView(Ui.text(c, tr("Réglage à vérifier"), 20f, Ui.WARN, Ui.MEDIUM))
        else if (proposal == null) info.addView(head)
        if (index in helper.adopted) info.addView(adaptedRow(orig, m), Ui.lp(t = 12))

        val grid = Ui.vertical(c)
        fun line(icon: Icon.Kind, label: String, value: String, color: Int = Ui.TEXT): TextView {
            val r = Ui.horizontal(c)
            r.addView(Icon(c, icon, Ui.TEXT2), LinearLayout.LayoutParams(Ui.u(22), Ui.u(22)).apply { rightMargin = Ui.u(10) })
            r.addView(Ui.text(c, label, 17f, Ui.TEXT2), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            val v = Ui.text(c, value, 24f, color, Ui.LIGHT)
            r.addView(v)
            grid.addView(r, Ui.lp(t = 10))
            return v
        }
        lineTime = null
        lineTemp = null
        lineSpeed = null
        lineDir = null
        if (proposal != null) {
            // Ce que demande la recette, en une ligne : la place reste au motif du refus et à la proposition.
            grid.addView(Ui.text(c, tr("La recette demande :"), 16f, Ui.TEXT2))
            grid.addView(Ui.text(c, PermittedSetting.asked(orig), 22f, Ui.TEXT, Ui.LIGHT).apply { setLineSpacing(0f, 1.1f) }, Ui.lp(t = 2))
        } else if (m.program == StepProgram.TURBO) {
            line(Icon.Kind.BOLT, tr("Impulsions"), if (m.pulses > 0) "× ${m.pulses}" else tr("au besoin"))
        } else {
            lineTime = line(Icon.Kind.CLOCK, tr("Durée"), Ui.duration(m.seconds))
            if (m.program == StepProgram.MANUAL) {
                lineTemp = line(Icon.Kind.THERMO, tr("Température"), if (m.tempC > 0) "${Mcc.celsiusForLevel(m.temperatureLevel)} °C" else "—",
                    if (m.tempC > 0) Ui.tempColor(m.tempC) else Ui.TEXT2)
                lineSpeed = line(Icon.Kind.SPEED, tr("Vitesse"), "${m.speed}")
                // Toujours construite : un téléphone peut passer l'étape en cours en sens inverse.
                lineDir = (line(Icon.Kind.REVERSE, tr("Sens"), tr("Inverse"), Ui.COOL).parent as View).apply {
                    visibility = if (m.reverse) View.VISIBLE else View.GONE
                }
                if (m.accessory == Accessory.WHISK) line(Icon.Kind.WHISK, tr("Accessoire"), Accessory.WHISK.label, Ui.WARN)
            }
        }
        info.addView(grid, Ui.lp(t = 6))
        val chained = if (a.prefs.chainSteps) helper.chainLength(index) else 0
        if (chained > 0) {
            val next = (index + 1..index + chained).map { helper.machine(it)!!.summary + if (it in helper.adopted) " · " + tr("adapté") else "" }
            val list = next.take(4).joinToString("\n") { "• $it" } +
                if (next.size > 4) "\n" + tr("… et %d autres", next.size - 4) else ""
            info.addView(Ui.text(c, tr("Puis, enchaînés automatiquement :") + "\n" + list, 15f, Ui.TEXT2)
                .apply { setLineSpacing(0f, 1.1f) }, Ui.lp(t = 10))
        }
        panelState = Ui.text(c, "", 16f, Ui.WARN).apply { setLineSpacing(0f, 1.1f) }
        info.addView(panelState, Ui.lp(t = 12))
        panel.addView(Ui.scroll(c, info), LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))

        panelInfo = ""
        if (violations.isNotEmpty()) {
            panelInfo = if (proposal != null) tr("Refusé par la sécurité : %s.", violations.first().message)
            else tr("Réglage refusé par la sécurité : %s. Utilisez la cuisson manuelle.", violations.first().message)
        }
        if (toReview) {
            val rb = Ui.button(c, tr("J'ai vérifié ce réglage"), Ui.Style.GHOST, Icon.Kind.CHECK, height = 56, textSize = 17f) {
                a.prefs.reviewedSteps = a.prefs.reviewedSteps + helper.markReviewed(index)
                // Réglage du propriétaire venu d'un téléphone (recette Mealie) : vérifié ici, il devient le sien.
                if (step.reviewAlone) a.app.recipes.confirmStepSetting(recipe.id, index, step.machine)
                buildPanel()
                onSnapshot(a.snapshot)
            }
            reviewBtn = rb
            panel.addView(rb, Ui.lp(t = 8, b = 8))
            // Les programmes gardent leur nom en titre (c'est lui qu'on vérifie) et la phrase : leur seule ligne laisse la place.
            // Tapé sur un téléphone : il n'a pas été « importé », la carte dit d'où il vient.
            if (!reviewTitle) panelInfo = if (step.reviewAlone) tr("Réglage saisi sur le téléphone : vérifiez-le avant de lancer.")
                else tr("Réglage importé : vérifiez-le avant de lancer.")
        }
        panelState?.text = panelInfo
        if (proposal != null) {
            // Au-dessus de « Lancer », pas à sa place : un double appui n'adopte pas puis ne lance pas.
            val b = Ui.button(c, tr("Utiliser %s", proposal.summary), Ui.Style.COOL, Icon.Kind.CHECK, height = 64, textSize = 18f) {
                adopt(index, orig, proposal)
            }
            Ui.buttonLabel(b)!!.apply {
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.05f)
            }
            b.setPadding(Ui.u(16), Ui.u(8), Ui.u(16), Ui.u(8))
            panel.addView(b, Ui.lp(t = 8, b = 8))
        }
        if (m.program == StepProgram.TURBO) {
            val t = HoldButton(c, tr("Maintenir pour Turbo"), onDown = {
                a.turboDown(m.accessory)
            }, onUp = { a.machine.turboUp() })
            turboBtn = t
            startBtn = t
            panel.addView(t, Ui.lp(Ui.MATCH, Ui.u(70)))
        } else {
            startBtn = Ui.button(c, tr("Lancer"), Ui.Style.PRIMARY, Icon.Kind.PLAY, height = 66, textSize = 23f) { launch() }
            panel.addView(startBtn)
        }
        if (m.program == StepProgram.MANUAL) {
            panel.addView(Ui.button(c, tr("Ajuster à la main"), Ui.Style.GHOST, height = 46, textSize = 16f) {
                // Réglage adopté : la cuisson manuelle part de lui (sinon celui de la recette, comme avant).
                a.push(ManualScreen(a, m))
            }, Ui.lp(t = 6))
        } else {
            panel.addView(manualButton(46, 16f), Ui.lp(t = 6))
        }
        val blocked = violations.isNotEmpty() || (step.needsReview && index !in helper.reviewed)
        Ui.setButtonEnabled(startBtn, !blocked)
    }

    /**
     * « Utiliser … » : le réglage permis le plus proche remplace celui de la recette pour cette étape.
     * Le bouton nomme le réglage : l'appui vaut vérification (« J'ai vérifié ce réglage »). Rien ne part.
     */
    private fun adopt(i: Int, from: StepMachine, to: StepMachine) {
        if (i != index) return
        val key = helper.adopt(i, from, to) ?: return
        a.prefs.adaptedSteps = a.prefs.adaptedSteps + key
        buildPanel()
        onSnapshot(a.snapshot)
    }

    /** « Réglage adapté : vitesse 3 au lieu de 4 » ; un appui montre le réglage de la recette. */
    private fun adaptedRow(from: StepMachine, to: StepMachine): View {
        val row = Ui.horizontal(c)
        row.minimumHeight = Ui.u(56)
        row.setPadding(Ui.u(14), Ui.u(8), Ui.u(10), Ui.u(8))
        row.background = Ui.pressable(Ui.round(Ui.SURFACE2, 16f), 16f)
        row.addView(Icon(c, Icon.Kind.INFO, Ui.COOL), LinearLayout.LayoutParams(Ui.u(22), Ui.u(22)).apply { rightMargin = Ui.u(10) })
        row.addView(Ui.text(c, tr("Réglage adapté : %s", PermittedSetting.changes(from, to)), 16f, Ui.COOL).apply { setLineSpacing(0f, 1.1f) },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        row.addView(Icon(c, Icon.Kind.CHEVRON, Ui.TEXT2), LinearLayout.LayoutParams(Ui.u(18), Ui.u(18)).apply { leftMargin = Ui.u(6) })
        row.isClickable = true
        row.setOnClickListener { showRecipeSetting(from, to) }
        return row
    }

    /** Le réglage écrit dans la recette, pourquoi il est refusé et celui qui le remplace. */
    private fun showRecipeSetting(from: StepMachine, to: StepMachine) {
        val card = Ui.card(c, 28f, Ui.SURFACE2)
        card.setPadding(Ui.u(32), Ui.u(28), Ui.u(32), Ui.u(26))
        val head = Ui.horizontal(c)
        head.addView(Icon(c, Icon.Kind.INFO, Ui.COOL), LinearLayout.LayoutParams(Ui.u(34), Ui.u(34)).apply { rightMargin = Ui.u(14) })
        head.addView(Ui.text(c, tr("Réglage de la recette"), 26f, Ui.TEXT, Ui.MEDIUM))
        card.addView(head)
        card.addView(Ui.text(c, tr("La recette demande : %s", PermittedSetting.asked(from)), 20f, Ui.TEXT), Ui.lp(t = 18))
        from.violations().firstOrNull()?.let {
            card.addView(Ui.text(c, tr("Refusé par la sécurité : %s.", it.message), 18f, Ui.WARN), Ui.lp(t = 10))
        }
        card.addView(Ui.text(c, tr("Toque utilise : %s", to.summary), 20f, Ui.TEXT), Ui.lp(t = 10))
        if (from.program == StepProgram.MANUAL)
            card.addView(Ui.text(c, Ui.guillemets(tr("Pour un autre réglage : « Ajuster à la main ».")), 17f, Ui.TEXT2), Ui.lp(t = 14))
        val row = Ui.horizontal(c, Gravity.END or Gravity.CENTER_VERTICAL)
        row.addView(Ui.button(c, tr("Fermer"), Ui.Style.SECONDARY, height = 60) { a.closeOverlay() })
        card.addView(row, Ui.lp(t = 22))
        a.showOverlay(card, 680, spareMachineBar = true)
    }

    // ------------------------------------------------------------------ étape à la main

    /** Bouton du minuteur proposé, et l'état qu'il montre (« offer » ou l'identifiant du minuteur en cours). */
    private var offerBox: FrameLayout? = null
    private var offerState = ""
    private var offerTime: TextView? = null
    private var offerSeconds = 0
    private var unsubTimers: (() -> Unit)? = null

    /** Libellé du minuteur lancé depuis l'étape [i] (le nom de la recette et le numéro de l'étape). */
    private fun timerLabel(i: Int): String = tr("Étape %d · %s", i + 1, recipe.title)

    /**
     * Étape sans réglage machine : les ingrédients qu'elle nomme (quantités adaptées), le minuteur de la
     * durée qu'elle donne, et la liste complète. Rien de reconnu : la coche, comme avant.
     */
    private fun handPanel(step: Step) {
        val all = recipe.allIngredients
        val matched = StepIngredients.mentioned(all, step.text)
        val seconds = StepDurations.find(step.text) ?: 0
        offerSeconds = seconds
        val noMachine = tr("Pas de réglage machine pour cette étape")
        if (matched.isEmpty() && seconds == 0) {
            val box = Ui.vertical(c, Gravity.CENTER)
            box.addView(Icon(c, Icon.Kind.CHECK, Ui.TEXT3), LinearLayout.LayoutParams(Ui.u(48), Ui.u(48)))
            box.addView(Ui.text(c, noMachine, 18f, Ui.TEXT2).apply { gravity = Gravity.CENTER }, Ui.lp(t = 12))
            // Pas de bouton « Étape suivante » : « Suivant », juste en dessous, passe déjà à la suite (comme la molette).
            panel.addView(box, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        } else {
            val top = Ui.horizontal(c, Gravity.TOP)
            top.addView(Icon(c, Icon.Kind.CHECK, Ui.TEXT3), LinearLayout.LayoutParams(Ui.u(18), Ui.u(18)).apply { rightMargin = Ui.u(8) })
            top.addView(Ui.ellipsize(Ui.text(c, noMachine, 16f, Ui.TEXT2), 2), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            panel.addView(top)
            if (matched.isNotEmpty()) {
                panel.addView(Ui.text(c, tr("Pour cette étape"), 20f, Ui.TEXT, Ui.MEDIUM), Ui.lp(t = 14))
                val list = Ui.vertical(c)
                for (k in matched) {
                    val i = all[k]
                    list.addView(IngredientsCard.row(c, IngredientsCard.quantity(i), IngredientsCard.name(i), i.originalQty.isNotBlank(),
                        22f, 18f, Ui.TEXT2, qtyWidth = 92))
                }
                panel.addView(Ui.scroll(c, list).apply { isFillViewport = false }, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f).apply { topMargin = Ui.u(4) })
                if (recipe.servings > 0 && matched.any { all[it].qty.isNotBlank() }) {
                    panel.addView(Ui.text(c, tr("Quantités pour %s", Portions.label(recipe.servings, recipe.servingUnit)), 16f, Ui.TEXT2), Ui.lp(t = 4))
                }
            } else {
                // Une durée seulement : en grand, comme sur la maquette.
                val box = Ui.vertical(c, Gravity.CENTER)
                box.addView(Icon(c, Icon.Kind.TIMER, Ui.ACCENT_INK), LinearLayout.LayoutParams(Ui.u(56), Ui.u(56)))
                box.addView(Ui.text(c, Ui.clock(seconds * 1000L), 44f, Ui.TEXT, Ui.LIGHT), Ui.lp(Ui.WRAP, Ui.WRAP, t = 10))
                box.addView(Ui.text(c, tr("Durée lue dans l'étape"), 16f, Ui.TEXT2), Ui.lp(Ui.WRAP, Ui.WRAP, t = 6))
                panel.addView(box, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
            }
        }
        if (seconds > 0) {
            val box = FrameLayout(c)
            offerBox = box
            offerState = ""
            panel.addView(box, Ui.lp(t = 10))
            refreshOffer()
        }
        if (IngredientsCard.has(recipe)) {
            panel.addView(Ui.button(c, tr("Tous les ingrédients"), Ui.Style.GHOST, Icon.Kind.BOOK, height = 56, textSize = 17f) {
                IngredientsCard.show(a, recipe)
            }, Ui.lp(t = 8))
        }
        panel.addView(manualButton(56, 17f), Ui.lp(t = 8))
    }

    /**
     * Cuisson manuelle par-dessus la recette (#149, raffale31 : étapes Mealie sans réglage reconnu) : le
     * retour ramène à cette même étape, la recette reste ouverte.
     */
    private fun manualButton(height: Int, size: Float): View =
        Ui.button(c, tr("Cuisson manuelle"), Ui.Style.GHOST, Icon.Kind.KNOB, height = height, textSize = size) {
            a.push(ManualScreen(a))
        }

    /** « Minuteur 30 min » à lancer, ou celui de cette étape qui tourne (un appui ouvre les minuteurs). */
    private fun refreshOffer() {
        val box = offerBox ?: return
        val timers = Timers.of(a)
        val label = timerLabel(index)
        val mine = timers.running.firstOrNull { it.label == label }
        val state = mine?.id?.toString() ?: "offer"
        if (state != offerState) {
            offerState = state
            box.removeAllViews()
            offerTime = null
            if (mine == null) {
                box.addView(Ui.button(c, tr("Minuteur %s", StepDurations.label(offerSeconds)), Ui.Style.PRIMARY, Icon.Kind.TIMER, height = 60, textSize = 20f) {
                    if (!timers.canAdd()) a.toast(tr("%d minuteurs au plus en même temps", KitchenTimerList.MAX), Ui.WARN)
                    else timers.start(label, offerSeconds * 1000L)
                }, Ui.flp(Ui.MATCH, Ui.WRAP))
            } else {
                val b = Ui.button(c, "", Ui.Style.SECONDARY, Icon.Kind.TIMER, height = 60, textSize = 20f) { TimerPanel.open(a) }
                val t = Ui.text(c, "", 20f, Ui.ACCENT_INK, Ui.MEDIUM)
                b.addView(t)
                offerTime = t
                box.addView(b, Ui.flp(Ui.MATCH, Ui.WRAP))
            }
        }
        if (mine != null) offerTime?.text = tr("Minuteur · %s", Ui.clock(mine.remaining(timers.now())))
    }

    override fun onShow() {
        unsubTimers?.invoke()
        unsubTimers = Timers.of(a).listen { refreshOffer() }
        refreshOffer()
    }

    private fun launch() {
        if (helper.stopped) return
        val first = index
        val m = helper.machine(first) ?: return
        val series = helper.series(first, a.prefs.chainSteps)
        val job = series ?: m.toJob(tr("Étape %d · %s", first + 1, recipe.title), hotBlendConfirmed = helper.hotBlendOk) ?: return
        val count = series?.phases?.size ?: 1
        a.prefs.guidedRecipe = recipe.id
        a.prefs.guidedStep = first
        noteWeighed(first)
        a.startJob(job, onHotConfirmed = { helper.hotBlendOk = true }, onHotAsked = { helper.hotAsked += first; publish() }) { v ->
            if (v.ok) {
                countCooked()
                helper.onLaunched(first, count)
            }
            publish()
        }
    }

    override fun onSnapshot(s: Snapshot) {
        showSnapshot(s)
        publish()
    }

    private fun showSnapshot(s: Snapshot) {
        val w = recipe.steps.getOrNull(index)?.weigh
        if (w != null) {
            weighValue.text = if (s.hasSample) "${s.weightG} g" else "—"
            weighBar.progress = if (w.grams > 0) s.weightG.toFloat() / w.grams else 0f
            weighBar.color = if (s.weightG > w.grams * 1.05f) Ui.WARN else Ui.COOL
            if (helper.updateWeighBeep(index, s)) a.weighBeep()
        }
        helper.advanceSeriesPhase(s)?.let { current ->
            if (current != index) {
                go(current)
                return
            }
        }
        val m = helper.machine(index) ?: return
        val running = helper.launchedActive(s)
        val mine = running && helper.covers(index)
        val ps = panelState
        if (m.program != StepProgram.TURBO && ::startBtn.isInitialized) {
            startBtn.visibility = if (mine && s.state != JobState.FINISHED && s.state != JobState.ABORTED) View.GONE else View.VISIBLE
            if (s.busy && !mine) Ui.setButtonEnabled(startBtn, false)
            else if (reviewBtn == null && m.violations().isEmpty()) Ui.setButtonEnabled(startBtn, !s.busy)
        }
        if (!mine && ps != null) {
            if (index in helper.done) {
                ps.setTextColor(Ui.OK)
                ps.text = tr("Étape terminée")
            } else {
                ps.setTextColor(Ui.WARN)
                ps.text = panelInfo
            }
        }
        showSettings(m, if (mine && helper.launchedCount == 1 && s.kind == JobKind.MANUAL && s.phaseCount == 1 &&
            m.program == StepProgram.MANUAL && s.state != JobState.FINISHED && s.state != JobState.ABORTED) s else null)
        if (mine && ps != null) {
            ps.setTextColor(Ui.TEXT2)
            ps.text = when (s.state) {
                JobState.RUNNING, JobState.STARTING ->
                    if (s.preheating) tr("Préchauffage jusqu'à l'ébullition, puis %s de cuisson", Ui.clock(s.remainingMs))
                    else tr("En cours… reste %s", Ui.clock(s.remainingMs))
                JobState.STOPPING -> tr("Arrêt du moteur…")
                JobState.PAUSED -> tr("En pause")
                JobState.FINISHED -> tr("Terminé")
                JobState.ABORTED -> s.endReason
                null -> ""
            }
        }
        turboBtn?.let { t ->
            t.isEnabled = !s.busy || s.turboActive
            t.alpha = if (t.isEnabled) 1f else 0.35f
        }
    }

    /** Réglage affiché dans le panneau : celui de l'étape, ou celui de la cuisson en cours [job] (changé depuis un téléphone). */
    private fun showSettings(m: StepMachine, job: Snapshot?) {
        val seconds = if (job != null) (job.totalMs / 1000).toInt() else m.seconds
        val level = job?.jobTempLevel ?: m.temperatureLevel
        val speed = job?.jobSpeed ?: m.speed
        val reverse = job?.jobReverse ?: m.reverse
        lineTime?.let { Ui.setText(it, Ui.duration(seconds)) }
        lineTemp?.let {
            val t = Mcc.celsiusForLevel(level)
            Ui.setText(it, if (level > 0) "$t °C" else "—")
            it.setTextColor(if (level > 0) Ui.tempColor(t) else Ui.TEXT2)
        }
        lineSpeed?.let { Ui.setText(it, "$speed") }
        lineDir?.visibility = if (reverse && speed > 0) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------ compagnon

    private fun noteWeighed(i: Int) = helper.noteWeighed(i, a.snapshot)

    /** Pesée, étape à la main, étape à lancer, mixage à chaud à confirmer ou fin de recette. */
    override val cookWaiting: Boolean get() = helper.cookWaiting(index, a.snapshot)

    /** Ce que le robot attend en ce moment, et les étapes couvertes par le programme lancé. */
    private fun publish() {
        val hub = a.app.companion?.hub ?: return
        val session = helper.nextSessionIfChanged(index, a.snapshot) ?: return
        try {
            hub.updateSession(session)
        } catch (t: Throwable) {
            a.app.log.write("compagnon", "session : $t")
        }
    }

    /** [resumable] : la recette reste proposée sur l'accueil (« Reprendre ») ; les téléphones la voient en attente. */
    private fun endSession(completed: Boolean, resumable: Boolean = false) {
        if (helper.sessionEnded) return
        helper.sessionEnded = true
        try {
            a.app.companion?.hub?.endSession(completed, resumable)
        } catch (t: Throwable) {
            a.app.log.write("compagnon", "fin de session : $t")
        }
    }

    /**
     * Écran quitté (retour, accueil) : la recette n'est plus suivie à l'écran, la session se clôt
     * pour les téléphones. Recouvert par un autre écran (« Ajuster à la main »), elle continue.
     */
    override fun onHide() {
        unsubTimers?.invoke()
        unsubTimers = null
        view.post { if (!a.isOnStack(this)) endSession(completed = false, resumable = a.prefs.guidedRecipe == recipe.id) }
    }

    override fun ownsFinishSound(e: MachineEvent): Boolean = helper.endsRecipe(e, index)

    override fun onEvent(e: MachineEvent) {
        if (helper.endsRecipe(e, index)) a.recipeDoneSound()
        val finished = helper.finishLaunchedJob(e, index) ?: return
        if (index != finished) go(finished)
        // Étapes non réunissables en un programme (vapeur puis réglage…) : la suivante part seule.
        val chain = a.prefs.chainSteps && helper.continues(finished + 1)
        view.postDelayed({
            if (index == finished && !helper.stopped) {
                a.machine.clearFinished()
                if (index < recipe.steps.size - 1) {
                    // Étape enchaînée : le réglage a été vu avec la première étape de la série.
                    if (chain) helper.reviewed += finished + 1
                    go(finished + 1)
                    if (chain) launch()
                }
            }
        }, if (chain) 400L else 1_500L)
    }

    override fun onKnob(delta: Int): Boolean {
        go(index + delta)
        return true
    }

    override fun onKnobPress(): Boolean {
        val m = helper.machine(index)
        if (m == null) next() else if (m.program != StepProgram.TURBO && startBtn.isEnabled && startBtn.visibility == View.VISIBLE) launch()
        return true
    }
}
