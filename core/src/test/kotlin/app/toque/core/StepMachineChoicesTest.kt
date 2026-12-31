package app.toque.core

import app.toque.core.recipes.MachineChoice
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeAdjustments
import app.toque.core.recipes.RecipeCodec
import app.toque.core.recipes.RecipeRules
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.StepProgram
import app.toque.core.robot.RecipeCompat
import app.toque.core.robot.RobotProfiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StepMachineChoicesTest {
    @Test fun machineChoicesRoundTripSafetyCompatAndLocalPersistence() {
        val soft = MachineChoice("soft", "Soft", StepMachine(StepProgram.MANUAL, 660, 1, 120))
        val firm = MachineChoice("firm", "Firm", StepMachine(StepProgram.MANUAL, 780, 1, 120))
        val step = Step("Choisir la cuisson.", machineChoices = listOf(soft, firm))
        val recipe = Recipe(id = "perso-eggs", title = "Œufs", source = RecipeSource.USER, steps = listOf(step))

        val decoded = RecipeCodec.decode(RecipeCodec.encode(recipe), RecipeSource.USER)!!
        assertEquals(1, decoded.machineSteps)
        assertNull(decoded.steps[0].machine)
        assertEquals(listOf(soft, firm), decoded.steps[0].machineChoices)
        assertTrue(RecipeCompat.supports(decoded, RobotProfiles.MC_CONNECT))

        // Unsafe candidate is rejected by RecipeRules, incompatible candidate by RecipeCompat.
        val unsafe = MachineChoice("hotfast", "Unsafe", StepMachine(StepProgram.MANUAL, 60, 8, 120))
        assertNotNull(RecipeRules.step(Step("Test", machineChoices = listOf(soft, unsafe))))
        val smartOnly = MachineChoice("sv", "Sous-vide", StepMachine(StepProgram.SOUS_VIDE, 3600, tempC = 60))
        assertFalse(RecipeCompat.supports(recipe.copy(steps = listOf(Step("Test", machineChoices = listOf(soft, smartOnly)))), RobotProfiles.MC_CONNECT))
        assertTrue(RecipeCompat.supports(recipe.copy(steps = listOf(Step("Test", machineChoices = listOf(soft, smartOnly)))), RobotProfiles.MC_SMART))

        // Local adjustment persists selected choice and invalidates when recipe revision changes.
        val saved = RecipeAdjustments().withChoice(0, step, "firm")
        val reloaded = RecipeAdjustments.decode(saved.encode())
        assertEquals(firm, reloaded.choiceFor(0, step))
        val changedStep = step.copy(machineChoices = listOf(soft, firm.copy(machine = firm.machine.copy(seconds = 840))))
        assertNull(reloaded.choiceFor(0, changedStep))
    }
}
