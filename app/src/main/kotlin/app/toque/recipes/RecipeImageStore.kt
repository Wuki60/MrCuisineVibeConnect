package app.toque.recipes

import android.content.Context
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Dossier local des photos de recettes et index en mémoire des fichiers présents.
 * Une fois [scan] effectué, [fileFor] répond sans accès disque pour ne pas ralentir la grille.
 */
internal class RecipeImageStore(private val context: Context) {
    val dir: File by lazy { File(context.filesDir, "images").apply { mkdirs() } }

    /** Noms des photos présentes ; complets une fois [scanned]. */
    private val imageNames: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    @Volatile private var scanned = false

    fun scan() {
        val files = dir.listFiles() ?: return
        for (f in files) if (f.length() > 0) imageNames += f.name
        scanned = true
    }

    fun saved(name: String) {
        imageNames += name
    }

    fun removed(name: String) {
        imageNames -= name
    }

    /**
     * Fichier de la photo [name] (adresse ou nom), ou null. La synchro du site enregistre le nom nu ;
     * les photos copiées de l'appli d'origine peuvent avoir un préfixe. Sans accès disque une fois
     * le dossier lu (la grille l'appelle pour chaque case, sur le fil principal).
     */
    fun fileFor(name: String): File? {
        if (name.isBlank()) return null
        val clean = name.substringAfterLast('/').substringBefore('?')
        if (clean.isEmpty()) return null
        val candidates = arrayOf(clean, "large-$clean", "small-$clean")
        if (scanned) {
            for (c in candidates) if (c in imageNames) return File(dir, c)
            return null
        }
        for (c in candidates) {
            val f = File(dir, c)
            if (f.exists() && f.length() > 0) return f
        }
        return null
    }
}
