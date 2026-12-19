package app.toque.core.recipes

import app.toque.core.i18n.tr
import app.toque.core.json.Json
import app.toque.core.json.list
import app.toque.core.json.obj
import app.toque.core.json.str
import app.toque.core.machine.Accessory
import app.toque.core.machine.Limits
import app.toque.core.robot.RecipeCompat
import app.toque.core.robot.RobotProfiles
import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Importation et conversion de recettes Thermomix / web (URL schema.org, texte collé en français ou
 * en anglais, et fichiers `data.json` de type Camybrith/Cookidoo) vers le modèle [Recipe] de Toque.
 *
 * Toutes les limites de sécurité du robot actif sont respectées (vitesse max en chauffe/inverse,
 * graduation de température juste en dessous, durée max au-delà de vitesse 6, Varoma → Vapeur,
 * Pétrin/Dough → Malaxer). Toute étape adaptée est marquée [Step.needsReview] = true.
 */
object ThermomixImport {
    private const val REVERSE = '\uE003'
    private const val SPOON = '\uE002'
    private const val DOUGH = '\uE001'
    private const val BLEND = '\uE01E'

    private val NOBR = Regex("<nobr>(.*?)</nobr>", RegexOption.DOT_MATCHES_ALL)
    private val LD_JSON = Regex(
        "<script[^>]*type\\s*=\\s*[\"']application/ld\\+json[\"'][^>]*>(.*?)</script>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val OTHER_MODEL = Regex("\\(\\s*TM\\s?\\d+[^)]*\\)", RegexOption.IGNORE_CASE)
    private val OVEN = Regex("\\b(?:four|oven|backofen|horno)\\b", RegexOption.IGNORE_CASE)

    // Bilingual FR + EN Thermomix setting grammar
    private const val DURATION =
        "(?:\\d+(?:[.,]\\d+)?\\s*(?:-|à|to)\\s*)?\\d+(?:[.,]\\d+)?\\s*(?:h(?:ours?|rs?|eures?)?|min(?:utes?|s)?|mn|sec(?:onds?|ondes?|s)?|s)\\b(?:\\s*\\d+\\s*(?:min(?:s)?|sec(?:s)?|s)\\b)?"
    private const val TOKEN =
        "$DURATION|\\d+\\s*°\\s*C?|\\d+\\s*(?:degrés|degrees)|varoma|sens\\s+inverse|reverse|inverse|⟲|\uE003|" +
            "p[ée]trin|dough(?:\\s+mode)?|knead|mixage|blend(?:\\s+mode)?|turbo|" +
            "\\d+(?:\\s*-\\s*\\d+)?\\s*(?:fois|times|x)|" +
            "(?:vit(?:esse|\\.)?|speed|spd\\.?)\\s*(?:\\d+(?:[.,]\\d+)?(?:\\s*-\\s*\\d+(?:[.,]\\d+)?)?|mijotage|cuill[eè]re|spoon|stir|\uE002)"
    private const val SEP = "(?:\\s*[/,]\\s*|\\s+(?:(?:à|at|for|pendant|on)\\s+)?)"
    private val SETTING_RE = Regex("(?:$TOKEN)(?:$SEP(?:$TOKEN))+", RegexOption.IGNORE_CASE)
    private val TOKEN_RE = Regex(TOKEN, RegexOption.IGNORE_CASE)

    private val QTY_LINE = Regex("^(?:\\d+(?:[.,]\\d+)?|[½¼¾⅓⅔])(?:\\s*[½¼¾⅓⅔])?(?:\\s*-\\s*\\d+)?\\s*\\p{L}", RegexOption.IGNORE_CASE)
    private val SERVINGS_RE = Regex("(?:(?:serves|pour|for)\\s+(\\d+)|(\\d+)\\s*(?:personnes?|portions?|parts?|pers\\.?|servings?|people))", RegexOption.IGNORE_CASE)
    private val SERVINGS_ONLY = Regex("^(?:(?:pour|serves|for)\\s+\\d+(?:\\s*(?:personnes?|portions?|parts?|pers\\.?|servings?|people))?|\\d+\\s*(?:personnes?|portions?|parts?|pers\\.?|servings?|people))\\s*\\.?$", RegexOption.IGNORE_CASE)
    private val ING_HEAD = Regex("^ingr[ée]dients?\\s*:?\\s*(.*)$", RegexOption.IGNORE_CASE)
    private val METHOD_HEAD = Regex("^(?:pr[ée]paration|[ée]tapes?|instructions?|method|directions?|steps?|recette)\\s*:?\\s*(.*)$", RegexOption.IGNORE_CASE)
    private val NUMBERED = Regex("^(?:(?:étape|step)\\s*)?\\d+\\s*[.)\\-:]\\s+", RegexOption.IGNORE_CASE)
    // Android 10 ICU regex: pas de lookbehind de longueur variable (WHISK_KEEP est testé avant WHISK_REMOVE).
    private val WHISK_REMOVE = Regex("(?:retir\\w*|enlev\\w*|[ôo]ter|remove|take\\s+out|detach)\\s+(?:le\\s+|the\\s+)?(?:fouet|butterfly(?:\\s+whisk)?|whisk)", RegexOption.IGNORE_CASE)
    private val WHISK_KEEP = Regex("(?:ne\\s+pas|do\\s+not|don['’]t|sans|without)\\s+(?:retir\\w*|enlev\\w*|[ôo]ter|remove|take\\s+out|detach)\\s+(?:le\\s+|the\\s+)?(?:fouet|butterfly(?:\\s+whisk)?|whisk)", RegexOption.IGNORE_CASE)
    private val WHISK_FIT = Regex("(?:ins[ée]r\\w*|mettre|poser|placer|installer|fix\\w*|fit|insert|attach|place|with\\s+the|avec\\s+le)\\s+(?:le\\s+|the\\s+)?(?:fouet|butterfly(?:\\s+whisk)?|whisk)|\\b(?:fouet|butterfly\\s+whisk)\\b", RegexOption.IGNORE_CASE)

    data class Draft(
        val title: String,
        val servings: Int = 0,
        val prepMinutes: Int = 0,
        val totalMinutes: Int = 0,
        val category: String = "",
        val author: String = "",
        val imageUrl: String = "",
        val ingredients: List<String> = emptyList(),
        /** Étapes avec réglages entourés de `<nobr>…</nobr>` si détectés. */
        val steps: List<String> = emptyList(),
    )

    data class Conversion(
        val machines: List<StepMachine>,
        val label: String,
        val note: String,
        val review: Boolean,
    )

    // ------------------------------------------------------------------ URL HTML (schema.org)

    /** Refuse les adresses locales/privées, identifiants URL ou ports non standards. */
    fun isAllowedPublicUrl(raw: String): Boolean {
        val u = try { java.net.URI(raw.trim()) } catch (_: Exception) { return false }
        val scheme = u.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        if (!u.rawUserInfo.isNullOrEmpty()) return false
        val port = u.port
        if (port != -1 && port != 80 && port != 443) return false
        val host = u.host?.lowercase()?.trimEnd('.') ?: return false
        if (host.isEmpty() || host == "localhost" || host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".internal") || host.endsWith(".home.arpa")) return false
        if (host.startsWith("[") || host.contains(':')) return false
        // Refuse IPv4 numérique (y compris notation décimale/octale/hex) si non publique.
        if (Regex("^[0-9a-fx.]+$").matches(host)) {
            val ip = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)\\.(\\d+)$").matchEntire(host) ?: return false
            val bytes = ByteArray(4)
            for (i in 0 until 4) {
                val v = ip.groupValues[i + 1].toIntOrNull() ?: return false
                if (v !in 0..255) return false
                bytes[i] = v.toByte()
            }
            return isPublicIpv4(bytes)
        }
        return true
    }

    /** Vérifie qu'une adresse IP résolue (IPv4 ou IPv6) est publiquement routable. */
    fun isPublicInetAddress(addr: java.net.InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isMulticastAddress) return false
        val b = addr.address
        if (b.size == 4) return isPublicIpv4(b)
        if (b.size == 16) {
            // IPv6 ULA fc00::/7, link-local fe80::/10, multicast ff00::/8, documentation 2001:db8::/32
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            if ((b0 and 0xFE) == 0xFC) return false
            if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return false
            if (b0 == 0xFF) return false
            if (b0 == 0x20 && b1 == 0x01 && (b[2].toInt() and 0xFF) == 0x0D && (b[3].toInt() and 0xFF) == 0xB8) return false
            // IPv4-mapped ::ffff:0:0/96 ou IPv4-compatible ::/96
            val zeroPrefix = (0 until 10).all { b[it].toInt() == 0 }
            val mapped = zeroPrefix && (b[10].toInt() and 0xFF) == 0xFF && (b[11].toInt() and 0xFF) == 0xFF
            val compat = zeroPrefix && b[10].toInt() == 0 && b[11].toInt() == 0
            if (mapped || compat) return isPublicIpv4(b.copyOfRange(12, 16))
            return true
        }
        return false
    }

    private fun isPublicIpv4(b: ByteArray): Boolean {
        val a = b[0].toInt() and 0xFF
        val c = b[1].toInt() and 0xFF
        val d = b[2].toInt() and 0xFF
        if (a == 0 || a == 10 || a == 127 || a >= 224) return false
        if (a == 100 && c in 64..127) return false // CGNAT 100.64.0.0/10
        if (a == 169 && c == 254) return false // link-local
        if (a == 172 && c in 16..31) return false // RFC1918
        if (a == 192 && c == 168) return false // RFC1918
        if (a == 192 && c == 0 && (d == 0 || d == 2)) return false // IETF / TEST-NET-1
        if (a == 198 && (c == 18 || c == 19)) return false // benchmark
        if (a == 198 && c == 51 && d == 100) return false // TEST-NET-2
        if (a == 203 && c == 0 && d == 113) return false // TEST-NET-3
        return true
    }

    /** Extrait une recette depuis le JSON-LD schema.org d'une page HTML. */
    fun fromHtml(html: String): Draft? {
        for (m in LD_JSON.findAll(html)) {
            val data = try { Json.parse(m.groupValues[1].trim()) } catch (_: Exception) { continue }
            val recipe = findRecipeNode(data) ?: continue
            return convertSchemaNode(recipe)
        }
        return null
    }

    private fun findRecipeNode(node: Any?): Map<*, *>? = when (node) {
        is Map<*, *> -> if (isRecipeType(node["@type"])) node
        else findRecipeNode(node["@graph"]) ?: node.values.firstNotNullOfOrNull { if (it is List<*>) findRecipeNode(it) else null }
        is List<*> -> node.firstNotNullOfOrNull { findRecipeNode(it) }
        else -> null
    }

    private fun isRecipeType(type: Any?): Boolean = when (type) {
        is String -> type.equals("Recipe", ignoreCase = true)
        is List<*> -> type.any { it is String && it.equals("Recipe", ignoreCase = true) }
        else -> false
    }

    private fun nodeText(v: Any?): String = when (v) {
        is String -> clean(v)
        is Number -> v.toString()
        is List<*> -> v.firstOrNull()?.let { nodeText(it) }.orEmpty()
        is Map<*, *> -> nodeText(v["name"] ?: v["text"] ?: v["@value"])
        else -> ""
    }

    private fun Any?.asList(): List<Any?> = when (this) {
        is List<*> -> this
        null -> emptyList()
        else -> listOf(this)
    }

    private fun convertSchemaNode(r: Map<*, *>): Draft {
        val title = nodeText(r["name"])
            .replace(Regex("\\s*(?:au|avec le|avec un|version|recette|in the|for)?\\s*thermomix\\b.*$", RegexOption.IGNORE_CASE), "")
            .trim()
        val ingredients = (r["recipeIngredient"] ?: r["ingredients"]).asList().map { nodeText(it) }.filter { it.isNotEmpty() }
        val lines = ArrayList<String>()
        fun add(s: Any?) {
            when (s) {
                is String -> clean(s).split(Regex("(?<=[.!?])\\s+(?=\\p{Lu})|\\n"))
                    .map { it.trim() }.filter { it.isNotEmpty() }.forEach { lines += it }
                is Map<*, *> -> {
                    val items = s["itemListElement"].asList()
                    if (items.isNotEmpty()) {
                        val name = nodeText(s["name"])
                        if (name.isNotEmpty()) lines += "$name :"
                        items.forEach { add(it) }
                    } else add((s["text"] ?: s["name"]) as? String)
                }
                is List<*> -> s.forEach { add(it) }
            }
        }
        add(r["recipeInstructions"])
        val cleaned = lines.map { OTHER_MODEL.replace(it, "").replace(Regex("\\s{2,}"), " ").trim() }.filter { it.isNotEmpty() }
        val steps = if (cleaned.isEmpty()) emptyList() else fromPastedText("Preparation:\n" + cleaned.joinToString("\n")).steps
        val img = when (val v = r["image"]) {
            is String -> v
            is List<*> -> v.firstOrNull()?.let { if (it is String) it else (it as? Map<*, *>)?.get("url") as? String }.orEmpty()
            is Map<*, *> -> (v["url"] as? String).orEmpty()
            else -> ""
        }.takeIf { it.startsWith("https://") || it.startsWith("http://") }.orEmpty()

        return Draft(
            title = title,
            servings = Regex("\\d+").find(nodeText(r["recipeYield"]))?.value?.toIntOrNull()?.takeIf { it in 1..99 } ?: 0,
            prepMinutes = isoMinutes(nodeText(r["prepTime"])),
            totalMinutes = isoMinutes(nodeText(r["totalTime"])),
            category = nodeText(r["recipeCategory"]),
            author = nodeText(r["author"]),
            imageUrl = img,
            ingredients = ingredients,
            steps = steps,
        )
    }

    // ------------------------------------------------------------------ texte collé (FR + EN)

    private enum class ParseMode { AUTO, INGREDIENTS, STEPS }

    fun fromPastedText(text: String): Draft {
        val lines = text.replace("\r", "").split('\n')
            .map { it.replace(Regex("^[\\s•*·\\-–—]+"), "").trim() }
            .filter { it.isNotEmpty() }
        var title = ""
        val servings = SERVINGS_RE.find(text)?.let { m -> (m.groupValues[1].ifEmpty { m.groupValues[2] }).toIntOrNull() } ?: 0
        val ingredients = ArrayList<String>()
        val rawSteps = ArrayList<String>()
        var mode = ParseMode.AUTO
        for ((i, l) in lines.withIndex()) {
            val ing = ING_HEAD.find(l)
            if (ing != null) {
                mode = ParseMode.INGREDIENTS
                val rest = ing.groupValues[1]
                if (rest.isNotEmpty()) ingredients += rest.split(Regex(",\\s*(?=\\d|[½¼¾])")).map { it.trim() }.filter { it.isNotEmpty() }
                continue
            }
            val method = METHOD_HEAD.find(l)
            if (method != null && method.groupValues[1].length < 60) {
                mode = ParseMode.STEPS
                if (method.groupValues[1].isNotEmpty()) rawSteps += method.groupValues[1]
                continue
            }
            if (SERVINGS_ONLY.matches(l)) continue
            val hasSetting = SETTING_RE.containsMatchIn(l)
            if (i == 0 && !QTY_LINE.containsMatchIn(l) && !hasSetting) {
                title = l.replace(Regex("\\s*[,(].*$"), "").trim()
                continue
            }
            val numbered = NUMBERED.containsMatchIn(l)
            if (mode == ParseMode.INGREDIENTS && !numbered && l.length < 90 && !hasSetting) { ingredients += l; continue }
            if (mode == ParseMode.AUTO && QTY_LINE.containsMatchIn(l) && l.length < 90 && !hasSetting) { ingredients += l; continue }
            if (mode == ParseMode.INGREDIENTS) mode = ParseMode.STEPS
            rawSteps += l.replace(NUMBERED, "")
        }
        return Draft(
            title = title,
            servings = servings,
            ingredients = ingredients,
            steps = rawSteps.flatMap { splitPastedLine(it) }.map { robotWording(it) },
        )
    }

    private fun splitPastedLine(line: String): List<String> {
        val kept = ArrayList<String>()
        val safe = SETTING_RE.replace(line) { m -> kept += normalizeSetting(m.value); "\u0001${kept.size - 1}\u0002" }
        val sentences = safe.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }
        val out = ArrayList<String>()
        var pending = ""
        for (s in sentences) {
            if (!s.contains('\u0001')) { pending = if (pending.isEmpty()) s else "$pending $s"; continue }
            out += restoreKept(if (pending.isEmpty()) s else "$pending $s", kept)
            pending = ""
        }
        if (pending.isNotBlank()) {
            if (out.isNotEmpty() && !out.last().contains("<nobr>")) out[out.size - 1] = out.last() + " " + restoreKept(pending, kept)
            else out += restoreKept(pending, kept)
        }
        return out.map { if (OVEN.containsMatchIn(it)) it.replace("<nobr>", "").replace("</nobr>", "") else it }
    }

    private fun restoreKept(s: String, kept: List<String>): String =
        s.replace(Regex("\u0001(\\d+)\u0002")) { m -> "<nobr>" + kept[m.groupValues[1].toInt()] + "</nobr>" }

    fun normalizeSetting(setting: String): String =
        TOKEN_RE.findAll(setting).map { it.value.trim() }.map { t ->
            val l = t.lowercase()
            when {
                Regex("^sens\\s+inverse$").matches(l) || l == "inverse" || l == "reverse" || t == "⟲" || t == REVERSE.toString() -> "sens inverse"
                l.startsWith("dough") || l == "knead" || l.startsWith("pétrin") || l.startsWith("petrin") -> "pétrin"
                l.startsWith("blend") || l.startsWith("mixage") -> "mixage"
                l.startsWith("vit") || l.startsWith("speed") || l.startsWith("spd") -> {
                    val v = l.replace(Regex("^(?:vit(?:esse|\\.)?|speed|spd\\.?)\\s*"), "")
                    if (v.startsWith("mijot") || v.startsWith("cuill") || v == "spoon" || v == "stir" || v == SPOON.toString() || v.isEmpty())
                        "vitesse mijotage"
                    else "vitesse " + v.replace(" ", "")
                }
                l.endsWith("degrés") || l.endsWith("degrees") -> l.replace(Regex("\\s*(?:degrés|degrees)$"), "").trim() + "°C"
                l.contains("°") -> l.replace(Regex("\\s*°\\s*c?$"), "") + "°C"
                l.endsWith("times") || l.endsWith("x") -> l.replace(Regex("\\s*(?:times|x)$"), "").trim() + " fois"
                Regex("\\d").containsMatchIn(l) && !l.endsWith("fois") ->
                    l.replace(Regex("\\s*(?:à|to)\\s*"), "-")
                        .replace(Regex("hours?|hrs?|heures?"), "h")
                        .replace(Regex("minutes?|mins?|mn"), "min")
                        .replace(Regex("seconds?|secondes?|secs?"), "sec")
                else -> t
            }
        }.joinToString("/")

    fun robotWording(text: String): String {
        var t = text
        val rules = listOf(
            "(le|du|au) bol (du|de votre|de ton) thermomix" to "$1 bol",
            "dans (le|votre|ton) thermomix" to "dans le bol",
            "(?:the|your) thermomix bowl" to "the mixing bowl",
            "(?:in|into) (?:the|your) thermomix" to "in the bowl",
            "(?:de votre|de ton|du) thermomix" to "du robot",
            "(?:au|avec le|avec votre) thermomix" to "au robot",
            "(?:le|votre|ton) thermomix" to "le robot",
            "thermomix(?:®)?(?:\\s*tm\\s?\\d+)?" to "robot",
        )
        for ((from, to) in rules) t = Regex(from, RegexOption.IGNORE_CASE).replace(t, to)
        return t.replaceFirstChar { it.uppercaseChar() }
    }

    // ------------------------------------------------------------------ conversion en Recipe Toque

    /** Convertit un [Draft] (issu d'une URL ou d'un texte collé) en [Recipe] Toque (source USER). */
    fun toUserRecipe(draft: Draft, existingId: String? = null, imageName: String = ""): Recipe {
        val title = draft.title.trim().ifEmpty { tr("Recette importée") }
        val id = existingId?.takeIf { UserRecipes.isValidUserId(it) } ?: UserRecipes.newId(title)
        val ingredients = draft.ingredients.map { clean(it) }.filter { it.isNotEmpty() }.map { parseIngredient(it) }
        val steps = ArrayList<Step>()
        var thermomix = false
        val whiskState = WhiskState()
        for (raw in draft.steps) {
            // Re-détecte automatiquement les réglages en texte brut (sans exiger de balises <nobr>).
            val prepared = if (NOBR.containsMatchIn(raw)) listOf(raw) else splitPastedLine(raw)
            for (line in prepared) {
                if (NOBR.containsMatchIn(line)) thermomix = true
                steps += parseSteps(line, whiskState)
            }
        }
        val review = steps.count { it.needsReview }
        val notes = listOfNotNull(
            if (thermomix) tr("Recette Thermomix adaptée automatiquement pour le robot.") else null,
            if (review > 0) tr("%d réglage(s) à vérifier avant lancement.", review) else null,
        ).joinToString(" ")
        return Recipe(
            id = id,
            title = title,
            category = draft.category.trim(),
            tags = if (thermomix) listOf("Thermomix") else emptyList(),
            servings = draft.servings,
            prepMinutes = draft.prepMinutes,
            totalMinutes = draft.totalMinutes,
            ingredients = if (ingredients.isEmpty()) emptyList() else listOf(IngredientGroup("", ingredients)),
            steps = steps,
            source = RecipeSource.USER,
            image = imageName,
            notes = notes,
            author = draft.author.trim(),
        )
    }

    /** Identifiant utilisateur stable et sans collision (hash 64 bits dans l'espace dédié `perso-tmx-`). */
    internal fun externalUserId(sourceId: String): String {
        val raw = sourceId.trim()
        val safe = raw.replace(Regex("[^A-Za-z0-9_-]"), "-").trim('-').ifEmpty { "item" }
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        val hash = digest.take(8).joinToString("") { "%02x".format(it) }
        val prefix = safe.take(40).trim('-').ifEmpty { "item" }
        return UserRecipes.ID_PREFIX + "tmx-$prefix-$hash"
    }

    private fun parseServingsValue(raw: Any?): Int = when (raw) {
        is Number -> raw.toInt().takeIf { it in 1..99 } ?: 0
        is String -> SERVINGS_RE.find(raw)?.let { m -> (m.groupValues[1].ifEmpty { m.groupValues[2] }).toIntOrNull() }
            ?: Regex("\\d+").find(raw)?.value?.toIntOrNull()?.takeIf { it in 1..99 } ?: 0
        else -> 0
    }

    /** Importe un fichier `data.json` (export Camybrith / Cookidoo) en liste de recettes USER. */
    fun parseDataJson(text: String): Pair<List<Recipe>, Int> {
        val root = Json.parse(text) as? List<*> ?: return emptyList<Recipe>() to 1
        val out = ArrayList<Recipe>()
        var bad = 0
        for (item in root) {
            val m = try { item.obj() } catch (_: Exception) { bad++; continue }
            val schema = m["schema"]?.obj() ?: emptyMap()
            val title = clean(m.str("title") ?: m.str("name") ?: schema.str("name") ?: "")
            val sourceId = m.str("id")?.trim().orEmpty()
            if (title.isEmpty() || sourceId.isEmpty()) { bad++; continue }
            val id = externalUserId(sourceId)
            val ingLines = m["ingredients"].list().mapNotNull { it as? String }
                .ifEmpty { schema["recipeIngredient"].list().mapNotNull { it as? String } }
            val steps = ArrayList<Step>()
            var thermomix = false
            val whiskState = WhiskState()
            fun add(s: Any?) {
                when (s) {
                    is String -> {
                        val prepared = if (NOBR.containsMatchIn(s)) listOf(s) else splitPastedLine(s)
                        for (line in prepared) {
                            if (NOBR.containsMatchIn(line)) thermomix = true
                            steps += parseSteps(line, whiskState)
                        }
                    }
                    is Map<*, *> -> {
                        val o = s.obj()
                        val items = o["itemListElement"].list()
                        if (items.isNotEmpty()) {
                            val name = clean(o.str("name").orEmpty())
                            if (name.isNotEmpty()) steps += Step("$name :")
                            items.forEach { add(it) }
                        } else {
                            val rawTxt = o.str("text").orEmpty()
                            whiskState.update(clean(rawTxt))
                            val rawMachine = o["machine"] as? Map<*, *>
                            val mc = rawMachine?.let { parseNativeMachine(it.obj(), whiskState.fitted) }
                            val w = (o["weigh"] as? Map<*, *>)?.let { parseNativeWeigh(it.obj()) }
                            if (rawMachine != null || w != null) {
                                val txt = clean(rawTxt).ifEmpty {
                                    w?.let { if (it.label.isEmpty()) "${it.grams} g" else "${it.grams} g ${it.label}" }.orEmpty()
                                }
                                if (rawMachine != null && mc == null) {
                                    // Réglage natif invalide ou incompatible : conservé en consigne manuelle non exécutable.
                                    if (txt.isNotEmpty()) steps += Step(txt, machine = null, weigh = w, needsReview = true)
                                } else {
                                    steps += Step(txt, mc, w, needsReview = mc != null)
                                }
                            } else if (rawTxt.isNotBlank()) {
                                val prepared = if (NOBR.containsMatchIn(rawTxt)) listOf(rawTxt) else splitPastedLine(rawTxt)
                                for (line in prepared) {
                                    if (NOBR.containsMatchIn(line)) thermomix = true
                                    steps += parseSteps(line, whiskState)
                                }
                            }
                        }
                    }
                }
            }
            val rawInstructions = schema["recipeInstructions"].list().ifEmpty { m["steps"].list() }
            rawInstructions.forEach { add(it) }
            if (steps.isEmpty()) { bad++; continue }
            val ingredients = ingLines.map { clean(it) }.filter { it.isNotEmpty() }.map { parseIngredient(it) }
            val tags = (m["tags"].list().mapNotNull { (it as? String)?.trim() } + if (thermomix) listOf("Thermomix") else emptyList())
                .filter { it.isNotEmpty() }.distinct()
            val servings = parseServingsValue(m["servings"]).takeIf { it > 0 }
                ?: parseServingsValue(schema["recipeYield"])
            val prepMin = (m["prepMinutes"] as? Number)?.toInt()?.takeIf { it >= 0 } ?: isoMinutes(schema.str("prepTime"))
            val totalMin = (m["totalMinutes"] as? Number)?.toInt()?.takeIf { it >= 0 } ?: isoMinutes(schema.str("totalTime"))
            val category = m.str("category")?.trim()?.ifEmpty { null }
                ?: schema["recipeCategory"].list().firstOrNull()?.let { clean(it.toString()) }.orEmpty()
            out += Recipe(
                id = id,
                title = title,
                category = category,
                tags = tags,
                servings = servings,
                prepMinutes = prepMin,
                totalMinutes = totalMin,
                ingredients = if (ingredients.isEmpty()) emptyList() else listOf(IngredientGroup("", ingredients)),
                steps = steps,
                source = RecipeSource.USER,
                notes = if (thermomix) tr("Recette Thermomix adaptée automatiquement pour le robot.") else "",
                author = m.str("author")?.trim().orEmpty(),
            )
        }
        return out to bad
    }

    /** Valide un réglage machine natif importé selon la sécurité et les capacités du robot actif. */
    internal fun validateMachine(mc: StepMachine): String? {
        val v = mc.violations()
        if (v.isNotEmpty()) return v.first().message
        return RecipeCompat.stepReason(mc, RobotProfiles.active)
    }

    /** Reconnaît un programme par sa clé Toque (`manuel`, `petrir`…) ou son alias anglais (`manual`, `knead`…). */
    internal fun parseProgram(raw: String?): StepProgram? {
        val k = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return StepProgram.of(k) ?: when (k) {
            "manual" -> StepProgram.MANUAL
            "knead" -> StepProgram.KNEAD
            "steam" -> StepProgram.STEAM
            "toast", "sear", "roast" -> StepProgram.TOAST
            "puree" -> StepProgram.MIXER
            "sous_vide" -> StepProgram.SOUS_VIDE
            "slow_cook" -> StepProgram.SLOW_COOK
            "ferment" -> StepProgram.FERMENT
            else -> null
        }
    }

    private fun parseNativeMachine(o: Map<String, Any?>, whiskFitted: Boolean = false): StepMachine? {
        val prog = parseProgram(o.str("program")) ?: return null
        val seconds = (o["seconds"] as? Number)?.toInt() ?: 0
        val speed = (o["speed"] as? Number)?.toInt() ?: 0
        val tempC = (o["tempC"] as? Number)?.toInt() ?: 0
        val reverse = o["reverse"] as? Boolean ?: false
        val rawAcc = o.str("accessory")?.trim()?.lowercase()
        val accessory = when (rawAcc) {
            null, "" -> if (whiskFitted) Accessory.WHISK else Accessory.BLADE
            "blade" -> if (whiskFitted) return null else Accessory.BLADE
            "whisk" -> Accessory.WHISK
            else -> return null
        }
        if (accessory == Accessory.WHISK && prog != StepProgram.MANUAL) return null
        val pulses = (o["pulses"] as? Number)?.toInt() ?: 0
        val mc = StepMachine(prog, seconds, speed, tempC, reverse, accessory, pulses)
        return if (validateMachine(mc) == null) mc else null
    }

    private fun parseNativeWeigh(o: Map<String, Any?>): Weigh? {
        val g = (o["grams"] as? Number)?.toInt() ?: return null
        if (g !in 1..5000) return null
        return Weigh(clean(o.str("label").orEmpty()), g)
    }

    /** Suivi persistant du fouet entre étapes d'une même recette (ignore les formes négatives). */
    class WhiskState(var fitted: Boolean = false) {
        fun update(sentence: String): Boolean {
            when {
                WHISK_KEEP.containsMatchIn(sentence) -> fitted = true
                WHISK_REMOVE.containsMatchIn(sentence) -> fitted = false
                WHISK_FIT.containsMatchIn(sentence) -> fitted = true
            }
            return fitted
        }
    }

    fun parseSteps(html: String, whiskState: WhiskState = WhiskState()): List<Step> {
        val out = ArrayList<Step>()
        val sentences = splitSentences(html)
        val text = StringBuilder()
        var conv: Conversion? = null
        fun flush() {
            var t = text.toString().replace(Regex("\\s+([.,;:!?)])"), "$1").replace(Regex("\\s+"), " ").trim()
            t = t.replace(Regex("^(?:et|puis|and|then|,)\\s+(?:puis|then\\s+)?", RegexOption.IGNORE_CASE), "")
                .replaceFirstChar { it.uppercase() }
            if (t.isNotEmpty() && t.last().isLetterOrDigit()) t += "."
            val c = conv
            if (t.isEmpty() && c == null) return
            val weigh = if (c == null) detectWeigh(t) else null
            when {
                c == null -> out += Step(t, weigh = weigh)
                c.machines.isEmpty() -> out += Step(listOf(t, c.note).filter { it.isNotEmpty() }.joinToString("\n"), needsReview = c.review)
                else -> c.machines.forEachIndexed { i, mc ->
                    val body = if (i == 0) t else tr("Encore une fois : %s", mc.summary)
                    out += Step(
                        text = listOf(body, if (i == 0) c.note else "").filter { it.isNotEmpty() }.joinToString("\n"),
                        machine = mc,
                        needsReview = true,
                        reviewAlone = c.review,
                    )
                }
            }
            text.setLength(0)
            conv = null
        }
        for (s in sentences) {
            val plain = clean(s)
            val whisk = whiskState.update(plain)
            val settings = NOBR.findAll(s).toList()
            if (settings.isEmpty()) {
                text.append(plain).append(' ')
                continue
            }
            if (conv != null) flush()
            var from = 0
            for ((k, match) in settings.withIndex()) {
                val c = convertSetting(match.groupValues[1], whisk)
                if (k > 0) flush()
                conv = c
                text.append(clean(s.substring(from, match.range.first))).append(' ').append(c.label).append(' ')
                from = match.range.last + 1
            }
            text.append(clean(s.substring(from))).append(' ')
        }
        flush()
        return out
    }

    private val WEIGH_RE = Regex(
        "(?:mettre|ajouter|verser|peser|add|pour|weigh|put)\\s+(\\d{1,4})\\s*g\\b(?:\\s+(?:de\\s+|d['’]|of\\s+)?([^.,;!?]{1,40}))?",
        RegexOption.IGNORE_CASE,
    )

    private fun detectWeigh(stepText: String): Weigh? {
        val m = WEIGH_RE.find(stepText) ?: return null
        val g = m.groupValues[1].toIntOrNull()?.takeIf { it in 5..5000 } ?: return null
        val label = m.groupValues[2].trim().replace(Regex("\\s+(?:dans|in|into)\\b.*$", RegexOption.IGNORE_CASE), "").trim()
        return Weigh(label, g)
    }

    private fun splitSentences(html: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        val cur = StringBuilder()
        var i = 0
        while (i < html.length) {
            if (html.startsWith("<nobr>", i)) depth++
            if (html.startsWith("</nobr>", i)) depth = maxOf(0, depth - 1)
            val ch = html[i]
            cur.append(ch)
            if (depth == 0 && (ch == '.' || ch == '!' || ch == '?') && (i + 1 == html.length || html[i + 1].isWhitespace())) {
                out += cur.toString()
                cur.setLength(0)
            }
            i++
        }
        if (cur.isNotBlank()) out += cur.toString()
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun convertSetting(rawSetting: String, whisk: Boolean = false): Conversion {
        val raw = clean(rawSetting)
        val parts = raw.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        val changes = ArrayList<String>()
        var seconds: IntRange? = null
        var tempC = 0
        var varoma = false
        var reverse = false
        var speed: Double? = null
        var spoon = false
        var progressive = false
        var dough = false
        var blend = false
        var turbo = false
        var pulses: IntRange? = null

        for (p0 in parts) {
            val p = p0.lowercase()
            when {
                p == REVERSE.toString() || p == "sens inverse" || p == "reverse" -> reverse = true
                p.startsWith("pétrin") || p.startsWith("petrin") || p.startsWith("dough") || p == "knead" || p.contains(DOUGH) -> dough = true
                p.startsWith("mixage") || p.startsWith("blend") || p.contains(BLEND) -> blend = true
                p == "turbo" -> turbo = true
                p == "varoma" -> varoma = true
                p.endsWith("°c") -> tempC = p.removeSuffix("°c").trim().replace(',', '.').toDoubleOrNull()?.toInt() ?: 0
                p.startsWith("vitesse") || p.startsWith("speed") -> {
                    val v = p.removePrefix("vitesse").removePrefix("speed").trim()
                    if (v.isEmpty() || v.contains(SPOON) || v.startsWith("mijot") || v == "spoon" || v == "stir") spoon = true
                    else {
                        val r = parseRange(v)
                        speed = r?.endInclusive
                        if (r != null && r.start != r.endInclusive) progressive = true
                    }
                }
                p.endsWith("fois") || p.endsWith("times") -> {
                    val stripped = p.removeSuffix("fois").removeSuffix("times")
                    pulses = parseRange(stripped)?.let { it.start.toInt()..it.endInclusive.toInt() }
                }
                else -> parseDuration(p)?.let { seconds = it }
            }
        }

        fun result(machines: List<StepMachine>, label: String): Conversion {
            val invalid = machines.firstNotNullOfOrNull { validateMachine(it) }
            if (invalid != null) {
                return Conversion(emptyList(), label, "Manual setting required ($raw): $invalid.", true)
            }
            val note = if (changes.isEmpty()) "" else "Thermomix ($raw) -> ${changes.joinToString("; ")}."
            return Conversion(machines, label, note, changes.isNotEmpty())
        }

        val secs = seconds
        val rangeNote = secs?.takeIf { it.first != it.last }?.let { " (max ${fmt(it.last)})" }.orEmpty()

        if (turbo) {
            if (whisk) {
                return Conversion(emptyList(), raw, "Whisk fitted: Turbo is forbidden with the whisk — adjust manually ($raw).", true)
            }
            val n = (pulses?.first ?: 1).coerceIn(1, 20)
            if (pulses != null && pulses.first != pulses.last) changes += "$n pulses"
            return result(listOf(StepMachine(program = StepProgram.TURBO, pulses = n)), "Turbo × $n")
        }
        if (secs == null) {
            return Conversion(emptyList(), raw, "Manual setting ($raw).", true)
        }
        val chosen = secs.first
        if (secs.first != secs.last) changes += "shortest duration ${fmt(secs.first)}"

        if (dough) {
            if (whisk) {
                return Conversion(emptyList(), raw, "Whisk fitted: Knead is incompatible with the whisk — adjust manually ($raw).", true)
            }
            val max = (Limits.MAX_MS_KNEAD / 1000).toInt()
            if (chosen > 2 * max) {
                changes += "2 × 2 min max knead"
                return result(listOf(StepMachine(StepProgram.KNEAD, max), StepMachine(StepProgram.KNEAD, max)), "Knead 2 × 2 min$rangeNote")
            }
            if (chosen > max) {
                changes += "split into 2 kneads"
                return result(listOf(StepMachine(StepProgram.KNEAD, max), StepMachine(StepProgram.KNEAD, chosen - max)), "Knead ${fmt(chosen)}$rangeNote")
            }
            return result(listOf(StepMachine(StepProgram.KNEAD, chosen)), "Knead ${fmt(chosen)}$rangeNote")
        }

        if (blend) {
            if (whisk) {
                return Conversion(emptyList(), raw, "Whisk fitted: Mixer exceeds whisk speed limit — adjust manually ($raw).", true)
            }
            val caps = RobotProfiles.active.capabilities
            if (caps.has(app.toque.core.robot.Feature.MIXER)) {
                changes += "Smart Mixer program"
                val s = ((chosen + 4) / 5 * 5).coerceIn(5, 180)
                return result(listOf(StepMachine(StepProgram.MIXER, s)), "Mixer ${fmt(s)}$rangeNote")
            }
        }

        if (varoma) {
            if (whisk) {
                return Conversion(emptyList(), raw, "Whisk fitted: remove whisk before Steam program ($raw).", true)
            }
            if (reverse || spoon || (speed ?: 1.0) > 1.0) changes += "Steam program"
            val maxSteam = (Limits.MAX_MS_DEFAULT / 1000).toInt()
            val steamDur = if (chosen > maxSteam) { changes += "max ${fmt(maxSteam)} steam"; maxSteam } else chosen
            return result(listOf(StepMachine(StepProgram.STEAM, steamDur, tempC = 120)), "${fmt(steamDur)}/Steam$rangeNote")
        }

        val temps = RobotProfiles.active.capabilities.temperaturesC
        var t = 0
        if (tempC >= 37) {
            t = temps.filter { it <= tempC }.maxOrNull() ?: 37
            if (t != tempC) changes += "$t °C"
        } else if (tempC > 0) {
            changes += "no heat (< 37 °C)"
        }
        val heated = t > 0
        var sp: Int
        if (spoon) {
            sp = 1
            if (!reverse) changes += "speed 1 reverse"
            reverse = true
        } else {
            val v = speed ?: 0.0
            sp = if (v % 1.0 != 0.0) (if (heated) floor(v) else ceil(v)).toInt() else v.toInt()
            if (v % 1.0 != 0.0) changes += "speed $sp"
        }
        if (progressive) changes += "direct speed $sp"
        if (sp <= 0) return Conversion(emptyList(), raw, "Manual speed ($raw).", true)
        val maxSpeed = RobotProfiles.active.capabilities.maxSpeed
        if (sp > maxSpeed) {
            sp = maxSpeed
            changes += "max speed $maxSpeed"
        }
        if (heated && sp > Limits.MAX_SPEED_HEATED) {
            sp = Limits.MAX_SPEED_HEATED
            changes += "max speed ${Limits.MAX_SPEED_HEATED} while heating"
        }
        if (reverse && sp > Limits.MAX_SPEED_REVERSE) {
            sp = Limits.MAX_SPEED_REVERSE
            changes += "max speed ${Limits.MAX_SPEED_REVERSE} in reverse"
        }
        val accessory = if (whisk) Accessory.WHISK else Accessory.BLADE
        if (whisk && sp > Accessory.WHISK.maxSpeed) {
            sp = Accessory.WHISK.maxSpeed
            changes += "max speed ${Accessory.WHISK.maxSpeed} with whisk"
        }
        var dur = chosen
        val maxManual = (Limits.MAX_MS_DEFAULT / 1000).toInt()
        if (dur > maxManual) {
            dur = maxManual
            changes += "max ${fmt(maxManual)}"
        }
        if (sp > 6 && dur > 600) {
            dur = 600
            changes += "max 10 min above speed 6"
        }
        if (dur < 1) dur = 1
        val label = buildString {
            append(fmt(dur))
            if (heated) append("/").append(t).append(" °C")
            if (reverse) append("/reverse")
            append("/speed ").append(sp)
            if (whisk) append("/whisk")
            append(rangeNote)
        }
        return result(listOf(StepMachine(StepProgram.MANUAL, dur, sp, t, reverse, accessory)), label)
    }

    private fun parseRange(s: String): ClosedFloatingPointRange<Double>? {
        val p = s.trim().replace(',', '.').split('-').map { it.trim().toDoubleOrNull() }
        if (p.isEmpty() || p.any { it == null }) return null
        return p.first()!!..p.last()!!
    }

    fun parseDuration(s: String): IntRange? {
        val t = s.lowercase().replace(',', '.').trim()
        val m = Regex("^(?:(\\d+(?:\\.\\d+)?)\\s*-\\s*)?(\\d+(?:\\.\\d+)?)\\s*(h|min|sec|s)\\b(?:\\s*(\\d+)\\s*(min|sec|s)\\b)?$").find(t)
            ?: return null
        fun unit(u: String) = when (u) { "h" -> 3600.0; "min" -> 60.0; else -> 1.0 }
        val u = unit(m.groupValues[3])
        val extra = m.groupValues[4].toIntOrNull()?.let { it * unit(m.groupValues[5]) } ?: 0.0
        val hi = m.groupValues[2].toDouble() * u + extra
        val lo = m.groupValues[1].toDoubleOrNull()?.let { it * u + extra } ?: hi
        return maxOf(1, Math.round(lo).toInt())..maxOf(1, Math.round(hi).toInt())
    }

    fun fmt(seconds: Int): String = when {
        seconds < 60 -> "$seconds s"
        seconds % 3600 == 0 -> "${seconds / 3600} h"
        seconds >= 3600 -> "${seconds / 3600} h ${(seconds % 3600) / 60} min"
        seconds % 60 == 0 -> "${seconds / 60} min"
        else -> "${seconds / 60} min ${seconds % 60} s"
    }

    private val UNITS = listOf(
        "c. à soupe", "c. à café", "c.à.s.", "c.à.c.", "cuil. à soupe", "cuil. à café",
        "tbsp", "tsp", "tablespoons", "tablespoon", "teaspoons", "teaspoon", "cups", "cup", "oz", "lb",
        "kg", "g", "ml", "cl", "dl", "l", "pinches", "pinch", "cloves", "clove", "sprigs", "sprig",
        "slices", "slice", "leaves", "leaf", "cans", "can", "pincées", "pincée", "gousses", "gousse",
    )

    fun parseIngredient(line: String): Ingredient {
        val m = Regex("^((?:\\d+(?:[.,]\\d+)?|[½¼¾⅓⅔])(?:\\s*[½¼¾⅓⅔])?(?:\\s*-\\s*(?:\\d+(?:[.,]\\d+)?|[½¼¾]))?)\\s+(.*)$").find(line.trim())
            ?: return Ingredient(name = line.trim())
        val qty = m.groupValues[1].replace(Regex("\\s+"), " ")
        var rest = m.groupValues[2].trim()
        var unit = ""
        for (u in UNITS) {
            if (rest.startsWith("$u ", ignoreCase = true) || rest.equals(u, ignoreCase = true)) {
                unit = rest.substring(0, u.length)
                rest = rest.substring(u.length).trim()
                break
            }
        }
        if (unit.isNotEmpty()) {
            rest = when {
                rest.startsWith("de ", ignoreCase = true) -> rest.substring(3)
                rest.startsWith("d'", ignoreCase = true) || rest.startsWith("d’", ignoreCase = true) -> rest.substring(2)
                rest.startsWith("of ", ignoreCase = true) -> rest.substring(3)
                else -> rest
            }
        }
        return Ingredient(qty, unit, rest.trim())
    }

    fun isoMinutes(iso: String?): Int {
        val m = Regex("^P(?:\\d+D)?T?(?:(\\d+)H)?(?:(\\d+)M)?").find(iso.orEmpty().trim()) ?: return 0
        return (m.groupValues[1].toIntOrNull() ?: 0) * 60 + (m.groupValues[2].toIntOrNull() ?: 0)
    }

    private val ENTITIES = mapOf(
        "&nbsp;" to " ", "&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&apos;" to "'",
        "&frac12;" to "½", "&frac14;" to "¼", "&frac34;" to "¾", "&deg;" to "°", "&eacute;" to "é", "&egrave;" to "è",
        "&agrave;" to "à", "&ccedil;" to "ç", "&oelig;" to "œ", "&hellip;" to "…", "&rsquo;" to "’", "&laquo;" to "«", "&raquo;" to "»",
    )

    fun clean(html: String): String {
        var s = html.replace(Regex("<[^>]+>"), "")
        for ((k, v) in ENTITIES) s = s.replace(k, v)
        s = Regex("&#[xX]([0-9a-fA-F]+);").replace(s) { it.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: "" }
        s = Regex("&#(\\d+);").replace(s) { it.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: "" }
        return s.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()
    }
}
