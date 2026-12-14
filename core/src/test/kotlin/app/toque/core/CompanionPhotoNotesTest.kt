package app.toque.core

import app.toque.core.companion.AdjustCommand
import app.toque.core.companion.ApiError
import app.toque.core.companion.Base64Strict
import app.toque.core.companion.CatalogPageWire
import app.toque.core.companion.CatalogQuery
import app.toque.core.companion.CommandResult
import app.toque.core.companion.CompanionApi
import app.toque.core.companion.CompanionHost
import app.toque.core.companion.CompanionHub
import app.toque.core.companion.CookSession
import app.toque.core.companion.EditError
import app.toque.core.companion.HttpRequest
import app.toque.core.companion.HttpResponse
import app.toque.core.companion.ImageData
import app.toque.core.companion.MemoryStore
import app.toque.core.companion.PhotoSize
import app.toque.core.companion.RecipeDetail
import app.toque.core.companion.RecipeNotes
import app.toque.core.companion.WaitingFor
import app.toque.core.companion.client.CompanionClient
import app.toque.core.companion.client.CompanionException
import app.toque.core.json.Json
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.Random

/** Photo et notes d'une recette perso envoyées par le téléphone : routes, règles, bornes, ancien robot, fiche de la recette. */
class CompanionPhotoNotesTest {

    private class Host(val features: Boolean = true) : CompanionHost {
        val calls = ArrayList<String>()
        val photos = HashMap<String, Pair<ByteArray, String>>()
        val notes = HashMap<String, String>()
        /** Recette perso dont les notes sont déjà écrites : la fiche les rend. */
        var written: Recipe = CompanionData.veloute.copy(source = RecipeSource.USER, notes = "À servir chaud")

        override fun pause() = CommandResult.OK
        override fun resume(stillAllowed: () -> Boolean) = CommandResult.OK
        override fun stop() = CommandResult.OK
        override fun adjust(prepare: () -> AdjustCommand) = CommandResult.OK
        override fun tare() = CommandResult.OK
        override fun catalog(query: CatalogQuery): CatalogPageWire = CatalogPageWire()
        override fun recipe(id: String): Recipe? = if (id == written.id) written else CompanionData.byId[id]
        override fun image(recipeId: String): ImageData? = null
        override fun storedRecipe(id: String): Recipe? = recipe(id)

        override val writesPhotos get() = features
        override fun writePhoto(id: String, bytes: ByteArray, contentType: String): EditError? {
            calls += "photo:$id:$contentType:${bytes.size}"
            photos[id] = bytes to contentType
            return null
        }

        override val writesNotes get() = features
        override fun writeNotes(id: String, notes: String): EditError? {
            calls += "notes:$id"
            this.notes[id] = notes
            written = written.copy(notes = notes)
            return null
        }
    }

    private class Fixture(val host: Host = Host()) {
        val clock = FakeCompanionClock()
        val hub = CompanionHub(host, clock, MemoryStore(), Random(7))
        val api = CompanionApi(hub)

        fun pair(): String = hub.pairing.pairWithCode(hub.pairing.open().code).token!!

        fun req(method: String, path: String, token: String?, body: Any? = null): HttpResponse {
            val headers = linkedMapOf("host" to "192.168.0.12:8088")
            if (token != null) headers["authorization"] = "Bearer $token"
            val bytes = if (body == null) ByteArray(0) else Json.write(body).toByteArray()
            if (body != null) headers["content-type"] = "application/json"
            return api.handle(HttpRequest(method, path, emptyMap(), headers, bytes, "192.168.0.20"))
        }

        @Suppress("UNCHECKED_CAST")
        fun json(r: HttpResponse) = Json.parse(String(r.body, Charsets.UTF_8)) as Map<String, Any?>
        fun error(r: HttpResponse) = ApiError.fromMap(json(r))
        fun photo(t: String, id: String, bytes: ByteArray, type: String = "image/jpeg") =
            req("POST", "/api/recipes/$id/image", t, mapOf("type" to type, "data" to Base64Strict.encode(bytes)))
        fun notes(t: String, id: String, text: String) = req("POST", "/api/recipes/$id/notes", t, mapOf("notes" to text))
    }

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4, 5)

    // ------------------------------------------------------------------ base64

    @Test fun base64DecodesLikeTheStandardDecoderAndRefusesAnythingElse() {
        val rnd = Random(3)
        for (n in 0..64) {
            val b = ByteArray(n).also { rnd.nextBytes(it) }
            val text = java.util.Base64.getEncoder().encodeToString(b)
            assertEquals(text, Base64Strict.encode(b))
            if (n > 0) assertArrayEquals(b, Base64Strict.decode(text))
        }
        for (bad in listOf("", "abc", "ab=d", "a===", "AAA=A", "AA A", "AAAA\n", "AB==", "AAB=", "é/+=", "-_-_")) assertNull(bad, Base64Strict.decode(bad))
    }

    // ------------------------------------------------------------------ photo

    @Test fun aPairedPhoneSetsThePhotoOfAnOwnRecipe() {
        val f = Fixture()
        val t = f.pair()
        val rev = f.hub.currentRevision
        val r = f.photo(t, "perso-veloute", jpeg)
        assertEquals(200, r.status)
        assertEquals(true, f.json(r)["ok"])
        val (bytes, type) = f.host.photos.getValue("perso-veloute")
        assertArrayEquals(jpeg, bytes)
        assertEquals("image/jpeg", type)
        // Rien de l'état de la machine ne change.
        assertEquals(rev, f.hub.currentRevision)
        for (ok in CompanionApi.IMAGE_TYPES) assertEquals(ok, 200, f.photo(t, "perso-veloute", jpeg, ok).status)
    }

    @Test fun onlyOwnRecipesTakeAPhotoAndNeverWhileTheyCook() {
        val f = Fixture()
        val t = f.pair()
        val other = f.photo(t, "r1", jpeg)
        assertEquals(409, other.status)
        assertEquals("not_user", f.error(other).code)
        val unknown = f.photo(t, "perso-nope", jpeg)
        assertEquals(404, unknown.status)
        assertEquals("not_found", f.error(unknown).code)
        assertTrue(f.host.calls.isEmpty())

        f.hub.updateSession(CookSession.of(CompanionData.veloute, 0, waitingFor = WaitingFor.HAND))
        val cooking = f.photo(t, "perso-veloute", jpeg)
        assertEquals(409, cooking.status)
        assertEquals("cooking", f.error(cooking).code)
        assertTrue(f.host.calls.isEmpty())
    }

    @Test fun thePhotoBodyIsReadStrictlyAndBounded() {
        val f = Fixture()
        val t = f.pair()
        val ok = Base64Strict.encode(jpeg)
        for (bad in listOf<Map<String, Any?>>(emptyMap(), mapOf("type" to "image/jpeg"), mapOf("data" to ok),
                mapOf("type" to "image/gif", "data" to ok), mapOf("type" to 1, "data" to ok), mapOf("type" to "image/jpeg", "data" to 1),
                mapOf("type" to "image/jpeg", "data" to "not base64!"), mapOf("type" to "image/jpeg", "data" to ""),
                mapOf("type" to "image/jpeg", "data" to ok, "name" to "x")))
            assertEquals("$bad", 400, f.req("POST", "/api/recipes/perso-veloute/image", t, bad).status)
        assertTrue(f.host.calls.isEmpty())

        // 4 Mo pile passent, un octet de plus : 413 « too_large », sans que l'hôte soit appelé.
        val limit = ByteArray(CompanionApi.MAX_IMAGE_BYTES)
        assertEquals(200, f.photo(t, "perso-veloute", limit).status)
        val tooBig = f.photo(t, "perso-veloute", ByteArray(CompanionApi.MAX_IMAGE_BYTES + 1))
        assertEquals(413, tooBig.status)
        assertEquals("too_large", f.error(tooBig).code)
        assertEquals(1, f.host.calls.size)

        assertEquals(405, f.req("PUT", "/api/recipes/perso-veloute/image", t).status)
        assertEquals(401, f.req("POST", "/api/recipes/perso-veloute/image", null, mapOf("type" to "image/jpeg", "data" to ok)).status)
    }

    @Test fun thePhotoBodyGetsItsOwnLargerBoundOnlyWithAToken() {
        val f = Fixture()
        val auth = mapOf("authorization" to "Bearer x")
        val segments = listOf("api", "recipes", "perso-veloute", "image")
        // 4 Mo en base64 tiennent ; seulement pour cette route, et seulement avec un en-tête Authorization.
        val bound = f.api.maxBodyBytes("POST", segments, auth)
        assertNotNull(bound)
        assertTrue(bound!! >= (CompanionApi.MAX_IMAGE_BYTES + 2) / 3 * 4 + 64)
        assertNull(f.api.maxBodyBytes("POST", segments, emptyMap()))
        assertNull(f.api.maxBodyBytes("POST", listOf("api", "recipes", "perso-veloute", "notes"), auth))
        assertNull(f.api.maxBodyBytes("POST", listOf("api", "recipes", "perso-veloute", "favorite"), auth))
    }

    @Test fun aReadOnlyPhoneCannotSendAPhotoOrNotes() {
        val f = Fixture()
        val t = f.pair()
        val phone = f.hub.pairing.authenticate(t)!!
        f.hub.setPhoneReadOnly(phone.id, true)
        assertEquals(403, f.photo(t, "perso-veloute", jpeg).status)
        assertEquals(403, f.notes(t, "perso-veloute", "x").status)
        assertTrue(f.host.calls.isEmpty())
    }

    @Test fun photoSizesFitTheTabletMemory() {
        assertTrue(PhotoSize.accepts(4000, 3000))
        assertFalse(PhotoSize.accepts(0, 100))
        assertFalse(PhotoSize.accepts(PhotoSize.MAX_SOURCE_SIDE + 1, 10))
        assertFalse(PhotoSize.accepts(12_000, 12_000))
        // Jamais agrandie, proportions gardées.
        assertEquals(800 to 600, PhotoSize.fit(800, 600))
        assertEquals(1280 to 960, PhotoSize.fit(4000, 3000))
        assertEquals(960 to 1280, PhotoSize.fit(3000, 4000))
        assertEquals(1280 to 1, PhotoSize.fit(100_000, 1))
        // Le décodeur ne charge jamais plus de deux fois la taille utile sur le grand côté.
        for ((w, h) in listOf(640 to 480, 1280 to 800, 2559 to 100, 2560 to 100, 4000 to 3000, 16_000 to 4000)) {
            val s = PhotoSize.sampleSize(w, h)
            assertTrue("$w x $h", s >= 1 && (s and (s - 1)) == 0)
            val side = maxOf(w, h) / s
            assertTrue("$w x $h : $side", side >= minOf(maxOf(w, h), PhotoSize.MAX_SIDE) && side < 2 * PhotoSize.MAX_SIDE)
        }
    }

    // ------------------------------------------------------------------ notes

    @Test fun aPairedPhoneSetsAndClearsTheNotesOfAnOwnRecipe() {
        val f = Fixture()
        val t = f.pair()
        assertEquals(200, f.notes(t, "perso-veloute", "  Ajouter du cumin.\r\nServir chaud.  ").status)
        assertEquals("Ajouter du cumin.\nServir chaud.", f.host.notes["perso-veloute"])
        // La fiche de la recette porte les notes ; sans notes, le champ n'est pas écrit.
        assertEquals("Ajouter du cumin.\nServir chaud.", RecipeDetail.fromMap(f.json(f.req("GET", "/api/recipes/perso-veloute", t))).notes)
        assertEquals(200, f.notes(t, "perso-veloute", "").status)
        assertEquals("", f.host.notes["perso-veloute"])
        assertFalse(f.json(f.req("GET", "/api/recipes/perso-veloute", t)).containsKey("notes"))
    }

    @Test fun notesAreAnAdditiveFieldOfTheRecipeSheet() {
        val d = RecipeDetail(id = "x", title = "T", notes = "Une note")
        assertEquals("Une note", RecipeDetail.fromMap(Json.parse(Json.write(d.toMap())) as Map<String, Any?>).notes)
        // Un robot plus ancien ne l'écrit pas : lue vide ; sans notes, la fiche garde exactement ses anciennes clés.
        assertEquals("", RecipeDetail.fromMap(RecipeDetail(id = "x").toMap()).notes)
        assertFalse(RecipeDetail(id = "x").toMap().containsKey("notes"))
        // Les recettes qui ne sont pas à l'utilisateur (Lidl, communauté) ne portent pas de notes sur la fiche.
        val f = Fixture()
        val t = f.pair()
        assertFalse(f.json(f.req("GET", "/api/recipes/r1", t)).containsKey("notes"))
    }

    @Test fun notesArePlainTextWithALengthLimit() {
        assertEquals("a\nb\tc", RecipeNotes.check("a\r\nb\tc\r").text)
        assertEquals("", RecipeNotes.check(" \n ").text)
        assertEquals("é€😀", RecipeNotes.check("é€😀").text)
        assertEquals(400, RecipeNotes.check("a\u0000b").error!!.status)
        assertEquals(400, RecipeNotes.check("a\u001bb").error!!.status)
        assertNull(RecipeNotes.check("x".repeat(RecipeNotes.MAX_CHARS)).error)
        val long = RecipeNotes.check("x".repeat(RecipeNotes.MAX_CHARS + 1)).error!!
        assertEquals(422, long.status)
        assertEquals("too_long", long.code)

        val f = Fixture()
        val t = f.pair()
        assertEquals(200, f.notes(t, "perso-veloute", "x".repeat(RecipeNotes.MAX_CHARS)).status)
        val tooLong = f.notes(t, "perso-veloute", "x".repeat(RecipeNotes.MAX_CHARS + 1))
        assertEquals(422, tooLong.status)
        assertEquals("too_long", f.error(tooLong).code)
        assertEquals("notes", f.error(tooLong).field)
        assertEquals(400, f.notes(t, "perso-veloute", "a\u0007b").status)
        // Seul l'hôte appelé une fois : les refus ne l'atteignent pas.
        assertEquals(1, f.host.calls.size)
        for (bad in listOf<Map<String, Any?>>(emptyMap(), mapOf("notes" to 1), mapOf("notes" to null), mapOf("notes" to "a", "x" to 1), mapOf("text" to "a")))
            assertEquals("$bad", 400, f.req("POST", "/api/recipes/perso-veloute/notes", t, bad).status)
        assertEquals(405, f.req("GET", "/api/recipes/perso-veloute/notes", t).status)
    }

    @Test fun onlyOwnRecipesTakeNotesAndNeverWhileTheyCook() {
        val f = Fixture()
        val t = f.pair()
        assertEquals("not_user", f.error(f.notes(t, "r1", "x")).code)
        assertEquals(404, f.notes(t, "perso-nope", "x").status)
        f.hub.updateSession(CookSession.of(CompanionData.veloute, 0, waitingFor = WaitingFor.HAND))
        assertEquals("cooking", f.error(f.notes(t, "perso-veloute", "x")).code)
        assertTrue(f.host.calls.isEmpty())
    }

    @Test fun anOlderRobotHostRefusesBothCleanly() {
        val f = Fixture(Host(features = false))
        val t = f.pair()
        val p = f.photo(t, "perso-veloute", jpeg)
        assertEquals(409, p.status)
        assertEquals("unsupported", f.error(p).code)
        val n = f.notes(t, "perso-veloute", "x")
        assertEquals(409, n.status)
        assertEquals("unsupported", f.error(n).code)
        assertTrue(f.host.calls.isEmpty())
    }

    // ------------------------------------------------------------------ le vrai serveur

    @Test fun theClientSendsAFullSizePhotoAndNotesOverRealHttp() {
        val host = Host()
        val hub = CompanionHub(host, store = MemoryStore())
        hub.start(0, InetAddress.getByName("127.0.0.1"))
        try {
            val c = CompanionClient("127.0.0.1", hub.port)
            c.pairWithCode(hub.pairing.open().code)
            // 4 Mo d'image, soit plus de 5 Mo de base64 : bien au-delà de la borne ordinaire du serveur.
            val big = ByteArray(CompanionApi.MAX_IMAGE_BYTES) { (it * 31).toByte() }
            c.setPhoto("perso-veloute", big, "image/jpeg")
            assertArrayEquals(big, host.photos.getValue("perso-veloute").first)
            try {
                c.setPhoto("perso-veloute", ByteArray(CompanionApi.MAX_IMAGE_BYTES + 1), "image/jpeg")
                org.junit.Assert.fail()
            } catch (e: CompanionException) {
                assertEquals(413, e.status)
                assertEquals("too_large", e.error.code)
            }
            c.setNotes("perso-veloute", "Une note")
            assertEquals("Une note", host.notes["perso-veloute"])
            try {
                c.setNotes("r1", "x")
                org.junit.Assert.fail()
            } catch (e: CompanionException) {
                assertEquals("not_user", e.error.code)
            }
        } finally {
            hub.stop()
        }
    }
}
