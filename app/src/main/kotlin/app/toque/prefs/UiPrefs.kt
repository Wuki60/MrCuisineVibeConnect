package app.toque.prefs

import app.toque.ui.ThemePalettes

/**
 * Réglages propres à l'interface : thème, couleurs, cuisson manuelle, veille,
 * bouton rotatif, horloge et alertes de mise à jour.
 */
internal class UiPrefs(private val store: PrefsStore) {
    /** Couleur d'accent de l'interface (une de Ui.ACCENTS, ou une couleur de la roue que Ui.accepts garde), 0 = celle du thème. */
    var accentColor: Int by store.intPref("accentColor", 0)

    /** Identifiant stable du thème, migré une fois depuis l'ancien booléen sans toucher aux autres réglages. */
    val themeId: String
        get() {
            val stored = store.stringOrNull("themeId")
            val resolved = ThemePalettes.resolve(stored ?: if (store.boolean("lightTheme", false)) "light" else "original")
            if (stored != resolved.id) {
                store.edit { putString("themeId", resolved.id).putBoolean("lightTheme", resolved.light) }
            }
            return resolved.id
        }

    /** Compatibilité téléphone / anciens réglages : un booléen choisit la palette intégrée en gardant l'accent. */
    var lightTheme: Boolean
        get() = ThemePalettes.resolve(themeId).light
        set(value) {
            store.edit {
                putString("themeId", if (value) "light" else "original")
                    .putBoolean("lightTheme", value)
            }
        }

    /** Sélection explicite d'un thème nommé : réinitialise l'accent si la palette change, garde la molette. */
    fun selectTheme(id: String) {
        val theme = ThemePalettes.resolve(id)
        if (themeId == theme.id) return
        store.edit {
            putString("themeId", theme.id)
                .putBoolean("lightTheme", theme.light)
                .putInt("accentColor", 0)
        }
    }

    /** Zéro signifie l'accent par défaut du thème choisi, sans toucher à l'anneau. */
    fun resetThemeColours() {
        accentColor = 0
    }

    /** Au démarrage, ouvrir directement la cuisson manuelle (comme l'appli d'origine). */
    var startManual: Boolean by store.boolPref("startManual", false)

    /** Après une cuisson manuelle, OK remet durée, température et vitesse à leur réglage d'ouverture. */
    var resetManualAfterCook: Boolean by store.boolPref("resetManualAfterCook", false)

    /** Un téléphone appairé peut lancer une cuisson manuelle (Réglages › Compagnon). */
    var remoteStart: Boolean by store.boolPref("remoteStart", true)

    /** Pas de la durée en cuisson manuelle : code de [app.toque.core.machine.DurationSteps] (toque, original, fine). */
    var durationSteps: String by store.stringPref("durationSteps", "toque")

    var sound: Boolean by store.boolPref("sound", true)

    /** Son joué quand la quantité à peser est atteinte (voir Sounds.WEIGH_SOUNDS). */
    var weighSound: String by store.stringPref("weighSound", "ding")

    /** Mise en veille de l'écran après ce nombre de minutes sans geste (0 : jamais). */
    var standbyMinutes: Int by store.intPref("standbyMinutes", 10)

    /** Pendant un programme, minutes sans geste avant que l'écran baisse sa luminosité (0 : jamais). */
    var jobDimMinutes: Int by store.intPref("jobDimMinutes", 0)

    /** Cette luminosité réduite, en pour cent ; 0 : la plus faible que l'écran sait tenir. */
    var jobDimBrightness: Int by store.intPref("jobDimBrightness", 20)

    /**
     * Pendant un programme, minutes sans geste avant que l'écran passe au noir comme en veille, avec l'étape et
     * son temps restant à la place de l'heure (0 : jamais).
     */
    var jobStandbyMinutes: Int by store.intPref("jobStandbyMinutes", 0)

    /**
     * Extinction totale (#74, Connect relié à sa base) : en veille au repos, la base coupe ses relais et le
     * rétroéclairage s'éteint.
     */
    var deepSleep: Boolean by store.boolPref("deepSleep", false)

    /**
     * Extinction totale en cours : le rétroéclairage est à 0 et la base en veille. Encore vrai au démarrage de
     * Toque (mise à jour, plantage pendant la veille) : on les rallume. Écrit tout de suite, hors du fil de l'interface.
     */
    var deepSleepActive: Boolean by store.boolPref("deepSleepActive", false, sync = true)

    /** Luminosité du rétroéclairage avant l'extinction totale (0 : pas encore lue). */
    var backlightLevel: Int by store.intPref("backlightLevel", 0)

    /** Fuseau horaire : « auto » (d'après la connexion Internet) ou un identifiant IANA choisi à la main. */
    var timeZone: String by store.stringPref("timeZone", "auto")

    /** Dernier fuseau appliqué avec succès (affiché dans les réglages). */
    var lastZone: String by store.stringPref("lastZone", "")

    var vendorSession: Boolean by store.boolPref("vendorSession", false)

    /** Bouton « Retour à Toque » à afficher : Toque a ouvert une autre appli (robot sans bouton Accueil). */
    var returnBubble: Boolean by store.boolPref("returnBubble", false)

    /** Ouvrir Toque au démarrage du robot (désactivé par « Revenir à l'appli d'origine »). */
    var bootLaunch: Boolean by store.boolPref("bootLaunch", true)

    var knobLeft: Int by store.intPref("knobLeft", -1)
    var knobRight: Int by store.intPref("knobRight", -1)
    var knobPress: Int by store.intPref("knobPress", -1)

    /** Vrai une fois le bouton rotatif réglé, vu en marche, ou déclaré absent de l'appareil. */
    var knobSetupDone: Boolean by store.boolPref("knobSetupDone", false)

    /** Le réglage guidé n'est proposé d'office qu'une fois ; ensuite, l'accueil le rappelle. */
    var knobSetupShown: Boolean by store.boolPref("knobSetupShown", false)

    /** Faux tant que rien ne dit que le bouton rotatif fonctionne : l'accueil affiche alors un rappel. */
    val knobReady: Boolean get() = knobSetupDone || knobLeft >= 0 || knobRight >= 0 || knobPress >= 0

    var welcomeDone: Boolean by store.boolPref("welcomeDone", false)

    /** Prévenir quand une nouvelle version de Toque est publiée (au démarrage et au réveil). */
    var updateAlerts: Boolean by store.boolPref("updateAlerts", true)
    var lastUpdateCheckMs: Long by store.longPref("lastUpdateCheckMs", 0L)

    /** Dernière version proposée par l'alerte, et quand (« Plus tard » ne la repropose pas tout de suite). */
    var updateAskedVersion: String by store.stringPref("updateAskedVersion", "")
    var updateAskedMs: Long by store.longPref("updateAskedMs", 0L)
}
