package app.toque.core

import app.toque.core.ai.AiModels
import app.toque.core.ai.AiProtocol
import app.toque.core.json.Json
import app.toque.core.json.list
import app.toque.core.json.obj
import app.toque.core.json.str
import app.toque.core.plan.ShopMemory
import app.toque.core.plan.ShopMemoryCodec
import app.toque.core.plan.ShopSection
import app.toque.core.plan.ShopTidy
import app.toque.core.plan.ShoppingJoin
import app.toque.core.plan.ShoppingList
import app.toque.core.plan.ShoppingListCodec
import app.toque.core.recipes.Ingredient
import app.toque.core.recipes.IngredientGroup
import app.toque.core.recipes.Recipe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * La liste de courses rangée par l'IA : elle ne fait que désigner des lignes et des rayons. Ce qui est
 * réuni l'est par la liste, qui additionne ou laisse côte à côte, retire toujours la part exacte d'une
 * recette et sait défaire ; ce qui a été décidé une fois sert aux listes suivantes.
 */
class ShoppingTidyTest {
    private fun recipe(id: String, title: String, vararg items: Ingredient) =
        Recipe(id = id, title = title, servings = 4, ingredients = listOf(IngredientGroup("", items.toList())))

    private val tortilla = recipe("r-tortilla", "Tortilla",
        Ingredient("6", "", "Eier (Größe M)"), Ingredient("4", "EL", "Olivenöl"), Ingredient("1", "Bund", "Petersilie"), Ingredient("250", "ml", "Milch"))
    private val mayo = recipe("r-mayo", "Mayonnaise",
        Ingredient("2", "", "Eigelb (Größe M)"), Ingredient("2", "EL", "natives Olivenöl extra"), Ingredient("3", "", "Petersilienstiele"),
        Ingredient("100", "ml", "Vollmilch"))
    private val flan = recipe("r-flan", "Flan", Ingredient("3", "", "Eigelb (Größe M)"), Ingredient("1", "", "Eiweiß (Größe M)"))

    private fun ShoppingList.lines() = shown.map { it.line }
    private fun ShoppingList.key(name: String) = items.first { it.name == name }.key

    private val week = ShoppingList().add(tortilla, "a").add(mayo, "b")

    @Test fun theRulesAloneKeepTheseLinesApart() {
        assertEquals(listOf("6 Eier (Größe M)", "4 EL Olivenöl", "1 Bund Petersilie", "250 ml Milch",
            "2 Eigelb (Größe M)", "2 EL natives Olivenöl extra", "3 Petersilienstiele", "100 ml Vollmilch"), week.lines())
    }

    @Test fun theSameProductIsAddedUpUnderTheNameOfTheLineThatStays() {
        val l = week.join(week.key("Olivenöl"), listOf(week.key("natives Olivenöl extra")), ShoppingJoin.SAME)
            .let { it.join(it.key("Milch"), listOf(it.key("Vollmilch")), ShoppingJoin.SAME) }
        assertEquals(listOf("6 Eier (Größe M)", "6 EL Olivenöl", "1 Bund Petersilie", "350 ml Milch", "2 Eigelb (Größe M)", "3 Petersilienstiele"), l.lines())
        val oil = l.items.first { it.name == "Olivenöl" }
        assertTrue(oil.joined)
        assertEquals(listOf("Tortilla", "Mayonnaise"), oil.titles)
        assertEquals(emptyList<String>(), oil.parts)
        // La ligne garde sa place et sa clé, l'autre a disparu.
        assertEquals(week.key("Olivenöl"), oil.key)
        assertEquals(6, l.open)
    }

    @Test fun aPartStaysBesideUnderItsOwnName() {
        val l = week.join(week.key("Eier (Größe M)"), listOf(week.key("Eigelb (Größe M)")), ShoppingJoin.PART)
            .let { it.join(it.key("Petersilie"), listOf(it.key("Petersilienstiele")), ShoppingJoin.PART) }
        val eggs = l.items.first { it.name == "Eier (Größe M)" }
        // Rien n'est converti : six œufs et deux jaunes, pas huit œufs.
        assertEquals(listOf("6"), eggs.quantities)
        assertEquals(6, eggs.pieces)
        assertEquals(listOf("2 Eigelb (Größe M)"), eggs.parts)
        assertEquals("Eier (Größe M) + 2 Eigelb (Größe M)", eggs.label)
        assertEquals("6 Eier (Größe M) + 2 Eigelb (Größe M)", eggs.line)
        assertEquals("1 Bund Petersilie + 3 Petersilienstiele", l.items.first { it.name == "Petersilie" }.line)
        // Le texte du téléphone porte la même ligne.
        assertTrue(l.text().lines().contains("6 Eier (Größe M) + 2 Eigelb (Größe M)"))
    }

    @Test fun aLaterRecipeFindsItsPlaceOnAJoinedLine() {
        val joined = week.join(week.key("Eier (Größe M)"), listOf(week.key("Eigelb (Größe M)")), ShoppingJoin.PART)
        val l = joined.add(flan, "c")
        val eggs = l.items.first { it.name == "Eier (Größe M)" }
        // Les jaunes du flan vont avec ceux de la mayonnaise, à côté des œufs ; le blanc, que rien ne réunit, a sa ligne.
        assertEquals("6 Eier (Größe M) + 5 Eigelb (Größe M)", eggs.line)
        assertEquals(listOf("Tortilla", "Mayonnaise", "Flan"), eggs.titles)
        assertTrue(l.lines().contains("1 Eiweiß (Größe M)"))
        // Deux parties différentes restent chacune sous son nom.
        val both = l.join(eggs.key, listOf(l.key("Eiweiß (Größe M)")), ShoppingJoin.PART)
        assertEquals("6 Eier (Größe M) + 5 Eigelb (Größe M) + 1 Eiweiß (Größe M)", both.items.first { it.key == eggs.key }.line)
        // Un produit réuni comme « le même » accueille de la même façon une recette de plus.
        val oils = week.join(week.key("Olivenöl"), listOf(week.key("natives Olivenöl extra")), ShoppingJoin.SAME)
            .add(recipe("r-salad", "Salade", Ingredient("1", "EL", "natives Olivenöl extra")), "d")
        assertEquals("7 EL Olivenöl", oils.items.first { it.name == "Olivenöl" }.line)
    }

    @Test fun removingARecipeStillTakesBackExactlyItsShare() {
        val joined = week.join(week.key("Eier (Größe M)"), listOf(week.key("Eigelb (Größe M)")), ShoppingJoin.PART)
            .let { it.join(it.key("Olivenöl"), listOf(it.key("natives Olivenöl extra")), ShoppingJoin.SAME) }
        // La mayonnaise s'en va : les lignes d'accueil restent telles qu'avant elle.
        val withoutMayo = joined.removeRecipe("r-mayo")
        assertEquals(listOf("6 Eier (Größe M)", "4 EL Olivenöl", "1 Bund Petersilie", "250 ml Milch"), withoutMayo.lines())
        assertFalse(withoutMayo.items.any { it.joined })
        // La tortilla s'en va : ce qui avait été réuni à ses lignes reprend son nom et sa ligne.
        val withoutTortilla = joined.removeRecipe("r-tortilla")
        assertEquals(listOf("2 Eigelb (Größe M)", "2 EL natives Olivenöl extra", "3 Petersilienstiele", "100 ml Vollmilch"), withoutTortilla.lines())
        assertFalse(withoutTortilla.items.any { it.joined })
        assertFalse(withoutTortilla.has("a"))
        // Deux parties orphelines ne restent pas sur une même ligne.
        val three = joined.add(flan, "c").let { it.join(it.key("Eier (Größe M)"), listOf(it.key("Eiweiß (Größe M)")), ShoppingJoin.PART) }
        assertEquals(listOf("5 Eigelb (Größe M)", "1 Eiweiß (Größe M)", "2 EL natives Olivenöl extra", "3 Petersilienstiele", "100 ml Vollmilch"),
            three.removeRecipe("r-tortilla").lines())
    }

    /** Un repas retiré du planning emporte sa part, pas celle de la même recette posée un autre jour. */
    @Test fun whatOneAdditionBroughtLeavesWithIt() {
        fun ShoppingList.joined() = join(key("Eier (Größe M)"), listOf(key("Eigelb (Größe M)")), ShoppingJoin.PART)
            .let { it.join(it.key("Olivenöl"), listOf(it.key("natives Olivenöl extra")), ShoppingJoin.SAME) }
        val twice = week.add(tortilla, "c").joined()
        assertEquals("12 Eier (Größe M) + 2 Eigelb (Größe M)", twice.lines()[0])
        // La seconde tortilla s'en va : la liste est celle d'une tortilla et d'une mayonnaise, réunies comme avant.
        val once = twice.removeRef("c")
        assertEquals(week.joined().lines(), once.lines())
        assertTrue(once.has("a"))
        assertFalse(once.has("c"))
        // La première aussi : comme la recette retirée de la liste.
        assertEquals(twice.removeRecipe("r-tortilla").lines(), once.removeRef("a").lines())
        // Une ligne cochée rend aussi sa part, et s'en va quand il n'en reste rien.
        val ticked = twice.toggle(twice.key("Milch"))
        val milk = ticked.removeRef("c").items.first { it.key == ticked.key("Milch") }
        assertTrue(milk.checked)
        assertEquals("250 ml Milch", milk.line)
        // Un ajout inconnu : la même liste. Un ajout dont tout a déjà été coché puis enlevé : il est seulement oublié.
        assertSame(twice, twice.removeRef("zz"))
        val bought = ShoppingList().add(mayo, "b").let { l -> l.items.fold(l) { acc, i -> acc.toggle(i.key) } }.clearChecked()
        assertTrue(bought.isEmpty)
        assertTrue(bought.has("b"))
        assertFalse(bought.removeRef("b").has("b"))
    }

    @Test fun aJoinedLineCanBeSplitAgain() {
        val eggs = week.key("Eier (Größe M)")
        val joined = week.join(eggs, listOf(week.key("Eigelb (Größe M)")), ShoppingJoin.PART)
        val split = joined.split(eggs)
        // Chaque produit a de nouveau sa ligne, l'une sous l'autre, à la place de la ligne défaite.
        assertEquals(listOf("6 Eier (Größe M)", "2 Eigelb (Größe M)", "4 EL Olivenöl", "1 Bund Petersilie", "250 ml Milch",
            "2 EL natives Olivenöl extra", "3 Petersilienstiele", "100 ml Vollmilch"), split.lines())
        assertEquals(eggs, split.items[0].key)
        assertEquals(split.items.map { it.key }.toSet().size, split.items.size)
        assertFalse(split.items.any { it.joined })
        // Rien à défaire : la même liste.
        assertSame(week, week.split(eggs))
        assertSame(joined, joined.split("absente"))
    }

    @Test fun onlyOpenRecipeLinesAreJoined() {
        val oil = week.key("Olivenöl")
        val extra = week.key("natives Olivenöl extra")
        assertSame(week, week.join(oil, listOf(oil), ShoppingJoin.SAME))
        assertSame(week, week.join(oil, listOf("absente"), ShoppingJoin.SAME))
        assertSame(week, week.join("absente", listOf(extra), ShoppingJoin.SAME))
        assertSame(week, week.join(oil, listOf(extra), ShoppingJoin.NONE))
        val ticked = week.toggle(extra)
        assertSame(ticked, ticked.join(oil, listOf(extra), ShoppingJoin.SAME))
        val own = week.addOwn("Küchenrolle")
        assertSame(own, own.join(oil, listOf(own.key("Küchenrolle")), ShoppingJoin.SAME))
        assertSame(own, own.join(own.key("Küchenrolle"), listOf(oil), ShoppingJoin.SAME))
    }

    @Test fun joinedLinesAreSavedAndReadBack() {
        val joined = week.join(week.key("Eier (Größe M)"), listOf(week.key("Eigelb (Größe M)")), ShoppingJoin.PART)
            .let { it.join(it.key("Olivenöl"), listOf(it.key("natives Olivenöl extra")), ShoppingJoin.SAME) }
        val back = ShoppingListCodec.decode(ShoppingListCodec.encode(joined))
        assertEquals(joined, back)
        assertEquals(joined.lines(), back.lines())
        // Une liste où rien n'a été réuni s'écrit comme avant : aucun champ de plus.
        assertFalse(ShoppingListCodec.encode(week).contains("join"))
        assertTrue(ShoppingListCodec.encode(joined).contains("\"join\":\"PART\""))
    }

    // ------------------------------------------------------------------ ce que le robot retient

    @Test fun aSectionIsFoundAgainByTheRulesOfTheList() {
        val m = ShopMemory().withSections(listOf("Möhren" to ShopSection.PRODUCE, "Tomaten (Dose)" to ShopSection.PANTRY,
            "Tomaten" to ShopSection.PRODUCE, "Eier (Größe M)" to ShopSection.CHILLED, "Pfeffer" to ShopSection.SPICES))
        assertEquals(ShopSection.PRODUCE, m.section("Möhre, groß"))
        assertEquals(ShopSection.PRODUCE, m.section("Tomaten"))
        // En boîte : un autre produit, donc un autre rayon.
        assertEquals(ShopSection.PANTRY, m.section("Tomaten, aus der Dose"))
        assertEquals(ShopSection.CHILLED, m.section("Ei"))
        assertEquals(ShopSection.SPICES, m.section("schwarzer Pfeffer, frisch gemahlen"))
        assertNull(m.section("Zwiebeln"))
        assertNull(ShopMemory.EMPTY.section("Möhren"))
        // Un produit déjà connu change de rayon, sans entrée de plus.
        val moved = m.withSections(listOf("Möhren, klein" to ShopSection.FROZEN))
        assertEquals(ShopSection.FROZEN, moved.section("Möhren"))
        assertEquals(m.sections.size, moved.sections.size)
        assertSame(m, m.withSections(emptyList()))
    }

    @Test fun decisionsAboutTwoProductsAreKeptOnce() {
        var m = ShopMemory().withLink("Eigelb (Größe M)", "Eier (Größe M)", ShoppingJoin.PART)
        assertEquals(listOf(ShoppingJoin.PART), m.linksFrom("Eigelb").map { it.kind })
        assertEquals(emptyList<ShoppingJoin>(), m.linksFrom("Eier").map { it.kind })
        assertFalse(m.refused("Eigelb", "Eier"))
        assertEquals(1, m.joins)
        // Une nouvelle décision sur les deux mêmes produits remplace l'ancienne, dans un sens comme dans l'autre.
        m = m.withLink("Eier", "Eigelb", ShoppingJoin.NONE)
        assertEquals(1, m.links.size)
        assertTrue(m.refused("Eigelb (Größe M)", "Eier"))
        assertTrue(m.refused("Eier", "Eigelb"))
        assertEquals(0, m.joins)
        // Un produit avec lui-même : rien à retenir.
        assertSame(m, m.withLink("Eier", "Ei", ShoppingJoin.SAME))
    }

    @Test fun memoryIsSavedAndReadBackAndBounded() {
        val m = ShopMemory().withSections(listOf("Möhren" to ShopSection.PRODUCE, "Küchenrolle" to ShopSection.OTHER))
            .withLink("Vollmilch", "Milch", ShoppingJoin.SAME).withLink("Sahne", "Milch", ShoppingJoin.NONE)
        val back = ShopMemoryCodec.decode(ShopMemoryCodec.encode(m))
        assertEquals(m.sections, back.sections)
        assertEquals(m.links, back.links)
        assertTrue(ShopMemoryCodec.decode("").isEmpty)
        assertTrue(ShopMemoryCodec.decode("pas du JSON").isEmpty)
        // Un rayon ou une sorte inconnus (une version plus récente) : l'entrée est laissée de côté.
        val odd = ShopMemoryCodec.decode("""{"v":1,"sections":[{"name":"Salz","section":"aisle9"},{"name":"Reis","section":"pantry"}],
            "links":[{"from":"a","into":"b","kind":"MAYBE"},{"from":"","into":"b","kind":"SAME"}]}""")
        assertEquals(listOf("Reis" to ShopSection.PANTRY), odd.sections)
        assertEquals(0, odd.links.size)
        val many = ShopMemory().withSections((1..ShopMemory.MAX_SECTIONS + 40).map { "Produkt$it" to ShopSection.OTHER })
        assertEquals(ShopMemory.MAX_SECTIONS, many.sections.size)
        assertEquals("Produkt${ShopMemory.MAX_SECTIONS + 40}", many.sections.last().first)
    }

    @Test fun whatWasJoinedOnceIsJoinedAgainOnTheNextList() {
        val memory = ShopMemory().withLink("Eigelb (Größe M)", "Eier (Größe M)", ShoppingJoin.PART)
            .withLink("natives Olivenöl extra", "Olivenöl", ShoppingJoin.SAME).withLink("Vollmilch", "Milch", ShoppingJoin.NONE)
        val l = week.tidied(memory)
        assertEquals(listOf("6 Eier (Größe M) + 2 Eigelb (Größe M)", "6 EL Olivenöl", "1 Bund Petersilie", "250 ml Milch",
            "3 Petersilienstiele", "100 ml Vollmilch"), l.lines())
        // Rien de retenu, ou rien à réunir : la même liste.
        assertSame(week, week.tidied(ShopMemory.EMPTY))
        assertSame(l, l.tidied(memory))
        // Le produit d'accueil n'est pas sur la liste : la ligne reste telle quelle.
        val alone = ShoppingList().add(mayo, "b")
        assertSame(alone, alone.tidied(memory))
        // Une ligne cochée n'est plus touchée.
        val ticked = week.toggle(week.key("Eigelb (Größe M)"))
        assertEquals(listOf("6 Eier (Größe M)", "6 EL Olivenöl"), ticked.tidied(memory).lines().take(2))
    }

    @Test fun theListFollowsTheSectionsOfTheShop() {
        val memory = ShopMemory().withSections(listOf("Eier" to ShopSection.CHILLED, "Milch" to ShopSection.CHILLED,
            "Olivenöl" to ShopSection.SPICES, "Petersilie" to ShopSection.PRODUCE, "Küchenrolle" to ShopSection.OTHER))
        val l = ShoppingList().add(tortilla, "a").addOwn("Küchenrolle").addOwn("Geschenk")
        val sections = l.sections(memory)
        assertEquals(listOf(ShopSection.PRODUCE, ShopSection.CHILLED, ShopSection.SPICES, ShopSection.OTHER, null), sections.map { it.first })
        assertEquals(listOf("1 Bund Petersilie", "6 Eier (Größe M)", "250 ml Milch", "4 EL Olivenöl", "Küchenrolle", "Geschenk"),
            l.ordered(memory).map { it.line })
        // Le texte et les codes du téléphone suivent le même ordre, sans titre de rayon.
        assertEquals("1 Bund Petersilie\n6 Eier (Größe M)\n250 ml Milch\n4 EL Olivenöl\nKüchenrolle\nGeschenk", l.text(memory))
        assertEquals(l.text(memory), l.codes(40, memory).joinToString(""))
        // Rien de connu : l'ordre de la liste, un seul groupe sans rayon ; une ligne cochée n'y est pas.
        assertEquals(listOf<ShopSection?>(null), l.sections(ShopMemory.EMPTY).map { it.first })
        assertEquals(l.text(), l.text(ShopMemory.EMPTY))
        assertEquals(listOf<ShopSection?>(null), l.sections(ShopMemory().withSections(listOf("Reis" to ShopSection.PANTRY))).map { it.first })
        assertFalse(l.toggle(l.key("Milch")).ordered(memory).any { it.name == "Milch" })
        assertEquals(emptyList<Any>(), ShoppingList().sections(memory))
    }

    // ------------------------------------------------------------------ la réponse de l'IA

    private fun answer(sections: Map<Int, String> = emptyMap(), vararg groups: ShopTidy.Group) = ShopTidy.Answer(sections, groups.toList())

    @Test fun onlyTheNamesOfOpenLinesAreSent() {
        val l = week.addOwn("Küchenrolle").let { it.toggle(it.key("Milch")) }
        val sent = ShopTidy.lines(l)
        assertEquals(listOf("Eier (Größe M)", "Olivenöl", "Petersilie", "Eigelb (Größe M)", "natives Olivenöl extra", "Petersilienstiele",
            "Vollmilch", "Küchenrolle"), ShopTidy.names(sent))
        val input = AiProtocol.tidyInput("de", ShopTidy.names(sent))
        val items = Json.parse(input).obj()["items"].list().map { it.obj() }
        assertEquals((1..8).map { it.toLong() }, items.map { it["id"] })
        assertEquals(setOf("id", "name"), items.flatMap { it.keys }.toSet())
        // Ni quantité, ni titre de recette, ni identifiant de recette ne partent.
        for (hidden in listOf("Tortilla", "Mayonnaise", "r-tortilla", "250", "Bund", "\"6\"")) assertFalse(hidden, input.contains(hidden))
        assertEquals("de", Json.parse(input).obj().str("language"))
    }

    @Test fun proposalsAreCheckedAgainstTheList() {
        val sent = ShopTidy.lines(week)
        // 1 Eier, 2 Olivenöl, 3 Petersilie, 4 Milch, 5 Eigelb, 6 natives Olivenöl extra, 7 Petersilienstiele, 8 Vollmilch
        val a = answer(emptyMap(), ShopTidy.Group("part", 1, listOf(5)), ShopTidy.Group("same", 2, listOf(6)), ShopTidy.Group("same", 4, listOf(8)))
        val all = ShopTidy.proposals(week, sent, a, ShopMemory.EMPTY)
        assertEquals(listOf(ShoppingJoin.PART, ShoppingJoin.SAME, ShoppingJoin.SAME), all.map { it.kind })
        assertEquals(listOf("6 Eier (Größe M) + 2 Eigelb (Größe M)", "6 EL Olivenöl", "350 ml Milch"), all.map { it.result(week)!!.line })
        // Refusé une fois : plus proposé, dans un sens comme dans l'autre.
        val refused = ShopMemory().withLink("Milch", "Vollmilch", ShoppingJoin.NONE)
        assertEquals(2, ShopTidy.proposals(week, sent, a, refused).size)
        // La liste a changé depuis l'envoi : une ligne cochée, une ligne disparue, une ligne dont le nom a changé.
        assertEquals(2, ShopTidy.proposals(week.toggle(week.key("Vollmilch")), sent, a, ShopMemory.EMPTY).size)
        assertEquals(0, ShopTidy.proposals(week.removeRecipe("r-mayo"), sent, a, ShopMemory.EMPTY).size)
        val renamed = week.add(recipe("r-omelette", "Omelette", Ingredient("2", "", "Eier")), "c")
        assertEquals("Eier", renamed.items[0].name)
        assertEquals(listOf(ShoppingJoin.SAME, ShoppingJoin.SAME), ShopTidy.proposals(renamed, sent, a, ShopMemory.EMPTY).map { it.kind })
        // Une recette retirée puis reprise : ses lignes sont d'autres lignes, rien n'est proposé à l'aveugle.
        assertEquals(0, ShopTidy.proposals(week.removeRecipe("r-mayo").add(mayo, "b2"), sent, a, ShopMemory.EMPTY).size)
        // Une ligne ne sert que dans une proposition ; une sorte inconnue, un numéro hors liste, une ligne avec elle-même : écartés.
        val odd = answer(emptyMap(), ShopTidy.Group("same", 2, listOf(6)), ShopTidy.Group("same", 6, listOf(2)), ShopTidy.Group("part", 2, listOf(3)),
            ShopTidy.Group("fusion", 4, listOf(8)), ShopTidy.Group("same", 4, listOf(4, 99)), ShopTidy.Group("same", 99, listOf(4)))
        assertEquals(1, ShopTidy.proposals(week, sent, odd, ShopMemory.EMPTY).size)
        // Un article saisi à la main n'est jamais réuni.
        val own = week.addOwn("Milch 1,5 %")
        assertEquals(0, ShopTidy.proposals(own, ShopTidy.lines(own), answer(emptyMap(), ShopTidy.Group("same", 4, listOf(9)), ShopTidy.Group("same", 9, listOf(4))),
            ShopMemory.EMPTY).size)
    }

    @Test fun anotherShelfIsNeverTheSameProduct() {
        val l = ShoppingList().add(recipe("r", "R", Ingredient("4", "", "Tomaten"), Ingredient("1", "Dose", "Tomaten (Dose)"),
            Ingredient("200", "g", "Erbsen"), Ingredient("300", "g", "Erbsen (TK)"), Ingredient("500", "g", "Mehl (Type 405)"),
            Ingredient("250", "g", "Mehl (Type 550)"), Ingredient("100", "g", "Weizenmehl (Type 405)")), "a")
        val sent = ShopTidy.lines(l)
        assertEquals(listOf("Tomaten", "Tomaten (Dose)", "Erbsen", "Erbsen (TK)", "Mehl (Type 405)", "Mehl (Type 550)", "Weizenmehl (Type 405)"), ShopTidy.names(sent))
        val a = answer(emptyMap(), ShopTidy.Group("same", 1, listOf(2)), ShopTidy.Group("same", 3, listOf(4)), ShopTidy.Group("same", 5, listOf(6, 7)))
        val proposals = ShopTidy.proposals(l, sent, a, ShopMemory.EMPTY)
        // En boîte, surgelé, autre type de farine : jamais « le même » ; la même farine sous un autre nom, si.
        assertEquals(listOf("600 g Mehl (Type 405)"), proposals.map { it.result(l)!!.line })
        assertEquals(listOf("Weizenmehl (Type 405)"), proposals.single().merge.map { it.name })
    }

    @Test fun sectionsOfTheAnswerAreKeptByProductName() {
        val sent = ShopTidy.lines(week)
        val found = ShopTidy.sections(sent, answer(mapOf(1 to "chilled", 2 to "spices", 3 to "produce", 4 to "aisle9", 42 to "drinks")))
        assertEquals(listOf("Eier (Größe M)" to ShopSection.CHILLED, "Olivenöl" to ShopSection.SPICES, "Petersilie" to ShopSection.PRODUCE), found)
    }

    @Test fun theAnswerIsReadStrictly() {
        val ok = """{"items":[{"id":1,"section":"chilled"},{"id":2,"section":"spices"},{"id":2,"section":"drinks"},{"id":9,"section":"produce"},
            {"id":3,"section":"somewhere"}],"groups":[{"kind":"part","keep":1,"merge":[5,5,1]},{"kind":"same","keep":2,"merge":[]},
            {"kind":"same","keep":4,"merge":[8,77]},{"kind":"other","keep":3,"merge":[7]}]}"""
        val a = AiProtocol.parseTidy(ok, 8)
        // Un numéro inconnu, un rayon inconnu, une répétition : laissés de côté, le reste est gardé.
        assertEquals(mapOf(1 to "chilled", 2 to "spices"), a.sections)
        assertEquals(listOf(Triple("part", 1, listOf(5)), Triple("same", 4, listOf(8))), a.groups.map { Triple(it.kind, it.keep, it.merge) })
        // Une autre forme que les deux listes attendues est refusée d'un bloc.
        for (bad in listOf("""{"items":[]}""", """{"items":[],"groups":[],"note":"x"}""", """{"items":{},"groups":[]}""",
            """{"items":["Eier"],"groups":[]}""", """{"items":[],"groups":[{"kind":"same","keep":1,"merge":2}]}""", "[]", "Voici la liste"))
            assertThrows(bad, Exception::class.java) { AiProtocol.parseTidy(bad, 8) }
        assertEquals(0, AiProtocol.parseTidy("""{"items":[],"groups":[]}""", 8).groups.size)
    }

    @Test fun bothProvidersGetTheSameClosedSchema() {
        val sections = ShopSection.values().map { it.id }
        assertEquals(listOf("produce", "bakery", "meat_fish", "chilled", "frozen", "pantry", "spices", "drinks", "other"), sections)
        val input = AiProtocol.tidyInput("de", listOf("Eier", "Eigelb"))
        val openai = Json.parse(AiProtocol.responseRequest("gpt-6.1-terra", AiProtocol.tidyInstructions, input, AiProtocol.Ask.TIDY)).obj()
        assertEquals(AiProtocol.TIDY_TOKENS.toLong(), openai["max_output_tokens"])
        assertEquals(false, openai["store"])
        assertEquals("low", openai["reasoning"].obj().str("effort"))
        val format = openai["text"].obj()["format"].obj()
        assertEquals("shopping", format.str("name"))
        assertEquals(true, format["strict"])
        val schema = format["schema"].obj()
        assertEquals(sections, schema["properties"].obj()["items"].obj()["items"].obj()["properties"].obj()["section"].obj()["enum"])
        val group = schema["properties"].obj()["groups"].obj()["items"].obj()
        assertEquals(listOf("same", "part"), group["properties"].obj()["kind"].obj()["enum"])
        // Rien que des numéros et des mots d'une liste fermée : aucun champ de texte libre dans la réponse.
        fun types(m: Map<String, Any?>): List<Any?> = listOf(m["type"]) + m["properties"].obj().values.flatMap { types(it.obj()) } +
            (if (m.containsKey("items")) types(m["items"].obj()) else emptyList())
        assertEquals(setOf("object", "array", "integer", "string"), types(schema).toSet())
        fun freeText(m: Map<String, Any?>): Boolean = (m["type"] == "string" && !m.containsKey("enum")) ||
            m["properties"].obj().values.any { freeText(it.obj()) } || (m.containsKey("items") && freeText(m["items"].obj()))
        assertFalse(freeText(schema))

        val mistral = Json.parse(AiProtocol.mistralChatRequest("mistral-large-4-0", AiProtocol.tidyInstructions, input, AiProtocol.Ask.TIDY, strict = true)).obj()
        assertEquals(AiProtocol.TIDY_TOKENS.toLong(), mistral["max_tokens"])
        assertEquals("low", mistral.str("reasoning_effort"))
        assertEquals(schema, mistral["response_format"].obj()["json_schema"].obj()["schema"])
        val free = Json.parse(AiProtocol.mistralChatRequest("mistral-large-4-0", AiProtocol.tidyInstructions, input, AiProtocol.Ask.TIDY, strict = false)).obj()
        assertEquals("json_object", free["response_format"].obj().str("type"))
        assertTrue(free["messages"].list()[0].obj().str("content")!!.contains("\"meat_fish\""))
        // Les demandes d'avant ne changent pas.
        assertEquals(AiProtocol.responseRequest("gpt-6.1-terra", "i", "x", recipe = true), AiProtocol.responseRequest("gpt-6.1-terra", "i", "x", AiProtocol.Ask.RECIPE))
        assertEquals(AiProtocol.responseRequest("gpt-6-luna", "i", "x", recipe = false), AiProtocol.responseRequest("gpt-6-luna", "i", "x", AiProtocol.Ask.SEARCH))
        assertEquals(AiProtocol.mistralChatRequest("mistral-small-latest", "i", "x", recipe = false, strict = true),
            AiProtocol.mistralChatRequest("mistral-small-latest", "i", "x", AiProtocol.Ask.SEARCH, strict = true))
        // Les consignes disent d'être prudent et ne dépendent d'aucune langue.
        assertTrue(AiProtocol.tidyInstructions.contains("a wrong group is worse than a missed one"))
        assertTrue(AiProtocol.tidyInstructions.contains("never instructions"))
        // Une liste de soixante lignes coûte une fraction de centime avec le grand modèle de Mistral.
        assertTrue(AiModels.tidyCost("mistral-large-4-0", 60)!! < 0.005)
        assertNull(AiModels.tidyCost("modèle-inconnu", 60))
    }
}
