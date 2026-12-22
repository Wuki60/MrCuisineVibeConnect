package app.toque.core.plan

import app.toque.core.json.Json
import app.toque.core.json.bool
import app.toque.core.json.int
import app.toque.core.json.list
import app.toque.core.json.obj
import app.toque.core.json.str

/**
 * Jours du planning : un numéro de jour (jours écoulés depuis le 1er janvier 1970, dans le fuseau
 * du robot). Calcul à la main : `java.time` n'existe pas sur Android 6.
 */
object PlanDays {
    private const val DAY_MS = 86_400_000L

    /** Le jour de l'instant [ms] (UTC) pour un fuseau décalé de [offsetMs]. */
    fun of(ms: Long, offsetMs: Int): Int = (ms + offsetMs).floorDiv(DAY_MS).toInt()

    /** Minuit UTC du jour [day], pour écrire sa date avec un format réglé sur UTC. */
    fun ms(day: Int): Long = day * DAY_MS

    /** 0 = lundi … 6 = dimanche (le 1er janvier 1970 était un jeudi). */
    fun weekday(day: Int): Int = (day + 3).mod(7)

    /** Premier jour de la semaine de [day], la semaine commençant le [firstWeekday] (0 = lundi … 6 = dimanche). */
    fun weekStart(day: Int, firstWeekday: Int = 0): Int = day - (weekday(day) - firstWeekday).mod(7)
}

/** Une recette prévue un jour. [title] est gardé pour l'afficher même si la recette a disparu du robot. */
data class PlannedMeal(
    val key: String,
    val day: Int,
    val recipeId: String,
    val title: String,
    /** Nombre de personnes voulu ; 0 : celui de la recette. */
    val servings: Int = 0,
    val cooked: Boolean = false,
    /** Ce que compte la recette quand ce ne sont pas des personnes (« pièces », « pains ») ; vide sinon. */
    val unit: String = "",
) {
    /** Référence de ce repas dans la liste de courses ([ShoppingList.has]). */
    val ref: String get() = "plan:$key"
}

/**
 * Planning de la semaine : des recettes posées sur des jours, plusieurs par jour, sans créneau de
 * repas. Valeur immuable : chaque opération rend un nouveau planning. Rien ici ne lance une cuisson.
 */
data class MealPlan(val meals: List<PlannedMeal> = emptyList(), val next: Int = 1) {
    /** Les recettes du jour, dans l'ordre où elles ont été posées. */
    fun on(day: Int): List<PlannedMeal> = meals.filter { it.day == day }

    /** Les sept jours à partir de [first]. */
    fun week(first: Int): List<PlannedMeal> = meals.filter { it.day >= first && it.day < first + 7 }.sortedBy { it.day }

    fun canAdd(day: Int): Boolean = meals.count { it.day == day } < MAX_PER_DAY

    /** Jour plein : le planning ne change pas. */
    fun add(day: Int, recipeId: String, title: String, servings: Int = 0, unit: String = ""): MealPlan {
        if (!canAdd(day) || recipeId.isBlank()) return this
        return MealPlan(meals + PlannedMeal("m$next", day, recipeId, title, maxOf(0, servings), unit = unit.trim()), next + 1)
    }

    fun remove(key: String): MealPlan = if (meals.none { it.key == key }) this else copy(meals = meals.filter { it.key != key })

    /** Vers un autre jour, à la fin de ce jour ; jour plein : rien ne change. */
    fun move(key: String, day: Int): MealPlan {
        val m = meals.firstOrNull { it.key == key } ?: return this
        if (m.day == day || !canAdd(day)) return this
        return copy(meals = meals.filter { it.key != key } + m.copy(day = day))
    }

    fun setServings(key: String, servings: Int): MealPlan =
        copy(meals = meals.map { if (it.key == key) it.copy(servings = maxOf(0, servings)) else it })

    /** La recette vient d'être cuisinée : le premier repas de ce jour qui l'attendait est coché. */
    fun markCooked(recipeId: String, day: Int): MealPlan {
        val m = meals.firstOrNull { it.day == day && it.recipeId == recipeId && !it.cooked } ?: return this
        return copy(meals = meals.map { if (it === m) it.copy(cooked = true) else it })
    }

    /** Oublie les repas de plus de [KEEP_DAYS] jours. */
    fun prune(today: Int): MealPlan = if (meals.none { it.day < today - KEEP_DAYS }) this else copy(meals = meals.filter { it.day >= today - KEEP_DAYS })

    companion object {
        /** Ce qui tient dans une colonne de l'écran du robot. */
        const val MAX_PER_DAY = 4
        const val KEEP_DAYS = 28
    }
}

object MealPlanCodec {
    fun encode(p: MealPlan): String = Json.write(mapOf(
        "v" to 1,
        "next" to p.next,
        "meals" to p.meals.map { mapOf("k" to it.key, "d" to it.day, "r" to it.recipeId, "t" to it.title, "s" to it.servings, "c" to it.cooked, "u" to it.unit) },
    ))

    /** Texte illisible ou vide : planning vide. */
    fun decode(text: String): MealPlan {
        val m = try {
            Json.parse(text).obj()
        } catch (_: Exception) {
            return MealPlan()
        }
        val meals = m["meals"].list().mapNotNull { raw ->
            val o = raw.obj()
            val key = o.str("k")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val id = o.str("r")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            PlannedMeal(key, o.int("d") ?: return@mapNotNull null, id, o.str("t").orEmpty(), maxOf(0, o.int("s") ?: 0), o.bool("c") ?: false, o.str("u").orEmpty())
        }
        val next = maxOf(m.int("next") ?: 1, 1 + (meals.mapNotNull { it.key.removePrefix("m").toIntOrNull() }.maxOrNull() ?: 0))
        return MealPlan(meals, next)
    }
}
