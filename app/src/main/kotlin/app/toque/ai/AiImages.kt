package app.toque.ai

import app.toque.core.ai.AiRecipes
import app.toque.core.i18n.tr
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.UserRecipes
import app.toque.ui.MainActivity
import app.toque.ui.Ui
import app.toque.ui.screens.RecipeScreen
import java.io.File
import java.lang.ref.WeakReference

/**
 * Images des recettes IA : une demande par recette à la fois, qui va au bout même si l'écran change.
 * L'image arrivée est rangée avec les photos des autres sources et son nom noté dans la recette ;
 * rien n'est créé sans que la personne l'ait demandé (à l'enregistrement, selon le réglage, ou depuis la fiche).
 */
internal object AiImages {
    /** Recettes dont l'image est en cours de création (fil principal seulement). */
    private val running = HashSet<String>()
    private val listeners = ArrayList<() -> Unit>()

    fun running(id: String): Boolean = id in running

    /** Prévient quand une création commence ou finit ; rend de quoi se désabonner. */
    fun listen(l: () -> Unit): () -> Unit {
        listeners += l
        return { listeners -= l }
    }

    private fun changed() {
        for (l in ArrayList(listeners)) l()
    }

    /** Une image peut être créée pour [r] : recette IA enregistrée, assistant prêt, pas de création en cours. */
    fun possible(a: MainActivity, r: Recipe): Boolean =
        r.aiAssisted && UserRecipes.isUser(r.id) && r.id !in running && AiSettings(a).imageReady

    fun generate(a: MainActivity, recipe: Recipe) {
        if (!possible(a, recipe)) return
        val id = recipe.id
        val app = a.app
        val repo = app.recipes
        val activity = WeakReference(a)
        running += id
        changed()
        AiClient.image(app, recipe, repo.imagesDir) { result ->
            running -= id
            val name = result.value
            val current = if (name != null) repo.get(id) else null
            if (name != null && current != null) {
                val old = current.image
                repo.photoSaved(name)
                repo.saveUser(current.copy(image = name))
                // L'image d'avant (une autre création) ne sert plus ; une photo d'une autre source n'est pas touchée.
                if (old != name && AiRecipes.isImage(old)) repo.removeUnusedImage(old)
                repo.photosChanged()
            } else if (name != null) {
                // Recette supprimée entre-temps : son image ne reste pas.
                repo.runInBackground { File(repo.imagesDir, name).delete() }
            }
            changed()
            val shown = activity.get()?.takeUnless { it.isFinishing || it.isDestroyed } ?: return@image
            if (name == null) {
                shown.toast(result.error ?: tr("Réponse IA invalide ou incomplète. Réessayez."), Ui.WARN)
            } else if (current != null) {
                shown.toast(tr("Image de la recette créée"), Ui.OK)
                // La fiche ouverte sur cette recette reprend la recette avec son image.
                val page = shown.current as? RecipeScreen
                if (page != null && page.recipe.id == id && !shown.overlayShown) repo.get(id)?.let { shown.replace(RecipeScreen(shown, it)) }
            }
        }
    }
}
