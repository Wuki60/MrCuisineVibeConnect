package app.toque.core

import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeCodec
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.StepProgram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class StepGroupTest {

    @Test fun stepGroupRoundTripsAndIsOmittedWhenBlank() {
        val recipe = Recipe(
            id = "test-group",
            title = "Tarte",
            source = RecipeSource.USER,
            steps = listOf(
                Step("Mélanger la farine.", StepMachine(StepProgram.KNEAD, 60), group = "Pâte"),
                Step("Étaler la pâte.", group = "Pâte"),
                Step("Cuire la garniture.", group = "Garniture"),
                Step("Servir."),
            ),
        )
        val encoded = RecipeCodec.encode(recipe)
        val map = RecipeCodec.toMap(recipe)
        val stepsList = map["steps"] as List<*>
        assertEquals("Pâte", (stepsList[0] as Map<*, *>)["group"])
        assertFalse((stepsList[3] as Map<*, *>).containsKey("group"))

        val decoded = RecipeCodec.decode(encoded, RecipeSource.USER)!!
        assertEquals(listOf("Pâte", "Pâte", "Garniture", ""), decoded.steps.map { it.group })
    }
}
