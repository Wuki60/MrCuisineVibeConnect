package app.toque.core

import app.toque.core.feed.FeedClient
import app.toque.core.feed.FeedRecipes
import app.toque.core.feed.FeedSync
import app.toque.core.json.Json
import app.toque.core.json.obj
import app.toque.core.recipes.ChipSelection
import app.toque.core.recipes.OwnStepSettings
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeChip
import app.toque.core.recipes.RecipeCodec
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.SearchIndex
import app.toque.core.recipes.StepProgram
import app.toque.core.robot.RobotProfiles
import app.toque.core.site.ToqueSite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import javax.net.ssl.SSLHandshakeException

class RecipeFeedTest {
    private class Fake : ToqueSite.Transport {
        val urls = ArrayList<String>()
        val bodies = ArrayList<String?>()
        val headers = ArrayList<Map<String, String>>()
        val replies = LinkedHashMap<String, String>()
        var code = 200
        var error: IOException? = null
        override fun send(method: String, url: String, headers: Map<String, String>, body: String?): ToqueSite.Reply {
            urls += url
            bodies += body
            this.headers += headers
            error?.let { throw it }
            if (code != 200) return ToqueSite.Reply(code, "{}")
            val path = url.removePrefix(BASE)
            val key = replies.keys.firstOrNull { path == it || path.startsWith(it) } ?: return ToqueSite.Reply(404, "{}")
            return ToqueSite.Reply(200, replies.getValue(key))
        }
    }

    private class Store : FeedSync.Store {
        override var index: Map<String, String> = emptyMap()
        val recipes = LinkedHashMap<String, Recipe>()
        var listedCalls = 0
        override fun feedIds() = recipes.keys.toSet()
        override fun save(recipes: List<Recipe>) { for (r in recipes) this.recipes[r.id] = r }
        override fun removeFeedExcept(keep: Set<String>) { recipes.keys.retainAll(keep) }
        override fun listed(keep: Set<String>) { listedCalls++ }
    }

    companion object {
        const val BASE = "https://recipes.home.lan"
        const val TOKEN = "feed_secret_tok"
    }

    private val guidedJson = """{
      "id": "perso-spoofed",
      "title": "Vongole alla marinara",
      "category": "Plats",
      "tags": ["pates", "rapide"],
      "servings": 4,
      "prepMinutes": 10,
      "totalMinutes": 25,
      "difficulty": 2,
      "source": "user",
      "favorite": true,
      "author": "Chef",
      "ingredients": [
        {"group": "", "items": [
          {"qty": "150", "unit": "g", "name": "oignons", "note": ""},
          {"qty": "50", "unit": "g", "name": "huile d'olive", "note": ""}
        ]}
      ],
      "steps": [
        {"text": "Ajouter les oignons.", "weigh": {"label": "oignons", "grams": 150}},
        {"text": "Hacher les oignons.", "machine": {"program": "manuel", "seconds": 5, "speed": 5, "tempC": 0, "reverse": false, "accessory": "blade", "pulses": 0}, "needsReview": false},
        {"text": "Racler les parois avec la spatule."},
        {"text": "Faire revenir.", "machine": {"program": "manuel", "seconds": 180, "speed": 1, "tempC": 120, "reverse": true, "accessory": "blade", "pulses": 0}}
      ]
    }"""

    private val smartOnlyJson = """{
      "id": "smart-egg",
      "title": "Oeuf parfait",
      "servings": 2,
      "steps": [
        {"text": "Cuire sous vide.", "machine": {"program": "sous-vide", "seconds": 2700, "speed": 0, "tempC": 63, "reverse": false, "accessory": "blade", "pulses": 0}}
      ]
    }"""

    @Test fun convertsGuidedRecipeAndEnforcesSafetyInvariants() {
        val r = FeedRecipes.toRecipe("r166987-de", Json.parse(guidedJson).obj(), "$BASE/img/1.webp", "sha256:abc123")!!
        assertEquals("feed-r166987-de", r.id)
        assertEquals("r166987-de", FeedRecipes.externalIdOf(r.id))
        assertEquals(RecipeSource.FEED, r.source)
        assertFalse(r.favorite)
        assertEquals(4, r.steps.size)
        assertEquals(150, r.steps[0].weigh?.grams)
        assertEquals(StepProgram.MANUAL, r.steps[1].machine?.program)
        assertEquals(5, r.steps[1].machine?.speed)
        // Machine steps from an external feed always require user review on the robot.
        assertTrue(r.steps[1].needsReview)
        assertTrue(r.steps[3].needsReview)
        assertFalse(r.steps[0].needsReview)
        assertFalse(r.steps[2].needsReview)
        assertTrue(FeedRecipes.PHOTO_NAME.matches(r.image))
        assertEquals("r166987-de", FeedRecipes.photoExternalId(r.image))
        assertTrue(OwnStepSettings.appliesTo(r))
        // Round-trips cleanly through standard RecipeCodec without schema changes.
        val decoded = RecipeCodec.decode(RecipeCodec.encode(r), RecipeSource.FEED)!!
        assertEquals(r, decoded)
    }

    @Test fun rejectsUnsafeExternalIdsAndMissingTitle() {
        val m = Json.parse(guidedJson).obj()
        for (bad in listOf("", " ", ".", "..", "../etc", "a/b", "a b", "x".repeat(81))) {
            assertFalse(bad, FeedRecipes.isValidId(bad))
            assertNull(bad, FeedRecipes.toqueId(bad))
            assertNull(bad, FeedRecipes.toRecipe(bad, m))
        }
        assertNull(FeedRecipes.toRecipe("ok-1", Json.parse("""{"title": " "}""").obj()))
    }

    @Test fun normalizesAddressesAndProtectsBearerTokenOrigin() {
        assertEquals("http://recipes.lan:8080", FeedClient.normalize("recipes.lan:8080/"))
        assertEquals("https://recipes.home.lan/bridge", FeedClient.normalize("https://recipes.home.lan/bridge/recipes/"))
        assertNull(FeedClient.normalize("not an address"))

        val client = FeedClient("$BASE/bridge", TOKEN, Fake())
        assertEquals(mapOf("Authorization" to "Bearer $TOKEN"), client.photoHeaders("$BASE/img/1.webp"))
        assertEquals(mapOf("Authorization" to "Bearer $TOKEN"), client.photoHeaders("https://recipes.home.lan:443/img/1.webp"))
        assertEquals(emptyMap<String, String>(), client.photoHeaders("https://cdn.other.example/img/1.webp"))
        assertEquals(emptyMap<String, String>(), client.photoHeaders("http://recipes.home.lan/img/1.webp"))
        assertEquals(emptyMap<String, String>(), FeedClient(BASE, "", Fake()).photoHeaders("$BASE/img/1.webp"))
    }

    @Test fun syncsPaginatedFeedIncrementallyAndRemovesDeleted() {
        val f = Fake()
        f.replies["/recipes?page=1"] = """{
          "format": "toque-feed-1",
          "total": 2,
          "hasNext": true,
          "items": [
            {"id": "r1", "revision": "v1", "image": "/img/r1.webp", "imageHash": "h1"}
          ]
        }"""
        f.replies["/recipes?page=2"] = """{
          "format": "toque-feed-1",
          "total": 2,
          "hasNext": false,
          "items": [
            {"id": "r2", "revision": "v1", "image": "/img/r2.webp", "imageHash": "h2"}
          ]
        }"""
        f.replies["/recipes/r1"] = guidedJson
        f.replies["/recipes/r2"] = """{"title": "Soupe simple", "steps": [{"text": "Mixer."}]}"""

        val store = Store()
        store.recipes["feed-old"] = Recipe("feed-old", "Removed", source = RecipeSource.FEED)
        val first = FeedSync(FeedClient(BASE, TOKEN, f), store) { RobotProfiles.MC_CONNECT }.run()
        assertTrue(first.ok)
        assertEquals(2, first.added)
        assertEquals(0, first.updated)
        assertEquals(1, first.removed)
        assertEquals(setOf("feed-r1", "feed-r2"), store.recipes.keys)
        assertEquals(1, store.listedCalls)
        assertEquals("$BASE/img/r1.webp", FeedClient.photoUrlFromStamp(store.index.getValue("r1")))
        assertEquals("$BASE/img/r2.webp", FeedClient.photoUrlFromStamp(store.index.getValue("r2")))
        assertTrue(f.headers.all { it["Authorization"] == "Bearer $TOKEN" })
        assertFalse(f.urls.any { it.contains(TOKEN) })

        // Unchanged revisions: no detail endpoints requested.
        f.urls.clear()
        val second = FeedSync(FeedClient(BASE, TOKEN, f), store) { RobotProfiles.MC_CONNECT }.run()
        assertTrue(second.ok)
        assertEquals("Déjà à jour", second.message)
        assertFalse(f.urls.any { it.endsWith("/recipes/r1") || it.endsWith("/recipes/r2") })

        // Bump r1 revision: only r1 is re-fetched and updated.
        f.urls.clear()
        f.replies["/recipes?page=1"] = """{
          "format": "toque-feed-1",
          "total": 2,
          "hasNext": true,
          "items": [
            {"id": "r1", "revision": "v2", "image": "/img/r1.webp", "imageHash": "h1-new"}
          ]
        }"""
        val third = FeedSync(FeedClient(BASE, TOKEN, f), store) { RobotProfiles.MC_CONNECT }.run()
        assertTrue(third.ok)
        assertEquals(0, third.added)
        assertEquals(1, third.updated)
        assertTrue(f.urls.any { it.endsWith("/recipes/r1") })
        assertFalse(f.urls.any { it.endsWith("/recipes/r2") })
    }

    @Test fun syncsInlineToqueRecettesFileInOneRequest() {
        val f = Fake()
        f.replies["/recipes?page=1"] = """{
          "format": "toque-recettes-1",
          "recipes": [
            {"id": "static-1", "title": "Compote", "steps": [{"text": "Cuire.", "machine": {"program": "manuel", "seconds": 600, "speed": 1, "tempC": 100}}]}
          ]
        }"""
        val store = Store()
        val res = FeedSync(FeedClient(BASE, "", f), store) { RobotProfiles.MC_CONNECT }.run()
        assertTrue(res.ok)
        assertEquals(1, res.added)
        assertEquals(listOf("$BASE/recipes?page=1&perPage=500"), f.urls)
        assertEquals(setOf("feed-static-1"), store.recipes.keys)
        assertTrue(store.recipes.getValue("feed-static-1").steps[0].needsReview)
        // Without a token, no Authorization header is sent.
        assertFalse(f.headers[0].containsKey("Authorization"))
    }

    @Test fun filtersIncompatibleRecipesByRobotProfile() {
        val f = Fake()
        f.replies["/recipes?page=1"] = """{
          "format": "toque-feed-1",
          "total": 2,
          "hasNext": false,
          "items": [
            {"id": "ok-1", "revision": "v1"},
            {"id": "smart-1", "revision": "v1"}
          ]
        }"""
        f.replies["/recipes/ok-1"] = guidedJson
        f.replies["/recipes/smart-1"] = smartOnlyJson

        val connectStore = Store()
        val onConnect = FeedSync(FeedClient(BASE, "", f), connectStore) { RobotProfiles.MC_CONNECT }.run()
        assertTrue(onConnect.ok)
        assertEquals(1, onConnect.added)
        assertEquals(1, onConnect.incompatible)
        assertEquals(setOf("feed-ok-1"), connectStore.recipes.keys)

        val smartStore = Store()
        val onSmart = FeedSync(FeedClient(BASE, "", f), smartStore) { RobotProfiles.MC_SMART }.run()
        assertTrue(onSmart.ok)
        assertEquals(2, onSmart.added)
        assertEquals(0, onSmart.incompatible)
        assertEquals(setOf("feed-ok-1", "feed-smart-1"), smartStore.recipes.keys)
    }

    @Test fun refusedTokenAndTlsErrorsKeepExistingRecipes() {
        val store = Store()
        store.recipes["feed-keep"] = Recipe("feed-keep", "Keep", source = RecipeSource.FEED)

        val refused = FeedSync(FeedClient(BASE, TOKEN, Fake().apply { code = 403 }), store).run()
        assertFalse(refused.ok)
        assertEquals(setOf("feed-keep"), store.recipes.keys)

        val tls = FeedSync(FeedClient(BASE, TOKEN, Fake().apply { error = SSLHandshakeException("untrusted") }), store).run()
        assertFalse(tls.ok)
        assertTrue(tls.message.contains("Certificat"))
        assertEquals(setOf("feed-keep"), store.recipes.keys)
    }

    @Test fun feedChipSelectsOnlyFeedRecipesAndCombinesWithOtherOrigins() {
        val feedRecipe = Recipe("feed-1", "Pâtes", category = "Plats", source = RecipeSource.FEED)
        val lidlRecipe = Recipe("web-1", "Pâtes Lidl", category = "Plats", source = RecipeSource.IMPORTED)
        val userRecipe = Recipe("perso-1", "Pâtes maison", category = "Plats", source = RecipeSource.USER)
        val idx = SearchIndex(listOf(feedRecipe, lidlRecipe, userRecipe))
        assertTrue(RecipeChip.FEED in RecipeChip.list(idx))
        assertTrue(RecipeChip.FEED in ChipSelection.ORIGINS)
        assertTrue(RecipeChip.FEED in ChipSelection().sourceChoices(idx))

        val sel = ChipSelection().tap(RecipeChip.FEED)
        assertEquals(RecipeChip.FEED, sel.origin)
        assertEquals(setOf(RecipeChip.FEED), sel.origins)
        assertTrue(sel.isOn(RecipeChip.FEED))
        assertEquals(listOf("feed-1"), sel.select(idx, "").map { it.entry.id })

        val combined = sel.toggleOrigin(RecipeChip.IMPORTED)
        assertNull(combined.origin)
        assertEquals(setOf(RecipeChip.IMPORTED, RecipeChip.FEED), combined.origins)
        assertTrue(combined.isOn(RecipeChip.FEED))
        assertTrue(combined.isOn(RecipeChip.IMPORTED))
        assertFalse(combined.isOn(RecipeChip.USER))
        assertEquals(setOf("feed-1", "web-1"), combined.select(idx, "").map { it.entry.id }.toSet())

        val cleared = combined.toggleOrigin(RecipeChip.FEED)
        assertEquals(RecipeChip.IMPORTED, cleared.origin)
        assertFalse(cleared.isOn(RecipeChip.FEED))
    }

    @Test fun syncReportsLiveProgressAcrossTodoRecipes() {
        val f = Fake()
        f.replies["/recipes?page=1"] = """{
          "format": "toque-feed-1",
          "total": 2,
          "hasNext": false,
          "items": [
            {"id": "a", "revision": "1"},
            {"id": "b", "revision": "1"}
          ]
        }"""
        f.replies["/recipes/a"] = guidedJson
        f.replies["/recipes/b"] = guidedJson
        val store = Store()
        val steps = ArrayList<Pair<Int, Int>>()
        val res = FeedSync(FeedClient(BASE, TOKEN, f), store)
            .run(onProgress = { done, total -> steps += done to total })
        assertTrue(res.ok)
        assertEquals(2, res.added)
        assertEquals(0 to 2, steps.first())
        assertEquals(2 to 2, steps.last())
    }

    @Test fun feedProviderFlowsFromIndexRecipeAndFeedNameAndTracksStampChanges() {
        assertEquals("Alpha Beta", FeedRecipes.cleanProvider("  Alpha\t|Beta\n "))
        assertEquals(FeedRecipes.MAX_PROVIDER_LENGTH, FeedRecipes.cleanProvider("x".repeat(50)).length)
        assertEquals("https://host/a.webp", FeedClient.photoUrlFromStamp("v1|h1|https://host/a.webp"))
        assertEquals("https://host/a.webp", FeedClient.photoUrlFromStamp("v1|h1|Catalog A|https://host/a.webp"))
        assertEquals("", FeedClient.photoUrlFromStamp("v1|h1|Catalog A|"))

        val f = Fake()
        f.replies["/recipes?page=1"] = """{
          "format": "toque-feed-1",
          "name": "Home Server",
          "total": 3,
          "hasNext": false,
          "items": [
            {"id": "a", "revision": "1", "provider": "Catalog A", "image": "/img/a.webp", "imageHash": "h1"},
            {"id": "b", "revision": "1", "image": "/img/b.webp", "imageHash": "h2"},
            {"id": "c", "revision": "1", "recipe": {"title": "Inline C", "provider": "Catalog B", "steps": [{"text": "Mix."}]}}
          ]
        }"""
        f.replies["/recipes/a"] = guidedJson
        f.replies["/recipes/b"] = guidedJson

        val store = Store()
        val first = FeedSync(FeedClient(BASE, TOKEN, f), store).run()
        assertTrue(first.ok)
        assertEquals(3, first.added)
        assertEquals("Catalog A", store.recipes.getValue("feed-a").provider)
        assertEquals("Home Server", store.recipes.getValue("feed-b").provider)
        assertEquals("Catalog B", store.recipes.getValue("feed-c").provider)
        assertEquals("$BASE/img/a.webp", FeedClient.photoUrlFromStamp(store.index.getValue("a")))

        // Roundtrip through RecipeCodec preserves provider; UserRecipes.copyOf clears it.
        val encoded = app.toque.core.recipes.RecipeCodec.encode(store.recipes.getValue("feed-a"))
        assertEquals("Catalog A", app.toque.core.recipes.RecipeCodec.decode(encoded)!!.provider)
        assertEquals("", app.toque.core.recipes.UserRecipes.copyOf(store.recipes.getValue("feed-a")).provider)

        // Changing provider alone triggers an incremental update without changing the photo hash.
        val photoBefore = store.recipes.getValue("feed-a").image
        f.replies["/recipes?page=1"] = """{
          "format": "toque-feed-1",
          "name": "Home Server",
          "total": 3,
          "hasNext": false,
          "items": [
            {"id": "a", "revision": "1", "provider": "Catalog A2", "image": "/img/a.webp", "imageHash": "h1"},
            {"id": "b", "revision": "1", "image": "/img/b.webp", "imageHash": "h2"},
            {"id": "c", "revision": "1", "recipe": {"title": "Inline C", "provider": "Catalog B", "steps": [{"text": "Mix."}]}}
          ]
        }"""
        val second = FeedSync(FeedClient(BASE, TOKEN, f), store).run()
        assertTrue(second.ok)
        assertEquals(0, second.added)
        assertEquals(1, second.updated)
        assertEquals("Catalog A2", store.recipes.getValue("feed-a").provider)
        assertEquals(photoBefore, store.recipes.getValue("feed-a").image)
    }

    @Test fun providerChipsFilterIndividuallyAndCombineWithOtherOrigins() {
        val catA = Recipe("feed-a", "Soupe A", category = "Soupes", source = RecipeSource.FEED, provider = "Catalog A")
        val catB = Recipe("feed-b", "Soupe B", category = "Soupes", source = RecipeSource.FEED, provider = "Catalog B")
        val user = Recipe("perso-1", "Soupe maison", category = "Soupes", source = RecipeSource.USER)
        val idx = SearchIndex(listOf(catB, catA, user))

        assertEquals(listOf("Catalog A", "Catalog B"), idx.providers)
        val chipA = RecipeChip.provider("Catalog A")
        val chipB = RecipeChip.provider("Catalog B")
        assertTrue(chipA.isOrigin)
        // Named providers replace the generic FEED chip when all feed recipes have a provider.
        assertEquals(listOf(RecipeChip.USER, chipA, chipB), ChipSelection().sourceChoices(idx))
        assertTrue(chipA in RecipeChip.list(idx))
        assertTrue(chipB in RecipeChip.list(idx))
        assertFalse(RecipeChip.FEED in RecipeChip.list(idx))
        // Legacy FEED filter still selects all feed recipes for backwards compatibility.
        assertEquals(setOf("feed-a", "feed-b"), RecipeChip.select(idx, RecipeChip.FEED, "").map { it.entry.id }.toSet())

        val selA = ChipSelection().tap(chipA)
        assertEquals(chipA, selA.origin)
        assertEquals(listOf("feed-a"), selA.select(idx, "").map { it.entry.id })

        // Combine provider + USER origin.
        val combined = selA.toggleOrigin(RecipeChip.USER)
        assertNull(combined.origin)
        assertEquals(setOf(RecipeChip.USER, chipA), combined.origins)
        assertEquals(setOf("perso-1", "feed-a"), combined.select(idx, "").map { it.entry.id }.toSet())

        // Combine two providers.
        val bothProviders = selA.toggleOrigin(chipB)
        assertEquals(setOf("feed-a", "feed-b"), bothProviders.select(idx, "").map { it.entry.id }.toSet())

        // Mixed feed with an unlabeled recipe keeps FEED alongside named providers.
        val unlabeled = Recipe("feed-u", "Soupe U", category = "Soupes", source = RecipeSource.FEED)
        val mixed = SearchIndex(listOf(catA, unlabeled))
        assertEquals(listOf(chipA, RecipeChip.FEED), ChipSelection().sourceChoices(mixed))
    }

    @Test fun syncUsesBatchEndpointWhenAvailableAndFallsBackOtherwise() {
        val f = Fake()
        f.replies["/recipes?page=1"] = """{
          "format": "toque-feed-1",
          "total": 2,
          "hasNext": false,
          "items": [
            {"id": "a", "revision": "1", "provider": "Catalog A"},
            {"id": "b", "revision": "1", "provider": "Catalog B"}
          ]
        }"""
        f.replies["/recipes/batch"] = """{
          "recipes": [
            {"id": "a", "title": "Recette A", "steps": [{"text": "Mixer."}]},
            {"id": "b", "title": "Recette B", "steps": [{"text": "Cuire."}]}
          ]
        }"""
        val store = Store()
        val res = FeedSync(FeedClient(BASE, TOKEN, f), store).run()
        assertTrue(res.ok)
        assertEquals(2, res.added)
        assertEquals(setOf("feed-a", "feed-b"), store.recipes.keys)
        assertEquals("Catalog A", store.recipes.getValue("feed-a").provider)
        assertEquals("Catalog B", store.recipes.getValue("feed-b").provider)
        assertTrue(f.urls.any { it.endsWith("/recipes/batch") })
        assertFalse(f.urls.any { it.endsWith("/recipes/a") || it.endsWith("/recipes/b") })
    }
}
