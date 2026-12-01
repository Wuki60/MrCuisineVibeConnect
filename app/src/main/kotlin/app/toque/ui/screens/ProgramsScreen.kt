package app.toque.ui.screens

import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.toque.core.i18n.tr
import app.toque.core.machine.JobKind
import app.toque.core.machine.JobSpec
import app.toque.core.machine.Limits
import app.toque.core.machine.Programs
import app.toque.core.machine.Snapshot
import app.toque.core.protocol.SmartProgram
import app.toque.core.robot.Feature
import app.toque.core.robot.RobotProfiles
import app.toque.ui.HoldButton
import app.toque.ui.Icon
import app.toque.ui.MachineBar
import app.toque.ui.MainActivity
import app.toque.ui.Screen
import app.toque.ui.Ui
import app.toque.ui.ValueCard

/**
 * Programmes automatiques : pétrir, vapeur, rissoler (ceux de l'appli d'origine), nettoyage (+ Turbo).
 * Seulement ceux du robot choisi : le Smart a en plus ses propres programmes (mixer, sous-vide…).
 *
 * Mise en page côte-à-côte unifiée sur tous les appareils (façon Cuisson manuelle) :
 * - à gauche, un quadrillage vertical commun à 3 colonnes de tuiles compactes (icône + titre) : jusqu'à 9 programmes
 *   (les 5 du Connect) tout tient sans défilement ; au-delà (Smart, ou émulation des programmes Smart), la 4ᵉ ligne
 *   apparaît coupée et estompée en bas ;
 * - à droite, la carte complète du programme choisi, qui garde toujours sa description affichée avec ses réglages
 *   et son bouton « Démarrer ».
 *
 * [openOnCleaning] : ouvert sur le nettoyage (fin de recette) ; le programme part comme d'habitude, par « Démarrer » ou la molette.
 */
class ProgramsScreen(a: MainActivity, openOnCleaning: Boolean = false) : Screen(a) {
    override val title = tr("Programmes")

    private class Prog(
        val feature: Feature, val icon: Icon.Kind, val name: String, val text: String,
        var seconds: Int, val min: Int, val max: Int, val step: Int,
        /** Température réglable (programmes du Smart à température exacte) : valeur, bornes ; 0 sinon. */
        var celsius: Int = 0, val minC: Int = 0, val maxC: Int = 0,
        val make: (Long, Int) -> JobSpec,
    ) {
        lateinit var tile: LinearLayout
        lateinit var tileBadge: FrameLayout
        lateinit var tileIcon: Icon
        /** Dernier état visuel appliqué à la tuile (-1 : aucun, 0 : repos, 1 : encadré, 2 : choisi). */
        var tileState = -1
    }

    private fun smart(f: Feature, icon: Icon.Kind, text: String, p: SmartProgram, default: Int, step: Int,
                      make: (Long, Int) -> JobSpec = { ms, c -> Programs.smartProgram(p, ms, f.label, celsius = c.takeIf { it > 0 }) }) =
        Prog(f, icon, f.label, text, default, p.minS, p.maxS, step,
            celsius = if (p.minCelsius < p.maxCelsius) p.celsius else 0, minC = p.minCelsius, maxC = p.maxCelsius, make = make)

    private val progs: List<Prog> = run {
        val caps = RobotProfiles.active.capabilities
        val all = listOf(
            Prog(Feature.KNEAD, Icon.Kind.KNEAD, JobKind.KNEAD.label, tr("Pâtes à pain, pizza, brioche. Alterne sens inverse et normal à vitesse 4."),
                45, 30, 120, 5) { ms, _ -> Programs.knead(ms) },
            Prog(Feature.STEAM, Icon.Kind.STEAM, JobKind.STEAM.label, tr("Mettez au moins 500 g d'eau dans le bol. 120 °C, la lame reste immobile."),
                1200, 300, 3600, 60) { ms, _ -> Programs.steam(ms) },
            Prog(Feature.TOAST, Icon.Kind.FLAME, JobKind.TOAST.label, tr("Dorer oignons, lardons, viandes à 130 °C, avec un brassage doux en sens inverse."),
                420, 180, 840, 30) { ms, _ -> Programs.toast(ms) },
            Prog(Feature.YOGURT, Icon.Kind.TIMER, Feature.YOGURT.label,
                tr("Lait tiède ensemencé, couvercle fermé. Garde %d °C sans remuer : la lame reste immobile.", Programs.YOGURT_C),
                8 * 3600, 6 * 3600, Limits.MAX_MS_FERMENT.toInt() / 1000, 15 * 60) { ms, _ -> Programs.yogurt(ms) },
            Prog(Feature.CLEANING, Icon.Kind.DROP, tr("Nettoyage"), tr("1 L d'eau chaude et une goutte de liquide vaisselle. La vitesse monte de 4 à 10."),
                90, 60, 180, 15) { ms, _ -> Programs.clean(ms) },
            // Programmes du Monsieur Cuisine Smart, avec les trames de son appli d'origine.
            smart(Feature.MIXER, Icon.Kind.SPEED, tr("Purées, soupes mixées, compotes. Vitesse 8, sans chauffe."), SmartProgram.MIXER, 30, 10),
            smart(Feature.SMOOTHIE, Icon.Kind.DROP, tr("Fruits et glace pilée. Vitesse 10, sans chauffe."), SmartProgram.SMOOTHIE, 60, 10),
            smart(Feature.EGGS, Icon.Kind.TIMER, tr("Œufs dans le panier vapeur, eau dans le bol. La durée fait la cuisson."), SmartProgram.EGGS, 8 * 60, 60),
            smart(Feature.SOUS_VIDE, Icon.Kind.THERMO, tr("Bain d'eau à température précise, sachets fermés. Brassage doux."), SmartProgram.SOUS_VIDE, 3600, 15 * 60),
            smart(Feature.SLOW_COOK, Icon.Kind.POT, tr("Cuisson lente : brasse 30 s toutes les 2 min 30 pendant 10 min, puis sans remuer."),
                SmartProgram.MIJOTER_BRASSE, 2 * 3600, 15 * 60) { ms, c -> Programs.smartMijoter(ms, Feature.SLOW_COOK.label, c.takeIf { it > 0 }) },
            smart(Feature.FERMENT, Icon.Kind.TIMER, tr("Yaourts, pâtes levées : brasse 5 min, puis garde la température."),
                SmartProgram.FERMENTER_BRASSE, 8 * 3600, 30 * 60) { ms, c -> Programs.smartFermenter(ms, Feature.FERMENT.label, c.takeIf { it > 0 }) },
            smart(Feature.RICE, Icon.Kind.POT, tr("Riz à 100 °C en remuant doucement en sens inverse."), SmartProgram.RICE, 30 * 60, 60),
            smart(Feature.KETTLE, Icon.Kind.THERMO, tr("Chauffe l'eau à 100 °C en remuant doucement."), SmartProgram.KETTLE, 10 * 60, 60),
            Prog(Feature.PREWASH, Icon.Kind.DROP, Feature.PREWASH.label, tr("Rinçage rapide du bol à l'eau : 1 min 30 à 37 °C."),
                90, 90, 90, 1) { _, _ -> Programs.smartPrelavage(Feature.PREWASH.label) },
            Prog(Feature.LONG_CLEAN, Icon.Kind.DROP, Feature.LONG_CLEAN.label, tr("Nettoyage de l'appli d'origine : chauffe l'eau à 40 °C, puis brasse fort."),
                app.toque.core.protocol.NETTOYAGE_MAX_S, app.toque.core.protocol.NETTOYAGE_MAX_S, app.toque.core.protocol.NETTOYAGE_MAX_S, 1) { _, _ ->
                Programs.smartNettoyageLong(Feature.LONG_CLEAN.label)
            },
        )
        val shown = all.filter { caps.has(it.feature) }
        // Réglages › Cuisson › Programmes affichés (#130) ; le nettoyage reste là quand on l'ouvre pour lui.
        val hidden = a.prefs.hiddenPrograms
        if (hidden.isEmpty()) shown
        else shown.filter { it.feature.name !in hidden || (openOnCleaning && it.feature == Feature.CLEANING) }.ifEmpty { shown }
    }

    private val cleaning = progs.indexOfFirst { it.feature == Feature.CLEANING }
    /** Recette de rinçage du catalogue Lidl, cherchée une seule fois par ouverture d'écran (évite de parcourir l'index à chaque rafraîchissement). */
    private val rinseId: String? by lazy(LazyThreadSafetyMode.NONE) {
        a.app.recipes.index.entries.firstOrNull { Programs.isRinseRecipe(it.title) }?.id
    }
    private var selected = if (openOnCleaning && cleaning >= 0) cleaning else 0
    private var focusedIndex = selected
    private var editing = false
    private var compact = false
    private var initialScrollDone = false
    private var shownSelected = -1
    private var shownEditing: Boolean? = null
    private var lastBusy: Boolean? = null
    private var lastTurboEnabled: Boolean? = null
    private var lastStartMs = 0L

    private lateinit var gridScroll: ScrollView
    private lateinit var gridRows: LinearLayout
    private lateinit var detailCard: LinearLayout
    private lateinit var cardIdleBg: GradientDrawable
    private lateinit var cardEditBg: GradientDrawable
    private lateinit var detailBadge: FrameLayout
    private lateinit var detailIcon: Icon
    private lateinit var rinseBtn: LinearLayout
    private lateinit var detailName: TextView
    private lateinit var detailDesc: TextView
    private lateinit var durRow: LinearLayout
    private lateinit var minusBtn: LinearLayout
    private lateinit var plusBtn: LinearLayout
    private lateinit var minusIcon: Icon
    private lateinit var plusIcon: Icon
    private lateinit var detailValue: TextView
    private lateinit var detailUnit: TextView
    private lateinit var tempRow: LinearLayout
    private lateinit var tempMinusBtn: LinearLayout
    private lateinit var tempPlusBtn: LinearLayout
    private lateinit var detailTemp: TextView
    private lateinit var startBtn: LinearLayout
    private lateinit var turbo: HoldButton

    companion object {
        private const val COLS = 3
        private const val TILE_GAP = 12
        /** Hauteur commune d'une ligne de tuiles : 3 lignes entières + la moitié de la 4ᵉ en aperçu estompé en bas. */
        private const val ROW_HEIGHT = 114
        private const val ROW_GAP = 10
        private const val BADGE_RADIUS = 22f
        private const val DETAIL_WIDTH = 360

        private const val TILE_IDLE = 0
        private const val TILE_FOCUSED = 1
        private const val TILE_SELECTED = 2

        /** Programmes de l'écran, dans son ordre, pour le robot choisi (Réglages › Cuisson). */
        private val ORDER = listOf(
            Feature.KNEAD, Feature.STEAM, Feature.TOAST, Feature.YOGURT, Feature.CLEANING, Feature.MIXER,
            Feature.SMOOTHIE, Feature.EGGS, Feature.SOUS_VIDE, Feature.SLOW_COOK, Feature.FERMENT, Feature.RICE,
            Feature.KETTLE, Feature.PREWASH, Feature.LONG_CLEAN,
        )

        fun features(): List<Feature> = ORDER.filter { RobotProfiles.active.capabilities.has(it) }

        private fun formatValue(s: Int): String = when {
            s < 60 -> s.toString()
            s >= 3600 -> twoPart(s / 3600, s / 60 % 60)
            s % 60 == 0 -> (s / 60).toString()
            else -> twoPart(s / 60, s % 60)
        }

        private fun twoPart(hi: Int, lo: Int): String = if (lo < 10) "$hi:0$lo" else "$hi:$lo"

        private fun formatUnit(s: Int): String = if (s < 60) "s" else if (s >= 3600) "h" else "min"
    }

    override fun build(): View {
        val root = Ui.horizontal(c, Gravity.TOP)
        root.setPadding(Ui.u(24), Ui.u(6), Ui.u(24), Ui.u(14))

        // Colonne de gauche : quadrillage commun à 3 colonnes (icône + titre), et la barre Turbo dessous.
        val left = Ui.vertical(c)
        val rowCount = (progs.size + COLS - 1) / COLS
        val rows = Ui.vertical(c)
        gridRows = rows

        for (r in 0 until rowCount) {
            val row = Ui.horizontal(c)
            for (col in 0 until COLS) {
                val idx = r * COLS + col
                val lp = LinearLayout.LayoutParams(0, Ui.MATCH, 1f).apply {
                    if (col < COLS - 1) rightMargin = Ui.u(TILE_GAP)
                }
                row.addView(if (idx < progs.size) makeTile(idx, progs[idx]) else View(c), lp)
            }
            rows.addView(row, Ui.lp(Ui.MATCH, Ui.u(ROW_HEIGHT), b = if (r < rowCount - 1) ROW_GAP else 0))
        }

        gridScroll = ScrollView(c).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            // Quand il y a plus de 3 lignes, la 4ᵉ s'estompe en bas : on voit d'emblée qu'il reste des programmes.
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(Ui.u(36))
            addView(rows, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
            addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ ->
                if (b > t && !initialScrollDone) {
                    initialScrollDone = true
                    if (selected >= COLS) revealTile(selected)
                }
            }
        }
        left.addView(gridScroll, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))

        val bottom = Ui.horizontal(c)
        bottom.addView(
            Ui.text(c, tr("Turbo : impulsions à vitesse maximale, sans chauffe, 3 s maximum par appui."), 14.5f, Ui.TEXT2).apply {
                setLineSpacing(0f, 1.10f)
            },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(14) },
        )
        turbo = HoldButton(c, tr("Maintenir pour Turbo"), onDown = {
            a.turboDown(app.toque.core.machine.Accessory.BLADE)
        }, onUp = { a.machine.turboUp() })
        bottom.addView(turbo, Ui.lp(Ui.WRAP, Ui.u(64)))
        left.addView(bottom, Ui.lp(Ui.MATCH, Ui.WRAP, t = 12))
        root.addView(left, LinearLayout.LayoutParams(0, Ui.MATCH, 1f).apply { rightMargin = Ui.u(20) })

        // Colonne de droite : carte détaillée du programme choisi (sa description reste toujours visible).
        cardIdleBg = Ui.round(Ui.SURFACE, 26f, Ui.STROKE, 1f)
        cardEditBg = Ui.round(Ui.SURFACE2, 26f, Ui.ACCENT_INK, 2.5f)
        val card = Ui.vertical(c).apply { setPadding(Ui.u(22), Ui.u(20), Ui.u(22), Ui.u(20)) }
        detailCard = card

        val head = Ui.horizontal(c, Gravity.CENTER_VERTICAL)
        detailBadge = FrameLayout(c).apply { background = Ui.round(Ui.ACCENT_DIM, 27f) }
        detailIcon = Icon(c, progs[selected].icon, Ui.ACCENT_INK)
        detailBadge.addView(detailIcon, Ui.flp(Ui.u(30), Ui.u(30), Gravity.CENTER))
        head.addView(detailBadge, LinearLayout.LayoutParams(Ui.u(54), Ui.u(54)))
        head.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f))
        rinseBtn = Ui.button(c, tr("Recette Lidl"), Ui.Style.GHOST, height = 42, textSize = 15f) {
            rinseId?.let { r -> a.app.recipes.get(r)?.let { a.push(RecipeScreen(a, it)) } }
        }.apply { setPadding(Ui.u(14), 0, Ui.u(14), 0) }
        head.addView(rinseBtn, Ui.lp(Ui.WRAP, Ui.WRAP, l = 8))
        card.addView(head, Ui.lp())

        detailName = Ui.fitText(c, 27f, 19f, Ui.TEXT, Ui.MEDIUM)
        card.addView(detailName, Ui.lp(t = 12))
        detailDesc = Ui.text(c, "", 16f, Ui.TEXT2).apply { setLineSpacing(0f, 1.15f) }
        card.addView(detailDesc, Ui.lp(t = 8))
        card.addView(Ui.spacer(c, weight = 1f), LinearLayout.LayoutParams(1, 0, 1f))

        durRow = Ui.horizontal(c)
        minusBtn = stepButton(56, Icon.Kind.MINUS, { progs[selected].max > progs[selected].min }) { bump(progs[selected], -1) }
        minusIcon = minusBtn.getChildAt(0) as Icon
        durRow.addView(minusBtn, Ui.lp(Ui.u(56), Ui.WRAP))
        val gauge = Ui.vertical(c, Gravity.CENTER_HORIZONTAL)
        detailValue = Ui.fitText(c, 40f, 24f, Ui.TEXT, Ui.LIGHT).apply { gravity = Gravity.CENTER }
        gauge.addView(detailValue, Ui.lp(Ui.MATCH, Ui.WRAP))
        detailUnit = Ui.text(c, "", 14.5f, Ui.TEXT2).apply { gravity = Gravity.CENTER }
        gauge.addView(detailUnit, Ui.lp(Ui.MATCH, Ui.WRAP, t = 1))
        durRow.addView(gauge, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        plusBtn = stepButton(56, Icon.Kind.PLUS, { progs[selected].max > progs[selected].min }) { bump(progs[selected], 1) }
        plusIcon = plusBtn.getChildAt(0) as Icon
        durRow.addView(plusBtn, Ui.lp(Ui.u(56), Ui.WRAP))
        card.addView(durRow, Ui.lp(t = 10))

        // Température exacte (sous-vide, mijoter, fermenter sur le Smart).
        tempRow = Ui.horizontal(c, Gravity.CENTER_VERTICAL)
        tempMinusBtn = stepButton(46, Icon.Kind.MINUS, { progs[selected].maxC > progs[selected].minC }, pad = 0) { bumpTemp(progs[selected], -1) }
        tempRow.addView(tempMinusBtn, Ui.lp(Ui.u(46), Ui.WRAP))
        detailTemp = Ui.text(c, "", 20f, Ui.TEXT).apply { gravity = Gravity.CENTER }
        tempRow.addView(detailTemp, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        tempPlusBtn = stepButton(46, Icon.Kind.PLUS, { progs[selected].maxC > progs[selected].minC }, pad = 0) { bumpTemp(progs[selected], 1) }
        tempRow.addView(tempPlusBtn, Ui.lp(Ui.u(46), Ui.WRAP))
        card.addView(tempRow, Ui.lp(t = 8))

        startBtn = Ui.button(c, tr("Démarrer"), Ui.Style.PRIMARY, Icon.Kind.PLAY, height = 68, textSize = 21f) {
            val p = progs[selected]
            a.startJob(p.make(p.seconds * 1000L, p.celsius))
        }
        card.addView(startBtn, Ui.lp(Ui.MATCH, Ui.WRAP, t = 14))
        root.addView(card, LinearLayout.LayoutParams(Ui.u(DETAIL_WIDTH), Ui.MATCH))

        refresh()
        return root
    }

    private fun makeTile(idx: Int, p: Prog): LinearLayout = Ui.vertical(c, Gravity.CENTER).apply {
        setPadding(Ui.u(8), Ui.u(6), Ui.u(8), Ui.u(6))
        val badge = FrameLayout(c)
        val icon = Icon(c, p.icon, Ui.ACCENT_INK)
        badge.addView(icon, Ui.flp(Ui.u(24), Ui.u(24), Gravity.CENTER))
        addView(badge, LinearLayout.LayoutParams(Ui.u(42), Ui.u(42)))
        addView(Ui.text(c, p.name, 16f, Ui.TEXT, Ui.MEDIUM).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.06f)
        }, Ui.lp(Ui.MATCH, Ui.WRAP, t = 6))
        isClickable = true
        isFocusable = true
        setOnClickListener {
            if (selected != idx || editing) {
                selected = idx
                focusedIndex = idx
                editing = false
                revealTile(idx)
                refresh()
            }
        }
        p.tile = this
        p.tileBadge = badge
        p.tileIcon = icon
    }

    private fun stepButton(size: Int, icon: Icon.Kind, canRepeat: () -> Boolean, pad: Int = -1, onStep: () -> Unit): LinearLayout =
        Ui.button(c, "", Ui.Style.SECONDARY, icon, height = size) {
            editing = true
            onStep()
        }.apply {
            if (pad >= 0) setPadding(pad, pad, pad, pad)
            ValueCard.repeatOnHold(this, canRepeat, onStep)
        }

    /** Amène la ligne de la tuile [index] en entier dans le quadrillage vertical. */
    private fun revealTile(index: Int) {
        if (index !in progs.indices || gridScroll.height <= 0) return
        val rowView = gridRows.getChildAt(index / COLS) ?: return
        val pad = Ui.u(8)
        val minY = (rowView.top - pad).coerceAtLeast(0)
        val maxY = (rowView.bottom + pad - gridScroll.height).coerceAtLeast(0)
        val cur = gridScroll.scrollY
        val maxScroll = (gridRows.height - gridScroll.height).coerceAtLeast(0)
        val target = when {
            cur > minY -> minY
            cur < maxY -> maxY
            else -> cur
        }.coerceIn(0, maxScroll)
        if (target != cur) gridScroll.scrollTo(0, target)
    }

    /**
     * La barre machine du bas prend de la hauteur : la carte de droite resserre ses marges tout en gardant
     * la description du programme affichée en entier.
     */
    private fun setCompact(on: Boolean) {
        if (on == compact) return
        compact = on
        val cardVPad = Ui.u(if (on) 10 else 20)
        detailCard.setPadding(Ui.u(22), cardVPad, Ui.u(22), cardVPad)
        val badgeSize = Ui.u(if (on) 38 else 54)
        val iconSize = Ui.u(if (on) 22 else 30)
        detailBadge.background = Ui.round(Ui.ACCENT_DIM, if (on) 19f else 27f)
        detailBadge.layoutParams = (detailBadge.layoutParams as LinearLayout.LayoutParams).apply {
            width = badgeSize
            height = badgeSize
        }
        detailIcon.layoutParams = (detailIcon.layoutParams as FrameLayout.LayoutParams).apply {
            width = iconSize
            height = iconSize
        }
        rinseBtn.minimumHeight = Ui.u(if (on) 38 else 42)
        (detailName.layoutParams as LinearLayout.LayoutParams).topMargin = Ui.u(if (on) 5 else 12)
        detailDesc.setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.uf(if (on) 14f else 16f))
        detailDesc.setLineSpacing(0f, if (on) 1.06f else 1.15f)
        (detailDesc.layoutParams as LinearLayout.LayoutParams).topMargin = Ui.u(if (on) 4 else 8)
        val durBtnH = Ui.u(if (on) 48 else 56)
        minusBtn.minimumHeight = durBtnH
        plusBtn.minimumHeight = durBtnH
        (durRow.layoutParams as LinearLayout.LayoutParams).topMargin = Ui.u(if (on) 5 else 10)
        val tempBtnH = Ui.u(if (on) 40 else 46)
        tempMinusBtn.minimumHeight = tempBtnH
        tempPlusBtn.minimumHeight = tempBtnH
        (tempRow.layoutParams as LinearLayout.LayoutParams).topMargin = Ui.u(if (on) 4 else 8)
        startBtn.minimumHeight = Ui.u(if (on) 66 else 68)
        (startBtn.layoutParams as LinearLayout.LayoutParams).topMargin = Ui.u(if (on) 6 else 14)
        detailCard.requestLayout()
    }

    private fun bump(p: Prog, dir: Int) {
        if (p.max <= p.min) return
        val next = (p.seconds + dir * p.step).coerceIn(p.min, p.max)
        if (next != p.seconds || editing != shownEditing) {
            p.seconds = next
            refresh()
        }
    }

    private fun bumpTemp(p: Prog, dir: Int) {
        if (p.maxC <= p.minC) return
        val next = (p.celsius + dir).coerceIn(p.minC, p.maxC)
        if (next != p.celsius || editing != shownEditing) {
            p.celsius = next
            refresh()
        }
    }

    private fun refresh() {
        // Seules les tuiles dont l'état a réellement changé recalculent leur fond (0 lors d'un appui sur − / +, 2 lors d'un changement de tuile).
        for (i in progs.indices) {
            val p = progs[i]
            val state = when (i) {
                selected -> TILE_SELECTED
                focusedIndex -> TILE_FOCUSED
                else -> TILE_IDLE
            }
            if (state != p.tileState) {
                p.tileState = state
                val isSel = state == TILE_SELECTED
                val strokeCol = when (state) {
                    TILE_SELECTED -> Ui.ACCENT_INK
                    TILE_FOCUSED -> Ui.TEXT3
                    else -> Ui.STROKE
                }
                val strokeW = if (state == TILE_IDLE) 1f else 2.5f
                p.tile.background = Ui.pressable(Ui.round(if (isSel) Ui.SURFACE2 else Ui.SURFACE, 22f, strokeCol, strokeW), 22f)
                p.tile.isSelected = isSel
                p.tileBadge.background = Ui.round(if (isSel) Ui.ACCENT else Ui.ACCENT_DIM, BADGE_RADIUS)
                p.tileIcon.color = if (isSel) Ui.ON_ACCENT else Ui.ACCENT_INK
            }
        }

        val p = progs[selected]
        if (selected != shownSelected) {
            shownSelected = selected
            detailIcon.set(p.icon)
            val rinseVis = if (selected == cleaning && rinseId != null) View.VISIBLE else View.GONE
            if (rinseBtn.visibility != rinseVis) rinseBtn.visibility = rinseVis
            Ui.setText(detailName, p.name)
            Ui.setText(detailDesc, p.text)
            val adjustableDur = p.max > p.min
            Ui.setButtonEnabled(minusBtn, adjustableDur)
            Ui.setButtonEnabled(plusBtn, adjustableDur)
            val tempVis = if (p.maxC > p.minC) View.VISIBLE else View.GONE
            if (tempRow.visibility != tempVis) tempRow.visibility = tempVis
        }

        val s = p.seconds
        Ui.setText(detailValue, formatValue(s))
        Ui.setText(detailUnit, formatUnit(s))
        if (p.maxC > p.minC) Ui.setText(detailTemp, "${p.celsius} °C")

        if (editing != shownEditing) {
            shownEditing = editing
            detailCard.background = if (editing) cardEditBg else cardIdleBg
            detailValue.setTextColor(if (editing) Ui.ACCENT_INK else Ui.TEXT)
            detailUnit.setTextColor(if (editing) Ui.ACCENT_INK else Ui.TEXT2)
            val btnFg = if (editing) Ui.ACCENT_INK else Ui.TEXT
            minusIcon.color = btnFg
            plusIcon.color = btnFg
        }
    }

    override fun onSnapshot(s: Snapshot) {
        setCompact(MachineBar.shownFor(s))
        if (s.busy != lastBusy) {
            lastBusy = s.busy
            Ui.setButtonEnabled(startBtn, !s.busy)
        }
        val turboEn = !s.busy || s.turboActive
        if (turboEn != lastTurboEnabled) {
            lastTurboEnabled = turboEn
            turbo.isEnabled = turboEn
            turbo.alpha = if (turboEn) 1f else 0.35f
        }
    }

    override fun onKnob(delta: Int): Boolean {
        if (editing) {
            bump(progs[selected], delta)
        } else {
            val next = (focusedIndex + delta).coerceIn(0, progs.size - 1)
            if (next != focusedIndex) {
                focusedIndex = next
                selected = next
                revealTile(next)
                refresh()
            }
        }
        return true
    }

    private fun launchSelected() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastStartMs < 600L) return
        lastStartMs = now
        editing = false
        val p = progs[selected]
        revealTile(selected)
        a.startJob(p.make(p.seconds * 1000L, p.celsius))
        refresh()
    }

    override fun onKnobPress(): Boolean {
        val s = a.snapshot
        if (s.busy) {
            a.machine.pause { a.refusal(it) }
            editing = false
            refresh()
            return true
        }
        if (editing) {
            launchSelected()
        } else {
            selected = focusedIndex
            if (progs[selected].max > progs[selected].min) {
                editing = true
                revealTile(selected)
                refresh()
            } else {
                // Durée fixe (Prélaver, Nettoyage long) : rien à régler, l'appui lance directement.
                launchSelected()
            }
        }
        return true
    }

    fun onKnobDoubleClick(): Boolean {
        if (!a.snapshot.busy) {
            selected = focusedIndex
            launchSelected()
            return true
        }
        return false
    }

    fun onKnobLongPress(): Boolean {
        if (editing) {
            editing = false
            refresh()
            return true
        }
        a.back()
        return true
    }
}
