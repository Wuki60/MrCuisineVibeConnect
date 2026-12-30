package app.toque.ui

import app.toque.ui.IngredientIcon.Kind as K
import java.text.Normalizer
import java.util.Locale

/**
 * Which symbol stands beside an ingredient in the rail layout: the thing itself where a drawing of it
 * exists (a carrot, butter, a pepper mill), else its group (a vegetable, a spice), found from the
 * words of its name, in French and in the eight languages of the interface. An ingredient is free
 * text: a name no rule knows gets the neutral bowl ([K.OTHER]).
 *
 * Only what the name says the ingredient is counts ([subject]): what stands in brackets and what
 * follows a word like "in", "aus", "pour" or "para" is left out ("Thunfisch in Öl" is a fish,
 * "Butter für die Form" butter).
 *
 * A rule is a symbol and its keys, and the first rule with a matching key wins: the order settles the
 * names two rules could claim ("Gemüsebrühe" is a stock, "Erdnussbutter" a peanut, "Kürbiskernöl" an
 * oil). What is made of something comes before the thing itself, the long lists of fruit and
 * vegetables near the end. Keys are separated by commas. A plain key is a part of the name ("zwiebel"
 * finds "Frühlingszwiebeln"); "=key" is a whole word ("=ei" must not find "Reis"); "-key" is a word or
 * the end of one ("-saft" finds "Apfelsaft", and leaves "Saftschinken" alone); "a+=b" needs every piece,
 * wherever it stands ("zwiebel+=rot" finds "Zwiebeln, rot").
 */
object IngredientIcons {
    fun kind(name: String): K {
        val text = subject(fold(name))
        if (text.isBlank()) return K.OTHER
        val words = text.split(NOT_LETTERS).filter { it.isNotEmpty() }
        for (rule in RULES) if (rule.matches(text, words)) return rule.kind
        return K.OTHER
    }

    /**
     * Lower case, without accents. German umlauts are written out first ("öl" → "oel"): folded to
     * "ol", the word would end like "Alkohol". Keys go through the same folding.
     */
    internal fun fold(s: String): String {
        val b = StringBuilder(s.length + 4)
        for (ch in s.lowercase(Locale.ROOT)) when (ch) {
            'ä' -> b.append("ae")
            'ö' -> b.append("oe")
            'ü' -> b.append("ue")
            'ß' -> b.append("ss")
            'œ' -> b.append("oe")
            'æ' -> b.append("ae")
            'ł' -> b.append('l')
            'ø' -> b.append('o')
            '’', 'ʼ', '`', '´' -> b.append('\'')
            else -> b.append(ch)
        }
        return MARKS.replace(Normalizer.normalize(b, Normalizer.Form.NFD), "")
    }

    /**
     * The part of a folded name that says what the ingredient is: without the brackets, and up to the
     * first word that starts saying what it lies in, comes from or is meant for. A name that starts
     * with such a word is kept whole.
     */
    internal fun subject(text: String): String {
        val plain = MEASURE.replace(BRACKETS.replace(text, " ").ifBlank { text }, " ")
        for (m in AFTER.findAll(plain)) {
            val head = plain.substring(0, m.range.first)
            if (head.any { it.isLetter() }) return head
        }
        return plain
    }

    private val MARKS = Regex("\\p{Mn}+")
    private val NOT_LETTERS = Regex("[^\\p{L}]+")
    private val BRACKETS = Regex("\\([^)]*\\)?")
    // A spoon named after what it stirs ("cuil. à café de sel", "c. de chá de sal") is not the ingredient.
    private val MEASURE = Regex("(?:cuil\\w*\\.?|c\\.) ?a ?(?:cafe|soupe|the|dessert|s\\.?|c\\.?)(?= |$)|" +
        "(?:c\\.|colher\\w*) de (?:cha|sopa|sobremesa|cafe)(?= |$)")
    // "en poudre", "en polvo": what follows says what a powder is made of, and stays.
    private val AFTER = Regex("[ ,](?:(?:in|im|aus|zum|zur|fuer|mit|ohne|nach|for|with|without|to|pour|avec|sans|au|aux|para|" +
        "con|sin|com|sem|w|bez|senza|al|non) |a (?!tartiner|curry)|en (?!poudre|polvo)|do (?:pieczenia|smazenia|posypania|smaku|" +
        "dekoracji|podania|formy|wysmarowania|podsypania|natluszczenia|smarowania|obtoczenia|panierowania|polania)(?= |$))")

    private class Rule(val kind: K, keys: String) {
        private val parts = ArrayList<String>()
        private val whole = HashSet<String>()
        private val endings = ArrayList<String>()
        private val together = ArrayList<List<String>>()

        init {
            for (raw in keys.split(',')) {
                val k = raw.trim()
                when {
                    k.isEmpty() -> {}
                    '+' in k -> together += k.split('+').map { it.trim() }.map { if (it.startsWith("=")) "=" + fold(it.substring(1)) else fold(it) }
                    k.startsWith("=") -> whole += fold(k.substring(1))
                    k.startsWith("-") -> fold(k.substring(1)).let { whole += it; endings += it }
                    else -> parts += fold(k)
                }
            }
        }

        fun matches(text: String, words: List<String>): Boolean =
            parts.any { text.contains(it) } || words.any { w -> w in whole || endings.any { w.endsWith(it) } } ||
                together.any { pieces -> pieces.all { if (it.startsWith("=")) it.substring(1) in words else text.contains(it) } }
    }

    private val RULES: List<Rule> by lazy {
        listOf(
            // What is not eaten: tins, paper, string.
            Rule(K.TOOL, "springform, kastenform, auflaufform, muffinblech, muffinform, backblech, backform, backpapier, förmchen, " +
                "schraubgl, einmachgl, küchengarn, holzspieß, schaschlikspieß, zahnstocher, spritzbeutel, frischhaltefolie, alufolie, " +
                "vakuumier, dampfentsafter, food-processor, tagliaverdure, papel vegetal, papel de horno, papel de hornear, =molde, " +
                "=moldes, =papier, film alimentaire, ficelle, cure-dents, moule à, moules à, =palillos, wykałaczk"),

            // Names a later key would catch wrongly.
            Rule(K.SWEET, "eiscreme, vanilleeis, speiseeis, ice cream, crème glacée, glace vanille, glace à la vanille, =helado, =gelato, " +
                "=lody, =lodów, sorvete, =gelado, meringue, merengue, =baiser, =beza, =bezy"),
            Rule(K.RICE, "milchreis"),
            Rule(K.CUCUMBER, "essiggurke"),
            Rule(K.SPINACH, "mangold"),
            Rule(K.CELERY, "seler naciowy, selera naciowego"),
            Rule(K.BEANS, "hülsenfr"),
            Rule(K.BREAD, "milchbrötchen, pan de molde"),
            Rule(K.YEAST, "lievito di birra, levadura de cerveza, levure de bière, bierhefe"),
            Rule(K.BUTTER, "schmalz"),
            Rule(K.VANILLA, "tonka"),
            Rule(K.EGG, "hühnerei"),
            Rule(K.SPICE, "piment+=gemahlen, piment+=ganz, pimentkörner, koriander+=gemahlen, koriandersamen, coriandre+=moulue, " +
                "graines de coriandre, coriander seed, ground coriander, cilantro molido, kolendra+mielon, fenchelsaat, wacholder, pfefferbeere, " +
                "hirschhornsalz, pottasche"),
            Rule(K.TOMATO, "fleischtomate, kirschtomate, cherrytomate, cherry tomato, cocktailtomate, datteltomate, tomate cerise, " +
                "tomates cerises, tomates cherry, tomate cherry, pomidorki, pomodorini, tomate pera, tomates pera, tomates de pera, tomate de pera, pomidory malinowe"),
            Rule(K.POTATO, "erdapfel, erdäpfel, pomme de terre, pommes de terre"),
            Rule(K.PUMPKIN, "butternut, kürbisfleisch"),
            Rule(K.SEEDS, "senfkörner, senfsaat, graines de moutarde"),
            Rule(K.LEEK, "alho-francês, alho francês, alho-porro, alho porro"),
            Rule(K.PARSNIP, "petersilienwurzel, korzeń pietruszki, pietruszka korzeń, pietruszki korzeń, pastinake, parsnip, =panais, " +
                "chirivía, pastinaca, pasternak"),
            Rule(K.VEGETABLE, "koper włoski, kohlrabi, fruchtgemüse"),
            Rule(K.HERB, "zitronengras, lemongrass, lemon grass, citronnelle, pfefferminz, zitronenmelisse, zitronenthymian"),
            Rule(K.MELON, "wassermelone, watermelon, honigmelone, honeydew, zuckermelone"),
            Rule(K.FRUIT, "fruchtfleisch, granatapfel, granatäpfel, pomegranate, grenadine"),
            Rule(K.PEAS, "zuckerschote, sugar snap"),
            Rule(K.CORN, "zuckermais"),
            Rule(K.SHELLFISH, "saint-jacques, fruits de mer, frutti di mare, meeresfrüchte, frutos do mar, mariscos, seafood, owoce morza, " +
                "tintenfisch"),
            Rule(K.FISH, "seelachs"),
            Rule(K.CHOCOLATE, "pâte à tartiner"),
            Rule(K.CURRY, "currypaste, pâte à curry, pâte de curry, pasta de curry, pasta di curry, pasta curry"),
            Rule(K.ALMOND, "pâte d'amande, bittermandel"),
            Rule(K.SUGAR, "traubenzucker, fruchtzucker, fructose, glucose, dextrose, sucre semoule"),
            Rule(K.BROWN_SUGAR, "kokosblütenzucker"),

            // Oil, vinegar and what comes in a bottle, a jar or a tube: named after what they are made of.
            Rule(K.OLIVE_OIL, "olivenöl, olive oil, huile d'olive, aceite de oliva, olio d'oliva, olio extravergine, olio evo, =oliwa, " +
                "=oliwy, =oliwie, azeite, oli d'oliva, оливкова олія, оливкової олії, =aove, olijfolie"),
            Rule(K.OIL, "-öl, =oil, huile, aceite, =olio, =olej, =oleju, =óleo, =oli, олія, олії, =olie"),
            Rule(K.VINEGAR, "essig, vinegar, vinaigre, vinagre, =aceto, =ocet, =octu, оцет, оцту, balsamico, balsámico, balsamique, =azijn"),
            Rule(K.TOMATO_PASTE, "tomatenmark, tomato paste, tomato puree, tomato purée, concentré de tomate, concentrado de tomate, " +
                "tomate concentrado, concentrato di pomodoro, doppio concentrato, koncentrat pomidorowy, koncentratu pomidorowego, " +
                "томатна паста, томатної пасти, tomatenpuree"),
            Rule(K.CANNED_TOMATO, "passierte, passata, dosentomate, stückige tomaten, gehackte tomaten, geschälte tomaten, pizzatomaten, " +
                "tomaten+stückig, tomaten+passiert, tomaten+geschält, tomaten+gehackt, chopped tomatoes, canned tomatoes, " +
                "tinned tomatoes, crushed tomatoes, coulis de tomate, tomates concassées, tomates pelées, pulpe de tomate, " +
                "purée de tomate, sauce tomate, tomate+triturado, tomate frito, " +
                "salsa de tomate, polpa di pomodoro, pomodori pelati, =pelati, salsa di pomodoro, przecier pomidorowy, pomidory z puszki, " +
                "pomidory krojone, sos pomidorowy, polpa de tomate, molho de tomate, tomate pelado, tomatensauce, tomatensoße"),
            Rule(K.KETCHUP, "ketchup, keczup, кетчуп"),
            Rule(K.MUSTARD, "=senf, -senf, mustard, moutarde, mostaza, senape, musztard, mostarda, mostassa, гірчиц, =mosterd"),
            Rule(K.MAYO, "mayonnaise, mayonesa, maionese, majonez, mayonaise, майонез, remoulade, aioli, alioli, aïoli"),
            Rule(K.PESTO, "pesto, ajvar, harissa, tahin, tapenade, hummus, sambal, misopaste, =miso"),
            Rule(K.JAM, "marmelade, konfitüre, =jam, confiture, mermelada, marmellata, dżem, dżemu, powidł, gelee, =geleia, " +
                "варення, джем, kompott, compote, compota"),
            Rule(K.SYRUP, "sirup, syrup, sirop, jarabe, sciroppo, syrop, xarope, dicksaft, melasse, molasses, almíbar"),
            Rule(K.SAUCE, "sojasauce, sojasoße, soy sauce, sauce soja, sauce de soja, salsa de soja, salsa di soia, sos sojowy, " +
                "sosu sojowego, molho de soja, соєвий соус, worcester, tabasco, fischsauce, fish sauce, sos rybny, nuoc, teriyaki, " +
                "austernsauce, oyster sauce, hoisin, mirin, sriracha, =maggi, salsa de, salsa di, salsa para, salsa barbacoa, " +
                "salsa bechamel, salsa picante, salsa agridulce, =sauce, -sauce, =soße, -soße, =sos, =sosu, =molho, béchamel, " +
                "beszamel"),

            // Stock, spirits, wine, drinks, coffee and tea, water.
            Rule(K.BROTH, "brühe, brühpulver, brühwürfel, =fond, -fond, bouillon, =stock, broth, =caldo, =brodo, bulion, rosół, rosoł, " +
                "=brou, бульйон, gewürzpaste, =dashi, fumet, =dado, =fondo, avecrem, suppenwürfel"),
            Rule(K.SPIRIT, "=rum, =rhum, =ron, rumaroma, cognac, brandy, weinbrand, whisky, whiskey, vodka, wodka, wódka, wódki, =gin, " +
                "likör, liqueur, =licor, =licores, liquore, likier, amaretto, =kirsch, kirschwasser, grand marnier, cointreau, calvados, " +
                "aguardente, grappa, tequila, limoncello, baileys, spirytus, =orujo, =anís, =pastis, =porto, marsala, madeira, sherry"),
            Rule(K.WHITE_WINE, "weißwein, white wine, vin blanc, vino blanco, vino bianco, białe wino, wino białe, wina białego, " +
                "białego wina, vinho branco, vi blanc, біле вино, =sekt, prosecco, champagn, =cava, noilly, wermut, vermouth, vermut"),
            Rule(K.WINE, "=wein, rotwein, portwein, kochwein, glühwein, dessertwein, =wine, =vin, =vino, =vinho, =wino, =wina, =vi, " +
                "=вино, =вина, =wijn"),
            Rule(K.DRINK, "=bier, -bier, =beer, bière, cerveza, =birra, =piwo, =piwa, cerveja, cervesa, =пиво, =cola, limonade, " +
                "tonic, schorle, =cidre, =cider, =sidra, gaseosa"),
            Rule(K.COFFEE, "kaffee, coffee, espresso, =café, =kawa, =kawy, =caffè, =tee, teebeutel, früchtetee, kräutertee, =tea, =thé, =té, " +
                "=herbata, =herbaty, matcha"),
            Rule(K.ICE, "eiswürfel, crushed ice, =eis, glaçon, hielo, ghiaccio, =lód, =lodu, =gelo, ice cube, =ice, =лід, льоду"),
            Rule(K.WATER, "=wasser, -wasser, =water, =eau, =agua, =acqua, =woda, =wody, =wodę, =água, =aigua, =вода, =води"),

            // Citrus first: its juice is the fruit squeezed. Then the other juices.
            Rule(K.LIME, "limette, =lime, =limes, citron vert, citrons verts, =lima, =limas, limonka, limonki, limonek, лайм"),
            Rule(K.LEMON, "zitrone, lemon, citron, limón, limone, cytryn, limão, limões, llimona, лимон, =citroen"),
            Rule(K.ORANGE, "orange, naranja, arancia, arance, pomarańcz, laranja, taronja, апельсин, mandarin, clementin, grapefruit, " +
                "pampelmuse, pamplemousse, pomelo, toranja, sinaasappel"),
            Rule(K.JUICE, "-saft, juice, =jus, zumo, =succo, =sok, =soku, =sumo, =suc, =сік, =соку, =nectar, =néctar, -nektar, smoothie"),

            // Chocolate, cocoa, coconut, biscuits, peanuts: before the milk, butter and nuts in their names.
            Rule(K.WHITE_CHOCOLATE, "weiße schokolade, weiße kuvertüre, schokolade+=weiß, kuvertüre+=weiß, white chocolate, " +
                "chocolat blanc, chocolate blanco, cioccolato bianco, biała czekolada, białej czekolady, czekolada biała, " +
                "chocolate branco, xocolata blanca, білий шоколад"),
            Rule(K.CHOCOLATE, "schoko, kuvertüre, chocolat, cioccolat, czekolad, xocolata, шоколад, nutella, nougat, praliné"),
            Rule(K.COCOA, "kakao, cacao, cocoa, =cacau, какао"),
            Rule(K.COCONUT, "kokos, coconut, noix de coco, =coco, =cocco, кокос"),
            Rule(K.COOKIE, "keks, biskuit, =biscuit, =biscuits, cookie, galleta, biscott, herbatnik, bolacha, galeta, печив, " +
                "amarettini, spekulatius, speculoos, spéculo, cantuccini, oreo, waffel, =gaufre, =gaufres, oblate, wafer, cracker, ciastk, " +
                "ciasteczk, boudoir"),
            Rule(K.PEANUT, "erdnuss, erdnüsse, peanut, cacahu, arachid, orzeszki ziemne, orzeszków ziemnych, masło orzechowe, " +
                "amendoim, арахіс, pinda"),

            // Dairy.
            Rule(K.YOGURT, "joghurt, jogurt, yogurt, yoghurt, yaourt, yogur, iogurte, йогурт, quark, =skyr, kefir, topfen, twaróg, " +
                "twarog, fromage blanc, petit suisse, petits suisses, requeijão, =serek, cuajada"),
            Rule(K.SOFT_CHEESE, "frischkäse, cream cheese, philadelphia, fromage frais, queso crema, queso fresco, queso de untar, " +
                "queijo creme, queijo fresco, mascarpone, ricotta, mozzarella, =feta, schafskäse, hirtenkäse, burrata, hüttenkäse, " +
                "cottage, ziegenfrischkäse, halloumi, camembert, =brie, ziegenkäse, chèvre, rulo de cabra, queso de cabra, " +
                "serek śmietankowy, twarożek, stracciatella"),
            Rule(K.CHEESE, "käse, cheese, fromage, queso, formaggio, =ser, =sera, =sery, =sere, queijo, formatge, =сир, =сиру, " +
                "parmesan, parmezan, parmigiano, parmesão, parmesano, gouda, emmental, gruyère, cheddar, gorgonzola, pecorino, " +
                "raclette, comté, manchego, grana padano, =kaas, roquefort"),
            Rule(K.MILK, "buttermilch, buttermilk, babeurre, maślank, leitelho, latticello, kondensmilch, lait concentré, " +
                "leche condensada, leche evaporada, latte condensato, mleko skondensowane, leite condensado"),
            Rule(K.CREAM, "sahne, =rahm, sauerrahm, schmand, schlagobers, =obers, =cream, =crème, =crema, =nata, =natas, " +
                "=panna, śmietan, вершк, сметан, chantilly, slagroom"),
            Rule(K.BUTTER, "butter, beurre, mantequilla, =burro, =masło, =masła, =masłem, manteiga, mantega, =масло, =масла, =boter"),
            Rule(K.MILK, "milch, =milk, -milk, =lait, =leche, =latte, mleko, mleka, =leite, =llet, молок, -drink, =melk"),
            Rule(K.TOFU, "tofu, tempeh, seitan"),

            // Salt early: only whole words find it.
            Rule(K.SALT, "=salz, -salz, =salt, =sel, =sal, =sale, =sól, =soli, =solą, =сіль, =солі, =zout"),

            // Spices named after a vegetable or a nut.
            Rule(K.PAPRIKA, "paprikapulver, edelsüß, rosenscharf, paprika en poudre, paprika doux, paprika fumé, " +
                "pimentón, paprika in polvere, paprica, papryka mielona, mielona słodka papryka, mielona papryka, " +
                "papryka słodka, papryka ostra, papryka wędzona, słodka papryka, ostra papryka, wędzona papryka, papryki słodkiej, " +
                "papryki ostrej, papryki wędzonej, colorau, pimentão doce, pimentão-doce, smoked paprika, sweet paprika, " +
                "hot paprika, paprika powder, ground paprika, pebre vermell, паприка"),
            Rule(K.NUTMEG, "muskat, nutmeg, muscade, moscada, moscata, muszkat, мускат, =macis"),

            // Flour and what is baked or boiled from grain.
            Rule(K.STARCH, "stärke, starch, maizena, maicena, mondamin, fécule, fecula, skrobi, mąka ziemniaczana, mąki ziemniaczanej, " +
                "=amido, almidón, крохмал, saucenbinder, soßenbinder, johannisbrotkernmehl, guarkern, xanthan, pektin, tapioka, tapioca"),
            Rule(K.GELATINE, "gelatine, gelatin, gélatine, żelatyn, желатин, agar"),
            Rule(K.BAKING, "backpulver, baking powder, baking soda, natron, =soda, bicarbonat, levure chimique, levadura química, levadura en polvo, " +
                "lievito per dolci, lievito chimico, =proszek, =proszku, fermento em pó, fermento químico, " +
                "=fermento, llevat químic, розпушувач, =сода, weinstein, puddingpulver, pudding powder, tortenguss, sahnesteif, " +
                "polvo de hornear, polvo para hornear, gasificante, =budyń, =budyniu"),
            Rule(K.YEAST, "hefe, yeast, levure, levadura, lievito, drożdż, fermento de padeiro, llevat, дріждж, sauerteig, levain, " +
                "masa madre, zakwas, =gist"),
            Rule(K.BREAD, "semmelbrösel, paniermehl, panko, chapelure, pan rallado, pangrattato, bułk, pão ralado, pa ratllat, " +
                "breadcrumb, =brot, -brot, brötchen, =toast, toastbrot, baguette, ciabatta, =bread, =pain, =pan, =pane, chleb, " +
                "=pão, хліб, zwieback, croûton, crouton, picatostes, brioche, semmel, laugen, =pita, =naan, =biscotes"),
            Rule(K.DOUGH, "blätterteig, mürbeteig, pizzateig, hefeteig, filoteig, =teig, -teig, yufka, dough, pastry, pâte feuilletée, " +
                "pâte brisée, pâte sablée, pasta sfoglia, pasta frolla, pasta brisée, pasta brisa, pasta fillo, hojaldre, " +
                "masa quebrada, masa brisa, masa de pizza, ciasto francuskie, massa folhada, " +
                "massa quebrada, massa de pizza, tortilla, =wrap, =wraps, strudel, obleas, empanad"),
            Rule(K.FLOUR, "mehl, flour, farine, harina, =farina, =mąka, =mąki, =mąkę, =mąką, farinha, борошн, =meel, =bloem"),
            Rule(K.RICE, "=reis, -reis, basmati, =rice, =riz, arroz, =riso, =ryż, =ryżu, arròs, =рис, =рису, risotto, arborio, =rijst"),
            Rule(K.PASTA, "nudel, spaghetti, =penne, tagliatelle, lasagne, lasaña, lasagna, makaron, noodle, =pâtes, " +
                "fideo, macarr, макарон, fusilli, rigatoni, farfalle, tortellini, ravioli, gnocchi, spätzle, " +
                "orecchiette, linguine, maccheroni, espagueti, esparguete, canelon, cannelloni, tallarines, kluski, =orzo, " +
                "vermicell, macaroni, =coquillettes"),
            Rule(K.GRAIN, "grieß, semolina, semoule, =sémola, kasza, kaszy, hafer, =oats, oatmeal, =oat, avoine, avena, owsian, " +
                "couscous, cuscús, kuskus, bulgur, boulgour, quinoa, polenta, hirse, =dinkel, dinkelkörner, dinkelflocken, " +
                "roggenkörner, grünkern, =weizen, weizenkörner, weizenkleie, gerste, graupen, buchweizen, cornflakes, müsli, muesli, " +
                "granola, =cereal, cereales, céréales, otręby, kleie, =millet, amaranth, backmalz, getreide, =aveia"),

            // Nuts and seeds.
            Rule(K.PINE_NUTS, "pinienkern, pine nut, =pignon, =pignons, =piñón, =piñones, pinoli, orzeszki pinii, pinhão, pinhões, pinyons"),
            Rule(K.PISTACHIO, "pistazie, pistachio, pistache, pistacho, pistacchi, pistacj, pistácio, фісташк"),
            Rule(K.ALMOND, "mandel, almond, amande, almendra, mandorl, migdał, amêndoa, ametll, мигдал"),
            Rule(K.NUT, "nuss, nüsse, =nut, =nuts, -nut, -nuts, cashew, pecan, macadamia, noix, noisette, cajou, nuez, nueces, " +
                "avellana, anacardo, =noce, =noci, nocciol, orzech, =noz, nozes, avelã, =caju, =cajus, =nou, =nous, горіх, kastanie, " +
                "maronen, =marron, =marrons, châtaigne, castaña, castagn, kasztan"),
            Rule(K.SEEDS, "sesam, kerne, leinsamen, chiasamen, =chia, =mohn, blaumohn, -samen, =seeds, =seed, sesame, graines, " +
                "=graine, sésame, semillas, =semilla, ajonjolí, =semi, nasion, pestki, pestek, siemię, słonecznik, =mak, " +
                "=maku, =sezam, =sezamu, sementes, linhaça, llavors, кунжут, насінн, =pipas, =lin"),

            // Meat and fish.
            Rule(K.BACON, "speck, bacon, beicon, lardon, =lard, pancetta, panceta, tocino, guanciale, boczek, boczku, toucinho, cansalada, " +
                "бекон, poitrine fumée, ventrèche"),
            Rule(K.HAM, "schinken, =ham, jambon, jamón, prosciutto, szynk, presunto, fiambre, pernil, шинк, kassler, kasseler"),
            Rule(K.SAUSAGE, "wurst, würst, salami, chorizo, sausage, saucisse, saucisson, salchich, salsicc, kiełbas, linguiça, " +
                "chouriço, salsicha, botifarra, ковбас, сосиск, cabanossi, kabanos, mettenden, merguez, mortadel, frankfurter, " +
                "wiener, parówk, morcilla, alheira, farinheira, longaniza"),
            Rule(K.POULTRY, "hähnchen, hühn, =huhn, hendl, poularde, pute, truthahn, =ente, =enten, entenbr, entenk, =gans, gänse, " +
                "chicken, turkey, =duck, poulet, volaille, dinde, canard, =pollo, =pavo, =pato, pechuga, tacchino, anatra, kurczak, " +
                "kurczęc, indyk, indycz, kaczk, =drób, =drobiu, drobiow, frango, =peru, galinha, pollastre, =курка, =курки, курят, курин, куряч, індич, качк, =kip"),
            Rule(K.MEAT, "=fleisch, -fleisch, =hack, =rind, rinder, schwein, =kalb, kalbs, =lamm, lammkeule, lammfilet, lammhack, lammrücken, " +
                "lammkotelett, =beef, =pork, =veal, =lamb, =mince, =meat, steak, schnitzel, gulasch, goulash, roulade, kotelett, " +
                "viande, boeuf, =porc, =veau, agneau, =carne, =carnes, ternera, cerdo, cordero, =res, =lomo, solomillo, costilla, " +
                "manzo, maiale, vitello, agnello, mięso, mięsa, wołowin, wieprzow, =schab, karkówk, łopatk, cielęcin, jagnięcin, " +
                "porco, vitela, =vaca, novilho, borrego, vedella, =xai, м'яс, мяс, свинин, яловичин, телятин, фарш, leber, =liver, " +
                "=foie, hígado, fegato, wątróbk, fígado, kaninchen, lapin, conejo, coniglio, królik, coelho, =reh, hirsch, entrecôte, " +
                "filet mignon, =rôti"),
            Rule(K.SALMON, "lachs, salmon, saumon, salmón, salmone, łosoś, łososi, salmão, salmó, лосос, =zalm"),
            Rule(K.SHRIMP, "garnele, shrimp, prawn, crevette, =gamba, =gambas, langostino, gamber, krewetk, camarão, camarões, " +
                "gambes, креветк, krabbe, =crab, crabe, cangrejo, granchio, surimi, delícias do mar, scampi, hummer, lobster, " +
                "homard, bogavante, flusskrebs"),
            Rule(K.SHELLFISH, "muschel, mussel, =moules, mejillon, =cozze, =małże, =małży, =małż, mexilh, almeja, vongole, amêijoa, =clam, =clams, " +
                "scallop, vieira, huître, oyster, calamar, squid, =seiche, =sepia, pulpo, octopus, =poulpe, =lula, =lulas, kalmar, " +
                "kałamarnic, encornet, =chipirones"),
            Rule(K.FISH, "fisch, forelle, kabeljau, sardelle, sardine, hering, matjes, zander, =fish, -fish, =tuna, =cod, trout, " +
                "anchov, poisson, =thon, cabillaud, anchois, =merlu, =sole, dorade, truite, pescado, =atún, bacalao, merluza, " +
                "anchoa, boquer, lubina, =dorada, trucha, =pesce, =tonno, acciug, merluzzo, =ryba, =ryby, tuńczyk, dorsz, śledź, " +
                "śledzi, pstrąg, peixe, =atum, bacalhau, pescada, =peix, tonyina, =lluç, =риба, =риби, тунець, тунця, оселед, sardin, " +
                "makrele, mackerel, maquereau, caballa, makrela, cavala, kaviar, =vis, haddock, =lieu, =colin, =rape, =sandacz"),

            // Herbs.
            Rule(K.BAY, "lorbeer, bay lea, =bay, laurier, laurel, alloro, laurow, =louro, llorer, лавр"),
            Rule(K.CHIVES, "schnittlauch, chive, ciboulette, cebollino, erba cipollina, szczypior, cebolinho, cibulet, bieslook"),
            Rule(K.SPRIG, "thymian, rosmarin, =dill, dillsp, dillst, dillzw, dillf, dillbl, estragon, bohnenkraut, kerbel, thyme, " +
                "rosemary, tarragon, chervil, =thym, romarin, aneth, cerfeuil, sarriette, tomillo, =romero, eneldo, estragón, " +
                "=timo, rosmarino, aneto, tymian, rozmaryn, =koper, koperek, koperku, =kopru, tomilho, alecrim, =endro, farigola, " +
                "=romaní, чебрец, розмарин, кріп, кропу, =tijm, rozemarijn"),
            Rule(K.HERB, "petersilie, basilikum, koriander, minz, majoran, salbei, kräuter, kresse, bärlauch, liebstöckel, melisse, " +
                "oregano, origano, =origan, parsley, basil, cilantro, coriander, =mint, =sage, =herbs, =herb, persil, coriandre, " +
                "menthe, sauge, herbes, marjolaine, perejil, albahaca, =menta, hierbabuena, hierbas, salvia, prezzemolo, =erbe, " +
                "maggiorana, pietruszk, natka, bazyli, kolendr, =mięta, =mięty, =zioła, =ziół, majeran, lubczyk, =salsa, salsinha, " +
                "manjericão, coentro, hortelã, =ervas, julivert, alfàbrega, петрушк, базилік, м'ят, =зелень, bouquet garni, " +
                "suppenkraut, peterselie"),

            // Fruit.
            Rule(K.BANANA, "banan, plátano"),
            Rule(K.PINEAPPLE, "ananas, pineapple, =piña, =piñas, abacaxi, ананас"),
            Rule(K.APPLE, "apfel, äpfel, apple, =pomme, =pommes, manzana, =mela, =mele, jabłk, jabłek, jabłko, =maçã, =maçãs, =poma, " +
                "=pomes, яблук, =appel, =appels"),
            Rule(K.PEAR, "birne, =pear, =pears, =poire, =poires, =pera, =peras, =pere, gruszk, gruszek, =pêra, =pêras, груш"),
            Rule(K.STRAWBERRY, "erdbeer, strawberr, fraise, =fresa, =fresas, fresón, fresones, fragol, truskawk, truskawek, morango, " +
                "maduix, полуниц, aardbei"),
            Rule(K.BLUEBERRY, "heidelbeer, blaubeer, blueberr, myrtille, arándano, mirtill, borówk, borówek, jagod, mirtilo, nabiu, " +
                "чорниц"),
            Rule(K.RASPBERRY, "himbeer, raspberr, framboise, frambuesa, lampon, malin, framboesa, gerd, малин, brombeer, blackberr, " +
                "=mûre, =mûres, =mora, =moras, jeżyn, =amora, =amoras, johannisbeer, currant, groseille, grosella, porzeczk, " +
                "cranberr, żurawin, preiselbeer, beere, berries, =berry, frutos rojos, fruits rouges, frutti di bosco, owoce leśne, " +
                "frutos vermelhos, frutos del bosque"),
            Rule(K.CHERRY, "kirsch, schattenmorelle, cherr, cerise, cereza, ciliegi, wiśni, czereśni, cereja, =cirera, =cireres, вишн, amarena"),
            Rule(K.RAISINS, "rosine, sultanine, korinthe, raisins secs, raisin sec, =pasas, =pasa, uvetta, uva passa, rodzynk, " +
                "rodzynek, =passas, uva-passa, =panses, родзинк"),
            Rule(K.GRAPES, "traube, grape, =raisin, =raisins, =uva, =uvas, winogron, =raïm, виноград, =druiven"),
            Rule(K.PEACH, "pfirsich, aprikose, marille, nektarine, peach, apricot, nectarin, =pêche, =pêches, abricot, melocotón, " +
                "albaricoque, durazno, =pesca, =pesche, albicocc, brzoskwi, =morela, =morele, =moreli, pêssego, alperce, damasco, préssec, albercoc, " +
                "персик, абрикос, perzik, abrikoos"),
            Rule(K.PLUM, "pflaume, zwetschge, zwetschke, =plum, =plums, =prune, =prunes, pruneau, ciruela, prugn, susine, śliwk, " +
                "śliwek, ameixa, =pruna, слив, feige, =fig, =figs, figue, =higo, =higos, =fichi, =fico, =figi, =figo, " +
                "=figos, dattel, =date, =dates, =datte, =dattes, dátil, datteri, daktyl, tâmara, pruim"),
            Rule(K.MELON, "melone, melon, pastèque, sandía, anguria, arbuz, melancia, =meloa, síndria, кавун, диня"),
            Rule(K.MANGO, "mango, =mangue, =mangues, =manga, =mangas, манго, papaya, maracuja, maracuyá, passion"),
            Rule(K.KIWI, "kiwi, ківі"),
            Rule(K.RHUBARB, "rhabarber, rhubarb, ruibarbo, rabarbar, ревін"),
            Rule(K.FRUIT, "=obst, frucht, frücht, fruit, fruta, frutta, =frutti, owoc, фрукт, ягод"),

            // Vegetables.
            Rule(K.GARLIC, "knoblauch, garlic, =ail, =ails, =aulx, =ajo, =ajos, =aglio, czosn, =alho, =alhos, =all, =alls, часник, " +
                "knoflook"),
            Rule(K.RED_ONION, "zwiebel+=rot, zwiebel+=rote, zwiebel+=roten, red onion, oignon rouge, oignons rouges, cebolla roja, " +
                "cebolla morada, cipolla rossa, cipolle rosse, cebula czerwona, czerwona cebula, cebola roxa, ceba vermella, " +
                "червона цибул"),
            Rule(K.SHALLOT, "schalotte, shallot, échalote, chalota, =chalotas, scalogn, szalotk, escalunya, шалот, sjalot"),
            Rule(K.LEEK, "frühlingszwiebel, lauchzwiebel, spring onion, scallion, green onion, =ciboule, =ciboules, oignon nouveau, " +
                "oignons nouveaux, cébette, cebolleta, cebolla tierna, cipollott, dymk, ceba tendra, зелена цибул, =lauch, " +
                "lauchstange, porree, =leek, =leeks, poireau, puerro, =porro, =porri, =porros, =por, =pory, =pora, порей, =prei"),
            Rule(K.ONION, "zwiebel, onion, oignon, cebolla, cipoll, cebul, cebola, =ceba, =cebes, цибул, =ui, =uien"),
            Rule(K.CARROT, "karotte, möhre, carrot, carotte, zanahoria, =carota, =carote, marchew, cenoura, pastanaga, морк, wortel"),
            Rule(K.SWEET_POTATO, "süßkartoffel, sweet potato, patate douce, patates douces, boniato, batata doce, batata-doce, " +
                "patata dolce, patate dolci, =batat, =bataty, =batatów, moniato, батат"),
            Rule(K.POTATO, "kartoffel, potato, pomme de terre, pommes de terre, patata, patate, =papa, =papas, ziemniak, batata, " +
                "=trumfes, картопл, aardappel"),
            Rule(K.TOMATO, "tomate, tomato, pomodor, pomidor, tomàquet, помідор, томат, tomaat"),
            Rule(K.CHILI, "chili, chilli, cayenne, =piment, =piments, peperoncin, guindilla, =chile, =chiles, malagueta, piri-piri, " +
                "jalapeñ, =ají, papryczk, чилі, pepper flakes, =cayena, =ñora, =ñoras"),
            Rule(K.PEPPER_GREEN, "paprika+=grün, paprika+=grüne, poivron vert, " +
                "poivrons verts, pimiento+=verde, pimientos verdes, peperone verde, zielona papryka, " +
                "papryka zielona, pimento verde, green pepper, green bell pepper, pebrot verd"),
            Rule(K.PEPPER_YELLOW, "paprika+=gelb, paprika+=gelbe, paprika+=orange, poivron jaune, " +
                "poivrons jaunes, pimiento+=amarillo, peperone giallo, żółta papryka, papryka żółta, " +
                "pimento amarelo, yellow pepper, yellow bell pepper"),
            Rule(K.PEPPER, "paprika, poivron, pimiento, peperon, papryk, =pimento, =pimentos, pimentão, pebrot, bell pepper, " +
                "sweet pepper, =peppers, capsicum, болгарськ"),
            Rule(K.ZUCCHINI, "zucchin, courgette, calabacín, calabacines, cukini, abobrinha, curgete, carbassó, carbassons, кабач"),
            Rule(K.CUCUMBER, "gurke, cucumber, concombre, cornichon, pepino, pepinillo, cetriol, ogórek, ogórk, ogórki, cogombre, " +
                "огір, komkommer, gherkin, pickle"),
            Rule(K.EGGPLANT, "aubergine, eggplant, berenjena, melanzan, bakłażan, beringela, albergínia, баклажан"),
            Rule(K.PUMPKIN, "kürbis, hokkaido, pumpkin, squash, citrouille, potiron, potimarron, courge, calabaza, =zucca, =dynia, " +
                "=dyni, =dynię, abóbora, carbassa, гарбуз, pompoen"),
            Rule(K.BROCCOLI, "brokkoli, broccoli, brocoli, brócoli, brokuł, brócolos, bròquil, броколі"),
            Rule(K.CAULIFLOWER, "blumenkohl, cauliflower, chou-fleur, chou fleur, coliflor, cavolfiore, kalafior, couve-flor, " +
                "couve flor, цвітн, karfiol, romanesco"),
            Rule(K.RED_CABBAGE, "rotkohl, blaukraut, rotkraut, red cabbage, chou rouge, col lombarda, cavolo rosso, czerwona kapusta, " +
                "kapusta czerwona, couve roxa"),
            Rule(K.CABBAGE, "kohl, wirsing, sauerkraut, cabbage, =kale, =chou, =choux, =col, =coles, repollo, cavolo, =verza, kapust, " +
                "couve, капуст, pak choi, bok choy, sprouts"),
            Rule(K.SPINACH, "spinat, spinach, épinard, espinaca, spinaci, szpinak, espinafre, espinac, шпинат, mangold, =blette, " +
                "=blettes, acelga, bietola, bietole, =chard"),
            Rule(K.LETTUCE, "salat, rucola, rukola, roquette, rúcula, arugula, lettuce, =salad, =salade, =salades, ensalada, laitue, mâche, lechuga, canónigos, " +
                "lattuga, insalata, sałat, alface, enciam, amanida, endive, endivie, chicorée, radicchio, =sla"),
            Rule(K.CELERIAC, "knollensellerie, sellerieknolle, celeriac, céleri-rave, céleri rave, apio nabo, sedano rapa, " +
                "seler korzeniowy, =seler, =selera, aipo-rábano"),
            Rule(K.CELERY, "sellerie, celery, céleri, =apio, sedano, =aipo, =api, селер, seler"),
            Rule(K.ASPARAGUS, "spargel, asparag, asperge, espárrago, szparag, espargo, espàrrec, спарж"),
            Rule(K.MUSHROOM, "pilz, champignon, mushroom, champiñón, champiñones, =seta, =setas, fungh, pieczark, pieczarek, grzyb, " +
                "cogumelo, bolet, xampiny, гриб, pfifferling, shiitake, =cèpes, =cèpe, girolle, morchel, =kurki, =kurek, borowik, " +
                "portobello, porcini, trüffel, truffe, =trufa"),
            Rule(K.CORN, "=mais, maiskolben, maiskörner, =corn, sweetcorn, =maïs, maíz, kukurydz, =milho, кукурудз"),
            Rule(K.CHICKPEAS, "kichererbse, chickpea, pois chiche, pois chiches, garbanzo, =ceci, ciecierzyc, =grão, cigró, cigrons, " +
                "=нут"),
            Rule(K.PEAS, "erbse, kaiserschote, =peas, =pea, petits pois, petit pois, =pois, guisante, piselli, groszek, groszku, " +
                "groch, ervilha, pèsol, горох, горош, grüne bohnen, haricots verts, haricot vert, judías verdes, judía verde, " +
                "fagiolini, fasolka szparagowa, feijão verde, green beans, mongeta tendra, brechbohnen, prinzessbohnen, edamame"),
            Rule(K.LENTILS, "linse, lentil, lentille, lenteja, lenticchi, soczewic, lentilha, llentia, сочевиц"),
            Rule(K.BEANS, "bohne, =bean, =beans, haricot, judía, alubia, frijol, fagiol, fasol, feijão, mongeta, квасол, fèves, " +
                "=fève, =habas, =fave"),
            Rule(K.AVOCADO, "avocado, =avocat, =avocats, aguacate, awokado, abacate, alvocat, авокадо"),
            Rule(K.OLIVE, "olive, aceituna, oliwk, oliwek, azeitona, =oliva, =olivas, оливк, kapern, capers, câpres, alcaparra, " +
                "capperi, kapary"),
            Rule(K.BEET, "rote bete, rote beete, rote-bete, beetroot, =beet, =beets, betterave, remolacha, barbabietol, burak, " +
                "beterraba, буряк"),
            Rule(K.RADISH, "radieschen, rettich, radish, =radis, rábano, ravanell, rzodkiew, rabanete, raifort, chrzan"),
            Rule(K.GINGER, "ingwer, ginger, gingembre, jengibre, zenzero, imbir, gengibre, gingebre, імбир, gember"),
            Rule(K.VEGETABLE, "gemüse, vegetable, légume, verdura, warzyw, =legumes, овоч, fenchel, fennel, fenouil, hinojo, finocchi, " +
                "funcho, steckrübe, rübe, =navet, =navets, =nabo, =nabos, =rapa, =rzepa, topinambur, artischocke, artichaut, " +
                "alcachofa, carciof, karczoch, alcachofra, sprossen, pousses, brotes, suppengrün, okra, włoszczyzn"),

            // Sugar and honey: after the fruit and the milk that are only sweetened.
            Rule(K.BROWN_SUGAR, "brauner zucker, zucker+=braun, rohrzucker, rohrohrzucker, brown sugar, cassonade, sucre roux, " +
                "sucre brun, sucre de canne, vergeoise, azúcar moreno, azúcar morena, azúcar de caña, panela, zucchero di canna, " +
                "cukier trzcinowy, cukier brązowy, brązowy cukier, cukru trzcinowego, açúcar mascavado, açúcar amarelo, " +
                "açúcar mascavo, sucre morè, коричневий цукор, muscovado, demerara"),
            Rule(K.SUGAR, "zucker, sugar, =sucre, =sucres, azúcar, zucchero, cukier, =cukru, =cukrem, açúcar, цукор, цукру, " +
                "süßstoff, erythrit, erytryt, erytrol, eritritol, xylit, ksylitol, stevia, edulcorante, édulcorant, =suiker"),
            Rule(K.HONEY, "honig, honey, =miel, =miele, =miód, =miodu, =mel, =мед, =меду, =honing"),
            Rule(K.SWEET, "marzipan, karamell, caramel, bonbon, gummibär, marshmallow, toffee, streusel, krokant, dulce de leche, " +
                "turrón, pudding, =flan, götterspeise, lebensmittelfarbe, colorant, barwnik, dekor"),

            // Spices.
            Rule(K.PEPPERCORN, "pfeffer, =pepper, peppercorn, poivre, pimienta, =pepe, pieprz, =pimenta, =pebre, перець, перцю, " +
                "=peper"),
            Rule(K.CINNAMON, "zimt, cinnamon, cannelle, canelle, canela, cannella, cynamon, кориц, =kaneel"),
            Rule(K.VANILLA, "vanill, vainilla, wanili, baunilha, ваніл, tonka"),
            Rule(K.CURRY, "curry, kurkuma, turmeric, curcuma, cúrcuma, safran, saffron, azafrán, zafferano, szafran, açafrão, " +
                "masala, ras el, tandoori, kurkum"),
            Rule(K.CLOVE, "nelke, =cloves, =clove, girofle, garofano, =clavo, =clavos, goździk, cravinho, =cravo, гвоздик, sternanis, " +
                "star anis, anis étoilé, anís estrellado, badiane"),
            Rule(K.SPICE, "gewürz, kümmel, cumin, comino, cominho, =kmin, kumin, kminek, kardamom, cardamom, kardamon, =piment, " +
                "ziele angielskie, ziela angielskiego, =anis, fenchelsamen, wacholder, juniper, genièvre, enebro, jałowc, -pulver, " +
                "powder, seasoning, épice, especia, spezie, przypraw, tempero, спеці, =aroma, -aroma, =arôme, =aromat, =würze, " +
                "sumak, sumach, =zatar, glutamat, kruiden, =vegeta, czarnuszk"),

            // Whole words: "ei" is part of too many others. Last, so that "ou" only counts when nothing else did.
            Rule(K.EGG, "=ei, =eier, =eiern, eigelb, eiweiß, eiklar, eidotter, =egg, =eggs, yolk, =œuf, =œufs, =huevo, =huevos, " +
                "=yema, =yemas, =claras, =clara, =uovo, =uova, tuorl, albume, =jajko, =jajka, =jaja, =jaj, =jajek, żółtk, =białko, " +
                "=białka, =białek, =jajo, =ovo, =ovos, =gema, =gemas, =ou, =ous, rovell, =яйце, =яйця, =яєць, жовток, жовтк, =eieren"),
            // Fat with no other name.
            Rule(K.BUTTER, "=fett, -fett, schmalz, margarin, ghee, matière grasse, saindoux, =manteca, smalec, =banha, strutto, " +
                "tłuszcz, shortening, margaryn, roomboter"),
            // A paste or a dough, and nothing above said of what.
            Rule(K.PASTA, "=pasta, =pastas, =massa, =massas"),
            Rule(K.DOUGH, "=pâte, =masa, =ciasto, =ciasta"),
            // Tinned, and nothing above said what.
            Rule(K.CAN, "=dose, =dosen, konserve, canned, tinned, en conserve, en boîte, =lata, enlatad, in scatola, z puszki, " +
                "puszka, консерв"),
        )
    }
}
