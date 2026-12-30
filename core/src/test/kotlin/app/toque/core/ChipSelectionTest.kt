package app.toque.core

import app.toque.core.i18n.I18n
import app.toque.core.recipes.ChipSelection
import app.toque.core.recipes.Ingredient
import app.toque.core.recipes.IngredientGroup
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeChip
import app.toque.core.recipes.RecipeFilter
import app.toque.core.recipes.RecipeSort
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.SearchIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plusieurs pastilles à la fois et tri de la liste du robot (recettes inventées). */
class ChipSelectionTest {
    private fun r(id: String, title: String, cat: String, min: Int, rating: Double = 0.0, votes: Int = 0, fav: Boolean = false,
                  user: Boolean = false, ingredients: List<String> = emptyList()) =
        Recipe(id = id, title = title, category = cat, totalMinutes = min, rating = rating, ratingCount = votes, favorite = fav,
            source = if (user) RecipeSource.USER else RecipeSource.IMPORTED,
            ingredients = listOf(IngredientGroup(items = ingredients.map { Ingredient("1", "", it) })))

    private val recipes = listOf(
        r("1", "Pâte à pizza", "Pâtes", 7, 4.2, 30, ingredients = listOf("farine", "eau")),
        r("2", "Risotto aux champignons", "Plats", 40, 4.8, 12, ingredients = listOf("riz", "champignons")),
        r("3", "Compote de pommes", "Desserts", 20, 4.7, 80, fav = true, ingredients = listOf("pommes", "eau")),
        r("4", "Soupe de légumes", "Soupes", 30, ingredients = listOf("carottes", "eau")),
        r("5", "Crème anglaise", "Desserts", 15, 4.8, 126, fav = true, ingredients = listOf("lait", "oeufs")),
        r("6", "Riz au lait", "Desserts", 45, 4.5, 40, ingredients = listOf("riz", "lait")),
        r("7", "Soupe de potiron", "Soupes", 0, 4.8, 12, ingredients = listOf("potiron")),
        r("8", "Houmous", "Entrées", 10, 3.9, 5),
        r("9", "Mousse au chocolat", "Desserts", 25, 4.7, 80),
        r("10", "Flan pâtissier", "Desserts", 0),
        r("perso-veloute", "Velouté de potimarron", "Soupes", 35, user = true, ingredients = listOf("potimarron", "eau")),
        r("perso-tarte", "Tarte aux pommes", "Desserts", 25, fav = true, user = true, ingredients = listOf("pommes", "farine")),
    )
    private val index = SearchIndex(recipes)
    private val recent = listOf("6", "perso-veloute", "1")
    private val frequent = listOf("1", "6")
    private val toTry = listOf("9", "2", "perso-tarte")

    private fun ids(s: ChipSelection, q: String = "", sort: RecipeSort = RecipeSort.TITLE) =
        s.select(index, q, sort, { recent }, { frequent }, { toTry }).map { it.entry.id }

    private val desserts = RecipeChip.category("Desserts")

    @Test fun tapsCombineFiltersAndKeepUsageViewsAlone() {
        var s = ChipSelection()
        assertTrue(s.isAll)
        assertTrue(s.isOn(RecipeChip.ALL))
        s = s.tap(desserts)
        s = s.tap(RecipeChip.QUICK)
        assertEquals(ChipSelection(category = "Desserts", quick = true), s)
        assertFalse(s.isOn(RecipeChip.ALL))
        assertTrue(s.isOn(desserts) && s.isOn(RecipeChip.QUICK))
        assertFalse(s.isOn(RecipeChip.category("Soupes")))
        // Une seule catégorie : une autre remplace la première, la même l'éteint.
        assertEquals("Soupes", s.tap(RecipeChip.category("Soupes")).category)
        assertEquals(ChipSelection(quick = true), s.tap(desserts))
        // Favoris et Mes recettes s'ajoutent, puis s'éteignent.
        s = s.tap(RecipeChip.FAVORITES).tap(RecipeChip.USER)
        assertEquals(ChipSelection("Desserts", quick = true, favorites = true, user = true), s)
        assertEquals(ChipSelection("Desserts", quick = true, user = true), s.tap(RecipeChip.FAVORITES))
        // Toutes efface tout.
        assertEquals(ChipSelection(), s.tap(RecipeChip.ALL))
        // Récentes : seule, les filtres s'effacent ; un filtre ensuite quitte la vue ; un second appui revient à Toutes.
        val rec = s.tap(RecipeChip.RECENT)
        assertEquals(ChipSelection(usage = RecipeChip.Kind.RECENT), rec)
        assertTrue(rec.byUsage && rec.isOn(RecipeChip.RECENT) && !rec.isOn(RecipeChip.FREQUENT) && !rec.isOn(RecipeChip.ALL))
        assertEquals(ChipSelection(usage = RecipeChip.Kind.FREQUENT), rec.tap(RecipeChip.FREQUENT))
        assertEquals(ChipSelection(favorites = true), rec.tap(RecipeChip.FAVORITES))
        assertEquals(ChipSelection(category = "Desserts"), rec.tap(desserts))
        assertEquals(ChipSelection(), rec.tap(RecipeChip.RECENT))
        // « À essayer » : une vue elle aussi, seule comme Récentes.
        val kept = s.tap(RecipeChip.TO_TRY)
        assertEquals(ChipSelection(usage = RecipeChip.Kind.TO_TRY), kept)
        assertTrue(kept.byUsage && kept.isOn(RecipeChip.TO_TRY) && !kept.isOn(RecipeChip.RECENT) && !kept.isOn(RecipeChip.ALL))
        assertEquals(kept, rec.tap(RecipeChip.TO_TRY))
        assertEquals(ChipSelection(favorites = true), kept.tap(RecipeChip.FAVORITES))
        assertEquals(ChipSelection(), kept.tap(RecipeChip.TO_TRY))
        // Éteindre le dernier filtre : retour à Toutes.
        assertTrue(ChipSelection(favorites = true).tap(RecipeChip.FAVORITES).isAll)
    }

    @Test fun filterOfEveryCombination() {
        for (cat in listOf("", "Desserts")) for (quick in listOf(false, true)) for (fav in listOf(false, true)) for (user in listOf(false, true)) {
            val s = ChipSelection(cat, quick, fav, user)
            assertEquals(RecipeFilter(cat, fav, if (user) RecipeSource.USER else null, if (quick) 30 else 0), s.filter)
            // Chaque recette montrée passe tous les filtres ; aucune qui les passe ne manque.
            val expected = recipes.filter { x ->
                (cat.isEmpty() || x.category == cat) && (!quick || (x.totalMinutes in 1..30)) && (!fav || x.favorite) &&
                    (!user || x.source == RecipeSource.USER)
            }.map { it.id }.toSet()
            assertEquals("$s", expected, ids(s).toSet())
        }
        // Le dessert rapide bien noté.
        assertEquals(listOf("5", "3", "9", "perso-tarte"), ids(ChipSelection("Desserts", quick = true), sort = RecipeSort.RATING))
        assertEquals(listOf("perso-tarte"), ids(ChipSelection("Desserts", favorites = true, user = true)))
        assertEquals(emptyList<String>(), ids(ChipSelection("Entrées", user = true)))
    }

    @Test fun oneChipSelectsLikeThePhone() {
        val texts = listOf("", "soupe", "riz", "lait, riz", "pomes", "xyzzy")
        for (chip in RecipeChip.list(index) + RecipeChip.category("Inconnue")) for (q in texts) {
            val phone = RecipeChip.select(index, chip, q, { recent }, { frequent }, toTryIds = { toTry }).map { it.entry.id }
            assertEquals("${chip.key} « $q »", phone, ids(ChipSelection.of(chip), q))
            assertTrue(ChipSelection.of(chip).isOn(chip))
        }
    }

    @Test fun sortByRatingThenVotesUnratedLast() {
        // 4,8 : 126 notes, puis 12 notes (à égalité : par titre) ; sans note à la fin, par titre.
        assertEquals(listOf("5", "2", "7", "3", "9", "6", "1", "8", "10", "4", "perso-tarte", "perso-veloute"),
            ids(ChipSelection(), sort = RecipeSort.RATING))
    }

    @Test fun sortByDurationUnknownLast() {
        assertEquals(listOf("1", "8", "5", "3", "9", "perso-tarte", "4", "perso-veloute", "2", "6", "10", "7"),
            ids(ChipSelection(), sort = RecipeSort.DURATION))
        // Ensemble avec un filtre.
        assertEquals(listOf("5", "3", "9", "perso-tarte", "6", "10"), ids(ChipSelection("Desserts"), sort = RecipeSort.DURATION))
    }

    @Test fun textKeepsRelevanceUnlessASortIsChosen() {
        // Sans tri choisi : la pertinence, comme avant.
        assertEquals(index.search("pommes", RecipeFilter(), Int.MAX_VALUE).map { it.entry.id }, ids(ChipSelection(), "pommes"))
        // Avec un tri : les mêmes recettes, dans l'ordre du tri.
        val found = ids(ChipSelection(), "pommes").toSet()
        val rated = ids(ChipSelection(), "pommes", RecipeSort.RATING)
        assertEquals(found, rated.toSet())
        assertEquals(listOf("3", "perso-tarte"), rated)
        // Par ingrédients : idem.
        assertEquals(listOf("5", "6"), ids(ChipSelection(), "lait, oeufs", RecipeSort.DURATION))
    }

    @Test fun usageViewsKeepTheirOrder() {
        val rec = ChipSelection.of(RecipeChip.RECENT)
        for (sort in RecipeSort.values()) assertEquals(recent, ids(rec, sort = sort))
        assertEquals(frequent, ids(ChipSelection.of(RecipeChip.FREQUENT), sort = RecipeSort.DURATION))
        for (sort in RecipeSort.values()) assertEquals(toTry, ids(ChipSelection.of(RecipeChip.TO_TRY), sort = sort))
        assertEquals(listOf("perso-tarte"), ids(ChipSelection.of(RecipeChip.TO_TRY), "tarte"))
    }

    @Test fun chipsKeepTheChosenOnes() {
        val lidl = SearchIndex(recipes.filter { it.source != RecipeSource.USER })
        assertFalse(RecipeChip.USER in ChipSelection().chips(lidl))
        assertTrue(RecipeChip.USER in ChipSelection(user = true).chips(lidl))
        // Une catégorie choisie qui n'existe plus reste visible pour pouvoir l'éteindre.
        assertEquals(RecipeChip.category("Disparue"), ChipSelection("Disparue").chips(index).last())
        assertEquals(RecipeChip.list(index), ChipSelection("Desserts").chips(index))
    }

    /** « Mes recettes » ou « Communauté » : une recette n'a qu'une origine, une pastille éteint l'autre. */
    @Test fun communityAndMineAreOneOrigin() {
        var s = ChipSelection().tap(RecipeChip.USER).tap(desserts)
        s = s.tap(RecipeChip.COMMUNITY)
        assertEquals(ChipSelection(category = "Desserts", community = true), s)
        assertTrue(s.isOn(RecipeChip.COMMUNITY) && s.isOn(desserts))
        assertFalse(s.isOn(RecipeChip.USER) || s.isAll)
        assertEquals(RecipeFilter(category = "Desserts", source = RecipeSource.COMMUNITY), s.filter)
        assertEquals(ChipSelection(category = "Desserts", user = true), s.tap(RecipeChip.USER))
        assertTrue(ChipSelection.of(RecipeChip.COMMUNITY).tap(RecipeChip.COMMUNITY).isAll)
        // Une vue par les cuissons efface tout, la communauté comme le reste.
        assertEquals(ChipSelection(usage = RecipeChip.Kind.RECENT), s.tap(RecipeChip.RECENT))
        // Allumée sans recette de la communauté (elles viennent de partir) : la pastille reste, pour l'éteindre.
        assertFalse(RecipeChip.COMMUNITY in ChipSelection().chips(index))
        assertTrue(RecipeChip.COMMUNITY in ChipSelection(community = true).chips(index))
        val both = SearchIndex(recipes + Recipe(id = "toqueapp-7", title = "Tiramisu du voisin", category = "Desserts", totalMinutes = 20,
            source = RecipeSource.COMMUNITY))
        assertEquals(listOf("toqueapp-7"), ChipSelection.of(RecipeChip.COMMUNITY).select(both, "").map { it.entry.id })
        assertEquals(listOf("toqueapp-7"), s.select(both, "").map { it.entry.id })
        assertEquals(emptyList<String>(), s.tap(RecipeChip.category("Soupes")).select(both, "").map { it.entry.id })
    }

    /** Fenêtre « Source » du robot : plusieurs origines à la fois, une seule reste comme avant (#190). */
    @Test fun severalOriginsAtOnce() {
        val all = SearchIndex(recipes + listOf(
            Recipe(id = "toqueapp-7", title = "Tiramisu du voisin", category = "Desserts", totalMinutes = 20, source = RecipeSource.COMMUNITY),
            Recipe(id = "mealie-1", title = "Gâteau Mealie", category = "Desserts", totalMinutes = 50, source = RecipeSource.MEALIE),
            Recipe(id = "web-9", title = "Crumble d'un membre", category = "Desserts", totalMinutes = 30, source = RecipeSource.LIDL_COMMUNITY)))
        fun shown(s: ChipSelection, q: String = "") = s.select(all, q).map { it.entry.id }.toSet()
        val lidl = recipes.filter { it.source == RecipeSource.IMPORTED }.map { it.id }.toSet()
        // Lidl et Communauté : les deux à la fois, dans l'ordre fixe des pastilles.
        var s = ChipSelection().toggleOrigin(RecipeChip.IMPORTED).toggleOrigin(RecipeChip.COMMUNITY)
        assertEquals(listOf(RecipeChip.COMMUNITY, RecipeChip.IMPORTED), s.origins.toList())
        assertEquals(listOf(RecipeChip.COMMUNITY, RecipeChip.IMPORTED), ChipSelection().toggleOrigin(RecipeChip.COMMUNITY).toggleOrigin(RecipeChip.IMPORTED).origins.toList())
        assertEquals(lidl + "toqueapp-7", shown(s))
        assertTrue(s.isOn(RecipeChip.IMPORTED) && s.isOn(RecipeChip.COMMUNITY))
        assertFalse(s.isOn(RecipeChip.MEALIE) || s.isAll)
        assertEquals(null, s.origin)
        assertTrue(s.hasFilters)
        assertEquals(RecipeFilter(sources = setOf(RecipeSource.COMMUNITY, RecipeSource.IMPORTED)), s.filter)
        // Avec catégorie, favoris, « 30 min max » et texte, comme une seule origine.
        assertEquals(setOf("toqueapp-7", "3", "5", "9"), shown(s.tap(desserts).tap(RecipeChip.QUICK)))
        assertEquals(setOf("toqueapp-7"), shown(s, "tiramisu"))
        // Une origine qu'on éteint : les autres restent ; la dernière éteinte : toutes les recettes.
        s = s.toggleOrigin(RecipeChip.IMPORTED)
        assertEquals(ChipSelection(community = true), s)
        assertEquals(RecipeFilter(source = RecipeSource.COMMUNITY), s.filter)
        assertTrue(s.toggleOrigin(RecipeChip.COMMUNITY).isAll)
        // Trois origines, puis « Toutes » (withOrigin(null)) les éteint toutes et garde la catégorie.
        val three = ChipSelection(category = "Desserts").toggleOrigin(RecipeChip.MEALIE).toggleOrigin(RecipeChip.LIDL_COMMUNITY).toggleOrigin(RecipeChip.USER)
        assertEquals(setOf("mealie-1", "web-9", "perso-tarte"), shown(three))
        assertEquals(ChipSelection(category = "Desserts"), three.withOrigin(null))
        // Une seule origine choisie (fenêtre ou pastille) remplace toutes les autres, comme avant.
        assertEquals(ChipSelection(category = "Desserts", mealie = true), three.withOrigin(RecipeChip.MEALIE))
        assertEquals(ChipSelection(category = "Desserts", tandoor = true), three.tap(RecipeChip.TANDOOR))
        assertEquals(ChipSelection(category = "Desserts"), ChipSelection(category = "Desserts", mealie = true).tap(RecipeChip.MEALIE))
        // Depuis une vue par les cuissons, comme une pastille : la vue part.
        assertEquals(ChipSelection(user = true), ChipSelection.of(RecipeChip.RECENT).toggleOrigin(RecipeChip.USER))
        // Un filtre sans origine ou avec une seule ne change pas (téléphone, raccourcis).
        assertEquals(RecipeFilter(category = "Desserts", source = RecipeSource.MEALIE), three.withOrigin(RecipeChip.MEALIE).filter)
    }

    /** Les origines offertes par la fenêtre : celles du catalogue dans l'ordre des pastilles, Lidl dès qu'une autre existe. */
    @Test fun sourceChoicesOfferLidl() {
        val lidlAndMine = SearchIndex(recipes)
        assertEquals(listOf(RecipeChip.USER, RecipeChip.IMPORTED), ChipSelection().sourceChoices(lidlAndMine))
        val withMealie = SearchIndex(recipes + Recipe(id = "mealie-1", title = "Gâteau Mealie", source = RecipeSource.MEALIE))
        assertEquals(listOf(RecipeChip.USER, RecipeChip.IMPORTED, RecipeChip.MEALIE), ChipSelection().sourceChoices(withMealie))
        // Même ordre que les pastilles de la 0.16.1, Lidl à sa place.
        assertEquals(RecipeChip.list(withMealie).filter { it in ChipSelection.ORIGINS },
            ChipSelection().sourceChoices(withMealie).filter { it != RecipeChip.IMPORTED })
        // Allumée sans recette (elles viennent de partir) : reste offerte, pour l'éteindre.
        assertEquals(listOf(RecipeChip.USER, RecipeChip.IMPORTED, RecipeChip.TANDOOR), ChipSelection(tandoor = true).sourceChoices(lidlAndMine))
        // Une seule origine autre que Lidl : offerte comme en 0.16.1 ; Lidl seul : rien à choisir.
        assertEquals(listOf(RecipeChip.USER), ChipSelection().sourceChoices(SearchIndex(recipes.filter { it.source == RecipeSource.USER })))
        assertEquals(emptyList<RecipeChip>(), ChipSelection().sourceChoices(SearchIndex(recipes.filter { it.source == RecipeSource.IMPORTED })))
    }

    @Test fun sortLabels() {
        assertEquals(listOf("A à Z", "Par auteur", "Les mieux notées", "Les plus rapides"), RecipeSort.values().map { it.label(false) })
        assertEquals("Pertinence", RecipeSort.TITLE.label(true))
        assertEquals("Par auteur", RecipeSort.AUTHOR.label(true))
        assertEquals("Les mieux notées", RecipeSort.RATING.label(true))
        I18n.select("fr")
    }

    private fun by(id: String, title: String, author: String, tags: List<String> = emptyList(), category: String = "Plats", source: RecipeSource = RecipeSource.USER) =
        Recipe(id = id, title = title, category = category, author = author, tags = tags, source = source)

    private val shelf = SearchIndex(listOf(
        by("a", "Ragoût", "Zoé Martin"),
        by("b", "Curry de lentilles", "Zoé Martin", listOf("Vegan")),
        by("c", "Salade", "anna", listOf("Vegetarisch"), "Salades"),
        by("d", "Brioche", "Anna", category = "Salades"),
        by("e", "Purée", ""),
        by("f", "Rôti", "Paul", listOf("Nicht vegetarisch")),
        by("web-1", "Tarte", "Monsieur Cuisine Official", source = RecipeSource.IMPORTED),
        by("web-2", "Soupe", "Monsieur Cuisine Official", source = RecipeSource.IMPORTED),
    ))

    private fun onShelf(s: ChipSelection, sort: RecipeSort, q: String = "") = s.select(shelf, q, sort, { emptyList() }, { emptyList() }).map { it.entry.id }

    /** Auteurs de plusieurs recettes, sans l'auteur officiel ; un auteur choisi éteint les origines, et l'inverse. */
    @Test fun authorsAreOfferedAndChosen() {
        assertEquals(listOf("Zoé Martin" to 2), shelf.authors())
        assertEquals(listOf("Zoé Martin" to 2, "anna" to 1, "Anna" to 1, "Paul" to 1), shelf.authors(min = 1))
        assertEquals(emptyList<Pair<String, Int>>(), shelf.authors("Salades"))
        val zoe = ChipSelection(user = true, quick = true).withAuthor("Zoé Martin")
        assertEquals(ChipSelection(quick = true, author = "Zoé Martin"), zoe)
        assertTrue(zoe.hasFilters && !zoe.isAll)
        assertEquals(setOf("a", "b"), onShelf(zoe.copy(quick = false), RecipeSort.TITLE).toSet())
        assertEquals(ChipSelection(quick = true, user = true), zoe.toggleOrigin(RecipeChip.USER))
        assertEquals(ChipSelection(quick = true), zoe.withAuthor(""))
        assertEquals(ChipSelection(author = "Paul"), ChipSelection(usage = RecipeChip.Kind.RECENT).withAuthor("Paul"))
        // Le nom d'un auteur se cherche ; celui des recettes officielles, non.
        assertEquals(setOf("a", "b"), onShelf(ChipSelection(), RecipeSort.TITLE, "zoe").toSet())
        assertEquals(emptyList<String>(), onShelf(ChipSelection(), RecipeSort.TITLE, "official"))
    }

    @Test fun sortsByAuthorThenTitle() {
        assertEquals(listOf("d", "c", "web-2", "web-1", "f", "b", "a", "e"), onShelf(ChipSelection(), RecipeSort.AUTHOR))
    }

    @Test fun vegetarianGoesByTheLabels() {
        val veg = ChipSelection().tap(RecipeChip.VEGETARIAN)
        assertEquals(setOf("b", "c"), onShelf(veg, RecipeSort.TITLE).toSet())
        assertTrue(RecipeChip.VEGETARIAN in RecipeChip.list(shelf, null))
        assertFalse(RecipeChip.VEGETARIAN in RecipeChip.list(index, null))
        assertEquals(ChipSelection(), veg.tap(RecipeChip.VEGETARIAN))
    }
}
