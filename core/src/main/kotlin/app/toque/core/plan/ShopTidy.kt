package app.toque.core.plan

/** Une proposition de l'IA, vérifiée contre la liste : réunir les lignes [merge] à la ligne [keep]. */
class ShopProposal(val kind: ShoppingJoin, val keep: ShoppingItem, val merge: List<ShoppingItem>) {
    /** La ligne telle qu'elle serait une fois réunie, calculée par la liste elle-même. */
    fun result(list: ShoppingList): ShoppingItem? =
        list.join(keep.key, merge.map { it.key }, kind).items.firstOrNull { it.key == keep.key }
}

/**
 * La liste de courses rangée par l'IA. Seuls les noms des lignes à acheter partent, numérotés ; la
 * réponse ne porte que des numéros et des mots d'une liste fermée (rayon, sorte de regroupement) : aucun
 * texte de l'IA n'arrive sur la liste, et aucune quantité n'est calculée ailleurs que dans [ShoppingList].
 * Un regroupement n'est jamais appliqué d'office : il est proposé ([proposals]) et la personne choisit.
 */
object ShopTidy {
    /** Au-delà, la liste est trop longue pour une seule demande : les premières lignes seulement. */
    const val MAX_LINES = 150
    const val MAX_PROPOSALS = 20
    const val SAME = "same"
    const val PART = "part"

    class Group(val kind: String, val keep: Int, val merge: List<Int>)

    /** La réponse relue : le rayon de chaque numéro, et les groupes proposés. */
    class Answer(val sections: Map<Int, String>, val groups: List<Group>)

    /** Les lignes dont le nom part à l'IA : celles qui restent à acheter. Le numéro d'une ligne est sa place ici, à partir de 1. */
    fun lines(list: ShoppingList): List<ShoppingItem> = list.items.filter { !it.checked }.take(MAX_LINES)

    /** Ce qui part : le nom de chaque ligne, rien d'autre (ni quantité, ni titre de recette). */
    fun names(lines: List<ShoppingItem>): List<String> = lines.map { it.name }

    /** Le rayon de chaque produit envoyé, d'après la réponse ; un rayon inconnu est laissé de côté. */
    fun sections(sent: List<ShoppingItem>, answer: Answer): List<Pair<String, ShopSection>> =
        answer.sections.mapNotNull { (id, section) ->
            val line = sent.getOrNull(id - 1) ?: return@mapNotNull null
            ShopSection.of(section)?.let { line.name to it }
        }

    /**
     * Les regroupements proposés par [answer], réduits à ce qui tient encore sur [list] (elle a pu changer
     * depuis l'envoi de [sent]) : des lignes de recettes pas encore cochées et dont le nom n'a pas changé,
     * chacune dans une seule proposition. Écartés : ce que la personne a déjà refusé ([memory]), et un
     * « même produit » entre deux noms qui diffèrent par le rayon ([IngredientName.shelf] : surgelé, en
     * boîte, type de farine).
     */
    fun proposals(list: ShoppingList, sent: List<ShoppingItem>, answer: Answer, memory: ShopMemory): List<ShopProposal> {
        fun current(id: Int): ShoppingItem? {
            val was = sent.getOrNull(id - 1)?.takeIf { !it.own } ?: return null
            val now = list.items.firstOrNull { it.key == was.key } ?: return null
            return now.takeIf { !it.checked && !it.own && IngredientNames.norm(it.name) == IngredientNames.norm(was.name) }
        }
        val out = ArrayList<ShopProposal>()
        val used = HashSet<String>()
        for (g in answer.groups) {
            val kind = when (g.kind) {
                SAME -> ShoppingJoin.SAME
                PART -> ShoppingJoin.PART
                else -> continue
            }
            val keep = current(g.keep)?.takeIf { it.key !in used } ?: continue
            val shelf = IngredientNames.read(keep.name).shelf
            val merge = g.merge.distinct().mapNotNull { current(it) }.distinctBy { it.key }.filter { m ->
                m.key != keep.key && m.key !in used && !memory.refused(m.name, keep.name) &&
                    (kind != ShoppingJoin.SAME || IngredientNames.read(m.name).shelf == shelf)
            }
            if (merge.isEmpty()) continue
            used += keep.key
            used += merge.map { it.key }
            out += ShopProposal(kind, keep, merge)
            if (out.size == MAX_PROPOSALS) break
        }
        return out
    }
}
