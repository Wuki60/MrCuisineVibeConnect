package app.toque.plan

import android.content.Context
import app.toque.ToqueApp
import app.toque.core.i18n.I18n
import app.toque.core.plan.MealPlan
import app.toque.core.plan.MealPlanCodec
import app.toque.core.plan.PlanDays
import app.toque.core.plan.PlannedMeal
import app.toque.core.plan.ShoppingList
import app.toque.core.plan.ShoppingListCodec
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.adjusted
import app.toque.core.recipes.corrected
import app.toque.core.recipes.forServings
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Planning de la semaine et liste de courses du robot, gardés d'un écran à l'autre et enregistrés à
 * chaque changement (comme les minuteurs de cuisine). Tout se fait sur le fil de l'interface. Rien
 * ici ne touche la machine : une recette prévue s'ouvre comme n'importe quelle recette.
 */
class PlanStore(private val app: ToqueApp) {
    private val store = app.getSharedPreferences("toque-planning", Context.MODE_PRIVATE)
    private val listeners = ArrayList<() -> Unit>()

    var plan: MealPlan = MealPlanCodec.decode(store.getString(KEY_PLAN, "").orEmpty())
        private set
    var shopping: ShoppingList = ShoppingListCodec.decode(store.getString(KEY_LIST, "").orEmpty())
        private set

    /** Horloge (remplaçable dans les essais). */
    var nowMs: () -> Long = { System.currentTimeMillis() }

    /** Le jour d'aujourd'hui, à l'heure du robot. */
    val today: Int
        get() {
            val now = nowMs()
            return PlanDays.of(now, TimeZone.getDefault().getOffset(now))
        }

    /**
     * Premier jour de la semaine : 0 = lundi … 6 = dimanche. C'est une affaire de pays plus que de
     * langue : celui du système quand l'interface est dans sa langue, sinon celui que la langue de
     * l'interface laisse deviner.
     */
    val firstWeekday: Int get() {
        val ui = I18n.locale
        val system = Locale.getDefault()
        val locale = if (ui.country.isEmpty() && system.country.isNotEmpty() && system.language == ui.language) system else ui
        return (Calendar.getInstance(locale).firstDayOfWeek + 5) % 7
    }

    fun weekStart(day: Int = today): Int = PlanDays.weekStart(day, firstWeekday)

    /** Appelé à chaque changement du planning ou de la liste. Renvoie de quoi se désabonner. */
    fun listen(l: () -> Unit): () -> Unit {
        listeners += l
        return { listeners -= l }
    }

    private fun setPlan(p: MealPlan): Boolean {
        if (p === plan) return false
        plan = p
        store.edit().putString(KEY_PLAN, MealPlanCodec.encode(p)).apply()
        notifyListeners()
        return true
    }

    private fun setShopping(l: ShoppingList): Boolean {
        if (l === shopping) return false
        shopping = l
        store.edit().putString(KEY_LIST, ShoppingListCodec.encode(l)).apply()
        notifyListeners()
        return true
    }

    private fun notifyListeners() {
        for (l in ArrayList(listeners)) l()
    }

    // ------------------------------------------------------------------ planning

    /** Pose [recipe] sur [day] ; null si ce jour est plein. Les repas trop anciens sont oubliés au passage. */
    fun add(day: Int, recipe: Recipe, servings: Int): PlannedMeal? {
        if (!plan.canAdd(day)) return null
        val p = plan.prune(today).add(day, recipe.id, recipe.title, servings, recipe.servingUnit)
        setPlan(p)
        return p.meals.lastOrNull()
    }

    fun remove(key: String) = setPlan(plan.remove(key))

    fun move(key: String, day: Int): Boolean = setPlan(plan.move(key, day))

    fun setServings(key: String, servings: Int) = setPlan(plan.setServings(key, servings))

    /** La recette vient d'être cuisinée : le repas d'aujourd'hui qui l'attendait est coché. */
    fun cooked(recipeId: String) = setPlan(plan.markCooked(recipeId, today))

    /** Le premier repas d'aujourd'hui qui reste à cuisiner. */
    fun todayMeal(): PlannedMeal? = plan.on(today).firstOrNull { !it.cooked }

    /**
     * La recette telle qu'elle sera cuisinée pour [servings] personnes (0 : le nombre réglé sur sa
     * fiche), corrections de l'utilisateur comprises ; null si elle n'est plus sur le robot.
     */
    fun recipeFor(recipeId: String, servings: Int): Recipe? {
        val repo = app.recipes
        val r = repo.get(recipeId) ?: return null
        val a = repo.adjustmentsOf(recipeId)
        return if (servings > 0 && r.servings > 0) r.corrected(a).forServings(servings) else r.adjusted(a)
    }

    // ------------------------------------------------------------------ liste de courses

    /** Les ingrédients d'un repas du planning ; false : déjà repris, recette disparue ou sans ingrédients. */
    fun addToList(m: PlannedMeal): Boolean {
        val r = recipeFor(m.recipeId, m.servings) ?: return false
        return setShopping(shopping.add(r, m.ref))
    }

    /**
     * Les ingrédients d'une recette, hors planning : chaque appui ajoute. Il faut donc une référence
     * encore jamais donnée, et le compteur de la liste n'avance pas quand tout s'additionne à des
     * lignes déjà là.
     */
    fun addToList(recipe: Recipe, servings: Int): Boolean {
        val r = recipeFor(recipe.id, servings) ?: return false
        var n = shopping.next
        while (shopping.has("direct:$n:${recipe.id}")) n++
        return setShopping(shopping.add(r, "direct:$n:${recipe.id}"))
    }

    /**
     * Les recettes des sept jours à partir de [first] qui restent à cuisiner (pas les jours passés,
     * pas celles déjà reprises). Renvoie le nombre de recettes ajoutées.
     */
    fun addWeek(first: Int): Int {
        val day = today
        var l = shopping
        var added = 0
        for (m in plan.week(first)) {
            if (m.cooked || m.day < day || l.has(m.ref)) continue
            val r = recipeFor(m.recipeId, m.servings) ?: continue
            val next = l.add(r, m.ref)
            if (next !== l) added++
            l = next
        }
        setShopping(l)
        return added
    }

    fun toggle(key: String) = setShopping(shopping.toggle(key))

    fun addOwn(text: String): Boolean = setShopping(shopping.addOwn(text))

    fun removeRecipe(recipeId: String) = setShopping(shopping.removeRecipe(recipeId))

    fun clearChecked() = setShopping(shopping.clearChecked())

    private companion object {
        const val KEY_PLAN = "planning"
        const val KEY_LIST = "courses"
    }
}
