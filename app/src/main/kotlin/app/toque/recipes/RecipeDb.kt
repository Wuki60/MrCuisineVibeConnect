package app.toque.recipes

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.toque.Logbook
import app.toque.core.mealie.MealieRecipes
import app.toque.core.recipes.CommunityRecipes
import app.toque.core.recipes.IndexedRecipe
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeAdjustments
import app.toque.core.recipes.RecipeCodec
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.SearchIndex
import app.toque.core.recipes.SearchWords
import app.toque.core.recipes.UserRecipes
import app.toque.core.robot.RecipeCompat
import app.toque.core.robot.RobotProfiles
import java.util.Locale

/**
 * Base SQLite locale des recettes (`recettes.db`) : schéma, table des fiches courtes
 * ([SUMMARIES]) avec ses déclencheurs, rattrapage par lots et lectures/écritures brutes.
 */
internal class RecipeDb(context: Context, private val log: Logbook? = null) {
    /** Table des fiches utilisable (créée sans erreur). Sinon : l'ancien chargement, recette par recette. */
    @Volatile var summariesOk = false
        private set

    internal class SummariesRead(val entries: List<IndexedRecipe>, val hiddenCount: Int)
    internal class LegacyRead(val index: SearchIndex, val hiddenCount: Int)

    private val helper = object : SQLiteOpenHelper(context, "recettes.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE recipes (id TEXT PRIMARY KEY, title TEXT NOT NULL, json TEXT NOT NULL, updated INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE favorites (id TEXT PRIMARY KEY)")
        }

        // Tables ajoutées sans changer le numéro de version de la base : une version plus ancienne
        // de l'appli, qui les ignore, peut toujours ouvrir la même base.
        override fun onOpen(db: SQLiteDatabase) {
            if (!db.isReadOnly) {
                db.execSQL("CREATE TABLE IF NOT EXISTS adjustments (id TEXT PRIMARY KEY, json TEXT NOT NULL)")
                // Recettes cuisinées : nombre de fois et dernière fois (ms), pour « Récentes » et
                // « Les plus cuisinées ».
                db.execSQL("CREATE TABLE IF NOT EXISTS cooked (id TEXT PRIMARY KEY, count INTEGER NOT NULL, last INTEGER NOT NULL)")
                summariesOk = try {
                    createSummaries(db)
                    true
                } catch (e: Exception) {
                    log?.write("recettes", "table des fiches non créée : $e")
                    false
                }
            }
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }.apply {
        setWriteAheadLoggingEnabled(true)
    }

    val writable: SQLiteDatabase get() = helper.writableDatabase
    val readable: SQLiteDatabase get() = helper.readableDatabase

    fun close() = helper.close()

    inline fun inTransaction(db: SQLiteDatabase, block: () -> Unit) {
        db.beginTransaction()
        try {
            block()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ------------------------------------------------------------------ fiches courtes (table SUMMARIES)

    private fun createSummaries(db: SQLiteDatabase) {
        inTransaction(db) {
            // Tables et déclencheurs d'une version précédente du découpage des mots : refaits.
            val old = ArrayList<Pair<String, String>>()
            db.rawQuery("SELECT type, name FROM sqlite_master WHERE (type = 'table' OR type = 'trigger') AND name LIKE 'summaries_v%'", null).use { c ->
                while (c.moveToNext()) old += c.getString(0) to c.getString(1)
            }
            val current = setOf(SUMMARIES, "${SUMMARIES}_ins", "${SUMMARIES}_upd", "${SUMMARIES}_del")
            for ((type, name) in old) if (name !in current) db.execSQL("DROP ${type.uppercase(Locale.ROOT)} IF EXISTS $name")
            db.execSQL("CREATE TABLE IF NOT EXISTS $SUMMARIES (id TEXT PRIMARY KEY, ok INTEGER NOT NULL, title TEXT NOT NULL, " +
                "norm_title TEXT NOT NULL, category TEXT NOT NULL, tags TEXT NOT NULL, minutes INTEGER NOT NULL, image TEXT NOT NULL, " +
                "machine_steps INTEGER NOT NULL, rating REAL NOT NULL, rating_count INTEGER NOT NULL, language TEXT NOT NULL, " +
                "source TEXT NOT NULL, head TEXT NOT NULL, body TEXT NOT NULL, robots TEXT NOT NULL)")
            // Toute écriture dans recipes (y compris par une version plus ancienne de Toque) efface la fiche.
            db.execSQL("CREATE TRIGGER IF NOT EXISTS ${SUMMARIES}_ins AFTER INSERT ON recipes BEGIN DELETE FROM $SUMMARIES WHERE id = NEW.id; END")
            db.execSQL("CREATE TRIGGER IF NOT EXISTS ${SUMMARIES}_upd AFTER UPDATE ON recipes BEGIN DELETE FROM $SUMMARIES WHERE id = OLD.id OR id = NEW.id; END")
            db.execSQL("CREATE TRIGGER IF NOT EXISTS ${SUMMARIES}_del AFTER DELETE ON recipes BEGIN DELETE FROM $SUMMARIES WHERE id = OLD.id; END")
        }
    }

    private fun count(db: SQLiteDatabase, table: String): Long =
        db.rawQuery("SELECT COUNT(*) FROM $table", null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }

    /**
     * Fiches des recettes qui n'en ont pas (premier démarrage après la mise à jour, recette écrite
     * par une version plus ancienne) : lues par lots, chaque lot écrit dans sa transaction. Interrompu,
     * le travail fait reste et la suite se fait au démarrage suivant. Rend le nombre de fiches faites.
     */
    fun prepareSummaries(db: SQLiteDatabase, afterChunk: ((Int) -> Unit)? = null): Int {
        check(summariesOk) { "table des fiches indisponible" }
        // Les déclencheurs gardent les fiches incluses dans les recettes : autant de lignes, rien à faire.
        if (count(db, SUMMARIES) >= count(db, "recipes")) return 0
        var done = 0
        var after = -1L
        while (true) {
            val batch = ArrayList<Pair<String, Recipe?>>()
            db.rawQuery("SELECT r.rowid, r.id, r.json FROM recipes r WHERE r.rowid > CAST(? AS INTEGER) AND " +
                "NOT EXISTS (SELECT 1 FROM $SUMMARIES s WHERE s.id = r.id) ORDER BY r.rowid LIMIT $CHUNK", arrayOf(after.toString())).use { c ->
                while (c.moveToNext()) {
                    after = c.getLong(0)
                    val id = c.getString(1)
                    val r = try {
                        RecipeCodec.decode(c.getString(2), RecipeSource.IMPORTED)
                    } catch (_: Exception) {
                        null
                    }
                    batch += id to r?.copy(id = id, favorite = false)
                }
            }
            if (batch.isEmpty()) break
            inTransaction(db) {
                for ((id, r) in batch) {
                    if (r != null) writeSummary(db, SearchWords.of(r), robotsOf(r)) else writeBadSummary(db, id)
                }
            }
            done += batch.size
            afterChunk?.invoke(done)
        }
        return done
    }

    /**
     * Robots qui savent faire [r] ([RecipeCompat]), entre espaces : « mc-connect mc-smart ». Calculé à
     * l'écriture de la fiche, pour ne pas relire chaque recette au démarrage ni au changement de robot.
     */
    private fun robotsOf(r: Recipe): String {
        val ok = RobotProfiles.ALL.filter { p ->
            try {
                RecipeCompat.supports(r, p)
            } catch (_: Exception) {
                false
            }
        }
        return ok.joinToString(" ", prefix = " ", postfix = " ") { it.id }
    }

    private fun writeSummary(db: SQLiteDatabase, ix: IndexedRecipe, robots: String) {
        val e = ix.entry
        val v = ContentValues()
        v.put("id", e.id)
        v.put("ok", 1)
        v.put("title", e.title)
        v.put("norm_title", e.normTitle)
        v.put("category", e.category)
        v.put("tags", e.tags.joinToString("\n"))
        v.put("minutes", e.totalMinutes)
        v.put("image", e.image)
        v.put("machine_steps", e.machineSteps)
        v.put("rating", e.rating)
        v.put("rating_count", e.ratingCount)
        v.put("language", e.language)
        v.put("source", e.source.name)
        v.put("head", ix.head)
        v.put("body", ix.body)
        v.put("robots", robots)
        db.insertWithOnConflict(SUMMARIES, null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Recette illisible : une fiche vide, pour ne pas la relire à chaque démarrage (elle reste hors du catalogue, comme avant). */
    private fun writeBadSummary(db: SQLiteDatabase, id: String) {
        val v = ContentValues()
        v.put("id", id)
        v.put("ok", 0)
        for (k in listOf("title", "norm_title", "category", "tags", "image", "language", "source", "head", "body", "robots")) v.put(k, "")
        for (k in listOf("minutes", "machine_steps", "rating_count")) v.put(k, 0)
        v.put("rating", 0.0)
        db.insertWithOnConflict(SUMMARIES, null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /**
     * Les fiches des recettes que le robot choisi sait faire, par lots (une fenêtre de curseur de 2 Mo
     * ne déborde pas) ; [withBody] : avec les mots du texte. Les autres sont comptées dans [SummariesRead.hiddenCount].
     */
    fun readSummaries(db: SQLiteDatabase, withBody: Boolean): SummariesRead {
        val out = ArrayList<IndexedRecipe>()
        val cols = "rowid, id, title, norm_title, category, tags, minutes, image, machine_steps, rating, rating_count, language, source, head, robots" +
            if (withBody) ", body" else ""
        val robot = " " + RobotProfiles.active.id + " "
        var hidden = 0
        var after = -1L
        while (true) {
            var n = 0
            db.rawQuery("SELECT $cols FROM $SUMMARIES WHERE ok = 1 AND rowid > CAST(? AS INTEGER) ORDER BY rowid LIMIT $CHUNK",
                arrayOf(after.toString())).use { c ->
                while (c.moveToNext()) {
                    n++
                    after = c.getLong(0)
                    if (!c.getString(14).contains(robot)) {
                        hidden++
                        continue
                    }
                    val tags = c.getString(5)
                    val e = SearchIndex.Entry(c.getString(1), c.getString(2), c.getString(4),
                        if (tags.isEmpty()) emptyList() else tags.split('\n'), false,
                        SOURCES[c.getString(12)] ?: RecipeSource.IMPORTED,
                        c.getInt(6), c.getString(7), c.getInt(8), c.getString(3), c.getDouble(9), c.getInt(10), c.getString(11))
                    out += IndexedRecipe(e, c.getString(13), if (withBody) c.getString(15) else "")
                }
            }
            if (n < CHUNK) break
        }
        return SummariesRead(out, hidden)
    }

    /** L'ancien chargement : chaque recette relue et découpée (si la table des fiches ne peut pas servir). */
    fun readLegacyIndex(db: SQLiteDatabase): LegacyRead {
        val list = ArrayList<Recipe>()
        val robot = RobotProfiles.active
        var hidden = 0
        var after = -1L
        while (true) {
            var n = 0
            db.rawQuery("SELECT rowid, json FROM recipes WHERE rowid > CAST(? AS INTEGER) ORDER BY rowid LIMIT $CHUNK", arrayOf(after.toString())).use { c ->
                while (c.moveToNext()) {
                    n++
                    after = c.getLong(0)
                    val r = try {
                        RecipeCodec.decode(c.getString(1), RecipeSource.IMPORTED)
                    } catch (_: Exception) {
                        null
                    } ?: continue
                    // Seulement les recettes que ce robot sait faire (programmes, températures, robots du site).
                    val ok = try {
                        RecipeCompat.supports(r, robot)
                    } catch (_: Exception) {
                        false
                    }
                    if (!ok) {
                        hidden++
                        continue
                    }
                    list += r.copy(favorite = false)
                }
            }
            if (n < CHUNK) break
        }
        return LegacyRead(SearchIndex(list), hidden)
    }

    // ------------------------------------------------------------------ recettes (lectures / écritures brutes)

    fun readRecipe(id: String): Recipe? = readRecipe(readable, id)

    fun readRecipe(db: SQLiteDatabase, id: String): Recipe? {
        db.rawQuery("SELECT json FROM recipes WHERE id = ?", arrayOf(id)).use { c ->
            if (!c.moveToFirst()) return null
            return try {
                RecipeCodec.decode(c.getString(0), RecipeSource.IMPORTED)
            } catch (_: Exception) {
                null
            }
        }
    }

    /** Écrit une recette et sa fiche (dans la transaction de l'appelant). */
    fun writeRecipe(db: SQLiteDatabase, r: Recipe, now: Long) {
        val clean = r.copy(favorite = false)
        val v = ContentValues()
        v.put("id", r.id)
        v.put("title", r.title)
        v.put("json", RecipeCodec.encode(clean))
        v.put("updated", now)
        db.insertWithOnConflict("recipes", null, v, SQLiteDatabase.CONFLICT_REPLACE)
        if (summariesOk) {
            // Sans fiche (erreur), la recette est simplement refaite au prochain démarrage.
            try {
                writeSummary(db, SearchWords.of(clean), robotsOf(clean))
            } catch (e: Exception) {
                log?.write("recettes", "fiche de ${r.id} non écrite : $e")
            }
        }
    }

    fun deleteRecipe(db: SQLiteDatabase, id: String) {
        db.delete("recipes", "id = ?", arrayOf(id))
    }

    fun deleteLidlRecipes(db: SQLiteDatabase) {
        db.delete("recipes", "id NOT LIKE ? AND id NOT LIKE ? AND id NOT LIKE ?",
            arrayOf(UserRecipes.ID_PREFIX + "%", CommunityRecipes.ID_PREFIX + "%", MealieRecipes.ID_PREFIX + "%"))
    }

    fun deleteUserRecipeAllTables(db: SQLiteDatabase, id: String) {
        inTransaction(db) {
            for (table in listOf("recipes", "favorites", "adjustments", "cooked")) db.delete(table, "id = ?", arrayOf(id))
        }
    }

    fun readAllIds(db: SQLiteDatabase = readable): Set<String> {
        val out = HashSet<String>()
        db.rawQuery("SELECT id FROM recipes", null).use { c -> while (c.moveToNext()) out += c.getString(0) }
        return out
    }

    fun readTitles(db: SQLiteDatabase): Map<String, String> {
        val out = HashMap<String, String>()
        db.rawQuery("SELECT id, title FROM recipes", null).use { c -> while (c.moveToNext()) out[c.getString(0)] = c.getString(1) }
        return out
    }

    fun readUserRecipes(db: SQLiteDatabase = readable): List<Recipe> {
        val out = ArrayList<Recipe>()
        db.rawQuery("SELECT json FROM recipes WHERE id LIKE ?", arrayOf(UserRecipes.ID_PREFIX + "%")).use { c ->
            while (c.moveToNext()) {
                try {
                    RecipeCodec.decode(c.getString(0), RecipeSource.USER)
                } catch (_: Exception) {
                    null
                }?.let { out += it }
            }
        }
        return out.sortedBy { it.title.lowercase() }
    }

    // ------------------------------------------------------------------ état utilisateur (favoris, cuissons, adaptations)

    fun readFavorites(db: SQLiteDatabase): Set<String> {
        val favs = HashSet<String>()
        db.rawQuery("SELECT id FROM favorites", null).use { c -> while (c.moveToNext()) favs += c.getString(0) }
        return favs
    }

    fun writeFavorite(db: SQLiteDatabase, id: String, favorite: Boolean) {
        if (favorite) db.execSQL("INSERT OR IGNORE INTO favorites (id) VALUES (?)", arrayOf(id))
        else db.execSQL("DELETE FROM favorites WHERE id = ?", arrayOf(id))
    }

    fun writeFavorites(db: SQLiteDatabase, changes: Map<String, Boolean>) {
        inTransaction(db) {
            for ((id, on) in changes) writeFavorite(db, id, on)
        }
    }

    fun readCooked(db: SQLiteDatabase): Map<String, RecipeRepo.Usage> {
        val usage = HashMap<String, RecipeRepo.Usage>()
        db.rawQuery("SELECT id, count, last FROM cooked", null).use { c ->
            while (c.moveToNext()) usage[c.getString(0)] = RecipeRepo.Usage(c.getInt(1), c.getLong(2))
        }
        return usage
    }

    fun writeCooked(db: SQLiteDatabase, id: String, usage: RecipeRepo.Usage) {
        db.insertWithOnConflict("cooked", null, ContentValues().apply {
            put("id", id)
            put("count", usage.count)
            put("last", usage.lastMs)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteCooked(db: SQLiteDatabase, id: String) {
        db.execSQL("DELETE FROM cooked WHERE id = ?", arrayOf(id))
    }

    fun readAdjustments(db: SQLiteDatabase): Map<String, RecipeAdjustments> {
        val out = HashMap<String, RecipeAdjustments>()
        db.rawQuery("SELECT id, json FROM adjustments", null).use { c ->
            while (c.moveToNext()) {
                val a = RecipeAdjustments.decode(c.getString(1))
                if (!a.isEmpty) out[c.getString(0)] = a
            }
        }
        return out
    }

    fun writeAdjustments(db: SQLiteDatabase, id: String, a: RecipeAdjustments) {
        if (a.isEmpty) db.delete("adjustments", "id = ?", arrayOf(id))
        else db.insertWithOnConflict("adjustments", null, ContentValues().apply {
            put("id", id)
            put("json", a.encode())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    companion object {
        /** Fiches courtes et mots de recherche ; le numéro suit celui du découpage ([SearchWords.VERSION]). */
        val SUMMARIES = "summaries_v" + SearchWords.VERSION
        /** Origines par nom, pour relire les fiches (une recherche par recette). */
        private val SOURCES = RecipeSource.values().associateBy { it.name }
        /** Lignes lues par requête. */
        private const val CHUNK = 200
    }
}
