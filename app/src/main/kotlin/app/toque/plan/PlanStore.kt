package app.toque.plan

import android.content.Context
import app.toque.ToqueApp
import app.toque.core.i18n.I18n
import app.toque.core.plan.MealPlan
import app.toque.core.plan.MealPlanCodec
import app.toque.core.plan.PlanDays
import app.toque.core.plan.PlannedMeal
import app.toque.core.plan.ShopMemory
import app.toque.core.plan.ShopMemoryCodec
import app.toque.core.plan.ShopProposal
import app.toque.core.plan.ShopSection
import app.toque.core.plan.ShoppingJoin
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
    /**
     * Ce que le robot a retenu de la liste rangée par l'IA : le rayon des produits vus, les regroupements
     * acceptés et refusés. Des noms de produits seulement ; vide tant que l'IA n'a jamais rangé la liste.
     */
    var memory: ShopMemory = ShopMemoryCodec.decode(store.getString(KEY_MEMORY, "").orEmpty())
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

    /** La liste et ce qui en est retenu changent ensemble : un seul enregistrement, un seul avis aux écrans. */
    private fun setTidy(l: ShoppingList, m: ShopMemory): Boolean {
        if (l === shopping && m === memory) return false
        shopping = l
        memory = m
        store.edit().putString(KEY_LIST, ShoppingListCodec.encode(l)).putString(KEY_MEMORY, ShopMemoryCodec.encode(m)).apply()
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

    /**
     * Retire le repas du planning, et de la liste de courses ce qu'il y avait apporté : on n'achète pas pour
     * un repas qu'on ne prévoit plus. Vrai si la liste en a perdu quelque chose.
     */
    fun remove(key: String): Boolean {
        val meal = plan.meals.firstOrNull { it.key == key } ?: return false
        val had = shopping.items.any { i -> i.sources.any { it.ref == meal.ref } }
        setPlan(plan.remove(key))
        setShopping(shopping.removeRef(meal.ref))
        return had
    }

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
        val added = shopping.add(r, m.ref)
        // Ce qui a déjà été réuni une fois l'est de nouveau, sans rien redemander.
        return added !== shopping && setShopping(added.tidied(memory))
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
        val added = shopping.add(r, "direct:$n:${recipe.id}")
        return added !== shopping && setShopping(added.tidied(memory))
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
        if (added > 0) setShopping(l.tidied(memory))
        return added
    }

    fun toggle(key: String) = setShopping(shopping.toggle(key))

    fun addOwn(text: String): Boolean = setShopping(shopping.addOwn(text))

    fun removeRecipe(recipeId: String) = setShopping(shopping.removeRecipe(recipeId))

    fun clearChecked() = setShopping(shopping.clearChecked())

    // ------------------------------------------------------------------ liste rangée par l'IA

    /**
     * Ce que la personne a décidé de la réponse de l'IA : les rayons [sections] sont retenus, les
     * propositions [accepted] sont appliquées à la liste et retenues pour les listes suivantes, les
     * propositions [refused] sont retenues pour ne plus être faites. Rend le nombre de lignes réunies.
     */
    fun applyTidy(sections: List<Pair<String, ShopSection>>, accepted: List<ShopProposal>, refused: List<ShopProposal>): Int {
        var l = shopping
        var m = memory.withSections(sections)
        var joined = 0
        for (p in accepted) {
            val next = l.join(p.keep.key, p.merge.map { it.key }, p.kind)
            if (next === l) continue
            joined += l.items.size - next.items.size
            l = next
            for (line in p.merge) m = m.withLink(line.name, p.keep.name, p.kind)
        }
        for (p in refused) for (line in p.merge) m = m.withLink(line.name, p.keep.name, ShoppingJoin.NONE)
        setTidy(l, m)
        return joined
    }

    /**
     * Défait ce qui a été réuni sur la ligne [key], et retient que ces produits restent séparés : sans
     * cela ils seraient réunis de nouveau au prochain ajout.
     */
    fun split(key: String): Boolean {
        val line = shopping.items.firstOrNull { it.key == key } ?: return false
        val l = shopping.split(key)
        if (l === shopping) return false
        var m = memory
        val into = line.name
        for (name in line.sources.filter { it.join != ShoppingJoin.NONE }.map { it.name }.distinct()) m = m.withLink(name, into, ShoppingJoin.NONE)
        return setTidy(l, m)
    }

    /** Oublie les rayons et les regroupements retenus ; la liste garde ce qui y est déjà réuni. */
    fun forgetTidy() = setTidy(shopping, ShopMemory.EMPTY)

    private companion object {
        const val KEY_PLAN = "planning"
        const val KEY_LIST = "courses"
        const val KEY_MEMORY = "rayons"
    }
}
