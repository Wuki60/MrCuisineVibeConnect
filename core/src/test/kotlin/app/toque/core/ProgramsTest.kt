package app.toque.core

import app.toque.core.machine.JobKind
import app.toque.core.machine.Programs
import app.toque.core.machine.SafetyPolicy
import app.toque.core.machine.WaitFor
import app.toque.core.protocol.Operation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgramsTest {
    @Test fun cleaningIsAValidColdRamp() {
        val job = Programs.clean()
        assertEquals(JobKind.MANUAL, job.kind)
        assertEquals(listOf(4, 6, 8, 10), job.phases.map { it.setting.speed })
        assertTrue(job.phases.none { it.setting.heated })
        assertEquals(90_000L, job.totalMs)
        assertTrue(SafetyPolicy.checkJob(job, null).isEmpty())
        // Bol encore chaud : la vitesse 4 demande une confirmation, comme pour tout mixage chaud.
        assertTrue(SafetyPolicy.checkJob(job, 70).any { it.code == SafetyPolicy.HOT_BLEND })
        for (ms in longArrayOf(60_000L, 180_000L)) assertTrue(SafetyPolicy.checkJob(Programs.clean(ms), null).isEmpty())
    }

    @Test fun soupCooksThenPausesForHotBlendConfirmation() {
        val job = Programs.soup()
        assertEquals(JobKind.MANUAL, job.kind)
        assertEquals("Soupe", job.label)
        assertEquals(listOf(1, 8, 9, 10), job.phases.map { it.setting.speed })
        assertEquals(listOf(12, 0, 0, 0), job.phases.map { it.setting.temperatureLevel })
        assertEquals(listOf(35 * 60_000L, 10_000L, 10_000L, 10_000L), job.phases.map { it.durationMs })
        assertEquals(WaitFor.BLEND, job.phases[1].waitFor)
        assertTrue(job.phases.filterIndexed { i, _ -> i != 1 }.all { it.waitFor == WaitFor.NONE })
        assertFalse(job.hotBlendConfirmed)
        assertEquals(35 * 60_000L + 30_000L, job.totalMs)
        assertTrue(SafetyPolicy.checkJob(job, 20).isEmpty())
        // Bol chaud : la reprise avant mixage passe par la confirmation habituelle de SafetyPolicy.
        assertTrue(SafetyPolicy.checkJob(job, 90).any { it.code == SafetyPolicy.HOT_BLEND })
        assertTrue(SafetyPolicy.checkJob(job.copy(hotBlendConfirmed = true), 90).isEmpty())
        for (ms in longArrayOf(10 * 60_000L, 45 * 60_000L)) assertTrue(SafetyPolicy.checkJob(Programs.soup(ms), 20).isEmpty())
        val tooFast = Programs.soup().copy(
            phases = listOf(Programs.soup().phases[0], Programs.soup().phases[1].copy(durationMs = 16 * 60_000L)),
            totalMs = 35 * 60_000L + 16 * 60_000L,
        )
        assertTrue(SafetyPolicy.checkJob(tooFast, 20).any { it.code == "too_long" })
    }

    @Test fun pureeSteamsThenPausesForTransferAndHotBlendConfirmation() {
        val job = Programs.puree()
        assertEquals(JobKind.MANUAL, job.kind)
        assertEquals("Purée", job.label)
        assertEquals(listOf(0, 8, 9), job.phases.map { it.setting.speed })
        assertEquals(listOf(17, 0, 0), job.phases.map { it.setting.temperatureLevel })
        assertEquals(listOf(20 * 60_000L, 10_000L, 5_000L), job.phases.map { it.durationMs })
        assertEquals(Operation.STEAM, job.phases[0].setting.operation)
        assertEquals(WaitFor.TRANSFER, job.phases[1].waitFor)
        assertEquals(WaitFor.NONE, job.phases[2].waitFor)
        assertFalse(job.hotBlendConfirmed)
        assertEquals(20 * 60_000L + 15_000L, job.totalMs)
        assertTrue(SafetyPolicy.checkJob(job, 20).isEmpty())
        assertTrue(SafetyPolicy.checkJob(job, 90).any { it.code == SafetyPolicy.HOT_BLEND })
        assertTrue(SafetyPolicy.checkJob(job.copy(hotBlendConfirmed = true), 90).isEmpty())
        for (ms in longArrayOf(10 * 60_000L, 45 * 60_000L)) assertTrue(SafetyPolicy.checkJob(Programs.puree(ms), 20).isEmpty())
        val tooFast = Programs.puree().copy(
            phases = listOf(Programs.puree().phases[0], Programs.puree().phases[1].copy(durationMs = 16 * 60_000L)),
            totalMs = 20 * 60_000L + 16 * 60_000L,
        )
        assertTrue(SafetyPolicy.checkJob(tooFast, 20).any { it.code == "too_long" })
    }

    @Test fun compoteCooksThenPausesForHotBlendConfirmation() {
        val job = Programs.compote()
        assertEquals(JobKind.MANUAL, job.kind)
        assertEquals("Compote", job.label)
        assertEquals(listOf(1, 8, 9), job.phases.map { it.setting.speed })
        assertEquals(listOf(12, 0, 0), job.phases.map { it.setting.temperatureLevel })
        assertEquals(listOf(10 * 60_000L, 10_000L, 5_000L), job.phases.map { it.durationMs })
        assertEquals(WaitFor.BLEND, job.phases[1].waitFor)
        assertFalse(job.hotBlendConfirmed)
        assertEquals(10 * 60_000L + 15_000L, job.totalMs)
        assertTrue(SafetyPolicy.checkJob(job, 20).isEmpty())
        assertTrue(SafetyPolicy.checkJob(job, 90).any { it.code == SafetyPolicy.HOT_BLEND })
        assertTrue(SafetyPolicy.checkJob(job.copy(hotBlendConfirmed = true), 90).isEmpty())
        assertTrue(SafetyPolicy.checkJob(Programs.compote(30 * 60_000L), 20).isEmpty())
    }

    @Test fun rinseRecipeIsFoundInEveryLanguage() {
        assertTrue(Programs.isRinseRecipe("*Rinçage"))
        assertTrue(Programs.isRinseRecipe("*Limpieza"))
        assertTrue(Programs.isRinseRecipe("Reinigung"))
        assertFalse(Programs.isRinseRecipe("Rinçage des légumes"))
        assertFalse(Programs.isRinseRecipe("Velouté de potimarron"))
    }
}
