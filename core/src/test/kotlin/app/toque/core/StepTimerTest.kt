package app.toque.core

import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeCodec
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class StepTimerTest {
    @Test fun stepTimerSecondsRoundTripsAndIsOmittedWhenZero() {
        val recipe = Recipe(
            id = "test-timer",
            title = "Repos",
            source = RecipeSource.USER,
            steps = listOf(
                Step("Laisser lever la pâte.", timerSeconds = 1800),
                Step("Façonner."),
            ),
        )
        val map = RecipeCodec.toMap(recipe)
        val stepsList = map["steps"] as List<*>
        assertEquals(1800, (stepsList[0] as Map<*, *>)["timerSeconds"])
        assertFalse((stepsList[1] as Map<*, *>).containsKey("timerSeconds"))

        val decoded = RecipeCodec.decode(RecipeCodec.encode(recipe), RecipeSource.USER)!!
        assertEquals(listOf(1800, 0), decoded.steps.map { it.timerSeconds })
    }
}
