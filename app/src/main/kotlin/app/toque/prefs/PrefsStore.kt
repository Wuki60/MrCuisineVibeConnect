package app.toque.prefs

import android.content.Context
import android.content.SharedPreferences
import app.toque.core.i18n.I18n
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/**
 * Socle d'accès à [SharedPreferences] en mode privé (`Context.MODE_PRIVATE`).
 * Les réglages critiques au démarrage ou avant un redémarrage (`sync = true`) utilisent `commit()`
 * pour être sur disque sans délai ; les autres utilisent `apply()`.
 */
internal class PrefsStore(context: Context) {
    val prefs: SharedPreferences = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    fun edit(sync: Boolean = false, block: SharedPreferences.Editor.() -> Unit) {
        val editor = prefs.edit()
        editor.block()
        if (sync) editor.commit() else editor.apply()
    }

    fun contains(key: String): Boolean = prefs.contains(key)
    fun boolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)
    fun int(key: String, default: Int): Int = prefs.getInt(key, default)
    fun stringOrNull(key: String): String? = prefs.getString(key, null)

    fun <T> pref(
        read: (SharedPreferences) -> T,
        write: SharedPreferences.Editor.(T) -> Unit,
        sync: Boolean = false,
    ): ReadWriteProperty<Any?, T> = object : ReadWriteProperty<Any?, T> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): T = read(prefs)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
            edit(sync) { write(value) }
        }
    }

    fun boolPref(key: String, default: Boolean, sync: Boolean = false) =
        pref({ it.getBoolean(key, default) }, { putBoolean(key, it) }, sync)

    fun intPref(key: String, default: Int, sync: Boolean = false) =
        pref({ it.getInt(key, default) }, { putInt(key, it) }, sync)

    fun longPref(key: String, default: Long, sync: Boolean = false) =
        pref({ it.getLong(key, default) }, { putLong(key, it) }, sync)

    fun stringPref(key: String, default: String, sync: Boolean = false) =
        pref({ it.getString(key, default) ?: default }, { putString(key, it) }, sync)

    fun stringSetPref(key: String, sync: Boolean = false): ReadWriteProperty<Any?, Set<String>> =
        pref<Set<String>>(
            { HashSet(it.getStringSet(key, emptySet()) ?: emptySet()) },
            { putStringSet(key, HashSet(it)) },
            sync,
        )

    fun stringListPref(key: String, sync: Boolean = false) =
        pref(
            { PrefsCodec.decodeStringList(it.getString(key, null)) },
            { putString(key, PrefsCodec.encodeStringList(it)) },
            sync,
        )

    fun booleanMapPref(key: String, sync: Boolean = false) =
        pref(
            { PrefsCodec.decodeBooleanMap(it.getString(key, null)) },
            { putString(key, PrefsCodec.encodeBooleanMap(it)) },
            sync,
        )

    fun longMapPref(key: String, sync: Boolean = false) =
        pref(
            { PrefsCodec.decodeLongMap(it.getString(key, null)) },
            { putString(key, PrefsCodec.encodeLongMap(it)) },
            sync,
        )

    /** Texte de résultat de synchro accompagné de la langue dans laquelle il a été écrit. */
    fun localizedResultPref(resultKey: String, langKey: String) =
        pref(
            { it.getString(resultKey, "") ?: "" },
            { putString(resultKey, it).putString(langKey, I18n.code) },
            sync = false,
        )

    companion object {
        const val FILE_NAME = "toque"
    }
}
