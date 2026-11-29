package app.toque.ui.screens

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.companion.RobotCompanion
import app.toque.core.companion.WaitingEnd
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.machine.Accessory
import app.toque.core.machine.Snapshot
import app.toque.core.recipes.CommunityRecipes
import app.toque.core.recipes.Portions
import app.toque.core.recipes.UserRecipes
import app.toque.ui.HoldButton
import app.toque.ui.Icon
import app.toque.ui.KnobFocus
import app.toque.ui.MachineBar
import app.toque.ui.MainActivity
import app.toque.ui.Screen
import app.toque.ui.TimerPanel
import app.toque.ui.Timers
import app.toque.ui.TouchWatch
import app.toque.ui.Ui
import app.toque.ui.WallClock
import java.text.SimpleDateFormat
import java.util.Date
import app.toque.core.robot.Feature
import app.toque.core.robot.RobotProfiles

class HomeScreen(a: MainActivity) : Screen(a) {
    // Pas de titre sur l'accueil : la barre du haut ne garde que l'état de la machine et l'heure.
    override val title = ""
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var greeting: TextView
    private lateinit var recipesSub: TextView
    private lateinit var favSub: TextView
    private lateinit var settingsSub: TextView
    private lateinit var resumeCard: LinearLayout
    private lateinit var resumeText: TextView
    private lateinit var shortcuts: LinearLayout
    private lateinit var scaleRow: LinearLayout
    private lateinit var knobChip: LinearLayout
    private lateinit var weightValue: TextView
    private lateinit var tempValue: TextView
    private lateinit var tempIcon: Icon
    private lateinit var lidIcon: Icon
    private lateinit var faultIcon: Icon
    private lateinit var modeIcon: Icon
    private lateinit var timerChip: LinearLayout
    private lateinit var timerText: TextView
    private lateinit var timerCount: TextView
    private lateinit var turboBtn: HoldButton
    private lateinit var receivedCard: LinearLayout
    private lateinit var receivedTitle: TextView
    private lateinit var receivedLabel: TextView
    private lateinit var searchHint: TextView
    /** Éléments que la molette parcourt, dans l'ordre de lecture, avec le rayon de leurs coins. */
    private val knobTargets = ArrayList<Pair<View, Float>>()
    private lateinit var recipesTile: View
    private val knob by lazy { KnobFocus(view, HomeKnob()) }
    /** Titre de la recette guidée cherché dans la base (catalogue pas encore chargé) : une fois par recette. */
    private var titleLookup = ""
    private var unsub: (() -> Unit)? = null
    private var unsubTimers: (() -> Unit)? = null
    private var unsubCompanion: (() -> Unit)? = null
    /** Ce qui s'adapte dans une tuile quand la barre du bas lui prend de la hauteur. */
    private class TileParts(val top: View, val text: View, val sub: TextView)
    private val tiles = ArrayList<TileParts>()
    private var compact = false
    private val tick = object : Runnable {
        override fun run() {
            refreshClock()
            // Heure pas encore réglée : on regarde souvent, pour l'afficher dès qu'elle l'est.
            view.postDelayed(this, WallClock.nextMs(10_000))
        }
    }

    override fun build(): View {
        val root = Ui.horizontal(c, Gravity.TOP)
        root.setPadding(Ui.u(28), Ui.u(20), Ui.u(24), Ui.u(24))

        val left = Ui.vertical(c).apply {
            clipChildren = false
            clipToPadding = false
        }
        val headerRow = Ui.horizontal(c, Gravity.CENTER_VERTICAL).apply {
            minimumHeight = Ui.u(38)
        }
        greeting = Ui.text(c, "", 24f, Ui.TEXT2, Ui.LIGHT)
        headerRow.addView(greeting, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))

        // Cluster de statut compact réservé (minuteur, température, couvercle, etc.)
        val statusCluster = Ui.horizontal(c, Gravity.CENTER_VERTICAL).apply {
            minimumHeight = Ui.u(38)
        }
        timerChip = Ui.horizontal(c, Gravity.CENTER_VERTICAL).apply {
            setPadding(Ui.u(10), Ui.u(4), Ui.u(10), Ui.u(4))
            background = Ui.pressable(Ui.round(Ui.ACCENT_DIM, 14f, Ui.ACCENT, 1.5f), 14f)
            addView(Icon(c, Icon.Kind.TIMER, Ui.ACCENT), LinearLayout.LayoutParams(Ui.u(18), Ui.u(18)).apply { rightMargin = Ui.u(6) })
            timerText = Ui.text(c, "", 15f, Ui.ACCENT, Ui.MEDIUM)
            addView(timerText)
            timerCount = Ui.text(c, "", 13f, Ui.ON_ACCENT, Ui.BOLD).apply {
                gravity = Gravity.CENTER
                background = Ui.round(Ui.ACCENT, 10f)
                minWidth = Ui.u(20)
                setPadding(Ui.u(4), 0, Ui.u(4), 0)
            }
            addView(timerCount, LinearLayout.LayoutParams(Ui.WRAP, Ui.u(20)).apply { leftMargin = Ui.u(6) })
            visibility = View.GONE
            isClickable = true
            setOnClickListener { TimerPanel.open(a) }
        }
        statusCluster.addView(timerChip, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { rightMargin = Ui.u(8) })
        val tempChip = Ui.horizontal(c, Gravity.CENTER_VERTICAL).apply {
            setPadding(Ui.u(10), Ui.u(4), Ui.u(10), Ui.u(4))
            background = Ui.round(Ui.SURFACE2, 14f, Ui.STROKE, 1f)
            tempIcon = Icon(c, Icon.Kind.THERMO, Ui.TEXT2)
            addView(tempIcon, LinearLayout.LayoutParams(Ui.u(18), Ui.u(18)).apply { rightMargin = Ui.u(6) })
            tempValue = Ui.text(c, "0 °C", 15f, Ui.TEXT2, Ui.REGULAR)
            addView(tempValue)
        }
        statusCluster.addView(tempChip)
        lidIcon = Icon(c, Icon.Kind.LID, Ui.WARN).apply {
            visibility = View.GONE
        }
        statusCluster.addView(lidIcon, LinearLayout.LayoutParams(Ui.u(24), Ui.u(24)).apply { leftMargin = Ui.u(8) })

        faultIcon = Icon(c, Icon.Kind.WARNING, Ui.WARN).apply {
            visibility = View.GONE
            isClickable = true
            setOnClickListener {
                val s = a.snapshot
                val msg = if (s.hasFault) s.faultMessage else when (s.link) {
                    app.toque.core.machine.LinkState.LOST -> tr("Connexion perdue")
                    app.toque.core.machine.LinkState.OFFLINE -> tr("Base non connectée")
                    app.toque.core.machine.LinkState.ARMING -> tr("Connexion…")
                    else -> tr("Alerte")
                }
                a.toast(msg, if (s.link == app.toque.core.machine.LinkState.ARMING) Ui.TEXT2 else Ui.WARN)
            }
        }
        statusCluster.addView(faultIcon, LinearLayout.LayoutParams(Ui.u(24), Ui.u(24)).apply { leftMargin = Ui.u(8) })

        modeIcon = Icon(c, Icon.Kind.INFO, Ui.COOL).apply {
            visibility = View.GONE
            isClickable = true
            setOnClickListener {
                val mode = a.prefs.mode
                val name = when (mode) {
                    app.toque.Prefs.Mode.DEMO -> tr("Démo")
                    app.toque.Prefs.Mode.TWIN -> tr("Jumeau (PC)")
                    else -> tr("Machine réelle")
                }
                val msg = tr("Mode : %s", name)
                a.toast(msg, Ui.COOL)
            }
        }
        statusCluster.addView(modeIcon, LinearLayout.LayoutParams(Ui.u(24), Ui.u(24)).apply { leftMargin = Ui.u(8) })

        headerRow.addView(statusCluster, LinearLayout.LayoutParams(Ui.WRAP, Ui.u(38)))
        left.addView(headerRow, Ui.lp(Ui.MATCH, Ui.WRAP, t = 4))

        clock = Ui.text(c, "", 132f, Ui.TEXT, Ui.THIN)
        left.addView(clock, Ui.lp(t = 2))
        date = Ui.text(c, "", 22f, Ui.TEXT2, Ui.LIGHT)
        left.addView(date, Ui.lp(t = 2))

        // Rappel tant que le bouton rotatif n'est ni réglé ni vu en marche.
        knobChip = Ui.chip(c, tr("Bouton rotatif à régler"), Icon.Kind.WARNING, Ui.WARN, 0x33FFC14D, 18f)
        knobChip.isClickable = true
        knobChip.setOnClickListener { a.push(KnobSetupScreen(a)) }
        left.addView(knobChip, Ui.lp(Ui.WRAP, Ui.WRAP, t = 12))

        // Rangée 1 : Champ de recherche et boutons d'accès rapide
        shortcuts = Ui.horizontal(c, Gravity.CENTER_VERTICAL)
        val searchBar = Ui.horizontal(c, Gravity.CENTER_VERTICAL).apply {
            minimumHeight = Ui.u(50)
            setPadding(Ui.u(16), 0, Ui.u(16), 0)
            background = Ui.pressable(Ui.round(Ui.SURFACE, 22f, Ui.STROKE, 1f), 22f)
            addView(Icon(c, Icon.Kind.SEARCH, Ui.TEXT2), LinearLayout.LayoutParams(Ui.u(22), Ui.u(22)).apply { rightMargin = Ui.u(12) })
            searchHint = Ui.ellipsize(Ui.text(c, tr("Rechercher une recette…"), 16f, Ui.TEXT2, Ui.REGULAR))
            addView(searchHint, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            isClickable = true
            setOnClickListener { a.push(RecipesScreen(a, focusSearch = true)) }
        }
        shortcuts.addView(searchBar, LinearLayout.LayoutParams(0, Ui.u(50), 1f).apply { rightMargin = Ui.u(10) })

        val recentBtn = Ui.horizontal(c, Gravity.CENTER).apply {
            background = Ui.pressable(Ui.round(Ui.SURFACE2, 22f, Ui.STROKE, 1f), 22f)
            addView(Icon(c, Icon.Kind.CLOCK, Ui.TEXT), LinearLayout.LayoutParams(Ui.u(24), Ui.u(24)))
            isClickable = true
            setOnClickListener { a.push(RecipesScreen(a, initialUsage = RecipesScreen.Usage.RECENT)) }
        }
        shortcuts.addView(recentBtn, LinearLayout.LayoutParams(Ui.u(50), Ui.u(50)).apply { rightMargin = Ui.u(8) })

        val freqBtn = Ui.horizontal(c, Gravity.CENTER).apply {
            background = Ui.pressable(Ui.round(Ui.SURFACE2, 22f, Ui.STROKE, 1f), 22f)
            addView(Icon(c, Icon.Kind.FLAME, Ui.TEXT), LinearLayout.LayoutParams(Ui.u(24), Ui.u(24)))
            isClickable = true
            setOnClickListener { a.push(RecipesScreen(a, initialUsage = RecipesScreen.Usage.MOST)) }
        }
        shortcuts.addView(freqBtn, LinearLayout.LayoutParams(Ui.u(50), Ui.u(50)))
        left.addView(shortcuts, Ui.lp(Ui.MATCH, Ui.WRAP, t = 28))

        // Recette envoyée par un téléphone : elle attend ici, rien ne démarre.
        receivedCard = receivedCard()
        receivedCard.visibility = View.GONE
        left.addView(receivedCard, Ui.lp(Ui.MATCH, Ui.WRAP, t = 16))

        resumeCard = Ui.horizontal(c, Gravity.CENTER_VERTICAL).apply {
            minimumHeight = Ui.u(50)
            setPadding(Ui.u(16), 0, Ui.u(10), 0)
            background = Ui.pressable(Ui.round(Ui.ACCENT_DIM, 22f), 22f)
            visibility = View.GONE
        }
        resumeCard.addView(Icon(c, Icon.Kind.PLAY, Ui.ACCENT_INK), LinearLayout.LayoutParams(Ui.u(24), Ui.u(24)).apply { rightMargin = Ui.u(12) })
        resumeText = Ui.ellipsize(Ui.text(c, "", 17f, Ui.TEXT, Ui.MEDIUM), 1)
        knobTargets += searchBar to 22f
        knobTargets += recentBtn to 22f
        knobTargets += freqBtn to 22f
        knobTargets += receivedCard to 24f
        knobTargets += resumeCard to 22f
        resumeCard.addView(resumeText, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        val cancel = android.widget.FrameLayout(c)
        cancel.addView(Icon(c, Icon.Kind.CLOSE, Ui.TEXT2), Ui.flp(Ui.u(20), Ui.u(20), Gravity.CENTER))
        cancel.background = Ui.pressable(Ui.round(0, 20f), 20f)
        cancel.isClickable = true
        cancel.contentDescription = tr("Abandonner la recette")
        cancel.setOnClickListener { abandonGuided() }
        resumeCard.addView(cancel, LinearLayout.LayoutParams(Ui.u(44), Ui.u(44)).apply { leftMargin = Ui.u(6) })
        resumeCard.isClickable = true
        resumeCard.setOnClickListener {
            val r = a.app.recipes.getAdjusted(a.prefs.guidedRecipe)
            if (r != null) a.push(CookScreen(a, r, a.prefs.guidedStep)) else { a.prefs.guidedRecipe = ""; refresh() }
        }
        // Rangée 3 : Bouton Turbo instantané à maintien (calé en bas, flush avec les cartes de droite)
        left.addView(resumeCard, Ui.lp(Ui.MATCH, Ui.u(50), t = 28))

        // Espacement flexible supérieur (pesée centrée entre le bandeau et Turbo)
        left.addView(Ui.spacer(c, weight = 1f))

        // Rangée 2 : Affichage de pesée grand format (sans cadre)
        scaleRow = Ui.horizontal(c, Gravity.BOTTOM).apply {
            clipChildren = false
            clipToPadding = false
        }
        val weightArea = Ui.horizontal(c, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply {
            clipChildren = false
            clipToPadding = false
        }
        val weightCluster = Ui.horizontal(c, Gravity.BOTTOM).apply {
            clipChildren = false
            clipToPadding = false
        }
        weightCluster.addView(Icon(c, Icon.Kind.SCALE, Ui.TEXT2), LinearLayout.LayoutParams(Ui.u(38), Ui.u(38)).apply {
            rightMargin = Ui.u(14)
            bottomMargin = Ui.u(-2)
        })
        val weightBox = Ui.horizontal(c, Gravity.BOTTOM).apply {
            clipChildren = false
            clipToPadding = false
            translationY = Ui.uf(16f)
        }
        weightValue = Ui.text(c, "0", 72f, Ui.TEXT, Ui.THIN).apply {
            includeFontPadding = false
        }
        weightBox.addView(weightValue)
        val weightUnit = Ui.text(c, "g", 22f, Ui.TEXT2, Ui.REGULAR).apply {
            includeFontPadding = false
        }
        weightBox.addView(weightUnit, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply {
            leftMargin = Ui.u(6)
        })
        weightCluster.addView(weightBox)
        weightArea.addView(weightCluster, Ui.lp(Ui.WRAP, Ui.WRAP))
        scaleRow.addView(weightArea, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))

        val tareBtn = Ui.vertical(c, Gravity.CENTER).apply {
            setPadding(Ui.u(14), Ui.u(8), Ui.u(14), Ui.u(8))
            background = Ui.pressable(Ui.round(Ui.SURFACE2, 16f, Ui.STROKE, 1f), 16f)
            addView(Icon(c, Icon.Kind.SYNC, Ui.TEXT), LinearLayout.LayoutParams(Ui.u(20), Ui.u(20)))
            addView(Ui.text(c, tr("Tare"), 13f, Ui.TEXT, Ui.MEDIUM), Ui.lp(Ui.WRAP, Ui.WRAP, t = 2))
            isClickable = true
            setOnClickListener { a.machine.tare() }
        }
        scaleRow.addView(tareBtn, LinearLayout.LayoutParams(Ui.u(64), Ui.WRAP))
        knobTargets += tareBtn to 16f
        scaleRow.isClickable = true
        scaleRow.setOnClickListener { a.push(ScaleScreen(a)) }
        left.addView(scaleRow, Ui.lp(Ui.MATCH, Ui.WRAP))

        // Espacement flexible inférieur
        left.addView(Ui.spacer(c, weight = 1f))

        val bottomActions = Ui.horizontal(c, Gravity.CENTER_VERTICAL)
        turboBtn = HoldButton(c, tr("Turbo"), onDown = {
            a.machine.turboDown(Accessory.BLADE) { v -> if (!v.ok) a.refusal(v) }
        }, onUp = { a.machine.turboUp() })
        bottomActions.addView(turboBtn, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        knobTargets += turboBtn to 32f
        val timerBtn = Ui.button(c, tr("Minuteur"), Ui.Style.SECONDARY, Icon.Kind.TIMER) {
            TimerPanel.open(a)
        }.apply {
            (getChildAt(0).layoutParams as LinearLayout.LayoutParams).apply {
                width = Ui.u(32)
                height = Ui.u(32)
                rightMargin = Ui.u(12)
            }
        }
        bottomActions.addView(timerBtn, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = Ui.u(12) })
        knobTargets += timerBtn to 32f
        left.addView(bottomActions, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        root.addView(left, LinearLayout.LayoutParams(0, Ui.MATCH, 0.42f).apply { rightMargin = Ui.u(28) })

        tiles.clear()
        val grid = Ui.vertical(c)
        val row1 = Ui.horizontal(c)
        val row2 = Ui.horizontal(c)
        val (t1, s1) = tile(0, Icon.Kind.BOOK, tr("Recettes")) { a.push(RecipesScreen(a)) }
        recipesSub = s1
        recipesTile = t1
        row1.addView(t1, tileLp(true))
        val (t2, _) = tile(1, Icon.Kind.POT, tr("Cuisson\nmanuelle"), tr("Ajuster à la main")) { a.push(ManualScreen(a)) }
        row1.addView(t2, tileLp(true))
        val (t3, _) = tile(2, Icon.Kind.KNEAD, tr("Programmes"), if (RobotProfiles.active.capabilities.has(Feature.YOGURT))
            tr("Pétrir, vapeur, yaourt, nettoyage") else tr("Pétrir, vapeur, rissoler, nettoyage")) { a.push(ProgramsScreen(a)) }
        row1.addView(t3, tileLp(false))
        val (t4, _) = tile(3, Icon.Kind.SCALE, tr("Balance"), tr("Peser au gramme")) { a.push(ScaleScreen(a)) }
        row2.addView(t4, tileLp(true))
        val (t5, s5) = tile(4, Icon.Kind.STAR, tr("Favoris"), tr("Aucun favori")) { a.push(RecipesScreen(a, favorites = true)) }
        favSub = s5
        row2.addView(t5, tileLp(true))
        val (t6, s6) = tile(5, Icon.Kind.SETTINGS, tr("Réglages"), "") { a.push(SettingsScreen(a)) }
        settingsSub = s6
        settingsSub.setTextColor(Ui.ACCENT_INK)
        row2.addView(t6, tileLp(false))
        grid.addView(row1, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f).apply { bottomMargin = Ui.u(16) })
        grid.addView(row2, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        root.addView(grid, LinearLayout.LayoutParams(0, Ui.MATCH, 0.58f))
        // Un toucher de l'écran efface le cadre de la molette.
        val watch = TouchWatch(c) { knob.hide() }
        watch.addView(root, Ui.flp())
        return watch
    }

    /** La molette sur l'accueil : recherche, raccourcis, cartes, puis les six tuiles. */
    private inner class HomeKnob : KnobFocus.Slots {
        override val size: Int get() = knobTargets.size
        /** Au premier cran : la recette en cours s'il y en a une, sinon « Recettes ». */
        override fun start(): Int {
            val resume = knobTargets.indexOfFirst { it.first === resumeCard }
            if (usable(resume)) return resume
            return knobTargets.indexOfFirst { it.first === recipesTile }
        }
        override fun usable(i: Int): Boolean {
            if (i !in knobTargets.indices) return false
            var v: View? = knobTargets[i].first
            while (v != null && v !== view) {
                if (v.visibility != View.VISIBLE) return false
                v = v.parent as? View
            }
            return knobTargets[i].first.isEnabled
        }
        override fun mark(i: Int, on: Boolean) = KnobFocus.frame(knobTargets[i].first, on, knobTargets[i].second)
        override fun activate(i: Int) {
            val v = knobTargets[i].first
            if (v === turboBtn) {
                if (a.snapshot.turboActive) a.machine.turboUp()
                else a.machine.turboDown(Accessory.BLADE) { r -> if (!r.ok) a.refusal(r) }
            } else {
                v.performClick()
            }
        }
    }

    override fun onKnob(delta: Int): Boolean {
        knob.turn(delta)
        return true
    }

    override fun onKnobPress(): Boolean {
        knob.press()
        return true
    }

    private fun receivedCard(): LinearLayout {
        val card = Ui.horizontal(c)
        card.setPadding(Ui.u(22), Ui.u(16), Ui.u(12), Ui.u(16))
        card.background = Ui.pressable(Ui.round(Ui.ACCENT_DIM, 24f), 24f)
        card.addView(Icon(c, Icon.Kind.PHONE, Ui.ACCENT_INK), LinearLayout.LayoutParams(Ui.u(26), Ui.u(26)).apply { rightMargin = Ui.u(14) })
        val col = Ui.vertical(c)
        receivedLabel = Ui.ellipsize(Ui.text(c, tr("Reçue du téléphone"), 15f, Ui.TEXT2))
        col.addView(receivedLabel)
        receivedTitle = Ui.ellipsize(Ui.text(c, "", 19f, Ui.TEXT, Ui.MEDIUM))
        col.addView(receivedTitle, Ui.lp(t = 2))
        card.addView(col, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        card.addView(Icon(c, Icon.Kind.CHEVRON, Ui.TEXT2), LinearLayout.LayoutParams(Ui.u(24), Ui.u(24)).apply { leftMargin = Ui.u(14) })
        val remove = android.widget.FrameLayout(c)
        remove.addView(Icon(c, Icon.Kind.CLOSE, Ui.TEXT2), Ui.flp(Ui.u(24), Ui.u(24), Gravity.CENTER))
        remove.background = Ui.pressable(Ui.round(0, 28f), 28f)
        remove.isClickable = true
        remove.contentDescription = tr("Retirer la recette reçue")
        remove.setOnClickListener { a.app.companion?.hub?.clearWaiting(WaitingEnd.REMOVED) }
        card.addView(remove, LinearLayout.LayoutParams(Ui.u(56), Ui.u(56)).apply { leftMargin = Ui.u(8) })
        card.isClickable = true
        card.setOnClickListener { openReceived() }
        return card
    }

    private fun openReceived() {
        val hub = a.app.companion?.hub ?: return
        val w = hub.waitingRecipe ?: return
        val r = a.app.recipes.get(w.recipeId)
        if (r != null) a.push(RecipeScreen(a, r))
        else {
            // Supprimée depuis l'envoi (synchronisation) : rien à cuisiner.
            a.toast(tr("Recette introuvable"), Ui.WARN)
            hub.clearWaiting(WaitingEnd.REMOVED)
        }
    }

    private fun tileLp(gap: Boolean) = LinearLayout.LayoutParams(0, Ui.MATCH, 1f).apply { if (gap) rightMargin = Ui.u(16) }

    private fun tile(index: Int, icon: Icon.Kind, title: String, sub: String = "", hasSub: Boolean = true, onClick: () -> Unit): Pair<LinearLayout, TextView> {
        // Tuile géométriquement alignée : pastille centrée exactement entre le haut et le titre, zone de texte calée en bas.
        val t = Ui.vertical(c, Gravity.CENTER_HORIZONTAL)
        t.setPadding(Ui.u(14), Ui.u(14), Ui.u(14), Ui.u(14))
        t.background = Ui.pressable(Ui.round(Ui.SURFACE, 26f, Ui.STROKE, 1f), 26f)

        // Secteur supérieur : pastille 84x84 strictement centrée entre le bord haut et le titre
        // Le padding bas de 14dp compense le padding haut de la tuile (14dp), garantissant une équidistance optique parfaite.
        val topSector = android.widget.FrameLayout(c).apply {
            setPadding(0, 0, 0, Ui.u(14))
        }
        val badge = android.widget.FrameLayout(c)
        badge.background = Ui.round(Ui.ACCENT, 44f)
        badge.addView(Icon(c, icon, Ui.ON_ACCENT), Ui.flp(Ui.u(46), Ui.u(46), Gravity.CENTER))
        topSector.addView(badge, Ui.flp(Ui.u(84), Ui.u(84), Gravity.CENTER))
        t.addView(topSector, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))

        // Secteur inférieur : zone de texte à hauteur fixe pour aligner horizontalement tous les titres et sous-titres
        val text = Ui.vertical(c, Gravity.CENTER_HORIZONTAL or Gravity.TOP)
        text.addView(Ui.text(c, title, 21f, Ui.TEXT, Ui.MEDIUM).apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP, Ui.WRAP))
        val s = Ui.ellipsize(Ui.text(c, sub, 14f, Ui.TEXT2).apply { gravity = Gravity.CENTER }, 2)
        if (hasSub) text.addView(s, Ui.lp(Ui.WRAP, Ui.WRAP, t = 4))
        t.addView(text, LinearLayout.LayoutParams(Ui.MATCH, Ui.u(76)))

        t.isClickable = true
        t.setOnClickListener { onClick() }
        tiles += TileParts(topSector, text, s)
        knobTargets += t to 26f
        return t to s
    }

    /**
     * La barre du bas (programme, Turbo, alerte) prend de la hauteur aux tuiles : la pastille remonte
     * et le sous-titre tient sur une ligne, pour que le texte ne soit pas rogné. La pastille reste à
     * la même hauteur dans toutes les tuiles.
     */
    private fun setCompact(on: Boolean) {
        if (on == compact) return
        compact = on
        for (p in tiles) {
            (p.text.layoutParams as LinearLayout.LayoutParams).height = Ui.u(if (on) 56 else 76)
            p.sub.maxLines = if (on) 1 else 2
            p.text.requestLayout()
        }
    }

    private fun refreshClock() {
        // Après une coupure de courant, la tablette se croit en 2010 : rien de faux tant que l'heure n'est pas réglée.
        if (!WallClock.known) {
            clock.text = WallClock.UNKNOWN
            date.text = tr("Réglage de l'heure…")
            // Salut neutre : « Bonjour » se traduit ailleurs par « Good morning ».
            greeting.text = tr("Bonjour !")
            return
        }
        clock.text = MainActivity.now()
        date.text = SimpleDateFormat(tr("EEEE d MMMM"), I18n.locale).format(Date()).replaceFirstChar { it.uppercaseChar() }
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        greeting.text = when (h) {
            in 5..11 -> tr("Bonjour")
            in 12..17 -> tr("Bon après-midi")
            else -> tr("Bonsoir")
        }
    }

    private fun refresh() {
        val repo = a.app.recipes
        val n = repo.count
        val perso = repo.index.entries.count { UserRecipes.isUser(it.id) }
        val community = repo.index.entries.count { CommunityRecipes.isCommunity(it.id) }
        val lidl = n - perso - community
        recipesSub.text = when {
            !repo.loaded -> tr("Chargement…")
            n == 0 -> tr("Aucune recette pour l'instant")
            else -> {
                // Deux lignes au plus sous la tuile : s'il y a aussi des recettes perso, celles de la communauté
                // sont comptées avec les autres (leur nombre reste dans Réglages › Recettes de la communauté).
                val merged = perso > 0 && community > 0
                val others = if (merged) lidl + community else lidl
                listOfNotNull(
                    when (others) { 0 -> null; 1 -> tr("1 recette"); else -> tr("%d recettes", others) },
                    when (perso) { 0 -> null; 1 -> tr("1 recette perso"); else -> tr("%d recettes perso", perso) },
                    if (merged) null else when (community) { 0 -> null; 1 -> tr("1 de la communauté"); else -> tr("%d de la communauté", community) },
                ).joinToString("\n")
            }
        }
        val favs = repo.index.entries.count { it.favorite }
        favSub.text = when {
            !repo.loaded -> tr("Chargement…")
            favs == 0 -> tr("Aucun favori")
            favs == 1 -> tr("1 favori")
            else -> tr("%d favoris", favs)
        }
        searchHint.text = if (repo.loaded) tr("Rechercher une recette…") else tr("Catalogue en préparation…")
        knobChip.visibility = if (a.prefs.knobReady) View.GONE else View.VISIBLE
        val update = a.updates.available
        settingsSub.text = if (update != null) tr("Version %s disponible", update.version) else ""
        settingsSub.visibility = if (update != null) View.VISIBLE else View.GONE
        val title = guidedTitle()
        val hasActiveRecipe = title != null
        resumeCard.visibility = if (hasActiveRecipe) View.VISIBLE else View.GONE
        if (::scaleRow.isInitialized) {
            scaleRow.visibility = if (hasActiveRecipe) View.GONE else View.VISIBLE
        }
        if (title != null) resumeText.text = tr("Reprendre « %s » — étape %d", title, a.prefs.guidedStep + 1)
        refreshReceived()
    }

    /**
     * Titre de la recette guidée en cours, ou null (aucune, ou retirée du catalogue). Catalogue pas
     * encore chargé : le titre gardé dans les préférences, sinon lu dans la base à part (une ligne),
     * pour que la carte « Reprendre » soit là tout de suite.
     */
    private fun guidedTitle(): String? {
        val guided = a.prefs.guidedRecipe
        if (guided.isEmpty()) return null
        val repo = a.app.recipes
        if (repo.loaded) {
            val title = repo.index.entry(guided)?.title ?: return null
            if (a.prefs.guidedTitle != "$guided\t$title") a.prefs.guidedTitle = "$guided\t$title"
            return title
        }
        val kept = a.prefs.guidedTitle
        if (kept.startsWith("$guided\t")) return kept.substring(guided.length + 1)
        if (titleLookup != guided) {
            titleLookup = guided
            Thread {
                val title = try { repo.get(guided)?.title } catch (_: Exception) { null }
                if (title != null) {
                    a.prefs.guidedTitle = "$guided\t$title"
                    view.post { if (a.current === this) refresh() }
                }
            }.apply { name = "toque-reprise" }.start()
        }
        return null
    }

    /**
     * Carte de la recette reçue, à la place de celle de la recette en cours. Les deux à la fois ne
     * tiennent pas sous les raccourcis : les raccourcis « Récentes » et « Fréquentes » (aussi dans
     * Recettes) laissent alors leur place, la recette reçue au-dessus, la recette en cours dessous.
     */
    private fun refreshReceived() {
        val w = a.app.companion?.hub?.waitingRecipe
        receivedCard.visibility = if (w != null) View.VISIBLE else View.GONE
        if (w != null) {
            receivedTitle.text = w.title
            // Le nombre de personnes choisi (sur la page de la recette ou depuis un téléphone).
            val unit = a.app.recipes.get(w.recipeId)?.servingUnit.orEmpty()
            receivedLabel.text = if (w.servings > 0) tr("Reçue du téléphone") + " · " + Portions.label(w.servings, unit) else tr("Reçue du téléphone")
        }
        val both = w != null && resumeCard.visibility == View.VISIBLE
        if (::scaleRow.isInitialized) {
            scaleRow.visibility = if (w != null || resumeCard.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        // Les deux cartes plus serrées, la recette en cours sur une ligne ; le rappel du bouton rotatif
        // (aussi dans Réglages › Outils) revient dès qu'une carte s'en va.
        if (both) knobChip.visibility = View.GONE
        val pad = if (both) 10 else 16
        receivedCard.setPadding(Ui.u(22), Ui.u(pad), Ui.u(12), Ui.u(pad))
        (resumeCard.layoutParams as LinearLayout.LayoutParams).topMargin = Ui.u(if (w != null) 10 else 28)
        resumeCard.requestLayout()
    }

    override fun onShow() {
        refreshClock()
        refresh()
        refreshTimers()
        unsub = a.app.recipes.onChange { refresh() }
        unsubTimers = Timers.of(a).listen { refreshTimers() }
        unsubCompanion = a.app.companion?.onChange { ch -> if (ch == RobotCompanion.Change.WAITING) refreshReceived() }
        a.updates.onChange = { refresh() }
        view.removeCallbacks(tick)
        view.postDelayed(tick, WallClock.nextMs(10_000))
    }

    override fun onHide() {
        // De retour sur l'accueil, le premier cran repart de la recette en cours (ou de « Recettes »).
        knob.reset()
        unsub?.invoke()
        unsubTimers?.invoke()
        unsubTimers = null
        unsubCompanion?.invoke()
        unsubCompanion = null
        a.updates.onChange = null
        view.removeCallbacks(tick)
    }

    private fun refreshTimers() {
        if (!::timerChip.isInitialized) return
        val t = Timers.of(a)
        val running = t.running
        val first = running.firstOrNull()
        timerChip.visibility = if (first == null) View.GONE else View.VISIBLE
        if (first == null) return
        val text = Ui.clock(first.remaining(t.now()))
        if (timerText.text.toString() != text) timerText.text = text
        timerCount.text = running.size.toString()
        timerCount.visibility = if (running.size > 1) View.VISIBLE else View.GONE
    }

    /** Retire la recette en cours de l'accueil (sans toucher à un programme qui tourne). */
    private fun abandonGuided() {
        if (a.snapshot.busy) {
            a.toast(tr("Arrêtez d'abord le programme en cours"), Ui.WARN)
            return
        }
        a.confirm(tr("Abandonner la recette"), tr("Elle ne sera plus proposée sur l'accueil. Vous pourrez la recommencer depuis les recettes."),
            tr("Abandonner"), icon = Icon.Kind.CLOSE) {
            a.prefs.guidedRecipe = ""
            a.prefs.guidedStep = 0
            a.app.companion?.hub?.clearSuspended()
            refresh()
        }
    }

    override fun onSnapshot(s: Snapshot) {
        setCompact(MachineBar.shownFor(s))
        if (!::weightValue.isInitialized) return
        weightValue.text = if (!s.hasSample) "—" else "${s.weightG}"
        if (::tempValue.isInitialized) {
            tempValue.text = "${s.actualTempC} °C"
            val col = if (s.actualTempC >= 40) Ui.tempColor(s.actualTempC) else Ui.TEXT2
            tempValue.setTextColor(col)
            tempIcon.color = col
        }
        if (::lidIcon.isInitialized) {
            lidIcon.visibility = if (s.hasSample && s.lidOpen) View.VISIBLE else View.GONE
        }
        if (::faultIcon.isInitialized) {
            val hasFaultOrLost = s.hasFault || s.link == app.toque.core.machine.LinkState.LOST || s.link == app.toque.core.machine.LinkState.OFFLINE
            val arming = s.link == app.toque.core.machine.LinkState.ARMING
            if (hasFaultOrLost) {
                faultIcon.color = Ui.WARN
                faultIcon.visibility = View.VISIBLE
            } else if (arming) {
                faultIcon.color = Ui.TEXT2
                faultIcon.visibility = View.VISIBLE
            } else {
                faultIcon.visibility = View.GONE
            }
        }
        if (::modeIcon.isInitialized) {
            when (a.prefs.mode) {
                app.toque.Prefs.Mode.DEMO -> {
                    modeIcon.set(Icon.Kind.INFO)
                    modeIcon.color = Ui.COOL
                    modeIcon.visibility = View.VISIBLE
                }
                app.toque.Prefs.Mode.TWIN -> {
                    modeIcon.set(Icon.Kind.LINK)
                    modeIcon.color = Ui.COOL
                    modeIcon.visibility = View.VISIBLE
                }
                app.toque.Prefs.Mode.HARDWARE -> {
                    modeIcon.visibility = View.GONE
                }
            }
        }
    }
}
