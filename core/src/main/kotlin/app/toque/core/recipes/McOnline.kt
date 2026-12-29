package app.toque.core.recipes

import app.toque.core.i18n.tr
import app.toque.core.json.Json
import app.toque.core.json.bool
import app.toque.core.json.double
import app.toque.core.json.int
import app.toque.core.json.list
import app.toque.core.json.obj
import app.toque.core.json.str
import app.toque.core.machine.Accessory
import java.util.Locale

/**
 * Recettes publiées sur monsieur-cuisine.com, lues directement par l'API publique du site
 * (sans compte, sans l'appli d'origine) puis converties au modèle de Toque.
 *
 * Le catalogue officiel du Connect (« MC2.0 ») peut être complété par les recettes compatibles
 * du Smart (« MC3.0 », voir [app.toque.core.robot.RobotProfile.lidlDevice]). Chaque étape porte son réglage
 * machine (mode « customized », balance, turbo, vapeur, rissoler, pétrir ; sur le Smart aussi
 * mixer, smoothie, sous-vide, mijoter, fermenter).
 */
object McOnline {
    const val API = "https://mc-api.tecpal.com"
    /** Monsieur Cuisine connect. */
    const val DEVICE = "MC2.0"
    const val PAGE_SIZE = 100
    /** Version de la lecture des fiches : à augmenter quand elle change, pour que la synchro les relise toutes. */
    const val PARSER = 5
    /**
     * Version des règles qui excluent une recette du supplément Smart ([app.toque.core.robot.RecipeCompat],
     * [app.toque.core.recipes.StepMachine.violations], lecture stricte des étapes) : à augmenter quand
     * elles changent, pour que les fiches exclues soient réexaminées sans relire tout le catalogue.
     */
    const val SMART_RULES = 1
    /** Préfixe des identifiants Toque des recettes du site (« mc- » : celles de l'appli d'origine). */
    const val ID_PREFIX = "web-"

    /** En-têtes attendus par l'API ; « device-type: web » fait renvoyer le nom des ingrédients. */
    fun headers(language: String): Map<String, String> =
        linkedMapOf("Accept" to "application/json", "Accept-Language" to language, "device-type" to "web")

    /** Sans filtre de source, le site fournit les recettes officielles et celles de ses membres. */
    fun listUrl(page: Int, device: String = DEVICE, includeMembers: Boolean = false): String =
        "$API/api/v2/recipes/page/$page/size/$PAGE_SIZE?filters%5BdeviceTypes%5D%5B%5D=$device" +
            if (includeMembers) "" else "&filters%5Bsource%5D%5B%5D=official"

    /**
     * Clé de l'index de synchro : changer de langue ou de robot relit toutes les fiches. Pour le
     * Connect, la langue seule comme avant (pas de resynchronisation complète à la mise à jour).
     */
    fun indexKey(language: String, device: String): String = if (device == DEVICE) language else "$language|$device"

    /** Robots indiqués par le site pour une recette (liste « deviceTypes », ou « deviceType » seul). */
    fun devicesOf(r: Map<String, Any?>): List<String> {
        val list = r["deviceTypes"].list().mapNotNull { (it as? String)?.trim()?.takeIf { d -> d.isNotEmpty() } }
        return list.ifEmpty { listOfNotNull(r.str("deviceType")?.trim()?.takeIf { it.isNotEmpty() }) }
    }

    fun recipeUrl(apiId: Long): String = "$API/api/v2/recipes/$apiId"

    fun toqueId(apiId: Long): String = ID_PREFIX + apiId

    /** Unité de portion qui compte des personnes, dans les langues du site. */
    fun isPeople(unit: String): Boolean {
        val u = TextNorm.normalize(unit)
        return u.isEmpty() || PEOPLE.any { u.startsWith(it) }
    }

    private val PEOPLE = listOf("portion", "pers", "serving", "people", "porzion", "racion", "porcion", "comensal",
        "pessoa", "porco", "porti", "dose", "osob", "porcj", "porce", "porci", "adag")

    /**
     * Langues dont les recettes peuvent compléter celles de la langue de l'interface, de la plus
     * lisible à la moins lisible pour la plupart des gens. Chaque recette n'est prise qu'une fois
     * (même [Entry.translationId]), dans la première de ces langues qui l'a.
     */
    val OTHER_LANGUAGES = listOf("en-US", "fr-FR", "de-DE", "es-ES", "it-IT", "nl-NL", "pt-PT", "pl-PL")

    /**
     * Entrées des autres langues à ajouter : celles dont aucune traduction n'est déjà dans
     * [own] ni dans une langue précédente de [others] (dans l'ordre de [OTHER_LANGUAGES]).
     */
    fun missingTranslations(own: List<Entry>, others: List<List<Entry>>): List<Entry> {
        val seen = HashSet<Long>()
        for (e in own) seen += e.translationIds
        val out = ArrayList<Entry>()
        for (list in others) {
            val added = HashSet<Long>()
            for (e in list) {
                // Sans identifiant de traduction, on ne peut pas savoir si elle existe déjà : on s'abstient.
                // Une recette Connect connaît aussi l'identifiant de sa version Smart (et inversement).
                val tids = e.translationIds
                if (e.translationId <= 0 || tids.any { it in seen || it in added }) continue
                added += tids
                out += e
            }
            seen += added
        }
        return out
    }

    /**
     * Langues proposées pour le catalogue Lidl (le site n'a pas de catalan).
     * Valeur « auto » : dérivée de la langue de l'interface via [languageFor].
     */
    val RECIPE_LANGUAGES = listOf(
        "auto",
        "es-ES",
        "fr-FR",
        "en-US",
        "de-DE",
        "it-IT",
        "pt-PT",
        "nl-NL",
        "pl-PL",
        "cs-CZ",
    )

    /** Langue des recettes d'après celle de l'interface (le français par défaut). */
    fun languageFor(uiCode: String): String = when (uiCode.substringBefore('-').lowercase()) {
        "fr" -> "fr-FR"
        "de" -> "de-DE"
        "it" -> "it-IT"
        "es" -> "es-ES"
        // Pas de recettes en catalan sur monsieur-cuisine.com : on prend l'espagnol.
        "ca" -> "es-ES"
        "nl" -> "nl-NL"
        "pl" -> "pl-PL"
        "cs" -> "cs-CZ"
        "pt" -> "pt-PT"
        "en" -> "en-US"
        else -> "fr-FR"
    }

    /** Langue effective du catalogue : réglage manuel, ou [languageFor] si « auto ». */
    fun recipeLanguage(uiCode: String, setting: String?): String {
        val s = setting?.trim().orEmpty()
        if (s.isNotEmpty() && s != "auto" && s in RECIPE_LANGUAGES) return s
        return languageFor(uiCode)
    }

    /**
     * Langue du catalogue Lidl à figer au démarrage, ou null. Une langue d'interface ajoutée par une mise à jour
     * (l'italien, le portugais…) change la langue « automatique » des recettes d'un robot dont l'interface suit le
     * système : sans cette règle, la synchro suivante remplacerait son catalogue (et les favoris posés dessus) par
     * celui de la nouvelle langue, sans prévenir. On garde la langue du catalogue déjà téléchargé ; la personne la
     * change dans les Réglages (« Langue des recettes »). Pas concernés : interface choisie à la main ([uiSetting]),
     * langue des recettes choisie à la main ([recipeSetting]), robot encore sans catalogue ([hasRecipes]).
     * [indexLanguage] : la langue de l'index des recettes en ligne (« fr-FR », ou « fr-FR|appareil »).
     */
    fun keptCatalogueLanguage(uiSetting: String?, uiCode: String, recipeSetting: String?, indexLanguage: String, hasRecipes: Boolean): String? {
        if (!uiSetting.isNullOrBlank() && uiSetting != "auto") return null
        if (!recipeSetting.isNullOrBlank() && recipeSetting.trim() != "auto") return null
        if (!hasRecipes) return null
        val stored = indexLanguage.substringBefore('|')
        if (stored == "auto" || stored !in RECIPE_LANGUAGES) return null
        return stored.takeIf { it != languageFor(uiCode) }
    }

    data class Entry(
        val apiId: Long,
        val updated: String,
        val name: String,
        val author: String = "",
        val rating: Double = 0.0,
        val ratingCount: Int = 0,
        /** Même valeur pour toutes les traductions d'une recette (0 : inconnue). */
        val translationId: Long = 0,
        /** Langue de la fiche (« de-DE »). */
        val language: String = "",
        val smartSupplement: Boolean = false,
        val member: Boolean = false,
        /**
         * Identifiant de traduction de l'autre version (Smart) du même plat, écartée comme doublon
         * par [withSmartRecipes] (0 : aucune). Hors de [stamp] : l'index n'en dépend pas.
         */
        val alsoTranslationId: Long = 0,
    ) {
        // Si une fiche passe d'un catalogue à l'autre, la relire même à date inchangée.
        val revision: String get() = if (smartSupplement) SMART + updated else updated
        // Avec la version des règles : une fiche exclue est réexaminée quand elles changent.
        val excludedStamp: String get() = "$EXCLUDED$SMART_RULES:$revision"
        /** Identifiants de traduction connus de cette fiche (les deux versions d'un même plat). */
        val translationIds: List<Long> get() = listOf(translationId, alsoTranslationId).filter { it > 0 }.distinct()

        /** Empreinte enregistrée dans l'index de synchro : fiche modifiée, ou seulement sa note. */
        // Les anciennes fiches de membres portaient la source IMPORTED. Changer leur empreinte
        // sans changer la révision permet de corriger la source sans les télécharger à nouveau.
        val stamp: String get() = "$revision|${ratingText(rating)}|$ratingCount|$author" + if (member) "|member" else ""
    }

    /**
     * Pour une même langue, Lidl publie souvent deux versions avec des identifiants de fiche
     * ET de traduction différents. Conserver le catalogue Connect et ne compléter que les titres
     * manquants. Un titre vide ou un identifiant de traduction absent ne permet pas de conclure.
     * Seules les recettes officielles écartent un doublon : une recette de membre ne masque pas
     * une recette officielle du même nom. La version écartée laisse son identifiant de traduction
     * à celle qui est gardée ([Entry.alsoTranslationId]), pour [missingTranslations].
     */
    fun withSmartRecipes(connect: List<Entry>, smart: List<Entry>): List<Entry> {
        val ids = HashSet<Long>()
        val byTranslation = HashMap<Long, Int>()
        val byTitle = HashMap<String, Int>()
        val merged = ArrayList<Entry>()
        fun add(e: Entry, supplement: Boolean) {
            if (!ids.add(e.apiId)) return
            val title = TextNorm.normalize(e.name)
            if (supplement) {
                val twin = (if (e.translationId > 0) byTranslation[e.translationId] else null)
                    ?: (if (title.isNotEmpty()) byTitle[title] else null)
                if (twin != null) {
                    val kept = merged[twin]
                    if (kept.alsoTranslationId <= 0 && e.translationId > 0 && e.translationId != kept.translationId)
                        merged[twin] = kept.copy(alsoTranslationId = e.translationId)
                    return
                }
            }
            if (!e.member) {
                // getOrPut, not putIfAbsent: HashMap.putIfAbsent does not exist on Android 6 (API 23).
                if (e.translationId > 0) byTranslation.getOrPut(e.translationId) { merged.size }
                if (title.isNotEmpty()) byTitle.getOrPut(title) { merged.size }
            }
            merged += if (supplement) e.copy(smartSupplement = true) else e
        }
        for (e in connect) add(e, false)
        for (e in smart) add(e, true)
        return merged
    }

    private const val EXCLUDED = "excluded:"
    private const val SMART = "smart:"
    fun excluded(stamp: String?): Boolean = stamp?.startsWith(EXCLUDED) == true
    /** Empreinte d'une fiche du supplément Smart (gardée ou exclue). */
    fun smartStamp(stamp: String?): Boolean = stamp != null && (stamp.startsWith(SMART) || excluded(stamp))

    /** Date de mise à jour d'une empreinte d'index (les anciens index n'ont que la date). */
    fun updatedOf(stamp: String?): String? = stamp?.substringBefore('|')

    private fun ratingText(r: Double): String = String.format(java.util.Locale.US, "%.2f", r)

    class Page(val total: Int, val totalPages: Int, val entries: List<Entry>)

    private fun Any?.long(): Long? = when (this) {
        is Number -> toLong()
        is String -> trim().toLongOrNull()
        else -> null
    }

    /** Une page de la liste des recettes (résumés : identifiant, date de mise à jour, nom). */
    fun parsePage(json: String): Page {
        val d = Json.parse(json).obj()["data"].obj()
        val entries = d["recipes"].list().mapNotNull { any ->
            val r = any.obj()
            val id = r["id"].long() ?: return@mapNotNull null
            Entry(
                id, r.str("lastUpdated").orEmpty(), r.str("name")?.trim().orEmpty(),
                author = r["author"].obj().str("name")?.trim().orEmpty(),
                rating = (r.double("rating") ?: 0.0).coerceIn(0.0, 5.0),
                ratingCount = (r.int("totalRating") ?: 0).coerceAtLeast(0),
                member = r.str("source") == "member",
                translationId = r["translationId"].long() ?: 0,
                language = r.str("language")?.trim().orEmpty(),
            )
        }
        return Page(d.int("total") ?: entries.size, d.int("totalPage") ?: 1, entries)
    }

    /**
     * Fiche complète (réponse de [recipeUrl]) convertie en recette Toque ; null si inutilisable.
     * [categoryNames] : catégories de la langue des recettes (voir [McCategories]), pour nommer
     * celles d'une fiche prise dans une autre langue.
     * [smartSupplement] refuse les programmes inconnus et les réglages qui exigeraient un arrondi.
     */
    fun parseRecipe(json: String, categoryNames: Map<Long, String> = emptyMap(), smartSupplement: Boolean = false): Recipe? {
        val r = Json.parse(json).obj()["data"].obj()["recipe"].obj()
        val apiId = r["id"].long() ?: return null
        val title = r.str("name")?.trim().orEmpty()
        if (title.isEmpty()) return null

        val sizes = r["servingSizes"].list().map { it.obj() }
        val defaultSize = r.int("defaultServingSizeId")
        val size = sizes.firstOrNull { it.int("id") == defaultSize } ?: sizes.firstOrNull() ?: emptyMap()

        val categories = r["categories"].list().mapNotNull { any ->
            val c = any.obj()
            val local = if (categoryNames.isEmpty()) null else c["id"].long()?.let { McCategories.localName(it, categoryNames) }
            (local ?: c.str("name")?.trim())?.takeIf { n -> n.isNotEmpty() }
        }.distinct()
        val tags = r["tags"].list().mapNotNull { t ->
            (if (t is String) t else t.obj().str("name"))?.trim()?.takeIf { it.isNotEmpty() }
        }

        val notes = ArrayList<String>()
        val amount = size.int("amount") ?: 0
        // « 4 portions » : des personnes ; « 6 pots », « 6 Gläser » : l'unité est gardée.
        val servingUnit = size.str("servingUnit")?.trim().orEmpty().takeUnless { isPeople(it) }.orEmpty()
        if (amount > 0 && servingUnit.isNotEmpty()) notes += tr("Pour %d %s", amount, servingUnit)
        plain(r.str("description"))?.let { notes += it }
        plain(r.str("hintsAndTips"))?.let { notes += it }

        val steps = steps(size["steps"].list().map { it.obj() }, smartSupplement) ?: return null
        if (steps.isEmpty()) plain(size.str("instruction"))?.let { notes += it }

        val thumb = r["thumbnail"].obj().str("landscape") ?: r["detailsImage"].obj().str("landscape")
        return Recipe(
            id = toqueId(apiId),
            title = title,
            category = categories.firstOrNull().orEmpty(),
            tags = (categories.drop(1) + tags).distinct(),
            servings = amount,
            prepMinutes = r.int("preparationDuration") ?: 0,
            totalMinutes = r.int("duration") ?: 0,
            difficulty = (r.int("complexityLevel") ?: 1).coerceIn(1, 3),
            ingredients = ingredients(size),
            steps = steps,
            source = if (r.str("source") == "member") RecipeSource.LIDL_COMMUNITY else RecipeSource.IMPORTED,
            image = thumb?.trim().orEmpty(),
            notes = notes.joinToString("\n\n"),
            author = r["author"].obj().str("name")?.trim().orEmpty(),
            rating = (r.double("rating") ?: 0.0).coerceIn(0.0, 5.0),
            ratingCount = (r.int("totalRating") ?: 0).coerceAtLeast(0),
            servingUnit = servingUnit,
            devices = devicesOf(r),
            smartSupplement = smartSupplement,
        )
    }

    /** Mise à jour des métadonnées à partir de la liste, sans relire la fiche. */
    fun withScore(r: Recipe, e: Entry): Recipe =
        r.copy(author = e.author.ifEmpty { r.author }, rating = e.rating, ratingCount = e.ratingCount,
            source = if (e.member) RecipeSource.LIDL_COMMUNITY else RecipeSource.IMPORTED)

    // ------------------------------------------------------------------ avis

    /** Identifiant sur le site d'une recette Toque téléchargée du site, sinon null. */
    fun apiIdOf(toqueId: String): Long? =
        if (toqueId.startsWith(ID_PREFIX)) toqueId.removePrefix(ID_PREFIX).toLongOrNull() else null

    /** Avis publics d'une recette (le serveur exige un en-tête X-Request-Id, voir [reviewHeaders]). */
    fun reviewsUrl(apiId: Long, page: Int, size: Int = 10): String =
        "$API/api/v1/recipe-reviews/recipes/$apiId/reviews?page=$page&size=$size"

    fun reviewHeaders(language: String): Map<String, String> =
        headers(language) + ("X-Request-Id" to java.util.UUID.randomUUID().toString())

    class Review(val author: String, val rating: Int, val message: String, val date: String, val reply: String)

    class ReviewPage(val total: Int, val page: Int, val totalPages: Int, val reviews: List<Review>)

    fun parseReviews(json: String): ReviewPage {
        val d = Json.parse(json).obj()["data"].obj()
        val reviews = d["reviews"].list().mapNotNull { any ->
            val r = any.obj()
            if (r.bool("isReported") == true) return@mapNotNull null
            val message = plain(r.str("message")).orEmpty()
            val rating = (r.int("rating") ?: 0).coerceIn(0, 5)
            if (message.isEmpty() && rating == 0) return@mapNotNull null
            val reply = when (val c = r["comment"]) {
                is String -> c
                is Map<*, *> -> c.obj().str("message") ?: c.obj().str("comment") ?: c.obj().str("text")
                else -> null
            }.let { plain(it) }.orEmpty()
            Review(
                author = r["author"].obj().str("name")?.trim().orEmpty(),
                rating = rating,
                message = message,
                date = r.str("updatedAt")?.trim()?.substringBefore(' ').orEmpty(),
                reply = reply,
            )
        }
        val total = d.int("total") ?: reviews.size
        return ReviewPage(total, d.int("currentPage") ?: 1, (d.int("totalPage") ?: 1).coerceAtLeast(1), reviews)
    }

    private fun ingredients(size: Map<String, Any?>): List<IngredientGroup> {
        val groupNames = LinkedHashMap<Long, String>()
        size["ingredientGroups"].list().map { it.obj() }.sortedBy { it.int("order") ?: 0 }.forEach { g ->
            val id = g["id"].long() ?: return@forEach
            groupNames[id] = g.str("name")?.trim().orEmpty()
        }
        val byGroup = LinkedHashMap<Long?, MutableList<Ingredient>>()
        byGroup[null] = ArrayList()
        for (id in groupNames.keys) byGroup[id] = ArrayList()
        size["ingredients"].list().map { it.obj() }.sortedBy { it.int("order") ?: 0 }.forEach { i ->
            val name = i.str("name")?.trim().orEmpty()
            if (name.isEmpty()) return@forEach
            val group = i["ingredientGroupId"].long()?.takeIf { it in groupNames }
            byGroup.getOrPut(group) { ArrayList() } += Ingredient(
                qty = i.str("amount")?.trim()?.removeSuffix(".0").orEmpty(),
                unit = i.str("unit")?.trim().orEmpty(),
                name = name,
            )
        }
        return byGroup.mapNotNull { (id, items) ->
            if (items.isEmpty()) null else IngredientGroup(if (id == null) "" else groupNames[id].orEmpty(), items)
        }
    }

    /**
     * Étapes. Dans l'API, le réglage machine est souvent une étape à part, sans texte (« Mode »),
     * qui suit l'étape décrivant le geste : on le rattache à cette étape quand elle n'a pas déjà
     * un réglage. Tout réglage importé est à vérifier par l'utilisateur avant d'être lancé.
     */
    private fun steps(raw: List<Map<String, Any?>>, strict: Boolean): List<Step>? {
        val out = ArrayList<Step>()
        // Une étape « Mode » sans texte ni réglage est une étape dont le site a perdu le texte : elle
        // n'est pas montrée, mais le réglage qui la suit n'est pas rattaché à l'étape d'avant.
        var lost = false
        for (s in raw.sortedBy { it.int("order") ?: 0 }) {
            val description = s.str("description")?.trim().orEmpty()
            // « Mode », « Step » : nom par défaut d'une étape sans texte, pas une consigne.
            val name = s.str("name")?.trim().orEmpty().takeUnless { it.lowercase(Locale.ROOT) in PLACEHOLDER_NAMES }.orEmpty()
            val ds = s["deviceSetting"]?.obj()?.takeIf { it.isNotEmpty() }
            val text = description.ifEmpty { if (ds == null) name else "" }
            // Le même texte deux fois de suite sans programme entre les deux : un doublon du site, gardé
            // une fois (avec son réglage s'il en a un). Séparé par un programme, il est gardé deux fois
            // (« racler… », réglage, « racler… » : deux gestes).
            val last = if (lost) null else out.lastOrNull()
            val repeated = text.isNotEmpty() && last != null && last.machine == null && last.text == text
            if (ds == null) {
                if (text.isEmpty()) lost = true
                else if (!repeated) { out += Step(text); lost = false }
                continue
            }
            if (repeated && last!!.weigh == null) out.removeAt(out.size - 1)
            val mode = ds.str("mode")?.trim()?.lowercase().orEmpty()
            val settings = ds["settings"].list().map { it.obj() }.sortedBy { it.int("order") ?: 0 }.ifEmpty { listOf(emptyMap()) }
            for ((k, st) in settings.withIndex()) {
                val label = if (k == 0) text else ""
                if (mode == "scale") {
                    val grams = st.int("weight") ?: 0
                    if (grams <= 0) {
                        if (label.isNotEmpty()) out += Step(label)
                        continue
                    }
                    // Pesée sans texte : une étape à part (« Peser %d g »), même si l'étape d'avant cite ces
                    // grammes, rien ne dit que c'est le même ingrédient. Seule exception : l'étape d'avant
                    // pèse déjà cette quantité venue du site et ne la cite qu'une fois, c'est la même pesée
                    // une deuxième fois (ignorée). Deux pesées sans texte de suite restent deux pesées.
                    val previous = if (lost && k == 0) null else out.lastOrNull()
                    // Même texte et même pesée que l'étape d'avant : la même étape deux fois.
                    if (label.isNotEmpty() && previous != null && previous.machine == null && previous.text == label &&
                        previous.weigh?.grams == grams
                    ) continue
                    if (label.isEmpty() && previous != null && previous.machine == null && previous.weigh?.grams == grams &&
                        previous.weigh?.label?.isNotEmpty() == true && gramsCount(previous.text, grams) == 1
                    ) continue
                    // Sans texte, pas d'étiquette : l'écran affiche déjà « Peser %d g ».
                    out += Step(label.ifEmpty { tr("Peser %d g", grams) }, weigh = Weigh(label.take(40), grams))
                    continue
                }
                // Ne pas rendre un réglage Smart compatible en arrondissant ou en bornant sa vitesse.
                if (strict && (mode == "customized" || mode == "ramp")) {
                    val speed = st.double("speedFloat") ?: st.double("speed") ?: 0.0
                    val temp = st.double("temperature") ?: 0.0
                    if (speed !in 0.0..10.0 || speed % 1 != 0.0 || temp < 0 || temp % 1 != 0.0) return null
                }
                val machine = machine(mode, st, ds.bool("reverse") ?: false, text.ifEmpty { name })
                if (machine == null) {
                    if (strict) return null
                    val note = tr("Programme « %s » non pris en charge : à faire à la main.", mode)
                    out += Step(if (label.isEmpty()) note else "$label\n$note")
                    continue
                }
                val previous = if (lost && k == 0) null else out.lastOrNull()
                if (label.isEmpty() && previous != null && previous.machine == null && previous.weigh == null && previous.text.isNotEmpty()) {
                    out[out.size - 1] = previous.copy(machine = machine, needsReview = true)
                } else {
                    out += Step(label.ifEmpty { machine.summary }, machine, needsReview = true)
                }
            }
            lost = false
        }
        return out
    }

    /** Noms que le site donne aux étapes sans texte (réglage seul, ou texte perdu). */
    private val PLACEHOLDER_NAMES = setOf("mode", "step")

    private val GRAMS = Regex("(?<![\\d.,])(\\d+(?:[ \u00a0\u202f]\\d{3})*)[ \u00a0\u202f]*g(?!\\p{L})")

    /** Combien de fois le texte cite [grams] g (« 30 g », « 1 000 g » ; pas « 1,5 g »). */
    internal fun gramsCount(text: String, grams: Int): Int =
        GRAMS.findAll(text).count { m -> m.groupValues[1].filter { it.isDigit() }.toIntOrNull() == grams }

    private fun machine(mode: String, st: Map<String, Any?>, reverse: Boolean, text: String): StepMachine? {
        val seconds = (st.int("time") ?: 0).coerceAtLeast(0)
        return when {
            // « ramp » : montée en vitesse par paliers, un réglage manuel par palier (enchaînés en un programme).
            mode == "customized" || mode == "ramp" -> {
                val speedF = (st["speedFloat"] as? Number)?.toDouble() ?: st.int("speed")?.toDouble() ?: 0.0
                val speed = Math.ceil(speedF).toInt().coerceIn(0, 10)
                StepMachine(
                    program = StepProgram.MANUAL,
                    seconds = seconds,
                    speed = speed,
                    tempC = (st.int("temperature") ?: 0).coerceAtLeast(0),
                    reverse = reverse,
                    accessory = if (text.lowercase().contains("fouet") && speed <= 4) Accessory.WHISK else Accessory.BLADE,
                )
            }
            mode == "turbo" -> StepMachine(program = StepProgram.TURBO, seconds = seconds, pulses = maxOf(1, seconds))
            mode == "steaming" -> StepMachine(program = StepProgram.STEAM, seconds = seconds)
            mode == "roasting" -> StepMachine(program = StepProgram.TOAST, seconds = seconds)
            mode.startsWith("kneading") -> StepMachine(program = StepProgram.KNEAD, seconds = seconds)
            // Programmes du Monsieur Cuisine Smart (recettes « MC3.0 »), noms relevés par le portage
            // Camybrith Cooking ; la température exacte (sous-vide, mijoter, fermenter) est gardée.
            mode == "puree" -> StepMachine(program = StepProgram.MIXER, seconds = seconds)
            mode == "smoothie" -> StepMachine(program = StepProgram.SMOOTHIE, seconds = seconds)
            mode == "sous_vide" -> StepMachine(program = StepProgram.SOUS_VIDE, seconds = seconds, tempC = (st.int("temperature") ?: 0).coerceAtLeast(0))
            mode == "slow_cooking" -> StepMachine(program = StepProgram.SLOW_COOK, seconds = seconds, tempC = (st.int("temperature") ?: 0).coerceAtLeast(0))
            mode == "fermentation" -> StepMachine(program = StepProgram.FERMENT, seconds = seconds, tempC = (st.int("temperature") ?: 0).coerceAtLeast(0))
            else -> null
        }
    }

    private val HTML_BREAKS = Regex("(?i)<br\\s*/?>|</p>|</li>")
    private val HTML_TAGS = Regex("<[^>]+>")
    private val MULTI_SPACE = Regex("[ \\t\u00a0]{2,}")
    private val MULTI_NEWLINE = Regex("\n{3,}")

    /** Texte brut à partir d'un éventuel HTML léger. */
    fun plain(html: String?): String? {
        if (html.isNullOrBlank()) return null
        val t = html
            .replace(HTML_BREAKS, "\n")
            .replace(HTML_TAGS, "")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&rsquo;", "’")
            .lines().joinToString("\n") { MULTI_SPACE.replace(it, " ").trim() }
            .replace(MULTI_NEWLINE, "\n\n")
            .trim()
        return t.ifEmpty { null }
    }
}
