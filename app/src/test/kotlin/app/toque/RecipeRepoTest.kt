package app.toque

import android.app.Application
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import app.toque.core.mealie.MealieRecipes
import app.toque.core.recipes.CommunityRecipes
import app.toque.core.recipes.Ingredient
import app.toque.core.recipes.IngredientGroup
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeAdjustments
import app.toque.core.recipes.RecipeCodec
import app.toque.core.recipes.RecipeFilter
import app.toque.core.recipes.RecipeRules
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.SearchIndex
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.StepProgram
import app.toque.core.recipes.UserRecipes
import app.toque.core.recipes.SearchWords
import app.toque.core.robot.RobotProfiles
import app.toque.core.tandoor.TandoorRecipes
import app.toque.recipes.RecipeRepo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

/**
 * Catalogue du robot : base au format d'avant (recettes en JSON seulement) reprise sans rien perdre,
 * liste prête avant l'index complet, favoris et recettes perso sans reconstruction, migration
 * interrompue ou ratée sans conséquence. Sans activité ni service machine (seulement le dépôt).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecipeRepoTest {
    private lateinit var app: Application
    private val repos = ArrayList<RecipeRepo>()

    private val dishes = listOf("Soupe", "Velouté", "Gâteau", "Crème", "Risotto", "Purée", "Tarte", "Compote", "Gratin", "Curry")
    private val things = listOf("potiron", "champignons", "chocolat", "pommes", "carottes", "poulet", "lentilles", "épinards",
        "riz", "poireaux", "citron", "coco", "fraises", "tomates", "courgettes", "saumon")

    /** Recettes inventées, titres numérotés (tous différents) ; une sur 20 est une recette perso. */
    private fun catalogue(n: Int): List<Recipe> {
        val rnd = Random(11)
        return (0 until n).map { i ->
            val user = i % 20 == 7
            Recipe(id = if (user) "perso-r$i" else "r$i", title = "${dishes[rnd.nextInt(dishes.size)]} de ${things[rnd.nextInt(things.size)]} n° $i",
                category = listOf("Soupes", "Desserts", "Plats", "")[rnd.nextInt(4)], totalMinutes = rnd.nextInt(80), image = "img-$i.jpg",
                ingredients = listOf(IngredientGroup(items = (0 until 3).map { Ingredient("100", "g", things[rnd.nextInt(things.size)]) })),
                steps = listOf(Step("Mixer les ${things[rnd.nextInt(things.size)]} puis cuire.")),
                source = if (user) RecipeSource.USER else RecipeSource.IMPORTED)
        }
    }

    /** Base telle que l'écrit la version d'avant : recipes, favorites, adjustments, cooked, sans fiches. */
    private fun oldDatabase(recipes: List<Recipe>, favorites: List<String>, adjustments: Map<String, RecipeAdjustments>, cooked: Map<String, Int>) {
        val f = app.getDatabasePath("recettes.db")
        f.parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(f, null)
        db.version = 1
        db.execSQL("CREATE TABLE recipes (id TEXT PRIMARY KEY, title TEXT NOT NULL, json TEXT NOT NULL, updated INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE favorites (id TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE adjustments (id TEXT PRIMARY KEY, json TEXT NOT NULL)")
        db.execSQL("CREATE TABLE cooked (id TEXT PRIMARY KEY, count INTEGER NOT NULL, last INTEGER NOT NULL)")
        for (r in recipes) db.insert("recipes", null, ContentValues().apply {
            put("id", r.id); put("title", r.title); put("json", RecipeCodec.encode(r)); put("updated", 1_700_000_000_000L)
        })
        // Une ligne illisible, ignorée comme avant.
        db.insert("recipes", null, ContentValues().apply { put("id", "casse"); put("title", "Casse"); put("json", "{pas du json"); put("updated", 1L) })
        for (id in favorites) db.insert("favorites", null, ContentValues().apply { put("id", id) })
        for ((id, a) in adjustments) db.insert("adjustments", null, ContentValues().apply { put("id", id); put("json", a.encode()) })
        for ((i, e) in cooked.entries.withIndex()) db.insert("cooked", null, ContentValues().apply {
            put("id", e.key); put("count", e.value); put("last", 1_700_000_000_000L + i)
        })
        db.close()
    }

    /** Contenu des tables de la personne, pour vérifier que rien n'a changé. */
    private fun ownerData(): List<String> {
        val db = SQLiteDatabase.openDatabase(app.getDatabasePath("recettes.db").path, null, SQLiteDatabase.OPEN_READONLY)
        val out = ArrayList<String>()
        for ((table, cols) in listOf("recipes" to "id, title, json, updated", "favorites" to "id", "adjustments" to "id, json", "cooked" to "id, count, last")) {
            db.rawQuery("SELECT $cols FROM $table ORDER BY id", null).use { c ->
                while (c.moveToNext()) out += table + ":" + (0 until c.columnCount).joinToString("|") { c.getString(it) ?: "null" }
            }
        }
        db.close()
        return out
    }

    private fun summaryRows(): Long {
        val db = SQLiteDatabase.openDatabase(app.getDatabasePath("recettes.db").path, null, SQLiteDatabase.OPEN_READONLY)
        val n = db.rawQuery("SELECT COUNT(*) FROM ${RecipeRepo.SUMMARIES} WHERE ok = 1", null).use { c -> c.moveToFirst(); c.getLong(0) }
        db.close()
        return n
    }

    private fun newRepo(): RecipeRepo = RecipeRepo(app, Logbook(app)).also { repos += it }

    private fun closeAll() {
        for (r in repos) r.close()
        repos.clear()
    }

    private fun waitFor(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            assertTrue("attente trop longue : $what", System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }

    private fun ids(h: List<SearchIndex.Hit>) = h.map { it.entry.id }

    /** Index de référence : toutes les recettes lues comme avant, avec ces favoris. */
    private fun reference(recipes: List<Recipe>, favorites: Set<String>) = SearchIndex(recipes.map { it.copy(favorite = it.id in favorites) })

    private val queries = listOf("", "soupe", "potiron", "veloute", "chocolta", "n 42", "42", "mixer", "cuire", "lentille", "xyzzy")

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("recettes.db")
    }

    @After fun tearDown() {
        closeAll()
        RobotProfiles.active = RobotProfiles.MC_CONNECT
    }

    @Test fun migrationKeepsOwnerDataAndGivesTheSameSearch() {
        val list = catalogue(260)
        val favs = setOf("r3", "perso-r7", "r100")
        oldDatabase(list, favs.toList(), mapOf("r5" to RecipeAdjustments(note = "moins salé"), "perso-r27" to RecipeAdjustments(servings = 6)),
            mapOf("r8" to 3, "perso-r47" to 1))
        val before = ownerData()
        val repo = newRepo()
        repo.load()
        waitFor("index complet") { repo.loaded && repo.index.full }
        assertFalse(repo.usedFallback)
        assertEquals(before, ownerData())
        assertEquals(list.size.toLong(), summaryRows())
        assertEquals(list.size, repo.count)
        assertNull(repo.index.entry("casse"))
        val ref = reference(list, favs)
        for (q in queries) for (f in listOf(RecipeFilter(), RecipeFilter(favoritesOnly = true), RecipeFilter(source = RecipeSource.USER))) {
            assertEquals("« $q » $f", ids(ref.search(q, f)), ids(repo.index.search(q, f)))
        }
        assertEquals("moins salé", repo.adjustmentsOf("r5").note)
        assertEquals(6, repo.adjustmentsOf("perso-r27").servings)
        assertEquals(3, repo.usage("r8")?.count)
        assertEquals(listOf("perso-r47", "r8"), repo.recentIds())
        assertTrue(repo.isFavorite("perso-r7"))
        assertEquals(list[42].title, repo.get("r42")?.title)
        // Deuxième démarrage : plus rien à préparer, mêmes données.
        closeAll()
        val again = newRepo()
        again.load()
        waitFor("index complet") { again.loaded && again.index.full }
        assertEquals(before, ownerData())
        assertEquals(ids(ref.search("cuire")), ids(again.index.search("cuire")))
    }

    @Test fun listBeforeFullIndexThenSameSearch() {
        val list = catalogue(120)
        oldDatabase(list, listOf("r9"), emptyMap(), emptyMap())
        val repo = newRepo()
        val gate = CountDownLatch(1)
        repo.beforeFullLoad = { gate.await(20, TimeUnit.SECONDS) }
        repo.load()
        waitFor("liste") { repo.loaded }
        val ref = reference(list, setOf("r9"))
        assertFalse(repo.index.full)
        assertEquals(list.size, repo.count)
        assertEquals(ids(ref.search("")), ids(repo.index.search("")))
        // Par titre : déjà comme l'index complet ; par un mot des étapes seulement : pas encore.
        assertEquals(ids(ref.search("n 42")), ids(repo.index.search("n 42")))
        assertTrue(repo.index.search("mixer").isEmpty())
        // L'écran Recettes est prévenu quand l'index complet arrive, et refait sa recherche.
        var changes = 0
        repo.onChange { changes++ }
        gate.countDown()
        waitFor("index complet") { repo.index.full }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(changes >= 1)
        for (q in queries) assertEquals("« $q »", ids(ref.search(q)), ids(repo.index.search(q)))
        assertEquals(ids(ref.withIngredients(listOf("riz", "citron"))), ids(repo.index.withIngredients(listOf("riz", "citron"))))
    }

    /**
     * Un dépôt fermé pendant son premier chargement (un essai qui n'attend que la liste) : le fil n'accepte plus
     * la suite, et ce refus ne doit pas en sortir comme une exception non rattrapée. Avec le gestionnaire de
     * plantage de l'application, elle arrêtait le processus, et toute la suite d'essais avec lui.
     */
    @Test fun closingDuringTheFirstLoadIsNotACrash() {
        oldDatabase(catalogue(40), emptyList(), emptyMap(), emptyMap())
        val repo = newRepo()
        val listed = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val worker = AtomicReference<Thread>()
        repo.afterFirstIndex = {
            worker.set(Thread.currentThread())
            listed.countDown()
            resume.await(20, TimeUnit.SECONDS)
        }
        val uncaught = AtomicReference<Throwable>()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught.compareAndSet(null, e) }
        try {
            repo.load()
            assertTrue("liste publiée", listed.await(20, TimeUnit.SECONDS))
            // close() attend le fil : lancé à part, il en est à cette attente quand l'arrêt est demandé.
            val closer = Thread { repo.close() }.apply { start() }
            waitFor("arrêt demandé") { closer.state == Thread.State.TIMED_WAITING }
            resume.countDown()
            closer.join(20_000)
            assertFalse("dépôt fermé", closer.isAlive)
            // Le fil a fini, gestionnaire d'exception compris.
            worker.get().join(20_000)
            assertFalse(worker.get().isAlive)
            assertNull("exception sortie du fil des recettes : ${uncaught.get()}", uncaught.get())
            // La liste était prête ; la recherche complète n'a simplement pas eu lieu.
            assertTrue(repo.loaded)
            assertFalse(repo.index.full)
        } finally {
            resume.countDown()
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
    }

    @Test fun loadTwiceBuildsOnce() {
        oldDatabase(catalogue(50), emptyList(), emptyMap(), emptyMap())
        val repo = newRepo()
        repo.load()
        repo.load()
        waitFor("index complet") { repo.index.full }
        repo.load()
        Thread.sleep(300)
        // Une liste courte puis l'index complet, une seule fois.
        assertEquals(2, repo.builds.get())
    }

    @Test fun favoritesInstantWithoutRebuild() {
        val list = catalogue(80)
        oldDatabase(list, emptyList(), emptyMap(), emptyMap())
        val repo = newRepo()
        repo.load()
        waitFor("index complet") { repo.index.full }
        val builds = repo.builds.get()
        val favorites = RecipeFilter(favoritesOnly = true)
        repo.setFavorite("r12", true)
        assertEquals(listOf("r12"), ids(repo.index.search("", favorites)))
        assertEquals("r12", repo.index.search("").first().entry.id)
        repo.setFavorite("r30", true)
        repo.setFavorite("r12", false)
        assertEquals(listOf("r30"), ids(repo.index.search("", favorites)))
        assertEquals(1, repo.index.entries.count { it.favorite })
        Thread.sleep(300)
        assertEquals(builds, repo.builds.get())
        // Écrits dans la base.
        closeAll()
        val again = newRepo()
        again.load()
        waitFor("liste") { again.loaded }
        assertEquals(listOf("r30"), ids(again.index.search("", favorites)))
    }

    /** Deux appuis rapprochés sur la même étoile : l'écriture du premier, finie en retard, ne revient pas sur le second. */
    @Test fun aLateWriteNeverComesBackOnANewerStar() {
        oldDatabase(catalogue(40), emptyList(), emptyMap(), emptyMap())
        val repo = newRepo()
        repo.load()
        waitFor("index complet") { repo.index.full }
        repeat(300) { i ->
            repo.setFavorite("r12", true)
            repo.setFavorite("r12", false)
            assertFalse("tour $i", repo.isFavorite("r12"))
            assertFalse("tour $i", repo.index.entry("r12")!!.favorite)
            repo.setFavorites(mapOf("r3" to false, "r5" to true))
            repo.setFavorite("r3", true)
            assertTrue("tour $i", repo.isFavorite("r3") && repo.index.entry("r3")!!.favorite)
        }
        assertEquals(setOf("r3", "r5"), ids(repo.index.search("", RecipeFilter(favoritesOnly = true))).toSet())
        // Et dans la base, une fois toutes les écritures finies.
        closeAll()
        val again = newRepo()
        again.load()
        waitFor("liste") { again.loaded }
        assertEquals(setOf("r3", "r5"), ids(again.index.search("", RecipeFilter(favoritesOnly = true))).toSet())
    }

    /** Recettes « à essayer » : gardées tout de suite, la dernière d'abord, sans toucher à l'index, et relues au démarrage. */
    @Test fun recipesToTryAreInstantOrderedAndWritten() {
        oldDatabase(catalogue(80), emptyList(), emptyMap(), emptyMap())
        val repo = newRepo()
        repo.load()
        waitFor("index complet") { repo.index.full }
        val builds = repo.builds.get()
        assertEquals(emptyList<String>(), repo.toTryIds())
        for (id in listOf("r12", "r30", "r3")) {
            repo.setToTry(id, true)
            Thread.sleep(5)
        }
        assertTrue(repo.isToTry("r12") && repo.isToTry("r30") && repo.isToTry("r3"))
        assertEquals(listOf("r3", "r30", "r12"), repo.toTryIds())
        assertEquals(listOf("r3", "r30"), repo.toTryIds(2))
        // Un signet ne touche à rien d'autre : ni favorite, ni cuisinée.
        assertFalse(repo.isFavorite("r12"))
        assertNull(repo.usage("r12"))
        assertEquals(0, repo.index.entries.count { it.favorite })
        repo.setToTry("r30", false)
        assertEquals(listOf("r3", "r12"), repo.toTryIds())
        // Une recette absente du catalogue n'est pas montrée.
        repo.setToTry("inconnue", true)
        assertEquals(listOf("r3", "r12"), repo.toTryIds())
        Thread.sleep(300)
        assertEquals(builds, repo.builds.get())
        // Écrits dans la base, dans le même ordre.
        closeAll()
        val again = newRepo()
        again.load()
        waitFor("liste") { again.loaded }
        assertEquals(listOf("r3", "r12"), again.toTryIds())
        assertFalse(again.isToTry("r30"))
    }

    /** Deux appuis rapprochés sur le même signet : l'écriture du premier, finie en retard, ne revient pas sur le second. */
    @Test fun aLateWriteNeverComesBackOnANewerBookmark() {
        oldDatabase(catalogue(40), emptyList(), emptyMap(), emptyMap())
        val repo = newRepo()
        repo.load()
        waitFor("index complet") { repo.index.full }
        repeat(300) { i ->
            repo.setToTry("r12", true)
            repo.setToTry("r12", false)
            assertFalse("tour $i", repo.isToTry("r12"))
            repo.setToTry("r3", false)
            repo.setToTry("r3", true)
            assertTrue("tour $i", repo.isToTry("r3"))
        }
        closeAll()
        val again = newRepo()
        again.load()
        waitFor("liste") { again.loaded }
        assertEquals(listOf("r3"), again.toTryIds())
    }

    /** Un signet suit sa recette : sous un autre identifiant après une synchro (même titre), et il part avec une recette perso supprimée. */
    @Test fun recipesToTryFollowTheirRecipe() {
        fun recipe(id: String, title: String) = Recipe(id = id, title = title, steps = listOf(Step("Mixer.")))
        val mine = UserRecipes.ID_PREFIX + "essai"
        val repo = newRepo()
        repo.upsertAll(listOf(recipe("ancienne", "Soupe d'avant"), recipe("autre", "Gratin"), recipe(mine, "Ma tarte")))
        repo.setToTry("ancienne", true)
        repo.setToTry(mine, true)
        assertEquals(setOf("ancienne", mine), repo.toTryIds().toSet())

        repo.replaceAll(listOf(recipe("nouvelle", "Soupe d'avant"), recipe("autre", "Gratin")))
        assertEquals(setOf("nouvelle", mine), repo.toTryIds().toSet())
        assertFalse(repo.isToTry("autre"))

        repo.deleteUser(mine)
        assertEquals(listOf("nouvelle"), repo.toTryIds())
        closeAll()
        val again = newRepo()
        again.load()
        waitFor("liste") { again.loaded }
        assertEquals(listOf("nouvelle"), again.toTryIds())
        assertFalse(again.isToTry(mine))
    }

    /**
     * Recettes de la communauté (toqueapp.org, Toque 0.8.1) dans le catalogue rapide : leur origine survit aux
     * fiches courtes, la synchro Lidl ne les retire pas, et celles retirées du site partent, sauf les favorites.
     */
    @Test fun communityRecipesKeepTheirOriginAndTheirOwnRules() {
        val list = catalogue(40)
        oldDatabase(list, emptyList(), emptyMap(), emptyMap())
        val repo = newRepo()
        repo.load()
        waitFor("index complet") { repo.index.full }
        val shared = listOf("Soupe du voisin" to "toqueapp-12", "Gâteau du voisin" to "toqueapp-13").map { (title, id) ->
            Recipe(id = id, title = title, category = "Plats", totalMinutes = 20, image = "https://toqueapp.org/uploads/recipes/$id.webp",
                steps = listOf(Step("Mélanger puis cuire.")), source = RecipeSource.COMMUNITY)
        }
        repo.upsertAll(shared, rebuild = false)
        repo.refresh()
        val community = RecipeFilter(source = RecipeSource.COMMUNITY)
        assertEquals(setOf("toqueapp-12", "toqueapp-13"), ids(repo.index.search("", community)).toSet())
        assertEquals(RecipeSource.COMMUNITY, repo.get("toqueapp-12")?.source)
        assertEquals(setOf("toqueapp-12", "toqueapp-13"), repo.communityIds())
        // Favoris du compte : d'un bloc, visibles tout de suite, sans reconstruire l'index.
        val builds = repo.builds.get()
        repo.setFavorites(mapOf("toqueapp-12" to true, "r3" to true))
        assertEquals(setOf("toqueapp-12"), repo.communityFavorites())
        assertTrue(repo.isFavorite("r3"))
        assertEquals(setOf("toqueapp-12", "r3"), ids(repo.index.search("", RecipeFilter(favoritesOnly = true))).toSet())
        assertEquals(builds, repo.builds.get())
        // La synchro Lidl ne garde que dix recettes Lidl : celles de la communauté et les recettes perso restent.
        repo.removeAllExcept(list.filter { it.source == RecipeSource.IMPORTED }.take(10).map { it.id }.toSet())
        assertEquals(2, repo.index.search("", community).size)
        assertEquals(2, repo.index.search("", RecipeFilter(source = RecipeSource.USER)).size)
        // Retirées du site : elles partent, sauf la favorite.
        repo.removeCommunityExcept(emptySet())
        assertEquals(listOf("toqueapp-12"), ids(repo.index.search("", community)))
        // La photo reçue du site est connue sans relire le dossier, puis oubliée quand elle est effacée.
        val photo = java.io.File(repo.imagesDir, "toqueapp-12.webp")
        photo.writeBytes(byteArrayOf(1, 2, 3))
        repo.photoSaved(photo.name)
        assertEquals(photo, repo.imageFile("https://toqueapp.org/uploads/recipes/toqueapp-12.webp"))
        photo.delete()
        repo.photoRemoved(photo.name)
        assertNull(repo.imageFile("https://toqueapp.org/uploads/recipes/toqueapp-12.webp"))
        // Un nouveau démarrage relit les fiches courtes : même origine, même favori.
        closeAll()
        val again = newRepo()
        again.load()
        waitFor("liste") { again.loaded }
        assertEquals(listOf("toqueapp-12"), ids(again.index.search("", community)))
        assertTrue(again.isFavorite("toqueapp-12"))
    }

    /**
     * Réglage du propriétaire pour une étape d'une recette Mealie : gardé à côté de la recette, il
     * survit à une synchro tant que le texte de l'étape ne change pas (même déplacée), et au redémarrage.
     */
    @Test fun mealieStepSettingsSurviveASyncAndARestart() {
        val repo = newRepo()
        repo.load()
        waitFor("liste") { repo.loaded }
        val id = "mealie-11111111-2222-4333-8444-555555555555"
        val cook = Step("Cuire 20 min/100 °C/vitesse 1.", StepMachine(StepProgram.MANUAL, 1200, 1, 100), needsReview = true)
        val r = Recipe(id, "Soupe des essais", source = RecipeSource.MEALIE, steps = listOf(
            Step("Couper les légumes."), cook,
            Step("Mixer 30 s/vitesse 8.", StepMachine(StepProgram.MANUAL, 30, 8, 0), needsReview = true)))
        repo.upsertAll(listOf(r))
        val mine = StepMachine(StepProgram.MANUAL, 1500, 1, 100)
        assertNull(repo.setStepSetting(id, 1, mine))
        assertNull(repo.setStepSetting(id, 2, StepMachine(StepProgram.MANUAL, 45, 7, 0)))
        // La règle des étapes perso refuse (vitesse 8 en chauffe) : rien n'est enregistré.
        assertEquals(RecipeRules.STEP_MACHINE, repo.setStepSetting(id, 0, StepMachine(StepProgram.MANUAL, 60, 8, 100))?.code)
        assertNotNull(repo.setStepSetting("r1", 0, mine))
        repo.getAdjusted(id)!!.steps.let { s ->
            assertNull(s[0].machine)
            assertEquals(mine, s[1].machine)
            assertFalse(s[1].needsReview)
        }
        // La même recette reçue de nouveau : les réglages restent.
        repo.upsertAll(listOf(r.copy()))
        assertEquals(2, repo.adjustmentsOf(id).steps.size)
        assertEquals(mine, repo.getAdjusted(id)!!.steps[1].machine)
        // Reçue avec les étapes déplacées et la dernière réécrite : le réglage suit son texte, l'autre tombe.
        val rewritten = Step("Mixer 40 s/vitesse 8.", StepMachine(StepProgram.MANUAL, 40, 8, 0), needsReview = true)
        repo.upsertAll(listOf(r.copy(steps = listOf(cook, Step("Couper les légumes."), rewritten))))
        assertEquals(1, repo.adjustmentsOf(id).steps.size)
        repo.getAdjusted(id)!!.steps.let { s ->
            assertEquals(mine, s[0].machine)
            assertFalse(s[0].needsReview)
            assertEquals(rewritten, s[2])
        }
        // Redémarrage : relu de la base.
        closeAll()
        val again = newRepo()
        again.load()
        waitFor("liste") { again.loaded }
        assertEquals(mine, again.getAdjusted(id)!!.steps[0].machine)
        assertNull(again.setStepSetting(id, 1, null))
        // Délié : la recette part, les réglages restent pour un retour au même serveur…
        again.removeMealieExcept(emptySet())
        assertNull(again.get(id))
        assertEquals(2, again.adjustmentsOf(id).steps.size)
        again.upsertAll(listOf(r.copy(steps = listOf(cook, Step("Couper les légumes."), rewritten))))
        assertEquals(mine, again.getAdjusted(id)!!.steps[0].machine)
        assertNull(again.getAdjusted(id)!!.steps[1].machine)
        // …et la liste complète d'un serveur qui ne l'a pas les retire ; la note reste.
        again.setAdjustments(id, again.adjustmentsOf(id).withNote("à refaire"))
        again.removeMealieExcept(emptySet())
        again.forgetStepSettingsExcept(setOf("mealie-autre")) { MealieRecipes.isMealie(it) }
        assertTrue(again.adjustmentsOf(id).steps.isEmpty())
        assertEquals("à refaire", again.adjustmentsOf(id).note)
        // Le retour à la recette efface le réglage.
        again.upsertAll(listOf(r))
        assertNull(again.setStepSetting(id, 1, mine))
        again.clearStepSetting(id, 1)
        assertTrue(again.adjustmentsOf(id).steps.isEmpty())
        closeAll()
        val third = newRepo()
        third.load()
        waitFor("liste") { third.loaded }
        assertTrue(third.adjustmentsOf(id).steps.isEmpty())
        assertEquals("à refaire", third.adjustmentsOf(id).note)
    }

    /** La photo envoyée d'un téléphone part avec sa recette, sauf si une copie (« Ma version ») la montre encore. */
    @Test fun aPhonePhotoLeavesWithTheLastRecipeThatShowsIt() {
        val repo = newRepo()
        val photo = "photo-perso-tarte-1766600000000.jpg"
        val file = java.io.File(repo.imagesDir, photo).apply { writeText("jpeg") }
        repo.photoSaved(photo)
        val tarte = Recipe(id = "perso-tarte", title = "Tarte", image = photo, source = RecipeSource.USER, steps = listOf(Step("Cuire.")))
        val copy = tarte.copy(id = "perso-tarte-2", title = "Ma tarte")
        repo.saveUser(tarte)
        // Copie puis suppression sans attendre : l'index ne connaît pas encore la copie.
        repo.saveUser(copy)
        repo.deleteUser(tarte.id)
        assertEquals(setOf(copy.id), repo.ids())
        assertTrue("la copie garde la photo", file.exists())

        repo.deleteUser(copy.id)
        assertEquals(emptySet<String>(), repo.ids())
        assertFalse(file.exists())
    }

    /** Deux recettes à la même photo supprimées coup sur coup : la photo part. Une image d'une autre source reste. */
    @Test fun imagesLeaveWithTheirRecipesAndNoOthers() {
        val repo = newRepo()
        fun file(name: String) = java.io.File(repo.imagesDir, name).apply { writeText("jpeg") }
        fun mine(id: String, image: String) = Recipe(id = id, title = id, image = image, source = RecipeSource.USER, steps = listOf(Step("Cuire.")))
        val photo = file("photo-perso-tarte-1766600000000.jpg")
        val site = file("photo-123.jpg")
        repo.upsertAll(listOf(Recipe(id = "web-1", title = "Du site", image = "https://exemple.invalid/photo-123.jpg", steps = listOf(Step("Cuire.")))))
        for (r in listOf(mine("perso-a", photo.name), mine("perso-b", photo.name), mine("perso-c", site.name))) repo.saveUser(r)
        for (id in listOf("perso-a", "perso-b", "perso-c")) repo.deleteUser(id)
        assertEquals(setOf("web-1"), repo.ids())
        assertFalse(photo.exists())
        assertTrue(site.exists())
    }

    @Test fun savingOwnRecipeNeverWaitsForTheIndex() {
        val list = catalogue(60)
        oldDatabase(list, emptyList(), emptyMap(), emptyMap())
        val repo = newRepo()
        val gate = CountDownLatch(1)
        repo.beforeFullLoad = { gate.await(20, TimeUnit.SECONDS) }
        repo.load()
        waitFor("liste") { repo.loaded }
        // Le fil des recettes est bloqué dans la lecture complète : enregistrer ne l'attend pas.
        val mine = Recipe(id = "perso-panais", title = "Velouté de panais", category = "Soupes", source = RecipeSource.USER,
            ingredients = listOf(IngredientGroup(items = listOf(Ingredient("400", "g", "panais")))), steps = listOf(Step("Mixer.")))
        val t0 = System.nanoTime()
        repo.saveUser(mine)
        repo.deleteUser("perso-r7")
        assertTrue("enregistrement trop long", (System.nanoTime() - t0) / 1_000_000 < 1_000)
        assertEquals("Velouté de panais", repo.get("perso-panais")?.title)
        assertNull(repo.get("perso-r7"))
        waitFor("recette perso dans la liste") { repo.index.entry("perso-panais") != null && repo.index.entry("perso-r7") == null }
        assertEquals(listOf("perso-panais"), ids(repo.index.search("panais")))
        gate.countDown()
        waitFor("index complet") { repo.index.full }
        assertEquals(listOf("perso-panais"), ids(repo.index.search("panais")))
        assertNull(repo.index.entry("perso-r7"))
        assertEquals(list.size, repo.count)
        closeAll()
        val again = newRepo()
        again.load()
        waitFor("index complet") { again.index.full }
        assertEquals("Velouté de panais", again.get("perso-panais")?.title)
        assertNull(again.get("perso-r7"))
        assertEquals(listOf("perso-panais"), ids(again.index.search("panais")))
    }

    @Test fun interruptedMigrationLeavesAWorkingCatalogue() {
        val list = catalogue(450)
        oldDatabase(list, listOf("r1"), mapOf("r2" to RecipeAdjustments(note = "x")), mapOf("r3" to 2))
        val before = ownerData()
        val repo = newRepo()
        // Coupure (ou erreur) après le premier lot de fiches.
        repo.afterBackfillChunk = { if (it >= 200) throw IllegalStateException("coupure simulée") }
        repo.load()
        waitFor("liste") { repo.loaded }
        assertTrue(repo.usedFallback)
        assertTrue(repo.index.full)
        val ref = reference(list, setOf("r1"))
        for (q in queries) assertEquals("« $q »", ids(ref.search(q)), ids(repo.index.search(q)))
        assertEquals(before, ownerData())
        closeAll()
        assertEquals(200L, summaryRows())
        // Démarrage suivant : la préparation reprend où elle s'était arrêtée.
        val again = newRepo()
        again.load()
        waitFor("index complet") { again.loaded && again.index.full }
        assertFalse(again.usedFallback)
        assertEquals(list.size.toLong(), summaryRows())
        for (q in queries) assertEquals("« $q »", ids(ref.search(q)), ids(again.index.search(q)))
        assertEquals(before, ownerData())
    }

    @Test fun writesByAnOlderVersionAreCaughtUp() {
        val list = catalogue(40)
        oldDatabase(list, emptyList(), emptyMap(), emptyMap())
        val repo = newRepo()
        repo.load()
        waitFor("index complet") { repo.index.full }
        // Synchro : la fiche suit la recette.
        repo.upsertAll(listOf(list[4].copy(title = "Gaspacho glacé")))
        assertEquals("Gaspacho glacé", repo.index.entry("r4")?.title)
        closeAll()
        // Une version plus ancienne de Toque écrit la recette sans fiche : le déclencheur efface la fiche périmée.
        val db = SQLiteDatabase.openDatabase(app.getDatabasePath("recettes.db").path, null, SQLiteDatabase.OPEN_READWRITE)
        db.insertWithOnConflict("recipes", null, ContentValues().apply {
            put("id", "r5"); put("title", "Tajine d'agneau"); put("json", RecipeCodec.encode(list[5].copy(title = "Tajine d'agneau"))); put("updated", 2L)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        db.delete("recipes", "id = ?", arrayOf("r6"))
        db.close()
        assertEquals(list.size.toLong() - 2, summaryRows())
        val again = newRepo()
        again.load()
        waitFor("index complet") { again.index.full }
        assertEquals("Tajine d'agneau", again.index.entry("r5")?.title)
        assertNull(again.index.entry("r6"))
        assertNotNull(again.index.entry("r4"))
        assertEquals(listOf("r5"), ids(again.index.search("tajine")))
        assertEquals(list.size - 1, again.count)
    }

    /**
     * Recettes filtrées par robot (comme la 0.8.0) avec les fiches courtes : la fiche dit quels robots
     * savent faire la recette, calculé à son écriture. Le découpage des mots a changé (VERSION 3, l'auteur) :
     * la table d'une version précédente est effacée et refaite une fois, les tables de la personne restent intactes.
     */
    @Test fun recipesFollowTheChosenRobotAndOldSummariesAreRebuilt() {
        assertEquals(3, SearchWords.VERSION)
        val list = catalogue(30) + listOf(
            Recipe(id = "smart-site", title = "Soupe pour le Smart", devices = listOf("MC3.0"), steps = listOf(Step("Servir."))),
            Recipe(id = "smart-mixer", title = "Purée mixée", steps = listOf(Step("Mixer.", StepMachine(StepProgram.MIXER, 30)))),
            Recipe(id = "connect-site", title = "Soupe pour le Connect", devices = listOf("MC2.0"), steps = listOf(Step("Servir."))),
        )
        oldDatabase(list, listOf("smart-site", "r2"), emptyMap(), mapOf("connect-site" to 2))
        // Fiches d'une version précédente du découpage, avec leur déclencheur.
        val f = app.getDatabasePath("recettes.db")
        SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("CREATE TABLE summaries_v1 (id TEXT PRIMARY KEY, ok INTEGER NOT NULL, title TEXT NOT NULL)")
            db.execSQL("INSERT INTO summaries_v1 (id, ok, title) VALUES ('r1', 1, 'ancienne fiche')")
            db.execSQL("CREATE TRIGGER summaries_v1_del AFTER DELETE ON recipes BEGIN DELETE FROM summaries_v1 WHERE id = OLD.id; END")
        }
        val before = ownerData()

        RobotProfiles.active = RobotProfiles.MC_CONNECT
        val repo = newRepo()
        repo.load()
        waitFor("index complet") { repo.loaded && repo.index.full }
        assertFalse(repo.usedFallback)
        assertEquals(before, ownerData())
        assertEquals(list.size.toLong(), summaryRows())
        SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT name FROM sqlite_master WHERE name LIKE 'summaries_v%' ORDER BY name", null).use { c ->
                val names = ArrayList<String>()
                while (c.moveToNext()) names += c.getString(0)
                assertTrue("ancienne table effacée : $names", names.none { it.startsWith("summaries_v1") })
                assertTrue(names.contains(RecipeRepo.SUMMARIES))
            }
        }
        // Connect : ni la recette du site pour le Smart, ni celle avec un programme du Smart.
        assertEquals(31, repo.count)
        assertEquals(2, repo.hiddenCount)
        assertNull(repo.index.entry("smart-site"))
        assertNull(repo.index.entry("smart-mixer"))
        assertNotNull(repo.index.entry("connect-site"))

        // Changement de robot : les fiches suffisent, aucune recette n'est relue.
        RobotProfiles.active = RobotProfiles.MC_SMART
        repo.refresh()
        assertEquals(32, repo.count)
        assertEquals(1, repo.hiddenCount)
        assertNotNull(repo.index.entry("smart-site"))
        assertNotNull(repo.index.entry("smart-mixer"))
        assertNull(repo.index.entry("connect-site"))
        assertTrue(repo.isFavorite("smart-site"))
        assertEquals(listOf("smart-site"), ids(repo.index.search("smart")))
        assertEquals(before, ownerData())

        // Démarrage suivant sur le Connect : rien à refaire, même filtre.
        closeAll()
        RobotProfiles.active = RobotProfiles.MC_CONNECT
        val again = newRepo()
        again.load()
        waitFor("index complet") { again.loaded && again.index.full }
        assertEquals(31, again.count)
        assertEquals(before, ownerData())
    }

    @Test fun failedUserWriteIsNotLostOnRefresh() {
        val repo = newRepo()
        repo.load()
        waitFor("index prêt") { repo.loaded }

        val first = Recipe(id = "perso-echec", title = "Velouté fragile", steps = listOf(Step("Cuire.")), source = RecipeSource.USER)
        val second = Recipe(id = "perso-ok", title = "Compote sûre", steps = listOf(Step("Cuire.")), source = RecipeSource.USER)
        var failFirst = true
        repo.beforeUserWrite = { id -> if (id == first.id && failFirst) throw IllegalStateException("disque plein") }

        repo.saveUser(first)
        repo.saveUser(second)
        // Une écriture ultérieure réussit (writtenSeq avance) et un rechargement publie un nouvel index.
        repo.refresh()

        assertNotNull("la recette dont l'écriture a échoué doit rester dans l'index", repo.index.entry(first.id))
        assertEquals(first.title, repo.get(first.id)?.title)
        assertNotNull(repo.index.entry(second.id))

        // Une nouvelle sauvegarde réussie de la même recette l'enregistre en base et remplace l'échec précédent.
        failFirst = false
        val updated = first.copy(title = "Velouté sauvé")
        repo.saveUser(updated)
        repo.refresh()
        assertEquals("Velouté sauvé", repo.get(first.id)?.title)
        assertEquals("Velouté sauvé", repo.index.entry(first.id)?.title)
    }

    @Test fun adjustmentsArePreloadedOffMainThread() {
        val list = catalogue(5)
        oldDatabase(list, emptyList(), mapOf("r0" to RecipeAdjustments(note = "moins de sel")), emptyMap())
        val mainThread = Looper.getMainLooper().thread
        assertEquals(mainThread, Thread.currentThread())

        val adjThreads = ArrayList<Thread>()
        val repo = newRepo()
        repo.onAdjustmentsLoad = { synchronized(adjThreads) { adjThreads += it } }

        // Lecture directe avant tout load() : les adaptations viennent du préchargement, sur le fil des recettes.
        val got = repo.get("r0")
        assertNotNull(got)
        assertEquals(list[0].title, got!!.title)
        assertEquals("moins de sel", repo.adjustmentsOf("r0").note)

        assertTrue("chargement adaptations sur le fil principal : $adjThreads", adjThreads.none { it === mainThread })
    }

    @Test fun earlySetAdjustmentsSurvivesPreload() {
        val list = catalogue(3)
        oldDatabase(list, emptyList(), mapOf("r0" to RecipeAdjustments(note = "ancienne note")), emptyMap())

        val repo = newRepo()
        val fresh = RecipeAdjustments(note = "nouvelle note")
        repo.setAdjustments("r0", fresh)
        repo.load()
        waitFor("index complet") { repo.loaded && repo.index.full }

        assertEquals("nouvelle note", repo.adjustmentsOf("r0").note)
        closeAll()

        // Persistance confirmée après réouverture.
        val again = newRepo()
        assertEquals("nouvelle note", again.adjustmentsOf("r0").note)
    }

    /**
     * L'import de la base de l'appli d'origine remplace le catalogue Lidl, et lui seul : les recettes perso,
     * celles de la communauté, de Mealie et de Tandoor restent, avec les favoris.
     */
    @Test fun importingTheOriginalCatalogueKeepsEveryOtherSource() {
        fun recipe(id: String, title: String) = Recipe(id = id, title = title, steps = listOf(Step("Mixer.")))
        val others = listOf(UserRecipes.ID_PREFIX, CommunityRecipes.ID_PREFIX, MealieRecipes.ID_PREFIX, TandoorRecipes.ID_PREFIX)
            .map { it + "essai" }
        val repo = newRepo()
        repo.upsertAll(listOf(recipe("ancienne", "Soupe d'avant")) + others.map { recipe(it, "Recette $it") })
        repo.setFavorites(mapOf(others.last() to true))

        repo.replaceAll(listOf(recipe("nouvelle", "Soupe du jour").copy(favorite = true)))

        assertEquals(others.toSet() + "nouvelle", repo.ids())
        assertTrue(repo.isFavorite("nouvelle"))
        assertTrue(repo.isFavorite(others.last()))
        assertNull(repo.get("ancienne"))
    }
}
