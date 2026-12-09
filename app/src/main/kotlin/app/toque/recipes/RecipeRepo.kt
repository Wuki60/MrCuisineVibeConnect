package app.toque.recipes

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import app.toque.Logbook
import app.toque.core.mealie.MealieRecipes
import app.toque.core.recipes.CommunityRecipes
import app.toque.core.recipes.IndexedRecipe
import app.toque.core.recipes.OwnStepSettings
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeAdjustments
import app.toque.core.recipes.RecipeProblem
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.SearchIndex
import app.toque.core.recipes.SearchWords
import app.toque.core.recipes.SettingAuthor
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.UserRecipes
import app.toque.core.recipes.adjusted
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Façade du dépôt local de recettes : coordonne la base SQLite ([RecipeDb]), le cache mémoire,
 * les changements en attente ([pending]), l'état personnel ([UserRecipeState]) et les photos ([RecipeImageStore]).
 * L'appli fonctionne entièrement hors ligne ; seule la synchro passe par le réseau.
 */
class RecipeRepo(context: Context, private val log: Logbook? = null) {
    private val db = RecipeDb(context, log)
    private val images = RecipeImageStore(context)

    /** Cache mémoire borné des recettes décodées : évite de relire SQLite et redécoder le JSON sur le fil principal. */
    private val cacheLock = Any()
    private val recipeCache = LruCache<String, Recipe>(24)
    private var cacheVersion = 0L

    @Volatile private var execThread: Thread? = null
    private val exec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "toque-recettes").apply {
            priority = Thread.NORM_PRIORITY - 1
            execThread = this
        }
    }
    /** Lectures ponctuelles hors du fil appelant et sans attendre un long chargement sur [exec]. */
    @Volatile private var readExecThread: Thread? = null
    private val readExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "toque-lecture").apply {
            priority = Thread.NORM_PRIORITY - 1
            readExecThread = this
        }
    }
    /** Mises à jour de l'index en mémoire (recette perso enregistrée) sans attendre la base. */
    private val memo = Executors.newSingleThreadExecutor { r -> Thread(r, "toque-index") }
    private val main = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<() -> Unit>()

    private val userState = UserRecipeState(
        db = db,
        main = main,
        onExec = { block ->
            try {
                exec.execute { block(db.writable) }
            } catch (_: RejectedExecutionException) {
            }
        },
        isExecThread = { Thread.currentThread() === execThread },
    )

    @Volatile var index: SearchIndex = SearchIndex.of(emptyList(), false)
        private set
    @Volatile var loaded = false
        private set
    /** Recettes enregistrées mais pas faisables sur le robot choisi : pas montrées (voir [app.toque.core.robot.RecipeCompat]). */
    @Volatile var hiddenCount = 0
        private set

    /** Une recette cuisinée [count] fois, la dernière à [lastMs]. */
    class Usage(val count: Int, val lastMs: Long)

    /**
     * Recette perso enregistrée ou supprimée en mémoire avant que la base ne l'ait écrite ; gardée
     * jusqu'à ce qu'un index lu dans la base après cette écriture soit en place. [recipe] null : supprimée.
     */
    private class Change(
        val seq: Long,
        val id: String,
        val recipe: Recipe?,
        val indexed: IndexedRecipe?,
        @Volatile var written: Boolean = false,
    )
    private val lock = Any()
    private val pending = ArrayList<Change>()
    private var lastSeq = 0L
    /** Dernier changement écrit dans la base (fil des recettes). */
    @Volatile private var writtenSeq = 0L
    private var publishedSeq = 0L

    private val loadRequested = AtomicBoolean(false)
    @Volatile private var loadStartMs = 0L

    /** Essais : index construits (liste courte ou complète) ; appelé avant la lecture complète ; après chaque lot de fiches. */
    internal val builds = AtomicInteger()
    internal var beforeFullLoad: (() -> Unit)? = null
    internal var afterBackfillChunk: ((Int) -> Unit)? = null
    /** Essais : le dernier chargement a dû relire toutes les recettes (fiches indisponibles). */
    @Volatile internal var usedFallback = false
        private set

    val imagesDir: File get() = images.dir

    init {
        // Préchargement des adaptations et favoris dès la création du dépôt, avant toute tâche lourde.
        exec.execute { userState.preload { db.writable } }
    }

    fun onChange(l: () -> Unit): () -> Unit {
        synchronized(listeners) { listeners += l }
        return { synchronized(listeners) { listeners -= l } }
    }

    private fun notifyChanged() = main.post {
        val copy = synchronized(listeners) { ArrayList(listeners) }
        for (l in copy) l()
    }

    /** Premier chargement du catalogue (une seule fois par processus, même si l'écran est recréé). */
    fun load() {
        if (!loadRequested.compareAndSet(false, true)) return
        loadStartMs = SystemClock.elapsedRealtime()
        exec.execute { firstLoad() }
    }

    private fun firstLoad() {
        val sqlDb = db.writable
        userState.load(sqlDb, force = false)
        val snap = synchronized(lock) { writtenSeq }
        val (light, stats, error) = try {
            val prepared = db.prepareSummaries(sqlDb, afterBackfillChunk)
            val res = db.readSummaries(sqlDb, withBody = false)
            Triple(SearchIndex.of(res.entries, false), prepared to res.hiddenCount, null)
        } catch (e: Exception) {
            Triple(null, 0 to 0, e)
        }
        if (light == null) {
            val legacy = db.readLegacyIndex(sqlDb)
            hiddenCount = legacy.hiddenCount
            publish(legacy.index, snap)
            usedFallback = true
            log?.write("recettes", "catalogue prêt en ${since(loadStartMs)} (${index.entries.size} recettes, index de secours : $error)")
            exec.execute { images.scan() }
            return
        }
        usedFallback = false
        hiddenCount = stats.second
        publish(light, snap)
        val note = if (stats.first > 0) ", ${stats.first} fiches préparées pour la recherche" else ""
        log?.write("recettes", "catalogue prêt en ${since(loadStartMs)} (${light.entries.size} recettes$note)")
        exec.execute {
            images.scan()
            try {
                beforeFullLoad?.invoke()
                val s = synchronized(lock) { writtenSeq }
                val res = db.readSummaries(sqlDb, withBody = true)
                val full = SearchIndex.of(res.entries, true)
                hiddenCount = res.hiddenCount
                publish(full, s)
                log?.write("recettes", "recherche complète prête en ${since(loadStartMs)} (${full.entries.size} recettes)")
            } catch (e: Exception) {
                log?.write("recettes", "recherche complète impossible : $e")
            }
        }
    }

    /** Recharge l'index après des écritures de la synchro : directement l'index complet (pas de retour aux titres seuls). */
    private fun reloadNow() {
        evictCache()
        val sqlDb = db.writable
        userState.load(sqlDb, force = true)
        val snap = synchronized(lock) { writtenSeq }
        val built = try {
            db.prepareSummaries(sqlDb, afterBackfillChunk)
            val res = db.readSummaries(sqlDb, withBody = true)
            hiddenCount = res.hiddenCount
            SearchIndex.of(res.entries, true).also { usedFallback = false }
        } catch (e: Exception) {
            log?.write("recettes", "index de secours : $e")
            usedFallback = true
            val legacy = db.readLegacyIndex(sqlDb)
            hiddenCount = legacy.hiddenCount
            legacy.index
        }
        publish(built, snap)
        images.scan()
    }

    /** Met [built] en place avec les favoris et les changements pas encore écrits quand il a été lu. */
    private fun publish(built: SearchIndex, snap: Long) {
        builds.incrementAndGet()
        synchronized(lock) {
            if (snap > publishedSeq) publishedSeq = snap
            val it = pending.iterator()
            while (it.hasNext()) {
                val c = it.next()
                // Un changement en échec (!written) reste en mémoire même si un autre plus récent a réussi.
                if (c.written && c.seq <= snap) it.remove()
            }
            index = withPending(built).also { ix -> ix.applyFavorites(userState.snapshotFavorites()) }
            loaded = true
        }
        notifyChanged()
    }

    /** [ix] avec les recettes perso enregistrées ou supprimées en attente (sous [lock]). */
    private fun withPending(ix: SearchIndex): SearchIndex {
        if (pending.isEmpty()) return ix
        val last = LinkedHashMap<String, Change>()
        for (c in pending) last[c.id] = c
        val upserts = ArrayList<IndexedRecipe>()
        val removed = ArrayList<String>()
        for (c in last.values) if (c.indexed != null) upserts += c.indexed else removed += c.id
        return ix.withChanges(upserts, removed)
    }

    private fun since(startMs: Long): String =
        String.format(Locale.FRANCE, "%.1f s", (SystemClock.elapsedRealtime() - startMs) / 1000.0)

    // ------------------------------------------------------------------ cache mémoire

    private fun putCache(id: String, r: Recipe) {
        synchronized(cacheLock) {
            cacheVersion++
            recipeCache.put(id, r)
        }
    }

    private fun invalidateCache(ids: Collection<String>) {
        if (ids.isEmpty()) return
        synchronized(cacheLock) {
            cacheVersion++
            for (id in ids) recipeCache.remove(id)
        }
    }

    private fun evictCache() {
        synchronized(cacheLock) {
            cacheVersion++
            recipeCache.evictAll()
        }
    }

    private fun bumpCacheVersion() {
        synchronized(cacheLock) {
            cacheVersion++
        }
    }

    // ------------------------------------------------------------------ lecture

    val count: Int get() = index.entries.size

    /** Changement pas encore écrit pour [id], ou null. */
    private fun pendingFor(id: String): Change? = synchronized(lock) {
        pending.lastOrNull { it.id == id }?.takeIf { !it.written }
    }

    private fun readRecipeOffCaller(id: String): Recipe? {
        if (Thread.currentThread() === readExecThread) return db.readRecipe(id)
        return try {
            readExec.submit<Recipe?> { db.readRecipe(id) }.get()
        } catch (_: RejectedExecutionException) {
            null
        }
    }

    /** Lecture d'une recette (rapide : cache mémoire LRU, sinon lecture SQLite sur [readExec]). */
    fun get(id: String): Recipe? {
        var attempt = 0
        while (true) {
            pendingFor(id)?.let { return it.recipe?.copy(favorite = isFavorite(id)) }
            val (cached, version) = synchronized(cacheLock) { recipeCache.get(id) to cacheVersion }
            if (cached != null) return cached.copy(favorite = isFavorite(id))
            val r = readRecipeOffCaller(id)
            pendingFor(id)?.let { return it.recipe?.copy(favorite = isFavorite(id)) }
            synchronized(cacheLock) {
                if (cacheVersion == version || attempt >= 3) {
                    if (cacheVersion == version && r != null) recipeCache.put(id, r)
                    return r?.copy(favorite = isFavorite(id))
                }
            }
            attempt++
        }
    }

    /** La recette avec les adaptations de l'utilisateur (quantités et pesées corrigées). */
    fun getAdjusted(id: String): Recipe? = get(id)?.let { it.adjusted(adjustmentsOf(it.id)) }

    // ------------------------------------------------------------------ adaptations & favoris

    /** Adaptations de l'utilisateur pour cette recette. Conservées d'une synchronisation à l'autre. */
    fun adjustmentsOf(id: String): RecipeAdjustments = userState.adjustmentsOf(id)

    /** Adaptations d'une recette changées (page de la recette, ou téléphone) ; rappel sur le fil principal. */
    fun onAdjusted(l: (String) -> Unit): () -> Unit = userState.onAdjusted(l)

    fun setAdjustments(id: String, a: RecipeAdjustments) = userState.setAdjustments(id, a)

    /**
     * Le réglage du propriétaire [machine] (null : aucun) pour l'étape [index] de la recette [id], tapé
     * par [by] ; null si enregistré, sinon le refus ([OwnStepSettings.problem], la règle de l'éditeur
     * d'étape des recettes perso). Rien n'est enregistré sur un refus.
     */
    fun setStepSetting(id: String, index: Int, machine: StepMachine?, by: SettingAuthor = SettingAuthor.ROBOT): RecipeProblem? {
        val r = get(id) ?: return RecipeProblem(OwnStepSettings.NOT_ALLOWED, "steps", index, OwnStepSettings.NOT_ALLOWED)
        OwnStepSettings.problem(r, index, machine)?.let { return it }
        setAdjustments(id, adjustmentsOf(id).withStep(r, index, machine, by))
        return null
    }

    /**
     * « J'ai vérifié ce réglage » à la cuisson guidée, à l'étape [index] de la recette [id] : le réglage du
     * propriétaire venu d'un téléphone, s'il est toujours [machine], devient le sien (comme tapé sur le robot :
     * plus « à vérifier »). Rien d'autre ne change ; un réglage qui ne passe plus la règle reste tel quel.
     */
    fun confirmStepSetting(id: String, index: Int, machine: StepMachine?) {
        val r = get(id) ?: return
        if (machine == null || !OwnStepSettings.appliesTo(r)) return
        val a = adjustmentsOf(id)
        val o = OwnStepSettings.owned(r, a)[index] ?: return
        if (o.trusted || o.machine != machine || OwnStepSettings.problem(r, index, machine) != null) return
        setAdjustments(id, a.withStep(r, index, machine, SettingAuthor.ROBOT))
    }

    /** L'étape [index] de la recette [id] revient au réglage de la recette. */
    fun clearStepSetting(id: String, index: Int) {
        val r = get(id) ?: return
        val a = adjustmentsOf(id)
        val next = a.withoutStep(r, index)
        if (next != a) setAdjustments(id, next)
    }

    /**
     * Liste complète d'une source reçue ([belongs] : ses identifiants ; [keep] : toutes ses recettes) :
     * les réglages d'étapes des recettes de cette source qui n'y sont plus partent. Notes et quantités restent.
     */
    fun forgetStepSettingsExcept(keep: Set<String>, belongs: (String) -> Boolean) {
        exec.submit { userState.forgetStepSettingsExcept(db.writable, keep, belongs) }.get()
    }

    fun isFavorite(id: String): Boolean = userState.isFavorite(id)

    /** Étoile touchée : en mémoire tout de suite (liste Favoris et tuile exactes), écrite en arrière-plan, sans reconstruire l'index. */
    fun setFavorite(id: String, favorite: Boolean) {
        val asked = userState.applyFavorites(mapOf(id to favorite), null, index)
        notifyChanged()
        exec.execute {
            userState.persistFavorite(db.writable, id, favorite, asked) { index }
        }
    }

    /**
     * Plusieurs favoris d'un coup (favoris du compte toqueapp.org) : en mémoire tout de suite, écrits en une
     * transaction, sans reconstruire l'index. Attend l'écriture (fil d'arrière-plan seulement).
     */
    fun setFavorites(changes: Map<String, Boolean>) {
        if (changes.isEmpty()) return
        val asked = userState.applyFavorites(changes, null, index)
        notifyChanged()
        exec.submit {
            userState.persistFavorites(db.writable, changes, asked) { index }
        }.get()
    }

    /** Favoris parmi les recettes de la communauté. */
    fun communityFavorites(): Set<String> = userState.communityFavorites()

    // ------------------------------------------------------------------ écritures

    /**
     * Remplace tout le catalogue Lidl par l'import du jour (miroir de l'appli d'origine).
     * Les favoris sont conservés ; ceux marqués dans l'appli d'origine sont ajoutés.
     * Les recettes perso, celles de la communauté (toqueapp.org) et celles de Mealie restent.
     */
    fun replaceAll(recipes: List<Recipe>) {
        exec.submit { replaceAllNow(recipes) }.get()
    }

    private fun replaceAllNow(recipes: List<Recipe>) {
        val sqlDb = db.writable
        val before = db.readTitles(sqlDb)
        db.inTransaction(sqlDb) {
            db.deleteLidlRecipes(sqlDb)
            val now = System.currentTimeMillis()
            for (r in recipes) {
                db.writeRecipe(sqlDb, r, now)
                if (r.favorite) db.writeFavorite(sqlDb, r.id, true)
            }
            val kept = recipes.map { it.id }.toHashSet()
            userState.carryOver(sqlDb, before.filterKeys { it !in kept && isLidl(it) }, db.readTitles(sqlDb)) { target ->
                db.readRecipe(sqlDb, target)
            }
        }
        evictCache()
        reloadNow()
    }

    /** Ajoute ou met à jour des recettes (favoris conservés). [rebuild] : recharger l'index tout de suite. */
    fun upsertAll(recipes: List<Recipe>, rebuild: Boolean = true) {
        exec.submit {
            val sqlDb = db.writable
            db.inTransaction(sqlDb) {
                val now = System.currentTimeMillis()
                for (r in recipes) db.writeRecipe(sqlDb, r, now)
            }
            invalidateCache(recipes.map { it.id })
            userState.pruneStepSettings(sqlDb, recipes)
            if (rebuild) reloadNow()
        }.get()
    }

    /** Identifiants de toutes les recettes enregistrées. */
    fun ids(): Set<String> = exec.submit<Set<String>> { db.readAllIds() }.get()

    /**
     * Supprime les recettes Lidl absentes de [keep] (catalogue miroir de la source) ; jamais les
     * recettes perso, ni celles de la communauté ou de Mealie.
     */
    fun removeAllExcept(keep: Set<String>, rebuild: Boolean = true) {
        exec.submit {
            val sqlDb = db.writable
            val gone = db.readTitles(sqlDb).filterKeys { it !in keep && isLidl(it) }
            db.inTransaction(sqlDb) {
                for (id in gone.keys) db.deleteRecipe(sqlDb, id)
                userState.carryOver(sqlDb, gone, db.readTitles(sqlDb)) { target -> db.readRecipe(sqlDb, target) }
            }
            invalidateCache(gone.keys)
            if (rebuild) reloadNow()
        }.get()
    }

    /** Identifiants des recettes de la communauté enregistrées. */
    fun communityIds(): Set<String> = ids().filterTo(HashSet()) { CommunityRecipes.isCommunity(it) }

    /**
     * Retire les recettes de la communauté absentes de [keep] (retirées du site ou dépubliées), sauf
     * les favorites : une recette mise en favori reste jusqu'à ce qu'on l'enlève des favoris.
     * Leurs notes, corrections et cuissons restent, pour le jour où elles reviennent.
     */
    fun removeCommunityExcept(keep: Set<String>) =
        removeMatching { CommunityRecipes.isCommunity(it) && it !in keep && !isFavorite(it) }

    /** Identifiants des recettes Mealie enregistrées. */
    fun mealieIds(): Set<String> = ids().filterTo(HashSet()) { MealieRecipes.isMealie(it) }

    /**
     * Retire les recettes Mealie absentes de [keep] (retirées du serveur, ou toutes en déliant),
     * favorites comprises : le serveur fait foi. Leurs notes, réglages d'étapes et cuissons restent
     * (relié à nouveau au même serveur, tout revient) ; les réglages d'étapes partent à la liste
     * complète suivante qui ne les contient pas ([forgetStepSettingsExcept]).
     */
    fun removeMealieExcept(keep: Set<String>) =
        removeMatching { MealieRecipes.isMealie(it) && it !in keep }

    private fun removeMatching(predicate: (String) -> Boolean) {
        exec.submit {
            val sqlDb = db.writable
            val gone = db.readTitles(sqlDb).keys.filter(predicate)
            if (gone.isEmpty()) return@submit
            db.inTransaction(sqlDb) {
                for (id in gone) db.deleteRecipe(sqlDb, id)
            }
            invalidateCache(gone)
            reloadNow()
        }.get()
    }

    private fun isLidl(id: String) = !UserRecipes.isUser(id) && !CommunityRecipes.isCommunity(id) && !MealieRecipes.isMealie(id)

    /**
     * Enregistre une recette perso (nouvelle ou modifiée) sans attendre : elle est lisible ([get]) et
     * dans les listes tout de suite, la base l'écrit en arrière-plan, même derrière un chargement.
     */
    fun saveUser(r: Recipe) {
        require(UserRecipes.isUser(r.id))
        val rec = r.copy(source = RecipeSource.USER)
        putCache(rec.id, rec)
        val ix = SearchWords.of(rec.copy(favorite = false))
        change(Change(0, rec.id, rec, ix)) { sqlDb ->
            db.inTransaction(sqlDb) {
                db.writeRecipe(sqlDb, rec, System.currentTimeMillis())
            }
            bumpCacheVersion()
        }
    }

    /** Supprime une recette perso, avec sa note, ses corrections, son favori et ses cuissons. */
    fun deleteUser(id: String) {
        if (!UserRecipes.isUser(id)) return
        invalidateCache(listOf(id))
        userState.clearForDeletedUser(id)
        change(Change(0, id, null, null)) { sqlDb ->
            db.deleteUserRecipeAllTables(sqlDb, id)
            invalidateCache(listOf(id))
            userState.finishDeletedUser(id)
        }
    }

    /** Un changement de recette perso : noté en attente, appliqué à l'index en mémoire, puis écrit par [write]. */
    private fun change(c0: Change, write: (SQLiteDatabase) -> Unit) {
        val c = synchronized(lock) {
            Change(++lastSeq, c0.id, c0.recipe, c0.indexed).also {
                pending += it
                // Dans le verrou : les écritures partent dans l'ordre des numéros.
                exec.execute {
                    try {
                        write(db.writable)
                        synchronized(lock) {
                            it.written = true
                            // Un changement réussi sur cette recette rend obsolète tout échec antérieur pour le même id.
                            pending.removeAll { prev -> prev.id == it.id && prev.seq < it.seq }
                            if (it.seq > writtenSeq) writtenSeq = it.seq
                        }
                    } catch (e: Exception) {
                        log?.crash("recettes", e)
                    }
                }
            }
        }
        memo.execute {
            var applied = false
            synchronized(lock) {
                if (c.seq > publishedSeq) {
                    c.indexed?.entry?.favorite = isFavorite(c.id)
                    index = if (c.indexed != null) index.withChanges(listOf(c.indexed)) else index.withChanges(emptyList(), listOf(c.id))
                    applied = true
                }
            }
            if (applied) notifyChanged()
        }
    }

    /** Toutes les recettes perso (pour l'export). */
    fun userRecipes(): List<Recipe> = exec.submit<List<Recipe>> { db.readUserRecipes() }.get()

    // ------------------------------------------------------------------ cuissons & rafraîchissement

    /** Note qu'une recette vient d'être cuisinée (une fois par cuisson). */
    fun markCooked(id: String) {
        val now = System.currentTimeMillis()
        exec.execute {
            userState.markCooked(db.writable, id, now)
            notifyChanged()
        }
    }

    fun usage(id: String): Usage? = userState.usage(id)

    /** Recettes cuisinées, de la plus récente à la plus ancienne (seulement celles du catalogue). */
    fun recentIds(limit: Int = 60): List<String> = userState.recentIds(index, limit)

    /** Recettes les plus cuisinées (à égalité, la plus récente d'abord). */
    fun mostCookedIds(limit: Int = 60): List<String> = userState.mostCookedIds(index, limit)

    /** Recharge l'index de recherche (après des mises à jour sans [rebuild]) ; attend la fin. */
    fun refresh() {
        exec.submit { reloadNow() }.get()
    }

    /** Recharge l'index de recherche en arrière-plan, sans attendre. */
    fun refreshLater() {
        exec.execute { reloadNow() }
    }

    // ------------------------------------------------------------------ photos

    /** Une photo vient d'être enregistrée sous ce nom (synchro). */
    fun photoSaved(name: String) = images.saved(name)

    /** La photo de ce nom vient d'être effacée (recette de la communauté partie du robot). */
    fun photoRemoved(name: String) = images.removed(name)

    /** Des photos sont arrivées : les écrans ouverts se redessinent. */
    fun photosChanged() = notifyChanged()

    /**
     * Fichier de la photo [name] (adresse ou nom), ou null. Sans accès disque une fois
     * le dossier lu (la grille l'appelle pour chaque case, sur le fil principal).
     */
    fun imageFile(name: String): File? = images.fileFor(name)

    fun runInBackground(block: () -> Unit) = exec.execute(block)

    /** Essais : arrête les fils et ferme la base. */
    internal fun close() {
        exec.shutdown()
        readExec.shutdown()
        memo.shutdown()
        exec.awaitTermination(10, TimeUnit.SECONDS)
        readExec.awaitTermination(10, TimeUnit.SECONDS)
        memo.awaitTermination(10, TimeUnit.SECONDS)
        userState.releaseWaiters()
        db.close()
    }

    companion object {
        /** Fiches courtes et mots de recherche ; le numéro suit celui du découpage ([SearchWords.VERSION]). */
        val SUMMARIES = RecipeDb.SUMMARIES
    }
}
