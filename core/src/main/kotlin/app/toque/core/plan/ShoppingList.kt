package app.toque.core.plan

import app.toque.core.json.Json
import app.toque.core.json.bool
import app.toque.core.json.double
import app.toque.core.json.int
import app.toque.core.json.list
import app.toque.core.json.obj
import app.toque.core.json.str
import app.toque.core.recipes.Ingredient
import app.toque.core.recipes.Portions
import app.toque.core.recipes.QuantityLinks
import app.toque.core.recipes.Recipe
import java.util.Locale
import kotlin.math.ceil

enum class ShoppingKind {
    /** Poids, additionné en grammes. */
    MASS,
    /** Volume, additionné en millilitres. */
    VOLUME,
    /** Nombre (pièces, boîtes, cuillerées) : additionné à unité égale. */
    COUNT,
    /** Quantité qui n'est pas un nombre (« un peu »), ou absente : rien à additionner. */
    TEXT,
}

/**
 * Ce qu'une recette apporte à une ligne de la liste de courses, avec le nom tel que la recette
 * l'écrit. [ref] désigne l'ajout (un repas du planning, ou un ajout direct depuis la fiche).
 */
data class ShoppingSource(
    val ref: String,
    val recipeId: String,
    val title: String,
    val kind: ShoppingKind,
    /** [ShoppingKind.MASS] : grammes ; [ShoppingKind.VOLUME] : millilitres ; [ShoppingKind.COUNT] : le nombre ; sinon 0. */
    val amount: Double,
    val name: String,
    /**
     * [ShoppingKind.COUNT] : l'unité écrite (« c. à s. », « botte »), vide pour des pièces ;
     * [ShoppingKind.TEXT] : la quantité telle qu'écrite (« un peu »).
     */
    val unit: String = "",
)

/**
 * Une ligne de la liste de courses : un produit à acheter, avec tout ce que les recettes en
 * demandent ([sources]), ou une ligne saisie à la main ([text], sans sources).
 */
data class ShoppingItem(
    val key: String,
    val sources: List<ShoppingSource> = emptyList(),
    /** Ligne saisie à la main : son texte. */
    val text: String = "",
    val checked: Boolean = false,
) {
    /** Ligne saisie à la main. */
    val own: Boolean get() = sources.isEmpty()

    /**
     * Pièces à acheter (sans unité, ou « pièce », « Stück ») : on n'achète pas un demi-œuf, le total
     * est arrondi à l'entier au-dessus.
     */
    val pieces: Int get() = ceil(sources.filter { it.kind == ShoppingKind.COUNT && ShoppingList.piece(it.unit) }.sumOf { it.amount } - 1e-6).toInt()

    /**
     * Les quantités à acheter, un total par sorte d'unité : « 250 g », « 2 c. à s. », « 3 ». Ce qui ne
     * s'additionne pas reste côte à côte plutôt que de faire deux lignes du même produit.
     */
    val quantities: List<String>
        get() {
            val comma = Portions.separator("", "")
            val parts = ArrayList<String>()
            val mass = sources.filter { it.kind == ShoppingKind.MASS }.sumOf { it.amount }
            if (mass > 0) parts += metric(mass, "g", "kg", comma)
            val volume = sources.filter { it.kind == ShoppingKind.VOLUME }.sumOf { it.amount }
            if (volume > 0) parts += metric(volume, "ml", "l", comma)
            // Cuillerées, pincées, bottes : un total par unité, au pluriel près (« Prise » / « Prisen », « TL » / « Tl »).
            val measures = ArrayList<MutableList<ShoppingSource>>()
            for (s in sources) {
                if (s.kind != ShoppingKind.COUNT || ShoppingList.piece(s.unit)) continue
                val group = measures.firstOrNull { ShoppingList.sameUnit(it[0].unit, s.unit) }
                if (group != null) group += s else measures += mutableListOf(s)
            }
            for (g in measures) {
                val total = g.sumOf { it.amount }
                parts += Portions.glyphs(total, comma) + " " + agreed(g.map { it.unit }, total)
            }
            if (pieces > 0) parts += pieces.toString()
            for (s in sources) if (s.kind == ShoppingKind.TEXT && s.unit.isNotBlank() && s.unit.trim() !in parts) parts += s.unit.trim()
            return parts
        }

    val quantity: String get() = quantities.joinToString(" + ")

    /**
     * Le nom à lire. Toutes les recettes l'écrivent pareil : tel quel. Sinon, le produit seul quand
     * rien ne le distingue (« Pfeffer » pour « Pfeffer, schwarz, gemahlen » et « schwarzer Pfeffer »),
     * ou la façon la plus courte de l'écrire (« Zwiebeln, rot »), au pluriel pour plusieurs.
     * La liste n'accorde pas les mots : un seul nom écrit au pluriel le reste (« 1 Eier »).
     */
    val name: String
        get() {
            if (own) return text
            val reads = sources.map { IngredientNames.read(it.name) }
            val written = reads.map { it.shown }
            if (written.all { IngredientNames.norm(it) == IngredientNames.norm(written[0]) }) return written[0]
            // « oignon » pour un, « oignons » pour plusieurs ou pour un poids.
            val several = pieces > 1 || (pieces == 0 && sources.any { it.kind != ShoppingKind.TEXT })
            val heads = reads.map { it.head }
            val head = (if (several) heads.maxByOrNull { it.length } else heads.minByOrNull { it.length })!!
            if (reads[0].marks.isEmpty()) return head
            return written.filterIndexed { i, _ -> IngredientNames.norm(heads[i]) == IngredientNames.norm(head) }.minByOrNull { it.length }!!
        }

    /** La ligne en clair : « 3 oignons », « 800 g potimarron », « 2 c. à c. + 1 pincée sel », « Essuie-tout ». */
    val line: String get() = listOf(quantity, name).filter { it.isNotBlank() }.joinToString(" ")

    /** Les recettes qui demandent cet ingrédient, chacune une fois. */
    val titles: List<String> get() = sources.map { it.title }.filter { it.isNotBlank() }.distinct()

    private fun agreed(written: List<String>, total: Double): String {
        val forms = written.filter { it.isNotBlank() }
        if (forms.isEmpty()) return ""
        return if (total > 1.0) forms.maxByOrNull { it.length }!! else forms.minByOrNull { it.length }!!
    }

    private fun metric(v: Double, small: String, big: String, comma: Boolean): String =
        if (v >= 1000) Portions.decimal(v / 1000, comma) + " " + big else Portions.decimal(v, comma) + " " + small
}

/**
 * Liste de courses du robot : les ingrédients des recettes ajoutées, une ligne par produit à
 * acheter (voir [IngredientNames]), plus des lignes saisies à la main. L'eau du robinet et les
 * moules n'y viennent pas. Valeur immuable : chaque opération rend une nouvelle liste.
 *
 * Une ligne cochée n'absorbe plus rien : ce qui est déjà acheté reste tel quel, et un nouvel ajout
 * du même ingrédient fait une ligne à part.
 */
data class ShoppingList(
    val items: List<ShoppingItem> = emptyList(),
    /** Ajouts déjà faits ([ShoppingSource.ref]), pour ne pas reprendre deux fois le même repas du planning. */
    val refs: List<String> = emptyList(),
    val next: Int = 1,
) {
    val isEmpty: Boolean get() = items.isEmpty()
    /** Lignes encore à acheter. */
    val open: Int get() = items.count { !it.checked }
    /** Les lignes à acheter d'abord, les cochées à la fin. */
    val shown: List<ShoppingItem> get() = items.filter { !it.checked } + items.filter { it.checked }

    fun has(ref: String): Boolean = ref in refs

    /** Recettes présentes dans la liste (identifiant → titre), dans l'ordre d'arrivée. */
    fun recipes(): List<Pair<String, String>> {
        val seen = LinkedHashMap<String, String>()
        for (i in items) for (s in i.sources) if (s.recipeId !in seen) seen[s.recipeId] = s.title
        return seen.map { it.key to it.value }
    }

    /**
     * Les ingrédients de [recipe] (déjà mise au nombre de personnes voulu), sous la référence [ref].
     * Rend la même liste si cet ajout a déjà été fait ou si la recette n'apporte rien à acheter.
     */
    fun add(recipe: Recipe, ref: String): ShoppingList {
        if (has(ref)) return this
        val incoming = recipe.allIngredients.flatMap { sources(it, recipe, ref) }
        if (incoming.isEmpty()) return this
        val (out, n) = place(items, incoming, next)
        return ShoppingList(out, (refs + ref).takeLast(MAX_REFS), n)
    }

    /** Retire tout ce que la recette [recipeId] apportait ; elle pourra être reprise depuis le planning. */
    fun removeRecipe(recipeId: String): ShoppingList {
        val gone = items.flatMap { it.sources }.filter { it.recipeId == recipeId }.map { it.ref }.toSet()
        if (gone.isEmpty()) return this
        val kept = items.mapNotNull { i ->
            if (i.own) return@mapNotNull i
            val s = i.sources.filter { it.recipeId != recipeId }
            if (s.isEmpty()) null else if (s.size == i.sources.size) i else i.copy(sources = s)
        }
        return copy(items = kept, refs = refs - gone)
    }

    fun toggle(key: String): ShoppingList = copy(items = items.map { if (it.key == key) it.copy(checked = !it.checked) else it })

    /** Ligne saisie à la main ; vide, ou déjà présente et pas encore cochée : rien ne change. */
    fun addOwn(text: String): ShoppingList {
        val t = clean(text)
        if (t.isEmpty()) return this
        if (items.any { it.own && !it.checked && norm(it.text) == norm(t) }) return this
        return copy(items = items + ShoppingItem("i$next", text = t), next = next + 1)
    }

    /** Enlève les lignes cochées (les courses sont faites). */
    fun clearChecked(): ShoppingList = if (items.none { it.checked }) this else copy(items = items.filter { !it.checked })

    /** Ce qui reste à acheter, une ligne par article. */
    fun text(): String = items.filter { !it.checked }.joinToString("\n") { it.line }

    /**
     * [text] en morceaux d'au plus [maxBytes] octets (UTF-8), coupés entre deux lignes : un code QR
     * trop dense ne se lit plus sur l'écran du robot.
     */
    fun pages(maxBytes: Int): List<String> {
        val pages = ArrayList<String>()
        val sb = StringBuilder()
        var size = 0
        for (line in items.filter { !it.checked }.map { it.line }) {
            val bytes = line.toByteArray(Charsets.UTF_8).size + 1
            if (size > 0 && size + bytes > maxBytes) {
                pages += sb.toString()
                sb.setLength(0)
                size = 0
            }
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(line)
            size += bytes
        }
        if (sb.isNotEmpty()) pages += sb.toString()
        return pages
    }

    /**
     * Les [pages] telles que les codes QR les portent : chacune sauf la dernière finit par un saut de
     * ligne, pour que les textes de plusieurs codes, collés l'un après l'autre dans une note du
     * téléphone, redonnent [text], un article par ligne.
     */
    fun codes(maxBytes: Int): List<String> {
        val pages = pages(maxBytes)
        return pages.mapIndexed { i, page -> if (i < pages.size - 1) page + "\n" else page }
    }

    /**
     * Les lignes pas encore cochées, refaites avec les règles d'aujourd'hui : pour une liste
     * enregistrée par une version qui regroupait moins.
     */
    internal fun regrouped(): ShoppingList {
        var out = emptyList<ShoppingItem>()
        var n = next
        for (item in items) {
            if (item.own || item.checked) {
                out = out + item
                continue
            }
            val incoming = item.sources.flatMap { s ->
                if (s.kind == ShoppingKind.TEXT) IngredientNames.several(s.name).map { s.copy(name = it) } else listOf(s)
            }.filter { IngredientNames.read(it.name).bought }
            // La ligne garde sa clé si elle reste une ligne.
            val placed = place(out, incoming, n, item.key)
            out = placed.first
            n = placed.second
        }
        return copy(items = out, next = n)
    }

    companion object {
        const val MAX_REFS = 200
        const val MAX_OWN = 60

        /** « pièce », « Stück » : la même chose que pas d'unité du tout. */
        private val PIECES = setOf("stück", "stk", "st", "pièce", "pièces", "piece", "pieces", "pc", "pcs", "pezzo", "pezzi", "pz",
            "unidad", "unidades", "unidade", "sztuka", "sztuki", "szt", "шт")
        private val PARENS = Regex("\\([^)]*\\)?")

        fun clean(text: String): String = text.replace(Regex("\\s+"), " ").trim().take(MAX_OWN).trim()

        internal fun norm(s: String): String = IngredientNames.norm(s)

        /** Même mot, au pluriel près. */
        fun sameWord(a: String, b: String): Boolean = IngredientNames.sameWord(a, b)

        private fun unitKey(unit: String): String = norm(unit.replace(PARENS, " ")).trimEnd('.')

        internal fun piece(unit: String): Boolean = unitKey(unit).let { it.isEmpty() || it in PIECES }

        internal fun sameUnit(a: String, b: String): Boolean = sameWord(unitKey(a), unitKey(b))

        /** Ce qu'un ingrédient apporte : rien (de l'eau, un moule), une source, ou deux (« sel et poivre » sans quantité). */
        private fun sources(i: Ingredient, recipe: Recipe, ref: String): List<ShoppingSource> {
            val name = i.name.trim()
            if (name.isEmpty()) return emptyList()
            val unit = i.unit.trim()
            val q = QuantityLinks.parse(i.qty)?.takeIf { it > 0 }
            if (q == null) {
                val written = listOf(i.qty.trim(), unit).filter { it.isNotEmpty() }.joinToString(" ")
                return IngredientNames.several(name).filter { IngredientNames.read(it).bought }
                    .map { ShoppingSource(ref, recipe.id, recipe.title, ShoppingKind.TEXT, 0.0, it, written) }
            }
            if (!IngredientNames.read(name).bought) return emptyList()
            val metric = unit.lowercase(Locale.ROOT)
            val f = Portions.METRIC[metric]
            return listOf(when {
                f == null -> ShoppingSource(ref, recipe.id, recipe.title, ShoppingKind.COUNT, q, name, unit)
                metric.endsWith("g") -> ShoppingSource(ref, recipe.id, recipe.title, ShoppingKind.MASS, q * f, name)
                else -> ShoppingSource(ref, recipe.id, recipe.title, ShoppingKind.VOLUME, q * f, name)
            })
        }

        /**
         * Range [incoming] dans [items] : avec la ligne pas encore cochée du même produit s'il y en a
         * une, sinon sur une nouvelle ligne (la première sous la clé [firstKey] s'il y en a une). Rend
         * les lignes et la prochaine clé libre.
         */
        private fun place(items: List<ShoppingItem>, incoming: List<ShoppingSource>, next: Int, firstKey: String? = null): Pair<List<ShoppingItem>, Int> {
            val out = ArrayList(items)
            var n = next
            var key = firstKey
            val reads = HashMap<String, IngredientName>()
            fun read(name: String) = reads.getOrPut(name) { IngredientNames.read(name) }
            for (src in incoming) {
                val r = read(src.name)
                val at = out.indexOfFirst { item -> !item.checked && item.sources.any { IngredientNames.same(read(it.name), r) } }
                if (at >= 0) out[at] = out[at].copy(sources = out[at].sources + src)
                else {
                    out += ShoppingItem(key ?: "i${n++}", listOf(src))
                    key = null
                }
            }
            return out to n
        }
    }
}

object ShoppingListCodec {
    private const val VERSION = 2

    fun encode(l: ShoppingList): String = Json.write(mapOf(
        "v" to VERSION,
        "next" to l.next,
        "refs" to l.refs,
        "items" to l.items.map { i ->
            mapOf(
                "k" to i.key,
                "text" to i.text,
                "checked" to i.checked,
                "src" to i.sources.map { s ->
                    mapOf("ref" to s.ref, "id" to s.recipeId, "title" to s.title, "kind" to s.kind.name, "amount" to s.amount, "name" to s.name, "unit" to s.unit)
                },
            )
        },
    ))

    /**
     * Texte illisible ou vide : liste vide. Une liste de la première version (une sorte de quantité
     * par ligne, donc plusieurs lignes pour un même produit) est regroupée au passage.
     */
    fun decode(text: String): ShoppingList {
        val m = try {
            Json.parse(text).obj()
        } catch (_: Exception) {
            return ShoppingList()
        }
        val old = (m.int("v") ?: 1) < VERSION
        val items = m["items"].list().mapNotNull { raw ->
            val o = raw.obj()
            val key = o.str("k")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            // Première version : la sorte était celle de la ligne, et la quantité écrite était son texte.
            val lineKind = o.str("kind")
            val own = if (old) lineKind == "OWN" else o["src"].list().isEmpty()
            val sources = if (own) emptyList() else o["src"].list().mapNotNull { s ->
                val so = s.obj()
                val name = so.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val kind = ShoppingKind.values().firstOrNull { it.name == (so.str("kind") ?: lineKind) } ?: return@mapNotNull null
                val unit = if (old && kind == ShoppingKind.TEXT) listOf(o.str("text").orEmpty().trim(), so.str("unit").orEmpty().trim()).filter { it.isNotEmpty() }.joinToString(" ")
                    else so.str("unit").orEmpty()
                ShoppingSource(so.str("ref").orEmpty(), so.str("id").orEmpty(), so.str("title").orEmpty(), kind, so.double("amount") ?: 0.0, name, unit)
            }
            val ownText = if (own) o.str("text").orEmpty() else ""
            if (sources.isEmpty() && ownText.isBlank()) return@mapNotNull null
            ShoppingItem(key, sources, ownText, o.bool("checked") ?: false)
        }
        val next = maxOf(m.int("next") ?: 1, 1 + (items.mapNotNull { it.key.removePrefix("i").toIntOrNull() }.maxOrNull() ?: 0))
        val list = ShoppingList(items, m["refs"].list().filterIsInstance<String>(), next)
        return if (old) list.regrouped() else list
    }
}
