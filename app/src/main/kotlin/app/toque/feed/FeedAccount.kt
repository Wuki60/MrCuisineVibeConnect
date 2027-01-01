package app.toque.feed

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import app.toque.Http
import app.toque.ToqueApp
import app.toque.core.feed.FeedClient
import app.toque.core.feed.FeedRecipes
import app.toque.core.feed.FeedSync
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.recipes.Recipe
import app.toque.core.site.ToqueSite
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * A generic JSON recipe feed (`toque-recettes-1`) linked to the robot: recipes arrive read-only,
 * at night and on demand, with an optional Bearer token kept only on the robot.
 * All network work runs on one background thread; replies come back on the UI thread.
 */
class FeedAccount(private val app: ToqueApp) {
    private val prefs get() = app.prefs
    private val repo get() = app.recipes
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "toque-feed").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val main = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private val listeners = ArrayList<() -> Unit>()
    /** Stamps of the received recipes (id=revision|imageHash|imageUrl), in a separate file. */
    private val indexFile = File(app.filesDir, "feed-index.txt")
    /** External id → absolute photo URL, populated lazily from [indexFile] for on-demand photo loading. */
    @Volatile private var photoUrlsLoaded = false
    private val photoUrls = ConcurrentHashMap<String, String>()
    /** Per-photo lock preventing duplicate concurrent downloads of the same image. */
    private val inflightPhotos = ConcurrentHashMap<String, Any>()
    /** Recently failed photo filenames → timestamp (ms), to avoid hammering a dead URL on every scroll. */
    private val failedPhotos = ConcurrentHashMap<String, Long>()

    private val transport = ToqueSite.Transport { method, url, headers, body ->
        val (code, text) = Http.send(method, url, headers, body, timeoutMs = 30_000, maxBytes = 8 * 1024 * 1024)
        ToqueSite.Reply(code, text)
    }

    /** Sync in progress (button disabled in the settings). */
    val busy: Boolean get() = running.get()
    /** Live progress text during sync, empty when idle. */
    @Volatile var progressText: String = ""
        private set

    private val store = object : FeedSync.Store {
        override var index: Map<String, String>
            get() = readIndex()
            set(v) = writeIndex(v)
        override fun feedIds() = repo.feedIds()
        override fun save(recipes: List<Recipe>) { if (recipes.isNotEmpty() && prefs.feedLinked) repo.upsertAll(recipes, rebuild = false) }
        override fun removeFeedExcept(keep: Set<String>) = repo.removeFeedExcept(keep)
        override fun listed(keep: Set<String>) { if (prefs.feedLinked) repo.forgetStepSettingsExcept(keep) { FeedRecipes.isFeed(it) } }
    }

    fun onChange(l: () -> Unit): () -> Unit {
        listeners += l
        return { listeners -= l }
    }

    private fun changed() = main.post { for (l in ArrayList(listeners)) l() }

    /** Links with a server address and optional bearer token; [done] gets null (linked) or the error message. */
    fun link(url: String, token: String, done: (String?) -> Unit) {
        exec.execute {
            val base = FeedClient.normalize(url)
            val t = token.trim()
            val error = if (base == null) tr("Adresse illisible : par exemple https://recettes.maison.lan") else try {
                // Verify the feed responds cleanly before saving.
                FeedClient(base, t, transport).page(1, 1)
                if (base != prefs.feedUrl) writeIndex(emptyMap())
                prefs.feedUrl = base
                prefs.feedToken = t
                app.log.write("feed", "robot relié à $base")
                null
            } catch (e: FeedClient.FeedException) {
                e.message ?: tr("Erreur")
            } catch (e: javax.net.ssl.SSLException) {
                tr("Certificat du serveur non reconnu : installez sur le robot l'autorité (CA) qui l'a signé.")
            } catch (e: IOException) {
                tr("Serveur injoignable : vérifiez l'adresse et le Wi-Fi.")
            }
            main.post { done(error) }
            changed()
            if (error == null) syncNow()
        }
    }

    /** Unlinks: the feed recipes and their photos leave the robot (they stay on the server). */
    fun unlink() {
        prefs.forgetFeed()
        app.log.write("feed", "robot délié du flux personnalisé")
        changed()
        exec.execute {
            writeIndex(emptyMap())
            repo.removeFeedExcept(emptySet())
            try {
                photos(download = false)
            } catch (_: Exception) {
            }
            changed()
        }
    }

    /** Sync (background thread, blocking): called at night and by the settings button. */
    fun syncNow(): FeedSync.Result? {
        if (!prefs.feedLinked) return null
        if (!running.compareAndSet(false, true)) return null
        changed()
        try {
            val base = prefs.feedUrl
            progressText = tr("Synchronisation en cours…")
            val r = try {
                FeedSync(FeedClient(base, prefs.feedToken, transport), store) { prefs.robot }
                    .run(
                        stop = { !prefs.feedLinked || prefs.feedUrl != base },
                        onProgress = { done, total ->
                            progressText = tr("Synchronisation en cours…") + " ($done / $total)"
                            changed()
                        },
                    )
            } catch (e: Exception) {
                app.log.crash("feed", e)
                FeedSync.Result(false, 0, 0, 0, 0, 0, tr("Flux personnalisé : erreur (%s)", e.message ?: e.toString()))
            }
            if (!prefs.feedLinked) return r
            if (r.added + r.updated + r.removed > 0) repo.refresh()
            val photos = try {
                photos()
            } catch (e: Exception) {
                app.log.crash("feed", e)
                0
            }
            if (photos > 0) repo.photosChanged()
            prefs.feedLastMs = System.currentTimeMillis()
            prefs.feedLastResult = SimpleDateFormat(tr("dd/MM à HH:mm"), I18n.locale).format(Date()) + " : " + r.message
            app.log.write("feed", r.message)
            return r
        } finally {
            progressText = ""
            running.set(false)
            changed()
        }
    }

    fun sync(done: (FeedSync.Result?) -> Unit = {}) {
        exec.execute {
            val r = syncNow()
            main.post { done(r) }
        }
    }

    /**
     * Fetches and caches a single feed photo on demand (used by [app.toque.ui.ImageLoader] and
     * [app.toque.companion.RobotHost]). Safe to call from multiple background threads concurrently.
     */
    fun fetchPhotoNow(name: String): File? {
        if (!prefs.feedLinked || name.isBlank()) return null
        val extId = FeedRecipes.photoExternalId(name) ?: return null
        val dest = File(repo.imagesDir, name)
        if (dest.length() > 0) return dest
        val failedAt = failedPhotos[name]
        if (failedAt != null && System.currentTimeMillis() - failedAt < PHOTO_RETRY_BACKOFF_MS) return null
        val url = photoUrlFor(extId)
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        val lock = inflightPhotos.computeIfAbsent(name) { Any() }
        return try {
            synchronized(lock) {
                if (dest.length() > 0) return dest
                val client = FeedClient(prefs.feedUrl, prefs.feedToken, transport)
                if (savePhoto(url, client.photoHeaders(url), dest)) {
                    failedPhotos.remove(name)
                    repo.photoSaved(name)
                    dest
                } else {
                    failedPhotos[name] = System.currentTimeMillis()
                    null
                }
            }
        } finally {
            inflightPhotos.remove(name, lock)
        }
    }

    private fun photoUrlFor(extId: String): String {
        if (!photoUrlsLoaded) {
            synchronized(photoUrls) {
                if (!photoUrlsLoaded) {
                    for ((k, v) in readIndex()) {
                        val u = FeedClient.photoUrlFromStamp(v)
                        if (u.isNotEmpty()) photoUrls[k] = u
                    }
                    photoUrlsLoaded = true
                }
            }
        }
        return photoUrls[extId].orEmpty()
    }

    /**
     * Photos of feed recipes, reduced to 800 px wide at most and saved as WebP once (a changed
     * image hash or URL changes the filename). Small feeds download missing photos in parallel
     * during sync; large feeds (> [EAGER_PHOTO_LIMIT] missing) load photos lazily on demand via
     * [fetchPhotoNow]. Removed recipe photos are always cleaned up.
     */
    private fun photos(download: Boolean = true): Int {
        if (!repo.loaded) return 0
        val dir = repo.imagesDir
        val urls = readIndex().mapValues { FeedClient.photoUrlFromStamp(it.value) }
        val wanted = HashMap<String, String>()
        if (prefs.feedLinked) for (e in repo.index.entries) {
            val extId = FeedRecipes.externalIdOf(e.id) ?: continue
            if (FeedRecipes.photoExternalId(e.image) == null) continue
            val url = urls[extId].orEmpty()
            if (url.startsWith("http://") || url.startsWith("https://")) wanted[e.image] = url
        }
        var got = 0
        if (download && wanted.isNotEmpty()) {
            val missing = wanted.entries.filter { (name, _) -> File(dir, name).length() <= 0 }
            if (missing.size > EAGER_PHOTO_LIMIT) {
                app.log.write("feed", "${missing.size} photo(s) chargées à la demande")
            } else if (missing.isNotEmpty()) {
                val client = FeedClient(prefs.feedUrl, prefs.feedToken, transport)
                val gotCount = AtomicInteger(0)
                val consecutiveFailed = AtomicInteger(0)
                val stop = AtomicBoolean(false)
                val pool = Executors.newFixedThreadPool(PHOTO_WORKERS) { r ->
                    Thread(r, "toque-feed-photo").apply { priority = Thread.NORM_PRIORITY - 1 }
                }
                try {
                    val futures = missing.map { (name, url) ->
                        pool.submit {
                            if (stop.get() || !prefs.feedLinked) return@submit
                            if (savePhoto(url, client.photoHeaders(url), File(dir, name))) {
                                consecutiveFailed.set(0)
                                gotCount.incrementAndGet()
                                repo.photoSaved(name)
                            } else if (consecutiveFailed.incrementAndGet() >= MAX_CONSECUTIVE_PHOTO_FAILURES) {
                                stop.set(true)
                            }
                        }
                    }
                    for (f in futures) try { f.get() } catch (_: Exception) {}
                } finally {
                    pool.shutdownNow()
                }
                got = gotCount.get()
            }
        }
        dir.listFiles()?.forEach { f ->
            if (FeedRecipes.PHOTO_NAME.matches(f.name) && f.name !in wanted) {
                f.delete()
                repo.photoRemoved(f.name)
            }
        }
        if (got > 0) app.log.write("feed", "$got photo(s) de recettes reçue(s)")
        return got
    }

    /** Photo saved to [dest] as WebP, 800 px wide at most. False if unreadable or unreachable. */
    private fun savePhoto(url: String, headers: Map<String, String>, dest: File): Boolean {
        val bytes = try {
            Http.bytes(url, maxBytes = 6 * 1024 * 1024, headers = headers)
        } catch (e: IOException) {
            return false
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
        val tmp = File(dest.parentFile, dest.name + ".part")
        // Already a valid WebP within the max width: persist verbatim without CPU re-encoding.
        if (isWebp(bytes) && bounds.outWidth <= MAX_WIDTH) {
            FileOutputStream(tmp).use { it.write(bytes) }
            if (tmp.renameTo(dest)) return true
            tmp.delete()
            return false
        }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_WIDTH) sample *= 2
        var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return false
        if (bmp.width > MAX_WIDTH) {
            val scaled = Bitmap.createScaledBitmap(bmp, MAX_WIDTH, bmp.height * MAX_WIDTH / bmp.width, true)
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }
        @Suppress("DEPRECATION")
        FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.WEBP, 82, it) }
        bmp.recycle()
        if (tmp.renameTo(dest)) return true
        tmp.delete()
        return false
    }

    private fun isWebp(bytes: ByteArray): Boolean =
        bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()

    private fun readIndex(): Map<String, String> = try {
        if (!indexFile.exists()) emptyMap() else indexFile.readLines().mapNotNull { line ->
            val k = line.substringBefore('=', "")
            if (k.isEmpty()) null else k to line.substringAfter('=')
        }.toMap()
    } catch (e: IOException) {
        emptyMap()
    }

    private fun writeIndex(v: Map<String, String>) {
        synchronized(photoUrls) {
            photoUrls.clear()
            for ((k, stamp) in v) {
                val u = FeedClient.photoUrlFromStamp(stamp)
                if (u.isNotEmpty()) photoUrls[k] = u
            }
            photoUrlsLoaded = true
        }
        failedPhotos.clear()
        try {
            val tmp = File(indexFile.parentFile, indexFile.name + ".part")
            tmp.writeText(v.entries.joinToString("\n") { "${it.key}=${it.value.replace('\n', ' ')}" })
            if (!tmp.renameTo(indexFile)) {
                indexFile.delete()
                tmp.renameTo(indexFile)
            }
        } catch (e: IOException) {
            app.log.write("feed", "index non écrit : ${e.message}")
        }
    }

    companion object {
        private const val MAX_WIDTH = 800
        private const val MAX_CONSECUTIVE_PHOTO_FAILURES = 5
        private const val PHOTO_WORKERS = 4
        private const val EAGER_PHOTO_LIMIT = 250
        private const val PHOTO_RETRY_BACKOFF_MS = 30_000L
    }
}
