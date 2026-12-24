package app.toque.core.plan

import java.util.Locale

/**
 * Le nom d'un ingrédient, lu pour la liste de courses. Les recettes écrivent le même produit de bien
 * des façons (« Pfeffer, schwarz, gemahlen », « schwarzer Pfeffer, frisch gemahlen », « Pfeffer zum
 * Abschmecken ») : on en garde le produit ([head]) et ce qui en fait un autre produit ([marks]).
 */
class IngredientName internal constructor(
    /** Le nom tel qu'écrit, sans ce à quoi il sert (« pour le moule », « zum Abschmecken »). */
    val shown: String,
    /** Sans les parenthèses non plus. */
    val clean: String,
    /** Le produit : ce qui précède la première virgule, sans les adjectifs placés autour. */
    val head: String,
    /**
     * Ce qui en fait un autre produit (« rouge », « séché », « en boîte »), en minuscules et sans
     * terminaison. La taille, la température et la fraîcheur n'en font pas partie.
     */
    val marks: Set<String>,
    /** De l'eau du robinet : rien à acheter. */
    val water: Boolean,
    /** Un moule, une plaque, un appareil que la recette range parmi ses ingrédients : rien à acheter non plus. */
    val utensil: Boolean,
) {
    /** Ni de l'eau ni un ustensile : va sur la liste de courses. */
    val bought: Boolean get() = !water && !utensil

    /**
     * Ce qui, parmi [marks], envoie dans un autre rayon ou vers un autre paquet : surgelé, en boîte, type
     * de farine. Deux noms qui diffèrent là-dessus ne sont jamais le même produit, quoi qu'en dise une IA.
     */
    val shelf: Set<String> get() = marks.filterTo(HashSet()) { IngredientNames.shelfMark(it) }
}

/**
 * Règles de lecture des noms d'ingrédients. Volontairement prudentes : un regroupement manqué vaut
 * mieux qu'un faux. Elles ont été passées sur les 13 500 lignes d'ingrédients de 1 195 recettes.
 */
object IngredientNames {
    private val SPACES = Regex("\\s+")
    private val PARENS = Regex("\\([^)]*\\)?")

    /**
     * Ce à quoi sert l'ingrédient, à la fin du nom : ne change pas ce qu'on achète. Sauf « zum
     * Kochen », « zum Schmoren », « zum Braten »… qui, pour une viande, disent quel morceau prendre.
     */
    private val PURPOSE = Regex(
        "\\s+(?:" +
            "(?:zum|zur)\\s+(?!(?:Kochen|Schmoren|Braten|Kurzbraten|Grillen|Backen)\\b)\\S.*" +
            "|für\\s+(?:den|die|das|dem)\\s+.*" +
            "|pour\\s+(?:(?:le|la|les|un|une|des)\\s+|l['’]).*" +
            "|pour\\s+\\p{L}+(?:er|ir|re)(?:\\s.*)?" +
            "|for\\s+(?:the\\s+.*|\\p{L}+ing(?:\\s.*)?)" +
            "|to\\s+taste.*" +
            "|q\\.\\s?b\\.?|al\\s+gusto|a\\s+gosto|al\\s+gust|do\\s+smaku|за\\s+смаком" +
            ")$",
        RegexOption.IGNORE_CASE,
    )

    /** … mais l'huile ou le beurre « zum Braten » restent de l'huile et du beurre. */
    private val COOKING = Regex("\\s+(?:zum|zur)\\s+(?:Kochen|Schmoren|Braten|Kurzbraten|Grillen|Backen)\\b.*$", RegexOption.IGNORE_CASE)
    private val FAT = Regex("(?:öl|fett|butter|schmalz|margarine|wasser)$", RegexOption.IGNORE_CASE)

    /**
     * Moules, plaques et appareils (« Springform (26 cm Ø) », « 12er Muffinblech », « Food-Processor ») :
     * les recettes Lidl les donnent avec les ingrédients. Seulement ce qui ne s'achète pas pour un
     * plat ; le papier cuisson ou la ficelle restent sur la liste.
     */
    private val UTENSIL = Regex("(?:form|formen|blech|bleche|ausstecher|ausstechring|tortenring|processor|backrahmen|aufsatz)$", RegexOption.IGNORE_CASE)

    /** « sel et poivre », sans quantité : deux ingrédients. */
    private val AND = Regex("\\s+(?:und|et|and|&)\\s+", RegexOption.IGNORE_CASE)

    /** Adjectif allemand placé devant le nom (« schwarzer Pfeffer », « rote Zwiebeln »). */
    private val ADJECTIVE_END = Regex("(?:e|er|es|en|em)$")
    /** Un nom allemand : une majuscule puis des minuscules (pas « T55 »). */
    private val NOUN = Regex("^\\p{Lu}\\p{Ll}{2,}")

    /**
     * Terminaisons du pluriel tolérées entre deux noms (« oignon » / « oignons », « Zwiebel » /
     * « Zwiebeln ») : volontairement peu.
     */
    private val PLURALS = setOf("s", "n", "en", "e", "x", "es")
    /** En dessous, deux mots courts qui se ressemblent sont trop souvent différents (« Ei » / « Eis »). */
    private const val MIN_STEM = 3
    private const val LONG_PLURAL = "er"

    /**
     * Qualificatifs qui ne changent pas le produit à acheter : taille, température, maturité. Pas la
     * couleur, ni « séché », « moulu », « haché », « en boîte » : ce sont d'autres produits (« Ingwer »
     * et « Ingwer, gemahlen », « Tomaten » et « gehackte Tomaten »). Pas non plus les mots qui, collés
     * à un nom, font un autre produit (« fromage frais », « petits pois », « gros sel », « whole milk »).
     */
    private val NEUTRAL: Set<String> = listOf(
        "frisch", "klein", "groß", "mittelgroß", "jung", "reif", "kalt", "eiskalt", "warm", "lauwarm",
        "weich", "zimmerwarm", "zubereitet", "ganz", "küchenfertig", "neutral",
        "froid", "froide", "tiède", "ramolli",
        "cold", "lukewarm", "small", "large", "medium", "softened", "ripe",
        "freddo", "fredda", "tiepida", "fría", "tibia", "templada", "fria", "morna", "freda", "tèbia",
        "zimna", "letnia", "ciepła", "холодна", "тепла",
    ).map(::stem).toSet()

    /** Le poivre est partout, et « poivre » veut dire noir et moulu : ces deux mots ne le distinguent pas. */
    private val PEPPER = setOf("pfeffer", "poivre", "pepper", "pimienta", "pepe", "pimenta", "pieprz", "перець", "pebre")
    private val PEPPER_MARKS: Set<String> = listOf(
        "schwarz", "gemahlen", "noir", "moulu", "fraîchement", "black", "ground", "freshly", "negra", "molida", "nero", "macinato",
        "preta", "moída", "czarny", "mielony", "чорний", "мелений", "negre", "mòlt",
    ).map(::stem).toSet()

    /** L'eau du robinet reste de l'eau, chaude ou glacée (mais « chocolat chaud » n'est pas du chocolat). */
    private val WATER = setOf("wasser", "leitungswasser", "eau", "water", "acqua", "agua", "água", "aigua", "woda", "вода")
    private val WATER_MARKS: Set<String> = listOf(
        "heiß", "kochend", "hot", "boiling", "iced", "chaud", "chaude", "bouillante", "glacée", "caldo", "calda", "bollente",
        "caliente", "quente", "calenta", "gorąca", "гаряча",
    ).map(::stem).toSet()

    /** Surgelé ou en boîte, où que ce soit écrit (« Erbsen (TK) », « Tomaten, aus der Dose ») : un autre rayon. */
    private val FROZEN = setOf("tk", "tiefgekühlt", "tiefgefroren", "gefroren", "surgelé", "surgelée", "surgelés", "surgelées", "congelé", "congelés",
        "frozen", "congelado", "congelados", "congelada", "surgelato", "surgelati", "mrożony", "mrożone")
    private val CANNED = setOf("dose", "dosen", "konserve", "glas", "boîte", "conserve", "bocal", "can", "canned", "tin", "tinned", "jar",
        "lata", "bote", "scatola", "barattolo")
    private const val FROZEN_MARK = "tk"
    private const val CANNED_MARK = "dose"
    private val FLOUR_MARK = Regex("t\\d{2,4}")
    internal fun shelfMark(mark: String): Boolean = mark == FROZEN_MARK || mark == CANNED_MARK || FLOUR_MARK.matches(mark)
    /** « Mehl (Type 405) », « farine T55 », « farina tipo 00 » : la farine n'est pas la même. */
    private val FLOUR_TYPE = Regex("\\b(?:type?|tipo|t)\\s?(\\d{2,4})\\b", RegexOption.IGNORE_CASE)
    private val TOKEN = Regex("[^\\p{L}\\p{N}]+")
    /** Petits mots qui ne distinguent rien (« aus der Dose »). */
    private val FILLERS = setOf("aus", "der", "dem", "den", "die", "das", "im", "in", "vom", "von", "de", "du", "en", "au")

    /** Mots qu'on sait être des qualificatifs, où qu'ils soient placés autour du nom. */
    private val KNOWN: Set<String> = NEUTRAL + PEPPER_MARKS + WATER_MARKS

    internal fun norm(s: String): String = s.trim().lowercase(Locale.ROOT).replace(SPACES, " ")

    /** « schwarzer », « schwarze », « schwarz » → « schwarz » ; sert seulement à comparer. */
    internal fun stem(word: String): String {
        var w = word.lowercase(Locale.ROOT).trim('.', ';', ':')
        repeat(2) {
            w = when {
                w.length >= 5 && (w.endsWith("er") || w.endsWith("es") || w.endsWith("en") || w.endsWith("em")) -> w.dropLast(2)
                w.length >= 4 && w.endsWith("e") -> w.dropLast(1)
                else -> return w
            }
        }
        return w
    }

    /** Même mot, au pluriel près. */
    fun sameWord(a: String, b: String): Boolean {
        val x = norm(a)
        val y = norm(b)
        if (x == y) return true
        val (short, long) = if (x.length <= y.length) x to y else y to x
        if (!long.startsWith(short)) return false
        val ending = long.substring(short.length)
        // « Ei » et « Eier » : la seule terminaison admise après un mot de deux lettres (« Eis » reste à part).
        return if (ending == LONG_PLURAL) short.length >= 2 else short.length >= MIN_STEM && ending in PLURALS
    }

    private fun purposeless(s: String): String {
        val t = s.replace(PURPOSE, "")
        val cooking = COOKING.find(t) ?: return t
        val before = t.substring(0, cooking.range.first)
        return if (FAT.containsMatchIn(before.trim())) before else t
    }

    fun read(name: String): IngredientName {
        val written = name.replace(SPACES, " ").trim()
        // Tel qu'écrit, sans le but ; une parenthèse coupée en deux par le but s'en va avec lui.
        var shown = purposeless(written)
        if (shown.count { it == '(' } > shown.count { it == ')' }) shown = shown.substring(0, shown.lastIndexOf('('))
        shown = shown.trim().trimEnd(',').trim().ifEmpty { written }
        val clean = purposeless(written.replace(PARENS, " ").replace(SPACES, " ").trim()).trim().trimEnd(',').trim().ifEmpty { shown }

        val parts = clean.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val words = ArrayList(parts.firstOrNull().orEmpty().split(' ').filter { it.isNotEmpty() })
        val qualifiers = ArrayList<String>()
        for (p in parts.drop(1)) qualifiers += p.split(' ').filter { it.isNotEmpty() }
        // Devant le nom : un qualificatif connu, ou un adjectif allemand (minuscule, terminaison
        // d'adjectif, et un nom à majuscule plus loin).
        while (words.size > 1) {
            val w = words[0]
            val adjective = w[0].isLowerCase() && ADJECTIVE_END.containsMatchIn(w) && words.drop(1).any { NOUN.containsMatchIn(it) }
            if (stem(w) !in KNOWN && !adjective) break
            qualifiers += words.removeAt(0)
        }
        // Derrière le nom (« poivre noir moulu », « acqua fredda ») : seulement les qualificatifs connus.
        while (words.size > 1 && stem(words.last()) in KNOWN) qualifiers += words.removeAt(words.size - 1)
        val head = words.joinToString(" ").ifEmpty { clean }
        val key = norm(head)
        val usual = if (key in PEPPER) PEPPER_MARKS else if (key in WATER) WATER_MARKS else emptySet()
        val marks = HashSet<String>()
        for (q in qualifiers) for (word in q.lowercase(Locale.ROOT).split(TOKEN)) {
            val mark = stem(word)
            if (word.isNotEmpty() && word !in FILLERS && word !in FROZEN && word !in CANNED && mark !in NEUTRAL && mark !in usual) marks += mark
        }
        // Dans tout le nom, parenthèses comprises : surgelé, en boîte, type de farine.
        val tokens = written.lowercase(Locale.ROOT).split(TOKEN)
        if (tokens.any { it in FROZEN }) marks += FROZEN_MARK
        if (tokens.any { it in CANNED }) marks += CANNED_MARK
        FLOUR_TYPE.find(written)?.let { marks += "t" + it.groupValues[1] }
        val noun = words.firstOrNull { NOUN.containsMatchIn(it) }
        return IngredientName(shown, clean, head, marks, water = marks.isEmpty() && key in WATER, utensil = noun != null && UTENSIL.containsMatchIn(noun))
    }

    /** Le même produit à acheter. */
    fun same(a: IngredientName, b: IngredientName): Boolean = a.marks == b.marks && sameWord(a.head, b.head)

    fun same(a: String, b: String): Boolean = same(read(a), read(b))

    /**
     * Un nom sans quantité qui réunit deux ingrédients (« Salz und Pfeffer », « sel et poivre ») :
     * chacun aura sa ligne. Sinon, le nom tel quel.
     */
    fun several(name: String): List<String> {
        val clean = read(name).clean
        if (',' in clean) return listOf(name)
        val parts = clean.split(AND).map { it.trim() }
        return if (parts.size == 2 && parts.all { it.isNotEmpty() && it.count { c -> c == ' ' } < 2 }) parts else listOf(name)
    }
}
