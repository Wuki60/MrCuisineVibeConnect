package app.toque

import app.toque.ui.IngredientIcon.Kind
import app.toque.ui.IngredientIcons
import org.junit.Assert.assertEquals
import org.junit.Test

/** The symbol an ingredient gets in the rail layout, found from the words of its name. */
class IngredientIconsTest {
    private fun check(expected: Kind, vararg names: String) {
        for (n in names) assertEquals(n, expected, IngredientIcons.kind(n))
    }

    @Test fun theThingItselfIsFoundInGerman() {
        check(Kind.ONION, "Zwiebel", "Zwiebeln", "Röstzwiebeln")
        check(Kind.RED_ONION, "Zwiebeln, rot", "rote Zwiebel")
        check(Kind.LEEK, "Frühlingszwiebeln", "Lauch")
        check(Kind.GARLIC, "Knoblauchzehe", "Knoblauchzehen")
        check(Kind.PUMPKIN, "Hokkaido-Kürbis", "Butternut")
        check(Kind.POTATO, "Kartoffeln", "Kartoffeln, festkochend", "Salzkartoffeln", "Erdäpfel")
        check(Kind.CARROT, "Möhren", "Karotten")
        check(Kind.TOMATO, "Tomaten", "Cocktailtomaten", "Fleischtomaten")
        check(Kind.PEPPER, "Paprikaschoten, rot", "Paprika")
        check(Kind.PEPPER_GREEN, "Paprikaschoten, grün")
        check(Kind.APPLE, "Apfel", "Äpfel")
        check(Kind.LEMON, "Zitrone", "Zitronensaft", "Zitronenabrieb, unbehandelt")
        check(Kind.STRAWBERRY, "Erdbeeren")
        check(Kind.BANANA, "Bananen")
        check(Kind.MEAT, "Rinderhack", "Hackfleisch", "Schweinefilet", "Schwein")
        check(Kind.POULTRY, "Hähnchenbrust", "Putenschnitzel")
        check(Kind.HAM, "Schinkenwürfel", "Kochschinken in Scheiben")
        check(Kind.BACON, "Speck", "Schinkenspeck, gewürfelt")
        check(Kind.SALMON, "Lachsfilet")
        check(Kind.FISH, "Thunfisch", "Seelachsfilet")
        check(Kind.SHRIMP, "Garnelen")
        check(Kind.CREAM, "Sahne", "Sahne (30 % Fett)", "Crème fraîche")
        check(Kind.BUTTER, "Butter", "Kräuterbutter", "Fett zum Verarbeiten")
        check(Kind.MILK, "Milch", "Buttermilch", "Milch (Frischmilch, 3,5 % Fett)")
        check(Kind.YOGURT, "Naturjoghurt", "Speisequark (Magerstufe)")
        check(Kind.CHEESE, "Parmesan", "Käse, gerieben")
        check(Kind.SOFT_CHEESE, "Frischkäse", "Mozzarella")
        check(Kind.EGG, "Ei", "Eier", "Eigelb", "Ei (Größe M)")
        check(Kind.FLOUR, "Mehl", "Mehl (Type 405)")
        check(Kind.RICE, "Reis", "Milchreis", "Risottoreis")
        check(Kind.PASTA, "Lasagneplatten", "Spaghetti")
        check(Kind.YEAST, "Hefe", "Trockenhefe")
        check(Kind.BREAD, "Semmelbrösel", "Toastbrot")
        check(Kind.STARCH, "Speisestärke")
        check(Kind.BAKING, "Backpulver", "Natron")
        check(Kind.OLIVE_OIL, "Olivenöl")
        check(Kind.OIL, "Öl", "Sonnenblumenöl", "Kürbiskernöl")
        check(Kind.VINEGAR, "Weißweinessig")
        check(Kind.MUSTARD, "Senf")
        check(Kind.SAUCE, "Sojasauce")
        check(Kind.WATER, "Wasser")
        check(Kind.BROTH, "Gemüsebrühe", "Rinderfond")
        check(Kind.WHITE_WINE, "Weißwein")
        check(Kind.SALT, "Salz", "Salz und Pfeffer", "Meersalz")
        check(Kind.PEPPERCORN, "Pfeffer", "Pfeffer, schwarz, gemahlen")
        check(Kind.CINNAMON, "Zimt")
        check(Kind.PAPRIKA, "Paprikapulver", "Paprikapulver, edelsüß")
        check(Kind.NUTMEG, "Muskatnuss", "Muskat, gemahlen")
        check(Kind.CURRY, "Currypulver")
        check(Kind.HERB, "Petersilie", "Basilikum", "Kräuter der Provence", "Pfefferminze")
        check(Kind.CHIVES, "Schnittlauch")
        check(Kind.SPRIG, "Thymian", "Dill")
        check(Kind.NUT, "Walnüsse")
        check(Kind.ALMOND, "Mandeln")
        check(Kind.SEEDS, "Kürbiskerne")
        check(Kind.PEANUT, "Erdnussbutter")
        check(Kind.SUGAR, "Zucker", "Vanillezucker", "Puderzucker")
        check(Kind.BROWN_SUGAR, "Zucker, braun")
        check(Kind.HONEY, "Honig")
        check(Kind.CHOCOLATE, "Zartbitterschokolade")
        check(Kind.TOMATO_PASTE, "Tomatenmark")
        check(Kind.CANNED_TOMATO, "passierte Tomaten", "Tomaten, stückig aus der Dose/Glas")
    }

    @Test fun onlyWhatTheNameSaysItIsCounts() {
        // What it lies in, comes from or is meant for is left out, and so is what stands in brackets.
        check(Kind.FISH, "Thunfisch in Öl", "Thunfisch im eigenen Saft aus der Dose/Glas", "thon à l'huile en boîte/bocal")
        check(Kind.BUTTER, "Butter für die Form", "beurre pour le moule", "mantequilla para el molde")
        check(Kind.SALT, "Salz zum Abschmecken", "Sal al gusto", "sel pour assaisonner")
        check(Kind.COCONUT, "lait de noix de coco, non sucré")
        check(Kind.CHOCOLATE, "Zartbitter-Schokolade (70 % Kakao)")
        // A spoon named after coffee or tea is a measure.
        check(Kind.OIL, "1 cuil. à soupe d'huile")
        check(Kind.SALT, "1 cuil. à café de sel", "1 c. de chá de sal")
        // "en poudre" says what a powder is made of.
        check(Kind.PAPRIKA, "paprika en poudre, doux")
        check(Kind.SUGAR, "azúcar en polvo", "cukier puder do posypania ciasta")
    }

    @Test fun aWordInsideAnotherDoesNotDecide() {
        // "ei" in Reis, "wein" in Schwein, "apfel" in Erdapfel, "öl" folded to the end of Alkohol,
        // "pignon" in champignon, "ananas" in bananas, "pera" in temperatura, "fleisch" in fleischig.
        check(Kind.RICE, "Reis")
        check(Kind.MEAT, "Schweinefilet")
        check(Kind.CUCUMBER, "Essiggurken")
        check(Kind.PEPPER, "bell pepper")
        check(Kind.LEEK, "poireaux")
        check(Kind.EGGPLANT, "eggplant")
        check(Kind.OTHER, "Alkohol", "temperatura ambiente")
        check(Kind.MELON, "Wassermelone", "Honigmelone")
        check(Kind.MUSHROOM, "champignons de Paris, blancs", "Champiñones laminados")
        check(Kind.BANANA, "bananas, ripe")
        check(Kind.MANGO, "Mangos, weichfleischig")
        check(Kind.POTATO, "pommes de terre, à chair ferme")
        check(Kind.SPINACH, "Mangold")
        check(Kind.PEACH, "4 nectarines")
        check(Kind.SUGAR, "cukier, drobny")
        check(Kind.BUTTER, "Schmalz nach Wahl")
    }

    @Test fun theOtherLanguagesAreFoundToo() {
        check(Kind.OLIVE_OIL, "olive oil", "huile d'olive", "aceite de oliva", "olio d'oliva", "azeite", "oli d'oliva", "oliwa z oliwek")
        check(Kind.OIL, "olej", "олія", "ml. de aceite")
        check(Kind.WATER, "water", "eau", "woda", "вода")
        check(Kind.BROTH, "bouillon de légumes", "caldo de verduras", "brodo vegetale", "bulion warzywny")
        check(Kind.LEMON, "sok z cytryny", "jus de citron", "zumo de limón")
        check(Kind.WHITE_WINE, "vinho branco", "vin blanc, sec")
        check(Kind.ONION, "onion", "oignon", "cebolla", "cipolla", "cebula", "цибуля")
        check(Kind.GARLIC, "gousse d'ail", "dientes de ajo", "ząbek czosnku", "Dentes de alho")
        check(Kind.POTATO, "pommes de terre", "ziemniaki", "patatas")
        check(Kind.CARROT, "cenoura", "zanahoria", "marchew", "carottes")
        check(Kind.BUTTER, "butter", "beurre", "manteiga", "masło", "beurre demi-sel")
        check(Kind.MILK, "leche", "llet", "молоко", "mleko")
        check(Kind.CREAM, "panna", "śmietana", "crème liquide (30 % M.G.)")
        check(Kind.EGG, "eggs", "œufs", "huevos", "uova", "jajka", "ovos", "ous", "яйця")
        check(Kind.FLOUR, "all-purpose flour", "farine", "harina", "mąka pszenna", "борошно")
        check(Kind.RICE, "riso", "arroz")
        check(Kind.BAKING, "baking powder", "levure chimique", "proszek do pieczenia")
        check(Kind.SALT, "salt", "sel", "sól", "сіль")
        check(Kind.PEPPERCORN, "poivre", "pimienta", "black pepper", "pieprz czarny, mielony")
        check(Kind.NUTMEG, "noce moscata", "noix de muscade")
        check(Kind.POULTRY, "chicken breast", "poulet", "kurczak", "frango", "pollastre")
        check(Kind.MEAT, "ternera", "свинина", "viande hachée de bœuf")
        check(Kind.HAM, "prosciutto", "jamón serrano")
        check(Kind.SUGAR, "sugar", "sucre", "azúcar", "zucchero", "cukier", "цукор")
        check(Kind.HONEY, "mel", "miel")
        check(Kind.CHEESE, "fromage râpé", "queso", "ser żółty", "queijo")
        check(Kind.SOFT_CHEESE, "cream cheese")
        check(Kind.SALMON, "salmon fillet", "saumon", "łosoś")
        check(Kind.FISH, "atún", "tonno", "bacalhau")
        check(Kind.SHELLFISH, "fruits de mer")
        check(Kind.NUT, "walnuts", "noisettes", "nocciole", "orzechy")
        check(Kind.ALMOND, "almendras")
        check(Kind.PEANUT, "peanut butter")
        check(Kind.HERB, "parsley", "persil", "perejil", "prezzemolo", "natka pietruszki", "julivert")
        check(Kind.APPLE, "manzana", "jabłka")
        check(Kind.STRAWBERRY, "fragole")
        check(Kind.ORANGE, "laranja")
        check(Kind.TOMATO_PASTE, "tomato paste", "concentré de tomates", "concentrato di pomodoro", "koncentrat pomidorowy")
    }

    @Test fun anUnknownNameGetsTheNeutralSymbol() {
        check(Kind.OTHER, "", "   ", "Xyz")
    }
}
