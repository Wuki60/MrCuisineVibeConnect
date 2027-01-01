package app.toque.ui

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.core.i18n.tr
import app.toque.Http
import app.toque.Prefs
import app.toque.core.machine.JobState
import app.toque.core.machine.RootShell
import app.toque.core.machine.ScaleWake
import app.toque.core.ring.Rgb
import app.toque.core.robot.RobotProfiles
import app.toque.core.machine.Snapshot
import app.toque.core.time.KitchenTimerList
import java.io.File
import java.util.Calendar
import kotlin.random.Random

/**
 * Mise en veille, comme l'appli d'origine : après quelques minutes sans geste et sans programme
 * en cours, l'écran passe au noir avec l'heure, rétroéclairage au minimum. Le premier geste
 * (écran ou bouton rotatif) réveille sans rien déclencher ; le couvercle, la balance et les
 * évènements de la base réveillent aussi. La balance seulement quand le poids a changé et s'est posé (un choc ne
 * suffit pas, voir [ScaleWake]), et si le réglage « Réveil par la balance » est laissé (#170).
 *
 * Les minuteurs de cuisine restent sous l'heure, une ligne chacun (ils sont trois au plus) : le nom et ce qui
 * reste, celui qui finit le premier en haut. La fin d'un minuteur rallume, comme avant.
 *
 * Pendant qu'un programme tourne (un yaourt dure 8 h), l'écran n'a pas à rester allumé en plein. Au choix
 * (Réglages › Écran › Veille de l'écran), sans geste :
 *  - d'abord l'écran baisse sa luminosité, sans rien cacher : un appui agit tout de suite et la rétablit ;
 *  - puis il passe au noir comme en veille, avec à la place de l'heure l'étape en cours et son décompte.
 * Seul un programme qui tourne sans rien demander laisse faire : un démarrage, une pause, un arrêt, la fin,
 * une alerte, le couvercle, la balance ou Turbo rallument comme avant.
 */
class Standby(private val a: MainActivity, private val root: FrameLayout) {
    private val main = Handler(Looper.getMainLooper())
    private var lastInputMs = SystemClock.uptimeMillis()
    private val scale = ScaleWake()
    private var lastLid: Boolean? = null
    /** Le programme au dernier état reçu (sorte, nom, état) : son changement rallume. */
    private var lastJob: String? = null
    private var view: FrameLayout? = null
    private var box: LinearLayout? = null
    private var step: TextView? = null
    private var clock: TextView? = null
    private var large: LargeClock? = null
    private var hot: TextView? = null
    private var hint: TextView? = null
    /** Les minuteurs de cuisine sous l'heure : leurs lignes, et de quoi ne plus les suivre au réveil. */
    private var timerList: LinearLayout? = null
    private var timerRows: List<TimerRow> = emptyList()
    private var unsubscribeTimers: (() -> Unit)? = null
    /** La photo affichée ([Prefs.standbyView]) ; vide : l'écran noir. */
    private var photo: ImageView? = null
    /** La photo suivante est demandée, pas encore arrivée : une seule demande à la fois. */
    private var photoLoading: ImageView? = null
    private val photoChange = Runnable { nextPhoto() }
    /** L'heure en petit est dans le coin de la photo. */
    private var corner = false
    private var running = false
    private var wokeMs = 0L
    /** Cette veille est une extinction totale (base en veille, rétroéclairage à 0). */
    private var wasDeepSleep = false
    /** Dernière sortie d'extinction totale : l'appui de molette qui l'a faite peut encore endormir Android. */
    private var deepWokeMs = -DEEP_WAKE_GRACE_MS
    /** Ce réveil laisse Android rallumer l'écran : Toque n'écrit le rétroéclairage qu'après lui (voir [systemSleeps]). */
    private var relightAfterSystem = false
    /** Ce réveil vient de la molette : le POWER du même appui peut encore endormir Android (voir [systemSleeps]). */
    private var knobWake = false
    /** Le rétroéclairage attend encore d'être remis par Toque : après Android, ou le temps de savoir s'il s'endort. */
    private var relightPending = false
    private val relight = Runnable {
        relightPending = false
        backlightOn()
    }
    /** Les écritures du rétroéclairage, dans l'ordre : extinction et rallumage ne se croisent jamais. */
    private val backlightExec = java.util.concurrent.Executors.newSingleThreadExecutor()

    val asleep: Boolean get() = view != null

    /** L'écran a baissé sa luminosité pendant un programme, sans passer au noir. */
    var dimmed = false
        private set

    /** Temps sans geste ni signe de vie du robot (programme, couvercle, balance), en ms. */
    val idleMs: Long get() = SystemClock.uptimeMillis() - lastInputMs

    /** Sortie de veille (pas à l'arrêt de l'écran) : l'alerte de mise à jour regarde à ce moment-là. */
    var onWake: (() -> Unit)? = null

    private val check = object : Runnable {
        override fun run() {
            if (shouldSleep()) sleep() else if (shouldDim()) dim()
            main.postDelayed(this, 10_000)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            move()
            photoTick()
            brightness(restBrightness())
            main.postDelayed(this, 60_000)
        }
    }

    /** Heure pas encore réglée : on regarde souvent, pour la montrer dès qu'elle l'est (le reste attend la minute). */
    private val clockTick = object : Runnable {
        override fun run() {
            refresh()
            if (!WallClock.known && view != null) main.postDelayed(this, WallClock.UNKNOWN_TICK_MS)
        }
    }

    fun start() {
        if (running) return
        running = true
        // Toque redémarré pendant une extinction totale (mise à jour, plantage) : écran et base se rallument.
        // Pas quand le rétroéclairage attend Android (voir [systemSleeps]) : il est remis après lui.
        if (a.prefs.deepSleepActive && !asleep && !relightPending) {
            a.machine.setStandby(false)
            backlightOn()
        }
        lastInputMs = SystemClock.uptimeMillis()
        main.postDelayed(check, 10_000)
    }

    fun stop() {
        running = false
        main.removeCallbacks(check)
        undim()
        wake()
    }

    /** Un geste de la personne : repousse la veille. Vrai si ce geste a servi à réveiller (ne pas le transmettre). */
    fun onInput(): Boolean {
        lastInputMs = SystemClock.uptimeMillis()
        // Luminosité seulement baissée : tout se voit encore, le geste agit (Stop reste à un appui).
        undim()
        if (!asleep) return false
        wake()
        wokeMs = SystemClock.uptimeMillis()
        return true
    }

    /**
     * Bouton rotatif : un tour envoie plusieurs crans, on ignore aussi ceux qui suivent le réveil. Devant une photo,
     * tourner ([turned]) montre la suivante sans réveiller ; l'appui et l'écran réveillent.
     */
    fun onKnob(turned: Boolean): Boolean {
        if (turned && asleep && photo?.drawable != null && photosAllowed()) {
            nextPhoto()
            return true
        }
        knobWake = true
        val woke = onInput()
        knobWake = false
        if (woke) return true
        return SystemClock.uptimeMillis() - wokeMs < 800
    }

    /**
     * Android s'endort sous Toque. Sur le Connect, le noyau envoie la touche POWER quand la molette est pressée
     * rétroéclairage à 0 (« key_irq_handler: power on ») : c'est ce qui rallume le robot d'origine. Pendant
     * l'extinction totale, Android est resté allumé : ce POWER l'endort, l'écran s'allume un instant puis
     * s'éteint, et il fallait un second appui. Vrai si ce sommeil vient de là (extinction totale en cours, ou
     * quittée à l'instant par le même appui) : l'appui réveille, et l'appelant rallume Android.
     *
     * Android finit alors de s'endormir (rétroéclairage à 0) avant de se rallumer (rétroéclairage remis) : écrit
     * tout de suite par Toque, l'écran s'allumait, s'éteignait un instant puis se rallumait. Toque laisse donc
     * Android le rallumer, et n'écrit le sien qu'après coup, pour le cas où Android ne l'aurait pas fait. La
     * touche de la molette arrive avant ce POWER et réveille Toque la première : son rétroéclairage attend donc
     * un instant de savoir si Android s'endort ([RELIGHT_KNOB_WAIT_MS]), et passe après lui si c'est le cas.
     */
    fun systemSleeps(): Boolean {
        val deep = asleep && wasDeepSleep
        if (!deep && SystemClock.uptimeMillis() - deepWokeMs >= DEEP_WAKE_GRACE_MS) return false
        relightAfterSystem = deep
        onInput()
        relightAfterSystem = false
        if (relightPending) relightIn(RELIGHT_AFTER_SYSTEM_MS)
        return true
    }

    private fun relightIn(delayMs: Long) {
        relightPending = true
        main.removeCallbacks(relight)
        main.postDelayed(relight, delayMs)
    }

    /** Quelque chose se passe sur le robot : on réveille et on repousse la veille. */
    fun poke() {
        lastInputMs = SystemClock.uptimeMillis()
        undim()
        wake()
    }

    fun onSnapshot(s: Snapshot) {
        // Le poids est suivi même réglage coupé : le rallumer ne réveille pas sur un écart déjà ancien.
        // Lame en marche, la base du Connect rend 0 g : ni un poids retiré, ni un poids remis à l'arrêt.
        val settledMove = when {
            !s.hasSample -> { scale.reset(); false }
            s.motorOn || s.bladeMoving || s.turboActive -> { scale.pause(); false }
            else -> scale.onWeight(s.weightG, SystemClock.uptimeMillis())
        }
        val weightMoved = settledMove && a.prefs.wakeOnScale
        val lidMoved = lastLid != null && lastLid != s.lidOpen
        lastLid = s.lidOpen
        // Un programme qui démarre, se met en pause, reprend ou finit : toujours un réveil.
        val job = if (s.jobActive) "${s.jobKind}|${s.jobLabel}|${s.jobState}" else ""
        val jobMoved = lastJob != null && lastJob != job
        lastJob = job
        // Extinction totale : la base est coupée, le couvercle et la balance ne réveillent pas. Un programme
        // (la base refuse d'en lancer un tant qu'elle dort, mais par sécurité) réveille tout.
        if (asleep && wasDeepSleep) {
            if (s.busy || jobMoved) poke()
            return
        }
        if ((s.busy && !quiet(s)) || weightMoved || lidMoved || jobMoved) poke()
        else if (asleep) refresh()
    }

    /**
     * Un programme tourne sans rien demander, et un des deux réglages « pendant un programme » est choisi : il
     * ne retient pas l'écran. Tout autre état (démarrage, arrêt en cours, pause, alerte, Turbo) le garde allumé.
     */
    private fun quiet(s: Snapshot): Boolean =
        (a.prefs.jobDimMinutes > 0 || a.prefs.jobStandbyMinutes > 0) &&
            s.jobActive && s.state == JobState.RUNNING && !s.hasFault && !s.turboActive

    private fun shouldSleep(): Boolean {
        if (asleep || !running || a.current?.keepAwake == true) return false
        val s = a.snapshot
        // Pendant un programme : son propre délai ; au repos : celui de la veille.
        val minutes = if (s.busy) (if (quiet(s)) a.prefs.jobStandbyMinutes else 0) else a.prefs.standbyMinutes
        return minutes > 0 && idleMs >= minutes * 60_000L
    }

    private fun shouldDim(): Boolean {
        if (asleep || dimmed || !running || a.current?.keepAwake == true) return false
        val minutes = a.prefs.jobDimMinutes
        return minutes > 0 && quiet(a.snapshot) && idleMs >= minutes * 60_000L
    }

    /** Pendant un programme : l'écran reste tel quel, moins lumineux. */
    private fun dim() {
        dimmed = true
        brightness(level(a.prefs.jobDimBrightness))
    }

    private fun undim() {
        if (!dimmed) return
        dimmed = false
        if (!asleep) brightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
    }

    private fun sleep() {
        a.hideKeyboard()
        val v = FrameLayout(a)
        v.setBackgroundColor(0xFF000000.toInt())
        v.isClickable = true
        root.addView(v, Ui.flp())
        view = v
        dimmed = false
        // Extinction totale (#74) : seulement au repos, sur un Connect relié à sa vraie base. Un minuteur de
        // cuisine qui court la retient : écran éteint, on ne le verrait plus ; il reste donc sur l'écran noir.
        wasDeepSleep = deepSleepAllowed() && !a.snapshot.busy && Timers.of(a).running.isEmpty()
        // Un rétroéclairage encore à remettre l'est d'abord : les écritures restent dans l'ordre.
        if (relightPending) {
            main.removeCallbacks(relight)
            relight.run()
        }
        if (wasDeepSleep) {
            a.machine.setStandby(true)
            backlightOff()
            KnobLight.start(Rgb(0, 0, 0))
            return
        }
        val img = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        v.addView(img, Ui.flp())
        photo = img
        val b = Ui.vertical(a, Gravity.CENTER_HORIZONTAL)
        // Pendant un programme, au-dessus de son décompte : l'étape (« Étape 3 · Velouté ») ou le nom du programme.
        val st = Ui.ellipsize(Ui.text(a, "", 26f, 0xFF8A9099.toInt(), Ui.MEDIUM), 2).apply { gravity = Gravity.CENTER }
        b.addView(st, Ui.lp(Ui.WRAP, Ui.WRAP))
        // L'heure ; pendant un programme, le temps qui lui reste.
        val t = Ui.text(a, "", CLOCK_SIZE, CLOCK_TEXT, Ui.THIN)
        b.addView(t, Ui.lp(Ui.WRAP, Ui.WRAP))
        // La veille est noire dans les deux thèmes : l'avertissement garde sa teinte claire.
        val h = Ui.text(a, "", 22f, Ui.WARN_ON_DARK, Ui.MEDIUM)
        b.addView(h, Ui.lp(Ui.WRAP, Ui.WRAP, t = 6))
        // Les minuteurs de cuisine : toutes les lignes à la largeur de la plus longue, les temps l'un sous l'autre.
        val list = Ui.vertical(a)
        val rows = List(KitchenTimerList.MAX) { i -> timerRow().also { list.addView(it.view, Ui.lp(t = if (i > 0) 6 else 0)) } }
        b.addView(list, Ui.lp(Ui.WRAP, Ui.WRAP, t = 14))
        val touch = Ui.text(a, tr("Touchez l'écran pour reprendre"), 17f, HINT_TEXT)
        hint = touch
        b.addView(touch, Ui.lp(Ui.WRAP, Ui.WRAP, t = 18))
        v.addView(b, FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.CENTER).apply {
            leftMargin = Ui.u(60)
            rightMargin = Ui.u(60)
        })
        val big = LargeClock(a, a.prefs.greetingName, KitchenTimerList.MAX)
        v.addView(big, Ui.flp())
        large = big
        box = b
        step = st
        clock = t
        hot = h
        timerList = list
        timerRows = rows
        // Un minuteur avance à la seconde ; l'heure, elle, n'est relue qu'à la minute.
        unsubscribeTimers = Timers.of(a).listen { refresh() }
        refresh()
        v.alpha = 0f
        v.animate().alpha(1f).setDuration(800).start()
        brightness(restBrightness())
        nextPhoto()
        // Anneau de la molette : ce qui est réglé pour la veille (rien si c'est la même chose qu'allumé).
        a.prefs.ring.standby?.let { KnobLight.start(it) }
        main.postDelayed(tick, 60_000)
        if (!WallClock.known) main.postDelayed(clockTick, WallClock.UNKNOWN_TICK_MS)
    }

    private fun wake() {
        val v = view ?: return
        main.removeCallbacks(tick)
        main.removeCallbacks(clockTick)
        v.animate().cancel()
        root.removeView(v)
        view = null
        main.removeCallbacks(photoChange)
        photo?.setImageDrawable(null)
        photo = null
        photoLoading = null
        box = null
        corner = false
        step = null
        clock = null
        large = null
        hint = null
        hot = null
        timerList = null
        timerRows = emptyList()
        unsubscribeTimers?.invoke()
        unsubscribeTimers = null
        if (wasDeepSleep) {
            wasDeepSleep = false
            deepWokeMs = SystemClock.uptimeMillis()
            a.machine.setStandby(false)
            when {
                relightAfterSystem -> relightIn(RELIGHT_AFTER_SYSTEM_MS)
                knobWake -> relightIn(RELIGHT_KNOB_WAIT_MS)
                else -> backlightOn()
            }
        }
        brightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        KnobLight.stop()
        if (running) onWake?.invoke()
    }

    /** Extinction totale permise : réglée, sur un Connect (la base sait se mettre en veille) relié à sa vraie base. */
    private fun deepSleepAllowed(): Boolean =
        a.prefs.deepSleep && RobotProfiles.active === RobotProfiles.MC_CONNECT && a.prefs.mode == Prefs.Mode.HARDWARE

    private fun backlightOff() {
        backlightExec.execute {
            val f = java.io.File(BACKLIGHT)
            if (!f.exists()) return@execute
            val prev = runCatching { f.readText().trim().toIntOrNull() }.getOrNull()
                ?: RootShell.run("cat $BACKLIGHT", 2_000).out.trim().toIntOrNull()
            if (prev != null && prev > 0) a.prefs.backlightLevel = prev
            // Noté avant d'éteindre : un Toque qui redémarre saura qu'il faut rallumer.
            a.prefs.deepSleepActive = true
            RootShell.run("echo 0 > $BACKLIGHT", 5_000)
        }
    }

    private fun backlightOn() {
        val level = a.prefs.backlightLevel.takeIf { it > 0 } ?: DEFAULT_BACKLIGHT
        backlightExec.execute {
            if (java.io.File(BACKLIGHT).exists()) RootShell.run("echo $level > $BACKLIGHT", 5_000)
            a.prefs.deepSleepActive = false
        }
    }

    private fun refresh() {
        val s = a.snapshot
        // Un programme en cours : son étape et son décompte prennent la place de l'heure. L'état arrive plusieurs
        // fois par seconde : un texte n'est réécrit que quand il change.
        val job = s.jobActive && s.busy
        step?.let {
            set(it, if (job) s.jobLabel else "")
            it.visibility = if (job && s.jobLabel.isNotEmpty()) View.VISIBLE else View.GONE
        }
        clock?.let { set(it, if (job) Ui.clock(s.remainingMs) else WallClock.text()) }
        val temp = s.actualTempC
        hot?.let {
            set(it, if (temp >= 50) tr("Bol chaud : %d °C", temp) else "")
            it.visibility = if (temp >= 50) View.VISIBLE else View.GONE
        }
        refreshTimers()
        arrange(job)
    }

    /** Une ligne par minuteur de cuisine : d'abord ceux qui ont fini sans « OK », puis ceux qui courent. */
    private fun refreshTimers() {
        val list = timerList ?: return
        val timers = Timers.of(a)
        val now = timers.now()
        val shown = (timers.ringing + timers.running).take(timerRows.size)
        large?.update(hot?.text?.toString().orEmpty(), shown.map { LargeClock.Timer(it.label, Ui.clock(it.remaining(now)), it.ended(now)) })
        list.visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
        for ((i, row) in timerRows.withIndex()) {
            val t = shown.getOrNull(i)
            row.view.visibility = if (t == null) View.GONE else View.VISIBLE
            if (t == null) continue
            set(row.name, t.label)
            set(row.time, Ui.clock(t.remaining(now)))
            // Fini et pas encore acquitté : 00:00, dans la teinte de l'avertissement.
            val color = if (t.ended(now)) Ui.WARN_ON_DARK else TIMER_TEXT
            if (row.time.currentTextColor != color) row.time.setTextColor(color)
        }
    }

    /** Une ligne de minuteur de l'écran de veille : son nom, coupé s'il est long, et ce qui lui reste à droite. */
    private class TimerRow(val view: LinearLayout, val name: TextView, val time: TextView)

    private fun timerRow(): TimerRow {
        val row = Ui.horizontal(a)
        row.addView(Icon(a, Icon.Kind.TIMER, TIMER_TEXT), LinearLayout.LayoutParams(Ui.u(26), Ui.u(26)))
        val name = Ui.ellipsize(Ui.text(a, "", 26f, TIMER_TEXT)).apply { maxWidth = Ui.u(460) }
        row.addView(name, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply {
            leftMargin = Ui.u(10)
            rightMargin = Ui.u(24)
        })
        val time = Ui.text(a, "", 26f, TIMER_TEXT, Ui.MEDIUM)
        row.addView(time)
        return TimerRow(row, name, time)
    }

    private fun set(t: TextView, text: String) {
        if (t.text.toString() != text) t.text = text
    }

    /** Photos permises : choisies, à cette heure, et robot au repos. */
    private fun photosAllowed(): Boolean =
        restView().hasPhotos && !a.snapshot.busy

    /** L'écran de veille choisi ; en dehors de ses heures, l'écran noir. Heure pas encore connue : il se montre. */
    private fun restView(): Prefs.StandbyView = if (!WallClock.known || inHours(a.prefs.standbyFrom, a.prefs.standbyTo, hourOfDay())) a.prefs.standbyView else Prefs.StandbyView.NONE

    /** Chaque minute : les photos s'en vont ou reviennent selon l'heure ; entre elles, [photoChange]. */
    private fun photoTick() {
        val img = photo ?: return
        if (!photosAllowed()) {
            main.removeCallbacks(photoChange)
            if (img.drawable != null) showPhoto(null)
        } else if (img.drawable == null) nextPhoto()
    }

    /** Une photo de recette au hasard ou celle que rend l'adresse choisie, décodée hors du fil principal ; aucune ou illisible : rien ne change, nouvel essai dans la minute. */
    private fun nextPhoto() {
        val img = photo ?: return
        if (!photosAllowed() || photoLoading === img) return
        val seconds = a.prefs.standbyPhotoSeconds
        photoIn(seconds)
        val width = a.resources.displayMetrics.widthPixels
        // Réveillé entre-temps, ou un programme a démarré : la photo n'a plus sa place.
        val show = { bmp: Bitmap? ->
            if (photo === img) {
                photoLoading = null
                if (photosAllowed()) {
                    photoIn(if (bmp != null) seconds else minOf(seconds, PHOTO_RETRY_S))
                    if (bmp != null) showPhoto(bmp)
                }
            }
        }
        if (a.prefs.standbyView == Prefs.StandbyView.PHOTOS) {
            photoLoading = img
            fetchPhoto(a.prefs.standbyPhotoUrl, width) { show(it) }
            return
        }
        val entries = a.app.recipes.index.entries
        if (entries.isEmpty()) return
        var file: File? = null
        var tries = 0
        while (file == null && tries++ < 40) file = a.app.recipes.imageFile(entries[Random.nextInt(entries.size)].image)
        photoLoading = if (file != null) img else null
        ImageLoader.loadOnce(file ?: return, width) { show(it) }
    }

    private fun photoIn(seconds: Int) {
        main.removeCallbacks(photoChange)
        main.postDelayed(photoChange, seconds * 1_000L)
    }

    /** Montre [bmp] seule, sur tout l'écran ; null : retour à l'heure. */
    private fun showPhoto(bmp: Bitmap?) {
        val img = photo ?: return
        if (bmp == null) img.setImageDrawable(null)
        else {
            val whole = when (a.prefs.standbyPhotoFit) {
                // Une photo en hauteur se voit en entier (les visages ne sont pas coupés), les autres remplissent l'écran.
                Prefs.PhotoFit.AUTO -> bmp.height > bmp.width
                Prefs.PhotoFit.FILL -> false
                Prefs.PhotoFit.WHOLE -> true
            }
            img.scaleType = if (whole) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            img.setImageBitmap(bmp)
        }
        brightness(restBrightness())
        refresh()
    }

    /** Luminosité de la veille : au plus bas pendant un programme ou sans rien à montrer, et jamais trop bas pour une photo. */
    private fun restBrightness(): Float = level(when {
        a.snapshot.busy || restView() == Prefs.StandbyView.NONE -> 0
        photo?.drawable != null -> maxOf(a.prefs.standbyBrightness, PHOTO_MIN_BRIGHTNESS)
        else -> a.prefs.standbyBrightness
    })

    /**
     * Ce qui se voit, selon l'écran de veille choisi. Pendant un programme, toujours l'étape et le décompte. Le bol
     * chaud et les minuteurs restent visibles partout, sur un fond sombre devant une photo ; l'heure en petit, si elle
     * est réglée, se met dans un coin, ou au-dessus d'eux.
     */
    private fun arrange(job: Boolean) {
        val b = box ?: return
        val onPhoto = photo?.drawable != null
        val kind = restView()
        val small = onPhoto && !job && a.prefs.standbyPhotoClock
        val time = job || small || (!onPhoto && kind != Prefs.StandbyView.NONE)
        val info = hot?.visibility == View.VISIBLE || timerList?.visibility == View.VISIBLE
        val big = time && !job && kind == Prefs.StandbyView.BIG_CLOCK
        show(clock, time)
        show(hint, time && !small)
        show(large, big)
        show(b, !big && (time || info))
        val size = Ui.uf(if (small) SMALL_CLOCK_SIZE else CLOCK_SIZE)
        clock?.let {
            if (it.textSize != size) it.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            it.setTextColor(if (small) SMALL_CLOCK_TEXT else CLOCK_TEXT)
            // En petit sur une photo, des chiffres fins ne se lisent pas de loin.
            it.typeface = if (small) Ui.MEDIUM else Ui.THIN
        }
        val inCorner = small && !info
        if (inCorner != corner) {
            corner = inCorner
            (b.layoutParams as FrameLayout.LayoutParams).apply {
                gravity = if (inCorner) Gravity.BOTTOM or Gravity.END else Gravity.CENTER
                rightMargin = Ui.u(if (inCorner) 24 else 60)
                bottomMargin = if (inCorner) Ui.u(24) else 0
            }
            b.translationX = 0f
            b.translationY = 0f
            b.requestLayout()
        }
        if ((b.background != null) != onPhoto) {
            b.background = if (onPhoto) Ui.round(0xCC000000.toInt(), 28f) else null
            val h = if (onPhoto) Ui.u(24) else 0
            val v = if (onPhoto) Ui.u(14) else 0
            b.setPadding(h, v, h, v)
        }
    }

    private fun show(v: View?, on: Boolean) {
        val want = if (on) View.VISIBLE else View.GONE
        if (v != null && v.visibility != want) v.visibility = want
    }

    /** Déplace un peu l'heure chaque minute, pour ne pas marquer l'écran. */
    private fun move() {
        val v = view ?: return
        val b = box ?: return
        large?.move()
        if (corner) {
            b.translationX = -Random.nextInt(Ui.u(16)).toFloat()
            b.translationY = -Random.nextInt(Ui.u(16)).toFloat()
            return
        }
        val dx = ((v.width - b.width) / 2 - Ui.u(40)).coerceAtLeast(0)
        val dy = ((v.height - b.height) / 2 - Ui.u(40)).coerceAtLeast(0)
        b.translationX = if (dx > 0) Random.nextInt(-dx, dx + 1).toFloat() else 0f
        b.translationY = if (dy > 0) Random.nextInt(-dy, dy + 1).toFloat() else 0f
    }

    private fun brightness(value: Float) {
        val lp = a.window.attributes
        lp.screenBrightness = value
        a.window.attributes = lp
    }

    companion object {
        /** Rétroéclairage de l'écran du Connect (Android 6). */
        private const val BACKLIGHT = "/sys/class/leds/lcd-backlight/brightness"
        /** Luminosité remise quand celle d'avant n'a pas pu être lue. */
        private const val DEFAULT_BACKLIGHT = 200
        /** Après une sortie d'extinction totale, temps pendant lequel un sommeil d'Android vient du même appui. */
        private const val DEEP_WAKE_GRACE_MS = 3_000L
        /**
         * Quand Android rallume l'écran lui-même, délai avant que Toque écrive le rétroéclairage à son tour. Mesuré
         * sur un Connect : Android l'éteint environ 0,5 s après s'être endormi et le rallume environ 0,7 s après.
         */
        private const val RELIGHT_AFTER_SYSTEM_MS = 1_500L
        /**
         * Réveil par la molette : temps laissé au POWER du même appui pour endormir Android avant que Toque écrive
         * le rétroéclairage. Mesuré sur un Connect : l'activité est mise en pause moins de 0,1 s après l'appui.
         */
        private const val RELIGHT_KNOB_WAIT_MS = 300L
        /** Le gris des minuteurs de cuisine sur l'écran de veille, celui de l'étape au-dessus du décompte. */
        private const val TIMER_TEXT = 0xFF8A9099.toInt()
        private const val CLOCK_TEXT = 0xFF7C828B.toInt()
        private const val HINT_TEXT = 0xFF3E434A.toInt()
        private const val CLOCK_SIZE = 150f
        private const val SMALL_CLOCK_SIZE = 52f
        private const val SMALL_CLOCK_TEXT = 0xFFF2F4F8.toInt()
        /** Secondes qu'une photo reste à l'écran. */
        val PHOTO_EVERY = listOf(30, 60, 120, 300, 600)
        /** Une photo n'est pas arrivée : au plus ce nombre de secondes avant la demande suivante. */
        private const val PHOTO_RETRY_S = 60
        /** [hour] est-elle entre [from] compris et [to] exclu ; passe minuit si [to] est avant [from] ; les mêmes : toujours. */
        fun inHours(from: Int, to: Int, hour: Int): Boolean = when {
            from == to -> true
            from < to -> hour in from until to
            else -> hour >= from || hour < to
        }

        /** Une photo d'un serveur : ses octets au plus. */
        private const val PHOTO_MAX_BYTES = 6 * 1024 * 1024

        /** L'image que rend [url], ou null ; attend le réseau. */
        fun photoAt(url: String, width: Int, timeoutMs: Int = 15_000): Bitmap? =
            try { ImageLoader.decode(Http.bytes(url, timeoutMs, PHOTO_MAX_BYTES), width) } catch (_: Exception) { null }

        /** Demande une image à [url], hors du fil principal ; [done] reçoit null si l'adresse n'en rend pas. */
        fun fetchPhoto(url: String, width: Int, done: (Bitmap?) -> Unit) {
            val main = Handler(Looper.getMainLooper())
            Thread({
                val bmp = photoAt(url, width)
                main.post { done(bmp) }
            }, "toque-veille-photo").start()
        }

        /** L'heure qu'il est, 0 à 23 (remplaçable dans les essais). */
        @Volatile var hourOfDay: () -> Int = { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
        /** En pour cent : au plus bas, une photo ne se voit pas. */
        const val PHOTO_MIN_BRIGHTNESS = 35

        /** Au repos, minutes sans geste avant l'écran noir avec l'heure ; 0 : jamais. */
        val REST_AFTER = listOf(0, 2, 5, 10, 15, 30)
        /** Pendant un programme, minutes sans geste avant de baisser la luminosité ; 0 : jamais. */
        val DIM_AFTER = listOf(0, 1, 2, 5, 10)
        /** Luminosités réduites proposées, en pour cent ; 0 : la plus faible que l'écran sait tenir. */
        val DIM_LEVELS = listOf(0, 10, 20, 35, 50)
        /** Pendant un programme, minutes sans geste avant l'écran noir avec l'étape et son décompte ; 0 : jamais. */
        val STANDBY_AFTER = listOf(0, 2, 5, 15, 30)

        /** Ce que la fenêtre demande à Android pour [percent] : au plus bas, comme la veille. */
        fun level(percent: Int): Float = if (percent <= 0) 0.02f else percent.coerceAtMost(100) / 100f
    }
}
