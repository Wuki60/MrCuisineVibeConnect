package app.toque.core

import app.toque.core.recipes.StepProgram
import app.toque.core.recipes.ThermomixImport
import app.toque.core.recipes.UserRecipes
import app.toque.core.robot.RobotProfiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ThermomixImportTest {
    @Before fun setUp() {
        RobotProfiles.active = RobotProfiles.MC_SMART
    }

    @After fun tearDown() {
        RobotProfiles.active = RobotProfiles.MC_CONNECT
    }

    @Test fun englishAndFrenchPastedThermomixRecipesConvertSafely() {
        val en = """
            Tomato Soup
            Serves 4
            Ingredients:
            500 g tomatoes
            1 tbsp olive oil
            Method:
            1. Add 500 g tomatoes and chop 5 sec/speed 5.
            2. Cook 20 min/100°C/reverse/speed spoon.
            3. Steam 15 min/Varoma/speed 1.
            4. Knead dough 3 min/dough.
            5. Bake in the oven 20 min/180°C.
        """.trimIndent()
        val draft = ThermomixImport.fromPastedText(en)
        assertEquals("Tomato Soup", draft.title)
        assertEquals(4, draft.servings)
        assertEquals(2, draft.ingredients.size)
        val r = ThermomixImport.toUserRecipe(draft)
        assertTrue(UserRecipes.isUser(r.id))
        assertTrue("Thermomix" in r.tags)
        // Step 1: 5s speed 5
        val s0 = r.steps[0].machine!!
        assertEquals(StepProgram.MANUAL, s0.program)
        assertEquals(5, s0.seconds)
        assertEquals(5, s0.speed)
        // Step 2: 20 min 100°C reverse speed 1
        val s1 = r.steps[1].machine!!
        assertEquals(1200, s1.seconds)
        assertEquals(100, s1.tempC)
        assertEquals(1, s1.speed)
        assertTrue(s1.reverse)
        // Step 3: Varoma -> Steam 120°C
        val s2 = r.steps[2].machine!!
        assertEquals(StepProgram.STEAM, s2.program)
        assertEquals(120, s2.tempC)
        // Step 4: 3 min dough -> split into 2 min + 1 min knead
        assertEquals(StepProgram.KNEAD, r.steps[3].machine!!.program)
        assertEquals(120, r.steps[3].machine!!.seconds)
        assertEquals(StepProgram.KNEAD, r.steps[4].machine!!.program)
        assertEquals(60, r.steps[4].machine!!.seconds)
        // Step 5: oven step must NOT get a machine setting
        assertEquals(null, r.steps.last().machine)
    }

    @Test fun safetyCapsApplyOnHeatedAndHighSpeedThermomixSteps() {
        val hotFast = ThermomixImport.convertSetting("10 min/98°C/vitesse 6")
        val mc = hotFast.machines.single()
        assertEquals(95, mc.tempC)
        assertEquals(3, mc.speed)
        assertTrue(hotFast.review)

        val longFast = ThermomixImport.convertSetting("20 min/speed 8")
        assertEquals(600, longFast.machines.single().seconds)
        assertTrue(longFast.review)
    }

    @Test fun schemaOrgJsonLdHtmlExtractsRecipeAndStripsThermomixTitle() {
        val html = """
            <html><head><script type="application/ld+json">
            {
              "@context": "https://schema.org",
              "@type": "Recipe",
              "name": "Risotto au Thermomix",
              "recipeYield": "4 servings",
              "prepTime": "PT10M",
              "totalTime": "PT30M",
              "image": "https://example.com/risotto.jpg",
              "recipeIngredient": ["300 g arborio rice", "800 g stock"],
              "recipeInstructions": [
                {"@type": "HowToStep", "text": "Mettre 300 g de riz dans le bol du Thermomix."},
                {"@type": "HowToStep", "text": "Cuire 18 min/100°C/sens inverse/vit. mijotage."}
              ]
            }
            </script></head></html>
        """.trimIndent()
        val d = ThermomixImport.fromHtml(html)
        assertNotNull(d)
        assertEquals("Risotto", d!!.title)
        assertEquals(4, d.servings)
        assertEquals(10, d.prepMinutes)
        assertEquals(30, d.totalMinutes)
        assertEquals("https://example.com/risotto.jpg", d.imageUrl)
        val r = ThermomixImport.toUserRecipe(d)
        assertEquals(300, r.steps[0].weigh?.grams)
        assertEquals(100, r.steps[1].machine?.tempC)
        assertEquals(1, r.steps[1].machine?.speed)
        assertTrue(r.steps[1].machine?.reverse == true)
    }

    @Test fun dataJsonBulkImportProducesUserRecipes() {
        val json = """
            [
              {
                "id": "soup1",
                "title": "Carrot soup",
                "author": "Grandma",
                "ingredients": ["300 g carrots", "500 g water"],
                "schema": {
                  "recipeYield": "4 servings",
                  "recipeInstructions": [
                    {"@type": "HowToStep", "text": "Chop <nobr>5 sec/vitesse 5</nobr>."},
                    {"@type": "HowToStep", "text": "Add water", "weigh": {"label": "water", "grams": 500}}
                  ]
                }
              }
            ]
        """.trimIndent()
        val (recipes, bad) = ThermomixImport.parseDataJson(json)
        assertEquals(0, bad)
        assertEquals(1, recipes.size)
        assertTrue(recipes[0].id.startsWith("perso-tmx-soup1-"))
        assertTrue(UserRecipes.isValidUserId(recipes[0].id))
        assertEquals(5, recipes[0].steps[0].machine?.speed)
        assertEquals(500, recipes[0].steps[1].weigh?.grams)
    }

    @Test fun ssrfGuardBlocksLocalAndPrivateUrls() {
        assertTrue(ThermomixImport.isAllowedPublicUrl("https://www.cookomix.com/recettes/risotto/"))
        assertTrue(ThermomixImport.isAllowedPublicUrl("http://example.org/recipe.html"))
        assertFalse(ThermomixImport.isAllowedPublicUrl("http://192.168.1.10:8123/"))
        assertFalse(ThermomixImport.isAllowedPublicUrl("http://127.0.0.1:8088/"))
        assertFalse(ThermomixImport.isAllowedPublicUrl("http://100.64.0.1/"))
        assertFalse(ThermomixImport.isAllowedPublicUrl("http://localhost/test"))
        assertFalse(ThermomixImport.isAllowedPublicUrl("http://user:pass@example.org/"))
        assertFalse(ThermomixImport.isAllowedPublicUrl("https://example.org:8443/"))
        assertFalse(ThermomixImport.isAllowedPublicUrl("file:///etc/passwd"))

        assertFalse(ThermomixImport.isPublicInetAddress(java.net.InetAddress.getByName("127.0.0.1")))
        assertFalse(ThermomixImport.isPublicInetAddress(java.net.InetAddress.getByName("100.64.1.2")))
        assertFalse(ThermomixImport.isPublicInetAddress(java.net.InetAddress.getByName("192.168.1.1")))
        assertFalse(ThermomixImport.isPublicInetAddress(java.net.InetAddress.getByName("::1")))
        assertFalse(ThermomixImport.isPublicInetAddress(java.net.InetAddress.getByName("fc00::1")))
        assertFalse(ThermomixImport.isPublicInetAddress(java.net.InetAddress.getByName("fe80::1")))
        assertFalse(ThermomixImport.isPublicInetAddress(java.net.InetAddress.getByName("::ffff:127.0.0.1")))
        assertTrue(ThermomixImport.isPublicInetAddress(java.net.InetAddress.getByName("93.184.216.34")))
    }

    @Test fun whiskPersistenceAndIncompatibleProgramRejection() {
        val text = """
            Whipped Cream Test
            Serves 4
            Method:
            1. Fit the butterfly whisk.
            2. Mix 20 sec/speed 8.
            3. Pulse Turbo/2 times.
            4. Remove the butterfly whisk.
            5. Chop 10 sec/speed 8.
        """.trimIndent()
        val r = ThermomixImport.toUserRecipe(ThermomixImport.fromPastedText(text))
        val mixStep = r.steps.first { it.machine != null }
        assertEquals(app.toque.core.machine.Accessory.WHISK, mixStep.machine!!.accessory)
        assertEquals(4, mixStep.machine!!.speed)
        assertFalse(r.steps.any { it.machine?.program == StepProgram.TURBO })
        val chopStep = r.steps.last { it.machine != null }
        assertEquals(app.toque.core.machine.Accessory.BLADE, chopStep.machine!!.accessory)
        assertEquals(8, chopStep.machine!!.speed)

        // Negated whisk removal ("Do not remove the butterfly whisk") keeps whisk fitted
        val negText = """
            Negated Whisk
            Method:
            1. Fit the butterfly whisk.
            2. Do not remove the butterfly whisk. Mix 15 sec/speed 7.
        """.trimIndent()
        val neg = ThermomixImport.toUserRecipe(ThermomixImport.fromPastedText(negText))
        val negStep = neg.steps.first { it.machine != null }
        assertEquals(app.toque.core.machine.Accessory.WHISK, negStep.machine!!.accessory)
        assertEquals(4, negStep.machine!!.speed)

        // Native JSON: whisk fitted in step 1 blocks unsafe speed 8 and Turbo in steps 2-3 even without accessory field
        val nativeJson = """
            [
              {
                "id": "whisk-native",
                "title": "Native Whisk Safety",
                "steps": [
                  {"text": "Fit the butterfly whisk."},
                  {"text": "Mix at speed 8.", "machine": {"program": "manual", "seconds": 20, "speed": 8}},
                  {"text": "Pulse Turbo.", "machine": {"program": "turbo", "pulses": 2}}
                ]
              }
            ]
        """.trimIndent()
        val (natList, _) = ThermomixImport.parseDataJson(nativeJson)
        assertEquals(1, natList.size)
        assertEquals("speed 8 without accessory while whisk fitted must be rejected", null, natList[0].steps[1].machine)
        assertEquals("Turbo without accessory while whisk fitted must be rejected", null, natList[0].steps[2].machine)
    }

    @Test fun dataJsonValidatesNativeStepsAndAvoidsIdCollisions() {
        val json = """
            [
              {
                "id": "a/b",
                "name": "Top-Level Curry",
                "servings": 4,
                "ingredients": ["200 g rice"],
                "steps": [
                  {"text": "Cook 12 min/100°C/speed 1"},
                  {"text": "Bad prog", "machine": {"program": "warp_drive", "seconds": 30, "speed": 2}},
                  {"text": "Bad whisk", "machine": {"program": "manual", "seconds": 30, "speed": 9, "accessory": "whisk"}}
                ]
              },
              {
                "id": "a b",
                "name": "Other Curry",
                "servings": 2,
                "steps": [{"text": "Simmer 5 min/90°C/speed 1"}]
              },
              {
                "id": "empty-1",
                "name": "No Steps",
                "steps": []
              }
            ]
        """.trimIndent()
        val (recipes, skipped) = ThermomixImport.parseDataJson(json)
        assertEquals(2, recipes.size)
        assertEquals(1, skipped)
        assertTrue(recipes[0].id != recipes[1].id)
        assertTrue(UserRecipes.isValidUserId(recipes[0].id))
        assertTrue(UserRecipes.isValidUserId(recipes[1].id))
        assertEquals(4, recipes[0].servings)
        assertEquals(3, recipes[0].steps.size)
        assertEquals(100, recipes[0].steps[0].machine!!.tempC)
        assertEquals(null, recipes[0].steps[1].machine)
        assertEquals(null, recipes[0].steps[2].machine)
    }
}
