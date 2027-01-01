package app.toque.core.feed

import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.json.Json
import app.toque.core.json.bool
import app.toque.core.json.int
import app.toque.core.json.list
import app.toque.core.json.obj
import app.toque.core.json.str
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeCodec
import app.toque.core.recipes.RecipeSource
import app.toque.core.robot.RecipeCompat
import app.toque.core.robot.RobotProfile
import app.toque.core.robot.RobotProfiles
import app.toque.core.site.ToqueSite
import java.io.IOException
import java.util.Locale

/**
 * Recipes from a generic read-only JSON feed serving Toque's own `toque-recettes-1` recipe schema:
 * id « feed-<id> », photo « feed-<id>-<key>.webp ». Every imported machine setting stays marked
 * `needsReview = true` so the user always confirms it on the robot before starting.
 */
object FeedRecipes {
    const val ID_PREFIX = "feed-"
    const val FORMAT = "toque-feed-1"
    const val MAX_PROVIDER_LENGTH = 32

    private val EXTERNAL_ID = Regex("[A-Za-z0-9._-]{1,80}")
    private val PHOTO_KEY = Regex("(.+)-[0-9a-f]{8}")
    private val WHITESPACE = Regex("\\s+")

    /** Photos of JSON feed recipes in the robot's photo folder. */
    val PHOTO_NAME = Regex("feed-[A-Za-z0-9._-]{1,80}(?:-[0-9a-f]{8})?\\.webp")

    /** Sanitizes an optional feed provider label: strips control chars and pipes, collapses whitespace, caps length. */
    fun cleanProvider(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val sb = StringBuilder(raw.length)
        for (c in raw) {
            if (c < ' ' || c == '\u007F' || c == '|') sb.append(' ') else sb.append(c)
        }
        return WHITESPACE.replace(sb.toString().trim(), " ").take(MAX_PROVIDER_LENGTH).trim()
    }

    fun isFeed(id: String): Boolean = id.startsWith(ID_PREFIX)

    fun isValidId(externalId: String): Boolean =
        EXTERNAL_ID.matches(externalId) && externalId != "." && externalId != ".." && !externalId.contains("..")

    fun toqueId(externalId: String): String? {
        val clean = externalId.trim()
        return if (isValidId(clean)) ID_PREFIX + clean else null
    }

    fun externalIdOf(id: String): String? =
        if (isFeed(id)) id.removePrefix(ID_PREFIX).takeIf { isValidId(it) } else null

    /** Photo file name: the 8-hex key tracks [imageHash] (or [imageUrl]), so updated photos are re-fetched. */
    fun photoName(externalId: String, imageUrl: String, imageHash: String = ""): String {
        val cleanId = externalId.trim()
        val cleanUrl = imageUrl.trim()
        if (!isValidId(cleanId) || cleanUrl.isEmpty()) return ""
        val keySource = imageHash.trim().ifEmpty { cleanUrl }
        val key = String.format(Locale.ROOT, "%08x", keySource.hashCode())
        return "$ID_PREFIX$cleanId-$key.webp"
    }

    /** The external id of a feed photo ([PHOTO_NAME]), or null. */
    fun photoExternalId(name: String): String? {
        if (!PHOTO_NAME.matches(name)) return null
        val stem = name.removePrefix(ID_PREFIX).removeSuffix(".webp")
        val id = PHOTO_KEY.matchEntire(stem)?.groupValues?.get(1) ?: stem
        return id.takeIf { isValidId(it) }
    }

    /**
     * Converts a `toque-recettes-1` recipe object from a remote feed into a sanitized [Recipe], or
     * null if the external id or recipe title is invalid. Always enforces `source = FEED`, local
     * non-favorite state, safe namespaced id, and `needsReview = true` on every machine step.
     */
    fun toRecipe(
        externalId: String,
        raw: Map<String, Any?>,
        imageUrl: String = "",
        imageHash: String = "",
        provider: String = "",
    ): Recipe? {
        val cleanId = externalId.trim()
        val tid = toqueId(cleanId) ?: return null
        val parsed = RecipeCodec.fromMap(raw, RecipeSource.FEED) ?: return null
        val resolvedImage = imageUrl.trim().ifEmpty { raw.str("image")?.trim().orEmpty() }
        val resolvedHash = imageHash.trim().ifEmpty { raw.str("imageHash")?.trim().orEmpty() }
        val resolvedProvider = cleanProvider(provider.ifBlank { raw.str("provider") })
        return parsed.copy(
            id = tid,
            source = RecipeSource.FEED,
            favorite = false,
            smartSupplement = false,
            provider = resolvedProvider,
            image = if (resolvedImage.isEmpty()) "" else photoName(cleanId, resolvedImage, resolvedHash),
            steps = parsed.steps.map { s ->
                if (s.machine != null) s.copy(needsReview = true, reviewAlone = false)
                else s.copy(needsReview = false, reviewAlone = false)
            },
        )
    }
}

/**
 * Client for a generic read-only JSON recipe feed. Supports both:
 * - paginated index (`GET /recipes?page=N&perPage=M` returning `items` + `GET /recipes/{id}`), and
 * - single-file `toque-recettes-1` feeds (`recipes` embedded directly in `GET /recipes?page=1`).
 *
 * The HTTP transport is injected (the robot's client in the app, a fake in tests). The optional
 * bearer token is never written in URLs or error messages, and is only sent to photo URLs that
 * share the exact same origin as [base].
 */
class FeedClient(
    val base: String,
    private val token: String = "",
    private val transport: ToqueSite.Transport,
) {

    /** Refusal or unreadable reply; [status]: HTTP code (0: not a JSON recipe feed). */
    class FeedException(val status: Int, message: String) : IOException(message)

    /** One recipe entry in the index: [stamp] changes when the recipe, provider, or photo changes. */
    class Summary(
        val id: String,
        val stamp: String,
        val image: String,
        val imageHash: String = "",
        val inlineRecipe: Map<String, Any?>? = null,
        val provider: String = "",
    )

    class Page(val items: List<Summary>, val total: Int, val hasNext: Boolean)

    /** A page of the recipe index. */
    fun page(n: Int, perPage: Int = PER_PAGE): Page {
        val m = get("/recipes?page=$n&perPage=$perPage")
        val feedName = FeedRecipes.cleanProvider(m.str("name"))
        val rawItems = m["items"]
        if (rawItems is List<*>) {
            val items = rawItems.mapNotNull { any ->
                val o = any.obj()
                val id = o.str("id")?.trim().orEmpty()
                if (!FeedRecipes.isValidId(id)) return@mapNotNull null
                val inline = o["recipe"] as? Map<*, *>
                val inlineObj = inline?.obj()
                val rawImage = o.str("image")?.trim().orEmpty().ifEmpty { inlineObj?.str("image")?.trim().orEmpty().orEmpty() }
                val image = absolute(rawImage)
                val imageHash = o.str("imageHash")?.trim().orEmpty().ifEmpty { inlineObj?.str("imageHash")?.trim().orEmpty().orEmpty() }
                val provider = FeedRecipes.cleanProvider(
                    o.str("provider")?.takeIf { it.isNotBlank() }
                        ?: inlineObj?.str("provider")?.takeIf { it.isNotBlank() }
                        ?: feedName
                )
                val rev = o.str("revision")?.trim()
                    ?: o.str("updatedAt")?.trim()
                    ?: inlineObj?.let { stableStamp(it) }
                    ?: ""
                Summary(id, buildStamp(rev, imageHash, image, provider), image, imageHash, inlineObj, provider)
            }
            val total = m.int("total") ?: items.size
            val hasNext = m.bool("hasNext") ?: (m.int("nextPage") != null)
            return Page(items, total, hasNext)
        }
        val rawRecipes = m["recipes"]
        if (rawRecipes is List<*>) {
            val items = rawRecipes.mapNotNull { any ->
                val o = any.obj()
                val id = o.str("id")?.trim().orEmpty()
                if (!FeedRecipes.isValidId(id)) return@mapNotNull null
                val image = absolute(o.str("image")?.trim().orEmpty())
                val imageHash = o.str("imageHash")?.trim().orEmpty()
                val provider = FeedRecipes.cleanProvider(o.str("provider")?.takeIf { it.isNotBlank() } ?: feedName)
                val rev = o.str("revision")?.trim() ?: o.str("updatedAt")?.trim() ?: stableStamp(o)
                Summary(id, buildStamp(rev, imageHash, image, provider), image, imageHash, o, provider)
            }
            return Page(items, items.size, hasNext = false)
        }
        throw FeedException(0, tr("Pas de flux personnalisé à cette adresse"))
    }

    /** Full `toque-recettes-1` recipe JSON for [externalId]. */
    fun recipe(externalId: String): Map<String, Any?> {
        val clean = externalId.trim()
        if (!FeedRecipes.isValidId(clean)) throw FeedException(0, tr("Réponse illisible du serveur"))
        return get("/recipes/$clean")
    }

    /**
     * Optional batch detail endpoint (`POST /recipes/batch` with `{"ids":[...]}`). Returns a map
     * from external id to raw recipe JSON, or `null` when the server does not implement batch
     * fetching (HTTP 404/405/501) so callers fall back transparently to `GET /recipes/{id}`.
     */
    fun recipesBatch(externalIds: List<String>): Map<String, Map<String, Any?>>? {
        val clean = externalIds.map { it.trim() }.filter { FeedRecipes.isValidId(it) }.distinct()
        if (clean.isEmpty()) return emptyMap()
        val h = linkedMapOf(
            "Accept" to "application/json",
            "Accept-Language" to I18n.code,
            "Content-Type" to "application/json",
        )
        if (token.isNotBlank()) h["Authorization"] = "Bearer $token"
        val body = Json.write(mapOf("ids" to clean), pretty = false)
        val r = transport.send("POST", base + "/recipes/batch", h, body)
        if (r.code == 404 || r.code == 405 || r.code == 501) return null
        if (r.code !in 200..299) throw error(r)
        val root = parse(r)
        val rawList = (root["recipes"] as? List<*>) ?: (root["items"] as? List<*>) ?: return null
        val out = LinkedHashMap<String, Map<String, Any?>>(rawList.size)
        for (entry in rawList) {
            val o = entry.obj()
            val id = o.str("id")?.trim().orEmpty()
            if (FeedRecipes.isValidId(id)) out[id] = o
        }
        return out
    }

    /** Headers to download [photoUrl]: bearer token is sent only when the photo shares [base]'s origin. */
    fun photoHeaders(photoUrl: String): Map<String, String> =
        if (token.isNotBlank() && sameOrigin(base, photoUrl)) mapOf("Authorization" to "Bearer $token") else emptyMap()

    private fun absolute(url: String): String = when {
        url.isEmpty() -> ""
        url.startsWith("/") -> originOf(base) + url
        else -> url
    }

    private fun get(path: String): Map<String, Any?> {
        val h = linkedMapOf("Accept" to "application/json", "Accept-Language" to I18n.code)
        if (token.isNotBlank()) h["Authorization"] = "Bearer $token"
        val r = transport.send("GET", base + path, h, null)
        if (r.code !in 200..299) throw error(r)
        return parse(r).ifEmpty { throw FeedException(r.code, tr("Réponse illisible du serveur")) }
    }

    companion object {
        const val PER_PAGE = 500

        private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")
        private val ADDRESS = Regex("^(?i)(https?)://([A-Za-z0-9.\\-]+(?::\\d{1,5})?|\\[[0-9A-Fa-f:.]+](?::\\d{1,5})?)(/[^?#]*)?(?:[?#].*)?$")

        /**
         * Normalizes a user-typed server address (« recipes.lan:8080/ », « https://host/feed/recipes »)
         * to `scheme://host[:port][path]` without trailing slash, or null if invalid.
         */
        fun normalize(url: String): String? {
            var u = url.trim().trimEnd('/')
            if (u.isEmpty() || u.any { it.isWhitespace() }) return null
            if (!SCHEME.containsMatchIn(u)) u = "http://$u"
            val m = ADDRESS.find(u) ?: return null
            val host = m.groupValues[2].lowercase(Locale.ROOT)
            if (host.startsWith(":") || host.startsWith(".")) return null
            var path = m.groupValues[3].trimEnd('/')
            if (path.endsWith("/recipes")) path = path.removeSuffix("/recipes")
            return m.groupValues[1].lowercase(Locale.ROOT) + "://" + host + path
        }

        /** True when [a] and [b] share the exact same HTTP(S) scheme, host and effective port. */
        fun sameOrigin(a: String, b: String): Boolean {
            val oa = canonicalOrigin(a) ?: return false
            val ob = canonicalOrigin(b) ?: return false
            return oa == ob
        }

        private fun originOf(url: String): String {
            val m = ADDRESS.find(url) ?: return url
            return m.groupValues[1].lowercase(Locale.ROOT) + "://" + m.groupValues[2].lowercase(Locale.ROOT)
        }

        private fun canonicalOrigin(url: String): String? {
            val m = ADDRESS.find(url.trim()) ?: return null
            val scheme = m.groupValues[1].lowercase(Locale.ROOT)
            val authority = m.groupValues[2].lowercase(Locale.ROOT)
            val defaultPort = if (scheme == "https") 443 else 80
            val hostPort = splitAuthority(authority, defaultPort) ?: return null
            return "$scheme://${hostPort.first}:${hostPort.second}"
        }

        private fun splitAuthority(authority: String, defaultPort: Int): Pair<String, Int>? {
            if (authority.startsWith("[")) {
                val close = authority.indexOf(']')
                if (close < 0) return null
                val host = authority.substring(0, close + 1)
                val rest = authority.substring(close + 1)
                if (rest.isEmpty()) return host to defaultPort
                if (!rest.startsWith(":")) return null
                val port = rest.substring(1).toIntOrNull() ?: return null
                return if (port in 1..65535) host to port else null
            }
            val colon = authority.lastIndexOf(':')
            if (colon < 0) return authority to defaultPort
            val host = authority.substring(0, colon)
            val port = authority.substring(colon + 1).toIntOrNull() ?: return null
            return if (host.isNotEmpty() && port in 1..65535) host to port else null
        }

        /** Extracts the absolute photo URL stored in [Summary.stamp], or "" if none. */
        fun photoUrlFromStamp(stamp: String): String {
            val parts = stamp.split('|', limit = 4)
            if (parts.size < 3) return ""
            val third = parts[2].trim()
            if (parts.size == 3 || third.startsWith("http://") || third.startsWith("https://")) {
                return if (parts.size == 3) third else (parts[2] + "|" + parts[3]).trim()
            }
            return parts[3].trim()
        }

        private fun buildStamp(rev: String, imageHash: String, imageUrl: String, provider: String = ""): String {
            val cleanUrl = imageUrl.replace('\n', ' ').trim()
            return if (provider.isEmpty()) cleanPart(rev) + "|" + cleanPart(imageHash) + "|" + cleanUrl
            else cleanPart(rev) + "|" + cleanPart(imageHash) + "|" + cleanPart(provider) + "|" + cleanUrl
        }

        private fun cleanPart(s: String): String = s.replace('|', '_').replace('\n', ' ').trim()

        private fun stableStamp(o: Map<String, Any?>): String =
            String.format(Locale.ROOT, "%08x", Json.write(o, pretty = false).hashCode())

        private fun parse(r: ToqueSite.Reply): Map<String, Any?> = try {
            Json.parse(r.body).obj()
        } catch (_: Exception) {
            emptyMap()
        }

        private fun error(r: ToqueSite.Reply): FeedException = when (r.code) {
            401, 403 -> FeedException(r.code, tr("Jeton refusé par le serveur : vérifiez le jeton"))
            404 -> FeedException(0, tr("Pas de flux personnalisé à cette adresse"))
            in 300..399 -> FeedException(r.code, tr("Le serveur redirige ailleurs : essayez l'adresse en https://"))
            else -> FeedException(r.code, tr("Réponse %d du serveur", r.code))
        }
    }
}

/**
 * Read-only incremental sync with a JSON recipe feed: only changed revisions are fetched,
 * recipes unsupported on the active [RobotProfile] are excluded via [RecipeCompat], and deleted
 * recipes are removed only after a complete listing.
 */
class FeedSync(
    private val client: FeedClient,
    private val store: Store,
    private val robot: () -> RobotProfile = { RobotProfiles.active },
) {

    interface Store {
        /** External recipe id → stamp ([FeedClient.Summary.stamp]) of recipes already saved. */
        var index: Map<String, String>
        fun feedIds(): Set<String>
        fun save(recipes: List<Recipe>)
        fun removeFeedExcept(keep: Set<String>)
        fun listed(keep: Set<String>) {}
    }

    class Result(
        val ok: Boolean,
        val added: Int,
        val updated: Int,
        val removed: Int,
        val skipped: Int,
        val incompatible: Int,
        val message: String,
    )

    class Stopped : Exception()

    fun run(
        stop: () -> Boolean = { false },
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Result {
        val profile = robot()
        val present = store.feedIds()
        val index = HashMap(store.index)
        val listed = LinkedHashMap<String, FeedClient.Summary>()
        val incompatibleIds = HashSet<String>()
        var added = 0
        var updated = 0
        var removed = 0
        var skipped = 0
        var incompatible = 0
        try {
            var total = 0
            var complete = false
            var n = 1
            while (true) {
                if (stop()) throw Stopped()
                val p = client.page(n)
                for (s in p.items) listed[s.id] = s
                total = p.total
                if (p.items.isEmpty() || !p.hasNext) {
                    complete = listed.size >= total
                    break
                }
                if (n >= MAX_PAGES) break
                n++
            }
            val todo = listed.values.filter { s ->
                val tid = FeedRecipes.toqueId(s.id)
                tid != null && (tid !in present || index[s.id] != s.stamp)
            }
            var processed = 0
            var sinceIndexFlush = 0
            var batchSupported = true
            if (todo.isNotEmpty()) onProgress(0, todo.size)
            val batch = ArrayList<Recipe>(BATCH)
            fun flush(forceIndex: Boolean = false) {
                if (batch.isNotEmpty()) {
                    store.save(batch)
                    sinceIndexFlush += batch.size
                    batch.clear()
                    onProgress(processed, todo.size)
                }
                if (sinceIndexFlush > 0 && (forceIndex || sinceIndexFlush >= INDEX_FLUSH_EVERY)) {
                    store.index = HashMap(index)
                    sinceIndexFlush = 0
                }
            }
            var idx = 0
            while (idx < todo.size) {
                if (stop()) {
                    flush(forceIndex = true)
                    throw Stopped()
                }
                val end = minOf(idx + BATCH, todo.size)
                val chunk = todo.subList(idx, end)
                idx = end

                val needIds = chunk.filter { it.inlineRecipe == null }.map { it.id }
                val fetchedBatch: Map<String, Map<String, Any?>>? =
                    if (batchSupported && needIds.size >= 2) {
                        client.recipesBatch(needIds).also { if (it == null) batchSupported = false }
                    } else null

                for (s in chunk) {
                    if (stop()) {
                        flush(forceIndex = true)
                        throw Stopped()
                    }
                    processed++
                    val raw = s.inlineRecipe ?: if (fetchedBatch != null) {
                        fetchedBatch[s.id]
                    } else {
                        try {
                            client.recipe(s.id)
                        } catch (e: FeedClient.FeedException) {
                            if (e.status == 401 || e.status == 403) throw e
                            null
                        }
                    }
                    val r = raw?.let { FeedRecipes.toRecipe(s.id, it, s.image, s.imageHash, s.provider) }
                    if (r == null) {
                        skipped++
                        continue
                    }
                    if (!RecipeCompat.supports(r, profile)) {
                        incompatible++
                        incompatibleIds += s.id
                        continue
                    }
                    if (r.id in present) updated++ else added++
                    index[s.id] = s.stamp
                    batch += r
                    if (batch.size >= BATCH) flush()
                }
                flush()
            }
            flush(forceIndex = true)
            if (todo.isNotEmpty()) onProgress(processed, todo.size)
            if (complete) {
                val keep = HashSet<String>()
                for (id in listed.keys) {
                    if (id in incompatibleIds) continue
                    FeedRecipes.toqueId(id)?.let { keep += it }
                }
                removed = present.count { it !in keep }
                if (removed > 0) store.removeFeedExcept(keep)
                store.listed(keep)
                index.keys.retainAll(listed.keys - incompatibleIds)
                store.index = HashMap(index)
            }
        } catch (e: Stopped) {
            return Result(false, added, updated, removed, skipped, incompatible, tr("Synchro arrêtée"))
        } catch (e: FeedClient.FeedException) {
            return Result(false, added, updated, removed, skipped, incompatible, e.message.orEmpty())
        } catch (e: javax.net.ssl.SSLException) {
            return Result(false, added, updated, removed, skipped, incompatible, tr("Certificat du serveur non reconnu"))
        } catch (e: IOException) {
            return Result(false, added, updated, removed, skipped, incompatible, tr("Serveur injoignable"))
        }
        val parts = ArrayList<String>()
        if (added > 0) parts += tr("%d ajoutée(s)", added)
        if (updated > 0) parts += tr("%d mise(s) à jour", updated)
        if (removed > 0) parts += tr("%d retirée(s)", removed)
        if (incompatible > 0) parts += tr("%d incompatible(s)", incompatible)
        if (skipped > 0) parts += tr("%d illisible(s)", skipped)
        return Result(
            ok = true,
            added = added,
            updated = updated,
            removed = removed,
            skipped = skipped,
            incompatible = incompatible,
            message = if (parts.isEmpty()) tr("Déjà à jour") else parts.joinToString(", "),
        )
    }

    companion object {
        private const val BATCH = 100
        private const val INDEX_FLUSH_EVERY = 500
        /** 1 500 pages of 100: up to 150 000 recipes. */
        private const val MAX_PAGES = 1500
    }
}
