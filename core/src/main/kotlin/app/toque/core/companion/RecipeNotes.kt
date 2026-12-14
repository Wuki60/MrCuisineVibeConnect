package app.toque.core.companion

import app.toque.core.i18n.tr

/**
 * Notes d'une recette perso envoyées par le téléphone : du texte simple (retours à la ligne et tabulations
 * permis, aucun autre caractère de contrôle), au plus [MAX_CHARS] caractères.
 */
object RecipeNotes {
    const val MAX_CHARS = 2000

    /** Résultat de [check] : [text] nettoyé, ou [error]. */
    class Checked(val text: String = "", val error: EditError? = null)

    /** Fins de ligne ramenées à « \n », blancs de tête et de queue ôtés, puis les bornes. Vide : effacer les notes. */
    fun check(raw: String): Checked {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (text.any { it != '\n' && it != '\t' && Character.isISOControl(it) })
            return Checked(error = EditError(400, "bad_request", "Notes are plain text: no control characters", "notes"))
        if (text.length > MAX_CHARS)
            return Checked(error = EditError(422, "too_long", tr("Notes trop longues : %d caractères au plus", MAX_CHARS), "notes"))
        return Checked(text)
    }
}

/** Base64 standard (RFC 4648, avec « = ») : `java.util.Base64` n'existe pas avant Android 8. */
internal object Base64Strict {
    private val INDEX = IntArray(128) { -1 }.also { t ->
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".forEachIndexed { i, c -> t[c.code] = i }
    }

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun encode(b: ByteArray): String {
        val sb = StringBuilder((b.size + 2) / 3 * 4)
        var i = 0
        while (i < b.size) {
            val n = minOf(3, b.size - i)
            var acc = 0
            for (k in 0 until 3) acc = (acc shl 8) or (if (k < n) b[i + k].toInt() and 0xFF else 0)
            for (k in 0 until 4) sb.append(if (k <= n) ALPHABET[(acc shr (18 - 6 * k)) and 63] else '=')
            i += 3
        }
        return sb.toString()
    }

    /** Les octets, ou null si [s] n'est pas du base64 exact (longueur, alphabet, remplissage, bits de fin à zéro). */
    fun decode(s: String): ByteArray? {
        val n = s.length
        if (n == 0 || n % 4 != 0) return null
        val pad = if (s[n - 1] == '=') (if (s[n - 2] == '=') 2 else 1) else 0
        val out = ByteArray(n / 4 * 3 - pad)
        var o = 0
        var i = 0
        while (i < n) {
            var acc = 0
            var bits = 0
            for (k in 0 until 4) {
                val c = s[i + k]
                val v = if (c == '=') {
                    if (i + 4 != n || k < 4 - pad) return null
                    0
                } else {
                    if (c.code >= 128 || INDEX[c.code] < 0 || (i + 4 == n && k >= 4 - pad)) return null
                    INDEX[c.code]
                }
                acc = (acc shl 6) or v
                bits += 6
            }
            val take = if (i + 4 == n) 3 - pad else 3
            // Les bits de fin du dernier groupe valent zéro : une seule écriture pour un même contenu.
            if (i + 4 == n && pad > 0 && (acc and ((1 shl (pad * 8)) - 1)) != 0) return null
            for (b in 0 until take) out[o++] = (acc shr (16 - 8 * b)).toByte()
            i += 4
        }
        return out
    }
}
