package app.toque.core.companion

import app.toque.core.i18n.tr
import app.toque.core.machine.JobKind
import app.toque.core.machine.JobState
import app.toque.core.machine.LinkState
import app.toque.core.machine.PauseReason
import app.toque.core.machine.Snapshot

internal fun JobState?.isEnded(): Boolean = this == JobState.FINISHED || this == JobState.ABORTED

/**
 * Calcul pur des permissions d'un téléphone à partir de l'état de la machine, des capacités de
 * l'hôte et du suivi de la pause. Appelé sous le verrou de [CompanionHub].
 */
internal object CompanionPermissions {

    fun compute(
        snap: Snapshot,
        host: CompanionHost,
        remoteStart: Boolean,
        hasSession: Boolean,
        hasWaiting: Boolean,
        pauseKnown: Boolean,
        pauseBowl: Boolean,
        lidTaint: Boolean,
    ): Permissions {
        val st = if (snap.jobActive) snap.state else null
        val pause = if (st == JobState.RUNNING || st == JobState.STARTING) Permission.YES
            else Permission.no("nothing_running", tr("Rien à mettre en pause"))
        val stop = if ((st != null && !st.isEnded()) || snap.turboActive) Permission.YES
            else Permission.no("nothing_running", tr("Rien à arrêter"))
        val adjust = when {
            st == null || st.isEnded() || st == JobState.STOPPING -> Permission.no("nothing_running", tr("Rien à régler"))
            snap.hasFault -> Permission.no("fault", tr("Alerte en cours : voyez le robot"))
            snap.kind != JobKind.MANUAL || snap.phaseCount != 1 -> Permission.no("fixed", tr("Réglage fixe pour ce programme"))
            else -> Permission.YES
        }
        val tare = if (snap.link == LinkState.READY) Permission.YES else Permission.no("link", tr("Base moteur non prête"))
        val remove = if (hasWaiting) Permission.YES else Permission.no("no_waiting", tr("Aucune recette en attente"))
        val favorite = if (host.setsFavorites) Permission.YES
            else Permission.no("unsupported", tr("Le robot ne change pas les favoris depuis le téléphone"))
        val edit = if (host.writesRecipes) Permission.YES
            else Permission.no("unsupported", tr("Le robot n'enregistre pas les recettes du téléphone"))
        val look = if (host.setsAppearance) Permission.YES
            else Permission.no("unsupported", tr("Le robot ne change pas son apparence depuis le téléphone"))
        val own = if (host.takesOwnSteps) Permission.YES
            else Permission.no("unsupported", tr("Le robot ne prend pas votre réglage depuis le téléphone"))
        return Permissions(
            pause = pause,
            resume = resume(snap, pauseKnown, pauseBowl, lidTaint),
            stop = stop,
            adjust = adjust,
            tare = tare,
            sendRecipe = Permission.YES,
            removeWaiting = remove,
            start = start(snap, remoteStart, hasSession),
            clear = clear(snap),
            favorite = favorite,
            stopRecipe = stopRecipe(host, hasSession),
            editRecipes = edit,
            setAppearance = look,
            renamePhone = Permission.YES,
            ownSettings = own,
            skipPreheat = skipPreheat(snap, host),
        )
    }

    /** Ce que peut un téléphone en lecture seule : rien commander (il peut seulement se renommer). */
    fun readOnly(): Permissions = Permissions.readOnly()

    /** Règle de reprise depuis un téléphone : pause demandée (USER), couvercle resté fermé et bol en place tout du long. */
    fun resume(snap: Snapshot, pauseKnown: Boolean, pauseBowl: Boolean, lidTaint: Boolean): Permission {
        if (!snap.jobActive || snap.state != JobState.PAUSED) return Permission.no("not_paused", tr("Le programme n'est pas en pause"))
        if (snap.hasFault) return Permission.no("fault", tr("Alerte en cours : voyez le robot"))
        return when {
            snap.pauseReason == PauseReason.LID.name ->
                if (pauseBowl || snap.bowlRemoved) Permission.no("bowl_removed", tr("Bol retiré : reprenez sur le robot"))
                else Permission.no("lid_opened", tr("Couvercle ouvert : reprenez sur le robot"))
            snap.pauseReason != PauseReason.USER.name -> Permission.no("safety", tr("Arrêt de sécurité : reprenez sur le robot"))
            !pauseKnown -> Permission.no("pause_unknown", tr("Début de la pause non suivi : reprenez sur le robot"))
            lidTaint || snap.lidOpen || snap.bowlRemoved ->
                Permission.no("lid_opened_during_pause", tr("Le couvercle a été ouvert pendant la pause : reprenez sur le robot"))
            snap.hot && snap.jobSpeed >= 4 && !snap.hotBlendConfirmed -> Permission.no("hot_blend", tr("Contenu chaud : reprenez sur le robot"))
            snap.link != LinkState.READY -> Permission.no("link", tr("Base moteur non prête"))
            else -> Permission.YES
        }
    }

    /**
     * Règle de lancement d'une cuisson manuelle depuis un téléphone (conditions 1 à 5 de
     * docs/COMPANION.md §6) : interrupteur du robot, base prête et éveillée, rien en cours, pas de recette
     * ouverte, couvercle fermé et bol en place. Les réglages sont vérifiés à part.
     * Base en veille (extinction totale) : le refus du contrôleur, dit ici pour que le téléphone le sache
     * avant d'avoir réglé sa cuisson.
     */
    fun start(snap: Snapshot, remoteStart: Boolean, hasSession: Boolean): Permission {
        val st = if (snap.jobActive) snap.state else null
        return when {
            !remoteStart -> Permission.no("disabled", tr("Lancement depuis le téléphone coupé sur le robot"))
            snap.standby -> Permission.no("standby", tr("Base en veille : touchez l'écran du robot pour la réveiller"))
            snap.link != LinkState.READY || !snap.hasSample -> Permission.no("link", tr("Base moteur non prête"))
            snap.hasFault -> Permission.no("fault", tr("Alerte en cours : voyez le robot"))
            (st != null && !st.isEnded()) || snap.turboActive -> Permission.no("busy", tr("Un programme est déjà en cours sur le robot"))
            hasSession -> Permission.no("recipe", tr("Une recette est en cours sur le robot"))
            snap.bowlRemoved -> Permission.no("bowl", tr("Remettez le bol sur le robot"))
            snap.lidOpen -> Permission.no("lid", tr("Fermez le couvercle sur le robot"))
            !snap.bowlDetected -> Permission.no("bowl", tr("Bol non détecté sur le robot"))
            else -> Permission.YES
        }
    }

    /** « OK » : un programme terminé ou arrêté est encore affiché sur le robot. */
    fun clear(snap: Snapshot): Permission =
        if (snap.jobActive && snap.state.isEnded()) Permission.YES
        else Permission.no("nothing_ended", tr("Aucun programme terminé à fermer"))

    /** « Arrêter la recette » : une recette guidée est ouverte sur le robot (et l'hôte sait l'arrêter). */
    fun stopRecipe(host: CompanionHost, hasSession: Boolean): Permission = when {
        !host.stopsRecipes -> Permission.no("unsupported", tr("Le robot n'arrête pas la recette depuis le téléphone"))
        !hasSession -> Permission.no("no_recipe", tr("Aucune recette en cours sur le robot"))
        else -> Permission.YES
    }

    /** « Passer le préchauffage » : une vapeur préchauffe (et l'hôte sait le passer). */
    fun skipPreheat(snap: Snapshot, host: CompanionHost): Permission = when {
        !host.skipsPreheat -> Permission.no("unsupported", tr("Le robot ne peut pas passer le préchauffage"))
        !snap.jobActive || !snap.preheating || snap.state.isEnded() -> Permission.no("no_preheat", tr("Pas de préchauffage en cours"))
        snap.hasFault -> Permission.no("fault", tr("Alerte en cours : voyez le robot"))
        else -> Permission.YES
    }
}
