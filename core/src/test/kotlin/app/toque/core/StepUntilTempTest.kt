package app.toque.core

import app.toque.core.machine.JobState
import app.toque.core.machine.SafetyPolicy
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeCodec
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.StepProgram
import app.toque.core.robot.RobotProfiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StepUntilTempTest {
    @Test fun untilTempCRoundTripsValidatesAndStopsAtTargetTemp() {
        val step = Step(
            "Chauffer jusqu'à 80 °C.",
            machine = StepMachine(StepProgram.MANUAL, seconds = 900, speed = 2, tempC = 80, untilTempC = true),
        )
        val recipe = Recipe(id = "test-until", title = "Sauce", source = RecipeSource.USER, steps = listOf(step))
        val mMap = RecipeCodec.machineMap(step.machine!!)
        assertEquals(true, mMap["untilTempC"])
        assertFalse(RecipeCodec.machineMap(StepMachine(StepProgram.MANUAL, 60, 2)).containsKey("untilTempC"))

        val decoded = RecipeCodec.decode(RecipeCodec.encode(recipe), RecipeSource.USER)!!
        val dm = decoded.steps[0].machine!!
        assertTrue(dm.untilTempC)
        assertEquals(emptyList<Any>(), dm.violations(RobotProfiles.MC_SMART))
        val job = dm.toJob("Sauce")!!
        assertEquals(80, job.phases[0].untilMeasuredC)
        assertEquals(emptyList<Any>(), SafetyPolicy.checkJob(job, null))

        // Unheated or non-manual untilTempC is rejected.
        assertTrue(StepMachine(StepProgram.MANUAL, seconds = 120, speed = 2, tempC = 0, untilTempC = true).violations().isNotEmpty())
        assertTrue(StepMachine(StepProgram.KNEAD, seconds = 60, untilTempC = true).violations().isNotEmpty())

        // MachineController stops early once bowl reaches target temperature (tested on SmartBench).
        val bench = SmartBench().ready()
        bench.board.temperature = 25
        assertTrue(bench.c.startJob(job).ok)
        bench.step(400)
        assertEquals(JobState.RUNNING, bench.snap.state)
        bench.board.temperature = 60
        bench.step(400)
        assertEquals(JobState.RUNNING, bench.snap.state)
        // Reaches 80 °C -> stops early and finishes cleanly without waiting 900s.
        bench.board.temperature = 80
        bench.step(400)
        bench.step(3_000)
        assertEquals(JobState.FINISHED, bench.snap.state)
    }
}
