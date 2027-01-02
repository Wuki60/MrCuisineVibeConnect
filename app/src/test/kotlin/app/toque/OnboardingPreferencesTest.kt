package app.toque

import android.app.Application
import android.content.Context
import app.toque.core.robot.RobotProfiles
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OnboardingPreferencesTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = Prefs(context)

    @Before fun clear() { context.getSharedPreferences("toque", Context.MODE_PRIVATE).edit().clear().commit() }

    @Test fun skippingAllowsScheduledSyncWithoutFinishingFirstRun() {
        prefs.initializeSetup(updated = false)
        assertEquals(SetupState.ACTIVE, prefs.setupState)
        assertEquals(SetupStep.WELCOME, prefs.setupStep)
        assertFalse(prefs.remoteStart)
        assertFalse(prefs.setupSourcesReady)
        assertFalse(prefs.backgroundSyncAllowed)
        assertFalse(prefs.robotConfirmed)
        assertEquals(Prefs.Mode.DEMO, prefs.mode)
        prefs.setupStep = SetupStep.WIFI
        prefs.pauseSetup()
        prefs.initializeSetup(updated = true)
        assertEquals(SetupState.PAUSED, prefs.setupState)
        assertTrue(prefs.backgroundSyncAllowed)
        assertFalse(prefs.setupSourcesReady)
        prefs.startSetup()
        assertEquals(SetupState.ACTIVE, prefs.setupState)
        assertEquals(SetupStep.WIFI, prefs.setupStep)
        assertFalse(prefs.backgroundSyncAllowed)
        prefs.finishSetup()
        assertEquals(SetupState.COMPLETE, prefs.setupState)
        assertTrue(prefs.setupSourcesReady)
        assertTrue(prefs.backgroundSyncAllowed)
        assertTrue(prefs.siteOffered)
        assertTrue(prefs.knobSetupShown)
    }

    @Test fun existingInstallRetainsModeModelAndSafetySettings() {
        prefs.robotId = RobotProfiles.MC_CONNECT.id
        prefs.mode = Prefs.Mode.HARDWARE
        prefs.requireBowl = true
        prefs.invertBowl = true
        prefs.recipeLanguage = "de-DE"
        prefs.initializeSetup(updated = false)
        assertEquals(SetupState.LEGACY, prefs.setupState)
        assertTrue(prefs.setupSourcesReady)
        assertTrue(prefs.remoteStart)
        prefs.startSetup()
        assertEquals(SetupStep.WELCOME, prefs.setupStep)
        assertEquals(Prefs.Mode.HARDWARE, prefs.mode)
        assertTrue(prefs.robotConfirmed)
        assertTrue(prefs.requireBowl)
        assertTrue(prefs.invertBowl)
        assertEquals("de-DE", prefs.recipeLanguage)
        assertTrue(prefs.setupSourcesReady)
        assertTrue(prefs.reviewingSetup)
        prefs.pauseSetup()
        assertEquals(SetupState.LEGACY, prefs.setupState)
    }

    @Test fun reopeningCompletedSetupDoesNotBecomeAnUnfinishedSetup() {
        prefs.initializeSetup(updated = false)
        prefs.finishSetup()
        prefs.startSetup()
        assertTrue(prefs.reviewingSetup)
        prefs.setupStep = SetupStep.RECIPES
        // The review marker survives reopening the preferences wrapper and application initialization.
        prefs.initializeSetup(updated = true)
        assertTrue(prefs.reviewingSetup)
        prefs.pauseSetup()
        assertEquals(SetupState.COMPLETE, prefs.setupState)
        assertTrue(prefs.setupSourcesReady)
        prefs.startSetup()
        assertEquals(SetupStep.WELCOME, prefs.setupStep)
        assertTrue(prefs.reviewingSetup)
    }

    @Test fun previousPausedReviewIsMigratedBackToCompleted() {
        prefs.initializeSetup(updated = true)
        context.getSharedPreferences("toque", Context.MODE_PRIVATE).edit()
            .putString("setupState", SetupState.PAUSED.name).commit()
        prefs.initializeSetup(updated = true)
        assertEquals(SetupState.COMPLETE, prefs.setupState)
        assertFalse(prefs.reviewingSetup)
    }

    @Test fun optionalHardwareCheckIsOnlyInRealMachineFlow() {
        assertFalse(SetupStep.CHECK in SetupStep.sequence(Prefs.Mode.DEMO, robot = true))
        assertFalse(SetupStep.CHECK in SetupStep.sequence(Prefs.Mode.TWIN, robot = true))
        val real = SetupStep.sequence(Prefs.Mode.HARDWARE, robot = true)
        assertEquals(SetupStep.CHECK, real[real.indexOf(SetupStep.ROBOT) + 1])
        assertEquals(SetupStep.KNOB, real[real.indexOf(SetupStep.CHECK) + 1])
    }

    @Test fun demoSkipsKnobEvenWithAModelAndOldModeStepResumesOnRobot() {
        assertFalse(SetupStep.KNOB in SetupStep.sequence(Prefs.Mode.DEMO, robot = false))
        assertFalse(SetupStep.KNOB in SetupStep.sequence(Prefs.Mode.DEMO, robot = true))
        assertTrue(SetupStep.KNOB in SetupStep.sequence(Prefs.Mode.TWIN, robot = true))
        assertFalse(SetupStep.KNOB in SetupStep.sequence(Prefs.Mode.TWIN, robot = false))
        assertEquals(SetupStep.ROBOT, SetupStep.read("MODE"))
    }

    @Test fun oldSyncStepResumesOnRecipes() {
        assertEquals(SetupStep.RECIPES, SetupStep.read("SYNC"))
    }

    @Test fun packageUpdateWithoutPriorWizardStateDoesNotTriggerSetup() {
        prefs.initializeSetup(updated = true)
        assertEquals(SetupState.LEGACY, prefs.setupState)
        assertTrue(prefs.setupSourcesReady)
    }
}
