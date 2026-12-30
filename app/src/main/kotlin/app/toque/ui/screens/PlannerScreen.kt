package app.toque.ui.screens

import android.content.Context
import android.graphics.Outline
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.core.i18n.tr
import app.toque.core.plan.MealPlan
import app.toque.core.plan.PlannedMeal
import app.toque.core.recipes.Portions
import app.toque.ui.Icon
import app.toque.ui.ImageLoader
import app.toque.ui.KnobFocus
import app.toque.ui.MainActivity
import app.toque.ui.PlanCard
import app.toque.ui.PlanText
import app.toque.ui.Screen
import app.toque.ui.SideRail
import app.toque.ui.TouchWatch
import app.toque.ui.Ui
import app.toque.ui.WallClock

/**
 * Planning de la semaine : sept colonnes, une par jour, avec les recettes prévues (plusieurs par
 * jour, sans créneau de repas). Toucher une recette ouvre sa fiche, la toucher longuement permet de
 * la déplacer ou de la retirer ; « + » en ajoute une. Un bouton met dans la liste de courses les
 * ingrédients de ce qui reste à cuisiner dans la semaine. Rien ici ne lance une cuisson.
 */
class PlannerScreen(a: MainActivity) : Screen(a) {
    override val title = tr("Planning")
    override val railItem get() = SideRail.Item.WEEK

    private val store get() = a.app.plan
    /** Premier jour de la semaine affichée. */
    private var first = store.weekStart()
    private lateinit var rangeText: TextView
    private lateinit var previous: View
    private lateinit var next: View
    private lateinit var toList: View
    private lateinit var grid: WeekGrid
    private lateinit var notice: TextView
    /** La ligne qui dit l'appui long, la hauteur qu'elle prend, et si la semaine affichée en a l'usage. */
    private lateinit var hint: View
    private var hintSpace = 0
    private var hintWanted = false
    /** Rail layout: the height (px) the days have, the help line included; 0 before the first layout. */
    private var laneRoom = 0
    /** Rail layout: how the recipes of each day were drawn (see [cellSpec]). */
    private var drawn: List<CellSpec> = emptyList()
    /** Ce que la molette parcourt : les recettes et les « + », colonne après colonne. */
    private var targets: List<View> = emptyList()
    private val knob by lazy { KnobFocus(view, CellsKnob()) }
    private var unsub: (() -> Unit)? = null
    /** Tant que l'heure n'est pas réglée, on regarde de nouveau un peu plus tard : le planning s'affiche de lui-même. */
    private val recheck = object : Runnable {
        override fun run() {
            if (WallClock.known) render() else view.postDelayed(this, WallClock.UNKNOWN_TICK_MS)
        }
    }

    override fun build(): View {
        val root = Ui.vertical(c)
        root.setPadding(Ui.u(24), Ui.u(6), Ui.u(24), Ui.u(18))

        val head = Ui.horizontal(c)
        previous = roundButton(Icon.Kind.BACK, tr("Semaine précédente")) { show(first - 7) }
        head.addView(previous)
        rangeText = Ui.text(c, "", 20f, Ui.TEXT, Ui.MEDIUM).apply { gravity = Gravity.CENTER; minWidth = Ui.u(220) }
        head.addView(rangeText, Ui.lp(Ui.WRAP, Ui.WRAP, l = 6, r = 6))
        next = roundButton(Icon.Kind.CHEVRON, tr("Semaine suivante")) { show(first + 7) }
        head.addView(next)
        head.addView(Ui.spacer(c, weight = 1f), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(Ui.button(c, tr("Liste de courses"), Ui.Style.SECONDARY, Icon.Kind.CART, height = 52, textSize = 17f) {
            a.push(ShoppingScreen(a))
        })
        toList = Ui.button(c, tr("Ajouter la semaine"), Ui.Style.PRIMARY, Icon.Kind.PLUS, height = 52, textSize = 17f) { addWeek() }
        toList.contentDescription = tr("Ajouter la semaine à la liste de courses")
        head.addView(toList, Ui.lp(Ui.WRAP, Ui.WRAP, l = 12))
        root.addView(head)

        grid = WeekGrid(c) { placeHint() }
        root.addView(grid, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f).apply { topMargin = Ui.u(12) })
        // Heure pas encore réglée (coupure de courant) : on ne sait pas quel jour on est.
        notice = Ui.text(c, tr("L'heure du robot n'est pas encore réglée : le planning s'affiche dès qu'elle l'est."), 19f, Ui.TEXT2)
        notice.gravity = Gravity.CENTER
        notice.visibility = View.GONE
        root.addView(notice, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        // Rien à l'écran ne dit qu'une recette prévue se déplace ou se retire : une ligne le dit, tant que la
        // semaine en porte une et que les colonnes gardent toute leur hauteur (voir placeHint).
        val line = Ui.horizontal(c, Gravity.CENTER_VERTICAL)
        line.addView(Icon(c, Icon.Kind.INFO, Ui.TEXT3), LinearLayout.LayoutParams(Ui.u(16), Ui.u(16)).apply { rightMargin = Ui.u(8) })
        line.addView(Ui.ellipsize(Ui.text(c, tr("Appui long sur une recette : la déplacer, changer le nombre de personnes ou la retirer."), 15f, Ui.TEXT3)))
        line.visibility = View.GONE
        line.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        hintSpace = line.measuredHeight + Ui.u(HINT_GAP)
        hint = line
        root.addView(line, Ui.lp(t = HINT_GAP))

        // Un toucher de l'écran efface le cadre de la molette.
        val watch = TouchWatch(c) { knob.hide() }
        watch.addView(root, Ui.flp())
        return watch
    }

    private fun roundButton(icon: Icon.Kind, label: String, onClick: () -> Unit): View {
        val b = FrameLayout(c)
        b.addView(Icon(c, icon, Ui.TEXT), Ui.flp(Ui.u(22), Ui.u(22), Gravity.CENTER))
        b.background = Ui.pressable(Ui.round(Ui.SURFACE2, 26f, Ui.STROKE, 1f), 26f)
        b.contentDescription = label
        b.isClickable = true
        b.setOnClickListener { onClick() }
        b.layoutParams = LinearLayout.LayoutParams(Ui.u(52), Ui.u(52))
        return b
    }

    private fun show(week: Int) {
        val today = store.weekStart()
        first = week.coerceIn(today - 7 * WEEKS_BACK, today + 7 * WEEKS_AHEAD)
        knob.reset()
        render()
    }

    override fun onShow() {
        render()
        unsub = store.listen { render() }
        view.removeCallbacks(recheck)
        if (!WallClock.known) view.postDelayed(recheck, WallClock.UNKNOWN_TICK_MS)
    }

    override fun onHide() {
        knob.reset()
        unsub?.invoke()
        unsub = null
        view.removeCallbacks(recheck)
    }

    private fun render() {
        val known = WallClock.known
        notice.visibility = if (known) View.GONE else View.VISIBLE
        grid.visibility = if (known) View.VISIBLE else View.GONE
        for (v in listOf(previous, next, toList)) Ui.setButtonEnabled(v, known)
        if (!known) {
            rangeText.text = ""
            targets = emptyList()
            hintWanted = false
            hint.visibility = View.GONE
            return
        }
        val today = store.today
        val thisWeek = store.weekStart()
        rangeText.text = PlanText.week(first)
        Ui.setButtonEnabled(previous, first > thisWeek - 7 * WEEKS_BACK)
        Ui.setButtonEnabled(next, first < thisWeek + 7 * WEEKS_AHEAD)
        val plan = store.plan
        Ui.setButtonEnabled(toList, plan.week(first).any { !it.cooked && it.day >= today && !store.shopping.has(it.ref) })
        hintWanted = plan.week(first).isNotEmpty()
        if (!hintWanted) hint.visibility = View.GONE
        grid.removeAllViews()
        val made = ArrayList<View>()
        val repo = a.app.recipes
        // Rail layout: each day is a lane of the full height, and its "+" sits at the lane's foot, so
        // the seven of them line up whatever each day holds.
        val lanes = Ui.rail
        val specs = (0 until 7).map { if (lanes) cellSpec(plan.on(first + it).size) else CellSpec(0, 2, true) }
        drawn = specs
        for (i in 0 until 7) {
            val day = first + i
            val spec = specs[i]
            val col = Ui.vertical(c)
            val isToday = day == today
            if (lanes) {
                col.background = if (isToday) Ui.round(Ui.SURFACE, 14f, Ui.ACCENT_INK, 1.5f) else Ui.round(Ui.SURFACE2, 14f, Ui.STROKE, 1f)
                col.setPadding(Ui.u(4), Ui.u(8), Ui.u(4), Ui.u(5))
            }
            val name = Ui.text(c, PlanText.day(day), 16f, if (isToday) Ui.ACCENT_INK else Ui.TEXT2, Ui.MEDIUM).apply { setSingleLine() }
            col.addView(name, Ui.lp(l = 4, b = 6))
            val meals = plan.on(day)
            for (m in meals) {
                val missing = repo.loaded && repo.index.entry(m.recipeId) == null
                val cell = if (spec.photo > 0) photoCell(m, missing, spec) else mealCell(m, missing, isToday)
                col.addView(cell, Ui.lp(b = 6))
                made += cell
            }
            if (lanes) col.addView(Ui.spacer(c, weight = 1f), LinearLayout.LayoutParams(1, 0, 1f))
            if (meals.size < MealPlan.MAX_PER_DAY) {
                val plus = FrameLayout(c)
                plus.addView(Icon(c, Icon.Kind.PLUS, if (lanes) Ui.TEXT2 else Ui.TEXT3), Ui.flp(Ui.u(20), Ui.u(20), Gravity.CENTER))
                plus.background = if (lanes) Ui.pressable(Ui.round(0, 10f, Ui.OUTLINE, 1.5f), 10f)
                else Ui.pressable(Ui.round(0, 16f, Ui.STROKE, 1.5f), 16f)
                plus.contentDescription = tr("Ajouter une recette : %s", PlanText.day(day))
                plus.isClickable = true
                plus.setOnClickListener { a.push(RecipesScreen(a, planDay = day)) }
                col.addView(plus, LinearLayout.LayoutParams(Ui.MATCH, Ui.u(if (lanes) LANE_PLUS else if (meals.isEmpty()) 84 else 48)))
                made += plus
            }
            grid.addView(col, LinearLayout.LayoutParams(0, if (lanes) Ui.MATCH else Ui.WRAP, 1f).apply { if (i > 0) leftMargin = Ui.u(8) })
        }
        targets = made
        if (knob.shown) {
            if (knob.index in targets.indices) knob.turn(0) else knob.reset()
        }
    }

    /**
     * La ligne d'aide se montre quand la semaine porte une recette et que la colonne la plus haute garde
     * toute sa hauteur avec elle : un jour plein au-dessus de la barre de cuisson a besoin de toute la place,
     * et la ligne la lui laisse. La grille appelle ici, une fois mise en page, quand sa hauteur ou celle
     * que demandent ses colonnes change.
     */
    private fun placeHint() {
        val shown = hint.visibility == View.VISIBLE
        val room = grid.height + if (shown) hintSpace else 0
        // Rail layout: the photos are sized for this height. It is known after the first layout and
        // changes with the cooking bar: the week is drawn again when that changes a day.
        if (Ui.rail && grid.height > 0 && room != laneRoom) {
            laneRoom = room
            if (WallClock.known && drawn.size == 7) {
                val plan = store.plan
                if ((0 until 7).map { cellSpec(plan.on(first + it).size) } != drawn) render()
            }
        }
        val show = hintWanted && grid.height > 0 && grid.need + hintSpace <= room
        if (show != shown) hint.visibility = if (show) View.VISIBLE else View.GONE
    }

    /** Rail layout: how a planned recipe is drawn. [photo]: height of its photo, 0 for none. */
    private data class CellSpec(val photo: Int, val titleLines: Int, val sub: Boolean)

    /**
     * Rail layout: what a day with [count] recipes leaves each of them decides how they are drawn: the
     * photo as high as it can be, then a title on one line instead of two, then no line under it, and
     * with too little room no photo at all.
     */
    private fun cellSpec(count: Int): CellSpec {
        if (count <= 0) return CellSpec(PHOTO_MAX, 2, true)
        // The help line shows whenever the days leave it room: they are drawn for the height it leaves them.
        val room = ((if (laneRoom > 0) laneRoom else Ui.u(LANE_ROOM)) - hintSpace) / Ui.scale
        val plus = if (count < MealPlan.MAX_PER_DAY) LANE_PLUS else 0
        val per = ((room - LANE_OWN - plus) / count).toInt() - CELL_GAP
        return when {
            per >= TEXT_FULL + PHOTO_MIN -> CellSpec(minOf(PHOTO_MAX, per - TEXT_FULL), 2, true)
            per >= TEXT_SHORT + PHOTO_MIN -> CellSpec(minOf(PHOTO_MAX, per - TEXT_SHORT), 1, true)
            per >= TEXT_TITLE + PHOTO_MIN -> CellSpec(minOf(PHOTO_MAX, per - TEXT_TITLE), 1, false)
            else -> CellSpec(0, 2, true)
        }
    }

    /** Rail layout: a planned recipe as a small card, its photo above its title. Same touches as [mealCell]. */
    private fun photoCell(m: PlannedMeal, missing: Boolean, spec: CellSpec): View {
        val cell = Ui.vertical(c)
        val faded = missing || m.cooked
        // Today is told by its lane: the cards are the same on every day.
        cell.background = Ui.pressable(Ui.softSurface(12f), 12f)
        // The lifted tile keeps its shadow inside the view: the photo and the texts stay on its face.
        cell.setPadding(Ui.u(Ui.SOFT_SIDE), 0, Ui.u(Ui.SOFT_SIDE), Ui.u(7 + Ui.SOFT_BELOW))
        val box = FrameLayout(c)
        box.background = Ui.gradient(Ui.placeholderColors(m.title), 0f)
        box.addView(Ui.text(c, Ui.initials(m.title), 22f, 0x66FFFFFF, Ui.THIN), Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.CENTER))
        val image = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        box.addView(image, Ui.flp())
        // Round at the top only, like the tile it sits on.
        box.clipToOutline = true
        box.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height + Ui.u(12), Ui.uf(12f))
        }
        if (faded) box.alpha = 0.5f
        val repo = a.app.recipes
        val file = if (repo.loaded) repo.index.entry(m.recipeId)?.let { repo.imageFile(it.image) } else null
        ImageLoader.load(image, file, Ui.u(PHOTO_LOAD))
        cell.addView(box, LinearLayout.LayoutParams(Ui.MATCH, Ui.u(spec.photo)))
        cell.addView(Ui.ellipsize(Ui.text(c, m.title, 15f, if (faded) Ui.TEXT3 else Ui.TEXT, Ui.MEDIUM).apply { setLineSpacing(0f, 1.05f) }, spec.titleLines),
            Ui.lp(l = 7, t = 6, r = 5))
        val line = when {
            missing -> tr("Recette introuvable")
            m.cooked -> tr("Cuisinée")
            m.servings > 0 -> Portions.label(m.servings, m.unit)
            else -> ""
        }
        if (spec.sub && line.isNotEmpty()) {
            val sub = Ui.horizontal(c)
            if (m.cooked) sub.addView(Icon(c, Icon.Kind.CHECK, Ui.OK), LinearLayout.LayoutParams(Ui.u(15), Ui.u(15)).apply { rightMargin = Ui.u(4) })
            sub.addView(Ui.ellipsize(Ui.text(c, line, 13f, if (missing) Ui.WARN else Ui.TEXT2)))
            cell.addView(sub, Ui.lp(l = 7, t = 3, r = 5))
        }
        cell.contentDescription = m.title
        cell.isClickable = true
        cell.setOnClickListener { PlanCard.open(a, m) }
        cell.isLongClickable = true
        cell.setOnLongClickListener {
            PlanCard.edit(a, m, first)
            true
        }
        cell.tag = m
        return cell
    }

    /** Une recette prévue : son titre, et dessous le nombre de personnes, ou « Cuisinée ». */
    private fun mealCell(m: PlannedMeal, missing: Boolean, today: Boolean): View {
        val cell = Ui.vertical(c)
        cell.setPadding(Ui.u(10), Ui.u(8), Ui.u(8), Ui.u(8))
        val lit = today && !m.cooked && !missing
        cell.background = if (Ui.rail && !lit) Ui.pressable(Ui.softSurface(12f), 12f).also {
            // The lifted tile keeps its shadow inside the view: the text clears it.
            cell.setPadding(Ui.u(7 + Ui.SOFT_SIDE), Ui.u(7), Ui.u(5 + Ui.SOFT_SIDE), Ui.u(7 + Ui.SOFT_BELOW))
        } else Ui.pressable(if (lit) Ui.round(Ui.ACCENT_DIM, 16f) else Ui.round(Ui.SURFACE, 16f, Ui.STROKE, 1f), 16f)
        val faded = missing || m.cooked
        cell.addView(Ui.ellipsize(Ui.text(c, m.title, 15f, if (faded) Ui.TEXT3 else Ui.TEXT, Ui.MEDIUM).apply { setLineSpacing(0f, 1.05f) }, 2))
        val sub = Ui.horizontal(c)
        val line = when {
            missing -> tr("Recette introuvable")
            m.cooked -> tr("Cuisinée")
            m.servings > 0 -> Portions.label(m.servings, m.unit)
            else -> ""
        }
        if (m.cooked) sub.addView(Icon(c, Icon.Kind.CHECK, Ui.OK), LinearLayout.LayoutParams(Ui.u(15), Ui.u(15)).apply { rightMargin = Ui.u(4) })
        sub.addView(Ui.ellipsize(Ui.text(c, line, 13f, if (missing) Ui.WARN else Ui.TEXT2)))
        if (line.isNotEmpty()) cell.addView(sub, Ui.lp(t = 3))
        cell.contentDescription = m.title
        cell.isClickable = true
        cell.setOnClickListener { PlanCard.open(a, m) }
        cell.isLongClickable = true
        cell.setOnLongClickListener {
            PlanCard.edit(a, m, first)
            true
        }
        cell.tag = m
        return cell
    }

    private fun addWeek() {
        val n = store.addWeek(first)
        when (n) {
            0 -> a.toast(tr("Rien à ajouter à la liste de courses"))
            1 -> a.toast(tr("1 recette ajoutée à la liste de courses"))
            else -> a.toast(tr("%d recettes ajoutées à la liste de courses", n))
        }
    }

    /** La molette : tourner passe d'une case à l'autre, appuyer l'ouvre, appuyer longuement la modifie. */
    private inner class CellsKnob : KnobFocus.Slots {
        override val size: Int get() = targets.size
        override fun start(): Int {
            if (targets.isEmpty()) return -1
            // La première case d'aujourd'hui si la semaine affichée le contient.
            val today = store.today
            val at = targets.indexOfFirst { (it.tag as? PlannedMeal)?.day == today }
            return if (at >= 0) at else 0
        }
        override fun usable(i: Int): Boolean = i in targets.indices
        override fun mark(i: Int, on: Boolean) {
            targets.getOrNull(i)?.let { KnobFocus.frame(it, on, 16f) }
        }
        override fun activate(i: Int) {
            targets.getOrNull(i)?.performClick()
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

    override val wantsKnobLongPress: Boolean get() = true

    override fun onKnobLongPress(): Boolean {
        if (!knob.shown) return false
        val m = targets.getOrNull(knob.index)?.tag as? PlannedMeal ?: return false
        PlanCard.edit(a, m, first)
        return true
    }

    /**
     * Les sept colonnes. Elle sait la hauteur que demande la plus haute ([need]), même quand la place manque
     * et que la dernière case est écrasée, et prévient ([changed], après la mise en page) quand cette hauteur
     * ou la sienne change.
     */
    private class WeekGrid(c: Context, private val changed: () -> Unit) : LinearLayout(c) {
        var need = 0
            private set
        private var told = false
        private val tell = Runnable { told = false; changed() }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.TOP
        }

        private fun later() {
            if (told) return
            told = true
            post(tell)
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            // D'abord sans limite de hauteur, pour savoir ce que demandent les colonnes ; puis dans la place donnée.
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val wanted = measuredHeight
            super.onMeasure(widthSpec, heightSpec)
            if (wanted != need) {
                need = wanted
                later()
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
            super.onSizeChanged(w, h, oldW, oldH)
            if (h != oldH) later()
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(tell)
            told = false
            super.onDetachedFromWindow()
        }
    }

    companion object {
        /** Les repas plus anciens sont oubliés ([MealPlan.KEEP_DAYS]). */
        const val WEEKS_BACK = 4
        const val WEEKS_AHEAD = 12
        /** Espace entre la semaine et la ligne d'aide. */
        private const val HINT_GAP = 8
        /** Rail layout: height of the "+" at the foot of each day. */
        private const val LANE_PLUS = 44
        /** Rail layout: the height of the days when the cooking bar is not shown, assumed before the first layout. */
        private const val LANE_ROOM = 441
        /** Rail layout: what a day keeps of its height for its padding and its name, with a little slack. */
        private const val LANE_OWN = 42
        private const val CELL_GAP = 6
        /** Rail layout: the photo of a planned recipe, between these heights. */
        private const val PHOTO_MAX = 62
        private const val PHOTO_MIN = 40
        private const val PHOTO_LOAD = 130
        /** Rail layout: height of a recipe's card without its photo: title on two lines and a line under it, on one line, alone. */
        private const val TEXT_FULL = 78
        private const val TEXT_SHORT = 59
        private const val TEXT_TITLE = 39
    }
}
