package app.toque.core

import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeCodec
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.StepProgram
import app.toque.core.robot.RecipeCompat
import app.toque.core.robot.RobotProfiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartStepProgramsTest {
    @Test fun smartProgramsEggsRiceKettlePrewashWorkInGuidedSteps() {
        val programs = listOf(
            StepMachine(StepProgram.EGGS, seconds = 600),
            StepMachine(StepProgram.RICE, seconds = 1800),
            StepMachine(StepProgram.KETTLE, seconds = 600),
            StepMachine(StepProgram.PREWASH, seconds = 90),
        )
        val recipe = Recipe(
            id = "smart-progs",
            title = "Smart",
            source = RecipeSource.USER,
            steps = programs.mapIndexed { i, m -> Step("Étape ${i + 1}", machine = m) },
        )
        val decoded = RecipeCodec.decode(RecipeCodec.encode(recipe), RecipeSource.USER)!!
        assertEquals(programs, decoded.steps.map { it.machine })

        // Prewash defaults to 90s when seconds is omitted in JSON.
        val prewashNoSec = RecipeCodec.parseMachine(mapOf("program" to "prelavage"))!!
        assertEquals(90, prewashNoSec.seconds)

        // Supported on Smart, rejected on Connect.
        assertTrue(RecipeCompat.supports(decoded, RobotProfiles.MC_SMART))
        assertTrue(RecipeCompat.supports(decoded, RobotProfiles.MC_SMART_R818))
        assertFalse(RecipeCompat.supports(decoded, RobotProfiles.MC_CONNECT))

        for (m in programs) {
            assertEquals(emptyList<Any>(), m.violations(RobotProfiles.MC_SMART))
            assertNotNull(m.toJob("test"))
        }
    }
}
