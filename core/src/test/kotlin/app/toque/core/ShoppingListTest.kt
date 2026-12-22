package app.toque.core

import app.toque.core.plan.ShoppingList
import app.toque.core.plan.ShoppingListCodec
import app.toque.core.recipes.Ingredient
import app.toque.core.recipes.IngredientGroup
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.forServings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ShoppingListTest {
    private fun recipe(id: String, title: String, servings: Int, vararg items: Ingredient) =
        Recipe(id = id, title = title, servings = servings, ingredients = listOf(IngredientGroup("", items.toList())))

    private val soup = recipe("r-soup", "Soupe de potimarron", 4,
        Ingredient("800", "g", "potimarron"),
        Ingredient("1", "", "oignon"),
        Ingredient("0,5", "l", "bouillon"),
        Ingredient("", "", "sel"),
        Ingredient("un peu", "", "muscade"),
    )
    private val chili = recipe("r-chili", "Chili con carne", 4,
        Ingredient("650", "g", "viande hachée"),
        Ingredient("2", "", "oignons"),
        Ingredient("2", "boîtes", "haricots rouges"),
        Ingredient("750", "ml", "bouillon"),
        Ingredient("", "", "sel"),
    )

    private fun ShoppingList.lines() = shown.map { it.line }

    @Test fun oneRecipeGivesOneLinePerIngredient() {
        val l = ShoppingList().add(soup, "a")
        assertEquals(listOf("800 g potimarron", "1 oignon", "500 ml bouillon", "sel", "un peu muscade"), l.lines())
        assertEquals(5, l.open)
        assertEquals(listOf("r-soup" to "Soupe de potimarron"), l.recipes())
        assertEquals(listOf("Soupe de potimarron"), l.items.first().titles)
    }

    @Test fun equalIngredientsOfTwoRecipesAreAddedUp() {
        val l = ShoppingList().add(soup, "a").add(chili, "b")
        // Oignon + oignons : 3, au pluriel ; bouillon : 0,5 l + 750 ml ; sel : une seule ligne.
        assertEquals(
            listOf("800 g potimarron", "3 oignons", "1,25 l bouillon", "sel", "un peu muscade", "650 g viande hachée", "2 boîtes haricots rouges"),
            l.lines(),
        )
        val onions = l.items.first { it.name == "oignons" }
        assertEquals(listOf("Soupe de potimarron", "Chili con carne"), onions.titles)
    }

    @Test fun oneLinePerProductEvenWhenUnitsDiffer() {
        val a = recipe("a", "A", 2, Ingredient("2", "", "tomates"), Ingredient("1", "boîte", "maïs"), Ingredient("1", "", "Ei"),
            Ingredient("2", "c. à c.", "sel"), Ingredient("un peu", "", "muscade"))
        val b = recipe("b", "B", 2, Ingredient("400", "g", "tomates"), Ingredient("1", "sachet", "maïs"), Ingredient("1", "", "Eis"),
            Ingredient("1", "pincée", "sel"), Ingredient("", "", "sel"), Ingredient("1", "pincée", "muscade"))
        val l = ShoppingList().add(a, "a").add(b, "b")
        // Pièces et grammes, boîte et sachet, cuillerées et pincées : côte à côte sur la ligne du produit.
        // « Ei » et « Eis » restent deux produits.
        assertEquals(listOf("400 g + 2 tomates", "1 boîte + 1 sachet maïs", "1 Ei", "2 c. à c. + 1 pincée sel", "1 pincée + un peu muscade", "1 Eis"), l.lines())
        assertEquals(listOf("400 g", "2"), l.items.first().quantities)
        assertEquals(listOf("A", "B"), l.items.first { it.name == "sel" }.titles)
    }

    @Test fun tapWaterIsNotBought() {
        val r = recipe("r", "Soupe", 4, Ingredient("1500", "g", "Wasser"), Ingredient("", "", "Kaltes Wasser"), Ingredient("1", "l", "eau tiède"),
            Ingredient("200", "ml", "acqua fredda"), Ingredient("100", "g", "Wasser zum Garen"), Ingredient("500", "ml", "Mineralwasser, sprudelnd"),
            Ingredient("1", "EL", "Orangenblütenwasser"), Ingredient("200", "g", "Fischfond oder Wasser"))
        assertEquals(listOf("500 ml Mineralwasser, sprudelnd", "1 EL Orangenblütenwasser", "200 g Fischfond oder Wasser"), ShoppingList().add(r, "a").lines())
        // Une recette qui ne demande que de l'eau n'apporte rien : elle n'est pas retenue.
        val water = recipe("w", "Eau chaude", 1, Ingredient("1", "l", "eau"))
        val l = ShoppingList().add(water, "w")
        assertTrue(l.isEmpty)
        assertFalse(l.has("w"))
    }

    @Test fun tinsAndAppliancesAreNotBought() {
        val cake = recipe("cake", "Kuchen", 12, Ingredient("250", "g", "Mehl (Type 405)"), Ingredient("", "", "Fett für die Form"),
            Ingredient("", "", "Springform (26 cm Ø)"), Ingredient("1", "", "Auflaufform (20 x 30 cm)"), Ingredient("", "", "12er Muffinblech"),
            Ingredient("", "", "Food-Processor"), Ingredient("", "", "Backpapier"), Ingredient("", "", "Küchengarn"),
            Ingredient("", "", "Öl für Schüssel und Form"), Ingredient("2", "EL", "Mehl (Type 405) für die Form"))
        // Les moules et l'appareil ne s'achètent pas ; le papier cuisson et la ficelle, si.
        assertEquals(listOf("250 g + 2 EL Mehl (Type 405)", "Fett", "Backpapier", "Küchengarn", "Öl für Schüssel und Form"), ShoppingList().add(cake, "a").lines())
    }

    @Test fun piecesAreRoundedUpSpoonfulsAreNot() {
        val a = recipe("a", "A", 2, Ingredient("½", "Stück", "Eier (Größe L)"), Ingredient("0,75", "Stück", "Knoblauchzehen"),
            Ingredient("½", "", "Zitrone"), Ingredient("½", "TL", "Zimt"), Ingredient("½", "Bund", "Petersilie"))
        val b = recipe("b", "B", 2, Ingredient("0,5", "", "Knoblauchzehe"), Ingredient("1", "", "Zitronen"), Ingredient("¼", "Tl", "Zimt"))
        assertEquals(listOf("1 Eier (Größe L)", "1 Knoblauchzehen", "1 Zitrone", "½ TL Zimt", "½ Bund Petersilie"), ShoppingList().add(a, "a").lines())
        assertEquals(listOf("1 Eier (Größe L)", "2 Knoblauchzehen", "2 Zitronen", "¾ TL Zimt", "½ Bund Petersilie"), ShoppingList().add(a, "a").add(b, "b").lines())
    }

    @Test fun theSameProductWrittenInSeveralWays() {
        val a = recipe("a", "Suppe", 4, Ingredient("1", "", "Zwiebel, groß (ca. 150 g)"), Ingredient("", "", "schwarzer Pfeffer, frisch gemahlen"),
            Ingredient("250", "g", "Butter, weich"), Ingredient("80", "g", "Ingwer, frisch"), Ingredient("2", "", "Zitronen, unbehandelt"),
            Ingredient("", "", "Salz und Pfeffer zum Abschmecken"), Ingredient("200", "g", "Zucker"), Ingredient("1", "", "rote Zwiebel"))
        val b = recipe("b", "Quark", 4, Ingredient("2", "Stück", "Zwiebeln"), Ingredient("1,5", "Msp.", "Pfeffer, schwarz, gemahlen"),
            Ingredient("1", "EL", "Butter zum Verarbeiten"), Ingredient("1", "TL", "Ingwer, gemahlen"), Ingredient("1", "", "Zitrone"),
            Ingredient("1", "Prise", "Salz"), Ingredient("50", "g", "Zucker, braun"), Ingredient("1", "", "Zwiebeln, rot"), Ingredient("1", "Msp", "Pfeffer, weiß, gemahlen"))
        assertEquals(listOf(
            // Taille, parenthèses, but, « noir » et « moulu » du poivre : le même produit.
            "3 Zwiebeln", "1 ½ Msp. Pfeffer", "250 g + 1 EL Butter",
            // Frais ou moulu, non traité ou non, blanc ou brun, rouge ou non : d'autres produits.
            "80 g Ingwer, frisch", "2 Zitronen, unbehandelt", "1 Prise Salz", "200 g Zucker", "2 Zwiebeln, rot",
            "1 TL Ingwer, gemahlen", "1 Zitrone", "50 g Zucker, braun", "1 Msp Pfeffer, weiß, gemahlen",
        ), ShoppingList().add(a, "a").add(b, "b").lines())
    }

    /** Trois plats d'une vraie semaine, avec les noms et les quantités tels que les recettes les écrivent. */
    @Test fun aRealWeek() {
        val soup = recipe("soup", "Hühnersuppe", 4,
            Ingredient("1", "", "Zwiebel, groß (ca. 150 g)"), Ingredient("80", "g", "Ingwer, frisch"), Ingredient("1", "TL", "neutrales Öl"),
            Ingredient("½", "", "Knoblauchknolle (5–6 Zehen)"), Ingredient("2", "", "Lorbeerblätter"), Ingredient("½", "TL", "schwarze Pfefferkörner"),
            Ingredient("1500", "g", "Wasser"), Ingredient("2", "TL", "Salz"), Ingredient("½", "TL", "Salz"),
            Ingredient("", "", "schwarzer Pfeffer, frisch gemahlen"), Ingredient("", "", "schwarzer Pfeffer, frisch gemahlen"))
        val quark = recipe("quark", "Pellkartoffeln mit Kräuterquark", 4,
            Ingredient("0,75", "Stück", "Knoblauchzehen"), Ingredient("7", "g", "Senf, mittelscharf"), Ingredient("45", "g", "Leinöl"),
            Ingredient("¼", "Tl", "Salz"), Ingredient("¾", "Tl", "Salz"), Ingredient("1,5", "Msp.", "Pfeffer, schwarz, gemahlen"),
            Ingredient("1000", "g", "Kartoffeln, festkochend"))
        val aioli = recipe("aioli", "Aioli", 2,
            Ingredient("0,5", "Stück", "Knoblauchzehen"), Ingredient("0,5", "Stück", "Eier (Größe L)"), Ingredient("5", "g", "Senf, mittelscharf"),
            Ingredient("¼", "Tl", "Salz"), Ingredient("0,5", "Msp.", "Pfeffer, schwarz, gemahlen"), Ingredient("125", "g", "Pflanzenöl"))
        val l = ShoppingList().add(soup, "plan:m1").add(quark, "plan:m2").add(aioli, "plan:m3")
        assertEquals(listOf(
            "1 Zwiebel, groß (ca. 150 g)", "80 g Ingwer, frisch", "1 TL neutrales Öl", "1 Knoblauchknolle (5–6 Zehen)", "2 Lorbeerblätter",
            "½ TL schwarze Pfefferkörner", "3 ¾ TL Salz", "2 Msp. Pfeffer", "2 Knoblauchzehen", "12 g Senf, mittelscharf", "45 g Leinöl",
            "1 kg Kartoffeln, festkochend", "1 Eier (Größe L)", "125 g Pflanzenöl",
        ), l.lines())
        assertEquals(listOf("Hühnersuppe", "Pellkartoffeln mit Kräuterquark", "Aioli"), l.items.first { it.name == "Pfeffer" }.titles)
    }

    @Test fun pluralsOfOtherLanguagesAreRecognised() {
        assertTrue(ShoppingList.sameWord("Zwiebel", "Zwiebeln"))
        assertTrue(ShoppingList.sameWord("Tomaten", "tomate"))
        assertTrue(ShoppingList.sameWord("rote  Zwiebel", "Rote Zwiebeln"))
        assertTrue(ShoppingList.sameWord("onion", "onions"))
        assertTrue(ShoppingList.sameWord("chou", "choux"))
        assertTrue(ShoppingList.sameWord("Ei", "Eier"))
        assertFalse(ShoppingList.sameWord("Ei", "Eis"))
        assertFalse(ShoppingList.sameWord("Öl", "Öle"))
        assertFalse(ShoppingList.sameWord("Butter", "Buttermilch"))
        assertFalse(ShoppingList.sameWord("riz", "risotto"))
    }

    @Test fun quantitiesFollowTheNumberOfPeople() {
        val l = ShoppingList().add(soup.forServings(8), "a")
        assertEquals(listOf("1,6 kg potimarron", "2 oignons", "1 l bouillon", "sel", "un peu muscade"), l.lines())
    }

    @Test fun theSameAdditionIsNotTakenTwice() {
        val once = ShoppingList().add(soup, "plan:m1")
        assertSame(once, once.add(soup, "plan:m1"))
        assertTrue(once.has("plan:m1"))
        // Une recette sans ingrédients ne change rien et n'est pas retenue.
        val empty = recipe("r-empty", "Vide", 2)
        assertSame(once, once.add(empty, "c"))
        assertFalse(once.has("c"))
        // Un autre ajout de la même recette (un autre jour) compte en plus.
        assertEquals("1,6 kg potimarron", once.add(soup, "plan:m2").lines().first())
    }

    @Test fun removingARecipeTakesBackExactlyItsShare() {
        val l = ShoppingList().add(soup, "a").add(chili, "b").addOwn("Essuie-tout")
        val without = l.removeRecipe("r-soup")
        assertEquals(listOf("2 oignons", "750 ml bouillon", "sel", "650 g viande hachée", "2 boîtes haricots rouges", "Essuie-tout"), without.lines())
        assertFalse(without.has("a"))
        assertTrue(without.has("b"))
        assertEquals(listOf("r-chili" to "Chili con carne"), without.recipes())
        assertSame(without, without.removeRecipe("r-soup"))
        // Reprise possible ensuite.
        assertEquals(l.add(soup, "x").open, without.add(soup, "a").open)
    }

    @Test fun tickedLinesGoLastAndNoLongerTakeAnything() {
        var l = ShoppingList().add(soup, "a")
        val onion = l.items.first { it.name == "oignon" }.key
        l = l.toggle(onion)
        assertEquals(4, l.open)
        assertEquals("1 oignon", l.lines().last())
        // Déjà acheté : le chili fait une nouvelle ligne d'oignons au lieu de grossir celle qui est cochée.
        l = l.add(chili, "b")
        assertEquals(listOf("2 oignons", "1 oignon"), l.shown.filter { it.name.startsWith("oignon") }.map { it.line })
        assertEquals("1 oignon", l.lines().last())
        val cleared = l.clearChecked()
        assertEquals(l.open, cleared.items.size)
        assertSame(cleared, cleared.clearChecked())
        // Ce qui a été acheté n'est pas repris depuis le planning.
        assertSame(cleared, cleared.add(soup, "a"))
    }

    @Test fun ownLines() {
        var l = ShoppingList().addOwn("  Essuie-tout \n ")
        assertEquals(listOf("Essuie-tout"), l.lines())
        assertSame(l, l.addOwn("essuie-tout"))
        assertSame(l, l.addOwn("   "))
        l = l.toggle(l.items.first().key).addOwn("Essuie-tout")
        assertEquals(2, l.items.size)
        assertEquals(ShoppingList.MAX_OWN, ShoppingList().addOwn("x".repeat(200)).items.first().text.length)
    }

    @Test fun textForThePhoneHoldsOnlyWhatIsLeftToBuy() {
        var l = ShoppingList().add(soup, "a").addOwn("Essuie-tout")
        l = l.toggle(l.items.first().key)
        assertEquals("1 oignon\n500 ml bouillon\nsel\nun peu muscade\nEssuie-tout", l.text())
        assertEquals(listOf(l.text()), l.pages(1000))
        val pages = l.pages(26)
        assertEquals(listOf("1 oignon\n500 ml bouillon", "sel\nun peu muscade", "Essuie-tout"), pages)
        assertTrue(ShoppingList().pages(100).isEmpty())
        // Les codes, collés l'un après l'autre dans une note, redonnent la liste : une ligne par article.
        val codes = l.codes(26)
        assertEquals(listOf("1 oignon\n500 ml bouillon\n", "sel\nun peu muscade\n", "Essuie-tout"), codes)
        assertEquals(l.text(), codes.joinToString(""))
        assertTrue(codes.all { it.toByteArray(Charsets.UTF_8).size <= 26 })
        assertEquals(listOf(l.text()), l.codes(1000))
    }

    /** La liste que la première version a enregistrée : une ligne par sorte de quantité, l'eau comprise. */
    @Test fun aListOfTheFirstVersionIsRegrouped() {
        fun src(name: String, amount: Double, unit: String = "", title: String = "Suppe", ref: String = "plan:m1") =
            """{"ref":"$ref","id":"r-$title","title":"$title","amount":$amount,"name":"$name","unit":"$unit"}"""
        val old = """{"v":1,"next":8,"refs":["plan:m1","plan:m2"],"items":[
            {"k":"i1","kind":"MASS","text":"","checked":false,"src":[${src("Wasser", 1500.0)}]},
            {"k":"i2","kind":"COUNT","text":"","checked":false,"src":[${src("Salz", 2.0, "TL")},${src("Salz", 0.25, "Tl", "Quark", "plan:m2")}]},
            {"k":"i3","kind":"TEXT","text":"","checked":false,"src":[${src("schwarzer Pfeffer, frisch gemahlen", 0.0)}]},
            {"k":"i4","kind":"TEXT","text":"un peu","checked":false,"src":[${src("muscade", 0.0)}]},
            {"k":"i5","kind":"COUNT","text":"","checked":false,"src":[${src("Pfeffer, schwarz, gemahlen", 1.5, "Msp.", "Quark", "plan:m2")}]},
            {"k":"i6","kind":"COUNT","text":"","checked":true,"src":[${src("Pfeffer, schwarz, gemahlen", 1.0, "Msp.", "Quark", "plan:m2")}]},
            {"k":"i7","kind":"OWN","text":"Essuie-tout","checked":false,"src":[]},
            {"k":"i8","kind":"TEXT","text":"","checked":false,"src":[${src("Springform (26 cm Ø)", 0.0)},${src("Salz und Pfeffer zum Abschmecken", 0.0)}]}
        ]}"""
        val l = ShoppingListCodec.decode(old)
        assertEquals(listOf("2 ¼ TL Salz", "1 ½ Msp. Pfeffer", "un peu muscade", "Essuie-tout", "1 Msp. Pfeffer, schwarz, gemahlen"), l.lines())
        assertEquals(listOf("i2", "i3", "i4", "i7", "i6"), l.shown.map { it.key })
        assertEquals(3, l.items.first { it.key == "i3" }.sources.size)
        assertTrue(l.items.last { it.sources.isEmpty() }.own)
        assertTrue(l.has("plan:m1"))
        // Une fois relue, elle s'enregistre et se relit telle quelle.
        assertEquals(l, ShoppingListCodec.decode(ShoppingListCodec.encode(l)))
        assertEquals(10, l.addOwn("Pain").next)
    }

    @Test fun savedAndReadBack() {
        var l = ShoppingList().add(soup, "plan:m1").add(chili, "b").addOwn("Essuie-tout")
        l = l.toggle(l.items[1].key)
        val back = ShoppingListCodec.decode(ShoppingListCodec.encode(l))
        assertEquals(l, back)
        assertEquals(l.lines(), back.lines())
        assertEquals(ShoppingList(), ShoppingListCodec.decode(""))
        assertEquals(ShoppingList(), ShoppingListCodec.decode("{ pas du json"))
        // Les clés ne se répètent pas après une lecture.
        assertEquals(l.items.size + 1, back.addOwn("Pain").items.map { it.key }.toSet().size)
    }
}
