package app.toque.core.machine

import kotlin.math.abs

/**
 * Réveil de l'écran par la balance (#170) : seulement quand le poids a changé et s'est posé sur sa nouvelle
 * valeur. Un choc ou une vibration fait sauter la mesure un instant puis elle revient : rien. Un objet posé ou
 * retiré reste : réveil.
 *
 * Le poids est « posé » quand les mesures restent à [TOLERANCE_G] près pendant au moins [SETTLE_MS] ; le
 * réveil vient si ce poids posé s'écarte d'au moins [WAKE_G] du précédent. Une lente dérive de la balance est
 * suivie sans réveil : chaque poids posé devient la nouvelle référence. Ne dépend ni de la cadence des mesures
 * ni du bit de stabilité de la base (le Smart n'en a pas).
 */
class ScaleWake {
    /** Dernier poids posé ; null : aucun encore (début de liaison). */
    private var settledG: Int? = null
    /** Poids en train de se poser, et depuis quand. */
    private var candidateG = 0
    private var candidateSinceMs = 0L
    private var hasCandidate = false

    /** Une mesure de la balance à [nowMs]. Vrai si elle réveille. */
    fun onWeight(weightG: Int, nowMs: Long): Boolean {
        if (!hasCandidate || abs(weightG - candidateG) > TOLERANCE_G) {
            candidateG = weightG
            candidateSinceMs = nowMs
            hasCandidate = true
            return false
        }
        if (nowMs - candidateSinceMs < SETTLE_MS) return false
        val before = settledG
        settledG = candidateG
        return before != null && abs(candidateG - before) >= WAKE_G
    }

    /** Mesures suspendues (lame en marche) : un poids doit se poser à nouveau ; la référence reste. */
    fun pause() {
        hasCandidate = false
    }

    /** Liaison perdue, base coupée : on repart de zéro, la prochaine pesée posée sert de référence sans réveiller. */
    fun reset() {
        settledG = null
        hasCandidate = false
    }

    companion object {
        /** Écart entre deux poids posés qui réveille l'écran. */
        const val WAKE_G = 20
        /** Les mesures d'un poids posé restent à 5 g près (comme la stabilité calculée pour le bol). */
        const val TOLERANCE_G = 5
        /** Depuis au moins 800 ms (comme le bol replacé sur le socle). */
        const val SETTLE_MS = 800L
    }
}
