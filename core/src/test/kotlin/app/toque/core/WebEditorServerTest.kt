package app.toque.core

import app.toque.core.json.Json
import app.toque.core.json.list
import app.toque.core.json.obj
import app.toque.core.json.str
import app.toque.core.machine.Accessory
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.StepProgram
import app.toque.core.recipes.UserRecipes
import app.toque.core.recipes.WebEditorBridge
import app.toque.core.recipes.WebEditorServer
import app.toque.core.robot.RobotProfiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class WebEditorServerTest {
    private val stored = LinkedHashMap<String, Recipe>()
    private val images = LinkedHashMap<String, ByteArray>()
    private var fetchedUrl: String? = null
    private var htmlResponse: String = ""
    private lateinit var server: WebEditorServer

    @Before fun start() {
        RobotProfiles.active = RobotProfiles.MC_SMART
        stored.clear()
        images.clear()
        fetchedUrl = null
        htmlResponse = """<html><head><script type="application/ld+json">{
            "@context":"https://schema.org","@type":"Recipe",
            "name":"Quick Leek Soup",
            "recipeYield":"4",
            "recipeCategory":"Soup",
            "author":"Chef",
            "recipeIngredient":["500 g leeks","600 g water"],
            "recipeInstructions":[{"@type":"HowToStep","text":"Cook 15 min/100°C/speed 1."}]
        }</script></head></html>"""
        server = WebEditorServer(object : WebEditorBridge {
            override val accessCode: String = "AB12-CD34"
            override fun listUserRecipes(): List<Recipe> = stored.values.toList()
            override fun getRecipe(id: String): Recipe? = stored[id]
            override fun readImage(id: String): ByteArray? = images[id]
            override fun saveRecipe(recipe: Recipe, imageUrl: String?, removeImage: Boolean): String? {
                var r = recipe
                if (removeImage) {
                    images.remove(recipe.id)
                    r = r.copy(image = "")
                } else if (!imageUrl.isNullOrBlank()) {
                    images[recipe.id] = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
                    r = r.copy(image = "${recipe.id}.jpg")
                }
                stored[r.id] = r
                return null
            }
            override fun deleteRecipe(id: String) { stored.remove(id); images.remove(id) }
            override fun fetchUrl(url: String): String { fetchedUrl = url; return htmlResponse }
            override fun log(message: String) {}
        }, port = 0)
        server.start()
    }

    @After fun stop() {
        server.stop()
        RobotProfiles.active = RobotProfiles.MC_CONNECT
    }

    private fun request(method: String, path: String, body: String? = null, code: String? = null): Triple<Int, String, Map<String, List<String>>> {
        val conn = (URL("http://127.0.0.1:${server.boundPort}$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 5_000
            if (code != null) setRequestProperty("X-Toque-Code", code)
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
        }
        val status = conn.responseCode
        val headers = conn.headerFields
        val stream = if (status in 200..399) conn.inputStream else conn.errorStream
        val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        conn.disconnect()
        return Triple(status, text, headers)
    }

    @Test fun indexSecurityHeadersSafeJsAndAuthGuard() {
        val (idxStatus, idxBody, hdrs) = request("GET", "/")
        assertEquals(200, idxStatus)
        assertTrue(idxBody.contains("Web Recipe Editor"))
        val csp = hdrs.entries.firstOrNull { it.key.equals("Content-Security-Policy", true) }?.value?.firstOrNull().orEmpty()
        assertTrue("CSP must enforce script-src 'self'", csp.contains("script-src 'self'"))

        val (jsStatus, jsBody, _) = request("GET", "/app.js")
        assertEquals(200, jsStatus)
        assertFalse("JS must not use innerHTML", jsBody.contains("innerHTML"))
        assertFalse("JS must not use inline onclick", jsBody.contains("onclick="))

        val (noAuth, _, _) = request("GET", "/api/recipes")
        assertEquals(401, noAuth)
        val (badAuth, _, _) = request("GET", "/api/recipes", code = "WRONG")
        assertEquals(401, badAuth)
        val (okAuth, okBody, _) = request("GET", "/api/recipes", code = "ab12cd34")
        assertEquals(200, okAuth)
        assertEquals(0, Json.parse(okBody).obj()["recipes"].list().size)
    }

    @Test fun parsePreviewSaveEditRoundTripAndStrictIdValidation() {
        val paste = Json.write(mapOf("text" to """
            Tomato Soup
            Serves 4
            Ingredients:
            500 g tomatoes
            Method:
            1. Chop 5 sec/speed 5.
            2. Cook 15 min/100°C/reverse/speed 1.
        """.trimIndent()))
        val (pCode, pBody, _) = request("POST", "/api/parse-text", paste, code = "AB12-CD34")
        assertEquals(200, pCode)
        val parsed = Json.parse(pBody).obj()
        assertEquals("Tomato Soup", parsed.str("title"))
        // H9: steps returned to browser contain no internal <nobr> markers
        val rawSteps = parsed["steps"].list().map { it as String }
        assertTrue(rawSteps.none { it.contains("<nobr>") })

        // H9: live /api/preview converts edited plain text identically to /api/save
        val previewReq = Json.write(mapOf(
            "title" to "Tomato Soup",
            "steps" to listOf("Cook 5 min/90°C/speed 2."),
        ))
        val (prevCode, prevBody, _) = request("POST", "/api/preview", previewReq, code = "AB12-CD34")
        assertEquals(200, prevCode)
        assertTrue(Json.parse(prevBody).obj()["convertedSteps"].list()[0].obj().str("machine")!!.contains("90"))

        // M7: save preserves category, author, image
        val savePayload = Json.write(mapOf(
            "title" to "Tomato Soup",
            "category" to "Soups",
            "author" to "Dan",
            "servings" to 4,
            "imageUrl" to "https://example.org/soup.jpg",
            "ingredients" to listOf("500 g tomatoes"),
            "steps" to listOf("Chop 5 sec/speed 5.", "Cook 15 min/100°C/reverse/speed 1."),
        ))
        val (sCode, sBody, _) = request("POST", "/api/save", savePayload, code = "AB12-CD34")
        assertEquals(200, sCode)
        val savedId = Json.parse(sBody).obj().str("id")!!
        assertTrue(UserRecipes.isValidUserId(savedId))
        val saved = stored[savedId]!!
        assertEquals("Soups", saved.category)
        assertEquals("Dan", saved.author)
        assertEquals("$savedId.jpg", saved.image)
        assertEquals(2, saved.machineSteps)

        // Image retrieval endpoint
        val (imgCode, _, _) = request("GET", "/api/recipes/$savedId/image?code=AB12-CD34")
        assertEquals(200, imgCode)

        // H8/H9: lossless structured Edit round-trip preserving whisk, weigh, reviewAlone, metadata, and existing image
        val editPayload = Json.write(mapOf(
            "id" to savedId,
            "title" to "Tomato Soup v2",
            "category" to "Soups",
            "author" to "Dan",
            "servings" to 6,
            "notes" to "Family favourite",
            "ingredients" to listOf("600 g tomatoes"),
            "structuredSteps" to listOf(
                mapOf(
                    "text" to "Whip cream gently",
                    "machine" to mapOf("program" to "manual", "seconds" to 60, "speed" to 3, "tempC" to 0, "reverse" to false, "accessory" to "whisk"),
                    "weigh" to mapOf("grams" to 250, "label" to "cream"),
                    "needsReview" to true,
                    "reviewAlone" to true,
                ),
            ),
        ))
        val (eCode, _, _) = request("POST", "/api/save", editPayload, code = "AB12-CD34")
        assertEquals(200, eCode)
        val updated = stored[savedId]!!
        assertEquals("Tomato Soup v2", updated.title)
        assertEquals("Soups", updated.category)
        assertEquals("Dan", updated.author)
        assertEquals("Family favourite", updated.notes)
        assertEquals("$savedId.jpg", updated.image) // retained!
        assertEquals(Accessory.WHISK, updated.steps[0].machine!!.accessory)
        assertEquals(250, updated.steps[0].weigh!!.grams)
        assertTrue(updated.steps[0].needsReview)
        assertTrue(updated.steps[0].reviewAlone)

        // Metadata-only edit (even if client sends false for review flags) must NOT downgrade review flags
        val metaOnly = Json.write(mapOf(
            "id" to savedId,
            "title" to "Tomato Soup v3",
            "ingredients" to listOf("600 g tomatoes"),
            "structuredSteps" to listOf(
                mapOf(
                    "text" to "Whip cream gently",
                    "machine" to mapOf("program" to "manuel", "seconds" to 60, "speed" to 3, "tempC" to 0, "reverse" to false, "accessory" to "whisk"),
                    "weigh" to mapOf("grams" to 250, "label" to "cream"),
                    "needsReview" to false,
                    "reviewAlone" to false,
                ),
            ),
        ))
        val (mCode, _, _) = request("POST", "/api/save", metaOnly, code = "AB12-CD34")
        assertEquals(200, mCode)
        assertTrue(stored[savedId]!!.steps[0].needsReview)
        assertTrue(stored[savedId]!!.steps[0].reviewAlone)

        // H10: invalid structured machine step (whisk at speed 8) rejected with 400
        val badEdit = Json.write(mapOf(
            "id" to savedId,
            "title" to "Bad",
            "structuredSteps" to listOf(
                mapOf("text" to "Unsafe", "machine" to mapOf("program" to "manual", "seconds" to 30, "speed" to 8, "accessory" to "whisk")),
            ),
        ))
        val (badEditCode, _, _) = request("POST", "/api/save", badEdit, code = "AB12-CD34")
        assertEquals(400, badEditCode)

        // H3: strict ID validation & non-existent update rejection
        val (travCode, _, _) = request("POST", "/api/save", Json.write(mapOf("id" to "perso-../evil", "title" to "X", "steps" to listOf("Hi"))), code = "AB12-CD34")
        assertEquals(400, travCode)
        val (missCode, _, _) = request("POST", "/api/save", Json.write(mapOf("id" to "perso-does-not-exist", "title" to "X", "steps" to listOf("Hi"))), code = "AB12-CD34")
        assertEquals(404, missCode)
        val (badDel, _, _) = request("DELETE", "/api/recipes/lidl-123", code = "AB12-CD34")
        assertEquals(400, badDel)

        val (delCode, _, _) = request("DELETE", "/api/recipes/$savedId", code = "AB12-CD34")
        assertEquals(200, delCode)
        assertFalse(stored.containsKey(savedId))
    }

    @Test fun parseUrlRejectsSsrfAndImportsSchemaOrg() {
        val (ssrfCode, _, _) = request("POST", "/api/parse-url", Json.write(mapOf("url" to "http://127.0.0.1:8080/secret")), code = "AB12-CD34")
        assertEquals(400, ssrfCode)
        assertEquals(null, fetchedUrl)

        val (privCode, _, _) = request("POST", "/api/parse-url", Json.write(mapOf("url" to "http://192.168.1.10:8123/")), code = "AB12-CD34")
        assertEquals(400, privCode)

        val (okCode, okBody, _) = request("POST", "/api/parse-url", Json.write(mapOf("url" to "https://www.cookomix.com/recettes/soupe/")), code = "AB12-CD34")
        assertEquals(200, okCode)
        assertEquals("https://www.cookomix.com/recettes/soupe/", fetchedUrl)
        val obj = Json.parse(okBody).obj()
        assertEquals("Quick Leek Soup", obj.str("title"))
        assertEquals("Soup", obj.str("category"))
        assertEquals("Chef", obj.str("author"))
    }

    @Test fun bulkImportDataJsonPreservesTopLevelStepsServingsAndMachine() {
        val json = """[{"id":"tm-1","name":"Curry","servings":4,"ingredients":["200 g rice"],"steps":[{"text":"Cook 12 min/100°C/speed 1"}]}]"""
        val (code, body, _) = request("POST", "/api/import-json", json, code = "AB12-CD34")
        assertEquals(200, code)
        val obj = Json.parse(body).obj()
        assertEquals(1, (obj["imported"] as Number).toInt())
        val r = stored.values.single()
        assertEquals("Curry", r.title)
        assertEquals(4, r.servings)
        assertEquals(1, r.ingredients.single().items.size)
        assertEquals(1, r.steps.size)
        assertNotNull(r.steps[0].machine)
        assertEquals(StepProgram.MANUAL, r.steps[0].machine!!.program)
        assertEquals(720, r.steps[0].machine!!.seconds)
        assertEquals(100, r.steps[0].machine!!.tempC)
        assertEquals(1, r.steps[0].machine!!.speed)
    }
}
