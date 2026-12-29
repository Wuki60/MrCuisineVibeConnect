package app.toque.core.ring

/**
 * Lecture de l'état propre de l'anneau : la note laissée par Toque ([RingLeds.write]) et les trois LED, en un seul
 * appel à `su`.
 *
 * Une coupure de courant juste après l'écriture de la note peut la laisser vide. Elle ne compte alors pas : au
 * démarrage qui suit, les LED ont retrouvé le blanc du robot. Prise pour une absence de LED, elle couperait l'anneau
 * à chaque démarrage, puisque rien ne la réécrirait.
 */
object RingNote {
    private const val NOTE = "note "
    private const val LEDS = "leds "

    /** Affiche la note ([saved]) si elle existe, puis les LED de [leds]. Code 3 : LED absentes ou root refusé. */
    fun script(leds: String, saved: String): String = """
        for c in red green blue; do [ -w $leds/${'$'}c/brightness ] || exit 3; done
        [ -f $saved ] && echo "$NOTE${'$'}(cat $saved)"
        echo "$LEDS${'$'}(cat $leds/red/brightness) ${'$'}(cat $leds/green/brightness) ${'$'}(cat $leds/blue/brightness)"
    """.trimIndent()

    /** Couleur lue dans la sortie de [script] : la note si elle contient trois nombres, sinon les LED. */
    fun parse(out: String): Rgb? = colour(out, NOTE) ?: colour(out, LEDS)

    private fun colour(out: String, prefix: String): Rgb? {
        val line = out.lineSequence().firstOrNull { it.startsWith(prefix) } ?: return null
        val n = line.removePrefix(prefix).trim().split(Regex("\\s+")).map { it.toIntOrNull() ?: return null }
        return if (n.size == 3) Rgb(n[0], n[1], n[2]) else null
    }
}
