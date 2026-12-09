package app.toque.ui.screens

import app.toque.Prefs
import app.toque.core.companion.CookSession
import app.toque.core.companion.WaitingFor
import app.toque.core.i18n.tr
import app.toque.core.machine.EventType
import app.toque.core.machine.JobKind
import app.toque.core.machine.JobSpec
import app.toque.core.machine.JobState
import app.toque.core.machine.MachineEvent
import app.toque.core.machine.SafetyPolicy
import app.toque.core.machine.Snapshot
import app.toque.core.recipes.PermittedSetting
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.StepProgram

/**
 * État pur et règles d'enchaînement d'une session de cuisine guidée ([CookScreen]) :
 * vérifications et adaptations des étapes, enchaînement automatique ([series], [continues],
 * [chainLength]), état de pesée / tare automatique, suivi du programme lancé et session compagnon.
 */
class CookSessionHelper(
    private val recipe: Recipe,
    reviewedSteps: Set<String> = emptySet(),
    adaptedSteps: Set<String> = emptySet(),
) {
    /** « Arrêter la recette » confirmé : plus rien ne part d'ici (étape enchaînée en attente comprise). */
    var stopped = false

    /** Cuisson déjà comptée (« Récentes », « Les plus cuisinées ») pendant cet écran. */
    var counted = false

    /** Réglages importés déjà vérifiés lors d'une cuisson précédente de cette recette, ou ici. */
    val reviewed = HashSet<Int>().apply {
        recipe.steps.forEachIndexed { i, st -> if (st.needsReview && reviewKey(i) in reviewedSteps) add(i) }
    }

    /**
     * Étapes dont le réglage refusé est remplacé par le réglage permis le plus proche, adopté d'un
     * appui (« Utiliser … ») : c'est lui qui part, qui s'enchaîne et qui est décrit aux téléphones.
     */
    val adopted = HashMap<Int, StepMachine>().apply {
        recipe.steps.forEachIndexed { i, st ->
            val m = st.machine ?: return@forEachIndexed
            val p = PermittedSetting.of(m) ?: return@forEachIndexed
            if (adaptKey(i, m, p) in adaptedSteps) {
                put(i, p)
                reviewed += i
            }
        }
    }

    /** Bip de pesée : armé tant que le poids est sous la quantité, joué une fois en l'atteignant. */
    var weighArmed = false
        private set

    val done = HashSet<Int>()
    var launchedStep = -1
        private set

    /** Étapes couvertes par le programme lancé (plusieurs quand elles sont enchaînées). */
    var launchedCount = 1
        private set

    /** Dernière phase de la série vue à l'écran (on ne suit que les changements de phase). */
    private var seenPhase = -1

    /** « Mixer quand même » à chaud déjà accepté pendant cette recette : pas de nouvelle question. */
    var hotBlendOk = false

    /** Poids relevé en quittant (ou en lançant) chaque étape de pesée, pour le compagnon. */
    val weighed = HashMap<Int, Int>()

    /** Étapes dont la question « mixer à chaud » est posée à l'écran. */
    val hotAsked = HashSet<Int>()

    /** Dernière session envoyée au compagnon (rien n'est renvoyé tant qu'elle ne change pas). */
    private var sessionKey = ""
    var sessionEnded = false

    /** Réglage qui partira pour l'étape [i] : l'adopté s'il y en a un, sinon celui de la recette. */
    fun machine(i: Int): StepMachine? = adopted[i] ?: recipe.steps.getOrNull(i)?.machine

    fun reviewKey(i: Int): String = stepKey(recipe.id, i) + (recipe.steps[i].machine?.summary ?: "")

    fun adaptKey(i: Int, from: StepMachine, to: StepMachine): String =
        stepKey(recipe.id, i) + "${code(from)}>${code(to)}"

    fun markReviewed(i: Int): String {
        reviewed += i
        return reviewKey(i)
    }

    /** Enregistre le réglage permis [to] à la place de [from] ; renvoie la clé à persister, ou null si déjà adopté. */
    fun adopt(i: Int, from: StepMachine, to: StepMachine): String? {
        if (stopped || i in adopted) return null
        adopted[i] = to
        reviewed += i
        return adaptKey(i, from, to)
    }

    fun resetWeighArmed() {
        weighArmed = false
    }

    /**
     * En arrivant sur une étape de pesée, la balance repart de zéro : on pèse ce qu'on ajoute, pas
     * le contenu déjà dans le bol. Jamais pendant un programme, ni bol retiré quand le capteur est exigé.
     */
    fun shouldAutoTare(index: Int, s: Snapshot, autoTareSteps: Boolean, requireBowl: Boolean): Boolean {
        if (recipe.steps.getOrNull(index)?.weigh == null || !autoTareSteps) return false
        return s.ready && !s.busy && (!requireBowl || s.bowlDetected)
    }

    /** Met à jour l'armement du bip de pesée ; renvoie true une seule fois lorsque la quantité est atteinte. */
    fun updateWeighBeep(index: Int, s: Snapshot): Boolean {
        val w = recipe.steps.getOrNull(index)?.weigh ?: return false
        if (!s.hasSample || w.grams <= 0) return false
        // Armé seulement après avoir vu un poids sous la quantité (pas de bip en arrivant
        // sur l'étape avec un bol déjà chargé), réarmé après une tare.
        if (s.weightG < w.grams * 0.9f) {
            weighArmed = true
            return false
        }
        if (weighArmed && s.weightG >= w.grams) {
            weighArmed = false
            return true
        }
        return false
    }

    fun noteWeighed(i: Int, s: Snapshot) {
        if (recipe.steps.getOrNull(i)?.weigh != null && s.hasSample) weighed[i] = s.weightG
    }

    /**
     * Réglages enchaînés à partir de [first], réunis en un seul programme (une phase par étape) :
     * la machine passe directement au réglage suivant, sans arrêt ni nouvel appui. Uniquement
     * des réglages manuels avec le même accessoire ; sinon les étapes s'enchaînent une à une.
     */
    fun series(first: Int, chainSteps: Boolean): JobSpec? {
        if (!chainSteps) return null
        val n = chainLength(first)
        if (n == 0) return null
        val machines = (first..first + n).map { machine(it) ?: return null }
        if (machines.any { it.program != StepProgram.MANUAL || it.accessory != machines[0].accessory }) return null
        val phases = machines.map { it.toJob("", hotBlendOk)?.phases?.singleOrNull() ?: return null }
        val spec = JobSpec(
            kind = JobKind.MANUAL,
            label = tr("Étapes %d à %d · %s", first + 1, first + n + 1, recipe.title),
            phases = phases,
            totalMs = phases.sumOf { it.durationMs },
            cyclic = false,
            accessory = machines[0].accessory,
            hotBlendConfirmed = hotBlendOk,
        )
        return spec.takeIf { SafetyPolicy.checkJob(it, null).isEmpty() }
    }

    /**
     * L'étape [i] continue directement la précédente : un réglage machine seul (pas de texte
     * à suivre, pas de pesée), après une autre étape machine. Le Turbo reste toujours à l'appui.
     */
    fun continues(i: Int): Boolean {
        val s = recipe.steps.getOrNull(i) ?: return false
        val written = s.machine ?: return false
        // Réglage tapé sur un téléphone, encore à vérifier : jamais enchaîné, il a sa propre carte. (Un réglage
        // importé à vérifier s'enchaîne comme avant : la première étape de la série le liste et se vérifie.)
        if (s.reviewAlone && s.needsReview && i !in reviewed) return false
        // Réglage adopté à la place d'un réglage refusé : il s'enchaîne ; un refusé non adopté, jamais.
        val m = machine(i) ?: return false
        val prev = machine(i - 1) ?: return false
        return m.program != StepProgram.TURBO && prev.program != StepProgram.TURBO && s.weigh == null &&
            (s.text.isBlank() || s.text == written.summary) && m.violations().isEmpty()
    }

    /** Nombre d'étapes qui s'enchaîneront après l'étape [i]. */
    fun chainLength(i: Int): Int {
        var n = 0
        while (continues(i + n + 1)) n++
        return n
    }

    /** Le programme lancé depuis cette recette est en cours (ni terminé ni arrêté). */
    fun launchedActive(s: Snapshot): Boolean =
        launchedStep >= 0 && s.jobActive && s.state != JobState.FINISHED && s.state != JobState.ABORTED

    fun covers(index: Int): Boolean =
        launchedStep >= 0 && index >= launchedStep && index < launchedStep + launchedCount

    fun onLaunched(first: Int, count: Int) {
        launchedStep = first
        launchedCount = count
        seenPhase = 0
        hotAsked.remove(first)
    }

    fun clearLaunched() {
        launchedStep = -1
        launchedCount = 1
    }

    /** Série en cours : à chaque nouvelle phase, renvoie le numéro d'étape correspondant (ou null). */
    fun advanceSeriesPhase(s: Snapshot): Int? {
        if (launchedStep < 0 || !s.jobActive || launchedCount <= 1 || s.phaseIndex == seenPhase ||
            s.state == JobState.FINISHED || s.state == JobState.ABORTED
        ) return null
        seenPhase = s.phaseIndex
        val current = launchedStep + s.phaseIndex.coerceIn(0, launchedCount - 1)
        for (k in launchedStep until current) done += k
        reviewed += current
        return current
    }

    /** Le programme qui se termine est le dernier réglage machine de la recette. */
    fun endsRecipe(e: MachineEvent, index: Int): Boolean {
        if (e.type != EventType.JOB_FINISHED || !covers(index)) return false
        val finished = launchedStep + launchedCount - 1
        return (finished + 1 until recipe.steps.size).none { recipe.steps[it].machine != null }
    }

    /** Traite la fin d'un programme lancé par la recette ; renvoie l'indice final couvert ou null. */
    fun finishLaunchedJob(e: MachineEvent, index: Int): Int? {
        if (e.type != EventType.JOB_FINISHED || !covers(index)) return null
        val finished = launchedStep + launchedCount - 1
        for (k in launchedStep..finished) done += k
        clearLaunched()
        return finished
    }

    /** Ce que le robot attend de la personne en ce moment. */
    fun waitingFor(index: Int, s: Snapshot): WaitingFor {
        val step = recipe.steps[index]
        return when {
            launchedActive(s) -> if (s.state == JobState.PAUSED) WaitingFor.RESUME else WaitingFor.NOTHING
            index == recipe.steps.size - 1 && index in done -> WaitingFor.FINISH
            step.weigh != null && index !in weighed -> WaitingFor.WEIGH
            step.machine != null && index !in done -> if (index in hotAsked) WaitingFor.HOT_BLEND else WaitingFor.LAUNCH
            else -> WaitingFor.HAND
        }
    }

    /** Pesée, étape à la main, étape à lancer, mixage à chaud à confirmer ou fin de recette. */
    fun cookWaiting(index: Int, s: Snapshot): Boolean =
        !sessionEnded && recipe.steps.isNotEmpty() &&
            waitingFor(index, s).let { it != WaitingFor.NOTHING && it != WaitingFor.RESUME }

    /** Construit la session compagnon seulement si son état a changé depuis le dernier envoi. */
    fun nextSessionIfChanged(index: Int, s: Snapshot): CookSession? {
        if (sessionEnded || recipe.steps.isEmpty()) return null
        val active = launchedActive(s)
        val running = if (active) (launchedStep until launchedStep + launchedCount).toList() else emptyList()
        val waitingFor = waitingFor(index, s)
        val key = "$index|${done.sorted()}|$running|$waitingFor|${weighed.toSortedMap()}|${hotAsked.sorted()}|${adopted.keys.sorted()}|${reviewed.sorted()}"
        if (key == sessionKey) return null
        sessionKey = key
        return CookSession.of(cooked(), index, HashSet(done), running, waitingFor, HashMap(weighed), HashSet(hotAsked))
    }

    /**
     * La recette telle qu'elle cuit, pour les téléphones : les réglages adoptés à la place des
     * réglages refusés, et plus de « à vérifier » sur un réglage déjà vérifié ici (« J'ai vérifié ce
     * réglage », ou l'appui sur « Utiliser … » qui nomme le réglage).
     */
    private fun cooked(): Recipe = if (adopted.isEmpty() && reviewed.isEmpty()) recipe else recipe.copy(
        steps = recipe.steps.mapIndexed { i, st ->
            val m = adopted[i]
            when {
                m != null -> st.copy(machine = m, needsReview = false)
                st.needsReview && i in reviewed -> st.copy(needsReview = false)
                else -> st
            }
        }
    )

    companion object {
        /** Début des clés gardées pour l'étape [i] de la recette [id] (« J'ai vérifié ce réglage », « Utiliser … »). */
        fun stepKey(id: String, i: Int): String = "$id|$i|"

        /** Réglage en clair, indépendant de la langue (la clé des réglages adoptés). */
        private fun code(m: StepMachine): String =
            "${m.program.key}/${m.seconds}/${m.speed}/${m.tempC}/${if (m.reverse) 1 else 0}/${m.accessory.name}/${m.pulses}"

        /**
         * Un téléphone vient d'écrire la recette [id] : aux rangs [steps], un réglage a été tapé ou changé, ou une
         * étape à réglage est arrivée d'un autre rang. Oublie toute vérification ([Prefs.reviewedSteps]) et toute
         * adaptation adoptée ([Prefs.adaptedSteps]) gardées à ces rangs.
         */
        fun forgetConfirmations(prefs: Prefs, id: String, steps: Collection<Int>) {
            if (steps.isEmpty()) return
            val starts = steps.map { stepKey(id, it) }
            fun keep(keys: Set<String>): Set<String> = keys.filterNot { k -> starts.any { k.startsWith(it) } }.toSet()
            val reviewed = prefs.reviewedSteps
            val r = keep(reviewed)
            if (r.size != reviewed.size) prefs.reviewedSteps = r
            val adapted = prefs.adaptedSteps
            val ad = keep(adapted)
            if (ad.size != adapted.size) prefs.adaptedSteps = ad
        }
    }
}
