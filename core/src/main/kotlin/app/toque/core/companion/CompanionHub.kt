package app.toque.core.companion

import app.toque.core.i18n.tr
import app.toque.core.machine.Accessory
import app.toque.core.machine.ControllerConfig
import app.toque.core.machine.JobState
import app.toque.core.machine.Limits
import app.toque.core.machine.LinkState
import app.toque.core.machine.MachineEvent
import app.toque.core.machine.ManualLimits
import app.toque.core.machine.ManualSettings
import app.toque.core.machine.SafetyPolicy
import app.toque.core.machine.Snapshot
import app.toque.core.protocol.Mcc
import app.toque.core.recipes.Portions
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.RecipeSource
import app.toque.core.recipes.StepMachine
import app.toque.core.robot.Feature
import app.toque.core.robot.RobotProfile
import app.toque.core.robot.RobotProfiles
import java.io.IOException
import java.net.InetAddress
import java.security.SecureRandom
import java.util.Random
import java.util.concurrent.ConcurrentHashMap

/** La recette envoyée par un téléphone, qui attend sur l'accueil du robot. */
data class WaitingRecipe(
    val recipeId: String,
    val title: String,
    val stepCount: Int,
    val totalMinutes: Int,
    val servings: Int,
    val category: String,
    val user: Boolean,
    val hasImage: Boolean,
    val sentAt: Long,
    val sender: Actor,
)

/** Pourquoi la recette en attente a quitté l'accueil. */
enum class WaitingEnd { LAUNCHED, REMOVED }

/**
 * Cœur du compagnon, dans le processus de l'interface. L'appli lui pousse l'état de la machine
 * ([updateMachine], [onMachineEvent]), la recette guidée ([updateSession], [endSession]) et les infos
 * du robot ([updateRobot]) ; le serveur HTTP lui demande l'état propre à chaque téléphone et lui
 * transmet les commandes permises, qu'il passe à [host] hors verrou.
 *
 * Il tient le numéro de révision (attente longue des téléphones), la recette en attente et coordonne
 * les collaborateurs internes ([CompanionActivityTracker], [CompanionRecipeEditor],
 * [CompanionPermissions]). Toutes les méthodes publiques sont sûres entre fils. Les écouteurs sont
 * appelés hors verrou, sur le fil qui a fait le changement (souvent un fil du serveur) : côté
 * Android, repasser sur le fil principal.
 */
class CompanionHub(
    private val host: CompanionHost,
    private val clock: CompanionClock = SystemCompanionClock,
    store: CompanionStore = MemoryStore(),
    random: Random = SecureRandom(),
    private val log: (String) -> Unit = {},
    val limits: HttpLimits = HttpLimits(),
    /** Doit valoir celui du contrôleur (annulation automatique d'une pause). */
    pauseMaxMs: Long = ControllerConfig().pauseMaxMs,
    /** Profil du robot actif (lu à la volée : peut changer au démarrage après choix du robot). */
    private val profileProvider: () -> RobotProfile = { RobotProfiles.active },
) {
    val pairing = PairingManager(clock, random, store, log = log)

    private val lock = Object()
    private val tracker = CompanionActivityTracker(clock, pauseMaxMs, profileProvider)
    private val recipeEditor = CompanionRecipeEditor(
        host = host,
        clock = clock,
        isCooking = { id -> synchronized(lock) { tracker.isCooking(id) } },
        onSaved = { w -> onRecipeSaved(w) },
        profileProvider = profileProvider,
    )
    private var robot = RobotInfo()
    private var snap: Snapshot? = null
    private var revision = 1L

    // Détection des changements (voir bumpLocked).
    private var telemetryDirty = false
    private var lastBumpMono = Long.MIN_VALUE / 4
    /** Révision du dernier changement qui n'est pas que de la télémesure (attente « quiet »). */
    private var quietRevision = 1L
    /** Numéro de l'attente longue en cours de chaque téléphone qui n'en veut qu'une ([awaitChange]). */
    private val polls = HashMap<String, Long>()
    private var pollCounter = 0L
    private var sentRemaining = 0L
    private var sentRemainingMono = 0L

    /** Dernière durée totale envoyée par un téléphone : (programme, total vu avant, total demandé). */
    private class TotalSent(val generation: Long, val before: Long, val after: Long)
    private var totalSent: TotalSent? = null
    /** Adresses authentifiées récemment (heure monotone), pour les places réservées du serveur. */
    private val trustedAddresses = LinkedHashMap<String, Long>()

    private var waiting: WaitingRecipe? = null

    /** Interrupteur du robot « Lancement depuis le téléphone » (coupé tant que l'appli ne l'a pas donné). */
    private var remoteStart = false
    /** Un lancement depuis un téléphone est en cours de traitement (un seul à la fois). */
    private var startInFlight = false
    /** Attente, après un lancement accepté, de l'instantané qui montre la cuisson (la réponse la contient). */
    internal var startSeenMs = START_SEEN_MS
    /** Attente, après un « OK » accepté, de l'instantané où le programme terminé a disparu. */
    internal var clearSeenMs = START_SEEN_MS

    private val waitingListeners = ArrayList<() -> Unit>()
    @Volatile private var server: HttpServer? = null
    @Volatile private var stopped = false

    // ------------------------------------------------------------------ cycle de vie

    /**
     * Le serveur devrait écouter : au moins un téléphone appairé, ou l'écran d'appairage ouvert.
     * L'appli décide d'appeler [start] ou [stop] (après un appairage, un retrait, l'ouverture de l'écran…).
     */
    val wanted: Boolean get() = pairing.hasPhones || pairing.isOpen

    val running: Boolean get() = server?.running == true

    /** Port ouvert, -1 à l'arrêt. */
    val port: Int get() = server?.boundPort ?: -1

    @Throws(IOException::class)
    fun start(port: Int = DEFAULT_PORT, bind: InetAddress? = null) {
        synchronized(this) {
            if (server?.running == true) return
            val s = HttpServer(CompanionApi(this), port, bind, limits, log) { isTrusted(it) }
            s.start()
            server = s
            stopped = false
        }
    }

    fun stop() {
        val s = synchronized(this) {
            val s = server
            server = null
            s
        }
        stopped = true
        s?.stop()
        pairing.flush()
        synchronized(lock) { lock.notifyAll() }
    }

    /**
     * Texte du QR code pour le code d'appairage en cours ([address] : IPv4 du robot sur le Wi-Fi), ou null.
     * Sans le nom du robot (le téléphone le reçoit dans la réponse d'appairage) : un code plus petit,
     * donc des modules plus gros à l'écran, plus faciles à lire pour l'appareil photo.
     */
    fun pairingPayload(address: String): String? {
        val offer = pairing.current ?: return null
        val p = port
        if (p <= 0) return null
        return PairingPayload(address, p, offer.secret, pairing.robotId, "").format()
    }

    // ------------------------------------------------------------------ écouteurs

    /** Recette en attente envoyée, remplacée ou retirée. */
    fun onWaitingChanged(l: () -> Unit): () -> Unit {
        synchronized(lock) { waitingListeners += l }
        return { synchronized(lock) { waitingListeners -= l } }
    }

    fun onPhonesChanged(l: () -> Unit): () -> Unit = pairing.onPhonesChanged(l)
    fun onPairingChanged(l: () -> Unit): () -> Unit = pairing.onPairingChanged(l)

    /**
     * Donne au téléphone [id] le nom [label] ([PairingManager.rename] : même nettoyage, vide = « Téléphone N »),
     * depuis le robot ou depuis ce téléphone (POST /api/phones/me). Un nom qui change fait une nouvelle
     * révision : les téléphones qui suivent l'état voient leur `me.name` tout de suite. Le téléphone
     * renommé, ou null s'il n'est plus appairé.
     */
    fun renamePhone(id: String, label: String): Phone? {
        val before = pairing.list.firstOrNull { it.id == id } ?: return null
        if (!pairing.rename(id, label)) return null
        val after = pairing.list.firstOrNull { it.id == id } ?: return null
        if (after.label != before.label) synchronized(lock) { bumpLocked() }
        return after
    }

    /**
     * Met le téléphone [id] en lecture seule ([on]) ou lui rend ses commandes ([PairingManager.setReadOnly]).
     * Ses « can » changent tout de suite (nouvelle révision). Le téléphone, ou null s'il n'est plus appairé.
     */
    fun setPhoneReadOnly(id: String, on: Boolean): Phone? {
        val before = pairing.list.firstOrNull { it.id == id } ?: return null
        if (!pairing.setReadOnly(id, on)) return null
        val after = pairing.list.firstOrNull { it.id == id } ?: return null
        if (after.readOnly != before.readOnly) synchronized(lock) { bumpLocked() }
        return after
    }

    private fun fireWaiting() {
        val copy = synchronized(lock) { ArrayList(waitingListeners) }
        for (l in copy) try {
            l()
        } catch (t: Throwable) {
            // Isoler un écouteur défaillant pour ne pas interrompre le serveur HTTP ou la notification suivante.
            log("écouteur en échec : $t")
        }
    }

    // ------------------------------------------------------------------ ce que pousse l'appli

    fun updateRobot(info: RobotInfo) = synchronized(lock) {
        if (info != robot) {
            robot = info
            bumpLocked()
        }
    }

    fun robotInfo(): RobotInfo = synchronized(lock) { robot }

    /** Réglage du robot « Lancement depuis le téléphone » : la permission change aussitôt. */
    fun setRemoteStart(on: Boolean) = synchronized(lock) {
        if (on != remoteStart) {
            remoteStart = on
            bumpLocked()
        }
    }

    val remoteStartEnabled: Boolean get() = synchronized(lock) { remoteStart }

    /** À chaque Snapshot (environ 10 fois par seconde), depuis n'importe quel fil. */
    fun updateMachine(s: Snapshot) = synchronized(lock) {
        val prev = snap
        snap = s
        val seq = tracker.journal.lastSeq
        val genBefore = tracker.jobGeneration
        tracker.observe(prev, s)
        if (tracker.jobGeneration != genBefore) totalSent = null
        val now = clock.monoMs()
        var bump = false
        // Changement d'état ou nouvelle ligne du journal : réveille aussi les attentes « quiet ».
        val structuralChange = tracker.journal.lastSeq != seq || !sameStructure(prev, s)
        if (!sameTelemetry(prev, s)) telemetryDirty = true
        if (telemetryDirty && now - lastBumpMono >= TELEMETRY_MIN_MS) bump = true
        // Le téléphone extrapole le temps restant : ne prévenir que s'il s'écarte de l'extrapolation.
        if (s.state == JobState.RUNNING) {
            val expected = sentRemaining - (now - sentRemainingMono)
            if (kotlin.math.abs(expected - s.remainingMs) > DRIFT_MS) bump = true
        }
        if (structuralChange) bumpLocked()
        else if (bump) bumpLocked(structural = false)
    }

    /** Évènements de la machine : ne rien manquer d'une ouverture du couvercle pendant une pause. */
    fun onMachineEvent(e: MachineEvent) = synchronized(lock) { tracker.onMachineEvent(e) }

    // ------------------------------------------------------------------ adresses de confiance
    // Verrou dédié : le fil d'acceptation HTTP ne bloque jamais sur le verrou principal du hub.

    /** Une requête authentifiée est arrivée de [remote]. */
    internal fun noteAuthenticated(remote: String) = synchronized(trustedAddresses) {
        trustedAddresses.remove(remote)
        trustedAddresses[remote] = clock.monoMs()
        while (trustedAddresses.size > MAX_TRUSTED) trustedAddresses.remove(trustedAddresses.keys.first())
    }

    /** [remote] s'est authentifiée il y a moins de [TRUSTED_MS] (appelé par le fil d'acceptation). */
    fun isTrusted(remote: String): Boolean = synchronized(trustedAddresses) {
        val at = trustedAddresses[remote] ?: return false
        clock.monoMs() - at <= TRUSTED_MS
    }

    /** Preuve d'identité pour POST /api/prove (voir [PairingManager.prove]). */
    internal fun prove(phoneId: String, nonce: String, local: String): String = pairing.prove(phoneId, nonce, local)

    /** Recette guidée actuellement affichée sur le robot, ou null. */
    val currentSession: CookSession? get() = synchronized(lock) { tracker.session }

    /** Recette guidée affichée sur le robot, à chaque changement (étape, étapes faites, attente). */
    fun updateSession(s: CookSession) = synchronized(lock) {
        tracker.updateSession(s)
        bumpLocked()
    }

    /**
     * La recette guidée est quittée : [completed] si elle a été menée au bout (« Bon appétit »). [resumable] :
     * elle reste proposée sur l'accueil du robot (« Reprendre ») ; les téléphones la voient alors en
     * `suspendedSession` jusqu'à sa reprise, son abandon ([clearSuspended]) ou une autre recette.
     */
    fun endSession(completed: Boolean, resumable: Boolean = false) = synchronized(lock) {
        if (tracker.endSession(completed, resumable)) bumpLocked()
    }

    /**
     * Après un redémarrage de Toque : la recette que l'accueil propose de reprendre, à l'étape où elle en
     * était. Rien si une recette est déjà suivie.
     */
    fun suspendSession(s: CookSession) = synchronized(lock) {
        if (tracker.suspendSession(s)) bumpLocked()
    }

    /** La recette à reprendre ne l'est plus (abandonnée sur l'accueil du robot). */
    fun clearSuspended() = synchronized(lock) {
        if (tracker.clearSuspended()) bumpLocked()
    }

    // ------------------------------------------------------------------ recette en attente

    val waitingRecipe: WaitingRecipe? get() = synchronized(lock) { waiting }

    /** Le robot retire la recette en attente : lancée (« Cuisiner ») ou retirée de l'accueil. */
    fun clearWaiting(why: WaitingEnd) {
        val changed = synchronized(lock) {
            val w = waiting ?: return
            waiting = null
            val now = clock.wallMs()
            if (why == WaitingEnd.LAUNCHED) tracker.journal.add(now, "recipe_launched", tr("Recette reçue lancée : %s", w.title))
            else tracker.journal.add(now, "recipe_removed", tr("Recette retirée du robot : %s", w.title))
            bumpLocked()
            true
        }
        if (changed) fireWaiting()
    }

    /**
     * Remet la recette en attente que l'appli a gardée (relance de l'interface), sans ligne de journal.
     * Ignorée si une recette attend déjà (elle est plus récente).
     */
    fun restoreWaiting(w: WaitingRecipe) {
        synchronized(lock) {
            if (waiting != null) return
            waiting = w
            bumpLocked()
        }
        fireWaiting()
    }

    internal fun sendRecipe(phone: Phone, recipe: Recipe, onlyIfIdle: Boolean = false): Boolean {
        synchronized(lock) {
            if (onlyIfIdle && (waiting != null || tracker.hasSession || tracker.hasSuspended || snap?.jobActive == true || startInFlight))
                return false
            val now = clock.wallMs()
            waiting = WaitingRecipe(recipe.id, recipe.title, recipe.steps.size, recipe.totalMinutes, recipe.servings,
                recipe.category, recipe.source == RecipeSource.USER, recipe.image.isNotBlank(), now, Actor.of(phone))
            tracker.journal.add(now, "recipe_sent", tr("Recette envoyée au robot : %s", recipe.title), Alerts.WAITING, Actor.of(phone))
            bumpLocked()
        }
        fireWaiting()
        return true
    }

    internal fun removeWaiting(phone: Phone): Boolean {
        val changed = synchronized(lock) {
            val w = waiting ?: return false
            waiting = null
            tracker.journal.add(clock.wallMs(), "recipe_removed", tr("Recette retirée du robot : %s", w.title), actor = Actor.of(phone))
            bumpLocked()
            true
        }
        if (changed) fireWaiting()
        return changed
    }

    // ------------------------------------------------------------------ nombre de personnes

    /**
     * Nombre de personnes choisi depuis un téléphone : refusé si la recette est en cours sur le robot
     * (revérifié sur le fil de l'appli, juste avant d'enregistrer), sinon enregistré par [host] comme
     * depuis la page de la recette du robot. Journal (sans alerte) et recette en attente à jour.
     */
    internal fun setServings(phone: Phone, recipeId: String, people: Int): ServingsReply {
        if (synchronized(lock) { tracker.isCooking(recipeId) }) return ServingsReply(refusal = ServingsChange.cooking())
        val r = host.setServings(recipeId, people) { synchronized(lock) { !tracker.isCooking(recipeId) } }
        val recipe = r.recipe
        if (r.refusal != null || recipe == null) return r
        val waitingChanged = synchronized(lock) {
            tracker.journal.add(clock.wallMs(), "servings", tr("Nombre de personnes : %s, %s", recipe.title,
                Portions.label(recipe.servings, recipe.servingUnit)), actor = Actor.of(phone), detail = "servings=${recipe.servings}")
            val changed = updateWaitingServingsLocked(recipeId, recipe.servings)
            bumpLocked()
            changed
        }
        if (waitingChanged) fireWaiting()
        return r
    }

    /**
     * L'appli a enregistré un autre nombre de personnes pour [recipeId] (page de la recette du robot,
     * ou téléphone) : la recette en attente, si c'est elle, le reprend.
     */
    fun recipeServingsChanged(recipeId: String, servings: Int) {
        val changed = synchronized(lock) {
            updateWaitingServingsLocked(recipeId, servings).also { if (it) bumpLocked() }
        }
        if (changed) fireWaiting()
    }

    private fun updateWaitingServingsLocked(recipeId: String, servings: Int): Boolean {
        val w = waiting ?: return false
        if (w.recipeId != recipeId || w.servings == servings || servings <= 0) return false
        waiting = w.copy(servings = servings)
        return true
    }

    // ------------------------------------------------------------------ révision

    /**
     * Ce que le téléphone voit de l'état n'a pas changé depuis [a]. Champ par champ, sans rien allouer :
     * appelé à chaque Snapshot (10 fois par seconde sur le Connect).
     */
    private fun sameStructure(a: Snapshot?, b: Snapshot): Boolean = a != null &&
        a.link == b.link && a.faultCode == b.faultCode && a.lidOpen == b.lidOpen && a.bowlDetected == b.bowlDetected &&
        a.bowlRemoved == b.bowlRemoved && a.jobActive == b.jobActive && a.jobKind == b.jobKind &&
        a.jobLabel == b.jobLabel && a.jobState == b.jobState && a.pauseReason == b.pauseReason &&
        a.endReason == b.endReason && a.phaseIndex == b.phaseIndex && a.totalMs == b.totalMs &&
        a.jobSpeed == b.jobSpeed && a.jobTempLevel == b.jobTempLevel && a.jobReverse == b.jobReverse &&
        a.accessory == b.accessory && a.hotBlendConfirmed == b.hotBlendConfirmed && a.turboActive == b.turboActive &&
        a.motorOn == b.motorOn && a.heaterOn == b.heaterOn && a.hot == b.hot && a.waitingStop == b.waitingStop &&
        a.hasSample == b.hasSample && a.standby == b.standby

    /** Température et poids inchangés depuis [a]. */
    private fun sameTelemetry(a: Snapshot?, b: Snapshot): Boolean = a != null &&
        a.actualTempC == b.actualTempC && a.targetTempC == b.targetTempC && a.weightG == b.weightG &&
        a.scaleStable == b.scaleStable && a.speedLevel == b.speedLevel

    /** Nouvelle révision ; [structural] faux : télémesure seule (température, poids), sans réveiller une attente « quiet ». */
    private fun bumpLocked(structural: Boolean = true) {
        revision++
        if (structural) quietRevision = revision
        val now = clock.monoMs()
        lastBumpMono = now
        telemetryDirty = false
        sentRemaining = snap?.remainingMs ?: 0
        sentRemainingMono = now
        lock.notifyAll()
    }

    val currentRevision: Long get() = synchronized(lock) { revision }

    /**
     * Attend que la révision diffère de [since] (au plus [maxWaitMs]) ; renvoie la révision. [quiet] :
     * seulement pour un changement qui n'est pas que de la télémesure (téléphone en arrière-plan, robot au
     * repos), ou tout de suite si [since] est plus ancien que le dernier tel changement ou inconnu ici
     * (appli du robot redémarrée).
     *
     * [phoneId] (`replace=1`, téléphone récent) : une nouvelle attente du même téléphone met fin à
     * celle-ci. Le téléphone qui coupe son attente (retour à l'écran) en ouvre aussitôt une autre : sans
     * cela, l'ancienne attendrait ici jusqu'à 120 s, sur une socket que le téléphone a déjà fermée, en
     * gardant une des places de son adresse. Elle répond alors l'état actuel dans le vide et libère sa
     * place. Un téléphone n'a jamais deux attentes longues voulues en même temps (un seul suiveur).
     */
    internal fun awaitChange(since: Long, maxWaitMs: Long, quiet: Boolean = false, phoneId: String? = null): Long = synchronized(lock) {
        val deadline = clock.monoMs() + maxWaitMs.coerceIn(0, limits.maxLongPollMs)
        // Avec [phoneId] : cette attente devient la seule du téléphone, la précédente s'arrête aussitôt.
        val mine = if (phoneId == null) 0L else {
            val n = ++pollCounter
            polls[phoneId] = n
            lock.notifyAll()
            n
        }
        try {
            while ((if (quiet) since <= revision && quietRevision <= since else revision == since) && !stopped &&
                (phoneId == null || polls[phoneId] == mine)) {
                val left = deadline - clock.monoMs()
                if (left <= 0) break
                lock.wait(minOf(left, 1_000L))
            }
        } finally {
            if (phoneId != null && polls[phoneId] == mine) polls.remove(phoneId)
        }
        revision
    }

    /** Attentes longues « une seule par téléphone » en cours (essais). */
    internal val pollCount: Int get() = synchronized(lock) { polls.size }
    /** Attentes « une seule par téléphone » commencées depuis le démarrage (essais). */
    internal val pollsTaken: Long get() = synchronized(lock) { pollCounter }

    // ------------------------------------------------------------------ règles et commandes

    internal fun permissions(): Permissions = synchronized(lock) { permissionsLocked() }

    private fun permissionsLocked(): Permissions = CompanionPermissions.compute(
        snap = snap ?: Snapshot(),
        host = host,
        remoteStart = remoteStart,
        hasSession = tracker.hasSession,
        hasWaiting = waiting != null,
        pauseKnown = tracker.pauseKnown,
        pauseBowl = tracker.pauseBowl,
        lidTaint = tracker.lidTaint,
    )

    private fun resumeLocked(): Permission =
        CompanionPermissions.resume(snap ?: Snapshot(), tracker.pauseKnown, tracker.pauseBowl, tracker.lidTaint)

    private fun startLocked(): Permission =
        CompanionPermissions.start(snap ?: Snapshot(), remoteStart, tracker.hasSession)

    private fun clearLocked(): Permission = CompanionPermissions.clear(snap ?: Snapshot())

    private fun stopRecipeLocked(): Permission = CompanionPermissions.stopRecipe(host, tracker.hasSession)

    private fun skipPreheatLocked(): Permission = CompanionPermissions.skipPreheat(snap ?: Snapshot(), host)

    /**
     * Passe le préchauffage de la vapeur depuis [phone], comme le bouton du robot : permis à tout
     * téléphone appairé pendant un préchauffage. Le robot refait ses propres vérifications
     * (MachineController.skipPreheat).
     */
    internal fun skipPreheat(phone: Phone): CommandResult {
        val p = synchronized(lock) { skipPreheatLocked() }
        if (!p.allowed) return refused(p)
        return host.skipPreheat()
    }

    /**
     * Arrête la recette guidée depuis [phone], comme le bouton « Arrêter la recette » du robot (la
     * confirmation se fait sur le téléphone) : permis à tout téléphone appairé pendant une recette,
     * comme l'arrêt d'un programme. Le programme qu'elle avait lancé s'arrête (ligne « Arrêté depuis… »)
     * et la session se clôt sur la ligne « Recette arrêtée depuis… ». Revérifié sur le fil de l'appli.
     */
    internal fun stopRecipe(phone: Phone): CommandResult {
        val p = synchronized(lock) {
            stopRecipeLocked().also {
                if (it.allowed) {
                    tracker.mark("stop_recipe", phone)
                    val s = snap
                    if (s != null && s.jobActive && !s.state.isEnded()) tracker.mark("stop", phone)
                }
            }
        }
        if (!p.allowed) return refused(p)
        val r = host.stopRecipe()
        if (!r.ok) synchronized(lock) {
            tracker.unmark("stop_recipe")
            tracker.unmark("stop")
        }
        return r
    }

    /**
     * Favori choisi depuis un téléphone : enregistré par [host] comme l'étoile du robot. Sans ligne de
     * journal ni nouvelle révision (rien de l'état ne change) ; permis à tout téléphone appairé.
     */
    internal fun setFavorite(@Suppress("UNUSED_PARAMETER") phone: Phone, recipeId: String, favorite: Boolean): CommandResult {
        if (!host.setsFavorites) return CommandResult.refuse("unsupported", tr("Le robot ne change pas les favoris depuis le téléphone"))
        return host.setFavorite(recipeId, favorite)
    }

    /**
     * Couleur et/ou thème du robot choisis depuis [phone] (déjà vérifiés : [AppearanceRequest]). Ce qui
     * est déjà en place ne fait rien (réponse « ok » sans reconstruire l'interface : pas de boucle) ;
     * sinon [host] l'applique sur son fil principal, ou refuse s'il n'est pas libre. Une ligne de journal
     * (sans alerte) ; l'état suivant porte la nouvelle apparence (refreshRobot de l'appli).
     */
    internal fun setAppearance(phone: Phone, req: AppearanceRequest): CommandResult {
        if (!host.setsAppearance) return CommandResult.refuse("unsupported", tr("Le robot ne change pas son apparence depuis le téléphone"))
        // Une couleur de la roue, hors des dix, chez un hôte qui ne prend que les dix : refusée, rien d'appliqué.
        if (req.accent != null && req.accent !in RobotLooks.ACCENTS && !host.setsAnyAccent)
            return CommandResult.refuse("bad_request", tr("Couleur inconnue"))
        val now = synchronized(lock) { robot }
        val accent = req.accent?.takeIf { it != RobotWire.accent(now.accent) }
        val theme = req.theme?.takeIf { it != RobotWire.theme(now.theme) }
        if (accent == null && theme == null) return CommandResult.OK
        val r = host.setAppearance(accent, theme)
        if (r.ok) synchronized(lock) {
            val what = listOfNotNull(accent?.let { tr("couleur %s", it) },
                theme?.let { if (it == RobotWire.THEME_LIGHT) tr("mode clair") else tr("mode sombre") }).joinToString(", ")
            tracker.journal.add(clock.wallMs(), "appearance", tr("Apparence changée depuis %s : %s", phone.name, what), actor = Actor.of(phone))
            bumpLocked()
        }
        return r
    }

    // ------------------------------------------------------------------ recettes écrites sur le téléphone

    internal val takesSettings: Boolean get() = recipeEditor.takesSettings
    internal fun editable(id: String): Pair<EditableRecipe?, EditError?> = recipeEditor.editable(id)
    internal fun editableOf(r: Recipe): EditableRecipe = recipeEditor.editableOf(r)
    internal fun editor(): Pair<EditorWire?, EditError?> = recipeEditor.editor()
    internal fun saveRecipe(phone: Phone, id: String, req: RecipeEditRequest): RecipeWrite = recipeEditor.saveRecipe(phone, id, req)
    internal fun createRecipe(phone: Phone, req: RecipeEditRequest): RecipeWrite = recipeEditor.createRecipe(phone, req)
    internal fun copyRecipe(phone: Phone, id: String): RecipeWrite = recipeEditor.copyRecipe(phone, id)
    internal fun detail(rec: Recipe, baseServings: Int): RecipeDetail = recipeEditor.detail(rec, baseServings)
    internal fun ownSteps(id: String): Pair<OwnStepsWire?, EditError?> = recipeEditor.ownSteps(id)
    internal fun writeOwnStep(phone: Phone, id: String, index: Int, key: String, machine: StepMachine?, clear: Boolean): Pair<OwnStepsWire?, EditError?> =
        recipeEditor.writeOwnStep(phone, id, index, key, machine, clear)

    /** Après une écriture : la recette en attente sur le robot, si c'est elle, prend son nouveau titre. */
    private fun onRecipeSaved(w: RecipeWrite): RecipeWrite {
        val r = w.saved ?: return w
        val changed = synchronized(lock) {
            val cur = waiting
            if (cur != null && cur.recipeId == r.id && (cur.title != r.title || cur.stepCount != r.steps.size || cur.totalMinutes != r.totalMinutes)) {
                waiting = cur.copy(title = r.title, stepCount = r.steps.size, totalMinutes = r.totalMinutes)
                bumpLocked()
                true
            } else false
        }
        if (changed) fireWaiting()
        return w
    }

    // ------------------------------------------------------------------ pilotage de la machine

    /**
     * Le bouton OK du robot depuis un téléphone : retire de l'affichage le programme terminé ou
     * arrêté (MachineController.clearFinished, qui n'efface qu'un programme fini). Sans effet sur la
     * machine, sans ligne de journal ; permis à tout téléphone, quel que soit l'auteur du programme.
     * Une fois accepté, attend (au plus [clearSeenMs]) l'instantané sans ce programme : la révision
     * de la réponse le montre déjà.
     */
    internal fun clear(@Suppress("UNUSED_PARAMETER") phone: Phone): CommandResult {
        val generation = synchronized(lock) {
            val p = clearLocked()
            if (!p.allowed) return refused(p)
            tracker.jobGeneration
        }
        val r = host.clear()
        if (r.ok) synchronized(lock) {
            val deadline = clock.monoMs() + clearSeenMs
            while (clearLocked().allowed && tracker.jobGeneration == generation && !stopped) {
                val left = deadline - clock.monoMs()
                if (left <= 0) break
                lock.wait(minOf(left, 200L))
            }
        }
        return r
    }

    /**
     * La cuisson à lancer, ou son refus, d'après l'état présent : la règle ([startLocked]), les bornes
     * de l'écran du robot (rien n'est corrigé) et les règles de sécurité, sans aucune violation
     * (un mixage à chaud se lance sur le robot).
     */
    private fun prepareStartLocked(settings: ManualSettings, phone: Phone): StartCommand {
        fun no(code: String, reason: String) = StartCommand(refusal = CommandResult.refuse(code, reason))
        val p = startLocked()
        if (!p.allowed) return no(p.code, p.reason)
        val out = settings.outOfBounds()
        if (out != null) return no(out.code, out.message)
        val s = snap ?: Snapshot()
        val v = settings.violations(if (s.hasSample) s.actualTempC else null)
        if (v.any { it.code == SafetyPolicy.HOT_BLEND }) return no(SafetyPolicy.HOT_BLEND, tr("Contenu chaud : lancez sur le robot"))
        if (v.isNotEmpty()) return no(v.first().code, v.first().message)
        return StartCommand(settings.spec(hotBlendConfirmed = false), phone.name)
    }

    /**
     * Lance une cuisson manuelle depuis [phone], jamais avec confirmation de mixage à chaud. La règle
     * est vérifiée à l'arrivée, puis de nouveau par [CompanionHost.start] sur le fil de l'appli, juste
     * avant d'agir. Une fois acceptée, attend (au plus [startSeenMs]) l'instantané qui montre la
     * cuisson : la révision de la réponse la contient déjà.
     */
    internal fun start(phone: Phone, req: StartRequest): CommandResult {
        // Bornes du robot choisi : pas de chauffe sans mélange sur un robot qui ne la sait pas faire.
        val settings = req.settings(limitsFor(profileProvider()).manual()) ?: return CommandResult.refuse("temp_range", tr("Température hors table"))
        val generation: Long
        synchronized(lock) {
            val c = prepareStartLocked(settings, phone)
            if (c.refusal != null) return c.refusal
            if (startInFlight) return CommandResult.refuse("busy", tr("Un lancement est déjà en cours"))
            startInFlight = true
            tracker.mark("start", phone)
            generation = tracker.jobGeneration
        }
        try {
            val r = unmarkOnFailure("start", host.start { synchronized(lock) { prepareStartLocked(settings, phone) } })
            if (r.ok) synchronized(lock) {
                val deadline = clock.monoMs() + startSeenMs
                while (tracker.jobGeneration == generation && !stopped) {
                    val left = deadline - clock.monoMs()
                    if (left <= 0) break
                    lock.wait(minOf(left, 200L))
                }
            }
            return r
        } finally {
            synchronized(lock) { startInFlight = false }
        }
    }

    private fun refused(p: Permission) = CommandResult.refuse(p.code, p.reason)

    internal fun pause(phone: Phone): CommandResult {
        val p = synchronized(lock) { permissionsLocked().pause.also { if (it.allowed) tracker.mark("pause", phone) } }
        if (!p.allowed) return refused(p)
        return unmarkOnFailure("pause", host.pause())
    }

    internal fun stop(phone: Phone): CommandResult {
        val p = synchronized(lock) { permissionsLocked().stop.also { if (it.allowed) tracker.mark("stop", phone) } }
        if (!p.allowed) return refused(p)
        return unmarkOnFailure("stop", host.stop())
    }

    internal fun resume(phone: Phone): CommandResult {
        val p = synchronized(lock) { resumeLocked().also { if (it.allowed) tracker.mark("resume", phone) } }
        if (!p.allowed) return refused(p)
        return unmarkOnFailure("resume", host.resume { synchronized(lock) { resumeLocked().allowed } })
    }

    internal fun tare(phone: Phone): CommandResult {
        val p = synchronized(lock) { permissionsLocked().tare }
        if (!p.allowed) return refused(p)
        val r = host.tare()
        if (r.ok) synchronized(lock) {
            tracker.journal.add(clock.wallMs(), "tare", tr("Balance remise à zéro"), actor = Actor.of(phone), activityId = tracker.currentActivityId)
            bumpLocked()
        }
        return r
    }

    /**
     * Ajuste durée, température, vitesse et sens de la cuisson en cours, toujours sans confirmation de
     * mixage à chaud. La règle est revérifiée par [CompanionHost.adjust] sur le fil de l'appli, juste
     * avant d'agir, contre l'état le plus frais et le même programme.
     */
    internal fun adjust(phone: Phone, req: AdjustRequest): CommandResult {
        if (req.speed == null && req.tempC == null && req.totalMs == null && req.addMs == null && req.reverse == null)
            return CommandResult.refuse("bad_request", tr("Aucun réglage demandé"))
        if (req.totalMs != null && req.addMs != null) return CommandResult.refuse("bad_request", tr("Durée totale ou ajout, pas les deux"))
        if (req.speed != null && req.speed !in 0..10) return CommandResult.refuse("speed_range", tr("Vitesse hors plage (0 à 10)"))
        val level = req.tempC?.let { if (it == 0) 0 else Mcc.levelForCelsius(it) }
        if (level != null && level < 0) return CommandResult.refuse("temp_range", tr("Température hors table"))
        val generation = synchronized(lock) {
            val c = prepareAdjustLocked(req, level, tracker.jobGeneration, dryRun = true)
            if (c.refusal != null) return c.refusal
            tracker.jobGeneration
        }
        var sent: AdjustCommand? = null
        val r = host.adjust {
            synchronized(lock) { prepareAdjustLocked(req, level, generation, dryRun = false).also { sent = it } }
        }
        val cmd = sent
        synchronized(lock) {
            val t = totalSent
            if (!r.ok && cmd?.totalMs != null && t != null && t.after == cmd.totalMs) totalSent = null
            if (r.ok && cmd != null && cmd.refusal == null) {
                val parts = ArrayList<String>()
                if (req.addMs != null) parts += (if (req.addMs >= 0) "+" else "−") + SafetyPolicy.formatDuration(kotlin.math.abs(req.addMs))
                if (req.totalMs != null) parts += SafetyPolicy.formatDuration(req.totalMs)
                if (req.tempC != null) parts += if (req.tempC == 0) tr("sans chauffe") else "${req.tempC} °C"
                if (req.speed != null) parts += if (req.speed == 0) tr("sans mélange") else tr("vitesse %d", req.speed)
                if (req.reverse != null) parts += if (req.reverse) tr("sens inverse") else tr("sens normal")
                val detail = listOfNotNull(req.speed?.let { "speed=$it" }, req.tempC?.let { "tempC=$it" },
                    req.totalMs?.let { "totalMs=$it" }, req.addMs?.let { "addMs=$it" }, req.reverse?.let { "reverse=$it" },
                    cmd.totalMs?.let { "newTotalMs=$it" }).joinToString(";")
                tracker.journal.add(clock.wallMs(), "adjusted", tr("Réglage modifié : %s", parts.joinToString(" · ")), actor = Actor.of(phone),
                    activityId = tracker.currentActivityId, stepIndex = tracker.jobStep, elapsedMs = snap?.elapsedMs ?: 0, detail = detail)
                bumpLocked()
            }
        }
        return r
    }

    /**
     * Le réglage à envoyer, ou son refus, d'après l'état présent. Une durée ajoutée part du dernier
     * total envoyé tant que le Snapshot ne l'a pas encore reflété (deux « +1 min » font deux minutes).
     */
    private fun prepareAdjustLocked(req: AdjustRequest, level: Int?, generation: Long, dryRun: Boolean): AdjustCommand {
        val s = snap ?: Snapshot()
        fun no(p: Permission) = AdjustCommand(refusal = refused(p))
        if (generation != tracker.jobGeneration) return no(Permission.no("changed", tr("Le programme a changé : réglez sur le robot")))
        val p = permissionsLocked().adjust
        if (!p.allowed) return no(p)
        val newSpeed = req.speed ?: s.jobSpeed
        val speedChange = req.speed != null && req.speed != s.jobSpeed
        val directionChange = req.reverse != null && req.reverse != s.jobReverse
        // Le mixage à chaud se confirme sur le robot : un téléphone ne fait pas passer un contenu chaud à
        // une vitesse de 4 ou plus, ni ne relance la lame dans l'autre sens à cette vitesse.
        if (s.hot && newSpeed >= 4 && (speedChange || directionChange))
            return no(Permission.no(SafetyPolicy.HOT_BLEND, tr("Contenu chaud : changez la vitesse sur le robot")))
        val t = totalSent
        val base = if (t != null && t.generation == generation && s.totalMs == t.before) t.after else s.totalMs
        val total = when {
            req.totalMs != null -> req.totalMs
            req.addMs != null -> base + req.addMs
            else -> null
        }
        if (total != null && total !in Limits.MIN_MS..Limits.MAX_MS_DEFAULT)
            return no(Permission.no("too_long", tr("Durée hors limites")))
        if (!dryRun && total != null) totalSent = TotalSent(generation, if (t != null && t.generation == generation && s.totalMs == t.before) t.before else s.totalMs, total)
        return AdjustCommand(req.speed, level, req.reverse, total)
    }

    private fun unmarkOnFailure(kind: String, r: CommandResult): CommandResult {
        if (!r.ok) synchronized(lock) { tracker.unmark(kind) }
        return r
    }

    // ------------------------------------------------------------------ état et journal

    internal fun journalPage(phone: Phone, after: Long, limit: Int): JournalPage =
        synchronized(lock) { tracker.journal.page(after, limit, phone.id) }

    internal fun robotWire(): RobotWire = synchronized(lock) {
        RobotWire(pairing.robotId, robot.name, robot.appVersion, robot.language,
            accent = RobotWire.accent(robot.accent), theme = RobotWire.theme(robot.theme), anyAccent = anyAccent(),
            model = profileProvider().id)
    }

    /** `machine.weightValid` : une vraie pesée (base prête et éveillée, balance normale, moteur et Turbo arrêtés). */
    private fun weightValid(s: Snapshot, profile: RobotProfile): Boolean = s.hasSample && s.link == LinkState.READY && s.scaleState == "normal" &&
        !s.motorOn && !s.turboActive && !s.standby && profile.capabilities.scale

    /** `machine.heating` : Toque fait chauffer la base (le programme en cours a une température). */
    private fun heating(s: Snapshot): Boolean = s.jobActive && s.state == JobState.RUNNING && s.jobTempC > 0 && !s.hasFault

    /** `robot.anyAccent` : le robot change sa couleur depuis un téléphone, et en prend toute couleur gardée. */
    private fun anyAccent(): Boolean = host.setsAppearance && host.setsAnyAccent

    /** État vu par [phone]. */
    internal fun state(phone: Phone): StateWire = synchronized(lock) {
        val s = snap ?: Snapshot()
        val wall = clock.wallMs()
        val profile = profileProvider()
        val machine = MachineWire(s.link.name, s.link.label, s.ready, s.faultCode, s.faultMessage, s.hasSample,
            s.actualTempC, s.targetTempC, s.hot, s.weightG, s.scaleStable, s.lidOpen, s.bowlDetected, s.bowlRemoved,
            s.motorOn, s.heaterOn, s.turboActive, CompanionActivityTracker.tempKnown(s, profile), weightValid(s, profile), heating(s), s.standby,
            s.speedLevel, s.rpm, host.machineMode)
        val job = tracker.jobWire(s, phone.id)
        val sess = tracker.sessionWire()
        val left = tracker.suspendedWire()
        val wait = waiting?.let { w ->
            WaitingWire(w.recipeId, w.title, w.stepCount, w.totalMinutes, w.servings, w.category, w.user, w.hasImage,
                w.sentAt, w.sender.wire(phone.id))
        }
        val can = if (phone.readOnly) CompanionPermissions.readOnly() else permissionsLocked()
        StateWire(COMPANION_PROTOCOL, revision, wall, robotWire(), PhoneWire.of(phone), machine, job, can, sess, wait,
            tracker.journal.lastEnded()?.wire(phone.id), tracker.journal.lastSeq, limitsFor(profile), left)
    }

    internal fun hostRef(): CompanionHost = host

    companion object {
        const val DEFAULT_PORT = 8088
        /** Délai qu'une méthode de [CompanionHost] ne doit pas dépasser. */
        const val HOST_TIMEOUT_MS = 5_000L
        /** Mesures (température, poids) : une révision au plus toutes les… */
        const val TELEMETRY_MIN_MS = 300L
        /** Écart toléré entre le temps restant réel et celui que le téléphone extrapole. */
        const val DRIFT_MS = 1_500L
        /** Une transition qui suit une commande de téléphone de moins de… lui est attribuée. */
        const val ATTRIBUTION_MS = 3_000L
        /** Une adresse authentifiée garde ses places réservées pendant… */
        const val TRUSTED_MS = 10 * 60_000L
        const val MAX_TRUSTED = 32
        /** Après un lancement accepté, attente au plus de l'instantané qui montre la cuisson. */
        const val START_SEEN_MS = 2_000L

        val LIMITS = LimitsWire(
            temperaturesC = Mcc.TEMPERATURE_LEVELS.filter { it > 0 },
            maxSpeed = 10, maxSpeedHeated = Limits.MAX_SPEED_HEATED, maxSpeedReverse = Limits.MAX_SPEED_REVERSE,
            whiskMaxSpeed = Accessory.WHISK.maxSpeed,
            maxTempNoStirC = Mcc.celsiusForLevel(Limits.MAX_TEMP_LEVEL_NO_STIR), hotC = Limits.HOT_C,
            minMs = Limits.MIN_MS, maxMs = Limits.MAX_MS_DEFAULT, maxMsHighSpeed = Limits.MAX_MS_HIGH_SPEED,
            pauseMaxMs = ControllerConfig().pauseMaxMs,
            manualMinMs = ManualLimits.MIN_SECONDS * 1000L,
            highSpeedAbove = ManualLimits.HIGH_SPEED_ABOVE,
        )

        private val limitsCache = ConcurrentHashMap<String, LimitsWire>()

        /**
         * Bornes du robot choisi : ses températures et la chauffe sans mélange s'il la sait faire. Seulement
         * les températures de la table de Toque : le téléphone envoie un niveau de cette table (pas 40 °C).
         */
        fun limitsFor(p: RobotProfile): LimitsWire = limitsCache.getOrPut(p.id) {
            LIMITS.copy(
                temperaturesC = p.capabilities.temperaturesC.filter { Mcc.levelForCelsius(it) > 0 },
                heatNoStir = p.capabilities.has(Feature.HEAT_NO_STIR),
            )
        }
    }
}
