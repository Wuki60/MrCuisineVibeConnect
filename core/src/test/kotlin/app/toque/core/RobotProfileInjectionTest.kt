package app.toque.core

import app.toque.core.companion.ApiError
import app.toque.core.companion.CompanionApi
import app.toque.core.companion.CompanionHost
import app.toque.core.companion.CompanionHub
import app.toque.core.companion.EditorWire
import app.toque.core.companion.HttpRequest
import app.toque.core.companion.MemoryStore
import app.toque.core.companion.OwnStepEdits
import app.toque.core.companion.OwnStepsRead
import app.toque.core.companion.StartRequest
import app.toque.core.companion.StateWire
import app.toque.core.json.Json
import app.toque.core.recipes.OwnStepSettings
import app.toque.core.recipes.PermittedSetting
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeRules
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.StepProgram
import app.toque.core.recipes.StepSettings
import app.toque.core.recipes.StepText
import app.toque.core.recipes.UserRecipes
import app.toque.core.robot.RobotProfile
import app.toque.core.robot.RobotProfiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Injection explicite de [RobotProfile] dans `:core` : Connect et Smart fonctionnent chacun selon
 * le profil injecté sans jamais toucher à l'état global [RobotProfiles.active].
 */
class RobotProfileInjectionTest {

    @Test fun stepMachineViolationsAndRecipeRulesUseInjectedProfile() {
        val before = RobotProfiles.active
        RobotProfiles.active = RobotProfiles.MC_CONNECT
        try {
            val smartForty = StepMachine(program = StepProgram.MANUAL, seconds = 60, speed = 1, tempC = 40)
            assertTrue(smartForty.violations(RobotProfiles.MC_CONNECT).isNotEmpty())
            assertTrue(smartForty.violations(RobotProfiles.MC_SMART).isEmpty())

            val sousVide = StepMachine(program = StepProgram.SOUS_VIDE, seconds = 1800, tempC = 65)
            assertTrue(sousVide.violations(RobotProfiles.MC_CONNECT).isNotEmpty())
            assertTrue(sousVide.violations(RobotProfiles.MC_SMART).isEmpty())

            val step = Step("Cuire sous vide", machine = sousVide)
            assertNotNull(RecipeRules.step(step, robot = RobotProfiles.MC_CONNECT))
            assertNull(RecipeRules.step(step, robot = RobotProfiles.MC_SMART))

            val recipe = Recipe(id = "perso-sv", title = "Saumon", servings = 2, steps = listOf(step), source = RecipeSource.USER)
            assertNotNull(RecipeRules.check(recipe, robot = RobotProfiles.MC_CONNECT))
            assertNull(RecipeRules.check(recipe, robot = RobotProfiles.MC_SMART))
            assertNotNull(UserRecipes.problem(recipe, robot = RobotProfiles.MC_CONNECT))
            assertNull(UserRecipes.problem(recipe, robot = RobotProfiles.MC_SMART))

            assertEquals(RobotProfiles.MC_CONNECT, RobotProfiles.active)
        } finally {
            RobotProfiles.active = before
        }
    }

    @Test fun permittedSettingStepTextAndStepSettingsUseInjectedProfile() {
        val before = RobotProfiles.active
        RobotProfiles.active = RobotProfiles.MC_CONNECT
        try {
            val forty = StepMachine(program = StepProgram.MANUAL, seconds = 300, speed = 1, tempC = 40)
            // Sur le Connect, 40 °C est ramené à 37 °C ; sur le Smart, 40 °C est déjà permis (rien à proposer).
            assertEquals(37, PermittedSetting.of(forty, RobotProfiles.MC_CONNECT)?.tempC)
            assertNull(PermittedSetting.of(forty, RobotProfiles.MC_SMART))

            // StepText.propose propage le profil injecté jusqu'à violations() et PermittedSetting.
            val text = "5 min, 40 °C, vitesse 1"
            assertEquals(37, StepText.propose(text, RobotProfiles.MC_CONNECT)?.tempC)
            assertEquals(40, StepText.propose(text, RobotProfiles.MC_SMART)?.tempC)

            // StepSettings.refusal juge selon le profil injecté.
            val sousVide = StepMachine(program = StepProgram.SOUS_VIDE, seconds = 1800, tempC = 65)
            assertNotNull(StepSettings.refusal(sousVide, RobotProfiles.MC_CONNECT))
            assertNull(StepSettings.refusal(sousVide, RobotProfiles.MC_SMART))

            assertEquals(RobotProfiles.MC_CONNECT, RobotProfiles.active)
        } finally {
            RobotProfiles.active = before
        }
    }

    @Test fun ownStepSettingsAndEditsUseInjectedProfile() {
        val before = RobotProfiles.active
        RobotProfiles.active = RobotProfiles.MC_CONNECT
        try {
            val mealie = Recipe(
                id = "mealie-12345678-1234-1234-1234-1234567890ab",
                title = "Mijoté",
                servings = 4,
                steps = listOf(Step("Laisser mijoter doucement")),
                source = RecipeSource.MEALIE,
            )
            val key = OwnStepSettings.keys(mealie)[0]
            val read = OwnStepsRead(mealie, mealie, emptyMap())
            val slowCook = StepMachine(program = StepProgram.SLOW_COOK, seconds = 3600, tempC = 90)

            assertNotNull(OwnStepSettings.problem(mealie, 0, slowCook, RobotProfiles.MC_CONNECT))
            assertNull(OwnStepSettings.problem(mealie, 0, slowCook, RobotProfiles.MC_SMART))

            assertNotNull(OwnStepEdits.decide(read, 0, key, slowCook, clear = false, robot = RobotProfiles.MC_CONNECT).error)
            val ok = OwnStepEdits.decide(read, 0, key, slowCook, clear = false, robot = RobotProfiles.MC_SMART)
            assertNull(ok.error)
            assertTrue(ok.changed)

            assertEquals(RobotProfiles.MC_CONNECT, RobotProfiles.active)
        } finally {
            RobotProfiles.active = before
        }
    }

    @Test fun companionHubUsesInjectedProfileProviderDynamically() {
        val before = RobotProfiles.active
        RobotProfiles.active = RobotProfiles.MC_CONNECT
        try {
            var current: RobotProfile = RobotProfiles.MC_SMART
            val baseHost = FakeHost()
            val host = object : CompanionHost by baseHost {
                override val writesRecipes = true
                override val writesMachineSteps = true
            }
            val hub = CompanionHub(host, FakeCompanionClock(), MemoryStore(), java.util.Random(42), profileProvider = { current })
            baseHost.afterStart = { hub.updateMachine(Snaps.running()) }
            val api = CompanionApi(hub)
            val token = hub.pairing.pairWithCode(hub.pairing.open().code).token!!
            fun req(method: String, path: String, body: Any? = null): app.toque.core.companion.HttpResponse {
                val headers = linkedMapOf("host" to "192.168.0.12:8088", "authorization" to "Bearer $token")
                val bytes = if (body == null) ByteArray(0) else Json.write(body).toByteArray()
                if (body != null) headers["content-type"] = "application/json"
                return api.handle(HttpRequest(method, path, emptyMap(), headers, bytes, "192.168.0.20"))
            }
            @Suppress("UNCHECKED_CAST")
            fun json(r: app.toque.core.companion.HttpResponse) = Json.parse(String(r.body, Charsets.UTF_8)) as Map<String, Any?>

            hub.updateMachine(Snaps.idle())
            hub.setRemoteStart(true)

            // Hub configuré en Smart alors que RobotProfiles.active reste Connect.
            val smartState = StateWire.fromMap(json(req("GET", "/api/state")))
            assertEquals("mc-smart", smartState.robot.model)
            assertFalse(smartState.limits.heatNoStir)
            assertFalse(smartState.machine.tempKnown)

            val smartEditor = EditorWire.fromMap(json(req("GET", "/api/editor")))
            assertTrue(smartEditor.settings!!.kinds.any { it.program == StepProgram.SOUS_VIDE.key })

            // Chauffe sans mélange refusée sur le hub Smart (speed_min).
            val heatNoStir = StartRequest(seconds = 60, tempC = 50, speed = 0).toMap()
            val startSmart = req("POST", "/api/machine/start", heatNoStir)
            assertEquals(409, startSmart.status)
            assertEquals("speed_min", ApiError.fromMap(json(startSmart)).code)

            // Changement dynamique du fournisseur sur le même CompanionHub : passe en Connect.
            current = RobotProfiles.MC_CONNECT
            val connectState = StateWire.fromMap(json(req("GET", "/api/state")))
            assertEquals("mc-connect", connectState.robot.model)
            assertTrue(connectState.limits.heatNoStir)
            assertTrue(connectState.machine.tempKnown)

            val connectEditor = EditorWire.fromMap(json(req("GET", "/api/editor")))
            assertFalse(connectEditor.settings!!.kinds.any { it.program == StepProgram.SOUS_VIDE.key })

            // La même chauffe sans mélange est maintenant acceptée sur le hub Connect.
            val startConnect = req("POST", "/api/machine/start", heatNoStir)
            assertEquals(200, startConnect.status)

            // L'état global n'a jamais bougé.
            assertEquals(RobotProfiles.MC_CONNECT, RobotProfiles.active)
        } finally {
            RobotProfiles.active = before
        }
    }
}
