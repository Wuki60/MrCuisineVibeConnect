package app.toque.recipes

import android.database.sqlite.SQLiteDatabase
import android.os.Handler
import app.toque.core.recipes.CommunityRecipes
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeAdjustments
import app.toque.core.recipes.SearchIndex
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch

/**
 * État personnel de l'utilisateur (favoris, historique de cuisson, adaptations des recettes),
 * gardé en mémoire pour répondre sans accès disque et persisté en arrière-plan via [RecipeDb].
 */
internal class UserRecipeState(
    private val db: RecipeDb,
    private val main: Handler,
    private val onExec: ((SQLiteDatabase) -> Unit) -> Unit,
    private val isExecThread: () -> Boolean,
) {
    private val favorites = HashSet<String>()
    /** Dernière demande d'étoile par recette, tant que son écriture n'est pas finie (sous le verrou de [favorites]). */
    private val favoriteAsked = HashMap<String, Long>()
    private var favoriteSeq = 0L

    private val cooked = ConcurrentHashMap<String, RecipeRepo.Usage>()

    /** Adaptations personnelles (note, quantités, pesées), par identifiant de recette. */
    private val adjustments = ConcurrentHashMap<String, RecipeAdjustments>()
    private val adjustmentsLock = Any()
    /** Adaptations modifiées en mémoire avant la fin du préchargement ou d'une écriture en cours. */
    private val adjustmentsAsked = HashMap<String, Long>()
    private val adjustmentsTouched = HashSet<String>()
    private var adjustmentsSeq = 0L
    @Volatile private var adjustmentsLoaded = false
    @Volatile private var userStateLoaded = false
    private val adjustmentsReady = CountDownLatch(1)
    private val adjustedListeners = ArrayList<(String) -> Unit>()

    /** Préchargement initial sur le fil d'arrière-plan ; débloque toujours les appelants en attente. */
    fun preload(openDb: () -> SQLiteDatabase) {
        try {
            load(openDb(), force = false)
        } catch (_: Exception) {
            // La base sera relue au premier load()/reloadNow() ; ne pas bloquer adjustmentsOf().
        } finally {
            adjustmentsReady.countDown()
        }
    }

    /** Débloque d'éventuelles lectures en attente lors de la fermeture du dépôt. */
    fun releaseWaiters() {
        adjustmentsReady.countDown()
    }

    fun load(sqlDb: SQLiteDatabase, force: Boolean) {
        if (!force && userStateLoaded) return
        loadAdjustments(sqlDb, force)
        val favs = db.readFavorites(sqlDb)
        synchronized(favorites) {
            // Un appui récent dont l'écriture est encore en vol reste prioritaire.
            val keepOn = HashSet<String>()
            val keepOff = HashSet<String>()
            for (id in favoriteAsked.keys) {
                if (id in favorites) keepOn += id else keepOff += id
            }
            favorites.clear()
            favorites += favs
            favorites += keepOn
            favorites -= keepOff
        }
        val usage = db.readCooked(sqlDb)
        cooked.clear()
        cooked.putAll(usage)
        userStateLoaded = true
    }

    private fun loadAdjustments(sqlDb: SQLiteDatabase, force: Boolean) {
        if (!force && adjustmentsLoaded) return
        val loaded = db.readAdjustments(sqlDb)
        synchronized(adjustmentsLock) {
            if (!force && adjustmentsLoaded) return
            if (force) {
                val pendingIds = HashSet<String>(adjustmentsAsked.keys).apply { addAll(adjustmentsTouched) }
                val keep = HashMap<String, RecipeAdjustments>()
                for (id in pendingIds) adjustments[id]?.let { keep[id] = it }
                adjustments.clear()
                adjustments.putAll(loaded)
                for (id in pendingIds) {
                    val v = keep[id]
                    if (v == null) adjustments.remove(id) else adjustments[id] = v
                }
            } else {
                for ((id, a) in loaded) {
                    if (id !in adjustmentsTouched && id !in adjustmentsAsked) adjustments[id] = a
                }
                adjustmentsTouched.clear()
            }
            adjustmentsLoaded = true
            adjustmentsReady.countDown()
        }
    }

    // ------------------------------------------------------------------ adaptations

    /** Adaptations de l'utilisateur pour [id] ; ne lance jamais de SQLite directement sur le fil appelant. */
    fun adjustmentsOf(id: String): RecipeAdjustments {
        if (!adjustmentsLoaded) {
            val touched = synchronized(adjustmentsLock) { id in adjustmentsTouched || id in adjustmentsAsked }
            if (!touched) {
                if (isExecThread()) {
                    loadAdjustments(db.writable, force = false)
                } else {
                    try {
                        adjustmentsReady.await()
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
            }
        }
        return adjustments[id] ?: RecipeAdjustments()
    }

    fun onAdjusted(l: (String) -> Unit): () -> Unit {
        synchronized(adjustedListeners) { adjustedListeners += l }
        return { synchronized(adjustedListeners) { adjustedListeners -= l } }
    }

    fun notifyAdjusted(id: String) = main.post {
        val copy = synchronized(adjustedListeners) { ArrayList(adjustedListeners) }
        for (l in copy) l(id)
    }

    fun setAdjustments(id: String, a: RecipeAdjustments) {
        val seq: Long
        synchronized(adjustmentsLock) {
            seq = ++adjustmentsSeq
            adjustmentsAsked[id] = seq
            if (!adjustmentsLoaded) adjustmentsTouched += id
            if (a.isEmpty) adjustments.remove(id) else adjustments[id] = a
        }
        notifyAdjusted(id)
        onExec { sqlDb ->
            loadAdjustments(sqlDb, force = false)
            db.writeAdjustments(sqlDb, id, a)
            synchronized(adjustmentsLock) {
                if (adjustmentsAsked[id] == seq) {
                    adjustmentsAsked.remove(id)
                    adjustmentsTouched.remove(id)
                }
            }
        }
    }

    /**
     * Remplace en mémoire et dans la base les adaptations [old] de [id] par [next] (fil des recettes),
     * seulement si personne ne les a changées entre-temps (un appui sur l'écran passe avant).
     */
    private fun replaceAdjustments(sqlDb: SQLiteDatabase, id: String, old: RecipeAdjustments, next: RecipeAdjustments) {
        val updated = synchronized(adjustmentsLock) {
            if (id in adjustmentsAsked) return@synchronized false
            if (adjustments[id] != old) return@synchronized false
            if (next.isEmpty) adjustments.remove(id) else adjustments[id] = next
            true
        }
        if (!updated) return
        db.writeAdjustments(sqlDb, id, next)
        notifyAdjusted(id)
    }

    /** Recettes reçues à nouveau : les réglages d'étapes dont le texte a changé ne serviront plus (fil des recettes). */
    fun pruneStepSettings(sqlDb: SQLiteDatabase, recipes: List<Recipe>) {
        if (adjustments.isEmpty() && adjustmentsLoaded) return
        loadAdjustments(sqlDb, force = false)
        for (r in recipes) {
            val a = adjustments[r.id] ?: continue
            val next = a.keepingStepsOf(r)
            if (next != a) replaceAdjustments(sqlDb, r.id, a, next)
        }
    }

    fun forgetStepSettingsExcept(sqlDb: SQLiteDatabase, keep: Set<String>, belongs: (String) -> Boolean) {
        loadAdjustments(sqlDb, force = false)
        val snapshot = synchronized(adjustmentsLock) { HashMap(adjustments) }
        for ((id, a) in snapshot) {
            if (a.steps.isEmpty() || id in keep || !belongs(id)) continue
            replaceAdjustments(sqlDb, id, a, a.copy(steps = emptyMap()))
        }
    }

    // ------------------------------------------------------------------ favoris

    fun isFavorite(id: String): Boolean = synchronized(favorites) { id in favorites }

    fun snapshotFavorites(): Set<String> = synchronized(favorites) { HashSet(favorites) }

    fun communityFavorites(): Set<String> =
        synchronized(favorites) { favorites.filterTo(HashSet()) { CommunityRecipes.isCommunity(it) } }

    /**
     * Met les étoiles [changes] en mémoire (liste des favoris et index) et rend le numéro de cette demande.
     * Avec [asked], le numéro d'une demande déjà faite (son écriture vient de finir) : seulement les recettes
     * dont l'étoile n'a pas été touchée depuis, pour qu'une écriture en retard ne revienne pas sur un appui
     * plus récent.
     */
    fun applyFavorites(changes: Map<String, Boolean>, asked: Long?, index: SearchIndex): Long = synchronized(favorites) {
        val seq = asked ?: ++favoriteSeq
        for ((id, on) in changes) {
            if (asked == null) favoriteAsked[id] = seq
            else if (favoriteAsked[id] != seq) continue
            else favoriteAsked.remove(id)
            if (on) favorites += id else favorites -= id
            index.entry(id)?.favorite = on
        }
        seq
    }

    fun persistFavorite(sqlDb: SQLiteDatabase, id: String, favorite: Boolean, asked: Long, indexProvider: () -> SearchIndex) {
        db.writeFavorite(sqlDb, id, favorite)
        // Un premier chargement passé entre-temps a relu les favoris de la base : on réapplique.
        applyFavorites(mapOf(id to favorite), asked, indexProvider())
    }

    fun persistFavorites(sqlDb: SQLiteDatabase, changes: Map<String, Boolean>, asked: Long, indexProvider: () -> SearchIndex) {
        db.writeFavorites(sqlDb, changes)
        // Un premier chargement passé entre-temps a relu les favoris de la base : on réapplique.
        applyFavorites(changes, asked, indexProvider())
    }

    // ------------------------------------------------------------------ cuissons & suppression

    fun markCooked(sqlDb: SQLiteDatabase, id: String, now: Long) {
        load(sqlDb, force = false)
        val u = cooked[id]
        val next = RecipeRepo.Usage((u?.count ?: 0) + 1, now)
        db.writeCooked(sqlDb, id, next)
        cooked[id] = next
    }

    fun usage(id: String): RecipeRepo.Usage? = cooked[id]

    fun recentIds(index: SearchIndex, limit: Int): List<String> =
        cooked.entries.filter { index.entry(it.key) != null }.sortedByDescending { it.value.lastMs }.take(limit).map { it.key }

    fun mostCookedIds(index: SearchIndex, limit: Int): List<String> =
        cooked.entries.filter { index.entry(it.key) != null }
            .sortedWith(compareByDescending<Map.Entry<String, RecipeRepo.Usage>> { it.value.count }.thenByDescending { it.value.lastMs })
            .take(limit).map { it.key }

    fun clearForDeletedUser(id: String) {
        synchronized(adjustmentsLock) {
            adjustmentsAsked.remove(id)
            if (!adjustmentsLoaded) adjustmentsTouched += id else adjustmentsTouched.remove(id)
            adjustments.remove(id)
        }
        cooked.remove(id)
        synchronized(favorites) {
            favoriteAsked.remove(id)
            favorites -= id
        }
    }

    fun finishDeletedUser(id: String) {
        synchronized(adjustmentsLock) {
            if (id !in adjustmentsAsked) adjustmentsTouched.remove(id)
        }
    }

    /**
     * Favoris et adaptations des recettes retirées ([gone] : id → titre), reportés sur la recette
     * restante de même titre : passer des recettes de l'appli d'origine à celles du site (ou
     * l'inverse) ne les fait pas disparaître. Les anciennes lignes restent, pour un retour en arrière.
     */
    fun carryOver(sqlDb: SQLiteDatabase, gone: Map<String, String>, titles: Map<String, String>, readRecipe: (String) -> Recipe?) {
        if (gone.isEmpty()) return
        loadAdjustments(sqlDb, force = false)
        val favs = db.readFavorites(sqlDb)
        val usage = HashMap(db.readCooked(sqlDb))
        val wanted = gone.filterKeys { it in favs || adjustments.containsKey(it) || usage.containsKey(it) }
        if (wanted.isEmpty()) return
        val byTitle = HashMap<String, String>()
        // getOrPut et non putIfAbsent : HashMap.putIfAbsent n'existe pas sur Android 6 (API 23).
        for ((id, title) in titles) byTitle.getOrPut(RecipeAdjustments.titleKey(title)) { id }
        for ((id, title) in wanted) {
            val target = byTitle[RecipeAdjustments.titleKey(title)] ?: continue
            if (target == id) continue
            if (id in favs) db.writeFavorite(sqlDb, target, true)
            usage[id]?.let { u ->
                val t = usage[target]
                val merged = RecipeRepo.Usage(u.count + (t?.count ?: 0), maxOf(u.lastMs, t?.lastMs ?: 0L))
                usage[target] = merged
                db.writeCooked(sqlDb, target, merged)
                // Déplacé, pas copié : des allers-retours entre sources ne gonflent pas le compte.
                db.deleteCooked(sqlDb, id)
                usage.remove(id)
            }
            adjustments[id]?.let { a ->
                val r = readRecipe(target) ?: return@let
                val merged = a.carriedTo(r, adjustments[target] ?: RecipeAdjustments())
                if (merged.isEmpty) return@let
                synchronized(adjustmentsLock) {
                    adjustments[target] = merged
                }
                db.writeAdjustments(sqlDb, target, merged)
            }
        }
    }
}
