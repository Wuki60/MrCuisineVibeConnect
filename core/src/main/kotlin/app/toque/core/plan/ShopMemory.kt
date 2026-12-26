package app.toque.core.plan

import app.toque.core.i18n.tr
import app.toque.core.json.Json
import app.toque.core.json.list
import app.toque.core.json.obj
import app.toque.core.json.str

/** Rayon d'un magasin où trouver un article de la liste de courses, dans l'ordre d'un tour de magasin. */
enum class ShopSection(val id: String) {
    PRODUCE("produce"),
    BAKERY("bakery"),
    MEAT("meat_fish"),
    CHILLED("chilled"),
    FROZEN("frozen"),
    PANTRY("pantry"),
    SPICES("spices"),
    DRINKS("drinks"),
    OTHER("other");

    val label: String
        get() = when (this) {
            PRODUCE -> tr("Fruits et légumes")
            BAKERY -> tr("Pain et boulangerie")
            MEAT -> tr("Viande, charcuterie et poisson")
            CHILLED -> tr("Rayon frais")
            FROZEN -> tr("Surgelés")
            PANTRY -> tr("Épicerie et conserves")
            SPICES -> tr("Épices, huiles et sauces")
            DRINKS -> tr("Boissons")
            OTHER -> tr("Autres articles")
        }

    companion object {
        fun of(id: String?): ShopSection? = values().firstOrNull { it.id == id }
    }
}

/**
 * Deux produits de la liste de courses dont on sait quoi faire : [from] se réunit à [into]
 * ([ShoppingJoin.SAME] ou [ShoppingJoin.PART]), ou reste à part ([ShoppingJoin.NONE] : proposition
 * refusée, à ne plus faire). Les noms sont ceux des lignes au moment de la décision.
 */
data class ShopLink(val from: String, val into: String, val kind: ShoppingJoin)

/**
 * Ce que le robot a retenu de la liste de courses rangée par l'IA : le rayon de chaque produit vu, et
 * les regroupements que la personne a acceptés ou refusés. Sert aux listes suivantes sans nouvelle
 * demande. Les produits se retrouvent par les règles de [IngredientNames] (« Möhre » et « Möhren, groß »
 * sont le même). Valeur immuable ; rien d'autre que des noms de produits n'y est gardé.
 */
class ShopMemory(
    val sections: List<Pair<String, ShopSection>> = emptyList(),
    val links: List<ShopLink> = emptyList(),
) {
    val isEmpty: Boolean get() = sections.isEmpty() && links.isEmpty()
    /** Regroupements acceptés. */
    val joins: Int get() = links.count { it.kind != ShoppingJoin.NONE }

    private class Entry(val read: IngredientName, val section: ShopSection)

    /** Les rayons connus, rangés par les deux premières lettres du produit : deux noms du même produit commencent pareil. */
    private val index: Map<String, List<Entry>> by lazy {
        sections.map { Entry(IngredientNames.read(it.first), it.second) }.groupBy { bucket(it.read) }
    }

    /** Le rayon du produit [name], s'il a déjà été vu. */
    fun section(name: String): ShopSection? {
        if (sections.isEmpty()) return null
        val r = IngredientNames.read(name)
        return index[bucket(r)]?.lastOrNull { IngredientNames.same(it.read, r) }?.section
    }

    /** Ce qu'on sait faire du produit [name] quand il est sur une ligne à lui. */
    fun linksFrom(name: String): List<ShopLink> = links.filter { matches(it.from, name) }

    /** La personne a refusé de réunir ces deux produits, dans un sens ou dans l'autre. */
    fun refused(a: String, b: String): Boolean = links.any { it.kind == ShoppingJoin.NONE && between(it, a, b) }

    /** Retient le rayon de chaque produit de [found] ; un produit déjà connu change de rayon. */
    fun withSections(found: List<Pair<String, ShopSection>>): ShopMemory {
        if (found.isEmpty()) return this
        val out = ArrayList(sections)
        for ((name, section) in found) {
            if (name.isBlank()) continue
            val at = out.indexOfFirst { matches(it.first, name) }
            if (at >= 0) out[at] = out[at].first to section else out += name.trim() to section
        }
        return ShopMemory(out.takeLast(MAX_SECTIONS), links)
    }

    /** Retient ce qu'on fait de [from] et [into] ; une décision plus ancienne sur ces deux produits est remplacée. */
    fun withLink(from: String, into: String, kind: ShoppingJoin): ShopMemory {
        if (from.isBlank() || into.isBlank() || matches(from, into)) return this
        val link = ShopLink(from.trim(), into.trim(), kind)
        return ShopMemory(sections, (links.filter { !between(it, from, into) } + link).takeLast(MAX_LINKS))
    }

    private fun between(l: ShopLink, a: String, b: String) = (matches(l.from, a) && matches(l.into, b)) || (matches(l.from, b) && matches(l.into, a))

    companion object {
        val EMPTY = ShopMemory()
        const val MAX_SECTIONS = 800
        const val MAX_LINKS = 300

        private fun bucket(r: IngredientName): String = IngredientNames.norm(r.head).take(2)

        /** Le même produit, selon les règles de la liste. */
        fun matches(a: String, b: String): Boolean = IngredientNames.same(a, b)
    }
}

object ShopMemoryCodec {
    private const val VERSION = 1

    fun encode(m: ShopMemory): String = Json.write(mapOf(
        "v" to VERSION,
        "sections" to m.sections.map { mapOf("name" to it.first, "section" to it.second.id) },
        "links" to m.links.map { mapOf("from" to it.from, "into" to it.into, "kind" to it.kind.name) },
    ))

    /** Texte illisible ou vide : rien de retenu. Une entrée incomplète ou d'un rayon inconnu est laissée de côté. */
    fun decode(text: String): ShopMemory {
        val m = try {
            Json.parse(text).obj()
        } catch (_: Exception) {
            return ShopMemory.EMPTY
        }
        val sections = m["sections"].list().mapNotNull { raw ->
            val o = raw.obj()
            val name = o.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val section = ShopSection.of(o.str("section")) ?: return@mapNotNull null
            name to section
        }
        val links = m["links"].list().mapNotNull { raw ->
            val o = raw.obj()
            val from = o.str("from")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val into = o.str("into")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val kind = ShoppingJoin.values().firstOrNull { it.name == o.str("kind") } ?: return@mapNotNull null
            ShopLink(from, into, kind)
        }
        return ShopMemory(sections.takeLast(ShopMemory.MAX_SECTIONS), links.takeLast(ShopMemory.MAX_LINKS))
    }
}
