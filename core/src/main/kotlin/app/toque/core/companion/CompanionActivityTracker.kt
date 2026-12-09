package app.toque.core.companion

import app.toque.core.i18n.tr
import app.toque.core.machine.EventType
import app.toque.core.machine.JobKind
import app.toque.core.machine.JobState
import app.toque.core.machine.MachineEvent
import app.toque.core.machine.PauseReason
import app.toque.core.machine.SafetyPolicy
import app.toque.core.machine.Snapshot
import app.toque.core.protocol.Mcc
import app.toque.core.robot.RobotProfile

/**
 * Suivi des activités de la machine, du journal, de la session guidée, des pauses et de la souillure
 * du couvercle ([lidTaint]). Pas sûr entre fils : [CompanionHub] l'appelle toujours sous son verrou.
 */
internal class CompanionActivityTracker(
    private val clock: CompanionClock,
    private val pauseMaxMs: Long,
    private val profileProvider: () -> RobotProfile,
) {
    val journal = Journal()
    private val temperature = TemperatureWatch()

    // Programme en cours, vu par le compagnon.
    var jobActivity: Journal.Activity? = null
        private set
    var jobStartedAt = 0L
        private set
    var jobStep = -1
        private set
    /** Numéro du programme suivi (un réglage préparé pour un programme ne s'applique pas à un autre). */
    var jobGeneration = 0L
        private set

    // Pause en cours.
    var pauseKnown = false
        private set
    private var pauseSinceWall = 0L
    private var pauseSinceMono = 0L
    /**
     * Couvercle ouvert ou bol retiré depuis le début du programme ou sa dernière reprise, vu par un
     * Snapshot ou par l'évènement LID_OPENED, quel que soit l'ordre d'arrivée. Effacé seulement par une
     * reprise observée ou un nouveau programme.
     */
    var lidTaint = false
        private set
    var pauseBowl = false
        private set
    private var pauseActor = Actor.ROBOT

    /** Dernière commande de chaque sorte venue d'un téléphone, pour attribuer la transition qui suit. */
    private class Pending(val actor: Actor, val mono: Long)
    private val pending = HashMap<String, Pending>()

    var session: CookSession? = null
        private set
    private var sessionActivity: Journal.Activity? = null
    private var sessionStartedAt = 0L
    /** Recette guidée quittée sans être finie ni arrêtée : « Reprendre » sur l'accueil du robot (`suspendedSession`). */
    private var suspended: CookSession? = null
    private var suspendedStartedAt = 0L
    private var waitingKey = ""

    val hasSession: Boolean get() = session != null
    val hasSuspended: Boolean get() = suspended != null
    fun isCooking(recipeId: String): Boolean = session?.recipeId == recipeId
    val currentActivityId: Long get() = jobActivity?.id ?: 0L

    /** Évènements de la machine : ne rien manquer d'une ouverture du couvercle pendant une pause. */
    fun onMachineEvent(e: MachineEvent) {
        // Quel que soit l'état vu : l'ouverture peut précéder le premier Snapshot « en pause ».
        if (e.type == EventType.LID_OPENED) lidTaint = true
    }

    fun mark(kind: String, phone: Phone) {
        pending[kind] = Pending(Actor.of(phone), clock.monoMs())
    }

    fun unmark(kind: String) {
        pending.remove(kind)
    }

    /** Auteur de la commande [kind] envoyée il y a moins de [CompanionHub.ATTRIBUTION_MS], consommée au passage. */
    private fun recent(kind: String, now: Long): Actor? {
        val p = pending.remove(kind) ?: return null
        return if (now - p.mono <= CompanionHub.ATTRIBUTION_MS) p.actor else null
    }

    // ------------------------------------------------------------------ session guidée

    fun updateSession(s: CookSession) {
        val now = clock.wallMs()
        val old = session
        if (old == null || old.recipeId != s.recipeId) {
            if (old != null) endSessionLocked(completed = false, resumable = false)
            // Reprise de la recette quittée, ou une autre recette : celle qui attendait n'attend plus.
            suspended = null
            sessionStartedAt = now
            val a = journal.start(now, "recipe", s.title, s.recipeId, s.steps.size, s.steps.count { it.step.machine == null })
            sessionActivity = a
            journal.add(now, "recipe_started", tr("Recette lancée sur le robot"), activityId = a.id)
            waitingKey = ""
        }
        session = s
        val key = s.waitingFor.key + ":" + s.current
        if (key != waitingKey) {
            waitingKey = key
            val text = waitingText(s)
            if (text != null) journal.add(now, "waiting", text, Alerts.WAITING, activityId = sessionActivity?.id ?: 0,
                stepIndex = s.current, detail = s.waitingFor.key)
        }
    }

    fun endSession(completed: Boolean, resumable: Boolean): Boolean {
        if (session == null) return false
        endSessionLocked(completed, resumable)
        return true
    }

    fun suspendSession(s: CookSession): Boolean {
        if (session != null) return false
        suspended = s
        suspendedStartedAt = 0L
        return true
    }

    fun clearSuspended(): Boolean {
        if (suspended == null) return false
        suspended = null
        return true
    }

    private fun endSessionLocked(completed: Boolean, resumable: Boolean) {
        val now = clock.wallMs()
        val a = sessionActivity
        // Arrêtée par un téléphone (POST /api/session/stop) juste avant : à lui.
        val by = if (completed) null else recent("stop_recipe", clock.monoMs())
        if (a != null) {
            journal.end(a, now, if (completed) "finished" else "abandoned", by)
            when {
                completed -> journal.add(now, "recipe_finished", tr("Recette terminée"), Alerts.JOB_END, activityId = a.id)
                by != null -> journal.add(now, "recipe_abandoned", tr("Recette arrêtée depuis %s", by.name), actor = by, activityId = a.id)
                else -> journal.add(now, "recipe_abandoned", tr("Recette quittée sur le robot"), activityId = a.id)
            }
        }
        // Quittée sur le robot (ni finie, ni arrêtée par un téléphone) : elle attend sa reprise.
        val keep = session?.takeIf { resumable && !completed && by == null }
        suspended = keep
        suspendedStartedAt = if (keep != null) sessionStartedAt else 0L
        session = null
        sessionActivity = null
        waitingKey = ""
    }

    private fun waitingText(s: CookSession): String? {
        val n = s.current + 1
        val step = s.steps.getOrNull(s.current)?.step
        return when (s.waitingFor) {
            WaitingFor.WEIGH -> {
                val w = step?.weigh
                if (w != null) tr("Pesée : ajoutez %d g (%s)", w.grams, w.label) else tr("Étape %d : pesée", n)
            }
            WaitingFor.HAND -> tr("Étape %d à faire à la main", n)
            WaitingFor.LAUNCH -> tr("Étape %d prête à lancer sur le robot", n)
            WaitingFor.HOT_BLEND -> tr("Contenu chaud : confirmez le mixage sur le robot")
            WaitingFor.FINISH -> tr("Dernière étape faite : terminez sur le robot")
            WaitingFor.NOTHING, WaitingFor.RESUME -> null
        }
    }

    // ------------------------------------------------------------------ suivi des transitions

    fun observe(p: Snapshot?, s: Snapshot) {
        val wall = clock.wallMs()
        val mono = clock.monoMs()
        val ps = if (p != null && p.jobActive) p.state else null
        val ss = if (s.jobActive) s.state else null

        if (s.hasFault && (p == null || p.faultCode != s.faultCode))
            journal.add(wall, "fault", s.faultMessage, Alerts.FAULT, activityId = jobActivity?.id ?: 0)

        val isNew = ss != null && !ss.isEnded() &&
            (ps == null || ps.isEnded() || (p != null && (p.jobLabel != s.jobLabel || p.jobKind != s.jobKind)))
        if (isNew) {
            jobStartedAt = wall
            jobGeneration++
            lidTaint = false
            val sess = session
            if (sess != null) {
                val a = sessionActivity
                jobActivity = a
                jobStep = sess.running.firstOrNull() ?: sess.current
                val summary = sess.steps.getOrNull(jobStep)?.step?.machine?.summary ?: jobSummary(s)
                journal.add(wall, "step_started", tr("Étape %d lancée : %s", jobStep + 1, summary),
                    activityId = a?.id ?: 0, stepIndex = jobStep)
            } else {
                val manual = s.kind == JobKind.MANUAL && s.phaseCount == 1
                val a = journal.start(wall, if (manual) "manual" else "program", s.jobLabel, summary = jobSummary(s), totalMs = s.totalMs)
                jobActivity = a
                jobStep = -1
                // Lancée depuis un téléphone (POST /api/machine/start) juste avant : à lui.
                val starter = if (manual) recent("start", mono) else null
                if (starter != null) journal.add(wall, "job_started", tr("Démarrage depuis %s : %s", starter.name, s.jobLabel),
                    actor = starter, activityId = a.id)
                else journal.add(wall, "job_started", tr("Démarrage sur le robot : %s", s.jobLabel), activityId = a.id)
            }
            resetPause()
        }

        val activityId = jobActivity?.id ?: 0
        if (ss == JobState.PAUSED && ps != JobState.PAUSED) {
            // Vue dès son début seulement si le programme était déjà suivi juste avant.
            pauseKnown = ps != null
            pauseSinceWall = wall
            pauseSinceMono = mono
            pauseBowl = s.bowlRemoved
            pauseActor = if (s.pauseReason == PauseReason.USER.name) recent("pause", mono) ?: Actor.ROBOT else Actor.ROBOT
            val detail = if (s.bowlRemoved) "BOWL" else s.pauseReason
            journal.add(wall, "paused", pauseLabel(s), Alerts.PAUSE, pauseActor, activityId, jobStep, s.elapsedMs, detail)
        } else if (ss == JobState.PAUSED) {
            if (s.bowlRemoved && !pauseBowl) {
                pauseBowl = true
                journal.add(wall, "paused", tr("Bol retiré"), Alerts.PAUSE, Actor.ROBOT, activityId, jobStep, s.elapsedMs, "BOWL")
            }
        } else if (ps == JobState.PAUSED && ss != null && !ss.isEnded()) {
            journal.add(wall, "resumed", tr("Reprise"), actor = recent("resume", mono) ?: Actor.ROBOT,
                activityId = activityId, stepIndex = jobStep, elapsedMs = s.elapsedMs)
            resetPause()
            lidTaint = false
        }

        if (ss != null && ss.isEnded() && !ps.isEnded() && ps != null) {
            val a = jobActivity
            val inSession = session != null && a != null && a === sessionActivity
            if (ss == JobState.FINISHED) {
                if (inSession) journal.add(wall, "step_finished", tr("Étape %d terminée", jobStep + 1), Alerts.STEP_END,
                    activityId = activityId, stepIndex = jobStep, elapsedMs = s.elapsedMs)
                else {
                    journal.add(wall, "job_finished", tr("Terminé : %s", s.jobLabel), Alerts.JOB_END, activityId = activityId, elapsedMs = s.elapsedMs)
                    if (a != null) journal.end(a, wall, "finished")
                }
            } else {
                val stopper = recent("stop", mono)
                val outcome: String
                val text: String
                when {
                    stopper != null -> {
                        outcome = "stopped"
                        text = tr("Arrêté depuis %s après %s", stopper.name, SafetyPolicy.formatDuration(s.elapsedMs))
                    }
                    s.hasFault -> {
                        outcome = "fault"
                        text = s.faultMessage
                    }
                    ps == JobState.PAUSED && mono - pauseSinceMono >= pauseMaxMs - 2_000 -> {
                        outcome = "cancelled"
                        text = tr("Pause trop longue : programme annulé")
                    }
                    else -> {
                        outcome = "stopped"
                        text = tr("Arrêté sur le robot après %s", SafetyPolicy.formatDuration(s.elapsedMs))
                    }
                }
                journal.add(wall, "job_$outcome", text, Alerts.JOB_END, stopper ?: Actor.ROBOT, activityId, jobStep, s.elapsedMs)
                if (a != null && !inSession) journal.end(a, wall, outcome, stopper ?: Actor.ROBOT)
            }
            resetPause()
            jobActivity = null
            jobStep = -1
        } else if (ss == null && ps != null && !ps.isEnded()) {
            // Disparu sans fin observée (service machine relancé) : clore l'activité.
            val a = jobActivity
            if (a != null && a !== sessionActivity) journal.end(a, wall, "stopped")
            jobActivity = null
            resetPause()
        }
        // Température atteinte : cuisson manuelle à une phase, ou étape de la recette guidée.
        val inSession = session != null && jobActivity != null && jobActivity === sessionActivity
        val eligible = ss != null && (inSession || (session == null && s.kind == JobKind.MANUAL && s.phaseCount == 1))
        val reached = temperature.update(jobGeneration, eligible, ss == JobState.RUNNING, s.jobTempLevel,
            s.hasSample && tempKnown(s, profileProvider()), s.actualTempC, targetCelsius(s))
        if (reached != null) journal.add(wall, "temp_reached", tr("Température atteinte : %d °C", reached), Alerts.TEMP_REACHED,
            activityId = activityId, stepIndex = jobStep, elapsedMs = s.elapsedMs)

        // Après les effacements (reprise, nouveau programme) : ce Snapshot compte pour la suite.
        if (s.lidOpen || s.bowlRemoved) lidTaint = true
    }

    private fun resetPause() {
        pauseKnown = false
        pauseBowl = false
        pauseSinceWall = 0
        pauseSinceMono = 0
        pauseActor = Actor.ROBOT
    }

    private fun pauseLabel(s: Snapshot): String = when {
        s.bowlRemoved -> tr("Bol retiré")
        else -> runCatching { PauseReason.valueOf(s.pauseReason).label }.getOrElse { s.pauseReason }
    }

    private fun jobSummary(s: Snapshot): String = buildString {
        append(SafetyPolicy.formatDuration(s.totalMs))
        if (s.kind == JobKind.MANUAL && s.phaseCount == 1) {
            if (s.jobTempLevel > 0) append(" · ").append(s.jobTempC).append(" °C")
            append(" · ").append(if (s.jobSpeed == 0) tr("sans mélange") else tr("vitesse %d", s.jobSpeed))
            if (s.jobReverse && s.jobSpeed > 0) append(" · ").append(tr("inverse"))
        }
    }

    // ------------------------------------------------------------------ modèles filaires

    fun sessionWire(): SessionWire? = session?.let { toSessionWire(it, sessionStartedAt) }

    fun suspendedWire(): SessionWire? = if (session == null) suspended?.let { toSessionWire(it, suspendedStartedAt) } else null

    private fun toSessionWire(c: CookSession, startedAt: Long) =
        SessionWire(c.recipeId, c.title, c.servings, c.steps.size, c.current, c.done.sorted(), c.running,
            c.waitingFor.key, startedAt, c.steps.mapIndexed { i, st -> Wires.step(i, st.step, st.weighedG, st.hotBlendOnRobot) })

    fun jobWire(s: Snapshot, viewerPhoneId: String): JobWire? {
        if (!s.jobActive) return null
        val pause = if (s.state != JobState.PAUSED) null else {
            val autoAt = if (pauseSinceWall > 0) pauseSinceWall + pauseMaxMs else 0L
            val autoIn = if (pauseSinceMono > 0) (pauseSinceMono + pauseMaxMs - clock.monoMs()).coerceAtLeast(0) else -1L
            PauseWire(s.pauseReason, pauseLabel(s), pauseSinceWall, autoAt, autoIn, pauseActor.wire(viewerPhoneId),
                lidTaint || !pauseKnown, pauseBowl || s.bowlRemoved)
        }
        return JobWire(s.jobKind, runCatching { JobKind.valueOf(s.jobKind).label }.getOrElse { s.jobKind }, s.jobLabel,
            s.jobState, s.state == JobState.RUNNING && !s.preheating, s.endReason, s.phaseIndex, s.phaseCount, s.elapsedMs, s.totalMs,
            s.remainingMs, s.jobSpeed, s.jobTempLevel, s.jobTempC, s.jobReverse, s.accessory,
            s.hotBlendConfirmed, jobStartedAt, s.waitingStop, pause, s.jobFerment, s.preheating)
    }

    companion object {
        /**
         * La base mesure la température en ce moment : toujours sur le Connect ; sur le Smart, seulement en
         * chauffant ou pendant une cuisson chauffée (sa base ne mesure qu'après une chauffe).
         */
        fun tempKnown(s: Snapshot, profile: RobotProfile): Boolean = !s.standby &&
            (profile.capabilities.measuresTemperature || s.heaterOn || (s.jobActive && s.jobTempLevel > 0))

        /**
         * Consigne en °C de la cuisson : celle que la base renvoie quand elle n'est pas dans la table de
         * Toque mais tombe sur le niveau de la cuisson (40 °C du Smart, niveau 37 °C), sinon celle du niveau.
         */
        fun targetCelsius(s: Snapshot): Int {
            val level = s.jobTempLevel
            val board = s.targetTempC
            return if (level > 0 && board > 0 && Mcc.levelForCelsius(board) <= 0 && Mcc.levelAtMost(board) == level) board
            else Mcc.celsiusForLevel(level)
        }
    }
}
