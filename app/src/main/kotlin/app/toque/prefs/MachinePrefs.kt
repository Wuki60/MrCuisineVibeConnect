package app.toque.prefs

import app.toque.Prefs
import app.toque.core.i18n.I18n
import app.toque.core.robot.RobotProfile
import app.toque.core.robot.RobotProfiles

/**
 * Réglages du robot et de la liaison avec la base moteur.
 * Écrits avec `commit()` (`sync = true`) pour survivre aux redémarrages et être propagés
 * vers le processus `:machine` par IPC.
 */
internal class MachinePrefs(private val store: PrefsStore) {
    var mode: Prefs.Mode
        get() = Prefs.Mode.of(store.stringOrNull("mode"))
        set(v) { store.edit(sync = true) { putString("mode", v.key) } }

    /** Langue de l'interface : « auto » (celle du système), « fr » ou « en ». */
    var language: String by store.stringPref("language", I18n.AUTO, sync = true)

    var twinHost: String by store.stringPref("twinHost", "127.0.0.1", sync = true)
    var twinPort: Int by store.intPref("twinPort", 8765, sync = true)

    /**
     * Robot confirmé par la personne (identifiant de [RobotProfiles]) ; vide tant qu'elle ne l'a pas
     * confirmé : la liaison avec la base reste alors fermée en « Machine réelle ».
     */
    var robotId: String by store.stringPref("robotId", "", sync = true)

    val robotConfirmed: Boolean get() = RobotProfiles.byId(robotId) != null

    /** Fiche du robot choisi (le Connect tant que rien n'est confirmé, comme avant les fiches). */
    val robot: RobotProfile get() = RobotProfiles.byId(robotId) ?: RobotProfiles.MC_CONNECT

    /** Port série : réglage manuel sur le Connect (ancien réglage), sinon celui de la fiche. */
    var serialDevice: String
        get() = (if (robot === RobotProfiles.MC_CONNECT) store.stringOrNull("serialDevice") else null) ?: robot.serialDevice
        set(v) { store.edit(sync = true) { putString("serialDevice", v) } }

    /** Appli d'origine : réglage manuel sur le Connect (ancien réglage), sinon celle de la fiche. */
    var vendorPackage: String
        get() = (if (robot === RobotProfiles.MC_CONNECT) store.stringOrNull("vendorPackage") else null) ?: robot.vendorPackage
        set(v) { store.edit(sync = true) { putString("vendorPackage", v) } }

    var requireBowl: Boolean by store.boolPref("requireBowl", false, sync = true)

    /** Capteur du bol lu à l'envers (bases qui signalent « bol » quand il est retiré). */
    var invertBowl: Boolean by store.boolPref("invertBowl", false, sync = true)

    /** Montée progressive de la vitesse quand le contenu est chaud (≥ 60 °C). */
    var hotRamp: Boolean by store.boolPref("hotRamp", true, sync = true)

    /** Balance remise à zéro quand le bol vide est replacé sur le socle. */
    var bowlAutoZero: Boolean by store.boolPref("bowlAutoZero", true, sync = true)

    /** Masse du bol vide apprise (g), 0 = inconnue. */
    var emptyBowlG: Int by store.intPref("emptyBowlG", 0, sync = true)

    /** Horodatage du dernier crash (commit pour survivre à killProcess). */
    var lastCrashMs: Long by store.longPref("lastCrashMs", 0L, sync = true)
}
