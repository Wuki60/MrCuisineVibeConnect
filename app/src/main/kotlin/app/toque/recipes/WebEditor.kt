package app.toque.recipes

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.toque.ToqueApp
import app.toque.companion.LanAddress
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.ThermomixImport
import app.toque.core.recipes.UserRecipes
import app.toque.core.recipes.WebEditorBridge
import app.toque.core.recipes.WebEditorServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.util.concurrent.Executors

/**
 * Pont Android pour l'éditeur web local et l'importateur Thermomix ([WebEditorServer]).
 * Démarre ou s'arrête selon [app.toque.Prefs.webEditorEnabled].
 */
object WebEditor {
    data class State(val running: Boolean = false, val error: String = "")

    private var server: WebEditorServer? = null
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "toque-webeditor").apply { isDaemon = true } }

    @Volatile var state: State = State()
        private set

    val running: Boolean get() = state.running
    val error: String get() = state.error
    val port: Int get() = WebEditorServer.DEFAULT_PORT

    fun apply(app: ToqueApp, done: (() -> Unit)? = null) {
        exec.execute {
            try {
                if (app.prefs.webEditorEnabled) {
                    val s = server ?: WebEditorServer(Bridge(app)).also { server = it }
                    s.start()
                    state = State(running = s.running, error = "")
                } else {
                    server?.stop()
                    server = null
                    state = State(running = false, error = "")
                }
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                app.log.write("editeur", "démarrage impossible : $msg")
                try { server?.stop() } catch (_: Throwable) {}
                server = null
                state = State(running = false, error = msg)
            }
            done?.invoke()
        }
    }

    fun urls(): List<String> = listOfNotNull(LanAddress.ipv4()?.let { "http://$it:$port" })

    private class Bridge(private val app: ToqueApp) : WebEditorBridge {
        override val accessCode: String get() = app.prefs.webEditorCode

        override fun listUserRecipes(): List<Recipe> =
            app.recipes.index.entries.filter { UserRecipes.isValidUserId(it.id) }.mapNotNull { app.recipes.get(it.id) }

        override fun getRecipe(id: String): Recipe? =
            if (UserRecipes.isValidUserId(id)) app.recipes.get(id) else null

        private fun safeImageFile(id: String): File? {
            if (!UserRecipes.isValidUserId(id)) return null
            val dir = app.recipes.imagesDir.canonicalFile
            val f = File(dir, "$id.jpg").canonicalFile
            return if (f.parentFile == dir) f else null
        }

        override fun readImage(id: String): ByteArray? {
            val f = safeImageFile(id) ?: return null
            if (!f.isFile || f.length() > 4 * 1024 * 1024) return null
            return try { f.readBytes() } catch (_: Exception) { null }
        }

        override fun saveRecipe(recipe: Recipe, imageUrl: String?, removeImage: Boolean): String? {
            if (!UserRecipes.isValidUserId(recipe.id)) throw IllegalArgumentException("Invalid recipe ID")
            var finalRecipe = recipe
            var warning: String? = null
            val dest = safeImageFile(recipe.id)
            if (removeImage && dest != null) {
                dest.delete()
                finalRecipe = finalRecipe.copy(image = "")
            } else if (!imageUrl.isNullOrBlank() && dest != null) {
                try {
                    val raw = fetchSafeBytes(imageUrl, 4 * 1024 * 1024, "image/*,*/*")
                    saveValidatedJpeg(raw, dest)
                    finalRecipe = finalRecipe.copy(image = dest.name)
                } catch (e: Exception) {
                    warning = "Photo could not be downloaded (${e.message}); existing photo kept."
                    app.log.write("editeur", "photo ignorée : ${e.message}")
                }
            }
            app.recipes.saveUser(finalRecipe)
            return warning
        }

        override fun deleteRecipe(id: String) {
            if (!UserRecipes.isValidUserId(id)) throw IllegalArgumentException("Invalid recipe ID")
            app.recipes.deleteUser(id)
            safeImageFile(id)?.delete()
        }

        override fun fetchUrl(url: String): String {
            val bytes = fetchSafeBytes(url, 2 * 1024 * 1024, "text/html,application/xhtml+xml,*/*")
            return String(bytes, Charsets.UTF_8)
        }

        /**
         * Téléchargeur unique durci contre le SSRF :
         *  - redirections manuelles bornées (max 5) avec revalidation complète à chaque saut ;
         *  - résolution DNS explicite et contrôle de TOUTES les adresses IPv4/IPv6 résolues ;
         *  - aucun proxy, délai total borné (20 s), taille maximale stricte.
         */
        private fun fetchSafeBytes(startUrl: String, maxBytes: Int, accept: String): ByteArray {
            var current = startUrl.trim()
            val deadlineNs = System.nanoTime() + 20_000_000_000L
            for (hop in 0..5) {
                if (!ThermomixImport.isAllowedPublicUrl(current)) throw IOException("URL refusée")
                val uri = URI(current)
                val host = uri.host ?: throw IOException("Hôte manquant")
                val addrs = InetAddress.getAllByName(host)
                if (addrs.isEmpty() || addrs.any { !ThermomixImport.isPublicInetAddress(it) }) {
                    throw IOException("Adresse réseau non publique refusée")
                }
                val remainMs = ((deadlineNs - System.nanoTime()) / 1_000_000L).toInt()
                if (remainMs <= 0) throw IOException("Délai dépassé")
                val conn = (URL(current).openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
                    connectTimeout = minOf(8_000, remainMs)
                    readTimeout = minOf(12_000, remainMs)
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; Toque/1.0)")
                    setRequestProperty("Accept", accept)
                }
                try {
                    val code = conn.responseCode
                    if (code in listOf(301, 302, 303, 307, 308)) {
                        val loc = conn.getHeaderField("Location") ?: throw IOException("Redirection sans destination")
                        current = uri.resolve(loc).toString()
                        continue
                    }
                    if (code !in 200..299) throw IOException("HTTP $code")
                    val buf = ByteArray(16 * 1024)
                    val out = ByteArrayOutputStream()
                    conn.inputStream.use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (out.size() + n > maxBytes) throw IOException("Réponse trop grande")
                            out.write(buf, 0, n)
                        }
                    }
                    return out.toByteArray()
                } finally {
                    conn.disconnect()
                }
            }
            throw IOException("Trop de redirections")
        }

        private fun saveValidatedJpeg(raw: ByteArray, dest: File) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            if (bounds.outWidth !in 16..8192 || bounds.outHeight !in 16..8192)
                throw IOException("Image invalide")
            var sample = 1
            while (bounds.outWidth / sample > 1200 || bounds.outHeight / sample > 1200) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: throw IOException("Décodage image impossible")
            val dir = dest.parentFile ?: throw IOException("Dossier images manquant")
            dir.mkdirs()
            val tmp = File.createTempFile("img-", ".tmp", dir)
            try {
                FileOutputStream(tmp).use { out ->
                    if (!bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)) throw IOException("Encodage JPEG impossible")
                }
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                }
            } finally {
                bmp.recycle()
                tmp.delete()
            }
        }

        override fun log(message: String) = app.log.write("editeur", message)
    }
}
