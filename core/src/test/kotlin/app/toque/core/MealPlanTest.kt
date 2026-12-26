package app.toque.core

import app.toque.core.plan.MealPlan
import app.toque.core.plan.MealPlanCodec
import app.toque.core.plan.PlanDays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MealPlanTest {
    /** Mardi 22 décembre 2026. */
    private val tuesday = 20_809

    @Test fun daysAndWeeks() {
        // 22 décembre 2026 à 18 h 42 à Paris (UTC+1).
        val ms = 1_797_961_320_000L
        assertEquals(tuesday, PlanDays.of(ms, 3_600_000))
        // Juste après minuit à Paris, il est encore la veille en UTC.
        assertEquals(tuesday, PlanDays.of(PlanDays.ms(tuesday) - 3_000_000, 3_600_000))
        assertEquals(tuesday - 1, PlanDays.of(PlanDays.ms(tuesday) - 3_000_000, 0))
        assertEquals(1, PlanDays.weekday(tuesday))
        assertEquals(3, PlanDays.weekday(0))
        assertEquals(6, PlanDays.weekday(-4))
        // Semaine du lundi, puis du dimanche.
        assertEquals(tuesday - 1, PlanDays.weekStart(tuesday))
        assertEquals(tuesday - 1, PlanDays.weekStart(tuesday - 1))
        assertEquals(tuesday - 1, PlanDays.weekStart(tuesday + 5))
        assertEquals(tuesday - 2, PlanDays.weekStart(tuesday, firstWeekday = 6))
        assertEquals(tuesday + 5, PlanDays.weekStart(tuesday + 5, firstWeekday = 6))
    }

    @Test fun severalRecipesADayUpToTheLimit() {
        var p = MealPlan().add(tuesday, "r1", "Soupe", 4).add(tuesday, "r2", "Pain").add(tuesday + 1, "r3", "Chili", 4)
        assertEquals(listOf("Soupe", "Pain"), p.on(tuesday).map { it.title })
        assertEquals(listOf(4, 0), p.on(tuesday).map { it.servings })
        assertEquals(3, p.week(tuesday - 1).size)
        assertTrue(p.week(tuesday + 6).isEmpty())
        p = p.add(tuesday, "r4", "Riz").add(tuesday, "r5", "Tarte")
        assertFalse(p.canAdd(tuesday))
        assertSame(p, p.add(tuesday, "r6", "De trop"))
        assertEquals(MealPlan.MAX_PER_DAY, p.on(tuesday).size)
        assertEquals(p.meals.size, p.meals.map { it.key }.toSet().size)
    }

    @Test fun moveChangeAndRemove() {
        var p = MealPlan().add(tuesday, "r1", "Soupe", 4).add(tuesday + 1, "r3", "Chili", 4)
        val soup = p.on(tuesday).single()
        assertEquals("plan:${soup.key}", soup.ref)
        p = p.move(soup.key, tuesday + 1)
        assertTrue(p.on(tuesday).isEmpty())
        assertEquals(listOf("Chili", "Soupe"), p.on(tuesday + 1).map { it.title })
        p = p.setServings(soup.key, 6)
        assertEquals(6, p.on(tuesday + 1).last().servings)
        assertSame(p, p.move(soup.key, tuesday + 1))
        assertSame(p, p.move("inconnu", tuesday))
        p = p.remove(soup.key)
        assertEquals(listOf("Chili"), p.meals.map { it.title })
        assertSame(p, p.remove(soup.key))
    }

    @Test fun cookingTicksThePlannedRecipeOfThatDay() {
        var p = MealPlan().add(tuesday, "r1", "Soupe").add(tuesday + 1, "r1", "Soupe").add(tuesday, "r1", "Soupe")
        p = p.markCooked("r1", tuesday)
        assertEquals(listOf(true, false), p.on(tuesday).map { it.cooked })
        assertEquals(listOf(false), p.on(tuesday + 1).map { it.cooked })
        p = p.markCooked("r1", tuesday).markCooked("r1", tuesday)
        assertEquals(listOf(true, true), p.on(tuesday).map { it.cooked })
        assertSame(p, p.markCooked("autre", tuesday))
    }

    @Test fun oldMealsAreForgotten() {
        val p = MealPlan().add(tuesday - 40, "r1", "Vieux").add(tuesday - MealPlan.KEEP_DAYS, "r2", "Limite").add(tuesday, "r3", "Ce soir")
        assertEquals(listOf("Limite", "Ce soir"), p.prune(tuesday).meals.map { it.title })
        val kept = p.prune(tuesday)
        assertSame(kept, kept.prune(tuesday))
    }

    @Test fun savedAndReadBack() {
        val p = MealPlan().add(tuesday, "r1", "Soupe « maison »", 4).add(tuesday + 2, "r2", "Pain", 2, " pains ").markCooked("r1", tuesday)
        val back = MealPlanCodec.decode(MealPlanCodec.encode(p))
        assertEquals(p, back)
        assertEquals(listOf("", "pains"), back.meals.map { it.unit })
        assertEquals(MealPlan(), MealPlanCodec.decode(""))
        assertEquals(MealPlan(), MealPlanCodec.decode("[1, 2"))
        assertEquals(3, back.add(tuesday, "r3", "Riz").meals.map { it.key }.toSet().size)
    }
}
