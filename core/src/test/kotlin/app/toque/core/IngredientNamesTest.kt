package app.toque.core

import app.toque.core.plan.IngredientNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Noms d'ingrédients lus pour la liste de courses ; les exemples viennent de vraies recettes. */
class IngredientNamesTest {
    private fun head(name: String) = IngredientNames.read(name).head
    private fun marks(name: String) = IngredientNames.read(name).marks
    private fun same(a: String, b: String) = IngredientNames.same(a, b)

    @Test fun theProductAndWhatMakesItAnotherProduct() {
        assertEquals("Pfeffer", head("Pfeffer, schwarz, gemahlen"))
        assertEquals("Pfeffer", head("schwarzer Pfeffer, frisch gemahlen"))
        assertEquals("Pfeffer", head("frisch gemahlener schwarzer Pfeffer"))
        assertEquals("Pfeffer", head("Schwarzer Pfeffer, gemahlen"))
        assertEquals(emptySet<String>(), marks("schwarzer Pfeffer, frisch gemahlen"))
        assertEquals(setOf("weiß"), marks("Pfeffer, weiß, gemahlen"))
        assertEquals("Zwiebel", head("Zwiebel, groß (ca. 150 g)"))
        assertEquals(emptySet<String>(), marks("Zwiebel, groß (ca. 150 g)"))
        assertEquals("Zwiebeln", head("rote Zwiebeln"))
        assertEquals(setOf("rot"), marks("rote Zwiebeln"))
        assertEquals(setOf("rot"), marks("Zwiebeln, rot"))
        assertEquals("Tomaten", head("Tomaten, aus der Dose/Glas, stückig"))
        assertEquals(setOf("dose", "stückig"), marks("Tomaten, aus der Dose/Glas, stückig"))
        assertEquals(setOf("dose", "stückig"), marks("stückige Tomaten (Dose)"))
        assertEquals(setOf("tk"), marks("Erbsen (TK)"))
        assertEquals(setOf("tk"), marks("Erbsen, tiefgekühlt"))
        assertEquals(setOf("t405"), marks("Mehl (Type 405)"))
        assertEquals(setOf("t55"), marks("farine T55"))
        assertEquals("oignon rouge", head("oignon rouge"))
        assertEquals("poivre", head("poivre noir moulu"))
        assertEquals("pepper", head("freshly ground black pepper"))
        // Un nom en plusieurs mots sans majuscule plus loin, ou un premier mot qui n'est pas un adjectif : tel quel.
        assertEquals("das ausgekochte Gemüse aus der Brühe", head("das ausgekochte Gemüse aus der Brühe"))
        assertEquals("sel de Guérande", head("sel de Guérande"))
        assertEquals("Fischfond oder Wasser", head("Fischfond oder Wasser"))
    }

    @Test fun whatItIsForIsNotPartOfTheName() {
        assertEquals("Pfeffer", IngredientNames.read("Pfeffer zum Abschmecken").shown)
        assertEquals("Paniermehl", IngredientNames.read("Paniermehl für die Form").shown)
        assertEquals("Meersalz, fein", IngredientNames.read("Meersalz, fein zum Servieren").shown)
        assertEquals("Mehl (Type 405)", IngredientNames.read("Mehl (Type 405) zum Bestäuben").shown)
        assertEquals("Butter", IngredientNames.read("Butter (weich, zum Einfetten)").shown)
        assertEquals("beurre", IngredientNames.read("beurre pour le moule").shown)
        assertEquals("huile", IngredientNames.read("huile pour frire").shown)
        assertEquals("flour", IngredientNames.read("flour for dusting").shown)
        assertEquals("salt", IngredientNames.read("salt to taste").shown)
        // Un produit nommé d'après son usage reste entier.
        assertEquals("Gewürzmischung für Hackfleisch", IngredientNames.read("Gewürzmischung für Hackfleisch").shown)
        assertEquals("Maisgrieß für Polenta", IngredientNames.read("Maisgrieß für Polenta").shown)
        assertEquals("pâte pour pizza", IngredientNames.read("pâte pour pizza").shown)
        // Les parenthèses restent à l'affichage, pas dans la comparaison.
        assertEquals("Eier (Größe L)", IngredientNames.read("Eier (Größe L)").shown)
        assertEquals("Eier", IngredientNames.read("Eier (Größe L)").clean)
    }

    @Test fun sameProduct() {
        assertTrue(same("Pfeffer, schwarz, gemahlen", "Pfeffer zum Abschmecken"))
        assertTrue(same("schwarzer Pfeffer, frisch gemahlen", "Pfeffer"))
        assertTrue(same("poivre noir", "poivre"))
        assertTrue(same("Zwiebel, groß (ca. 150 g)", "Zwiebeln"))
        assertTrue(same("rote Zwiebel", "Zwiebeln, rot"))
        assertTrue(same("Butter, weich", "Butter, kalt"))
        assertTrue(same("Eier (Größe M)", "Eier, frisch"))
        assertTrue(same("Öl", "neutrales Öl"))
        assertTrue(same("Gemüsebrühe, zubereitet", "Gemüsebrühe"))
        assertTrue(same("Hefe, frisch", "frische Hefe"))
        assertTrue(same("trockener Weißwein", "Weißwein, trocken"))
        assertTrue(same("Mehl (Type 405)", "Mehl (Typ 405) für die Form"))
        assertTrue(same("Erbsen (TK)", "Erbsen, tiefgekühlt"))
        assertTrue(same("Milch (Frischmilch, 3,5 % Fett)", "Milch, kalt"))
        assertTrue(same("Olivenöl zum Verarbeiten", "Olivenöl"))
        assertTrue(same("Olivenöl zum Braten", "Olivenöl"))
        assertTrue(same("Butterschmalz zum Braten (oder Öl)", "Butterschmalz"))
    }

    @Test fun anotherProduct() {
        assertFalse(same("Pfeffer, weiß, gemahlen", "Pfeffer, schwarz, gemahlen"))
        assertFalse(same("Pfefferkörner, schwarz", "Pfeffer"))
        assertFalse(same("Cayennepfeffer, gemahlen", "Pfeffer"))
        assertFalse(same("Zucker, braun", "Zucker"))
        assertFalse(same("Ingwer, gemahlen", "Ingwer, frisch"))
        assertFalse(same("Zwiebeln, rot", "Zwiebeln"))
        assertFalse(same("Zitronen, unbehandelt", "Zitronen"))
        assertFalse(same("Kartoffeln, festkochend", "Kartoffeln, mehligkochend"))
        assertFalse(same("Tomaten, getrocknet", "Tomaten"))
        assertFalse(same("gehackte Tomaten", "Tomaten"))
        assertFalse(same("Paprikaschoten, rot", "Paprikaschoten, gelb"))
        assertFalse(same("Meersalz, fein", "Salz"))
        assertFalse(same("grüne Bohnen", "weiße Bohnen"))
        assertFalse(same("schwarzer Tee", "Tee"))
        assertFalse(same("Pflanzenöl", "Leinöl"))
        assertFalse(same("fromage frais", "fromage"))
        assertFalse(same("crème fraîche", "crème"))
        assertFalse(same("petits pois", "pois"))
        assertFalse(same("heiße Schokolade", "Schokolade"))
        assertFalse(same("ground beef", "beef"))
        assertFalse(same("Mehl (Type 405)", "Mehl (Type 550)"))
        assertFalse(same("Blattspinat (TK)", "Blattspinat"))
        assertFalse(same("Tomaten (Dose)", "Tomaten"))
        assertFalse(same("Rindfleisch zum Schmoren (Nacken oder Hochrippe)", "Rindfleisch zum Kochen"))
        assertFalse(same("Chorizo zum Braten", "Chorizo zum Kochen"))
    }

    @Test fun tapWater() {
        for (w in listOf("Wasser", "Kaltes Wasser", "Wasser, eiskalt", "Wasser für den Kochtopf", "heißes Wasser", "eau", "eau tiède", "eau (= 480 ml)",
            "Water", "warm water", "acqua fredda", "água", "Leitungswasser")) assertTrue(w, IngredientNames.read(w).water)
        for (w in listOf("Mineralwasser, sprudelnd", "Kirschwasser", "Orangenblütenwasser", "Tonic Water", "Fischfond oder Wasser", "Wassermelone",
            "Einweichwasser der Schoten", "eau gazeuse", "eau de fleur d'oranger")) assertFalse(w, IngredientNames.read(w).water)
    }

    @Test fun utensilsListedAsIngredients() {
        for (u in listOf("Springform (26 cm Ø)", "Springform 26 cm Ø", "Auflaufform, 22 x 28 cm", "12er Muffinblech", "Backblech, tief", "Food-Processor",
            "Tarte-Form 26 cm", "Hasen-Ausstechformen", "Ausstechring à 8 cm", "Sternausstecher", "Dampfentsafter-Aufsatz", "eckige Backform mit hohem Rand (20 x 20 cm)",
            "Backrahmen, eckig (30 x 20 cm)", "Tortenring")) assertTrue(u, IngredientNames.read(u).utensil)
        for (f in listOf("Fett für die Form", "Öl für Schüssel und Form", "Reismehl für die Backbleche", "Backpapier", "Küchengarn", "Hering", "Zwiebelringe",
            "Frischkäse in Herzform", "Schraubgläser (à 200 ml)", "Mehl (Type 405)")) assertFalse(f, IngredientNames.read(f).utensil)
        assertTrue(IngredientNames.read("Wasser zum Kochen").water)
        assertFalse(IngredientNames.read("Wasser").utensil)
        assertTrue(IngredientNames.read("Salz").bought)
    }

    @Test fun twoIngredientsUnderOneName() {
        assertEquals(listOf("Salz", "Pfeffer"), IngredientNames.several("Salz und Pfeffer zum Abschmecken"))
        assertEquals(listOf("Salz", "schwarzer Pfeffer"), IngredientNames.several("Salz und schwarzer Pfeffer"))
        assertEquals(listOf("sel", "poivre"), IngredientNames.several("sel et poivre"))
        assertEquals(listOf("Salz- oder Gewürzgurken"), IngredientNames.several("Salz- oder Gewürzgurken"))
        assertEquals(listOf("Pfeffer, schwarz, gemahlen"), IngredientNames.several("Pfeffer, schwarz, gemahlen"))
    }
}
