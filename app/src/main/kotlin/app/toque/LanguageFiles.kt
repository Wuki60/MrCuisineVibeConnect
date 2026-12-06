package app.toque

import android.content.Context
import app.toque.core.i18n.I18n
import app.toque.core.i18n.Language
import java.io.File
import java.util.Locale

/**
 * Charge les langues : un fichier `<code>.json` par langue.
 * - fournis avec l'appli : `app/src/main/assets/lang/` ;
 * - ajoutés sur l'appareil, sans recompiler : `Android/data/app.toque/files/lang/` (prioritaires).
 */
object LanguageFiles {
    private const val PORTUGUESE = "pt-PT"
    // A slash keeps the settings value distinct from every filename-based custom language code.
    private const val BUNDLED_PORTUGUESE = "builtin/pt-PT"
    private var customPortuguese = false

    fun options(): List<Pair<String, String>> = I18n.languages.map {
        val value = if (it.code == PORTUGUESE && !customPortuguese) BUNDLED_PORTUGUESE else it.code
        value to it.name
    }

    fun selectedOption(setting: String): String =
        if (setting == BUNDLED_PORTUGUESE && customPortuguese) resolve(setting).code else setting

    fun resolve(setting: String, systemLanguage: String = Locale.getDefault().language): Language {
        if (setting == BUNDLED_PORTUGUESE) return I18n.resolve(PORTUGUESE, systemLanguage)

        // Keep existing language resolution and exclude only the new built-in pack until chosen.
        val languages = I18n.languages
        val candidates = if (customPortuguese) languages else languages.filterNot { it.code == PORTUGUESE }
        return I18n.resolveAmong(setting, systemLanguage, candidates)
    }

    fun install(context: Context, log: Logbook) {
        val found = ArrayList<Language>()
        try {
            for (name in context.assets.list("lang").orEmpty().sorted()) {
                if (!name.endsWith(".json")) continue
                read(name, log) { context.assets.open("lang/$name").bufferedReader().use { it.readText() } }?.let { found += it }
            }
        } catch (e: Exception) {
            log.write("langue", "langues intégrées illisibles : $e")
        }
        val dir: File? = try { context.getExternalFilesDir("lang") } catch (_: Exception) { null }
        customPortuguese = false
        for (f in dir?.listFiles().orEmpty().sortedBy { it.name }) {
            if (!f.name.endsWith(".json")) continue
            val language = read(f.name, log) { f.readText() } ?: continue
            if (!customPortuguese && language.code.equals(PORTUGUESE, ignoreCase = true)) {
                found.removeAll { it.code.equals(PORTUGUESE, ignoreCase = true) }
                customPortuguese = true
            }
            found += language
        }
        I18n.install(found)
    }

    private fun read(fileName: String, log: Logbook, text: () -> String): Language? = try {
        I18n.parse(fileName.removeSuffix(".json"), text())
    } catch (e: Exception) {
        log.write("langue", "fichier $fileName ignoré : ${e.message}")
        null
    }
}
