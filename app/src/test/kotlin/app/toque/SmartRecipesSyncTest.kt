package app.toque

import android.app.Application
import app.toque.core.recipes.McOnline
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.UserRecipes
import app.toque.core.robot.RobotProfiles
import app.toque.recipes.OnlineSync
import app.toque.recipes.RecipeRepo
import app.toque.recipes.SyncProgress
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartRecipesSyncTest {
    private lateinit var app: Application
    private lateinit var repo: RecipeRepo
    private lateinit var prefs: Prefs
    private val requests = ArrayList<String>()
    private var failSmart = false
    private var revision = 1

    @Before fun setup() {
        RobotProfiles.active = RobotProfiles.MC_CONNECT
        app = RuntimeEnvironment.getApplication()
        repo = RecipeRepo(app)
        prefs = Prefs(app)
        prefs.recipeLanguage = "fr-FR"
    }

    @After fun close() {
        repo.close()
        RobotProfiles.active = RobotProfiles.MC_CONNECT
    }

    private fun fetch(url: String, lang: String): String {
        requests += url
        assertEquals("fr-FR", lang)
        if (url == McOnline.listUrl(1)) return """{"data":{"recipes":[{"id":1,"name":"Soupe 1","translationId":10}]}}"""
        if (url == McOnline.listUrl(1, "MC3.0", includeMembers = prefs.includeMemberRecipes)) {
            if (failSmart) throw IOException("offline")
            return """{"data":{"recipes":[{"id":1},{"id":2,"name":"Soupe 2"},{"id":3,"lastUpdated":"$revision"},{"id":4,"name":"SOUPE 1","translationId":40}]}}"""
        }
        val id = url.substringAfterLast('/').toInt()
        val mode = if (id == 3 && revision == 1) "smoothie" else "customized"
        val device = if (id == 1 || id == 41) "MC2.0" else "MC3.0"
        return """{"data":{"recipe":{"id":$id,"name":"Soupe $id","deviceTypes":["$device"],
            "servingSizes":[{"steps":[{"deviceSetting":{"mode":"$mode","settings":[{"time":30,"speed":3}]}}]}]}}}"""
    }

    private fun sync() = OnlineSync(app, prefs, repo, Logbook(app), ::fetch).sync()

    @Test fun catalogueChangesRemainPendingUntilACompleteOnlineSync() {
        assertTrue(sync().ok)
        assertFalse(prefs.lidlCataloguePending)
        prefs.recipeLanguage = "fr-FR"
        assertFalse(prefs.lidlCataloguePending)

        prefs.includeSmartRecipes = true
        prefs.includeMemberRecipes = true
        prefs.includeMemberRecipes = false
        assertTrue(Prefs(app).lidlCataloguePending)

        failSmart = true
        assertTrue(sync().ok) // Le catalogue principal est à jour, pas le supplément demandé.
        assertTrue(prefs.lidlCataloguePending)
        failSmart = false
        SyncProgress.start("sync")
        SyncProgress.requestStop()
        assertFalse(sync().ok)
        assertTrue(prefs.lidlCataloguePending)
        assertTrue(sync().ok)
        assertFalse(Prefs(app).lidlCataloguePending)

        prefs.foreignRecipes = true
        assertTrue(prefs.lidlCataloguePending)
        prefs.recipeLanguage = "de-DE"
        assertTrue(prefs.lidlCataloguePending)
    }

    @Test fun catalogueChangeDuringSyncRequiresAnotherSync() {
        assertTrue(sync().ok)
        prefs.includeSmartRecipes = true
        val result = OnlineSync(app, prefs, repo, Logbook(app)) { url, lang ->
            // La synchro a déjà relevé ses options quand elle demande la première liste.
            if (url == McOnline.listUrl(1)) prefs.includeSmartRecipes = false
            fetch(url, lang)
        }.sync()
        assertTrue(result.ok)
        assertTrue(prefs.lidlCataloguePending)
        assertTrue(sync().ok)
        assertFalse(prefs.lidlCataloguePending)
    }

    @Test fun syncAddsOnlyCompatibleRecipesAndKeepsTheConnectCache() {
        assertFalse(prefs.includeSmartRecipes)
        assertTrue(sync().ok)
        assertEquals(listOf(McOnline.listUrl(1), McOnline.recipeUrl(1)), requests)
        prefs.includeSmartRecipes = true
        assertTrue(Prefs(app).includeSmartRecipes)
        assertTrue(sync().ok)
        assertEquals(setOf("web-1", "web-2"), repo.ids())
        assertEquals(2, repo.count)
        assertTrue(repo.get("web-2")!!.smartSupplement)
        assertTrue(sync().ok)
        for (id in 1L..3L) assertEquals(1, requests.count { it == McOnline.recipeUrl(id) })

        // Catalogue Smart injoignable : la synchro du Connect se fait, les recettes Smart restent.
        failSmart = true
        val failed = sync()
        assertTrue(failed.ok)
        assertTrue(failed.message, failed.message.contains("(catalogue Smart injoignable : recettes Smart gardées)"))
        assertEquals(setOf("web-1", "web-2"), repo.ids())
        failSmart = false
        revision++
        assertTrue(sync().ok)
        assertEquals(3, repo.count)

        val copy = UserRecipes.copyOf(repo.get("web-2")!!)
        repo.upsertAll(listOf(copy))
        prefs.includeSmartRecipes = false
        repo.refresh()
        assertEquals(setOf("web-1", copy.id), repo.index.entries.map { it.id }.toSet())
        // Supplément désactivé : ses recettes ne comptent pas parmi celles « pas faites pour ce robot ».
        assertEquals(0, repo.hiddenCount)
        assertNotNull(repo.get("web-2"))
        prefs.includeSmartRecipes = true
        repo.refresh()
        assertEquals(4, repo.count)
        prefs.includeSmartRecipes = false
        assertTrue(sync().ok)
        assertEquals(setOf("web-1", copy.id), repo.ids())
    }

    @Test fun membersAndSmartAreIndependentAndOldMemberEntriesAreReclassified() {
        fun runSync() = OnlineSync(app, prefs, repo, Logbook(app)) { url, lang ->
            val smart = "MC3.0" in url
            val id = if (smart) 42 else 41
            when {
                "/page/" in url -> {
                    val member = if ("source" in url) "" else
                        """,{"id":$id,"name":"Gâteau $id","source":"member","author":{"name":"Alice"}}"""
                    """{"data":{"recipes":[{"id":1,"name":"Soupe 1"}$member]}}"""
                }
                else -> fetch(url, lang)
            }
        }.sync()

        assertFalse(prefs.includeMemberRecipes)
        assertTrue(runSync().ok)
        assertEquals(setOf("web-1"), repo.ids())
        prefs.includeMemberRecipes = true
        assertTrue(runSync().ok)
        assertEquals(setOf("web-1", "web-41"), repo.ids())
        assertEquals(RecipeSource.LIDL_COMMUNITY, repo.get("web-41")!!.source)
        prefs.includeSmartRecipes = true
        assertTrue(runSync().ok)
        assertEquals(setOf("web-1", "web-41", "web-42"), repo.ids())
        assertTrue(repo.get("web-42")!!.smartSupplement)
        assertEquals(RecipeSource.LIDL_COMMUNITY, repo.index.entry("web-42")!!.source)

        // La version précédente avait importé les membres du Smart comme des recettes officielles.
        val indexFile = java.io.File(app.filesDir, "recettes-en-ligne.json")
        indexFile.writeText(indexFile.readText().replace("|member", ""))
        repo.upsertAll(listOf(repo.get("web-42")!!.copy(source = RecipeSource.IMPORTED)))
        assertTrue(runSync().ok)
        assertEquals(1, requests.count { it == McOnline.recipeUrl(42) })
        assertEquals(RecipeSource.LIDL_COMMUNITY, repo.index.entry("web-42")!!.source)
        prefs.includeMemberRecipes = false
        repo.refresh()
        assertEquals(1, repo.count)
        assertTrue(runSync().ok)
        assertEquals(setOf("web-1"), repo.ids())

        RobotProfiles.active = RobotProfiles.MC_SMART
        prefs.includeMemberRecipes = true
        assertTrue(runSync().ok)
        assertEquals(setOf("web-1", "web-42"), repo.ids())
        assertFalse(repo.get("web-42")!!.smartSupplement)
        assertEquals(RecipeSource.LIDL_COMMUNITY, repo.index.entry("web-42")!!.source)
    }

    @Test fun nextSuccessfulSyncRemovesPreviouslyImportedSmartDuplicates() {
        prefs.includeSmartRecipes = true
        assertTrue(sync().ok)
        val duplicate = repo.get("web-2")!!.copy(id = "web-4", title = "SOUPE 1")
        repo.upsertAll(listOf(duplicate))
        repo.setFavorite(duplicate.id, true)
        failSmart = true
        assertTrue(sync().ok)
        assertNotNull(repo.index.entry("web-2"))
        failSmart = false
        val report = sync()
        assertTrue(report.ok)
        assertEquals(setOf("web-1", "web-2"), repo.ids())
        assertTrue(repo.isFavorite("web-1"))
        assertFalse(requests.contains(McOnline.recipeUrl(4)))
        assertTrue(report.message, report.message.contains("(dont 1 du catalogue Smart)"))
    }

    @Test fun cancellationPreservesRecipesAndSmartUsesOnlyItsOwnCatalogue() {
        prefs.includeSmartRecipes = true
        assertTrue(sync().ok)
        SyncProgress.start("sync")
        SyncProgress.requestStop()
        assertFalse(sync().ok)
        assertEquals(setOf("web-1", "web-2"), repo.ids())
        RobotProfiles.active = RobotProfiles.MC_SMART
        requests.clear()
        assertTrue(sync().ok)
        assertFalse(requests.contains(McOnline.listUrl(1)))
        assertFalse(repo.get("web-2")!!.smartSupplement)
        assertNotNull(repo.index.entry("web-3"))
    }

    private fun page(vararg recipes: String, totalPages: Int = 1) =
        """{"data":{"totalPage":$totalPages,"recipes":[${recipes.joinToString(",")}]}}"""

    private fun recipe(id: Long, device: String = "MC2.0") =
        """{"data":{"recipe":{"id":$id,"name":"Plat $id","deviceTypes":["$device"],
            "servingSizes":[{"steps":[{"deviceSetting":{"mode":"customized","settings":[{"time":30,"speed":3}]}}]}]}}}"""

    @Test fun emptySmartListOrEmptyLastPageDoNotFailTheConnectSync() {
        prefs.includeSmartRecipes = true
        val report = OnlineSync(app, prefs, repo, Logbook(app)) { url, _ ->
            when {
                url == McOnline.listUrl(1) -> page("""{"id":1,"name":"Soupe"}""", totalPages = 2)
                url == McOnline.listUrl(2) -> page(totalPages = 2)
                "/page/" in url -> page()
                else -> recipe(url.substringAfterLast('/').toLong())
            }
        }.sync()
        assertTrue(report.message, report.ok)
        assertEquals(setOf("web-1"), repo.ids())
    }

    @Test fun emptyMainListIsReportedWithoutBlamingTheNetwork() {
        val report = OnlineSync(app, prefs, repo, Logbook(app)) { _, _ -> page() }.sync()
        assertFalse(report.ok)
        assertEquals("Aucune recette reçue du serveur", report.message)
    }

    @Test fun missingSmartListInAnotherLanguageStillAddsItsConnectRecipes() {
        prefs.includeSmartRecipes = true
        prefs.foreignRecipes = true
        val report = OnlineSync(app, prefs, repo, Logbook(app)) { url, lang ->
            val smart = "MC3.0" in url
            when {
                "/page/" in url && smart && lang != "fr-FR" -> throw IOException("offline")
                "/page/" in url && smart -> page()
                "/page/" in url && lang == "fr-FR" -> page("""{"id":1,"name":"Soupe","translationId":10}""")
                "/page/" in url && lang == "en-US" ->
                    page("""{"id":50,"name":"Pie","translationId":500,"language":"en-US"}""")
                "/page/" in url -> page()
                "categories" in url -> """{"data":{"categories":[]}}"""
                else -> recipe(url.substringAfterLast('/').toLong())
            }
        }.sync()
        assertTrue(report.message, report.ok)
        assertEquals(setOf("web-1", "web-50"), repo.ids())
    }
}
