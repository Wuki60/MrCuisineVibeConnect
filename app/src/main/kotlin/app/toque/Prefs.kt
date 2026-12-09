package app.toque

import android.content.Context
import app.toque.core.i18n.tr
import app.toque.core.i18n.trKey
import app.toque.core.ring.Rgb
import app.toque.core.ring.RingLook
import app.toque.core.robot.RobotProfile
import app.toque.prefs.MachinePrefs
import app.toque.prefs.PrefsStore
import app.toque.prefs.RecipePrefs
import app.toque.prefs.RingPrefs
import app.toque.prefs.SyncPrefs
import app.toque.prefs.UiPrefs

/**
 * Réglages persistants de Toque (fichier privé `toque`).
 * Les réglages lus par `:machine` sont propagés par IPC via [app.toque.machine.MachineClient]
 * (et relus une fois au démarrage à froid de [app.toque.machine.MachineService]).
 * Chaque domaine est regroupé dans `app.toque.prefs` tout en conservant l'API directe de [Prefs].
 */
class Prefs(context: Context) {
    private val store = PrefsStore(context)
    private val machine = MachinePrefs(store)
    private val ui = UiPrefs(store)
    private val knobRing = RingPrefs(store) { ui.themeId }
    private val recipes = RecipePrefs(store)
    private val sync = SyncPrefs(store)

    enum class Mode(val key: String, private val fr: String) {
        DEMO("demo", trKey("Démo (base simulée)")),
        TWIN("twin", trKey("Jumeau numérique (PC)")),
        HARDWARE("hardware", trKey("Machine réelle"));

        val label: String get() = tr(fr)

        companion object {
            fun of(k: String?) = values().firstOrNull { it.key == k } ?: DEMO
        }
    }

    // --- Machine et robot ---

    var mode: Mode by machine::mode
    /** Langue de l'interface : « auto » (celle du système), « fr » ou « en ». */
    var language: String by machine::language
    var twinHost: String by machine::twinHost
    var twinPort: Int by machine::twinPort
    /**
     * Robot confirmé par la personne (identifiant de [app.toque.core.robot.RobotProfiles]) ; vide tant qu'elle ne l'a pas
     * confirmé : la liaison avec la base reste alors fermée en « Machine réelle ».
     */
    var robotId: String by machine::robotId
    val robotConfirmed: Boolean get() = machine.robotConfirmed
    /** Fiche du robot choisi (le Connect tant que rien n'est confirmé, comme avant les fiches). */
    val robot: RobotProfile get() = machine.robot
    /** Port série : réglage manuel sur le Connect (ancien réglage), sinon celui de la fiche. */
    var serialDevice: String by machine::serialDevice
    /** Appli d'origine : réglage manuel sur le Connect (ancien réglage), sinon celle de la fiche. */
    var vendorPackage: String by machine::vendorPackage
    var requireBowl: Boolean by machine::requireBowl
    /** Capteur du bol lu à l'envers (bases qui signalent « bol » quand il est retiré). */
    var invertBowl: Boolean by machine::invertBowl
    /** Montée progressive de la vitesse quand le contenu est chaud (≥ 60 °C). */
    var hotRamp: Boolean by machine::hotRamp
    /** Balance remise à zéro quand le bol vide est replacé sur le socle. */
    var bowlAutoZero: Boolean by machine::bowlAutoZero
    /** Masse du bol vide apprise (g), 0 = inconnue. */
    var emptyBowlG: Int by machine::emptyBowlG
    /** Horodatage du dernier crash (commit pour survivre à killProcess). */
    var lastCrashMs: Long by machine::lastCrashMs

    // --- Interface, thème, veille et bouton rotatif ---

    /** Couleur d'accent de l'interface (une de Ui.ACCENTS, ou une couleur de la roue que Ui.accepts garde), 0 = celle du thème. */
    var accentColor: Int by ui::accentColor
    /** Identifiant stable du thème, migré une fois depuis l'ancien booléen sans toucher aux autres réglages. */
    val themeId: String get() = ui.themeId
    /** Compatibilité téléphone / anciens réglages : un booléen choisit la palette intégrée en gardant l'accent. */
    var lightTheme: Boolean by ui::lightTheme
    fun selectTheme(id: String) = ui.selectTheme(id)
    fun resetThemeColours() = ui.resetThemeColours()

    /** Au démarrage, ouvrir directement la cuisson manuelle (comme l'appli d'origine). */
    var startManual: Boolean by ui::startManual
    /** Après une cuisson manuelle, OK remet durée, température et vitesse à leur réglage d'ouverture. */
    var resetManualAfterCook: Boolean by ui::resetManualAfterCook
    /** Un téléphone appairé peut lancer une cuisson manuelle (Réglages › Compagnon). */
    var remoteStart: Boolean by ui::remoteStart
    /** Pas de la durée en cuisson manuelle : code de [app.toque.core.machine.DurationSteps] (toque, original, fine). */
    var durationSteps: String by ui::durationSteps
    var sound: Boolean by ui::sound
    /** Son joué quand la quantité à peser est atteinte (voir Sounds.WEIGH_SOUNDS). */
    var weighSound: String by ui::weighSound

    /** Mise en veille de l'écran après ce nombre de minutes sans geste (0 : jamais). */
    var standbyMinutes: Int by ui::standbyMinutes
    /** Pendant un programme, minutes sans geste avant que l'écran baisse sa luminosité (0 : jamais). */
    var jobDimMinutes: Int by ui::jobDimMinutes
    /** Cette luminosité réduite, en pour cent ; 0 : la plus faible que l'écran sait tenir. */
    var jobDimBrightness: Int by ui::jobDimBrightness
    /**
     * Pendant un programme, minutes sans geste avant que l'écran passe au noir comme en veille, avec l'étape et
     * son temps restant à la place de l'heure (0 : jamais).
     */
    var jobStandbyMinutes: Int by ui::jobStandbyMinutes
    /** Extinction totale (#74, Connect relié à sa base) : en veille au repos, la base coupe ses relais et le rétroéclairage s'éteint. */
    var deepSleep: Boolean by ui::deepSleep
    /** Extinction totale en cours : le rétroéclairage est à 0 et la base en veille. */
    var deepSleepActive: Boolean by ui::deepSleepActive
    /** Luminosité du rétroéclairage avant l'extinction totale (0 : pas encore lue). */
    var backlightLevel: Int by ui::backlightLevel

    /** Fuseau horaire : « auto » (d'après la connexion Internet) ou un identifiant IANA choisi à la main. */
    var timeZone: String by ui::timeZone
    /** Dernier fuseau appliqué avec succès (affiché dans les réglages). */
    var lastZone: String by ui::lastZone

    var vendorSession: Boolean by ui::vendorSession
    /** Bouton « Retour à Toque » à afficher : Toque a ouvert une autre appli (robot sans bouton Accueil). */
    var returnBubble: Boolean by ui::returnBubble
    /** Ouvrir Toque au démarrage du robot (désactivé par « Revenir à l'appli d'origine »). */
    var bootLaunch: Boolean by ui::bootLaunch

    var knobLeft: Int by ui::knobLeft
    var knobRight: Int by ui::knobRight
    var knobPress: Int by ui::knobPress
    /** Vrai une fois le bouton rotatif réglé, vu en marche, ou déclaré absent de l'appareil. */
    var knobSetupDone: Boolean by ui::knobSetupDone
    /** Le réglage guidé n'est proposé d'office qu'une fois ; ensuite, l'accueil le rappelle. */
    var knobSetupShown: Boolean by ui::knobSetupShown
    /** Faux tant que rien ne dit que le bouton rotatif fonctionne : l'accueil affiche alors un rappel. */
    val knobReady: Boolean get() = ui.knobReady
    var welcomeDone: Boolean by ui::welcomeDone

    /** Prévenir quand une nouvelle version de Toque est publiée (au démarrage et au réveil). */
    var updateAlerts: Boolean by ui::updateAlerts
    var lastUpdateCheckMs: Long by ui::lastUpdateCheckMs
    /** Dernière version proposée par l'alerte, et quand (« Plus tard » ne la repropose pas tout de suite). */
    var updateAskedVersion: String by ui::updateAskedVersion
    var updateAskedMs: Long by ui::updateAskedMs

    // --- Anneau de la molette ---

    /** Ancien réglage de la molette pendant la veille (« normal », « dim » ou « off »). */
    var standbyKnob: String by knobRing::standbyKnob
    /** Code couleur sur l'anneau de la molette (problème, pause, à vous, en cours). */
    var knobColours: Boolean by knobRing::knobColours
    /** Luminosité de l'anneau allumé : niveau 1 à 5 ; 0 tant que rien n'a été choisi. */
    var ringLevel: Int by knobRing::ringLevel
    /** Couleur de l'anneau allumé quand le code couleur est coupé (clé de [RingLook.Tint]). */
    var ringTint: String by knobRing::ringTint
    /** Luminosité de l'anneau pendant la veille : niveau 0 à 5, ramené à [ringLevel] s'il le dépasse. */
    var ringStandbyLevel: Int by knobRing::ringStandbyLevel
    /** Couleur de l'anneau pendant la veille quand le code couleur est coupé (clé de [RingLook.Tint]). */
    var ringStandbyTint: String by knobRing::ringStandbyTint
    fun resetRingThemeColours() = knobRing.resetRingThemeColours()
    /** Couleur personnalisée de l'anneau allumé ; null tant que rien n'est composé. */
    var ringCustom: Rgb? by knobRing::ringCustom
    /** Couleur personnalisée de l'anneau pendant la veille. */
    var ringStandbyCustom: Rgb? by knobRing::ringStandbyCustom
    /** Les réglages de l'anneau réunis, tels que l'anneau les applique. */
    val ring: RingLook.Settings get() = knobRing.ring

    // --- Recettes et cuisson guidée ---

    /** Recettes : tare automatique en arrivant sur une étape de pesée. */
    var autoTareSteps: Boolean by recipes::autoTareSteps
    /** Recettes : enchaîner sans appui les étapes machine qui se suivent sans geste à faire. */
    var chainSteps: Boolean by recipes::chainSteps
    /** Vapeur (Connect) : préchauffer jusqu'à l'ébullition (10 min au plus) avant de décompter la cuisson. */
    var steamPreheat: Boolean by recipes::steamPreheat
    /** Programmes masqués de l'écran Programmes (noms de [app.toque.core.robot.Feature]), d'après #130. */
    var hiddenPrograms: Set<String> by recipes::hiddenPrograms
    /** Ordre des programmes de l'écran Programmes (noms de `Feature`) ; vide = l'ordre d'origine. */
    var programOrder: List<String> by recipes::programOrder
    var builtinVersion: Int by recipes::builtinVersion
    /** Recette guidée en cours (id + étape), pour reprendre après un redémarrage. */
    var guidedRecipe: String by recipes::guidedRecipe
    var guidedStep: Int by recipes::guidedStep
    /** Titre connu de la recette guidée, « id⇥titre » : l'accueil le montre avant le chargement du catalogue. */
    var guidedTitle: String by recipes::guidedTitle
    /** Réglages importés déjà vérifiés (« J'ai vérifié ce réglage »), clé = recette, étape et réglage. */
    var reviewedSteps: Set<String> by recipes::reviewedSteps
    /** Réglages refusés remplacés par le réglage permis le plus proche (« Utiliser … »). */
    var adaptedSteps: Set<String> by recipes::adaptedSteps
    /** Ajouter les recettes en ligne publiées seulement dans une autre langue. */
    var foreignRecipes: Boolean by recipes::foreignRecipes
    /** Langue du catalogue Lidl : « auto » ou un code du site (es-ES, fr-FR, …). */
    var recipeLanguage: String by recipes::recipeLanguage

    // --- Synchronisation (Lidl, toqueapp.org, Mealie) ---

    var autoSync: Boolean by sync::autoSync
    var lastSyncMs: Long by sync::lastSyncMs
    /** Résultat de la dernière synchro, écrit dans la langue d'alors (lastSyncLang). */
    var lastSyncResult: String by sync::lastSyncResult
    val lastSyncLang: String get() = sync.lastSyncLang

    /** Clé de ce robot sur toqueapp.org (vide : pas relié à un compte). Jamais affichée. */
    var siteToken: String by sync::siteToken
    /** Pseudo du compte Toque relié. */
    var siteUser: String by sync::siteUser
    val siteLinked: Boolean get() = sync.siteLinked
    /** Proposition de relier un compte Toque déjà faite (une seule fois, acceptée ou non). */
    var siteOffered: Boolean by sync::siteOffered
    /** Recevoir les recettes de la communauté (sans compte), avec la synchro. */
    var siteCommunity: Boolean by sync::siteCommunity
    /** Date (ISO, celle du site) de la recette la plus récente reçue ; vide : tout redemander. */
    var siteSince: String by sync::siteSince
    /** Langue des traductions demandée lors de la dernière synchro (autre langue : tout redemander). */
    var siteLang: String by sync::siteLang
    /** Version du format des recettes reçues du site. */
    var siteFormat: Int by sync::siteFormat
    /** Dernière liste complète (recettes retirées du site enlevées), en ms. */
    var siteFullMs: Long by sync::siteFullMs
    var siteLastMs: Long by sync::siteLastMs
    /** Résultat de la dernière synchro avec toqueapp.org, écrit dans la langue d'alors (siteLastLang). */
    var siteLastResult: String by sync::siteLastResult
    val siteLastLang: String get() = sync.siteLastLang
    /** Favoris changés ici, pas encore envoyés au site. */
    var sitePendingFavorites: Map<String, Boolean> by sync::sitePendingFavorites
    /** Recettes perso mises sur le site : identifiant perso → numéro sur le site. */
    var siteLinks: Map<String, Long> by sync::siteLinks
    /** Recettes perso publiées pour tous (les autres de [siteLinks] sont privées, sur le compte seulement). */
    var sitePublic: Set<String> by sync::sitePublic
    /** Recettes perso pour lesquelles on a répondu « Garder pour moi » : ne plus demander. */
    var siteKeepLocal: Set<String> by sync::siteKeepLocal
    fun forgetSite() = sync.forgetSite()

    /** Adresse du serveur Mealie relié (« http://mealie.lan:9000 ») ; vide : aucun. */
    var mealieUrl: String by sync::mealieUrl
    /** Jeton d'API du robot sur ce serveur (jamais affiché ni écrit dans le journal). */
    var mealieToken: String by sync::mealieToken
    /** Numéro du jeton créé par le robot (retiré du serveur en déliant) ; 0 : jeton collé à la main. */
    var mealieTokenId: Long by sync::mealieTokenId
    val mealieLinked: Boolean get() = sync.mealieLinked
    var mealieLastMs: Long by sync::mealieLastMs
    /** Résultat de la dernière synchro avec Mealie, écrit dans la langue d'alors (mealieLastLang). */
    var mealieLastResult: String by sync::mealieLastResult
    val mealieLastLang: String get() = sync.mealieLastLang
    fun forgetMealie() = sync.forgetMealie()
}
