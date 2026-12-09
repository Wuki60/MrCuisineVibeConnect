package app.toque.prefs

import app.toque.core.json.Json

/**
 * Sérialisation durcie des listes et tables de préférences en JSON, avec repli sur les anciens
 * formats à séparateurs non échappés (`,` pour les listes, `\n` et `=` pour les tables) afin
 * de relire sans perte les préférences déjà enregistrées sur les robots existants.
 */
internal object PrefsCodec {
    fun encodeStringList(values: List<String>): String = Json.write(values)

    fun decodeStringList(raw: String?): List<String> {
        if (raw.isNullOrEmpty()) return emptyList()
        if (raw.startsWith('[')) {
            val parsed = try { Json.parse(raw) } catch (_: Exception) { null }
            if (parsed is List<*> && parsed.all { it is String }) {
                @Suppress("UNCHECKED_CAST")
                return parsed as List<String>
            }
        }
        return raw.split(',').filter { it.isNotEmpty() }
    }

    fun encodeBooleanMap(values: Map<String, Boolean>): String = Json.write(values)

    fun decodeBooleanMap(raw: String?): Map<String, Boolean> {
        if (raw.isNullOrEmpty()) return emptyMap()
        if (raw.startsWith('{')) {
            val parsed = try { Json.parse(raw) } catch (_: Exception) { null }
            if (parsed is Map<*, *>) {
                val out = LinkedHashMap<String, Boolean>(parsed.size)
                for ((k, value) in parsed) {
                    val key = k as? String ?: continue
                    val flag = when (value) {
                        is Boolean -> value
                        is Number -> value.toInt() != 0
                        is String -> value == "1" || value.equals("true", ignoreCase = true)
                        else -> continue
                    }
                    out[key] = flag
                }
                return out
            }
        }
        return raw.split('\n').mapNotNull { line ->
            val k = line.substringBefore('=', "")
            if (k.isEmpty()) null else k to (line.substringAfter('=') == "1")
        }.toMap()
    }

    fun encodeLongMap(values: Map<String, Long>): String = Json.write(values)

    fun decodeLongMap(raw: String?): Map<String, Long> {
        if (raw.isNullOrEmpty()) return emptyMap()
        if (raw.startsWith('{')) {
            val parsed = try { Json.parse(raw) } catch (_: Exception) { null }
            if (parsed is Map<*, *>) {
                val out = LinkedHashMap<String, Long>(parsed.size)
                for ((k, value) in parsed) {
                    val key = k as? String ?: continue
                    val id = when (value) {
                        is Long -> value
                        is Int -> value.toLong()
                        is Short, is Byte -> (value as Number).toLong()
                        is Double -> if (value.isFinite() && value % 1.0 == 0.0 && value >= Long.MIN_VALUE && value <= Long.MAX_VALUE) value.toLong() else continue
                        is String -> value.toLongOrNull() ?: continue
                        else -> continue
                    }
                    out[key] = id
                }
                return out
            }
        }
        return raw.split('\n').mapNotNull { line ->
            val id = line.substringAfter('=', "").toLongOrNull() ?: return@mapNotNull null
            line.substringBefore('=') to id
        }.toMap()
    }
}
