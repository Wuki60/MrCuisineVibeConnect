package app.toque.prefs

import app.toque.core.ring.Rgb
import app.toque.core.ring.RingLook
import app.toque.ui.ThemePalettes

/** Réglages de l'anneau lumineux de la molette (actif et en veille). */
internal class RingPrefs(
    private val store: PrefsStore,
    private val themeId: () -> String,
) {
    /**
     * Ancien réglage de la molette pendant la veille : « normal » (inchangée), « dim » (veilleuse blanche
     * faible) ou « off » (éteinte). Reprend l'ancien interrupteur « standbyKnobLight » s'il a été réglé.
     * Remplacé par [ringStandbyLevel], qui le reprend tant qu'il n'a pas été réglé.
     */
    var standbyKnob: String
        get() = store.stringOrNull("standbyKnob")
            ?: if (store.boolean("standbyKnobLight", true)) "dim" else "normal"
        set(v) { store.edit { putString("standbyKnob", v) } }

    /** Code couleur sur l'anneau de la molette (problème, pause, à vous, en cours). */
    var knobColours: Boolean by store.boolPref("knobColours", true)

    /** Luminosité de l'anneau allumé : niveau 1 à 5 ; 0 tant que rien n'a été choisi (le blanc propre au robot). */
    var ringLevel: Int by store.intPref("ringLevel", 0)

    /** Couleur de l'anneau allumé quand le code couleur est coupé (clé de [RingLook.Tint]). */
    var ringTint: String
        get() = store.stringOrNull("ringTint") ?: ThemePalettes.resolve(themeId()).ringTint.key
        set(v) { store.edit { putString("ringTint", v) } }

    /**
     * Luminosité de l'anneau pendant la veille : niveau 0 (éteint) à 5, ramené au niveau de l'anneau
     * allumé s'il le dépasse. Tant qu'il n'a pas été réglé, reprend l'ancien choix [standbyKnob] :
     * comme allumé, la veilleuse (niveau 1) ou éteint.
     */
    var ringStandbyLevel: Int
        get() = if (store.contains("ringStandbyLevel")) store.int("ringStandbyLevel", 0) else when (standbyKnob) {
            "off" -> 0
            "dim" -> 1
            else -> RingLook.MAX_LEVEL
        }
        set(v) { store.edit { putInt("ringStandbyLevel", v) } }

    /** Couleur de l'anneau pendant la veille quand le code couleur est coupé (clé de [RingLook.Tint]). */
    var ringStandbyTint: String
        get() = store.stringOrNull("ringStandbyTint") ?: ThemePalettes.resolve(themeId()).ringStandbyTint.key
        set(v) { store.edit { putString("ringStandbyTint", v) } }

    /** Revient aux teintes du thème, en gardant luminosité, code couleur d'état et mélanges personnalisés. */
    fun resetRingThemeColours() {
        store.edit { remove("ringTint").remove("ringStandbyTint") }
    }

    /** Couleur personnalisée de l'anneau allumé : son mélange de rouge, de vert et de blanc ; null tant que rien n'est composé. */
    var ringCustom: Rgb?
        get() = RingLook.parseMix(store.stringOrNull("ringCustom"))
        set(v) { store.edit { putString("ringCustom", v?.toString()) } }

    /** Couleur personnalisée de l'anneau pendant la veille. */
    var ringStandbyCustom: Rgb?
        get() = RingLook.parseMix(store.stringOrNull("ringStandbyCustom"))
        set(v) { store.edit { putString("ringStandbyCustom", v?.toString()) } }

    /** Les réglages de l'anneau réunis, tels que l'anneau les applique. */
    val ring: RingLook.Settings
        get() = RingLook.Settings(
            knobColours,
            ringLevel,
            RingLook.Tint.of(ringTint),
            ringStandbyLevel,
            RingLook.Tint.of(ringStandbyTint),
            ringCustom,
            ringStandbyCustom,
        )
}
