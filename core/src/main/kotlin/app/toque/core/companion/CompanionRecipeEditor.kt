package app.toque.core.companion

import app.toque.core.i18n.tr
import app.toque.core.recipes.OwnStepSettings
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeRules
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.UserRecipes
import app.toque.core.robot.RobotProfile

/**
 * Écriture des recettes perso depuis un téléphone (création idempotente par brouillon, édition, copie
 * « Ma version ») et réglage du propriétaire sur les étapes Mealie. Les vérifications critiques
 * ([isCooking], état stocké, éditeur ouvert) sont revérifiées sur le fil de l'appli juste avant
 * l'écriture ; [created] garde son propre verrou court et ne bloque jamais sur [host].
 */
internal class CompanionRecipeEditor(
    private val host: CompanionHost,
    private val clock: CompanionClock,
    private val isCooking: (String) -> Boolean,
    private val onSaved: (RecipeWrite) -> RecipeWrite,
    private val profileProvider: () -> RobotProfile,
) {
    /** Créations déjà faites, par brouillon du téléphone : une création répétée (réponse perdue) ne crée pas deux recettes. */
    private class Created(val id: String, var version: String)
    private val created = LinkedHashMap<String, Created>()

    private fun unsupportedEdit() = EditError(409, "unsupported", tr("Le robot n'enregistre pas les recettes du téléphone"))
    private fun notMine() = EditError(409, "not_user", tr("Seules vos recettes se modifient : faites « Ma version »"))
    private fun notFound() = EditError(404, "not_found", tr("Recette introuvable"))
    private fun cooking() = EditError(409, "cooking", tr("Recette en cours sur le robot"))
    private fun ownUnsupported() = EditError(409, "unsupported", tr("Le robot ne prend pas votre réglage depuis le téléphone"))

    /** L'hôte prend les réglages d'étape tapés sur le téléphone (lot B). */
    val takesSettings: Boolean get() = host.writesRecipes && host.writesMachineSteps

    /** Ce que l'éditeur d'étape du robot choisi propose, chez un hôte qui prend les réglages ; null sinon. */
    private fun settingsWire(): StepSettingsWire? = if (takesSettings) StepSettingsWire.of(profileProvider()) else null

    /** Une recette enregistrée telle que l'éditeur du téléphone la lit, avec ce que l'éditeur d'étape propose. */
    fun editableOf(r: Recipe): EditableRecipe = EditableRecipe.of(r, settingsWire())

    /** GET /api/recipes/{id}/edit : une recette perso telle qu'enregistrée, avec sa version. */
    fun editable(id: String): Pair<EditableRecipe?, EditError?> {
        if (!host.writesRecipes) return null to unsupportedEdit()
        val r = host.storedRecipe(id) ?: return null to notFound()
        if (!UserRecipes.isUser(id)) return null to notMine()
        return editableOf(r) to null
    }

    /** GET /api/editor : les bornes de l'éditeur pour une recette nouvelle, et ses réglages chez un hôte qui les prend. */
    fun editor(): Pair<EditorWire?, EditError?> {
        if (!host.writesRecipes) return null to unsupportedEdit()
        return EditorWire(EditLimitsWire(), settingsWire()) to null
    }

    /**
     * Enregistre la recette perso [id] écrite sur le téléphone. Refusé (409) pendant qu'elle est cuisinée
     * sur le robot, ouverte dans son éditeur, ou si la version envoyée n'est plus la sienne ; puis jugée
     * par les limites de l'éditeur (422). Tout se revérifie sur le fil de l'appli, juste avant d'écrire.
     */
    fun saveRecipe(phone: Phone, id: String, req: RecipeEditRequest): RecipeWrite {
        if (!host.writesRecipes) return RecipeWrite(error = unsupportedEdit())
        if (!UserRecipes.isUser(id)) return RecipeWrite(error = if (host.storedRecipe(id) == null) notFound() else notMine())
        if (isCooking(id)) return RecipeWrite(error = cooking())
        val w = host.writeRecipe(id) { stored, inEditor ->
            decideSave(id, stored, inEditor, req.version) { RecipeEdits.apply(stored!!, stored, req, profileProvider()).from(phone.name) }
        }
        return onSaved(w)
    }

    private fun decideSave(id: String, stored: Recipe?, inEditor: Boolean, version: String?, build: () -> RecipeWrite): RecipeWrite = when {
        stored == null -> RecipeWrite(error = notFound())
        isCooking(id) -> RecipeWrite(error = cooking())
        inEditor -> RecipeWrite(error = EditError(409, "editing", tr("Recette ouverte dans l'éditeur du robot")))
        RecipeEdits.version(stored) != version -> RecipeWrite(error = EditError(409, "stale", tr("La recette a changé sur le robot")))
        else -> build()
    }

    /**
     * Nouvelle recette perso écrite sur le téléphone : le robot lui donne son identifiant. Une seconde
     * demande avec le même brouillon (réponse perdue) enregistre sur la recette déjà créée, tant qu'elle
     * n'a pas changé sur le robot depuis.
     */
    fun createRecipe(phone: Phone, req: RecipeEditRequest): RecipeWrite {
        if (!host.writesRecipes) return RecipeWrite(error = unsupportedEdit())
        val key = phone.id + "|" + req.draft
        val known = synchronized(created) { created[key] }
        if (known != null) {
            if (isCooking(known.id)) return RecipeWrite(error = cooking())
            val w = host.writeRecipe(known.id) { stored, inEditor ->
                decideSave(known.id, stored, inEditor, known.version) { RecipeEdits.apply(stored!!, stored, req, profileProvider()).from(phone.name) }
            }
            return onSaved(w).also { r -> r.saved?.let { synchronized(created) { known.version = RecipeEdits.version(it) } } }
        }
        val now = clock.wallMs()
        var w = RecipeWrite()
        // Identifiant déjà pris (même titre, même milliseconde) : le suivant.
        for (attempt in 0 until 4) {
            val id = UserRecipes.newId(req.title.ifBlank { "recette" }, now + attempt)
            w = host.writeRecipe(id) { stored, _ ->
                if (stored != null) RecipeWrite(error = EditError(409, "busy", tr("Réessayez dans un instant")))
                else RecipeEdits.apply(UserRecipes.blank(now).copy(id = id), null, req, profileProvider()).from(phone.name)
            }
            if (w.error?.code != "busy") break
        }
        val r = onSaved(w)
        r.saved?.let {
            synchronized(created) {
                created[key] = Created(it.id, RecipeEdits.version(it))
                // Les 32 dernières seulement (sous-classe évitée : ponts absents d'Android 6).
                while (created.size > 32) created.remove(created.keys.first())
            }
        }
        return r
    }

    /**
     * « Ma version » d'une recette Lidl : sa copie à soi, telle que le robot l'affiche (comme le bouton de
     * la page de la recette), enregistrée tout de suite dans « Mes recettes ». La recette Lidl ne change pas.
     */
    fun copyRecipe(@Suppress("UNUSED_PARAMETER") phone: Phone, id: String): RecipeWrite {
        if (!host.writesRecipes) return RecipeWrite(error = unsupportedEdit())
        val shown = host.recipe(id) ?: return RecipeWrite(error = notFound())
        if (UserRecipes.isUser(id)) return RecipeWrite(error = EditError(409, "already_user", tr("C'est déjà une de vos recettes")))
        val now = clock.wallMs()
        var w = RecipeWrite()
        for (attempt in 0 until 4) {
            val copy = UserRecipes.copyOf(shown, now + attempt)
            w = host.writeRecipe(copy.id) { stored, _ ->
                when {
                    stored != null -> RecipeWrite(error = EditError(409, "busy", tr("Réessayez dans un instant")))
                    else -> RecipeRules.check(copy, copy, machines = false)?.let { RecipeWrite(error = EditError.of(it)) } ?: RecipeWrite(saved = copy)
                }
            }
            if (w.error?.code != "busy") break
        }
        return onSaved(w)
    }

    // ------------------------------------------------------------------ réglage du propriétaire d'une étape (Mealie)

    /**
     * La fiche de [rec] (telle que le robot l'affiche) pour un téléphone : chez un hôte qui prend le réglage du
     * propriétaire depuis un téléphone, une recette qui en prend (Mealie) porte `ownSettings`, l'empreinte et
     * l'auteur du réglage de chaque étape.
     */
    fun detail(rec: Recipe, baseServings: Int): RecipeDetail {
        val own = if (host.takesOwnSteps && OwnStepSettings.appliesTo(rec)) host.ownSteps(rec.id)?.takeIf { OwnStepSettings.appliesTo(it.source) } else null
        return Wires.recipe(rec, baseServings, own)
    }

    private fun ownWire(r: OwnStepsRead) = OwnStepsWire.of(r, StepSettingsWire.of(profileProvider()))

    /** GET /api/recipes/{id}/steps : les étapes d'une recette qui prend le réglage du propriétaire, et l'éditeur d'étape du robot. */
    fun ownSteps(id: String): Pair<OwnStepsWire?, EditError?> {
        if (!host.takesOwnSteps) return null to ownUnsupported()
        val r = host.ownSteps(id) ?: return null to notFound()
        if (!OwnStepSettings.appliesTo(r.source)) return null to OwnStepEdits.notAllowed()
        return ownWire(r) to null
    }

    /**
     * Le réglage de l'étape [index] de la recette [id] donné depuis [phone] ([clear] : retour au réglage de la
     * recette ; sinon [machine], null pour « sans le robot ») ; [key] : l'empreinte de l'étape que le téléphone a
     * lue. Refusé (409) pendant que la recette est cuisinée sur le robot, ou si l'étape n'est plus celle-là
     * (« stale ») ; jugé ensuite ([OwnStepEdits.decide]). Tout se revérifie sur le fil de l'appli, juste avant
     * d'écrire. Enregistré comme venu d'un téléphone : à vérifier sur le robot avant son lancement.
     */
    fun writeOwnStep(phone: Phone, id: String, index: Int, key: String, machine: StepMachine?, clear: Boolean): Pair<OwnStepsWire?, EditError?> {
        if (!host.takesOwnSteps) return null to ownUnsupported()
        if (isCooking(id)) return null to cooking()
        val w = host.writeOwnStep(id) { read ->
            if (isCooking(id)) OwnStepWrite(error = cooking())
            else OwnStepEdits.decide(read, index, key, machine, clear, profileProvider()).from(phone.name)
        }
        val after = w.after
        if (w.error != null || after == null) return null to (w.error ?: EditError.of(CommandResult.noAnswer()))
        return ownWire(after) to null
    }
}
