package app.toque.prefs

/** Réglages des recettes, programmes et suivi de cuisson guidée. */
internal class RecipePrefs(private val store: PrefsStore) {
    /** Recettes : tare automatique en arrivant sur une étape de pesée. */
    var autoTareSteps: Boolean by store.boolPref("autoTareSteps", true)

    /** Recettes : enchaîner sans appui les étapes machine qui se suivent sans geste à faire. */
    var chainSteps: Boolean by store.boolPref("chainSteps", true)

    /** Vapeur (Connect) : préchauffer jusqu'à l'ébullition (10 min au plus) avant de décompter la cuisson. */
    var steamPreheat: Boolean by store.boolPref("steamPreheat", true)

    /** Programmes masqués de l'écran Programmes (noms de [app.toque.core.robot.Feature]), d'après #130. */
    var hiddenPrograms: Set<String> by store.stringSetPref("hiddenPrograms")

    /** Ordre des programmes de l'écran Programmes (noms de `Feature`) ; vide = l'ordre d'origine. */
    var programOrder: List<String> by store.stringListPref("programOrder")

    var builtinVersion: Int by store.intPref("builtinVersion", 0)

    /** Recette guidée en cours (id + étape), pour reprendre après un redémarrage. */
    var guidedRecipe: String by store.stringPref("guidedRecipe", "")
    var guidedStep: Int by store.intPref("guidedStep", 0)

    /** Titre connu de la recette guidée, « id⇥titre » : l'accueil le montre avant le chargement du catalogue. */
    var guidedTitle: String by store.stringPref("guidedTitle", "")

    /** Réglages importés déjà vérifiés (« J'ai vérifié ce réglage »), clé = recette, étape et réglage. */
    var reviewedSteps: Set<String> by store.stringSetPref("reviewedSteps")

    /**
     * Réglages refusés remplacés d'un appui par le réglage permis le plus proche (« Utiliser … »),
     * clé = recette, étape, réglage de la recette et réglage adopté.
     */
    var adaptedSteps: Set<String> by store.stringSetPref("adaptedSteps")

    /** Ajouter les recettes en ligne publiées seulement dans une autre langue. */
    var foreignRecipes: Boolean by store.boolPref("foreignRecipes", false)

    /**
     * Langue du catalogue Lidl : « auto » (d'après l'interface ; le catalan → espagnol) ou un code
     * du site (es-ES, fr-FR, …). Indépendant de la langue de l'interface.
     */
    var recipeLanguage: String by store.stringPref("recipeLanguage", "auto")
}
