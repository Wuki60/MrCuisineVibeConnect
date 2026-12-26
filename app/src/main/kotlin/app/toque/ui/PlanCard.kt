package app.toque.ui

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.plan.PlanDays
import app.toque.core.plan.PlannedMeal
import app.toque.core.recipes.Portions
import app.toque.core.recipes.Recipe
import app.toque.ui.screens.RecipeScreen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.TimeZone

/** Dates du planning écrites dans la langue de l'interface. */
object PlanText {
    private fun format(pattern: String, day: Int): String =
        SimpleDateFormat(pattern, I18n.locale).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(PlanDays.ms(day)))

    /** « mar. » */
    fun weekday(day: Int): String = format("EEE", day)

    /** « 22 » */
    fun number(day: Int): String = format("d", day)

    /** « mar. 22 » */
    fun day(day: Int): String = format(tr("EEE d"), day)

    /** « 22 déc. – 28 déc. » */
    fun week(first: Int): String = format(tr("d MMM"), first) + " – " + format(tr("d MMM"), first + 6)
}

/**
 * Cartes du planning : poser une recette sur un jour (ou ne prendre que ses ingrédients dans la liste
 * de courses), et changer un repas déjà prévu. Rien ici ne lance une cuisson.
 */
object PlanCard {
    /**
     * « Planifier » une recette. [day] : le jour proposé (le « + » d'une colonne du planning), sinon
     * aujourd'hui et les six jours suivants. [onPlanned] : après « Planifier ».
     *
     * Heure pas encore réglée (coupure de courant) : on ne sait pas quel jour on est, la carte ne
     * propose alors que la liste de courses.
     */
    fun show(a: MainActivity, recipe: Recipe, day: Int? = null, onPlanned: (() -> Unit)? = null) {
        val store = a.app.plan
        val dated = WallClock.known
        val first = if (day != null) store.weekStart(day) else store.today
        val days = (first until first + 7).toList()
        val free = { d: Int -> store.plan.canAdd(d) }
        var selected = (day ?: first).let { want -> if (free(want)) want else days.firstOrNull { it >= want && free(it) } ?: want }
        val base = recipe.servings
        var people = a.app.recipes.adjustmentsOf(recipe.id).servings.takeIf { it > 0 } ?: base

        val card = Ui.card(a, 28f, Ui.SURFACE2)
        card.setPadding(Ui.u(32), Ui.u(24), Ui.u(32), Ui.u(24))
        card.addView(Ui.text(a, tr("Planifier"), 16f, Ui.TEXT2, Ui.MEDIUM))
        card.addView(Ui.ellipsize(Ui.text(a, recipe.title, 24f, Ui.TEXT, Ui.MEDIUM), 2), Ui.lp(t = 2))
        val strip = DayStrip(a, days, store.today, free) { selected = it }
        strip.select(selected)
        if (dated) card.addView(strip.view, Ui.lp(t = 16))
        else card.addView(Ui.text(a, tr("L'heure du robot n'est pas encore réglée : le planning s'affiche dès qu'elle l'est."), 17f, Ui.TEXT2).apply {
            setLineSpacing(0f, 1.1f)
        }, Ui.lp(t = 14))
        if (base > 0) {
            val row = Ui.horizontal(a)
            row.addView(Ui.text(a, tr("Pour"), 17f, Ui.TEXT2), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            row.addView(stepper(a, Portions.range(base), people, recipe.servingUnit) { people = it })
            card.addView(row, Ui.lp(t = 14))
        }

        fun plan() {
            if (!free(selected)) {
                a.toast(tr("Ce jour est déjà plein"), Ui.WARN)
                return
            }
            store.add(selected, recipe, if (base > 0) people else 0)
            a.closeOverlay()
            a.toast(tr("Prévu : %s", day(selected, store.today)))
            onPlanned?.invoke()
        }
        val buttons = Ui.horizontal(a, Gravity.END or Gravity.CENTER_VERTICAL)
        buttons.addView(Ui.button(a, tr("Ajouter aux courses"), Ui.Style.SECONDARY, Icon.Kind.CART, height = 60, textSize = 18f) {
            val added = store.addToList(recipe, if (base > 0) people else 0)
            a.closeOverlay()
            if (added) a.toast(tr("Ajouté à la liste de courses")) else a.toast(tr("Aucun ingrédient à ajouter"), Ui.WARN)
        })
        buttons.addView(Ui.spacer(a, weight = 1f), LinearLayout.LayoutParams(0, 1, 1f))
        if (dated) buttons.addView(Ui.button(a, tr("Planifier"), Ui.Style.PRIMARY, Icon.Kind.CALENDAR, height = 60, textSize = 19f) { plan() })
        card.addView(buttons, Ui.lp(t = 20))
        a.showOverlay(card, 680, spareMachineBar = true)
        // Molette : tourner change de jour, appuyer planifie.
        a.overlayKnob = if (!dated) MainActivity.OverlayKnob({ }, { }) else MainActivity.OverlayKnob({ d ->
            val i = days.indexOf(selected)
            var j = i + if (d > 0) 1 else -1
            while (j in days.indices && !free(days[j])) j += if (d > 0) 1 else -1
            if (j in days.indices) strip.pick(days[j])
        }, { plan() })
    }

    /**
     * Ouvre la recette d'un repas prévu, au nombre de personnes prévu (c'est pour lui que la liste de
     * courses a été faite). Rien ne démarre : c'est la fiche habituelle.
     */
    fun open(a: MainActivity, meal: PlannedMeal) {
        val repo = a.app.recipes
        val r = repo.get(meal.recipeId)
        if (r == null) {
            a.toast(tr("Recette introuvable"), Ui.WARN)
            return
        }
        if (!meal.cooked && meal.servings > 0 && r.servings > 0 && meal.servings in Portions.range(r.servings)) {
            val adj = repo.adjustmentsOf(r.id)
            val now = if (adj.servings > 0) adj.servings else r.servings
            if (now != meal.servings) repo.setAdjustments(r.id, adj.withServings(meal.servings, r.servings))
        }
        a.push(RecipeScreen(a, r))
    }

    /**
     * Un repas prévu : le déplacer dans la semaine affichée ([first]), changer le nombre de personnes, le retirer.
     * Retiré, il emporte ce qu'il avait mis dans la liste de courses ([PlanStore.remove]).
     */
    fun edit(a: MainActivity, meal: PlannedMeal, first: Int) {
        val store = a.app.plan
        val days = (first until first + 7).toList()
        val card = Ui.card(a, 28f, Ui.SURFACE2)
        card.setPadding(Ui.u(32), Ui.u(24), Ui.u(32), Ui.u(24))
        card.addView(Ui.text(a, day(meal.day, store.today), 16f, Ui.TEXT2, Ui.MEDIUM))
        card.addView(Ui.ellipsize(Ui.text(a, meal.title, 24f, Ui.TEXT, Ui.MEDIUM), 2), Ui.lp(t = 2))
        card.addView(Ui.text(a, tr("Déplacer"), 15f, Ui.TEXT3, Ui.MEDIUM), Ui.lp(t = 16))
        val strip = DayStrip(a, days, store.today, { d -> d == meal.day || store.plan.canAdd(d) }) { d ->
            if (d != meal.day && store.move(meal.key, d)) {
                a.closeOverlay()
                a.toast(tr("Prévu : %s", day(d, store.today)))
            }
        }
        strip.select(meal.day)
        card.addView(strip.view, Ui.lp(t = 8))
        val recipe = a.app.recipes.get(meal.recipeId)
        if (recipe != null && recipe.servings > 0) {
            val row = Ui.horizontal(a)
            row.addView(Ui.text(a, tr("Pour"), 17f, Ui.TEXT2), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            val current = meal.servings.takeIf { it in Portions.range(recipe.servings) } ?: recipe.servings
            row.addView(stepper(a, Portions.range(recipe.servings), current, recipe.servingUnit) { store.setServings(meal.key, it) })
            card.addView(row, Ui.lp(t = 14))
        }
        val buttons = Ui.horizontal(a, Gravity.END or Gravity.CENTER_VERTICAL)
        buttons.addView(Ui.button(a, tr("Retirer du planning"), Ui.Style.GHOST, Icon.Kind.TRASH, height = 60, textSize = 18f) {
            val fromList = store.remove(meal.key)
            a.closeOverlay()
            if (fromList) a.toast(tr("Retirée du planning et de la liste de courses"))
        })
        buttons.addView(Ui.spacer(a, weight = 1f), LinearLayout.LayoutParams(0, 1, 1f))
        buttons.addView(Ui.button(a, tr("Fermer"), Ui.Style.SECONDARY, height = 60, textSize = 19f) { a.closeOverlay() }, Ui.lp(Ui.u(170), Ui.WRAP))
        card.addView(buttons, Ui.lp(t = 20))
        a.showOverlay(card, 680, spareMachineBar = true)
        a.overlayKnob = MainActivity.OverlayKnob({ }, { a.closeOverlay() })
    }

    /** « Aujourd'hui », sinon « mar. 22 ». */
    fun day(day: Int, today: Int): String = if (day == today) tr("Aujourd'hui") else PlanText.day(day)

    /** Sept jours côte à côte : le jour de la semaine au-dessus de son numéro ; un jour plein ne se choisit pas. */
    private class DayStrip(a: MainActivity, private val days: List<Int>, private val today: Int,
                           private val free: (Int) -> Boolean, private val onPick: (Int) -> Unit) {
        val view: LinearLayout = Ui.horizontal(a)
        private val cells = ArrayList<Triple<LinearLayout, TextView, TextView>>()
        private var selected = Int.MIN_VALUE

        init {
            for ((i, d) in days.withIndex()) {
                val cell = Ui.vertical(a)
                val name = Ui.text(a, PlanText.weekday(d), 14f, Ui.TEXT2, Ui.MEDIUM).apply { setSingleLine(); gravity = Gravity.CENTER }
                val number = Ui.text(a, PlanText.number(d), 22f, Ui.TEXT, Ui.MEDIUM).apply { gravity = Gravity.CENTER }
                cell.addView(name)
                cell.addView(number, Ui.lp(t = 2))
                cell.contentDescription = PlanText.day(d)
                cell.isClickable = true
                cell.setOnClickListener { pick(d) }
                cells += Triple(cell, name, number)
                view.addView(cell, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { if (i > 0) leftMargin = Ui.u(8) })
            }
            select(selected)
        }

        /** Choisit [day] et prévient ; un jour plein est refusé. */
        fun pick(day: Int) {
            if (!free(day)) return
            select(day)
            onPick(day)
        }

        fun select(day: Int) {
            selected = day
            for ((i, d) in days.withIndex()) {
                val (cell, name, number) = cells[i]
                val on = d == selected
                val ok = on || free(d)
                cell.background = Ui.pressable(if (on) Ui.round(Ui.ACCENT, 18f) else Ui.round(Ui.SURFACE, 18f, Ui.STROKE, 1f), 18f)
                // Un nouveau fond efface les marges : on les remet.
                cell.setPadding(0, Ui.u(9), 0, Ui.u(9))
                name.setTextColor(if (on) Ui.ON_ACCENT else if (d == today) Ui.ACCENT_INK else Ui.TEXT2)
                number.setTextColor(if (on) Ui.ON_ACCENT else Ui.TEXT)
                cell.alpha = if (ok) 1f else 0.35f
                cell.isEnabled = ok
                cell.isSelected = on
            }
        }
    }

    /** « − 4 pers. + », dans les limites de [range]. */
    private fun stepper(a: MainActivity, range: IntRange, initial: Int, unit: String, onChange: (Int) -> Unit): View {
        var n = initial
        val box = Ui.horizontal(a)
        box.background = Ui.round(Ui.SURFACE, 30f, Ui.STROKE, 1f)
        val count = Ui.text(a, Portions.label(n, unit), 18f, Ui.TEXT, Ui.MEDIUM)
        count.gravity = Gravity.CENTER
        count.minWidth = Ui.u(96)
        val buttons = ArrayList<Pair<View, Int>>()
        fun refresh() {
            count.text = Portions.label(n, unit)
            for ((b, step) in buttons) Ui.setButtonEnabled(b, n + step in range)
        }
        fun step(icon: Icon.Kind, by: Int, label: String): View {
            val b = FrameLayout(a)
            b.addView(Icon(a, icon, Ui.TEXT), Ui.flp(Ui.u(22), Ui.u(22), Gravity.CENTER))
            b.background = Ui.pressable(Ui.round(0, 26f), 26f)
            b.contentDescription = label
            b.isClickable = true
            b.setOnClickListener {
                if (n + by !in range) return@setOnClickListener
                n += by
                refresh()
                onChange(n)
            }
            buttons += b to by
            return b
        }
        box.addView(step(Icon.Kind.MINUS, -1, tr("Moins de personnes")), LinearLayout.LayoutParams(Ui.u(52), Ui.u(52)))
        box.addView(count, Ui.lp(Ui.WRAP, Ui.WRAP))
        box.addView(step(Icon.Kind.PLUS, 1, tr("Plus de personnes")), LinearLayout.LayoutParams(Ui.u(52), Ui.u(52)))
        refresh()
        return box
    }
}
