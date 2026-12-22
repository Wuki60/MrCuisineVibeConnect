package app.toque.ui.screens

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.core.i18n.tr
import app.toque.core.plan.MealPlan
import app.toque.core.plan.PlannedMeal
import app.toque.core.recipes.Portions
import app.toque.ui.Icon
import app.toque.ui.KnobFocus
import app.toque.ui.MainActivity
import app.toque.ui.PlanCard
import app.toque.ui.PlanText
import app.toque.ui.Screen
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

    private val store get() = a.app.plan
    /** Premier jour de la semaine affichée. */
    private var first = store.weekStart()
    private lateinit var rangeText: TextView
    private lateinit var previous: View
    private lateinit var next: View
    private lateinit var toList: View
    private lateinit var grid: LinearLayout
    private lateinit var notice: TextView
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

        grid = Ui.horizontal(c, Gravity.TOP)
        root.addView(grid, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f).apply { topMargin = Ui.u(12) })
        // Heure pas encore réglée (coupure de courant) : on ne sait pas quel jour on est.
        notice = Ui.text(c, tr("L'heure du robot n'est pas encore réglée : le planning s'affiche dès qu'elle l'est."), 19f, Ui.TEXT2)
        notice.gravity = Gravity.CENTER
        notice.visibility = View.GONE
        root.addView(notice, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))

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
            return
        }
        val today = store.today
        val thisWeek = store.weekStart()
        rangeText.text = PlanText.week(first)
        Ui.setButtonEnabled(previous, first > thisWeek - 7 * WEEKS_BACK)
        Ui.setButtonEnabled(next, first < thisWeek + 7 * WEEKS_AHEAD)
        val plan = store.plan
        Ui.setButtonEnabled(toList, plan.week(first).any { !it.cooked && it.day >= today && !store.shopping.has(it.ref) })
        grid.removeAllViews()
        val made = ArrayList<View>()
        val repo = a.app.recipes
        for (i in 0 until 7) {
            val day = first + i
            val col = Ui.vertical(c)
            val isToday = day == today
            val name = Ui.text(c, PlanText.day(day), 16f, if (isToday) Ui.ACCENT_INK else Ui.TEXT2, Ui.MEDIUM).apply { setSingleLine() }
            col.addView(name, Ui.lp(l = 4, b = 6))
            val meals = plan.on(day)
            for (m in meals) {
                val missing = repo.loaded && repo.index.entry(m.recipeId) == null
                val cell = mealCell(m, missing, isToday)
                col.addView(cell, Ui.lp(b = 6))
                made += cell
            }
            if (meals.size < MealPlan.MAX_PER_DAY) {
                val plus = FrameLayout(c)
                plus.addView(Icon(c, Icon.Kind.PLUS, Ui.TEXT3), Ui.flp(Ui.u(20), Ui.u(20), Gravity.CENTER))
                plus.background = Ui.pressable(Ui.round(0, 16f, Ui.STROKE, 1.5f), 16f)
                plus.contentDescription = tr("Ajouter une recette : %s", PlanText.day(day))
                plus.isClickable = true
                plus.setOnClickListener { a.push(RecipesScreen(a, planDay = day)) }
                col.addView(plus, LinearLayout.LayoutParams(Ui.MATCH, Ui.u(if (meals.isEmpty()) 84 else 48)))
                made += plus
            }
            grid.addView(col, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { if (i > 0) leftMargin = Ui.u(8) })
        }
        targets = made
        if (knob.shown) {
            if (knob.index in targets.indices) knob.turn(0) else knob.reset()
        }
    }

    /** Une recette prévue : son titre, et dessous le nombre de personnes, ou « Cuisinée ». */
    private fun mealCell(m: PlannedMeal, missing: Boolean, today: Boolean): View {
        val cell = Ui.vertical(c)
        cell.setPadding(Ui.u(10), Ui.u(8), Ui.u(8), Ui.u(8))
        val lit = today && !m.cooked && !missing
        cell.background = Ui.pressable(if (lit) Ui.round(Ui.ACCENT_DIM, 16f) else Ui.round(Ui.SURFACE, 16f, Ui.STROKE, 1f), 16f)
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

    companion object {
        /** Les repas plus anciens sont oubliés ([MealPlan.KEEP_DAYS]). */
        const val WEEKS_BACK = 4
        const val WEEKS_AHEAD = 12
    }
}
