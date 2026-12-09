package app.toque.prefs

/** Réglages de synchronisation des recettes : Lidl, toqueapp.org et Mealie. */
internal class SyncPrefs(private val store: PrefsStore) {
    // ------------------------------------------------------------------ Lidl

    var autoSync: Boolean by store.boolPref("autoSync", true)
    var lastSyncMs: Long by store.longPref("lastSyncMs", 0L)

    /** Résultat de la dernière synchro, écrit dans la langue d'alors (lastSyncLang). */
    var lastSyncResult: String by store.localizedResultPref("lastSyncResult", "lastSyncLang")
    val lastSyncLang: String get() = store.stringOrNull("lastSyncLang") ?: ""

    // ------------------------------------------------------------------ toqueapp.org

    /** Clé de ce robot sur toqueapp.org (vide : pas relié à un compte). Jamais affichée. */
    var siteToken: String by store.stringPref("siteToken", "")

    /** Pseudo du compte Toque relié. */
    var siteUser: String by store.stringPref("siteUser", "")
    val siteLinked: Boolean get() = siteToken.isNotBlank()

    /** Proposition de relier un compte Toque déjà faite (une seule fois, acceptée ou non). */
    var siteOffered: Boolean by store.boolPref("siteOffered", false)

    /** Recevoir les recettes de la communauté (sans compte), avec la synchro. */
    var siteCommunity: Boolean by store.boolPref("siteCommunity", true)

    /** Date (ISO, celle du site) de la recette la plus récente reçue ; vide : tout redemander. */
    var siteSince: String by store.stringPref("siteSince", "")

    /** Langue des traductions demandée lors de la dernière synchro (autre langue : tout redemander). */
    var siteLang: String by store.stringPref("siteLang", "")

    /**
     * Version de ce que l'appli garde des recettes du site : plus petite que SiteAccount.FORMAT, la
     * prochaine synchro redemande toutes les recettes une fois (ex. pour recevoir leurs photos).
     */
    var siteFormat: Int by store.intPref("siteFormat", 0)

    /** Dernière liste complète (recettes retirées du site enlevées), en ms. */
    var siteFullMs: Long by store.longPref("siteFullMs", 0L)
    var siteLastMs: Long by store.longPref("siteLastMs", 0L)

    /** Résultat de la dernière synchro avec toqueapp.org, écrit dans la langue d'alors (siteLastLang). */
    var siteLastResult: String by store.localizedResultPref("siteLastResult", "siteLastLang")
    val siteLastLang: String get() = store.stringOrNull("siteLastLang") ?: ""

    /** Favoris changés ici, pas encore envoyés au site. */
    var sitePendingFavorites: Map<String, Boolean> by store.booleanMapPref("sitePendingFavorites")

    /** Recettes perso mises sur le site : identifiant perso → numéro sur le site. */
    var siteLinks: Map<String, Long> by store.longMapPref("siteLinks")

    /** Recettes perso publiées pour tous (les autres de [siteLinks] sont privées, sur le compte seulement). */
    var sitePublic: Set<String> by store.stringSetPref("sitePublic")

    /** Recettes perso pour lesquelles on a répondu « Garder pour moi » : ne plus demander. */
    var siteKeepLocal: Set<String> by store.stringSetPref("siteKeepLocal")

    /** Oublie le compte relié (les recettes reçues restent). */
    fun forgetSite() {
        store.edit { remove("siteToken").remove("siteUser").remove("sitePendingFavorites") }
    }

    // ------------------------------------------------------------------ Mealie (serveur de recettes auto-hébergé)

    /** Adresse du serveur Mealie relié (« http://mealie.lan:9000 ») ; vide : aucun. */
    var mealieUrl: String by store.stringPref("mealieUrl", "")

    /** Jeton d'API du robot sur ce serveur (jamais affiché ni écrit dans le journal). */
    var mealieToken: String by store.stringPref("mealieToken", "")

    /** Numéro du jeton créé par le robot (retiré du serveur en déliant) ; 0 : jeton collé à la main. */
    var mealieTokenId: Long by store.longPref("mealieTokenId", 0L)
    val mealieLinked: Boolean get() = mealieUrl.isNotBlank() && mealieToken.isNotBlank()
    var mealieLastMs: Long by store.longPref("mealieLastMs", 0L)

    /** Résultat de la dernière synchro avec Mealie, écrit dans la langue d'alors (mealieLastLang). */
    var mealieLastResult: String by store.localizedResultPref("mealieLastResult", "mealieLastLang")
    val mealieLastLang: String get() = store.stringOrNull("mealieLastLang") ?: ""

    /** Oublie le serveur Mealie relié. */
    fun forgetMealie() {
        store.edit {
            remove("mealieUrl")
                .remove("mealieToken")
                .remove("mealieTokenId")
                .remove("mealieLastResult")
                .remove("mealieLastMs")
        }
    }
}
