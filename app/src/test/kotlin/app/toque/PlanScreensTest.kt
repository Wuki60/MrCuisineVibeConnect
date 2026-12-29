package app.toque

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.GridView
import android.widget.ScrollView
import android.widget.TextView
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.machine.JobState
import app.toque.core.plan.PlanDays
import app.toque.core.plan.PlannedMeal
import app.toque.core.plan.ShopSection
import app.toque.core.plan.ShopTidy
import app.toque.core.recipes.Ingredient
import app.toque.core.recipes.IngredientGroup
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.StepProgram
import app.toque.core.robot.RobotProfiles
import app.toque.machine.MachineService
import app.toque.plan.PlanStore
import app.toque.ui.MachineBar
import app.toque.ui.MainActivity
import app.toque.ui.PlanText
import app.toque.ui.QrView
import app.toque.ui.WallClock
import app.toque.ui.screens.HomeScreen
import app.toque.ui.screens.PlannerScreen
import app.toque.ui.screens.RecipeScreen
import app.toque.ui.screens.RecipesScreen
import app.toque.ui.screens.SettingsScreen
import app.toque.ui.screens.ShoppingScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Planning de la semaine et liste de courses sur l'écran du robot : poser une recette sur un jour
 * depuis sa fiche ou depuis le « + » d'une colonne, la déplacer et la retirer, mettre la semaine dans
 * la liste de courses (ingrédients additionnés), cocher, ajouter un article, emporter la liste par
 * un code QR, et retrouver le tout sur l'accueil. Ni le planning ni la liste ne lancent une cuisson :
 * un seul essai en lance une lui-même, pour voir la liste au-dessus de la barre du bas.
 *
 * La liste rangée par l'IA, sans réseau : le bouton n'existe qu'avec un fournisseur prêt, rien ne part avant
 * l'annonce de ce qui part, la réponse range par rayon et ne réunit que ce que la personne laisse coché, une
 * ligne réunie se sépare, et ce qui a été décidé sert à la liste suivante.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w1024dp-h600dp-land-mdpi", application = ScreenshotApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlanScreensTest {
    private val outDir = File(System.getProperty("toque.screenshots") ?: "build/screenshots").apply { mkdirs() }
    private lateinit var activity: MainActivity
    private var activityController: ActivityController<MainActivity>? = null
    private var serviceController: ServiceController<MachineService>? = null

    private val app get() = RuntimeEnvironment.getApplication() as ScreenshotApp
    private val store get() = app.plan

    private val CODE_HINT = "Scannez ce code avec le téléphone."
    private val CHECKLIST = "En faire une liste à cocher"
    private val CHECKLIST_IPHONE = "1. Centre de contrôle : ouvrez le lecteur de codes, lisez le code et copiez le texte affiché. L'appareil photo ne propose souvent qu'une recherche.\n2. Notes : créez une note et collez le texte.\n3. Sélectionnez toutes les lignes, puis touchez le bouton de liste à cocher."
    private val CHECKLIST_ANDROID = "1. Lisez le code avec l'appareil photo ou Google Lens et copiez le texte.\n2. Google Keep : créez une note et collez le texte.\n3. Touchez « + » en bas à gauche, puis les cases à cocher."
    private val CLOCK_NOTICE = "L'heure du robot n'est pas encore réglée : le planning s'affiche dès qu'elle l'est."

    /** Mardi 22 décembre 2026 : le jour des essais, à midi (aucun fuseau ne le fait changer de jour). */
    private val tuesday = 20_809

    private fun recipe(id: String, title: String, servings: Int, unit: String, vararg items: Ingredient) = Recipe(
        id = id, title = title, servings = servings, servingUnit = unit, source = RecipeSource.USER,
        ingredients = listOf(IngredientGroup(items = items.toList())), steps = listOf(Step("Tout mettre dans le bol.")),
    )

    private val soup = recipe("perso-veloute-de-potimarron", "Velouté de potimarron", 4, "",
        Ingredient("1", "", "oignon"), Ingredient("20", "g", "beurre"), Ingredient("600", "g", "potimarron"),
        Ingredient("0,5", "l", "bouillon"), Ingredient("100", "g", "crème"))
    private val chili = recipe("perso-chili-con-carne", "Chili con carne", 4, "",
        Ingredient("650", "g", "viande hachée"), Ingredient("2", "", "oignons"), Ingredient("2", "boîtes", "haricots rouges"),
        Ingredient("250", "ml", "bouillon"), Ingredient("", "", "sel"))
    private val bread = recipe("perso-pain-de-campagne", "Pain de campagne", 2, "pains",
        Ingredient("500", "g", "farine"), Ingredient("10", "g", "sel"), Ingredient("300", "ml", "eau"))

    @After fun tearDown() {
        try { app.machine.stop() } catch (_: Throwable) {}
        try { activityController?.pause()?.stop()?.destroy() } catch (_: Throwable) {}
        try { serviceController?.destroy() } catch (_: Throwable) {}
        idle(2)
        RobotProfiles.active = RobotProfiles.MC_CONNECT
        I18n.select("fr")
    }

    private fun idle(rounds: Int = 1) {
        repeat(rounds) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun waitFor(what: String, timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            assertTrue("attente trop longue : $what", System.currentTimeMillis() < end)
            idle()
            Thread.sleep(30)
        }
    }

    private fun start() {
        val service = Robolectric.buildService(MachineService::class.java).create().also { serviceController = it }.get()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, MachineService::class.java),
            service.onBind(Intent(app, MachineService::class.java)))
        activity = Robolectric.buildActivity(MainActivity::class.java).setup().also { activityController = it }.get()
        waitFor("base simulée prête") { app.machine.snapshot.ready }
        store.nowMs = { PlanDays.ms(tuesday) + 12 * 3_600_000L }
        for (r in listOf(soup, chili, bread)) app.recipes.saveUser(r)
        waitFor("recettes enregistrées") { listOf(soup, chili, bread).all { r -> app.recipes.index.entries.any { it.id == r.id } } }
        idle(2)
    }

    private val decor: View get() = activity.window.decorView

    private fun views(v: View = decor, out: MutableList<View> = ArrayList()): List<View> {
        out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out)
        return out
    }

    private fun shown(v: View): Boolean {
        var x: View? = v
        while (x != null) {
            if (x.visibility != View.VISIBLE) return false
            x = x.parent as? View
        }
        return true
    }

    private fun seen(text: String) = views().filterIsInstance<TextView>().filter { it.text.toString() == text && shown(it) }

    /** Le bouton qui porte ce texte : le dernier dessiné (celui de la carte ouverte, par-dessus l'écran). */
    private fun click(text: String) {
        var v: View = seen(text).last()
        while (!v.hasOnClickListeners()) v = v.parent as View
        v.performClick()
        idle(2)
    }

    private fun described(description: String) = views().filter { it.contentDescription?.toString() == description && shown(it) }

    private fun clickDescribed(description: String) {
        described(description).last().performClick()
        idle(2)
    }

    private fun layout() {
        idle(2)
        decor.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, 1024, 600)
    }

    private fun shot(name: String) {
        layout()
        val bmp = Bitmap.createBitmap(1024, 600, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun bottom(v: View): Int {
        val at = IntArray(2)
        v.getLocationInWindow(at)
        return at[1] + v.height
    }

    private fun lines() = store.shopping.shown.map { it.line }

    /** La case du planning d'une recette, un jour donné. */
    private fun cell(recipeId: String, day: Int): View =
        views().single { v -> shown(v) && (v.tag as? PlannedMeal)?.let { it.recipeId == recipeId && it.day == day } == true }

    @Test fun aRecipeIsPlannedFromItsPage() {
        start()
        activity.push(RecipeScreen(activity, soup))
        idle(2)
        clickDescribed("Planifier")
        // La carte : sept jours à partir d'aujourd'hui, le nombre de personnes de la recette.
        assertEquals(1, described(PlanText.day(tuesday)).size)
        assertEquals(1, described(PlanText.day(tuesday + 6)).size)
        assertTrue(described(PlanText.day(tuesday + 7)).isEmpty())
        assertTrue(seen("5 pers.").isEmpty())
        shot("planning-1-carte-planifier")
        clickDescribed(PlanText.day(tuesday + 2))
        clickDescribed("Plus de personnes")
        assertEquals(1, seen("5 pers.").size)
        click("Planifier")
        val meal = store.plan.on(tuesday + 2).single()
        assertEquals("Velouté de potimarron", meal.title)
        assertEquals(5, meal.servings)
        assertEquals(1, seen("Prévu : " + PlanText.day(tuesday + 2)).size)
        // La fiche garde son nombre de personnes : celui du planning ne vaut que pour ce repas.
        assertEquals(0, app.recipes.adjustmentsOf(soup.id).servings)

        // « Ajouter aux courses » : les ingrédients seuls, sans rien poser dans la semaine.
        clickDescribed("Planifier")
        click("Ajouter aux courses")
        assertEquals(1, store.plan.meals.size)
        assertEquals(listOf("1 oignon", "20 g beurre", "600 g potimarron", "500 ml bouillon", "100 g crème"), lines())
        // Chaque appui ajoute de nouveau, même quand tout s'additionne à des lignes déjà là.
        repeat(2) {
            clickDescribed("Planifier")
            click("Ajouter aux courses")
            assertEquals(1, seen("Ajouté à la liste de courses").size)
        }
        // « oignon » reste tel que la recette l'écrit : la liste additionne, elle n'accorde pas les mots.
        assertEquals(listOf("3 oignon", "60 g beurre", "1,8 kg potimarron", "1,5 l bouillon", "300 g crème"), lines())
    }

    @Test fun withoutTheTimeNothingIsPutOnADay() {
        start()
        val plausible = WallClock.plausible
        WallClock.plausible = { false }
        try {
            activity.push(RecipeScreen(activity, soup))
            idle(2)
            clickDescribed("Planifier")
            // On ne sait pas quel jour on est : pas de jours à choisir, pas de bouton « Planifier ».
            assertTrue(described(PlanText.day(tuesday)).isEmpty())
            assertEquals(1, seen(CLOCK_NOTICE).size)
            assertEquals(1, seen("Planifier").size)
            shot("planning-6-heure-inconnue")
            activity.overlayKnob!!.press()
            idle(2)
            assertTrue(store.plan.meals.isEmpty())
            // La liste de courses, elle, n'attend pas l'heure.
            click("Ajouter aux courses")
            assertEquals(5, store.shopping.open)

            // Le planning attend l'heure, et s'affiche de lui-même dès qu'elle est là.
            activity.push(PlannerScreen(activity))
            idle(2)
            assertEquals(1, seen(CLOCK_NOTICE).size)
            assertTrue(described("Ajouter une recette : " + PlanText.day(tuesday)).isEmpty())
            WallClock.plausible = plausible
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(WallClock.UNKNOWN_TICK_MS + 100))
            idle(2)
            assertTrue(seen(CLOCK_NOTICE).isEmpty())
            assertEquals(1, described("Ajouter une recette : " + PlanText.day(tuesday)).size)
        } finally {
            WallClock.plausible = plausible
        }
    }

    @Test fun theWeekShowsItsRecipesAndTakesNewOnes() {
        start()
        store.add(tuesday - 1, bread, 2)
        store.add(tuesday, soup, 4)
        store.add(tuesday, bread, 2)
        store.add(tuesday + 1, chili, 4)
        store.add(tuesday + 4, soup, 6)
        activity.push(PlannerScreen(activity))
        idle(2)
        assertEquals(1, seen(PlanText.week(tuesday - 1)).size)
        assertEquals(2, seen("Velouté de potimarron").size)
        assertEquals(2, seen("2 pains").size)
        assertEquals(1, seen("6 pers.").size)
        shot("planning-2-semaine")
        for (v in described("Velouté de potimarron") + described("Chili con carne")) assertTrue("case hors de l'écran", bottom(v) <= 600)

        // « + » du jeudi : la liste des recettes, puis la carte sur ce jour, puis retour au planning.
        clickDescribed("Ajouter une recette : " + PlanText.day(tuesday + 2))
        assertTrue(activity.current is RecipesScreen)
        assertEquals(1, seen("Recette pour : " + PlanText.day(tuesday + 2)).size)
        layout()
        val grid = views().filterIsInstance<GridView>().single()
        waitFor("recettes listées") { layout(); grid.childCount >= 3 }
        grid.performItemClick(grid.getChildAt(0), 0, grid.adapter.getItemId(0))
        idle(2)
        click("Planifier")
        assertTrue(activity.current is PlannerScreen)
        val added = store.plan.on(tuesday + 2).single()
        assertTrue(added.title in listOf(soup.title, chili.title, bread.title))

        // Appui long : déplacer le chili au vendredi, puis le retirer.
        cell(chili.id, tuesday + 1).performLongClick()
        idle(2)
        assertEquals(1, seen("Déplacer").size)
        shot("planning-3-carte-repas")
        clickDescribed(PlanText.day(tuesday + 3))
        assertEquals(listOf("Chili con carne"), store.plan.on(tuesday + 3).map { it.title })
        assertTrue(store.plan.on(tuesday + 1).isEmpty())
        cell(chili.id, tuesday + 3).performLongClick()
        idle(2)
        click("Retirer du planning")
        assertTrue(store.plan.on(tuesday + 3).isEmpty())

        // Un jour plein n'a plus de « + ».
        store.add(tuesday, chili, 4)
        store.add(tuesday, chili, 4)
        assertNull(store.add(tuesday, chili, 4))
        idle(2)
        assertTrue(described("Ajouter une recette : " + PlanText.day(tuesday)).isEmpty())
        shot("planning-4-jour-plein")
        for (v in views().filter { it.isLongClickable && shown(it) }) assertTrue("case hors de l'écran", bottom(v) <= 600)
    }

    @Test fun theWeekGoesToTheShoppingListAndIsTickedThere() {
        start()
        store.add(tuesday - 1, bread, 2)
        store.add(tuesday, soup, 4)
        store.add(tuesday + 1, chili, 4)
        activity.push(PlannerScreen(activity))
        idle(2)
        click("Ajouter la semaine")
        assertEquals(1, seen("2 recettes ajoutées à la liste de courses").size)
        // Le pain d'hier n'est plus à acheter ; oignons et bouillon des deux recettes sont additionnés.
        assertEquals(listOf("3 oignons", "20 g beurre", "600 g potimarron", "750 ml bouillon", "100 g crème",
            "650 g viande hachée", "2 boîtes haricots rouges", "sel"), lines())
        // Une seconde fois : rien de plus.
        assertFalse(described("Ajouter la semaine à la liste de courses").single().isEnabled)

        click("Liste de courses")
        assertTrue(activity.current is ShoppingScreen)
        assertEquals(2, seen("Velouté de potimarron, Chili con carne").size)
        assertEquals(1, seen("8").size)
        val qr = views().filterIsInstance<QrView>().single()
        assertNotNull(qr.code)
        shot("courses-1-liste")

        // Cocher : la ligne descend, le compteur baisse ; un article saisi à la main.
        clickDescribed("3 oignons")
        assertEquals("3 oignons", lines().last())
        assertEquals(7, store.shopping.open)
        assertEquals(1, seen("7").size)
        click("Ajouter un article")
        views().filterIsInstance<EditText>().last().setText("Essuie-tout")
        click("Ajouter")
        assertEquals("Essuie-tout", store.shopping.items.last().line)
        shot("courses-2-coche-et-article")
        click("Retirer les cochés")
        assertTrue(lines().none { it.contains("oignon") })

        // La croix d'une recette retire ce qu'elle apportait, après confirmation.
        clickDescribed("Retirer « Chili con carne » de la liste")
        click("Retirer")
        assertEquals(listOf("20 g beurre", "600 g potimarron", "500 ml bouillon", "100 g crème", "Essuie-tout"), lines())
        // Le chili peut alors être repris depuis le planning.
        assertFalse(store.shopping.has(store.plan.on(tuesday + 1).single().ref))

        // À la molette : un cran encadre la première ligne, un appui la coche.
        val screen = activity.current!!
        screen.onKnob(1)
        screen.onKnobPress()
        idle(2)
        assertEquals("20 g beurre", lines().last())
        assertEquals(4, store.shopping.open)
    }

    /**
     * Un repas retiré du planning emporte ce qu'il avait mis dans la liste de courses : sa part exacte,
     * pas celle de la même recette posée un autre jour. L'écran le dit ; rien n'est dit quand il n'y avait rien.
     */
    @Test fun aRecipeTakenOffThePlanTakesItsIngredientsOffTheList() {
        val gone = "Retirée du planning et de la liste de courses"
        start()
        store.add(tuesday, soup, 4)
        store.addToList(store.plan.on(tuesday).single())
        val soupOnly = lines()
        store.add(tuesday + 1, chili, 4)
        store.addToList(store.plan.on(tuesday + 1).single())
        val soupAndChili = lines()
        store.add(tuesday + 3, chili, 4)
        store.addToList(store.plan.on(tuesday + 3).single())
        assertNotEquals(soupAndChili, lines())
        store.add(tuesday + 4, bread, 2)
        activity.push(PlannerScreen(activity))
        idle(2)

        // Le pain n'était pas dans la liste : elle ne change pas, et rien n'est annoncé.
        val before = lines()
        cell(bread.id, tuesday + 4).performLongClick()
        idle(2)
        click("Retirer du planning")
        assertTrue(store.plan.on(tuesday + 4).isEmpty())
        assertEquals(before, lines())
        assertTrue(seen(gone).isEmpty())

        // Le chili du vendredi s'en va avec sa part : celui du mercredi garde la sienne.
        val friday = store.plan.on(tuesday + 3).single().ref
        cell(chili.id, tuesday + 3).performLongClick()
        idle(2)
        click("Retirer du planning")
        assertTrue(store.plan.on(tuesday + 3).isEmpty())
        assertEquals(soupAndChili, lines())
        assertFalse(store.shopping.has(friday))
        assertEquals(1, seen(gone).size)
        shot("planning-10-retiree-du-planning-et-de-la-liste")

        // Celui du mercredi à son tour, une ligne déjà cochée comprise : il ne reste que le velouté.
        store.toggle(store.shopping.items.first { it.line == "650 g viande hachée" }.key)
        cell(chili.id, tuesday + 1).performLongClick()
        idle(2)
        click("Retirer du planning")
        assertEquals(soupOnly, lines())
        assertEquals(listOf(soup.title), store.shopping.recipes().map { it.second })
    }

    /** Le même produit écrit de plusieurs façons par trois recettes : une seule ligne, et pas d'eau du robinet. */
    @Test fun theSameProductIsOneLineOfTheList() {
        start()
        val chicken = recipe("perso-huehnersuppe", "Hühnersuppe mit Ingwer", 4, "",
            Ingredient("1", "", "Zwiebel, groß (ca. 150 g)"), Ingredient("80", "g", "Ingwer, frisch"), Ingredient("1", "TL", "neutrales Öl"),
            Ingredient("700", "g", "Suppenhuhn"), Ingredient("½", "", "Knoblauchknolle (5–6 Zehen)"), Ingredient("½", "TL", "schwarze Pfefferkörner"),
            Ingredient("1500", "g", "Wasser"), Ingredient("2", "TL", "Salz"), Ingredient("", "", "schwarzer Pfeffer, frisch gemahlen"))
        val quark = recipe("perso-kraeuterquark", "Pellkartoffeln mit Kräuterquark", 4, "",
            Ingredient("0,75", "Stück", "Knoblauchzehen"), Ingredient("500", "g", "Speisequark (Magerquark)"), Ingredient("7", "g", "Senf, mittelscharf"),
            Ingredient("1", "Tl", "Salz"), Ingredient("1", "Prise", "Salz"), Ingredient("1,5", "Msp.", "Pfeffer, schwarz, gemahlen"),
            Ingredient("1000", "g", "Kartoffeln, festkochend"), Ingredient("1", "EL", "Butter zum Verarbeiten"))
        val aioli = recipe("perso-aioli", "Aioli", 2, "",
            Ingredient("0,5", "Stück", "Knoblauchzehen"), Ingredient("0,5", "Stück", "Eier (Größe L)"), Ingredient("5", "g", "Senf, mittelscharf"),
            Ingredient("0,5", "Msp.", "Pfeffer, schwarz, gemahlen"), Ingredient("125", "g", "Pflanzenöl"), Ingredient("20", "g", "Butter, weich"))
        for (r in listOf(chicken, quark, aioli)) app.recipes.saveUser(r)
        waitFor("recettes enregistrées") { listOf(chicken, quark, aioli).all { r -> app.recipes.index.entries.any { it.id == r.id } } }
        store.add(tuesday, chicken, 4)
        store.add(tuesday + 1, quark, 4)
        store.add(tuesday + 2, aioli, 2)
        assertEquals(3, store.addWeek(store.weekStart()))
        assertEquals(listOf(
            "1 Zwiebel, groß (ca. 150 g)", "80 g Ingwer, frisch", "1 TL neutrales Öl", "700 g Suppenhuhn", "1 Knoblauchknolle (5–6 Zehen)",
            "½ TL schwarze Pfefferkörner", "3 TL + 1 Prise Salz", "2 Msp. Pfeffer", "2 Knoblauchzehen", "500 g Speisequark (Magerquark)",
            "12 g Senf, mittelscharf", "1 kg Kartoffeln, festkochend", "20 g + 1 EL Butter", "1 Eier (Größe L)", "125 g Pflanzenöl",
        ), lines())
        activity.push(ShoppingScreen(activity))
        idle(2)
        assertTrue(seen("Wasser").isEmpty())
        assertEquals(1, seen("Pfeffer").size)
        assertEquals(1, seen("Hühnersuppe mit Ingwer, Pellkartoffeln mit Kräuterquark, Aioli").size)
        // Deux quantités qui ne s'additionnent pas : l'une sous l'autre, devant le nom.
        assertEquals(1, seen("3 TL\n+ 1 Prise").size)
        shot("courses-4-produits-regroupes")
        var box: View = described("3 TL + 1 Prise Salz").single()
        val salt = box
        while (box !is ScrollView) box = box.parent as View
        box.scrollTo(0, salt.top)
        shot("courses-5-deux-quantites")
    }

    @Test fun aLongListIsCarriedInSeveralCodes() {
        start()
        for (i in 1..60) store.addOwn("Article numéro $i du magasin")
        activity.push(ShoppingScreen(activity))
        layout()
        val pages = store.shopping.pages(ShoppingScreen.QR_BYTES)
        assertTrue(pages.size >= 3)
        assertEquals(1, seen("Code 1 sur ${pages.size}").size)
        val qr = views().filterIsInstance<QrView>().single()
        val first = qr.code
        assertNotNull(first)
        // Des modules d'au moins 4 pixels sur l'écran du robot, à la taille où le code est dessiné.
        assertTrue(qr.width / (first!!.size + 8) >= 4)
        clickDescribed("Code suivant")
        assertEquals(1, seen("Code 2 sur ${pages.size}").size)
        assertNotNull(qr.code)
        shot("courses-3-longue-liste")
    }

    /** Pendant une cuisson, la barre du bas prend de la hauteur : le code rapetisse, son texte et ses flèches restent à l'écran. */
    @Test fun theCodeMakesRoomForACookingInProgress() {
        start()
        for (i in 1..60) store.addOwn("Article numéro $i du magasin")
        activity.push(ShoppingScreen(activity))
        layout()
        val qr = views().filterIsInstance<QrView>().single()
        val before = qr.width
        assertEquals(qr.width, qr.height)
        assertTrue(qr.width / (qr.code!!.size + 8) >= 4)

        // Une cuisson manuelle lancée par l'essai, comme depuis son écran.
        var started: Boolean? = null
        app.machine.start(StepMachine(StepProgram.MANUAL, 300, 2, 0).toJob("Cuisson manuelle")!!) { v -> started = v.ok }
        waitFor("cuisson lancée") { started == true && app.machine.snapshot.state == JobState.RUNNING }
        layout()
        val bar = views().filterIsInstance<MachineBar>().single()
        assertTrue(shown(bar))
        val barTop = bottom(bar) - bar.height
        assertEquals(qr.width, qr.height)
        assertTrue(qr.height < before)
        // Des modules d'au moins 3 pixels, même avec les flèches de plusieurs codes.
        assertTrue(qr.width / (qr.code!!.size + 8) >= 3)
        val hint = seen(CODE_HINT).single()
        assertTrue("texte coupé : ${bottom(hint)} > $barTop", bottom(hint) <= barTop)
        for (d in listOf("Code précédent", "Code suivant")) assertTrue("$d coupé", bottom(described(d).single()) <= barTop)
        shot("courses-6-pendant-une-cuisson")
        // La carte de la liste à cocher laisse la barre de cuisson visible.
        click(CHECKLIST)
        layout()
        val close = seen("Fermer").single()
        assertTrue("carte coupée : ${bottom(close)} > $barTop", bottom(close) <= barTop)
        assertTrue(shown(bar))
        shot("courses-9-liste-a-cocher-pendant-une-cuisson")
    }

    /**
     * Sous le code, une ligne de texte puis le bouton de la liste à cocher (la carte qu'il ouvre dit comment copier
     * le texte) : dans chaque langue ils tiennent au-dessus des flèches, sous un code aux modules de 4 pixels.
     */
    @Test fun theHintUnderTheCodeFitsInEveryLanguage() {
        start()
        for (i in 1..60) store.addOwn("Article numéro $i du magasin")
        for (lang in listOf("fr", "en", "de", "es", "it", "pl", "cs", "pt-PT", "uk", "ca")) {
            I18n.select(lang)
            activity.push(ShoppingScreen(activity))
            layout()
            val qr = views().filterIsInstance<QrView>().single { shown(it) }
            val hint = seen(tr(CODE_HINT)).single()
            if (lang != "fr") assertFalse("$lang : texte traduit", hint.text.toString() == CODE_HINT)
            assertEquals("$lang : texte sur une ligne", 1, hint.lineCount)
            assertEquals(qr.width, qr.height)
            assertTrue("$lang : modules de ${qr.width / (qr.code!!.size + 8)} pixels", qr.width / (qr.code!!.size + 8) >= 4)
            assertTrue("$lang : texte sous le code", bottom(qr) <= bottom(hint) - hint.height)
            val next = described(tr("Code suivant")).single()
            val button = seen(tr(CHECKLIST)).single { it.parent !== null && bottom(it) > bottom(hint) }
            assertEquals("$lang : bouton sur une ligne", 1, button.lineCount)
            val box = button.parent as View
            assertTrue("$lang : bouton de ${box.width} px", box.width <= ShoppingScreen.QR_SIZE)
            assertTrue("$lang : bouton sous le texte", bottom(hint) <= bottom(box) - box.height)
            assertTrue("$lang : flèches sous le bouton", bottom(box) <= bottom(next) - next.height)
            assertEquals(1, seen(tr("Code %d sur %d", 1, store.shopping.codes(ShoppingScreen.QR_BYTES).size)).size)
            assertTrue("$lang : flèches à l'écran", bottom(next) <= 600 - 18)
            if (lang == "de") shot("courses-7-texte-en-allemand")
            activity.back()
            idle(2)
        }
    }

    /**
     * Le texte du code, collé dans une note, devient une liste à cocher : la carte dit par où passer sur un iPhone
     * et sur un téléphone Android, dans chaque langue, et tient à l'écran.
     */
    @Test fun theChecklistCardSaysHowToTickOnThePhone() {
        start()
        for (i in 1..60) store.addOwn("Article numéro $i du magasin")
        for (lang in listOf("fr", "en", "de", "es", "it", "pl", "cs", "pt-PT", "uk", "ca")) {
            I18n.select(lang)
            activity.push(ShoppingScreen(activity))
            layout()
            click(tr(CHECKLIST))
            layout()
            for (platform in listOf("iPhone", "Android")) assertEquals("$lang : $platform", 1, seen(platform).size)
            for (steps in listOf(CHECKLIST_IPHONE, CHECKLIST_ANDROID)) {
                val text = seen(tr(steps)).single()
                if (lang != "fr") assertFalse("$lang : texte traduit", text.text.toString() == steps)
                assertEquals("$lang : trois étapes", 3, text.text.toString().split("\n").size)
            }
            val close = seen(tr("Fermer")).single()
            assertTrue("$lang : carte coupée, ${bottom(close)}", bottom(close) <= 600 - 12)
            if (lang == "de") shot("courses-8-liste-a-cocher")
            click(tr("Fermer"))
            layout()
            assertTrue("$lang : carte refermée", seen("iPhone").isEmpty())
            activity.back()
            idle(2)
        }
    }

    /** Sans rien à acheter il n'y a pas de code, donc pas de bouton pour en faire une liste à cocher. */
    @Test fun anEmptyListOffersNoChecklist() {
        start()
        activity.push(ShoppingScreen(activity))
        layout()
        assertTrue(seen(CHECKLIST).isEmpty())
        store.addOwn("Pain")
        layout()
        assertEquals(1, seen(CHECKLIST).size)
    }

    @Test fun homeLeadsToTheWeekTheListAndTodaysRecipe() {
        start()
        assertTrue(activity.current is HomeScreen)
        assertEquals(1, seen("Semaine").size)
        assertEquals(1, seen("Courses").size)
        assertEquals(1, seen("Récentes").size)
        shot("accueil-planning-1-rien-de-prevu")
        assertTrue(bottom(seen("Courses").single().parent as View) <= 600 - 18)

        // Une recette prévue aujourd'hui et des courses à faire : la recette au milieu, les boutons en icônes.
        store.add(tuesday, soup, 6)
        store.addToList(soup, 4)
        idle(2)
        assertEquals(1, seen("Prévu aujourd'hui").size)
        assertEquals(1, seen("Velouté de potimarron").size)
        assertTrue(seen("Semaine").isEmpty())
        assertEquals(1, seen("5").size)
        shot("accueil-planning-2-recette-du-jour")
        assertTrue(bottom(seen("Prévu aujourd'hui").single().parent.parent as View) <= 600 - 18)

        // Elle s'ouvre au nombre de personnes prévu ; rien ne démarre.
        click("Velouté de potimarron")
        assertTrue(activity.current is RecipeScreen)
        assertEquals(6, app.recipes.adjustmentsOf(soup.id).servings)
        assertFalse(app.machine.snapshot.jobActive)
        activity.back()
        idle(2)

        // Les boutons ouvrent le planning et la liste.
        clickDescribed("Planning")
        assertTrue(activity.current is PlannerScreen)
        activity.back()
        idle(2)
        clickDescribed("Liste de courses")
        assertTrue(activity.current is ShoppingScreen)

        // Une recette en cours sur l'accueil : sa carte prend la place des raccourcis, la ligne du planning reste.
        app.prefs.guidedRecipe = chili.id
        app.prefs.guidedStep = 0
        activity.back()
        idle(2)
        assertTrue(seen("Récentes").isEmpty())
        assertEquals(1, seen("Semaine").size)
        assertTrue(seen("Prévu aujourd'hui").isEmpty())
        shot("accueil-planning-3-recette-en-cours")
        for (v in views().filter { it.isClickable && shown(it) && it.height in 1..599 }) assertTrue("hors de l'écran : ${v.contentDescription}", bottom(v) <= 600)
    }

    @Test fun cookingTicksTodaysMealAndEverythingIsKept() {
        start()
        store.add(tuesday, soup, 4)
        store.add(tuesday + 1, soup, 4)
        store.addToList(chili, 4)
        store.toggle(store.shopping.items.first().key)
        store.cooked(soup.id)
        assertEquals(listOf(true), store.plan.on(tuesday).map { it.cooked })
        assertEquals(listOf(false), store.plan.on(tuesday + 1).map { it.cooked })
        assertNull(store.todayMeal())
        activity.push(PlannerScreen(activity))
        idle(2)
        assertEquals(1, seen("Cuisinée").size)
        shot("planning-5-cuisinee")
        // Relu comme après un redémarrage de l'interface.
        val again = PlanStore(app)
        assertEquals(store.plan, again.plan)
        assertEquals(store.shopping, again.shopping)
    }

    private val PLAN_HINT = "Appui long sur une recette : la déplacer, changer le nombre de personnes ou la retirer."

    /** La ligne d'aide du planning se place une fois la semaine mise en page : deux passes. */
    private fun settle() {
        layout()
        layout()
        layout()
    }

    /**
     * Rien à l'écran ne disait qu'une recette prévue se déplace ou se retire par un appui long : une ligne le dit
     * sous la semaine, seulement quand la semaine porte une recette, entière dans chaque langue et sous un jour
     * plein. Pendant une cuisson, la barre du bas prend la place : un jour plein garde ses quatre cases entières
     * et la ligne s'efface ; elle reste quand les colonnes sont plus courtes.
     */
    @Test fun theWeekSaysHowToMoveOrRemoveAPlannedRecipe() {
        start()
        activity.push(PlannerScreen(activity))
        settle()
        // Semaine vide : rien à déplacer, pas de ligne.
        assertTrue(seen(PLAN_HINT).isEmpty())
        store.add(tuesday, soup, 4)
        settle()
        assertEquals(1, seen(PLAN_HINT).size)
        // La semaine suivante est vide : la ligne s'en va, et revient avec la semaine.
        clickDescribed("Semaine suivante")
        settle()
        assertTrue(seen(PLAN_HINT).isEmpty())
        clickDescribed("Semaine précédente")
        settle()
        assertEquals(1, seen(PLAN_HINT).size)
        activity.back()
        idle(2)

        // Un jour plein, aux titres sur deux lignes : dans chaque langue la ligne tient entière, sous la dernière case.
        val long = (1..3).map { recipe("perso-gratin-$it", "Gratin de pommes de terre aux poireaux numéro $it", 4, "", Ingredient("1", "", "oignon")) }
        for (r in long) app.recipes.saveUser(r)
        waitFor("recettes enregistrées") { long.all { r -> app.recipes.index.entries.any { it.id == r.id } } }
        for (r in long) store.add(tuesday, r, 4)
        assertFalse(store.plan.canAdd(tuesday))
        val titles = long.map { it.title } + soup.title
        /** La hauteur des quatre cases du jour plein. */
        fun cells() = titles.map { described(it).single().height }
        var full = emptyList<Int>()
        for (lang in listOf("fr", "en", "de", "es", "it", "pl", "cs", "pt-PT", "uk", "ca")) {
            I18n.select(lang)
            activity.push(PlannerScreen(activity))
            settle()
            if (lang != "fr") assertFalse("$lang : texte traduit", tr(PLAN_HINT) == PLAN_HINT)
            val hint = seen(tr(PLAN_HINT)).single()
            assertEquals("$lang : une ligne", 1, hint.lineCount)
            assertEquals("$lang : texte entier", 0, hint.layout.getEllipsisCount(0))
            val top = bottom(hint) - hint.height
            for (title in titles) assertTrue("$lang : « $title » sous la ligne", bottom(described(title).single()) <= top)
            assertTrue("$lang : ligne coupée, ${bottom(hint)}", bottom(hint) <= 600 - 12)
            if (lang == "fr") full = cells()
            assertEquals("$lang : cases entières", full, cells())
            if (lang == "de") shot("planning-7-appui-long")
            activity.back()
            idle(2)
        }
        I18n.select("fr")

        // Pendant une cuisson : le jour plein garde ses quatre cases entières au-dessus de la barre, sans la ligne.
        activity.push(PlannerScreen(activity))
        settle()
        assertEquals(1, seen(PLAN_HINT).size)
        var started: Boolean? = null
        app.machine.start(StepMachine(StepProgram.MANUAL, 300, 2, 0).toJob("Cuisson manuelle")!!) { v -> started = v.ok }
        waitFor("cuisson lancée") { started == true && app.machine.snapshot.state == JobState.RUNNING }
        settle()
        val bar = views().filterIsInstance<MachineBar>().single()
        assertTrue(shown(bar))
        val barTop = bottom(bar) - bar.height
        assertTrue(seen(PLAN_HINT).isEmpty())
        assertEquals(full, cells())
        for (title in titles) assertTrue("« $title » coupée par la barre", bottom(described(title).single()) <= barTop)
        shot("planning-8-jour-plein-pendant-une-cuisson")
        // Une recette de moins ce jour-là : la place revient, la ligne aussi, au-dessus de la barre.
        store.remove(store.plan.on(tuesday).last().key)
        settle()
        val hint = seen(PLAN_HINT).single()
        assertTrue("ligne coupée par la barre : ${bottom(hint)} > $barTop", bottom(hint) <= barTop)
        shot("planning-9-appui-long-pendant-une-cuisson")
    }

    // ------------------------------------------------------------------ la liste rangée par l'IA

    private val TIDY = "Ranger la liste avec l'IA"
    private val tortilla = recipe("perso-tortilla", "Tortilla", 4, "",
        Ingredient("6", "", "Eier (Größe M)"), Ingredient("4", "EL", "Olivenöl"), Ingredient("1", "Bund", "Petersilie"),
        Ingredient("250", "ml", "Milch"), Ingredient("800", "g", "Kartoffeln, festkochend"))
    private val mayonnaise = recipe("perso-mayonnaise", "Mayonnaise", 4, "",
        Ingredient("2", "", "Eigelb (Größe M)"), Ingredient("2", "EL", "natives Olivenöl extra"), Ingredient("100", "ml", "Vollmilch"),
        Ingredient("1", "TL", "Senf, mittelscharf"))

    /** Cloud activé et une clé enregistrée (son chiffre seulement : le Keystore n'existe pas dans les essais). */
    private fun assistantReady() {
        app.getSharedPreferences("toque-ai", Context.MODE_PRIVATE).edit().putBoolean("cloud", true).putString("encryptedKey", "essai").commit()
    }

    /** Deux recettes dont les règles laissent les œufs, l'huile et le lait sur deux lignes chacun. */
    private fun twoRecipesOnTheList() {
        for (r in listOf(tortilla, mayonnaise)) app.recipes.saveUser(r)
        waitFor("recettes enregistrées") { listOf(tortilla, mayonnaise).all { r -> app.recipes.index.entries.any { it.id == r.id } } }
        assertTrue(store.addToList(tortilla, 4))
        assertTrue(store.addToList(mayonnaise, 4))
        assertEquals(listOf("6 Eier (Größe M)", "4 EL Olivenöl", "1 Bund Petersilie", "250 ml Milch", "800 g Kartoffeln, festkochend",
            "2 Eigelb (Größe M)", "2 EL natives Olivenöl extra", "100 ml Vollmilch", "1 TL Senf, mittelscharf"), lines())
    }

    /** Ce que l'IA répondrait pour ces neuf lignes : un rayon chacune, et trois groupes. */
    private fun tidyAnswer() = ShopTidy.Answer(
        mapOf(1 to "chilled", 2 to "spices", 3 to "produce", 4 to "chilled", 5 to "produce", 6 to "chilled", 7 to "spices", 8 to "chilled", 9 to "spices"),
        listOf(ShopTidy.Group("part", 1, listOf(6)), ShopTidy.Group("same", 2, listOf(7)), ShopTidy.Group("same", 4, listOf(8))))

    private fun left(v: View): Int {
        val at = IntArray(2)
        v.getLocationInWindow(at)
        return at[0]
    }

    private fun shopping() = activity.current as ShoppingScreen

    /** Sans fournisseur d'IA prêt, l'écran est celui d'avant : pas de bouton, pas de rayon. */
    @Test fun withoutAnAiProviderTheListIsAsBefore() {
        start()
        twoRecipesOnTheList()
        activity.push(ShoppingScreen(activity))
        layout()
        assertTrue(described(TIDY).isEmpty())
        for (section in ShopSection.values()) assertTrue(section.id, seen(section.label).isEmpty())
        assertTrue(store.memory.isEmpty)
        assertEquals(1, seen("Eier (Größe M)").size)
    }

    /** Le bouton dit d'abord ce qui part et vers qui ; rien ne change tant que la personne n'a pas confirmé, ni si la demande échoue. */
    @Test fun nothingIsSentBeforeTheNamesAreAnnounced() {
        start()
        assistantReady()
        twoRecipesOnTheList()
        activity.push(ShoppingScreen(activity))
        layout()
        clickDescribed(TIDY)
        assertEquals(1, seen("Ranger la liste avec l'IA ?").size)
        val message = views().filterIsInstance<TextView>().single { shown(it) && it.text.startsWith("Les noms des 9 articles à acheter sont envoyés à OpenAI") }
        assertTrue(message.text.toString(), message.text.contains("rien n'est réuni sans votre accord") && message.text.contains("Coût indicatif"))
        click("Annuler")
        assertTrue(seen("Ranger la liste avec l'IA ?").isEmpty())
        assertTrue(store.memory.isEmpty)
        // Confirmée, la demande échoue ici (aucune clé lisible dans les essais) : la carte le dit, la liste n'a pas changé.
        val before = lines()
        clickDescribed(TIDY)
        click("Ranger")
        waitFor("demande refusée") { seen("La liste n'a pas été rangée").isNotEmpty() }
        assertTrue(seen("Annuler").isEmpty())
        click("Fermer")
        assertEquals(before, lines())
        assertTrue(store.memory.isEmpty)
        assertTrue(described(TIDY).single().isEnabled)
    }

    /** La réponse range la liste par rayon, et propose ce qui va ensemble : seul ce qui reste coché est réuni. */
    @Test fun theAnswerSortsTheListAndOnlyTickedProposalsAreApplied() {
        start()
        assistantReady()
        twoRecipesOnTheList()
        I18n.select("de")
        activity.push(ShoppingScreen(activity))
        layout()
        shopping().receive(ShopTidy.lines(store.shopping), tidyAnswer())
        layout()
        // Chaque proposition telle qu'elle serait ensuite, avec dessous les lignes d'aujourd'hui.
        assertEquals(1, seen(tr("Réunir ces lignes ?")).size)
        assertEquals(1, seen("6 Eier (Größe M) + 2 Eigelb (Größe M)").size)
        assertEquals(1, seen("6 Eier (Größe M)  ·  2 Eigelb (Größe M)").size)
        assertEquals(1, seen("6 EL Olivenöl").size)
        assertEquals(1, seen("4 EL Olivenöl  ·  2 EL natives Olivenöl extra").size)
        assertEquals(1, seen("350 ml Milch").size)
        val apply = seen(tr("Appliquer")).single()
        assertTrue("carte coupée : ${bottom(apply)}", bottom(apply) <= 600 - 12)
        shot("courses-11-propositions-de-l-ia")
        // Rien n'est encore réuni ; les rayons, eux, sont déjà retenus.
        assertEquals(9, store.shopping.open)
        assertEquals(9, store.memory.sections.size)
        // Le lait entier reste à part : décoché, il ne sera plus proposé.
        clickDescribed("350 ml Milch")
        click(tr("Appliquer"))
        layout()
        assertEquals(listOf("6 Eier (Größe M) + 2 Eigelb (Größe M)", "6 EL Olivenöl", "1 Bund Petersilie", "250 ml Milch", "800 g Kartoffeln, festkochend",
            "100 ml Vollmilch", "1 TL Senf, mittelscharf"), lines())
        assertEquals(2, store.memory.joins)
        assertTrue(store.memory.refused("Vollmilch", "Milch"))
        // À l'écran : les rayons dans l'ordre du magasin, la ligne des œufs avec ses jaunes à côté.
        val titles = listOf(ShopSection.PRODUCE, ShopSection.CHILLED, ShopSection.SPICES).map { seen(it.label).single() }
        assertEquals(titles.map { bottom(it) }.sorted(), titles.map { bottom(it) })
        assertTrue(seen(ShopSection.PANTRY.label).isEmpty() && seen(tr("Pas encore rangé")).isEmpty())
        assertEquals(1, seen("Eier (Größe M) + 2 Eigelb (Größe M)").size)
        // Les œufs et l'huile viennent des deux recettes.
        assertEquals(2, seen("Tortilla, Mayonnaise").size)
        // Le texte du téléphone suit le même ordre, sans titre de rayon.
        assertEquals("1 Bund Petersilie\n800 g Kartoffeln, festkochend\n6 Eier (Größe M) + 2 Eigelb (Größe M)\n250 ml Milch\n100 ml Vollmilch\n6 EL Olivenöl\n1 TL Senf, mittelscharf",
            store.shopping.codes(ShoppingScreen.QR_BYTES, store.memory).joinToString(""))
        shot("courses-10-rangee-par-rayon")
        // Une ligne cochée descend sous son propre titre.
        clickDescribed("250 ml Milch")
        layout()
        assertTrue(bottom(seen(tr("Cochés")).single()) > bottom(seen(ShopSection.SPICES.label).single()))
        // Le lait refusé ne revient pas, même si l'IA le propose de nouveau.
        clickDescribed("250 ml Milch")
        val sent = ShopTidy.lines(store.shopping)
        assertEquals(listOf("Milch", "Vollmilch"), listOf(sent[3].name, sent[5].name))
        shopping().receive(sent, ShopTidy.Answer(emptyMap(), listOf(ShopTidy.Group("same", 4, listOf(6)))))
        idle(2)
        assertTrue(seen(tr("Réunir ces lignes ?")).isEmpty())
        assertEquals(7, store.shopping.open)
    }

    /** Une ligne réunie porte une fourche : la toucher, ou un appui long à la molette, la sépare, et les produits restent séparés ensuite. */
    @Test fun aJoinedLineIsSplitAgainAndStaysSplit() {
        start()
        assistantReady()
        twoRecipesOnTheList()
        activity.push(ShoppingScreen(activity))
        layout()
        shopping().receive(ShopTidy.lines(store.shopping), tidyAnswer())
        click("Appliquer")
        layout()
        assertEquals(6, store.shopping.open)
        assertEquals(3, store.memory.joins)
        // Au doigt : la fourche de la ligne des œufs.
        clickDescribed("Séparer « Eier (Größe M) »")
        assertEquals(1, seen("Séparer cette ligne ?").size)
        click("Séparer")
        assertTrue(lines().containsAll(listOf("6 Eier (Größe M)", "2 Eigelb (Größe M)")))
        assertTrue(store.memory.refused("Eigelb (Größe M)", "Eier (Größe M)"))
        assertEquals(2, store.memory.joins)
        assertTrue(described("Séparer « Eier (Größe M) »").isEmpty())
        // À la molette : un appui long sur une ligne simple ne fait rien ; sur la ligne de l'huile, il ouvre la même question.
        layout()
        val screen = shopping()
        val order = store.shopping.ordered(store.memory).map { it.line }
        assertEquals("1 Bund Petersilie", order[0])
        screen.onKnob(1)
        assertFalse(screen.onKnobLongPress())
        screen.onKnob(order.indexOf("6 EL Olivenöl"))
        assertTrue(screen.onKnobLongPress())
        idle(2)
        assertEquals(1, seen("Séparer cette ligne ?").size)
        click("Séparer")
        assertTrue(lines().containsAll(listOf("4 EL Olivenöl", "2 EL natives Olivenöl extra")))
        // Une recette de plus : ce qui a été séparé le reste, ce qui est resté réuni accueille la suite.
        val flan = recipe("perso-flan", "Flan", 4, "", Ingredient("3", "", "Eigelb (Größe M)"), Ingredient("200", "ml", "Vollmilch"))
        app.recipes.saveUser(flan)
        waitFor("recette enregistrée") { app.recipes.index.entries.any { it.id == flan.id } }
        assertTrue(store.addToList(flan, 4))
        assertTrue(lines().containsAll(listOf("6 Eier (Größe M)", "5 Eigelb (Größe M)", "550 ml Milch")))
    }

    /** Ce qui a été décidé une fois sert à la liste suivante, sans nouvelle demande ; les réglages permettent de l'oublier. */
    @Test fun whatWasDecidedServesTheNextListUntilItIsForgotten() {
        start()
        assistantReady()
        twoRecipesOnTheList()
        activity.push(ShoppingScreen(activity))
        layout()
        shopping().receive(ShopTidy.lines(store.shopping), tidyAnswer())
        click("Appliquer")
        // Les courses sont faites : tout est coché puis retiré.
        for (item in store.shopping.items) store.toggle(item.key)
        store.clearChecked()
        assertTrue(store.shopping.isEmpty)
        // La semaine suivante, les mêmes recettes : réunies et rangées d'office.
        assertTrue(store.addToList(mayonnaise, 4))
        assertTrue(store.addToList(tortilla, 4))
        assertEquals(listOf("1 TL Senf, mittelscharf", "6 Eier (Größe M) + 2 Eigelb (Größe M)", "6 EL Olivenöl", "1 Bund Petersilie", "350 ml Milch",
            "800 g Kartoffeln, festkochend"), lines())
        layout()
        assertEquals(1, seen(ShopSection.PRODUCE.label).size)
        assertEquals("1 Bund Petersilie", store.shopping.ordered(store.memory).first().line)
        activity.back()
        idle(2)
        // Réglages › Assistant IA : ce qui est retenu, et de quoi l'oublier.
        activity.push(SettingsScreen(activity, SettingsScreen.Family.AI))
        layout()
        assertTrue(views().filterIsInstance<TextView>().any { shown(it) && it.text.endsWith("Retenu sur le robot : le rayon de 9 produits, 3 regroupements.") })
        click("Oublier les rayons et les regroupements")
        assertEquals(1, seen("Oublier les rayons et les regroupements ?").size)
        click("Oublier")
        assertTrue(store.memory.isEmpty)
        assertTrue(views().filterIsInstance<TextView>().any { shown(it) && it.text.endsWith("Retenu sur le robot : le rayon de 0 produits, 0 regroupements.") })
        // La liste garde ce qui y est déjà réuni, mais n'a plus de rayons.
        assertTrue(lines().contains("6 Eier (Größe M) + 2 Eigelb (Größe M)"))
        assertEquals(listOf<ShopSection?>(null), store.shopping.sections(store.memory).map { it.first })
    }

    /** Dans chaque langue, le bouton tient à côté des deux autres, et les cartes de l'IA tiennent à l'écran. */
    @Test fun theTidyButtonAndItsCardsFitInEveryLanguage() {
        start()
        assistantReady()
        twoRecipesOnTheList()
        for (lang in listOf("fr", "en", "de", "es", "it", "pl", "cs", "pt-PT", "uk", "ca")) {
            I18n.select(lang)
            activity.push(ShoppingScreen(activity))
            layout()
            val button = described(tr(TIDY)).single()
            if (lang != "fr") assertFalse("$lang : texte traduit", tr(TIDY) == TIDY)
            val qr = views().filterIsInstance<QrView>().single { shown(it) }
            assertTrue("$lang : bouton coupé, ${left(button) + button.width} > ${left(qr) - 24}", left(button) + button.width <= left(qr) - 24)
            for (label in listOf("Ajouter un article", "Retirer les cochés")) assertEquals("$lang : $label sur une ligne", 1, seen(tr(label)).single().lineCount)
            clickDescribed(tr(TIDY))
            layout()
            val go = seen(tr("Ranger")).single()
            assertTrue("$lang : question coupée, ${bottom(go)}", bottom(go) <= 600 - 12)
            if (lang == "de") shot("courses-12-question-avant-l-envoi")
            click(tr("Annuler"))
            shopping().receive(ShopTidy.lines(store.shopping), tidyAnswer())
            layout()
            val apply = seen(tr("Appliquer")).single()
            assertTrue("$lang : propositions coupées, ${bottom(apply)}", bottom(apply) <= 600 - 12)
            assertEquals("$lang : conseil sur deux lignes au plus", true, seen(tr("Décochez ce qui doit rester séparé : Toque ne le proposera plus.")).single().lineCount <= 2)
            click(tr("Annuler"))
            layout()
            // Les titres des rayons tiennent sur une ligne.
            for (section in listOf(ShopSection.PRODUCE, ShopSection.CHILLED, ShopSection.SPICES)) assertEquals("$lang : ${section.id}", 1, seen(section.label).single().lineCount)
            activity.back()
            idle(2)
        }
    }
}
