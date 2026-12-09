package app.toque.ui.screens.settings

import android.content.Intent
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.TimeSync
import app.toque.companion.RobotCompanion
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.time.ZoneLookup
import app.toque.core.update.Release
import app.toque.keyboard.KeyboardJob
import app.toque.keyboard.Keyboards
import app.toque.ui.Icon
import app.toque.ui.Ui
import app.toque.ui.UiTasks
import app.toque.ui.UpdateFlow
import app.toque.ui.screens.PairedPhones
import app.toque.ui.screens.PairingScreen
import app.toque.update.Updater

/**
 * Panneaux « Téléphone », « Langue et heure » et « Mises à jour » : compagnon local, claviers du robot,
 * réglage de l'heure réseau et recherche de mises à jour sur GitHub.
 */
internal class ConnectivitySettingsPanel(
    private val ui: SettingsUi,
    private val tasks: UiTasks.Scope,
) {
    private enum class Upd { IDLE, CHECKING, UP_TO_DATE, AVAILABLE, ERROR }

    private val a = ui.a
    private val c = ui.c
    private lateinit var companionText: TextView
    private lateinit var phonesBox: LinearLayout
    private lateinit var timeText: TextView
    private lateinit var keyboardBox: LinearLayout
    private val keyboards by lazy { Keyboards(a) }
    private val followKeyboards: () -> Unit = { refreshKeyboards() }
    private var unsubCompanion: (() -> Unit)? = null
    private var settingTime = false

    private val updater by lazy { Updater(a) }
    private lateinit var updBox: LinearLayout
    private lateinit var updText: TextView
    private lateinit var updButtons: LinearLayout
    private var upd = Upd.IDLE
    private var release: Release? = null
    private var updMessage = ""

    /** Les téléphones du Wi-Fi de la maison (application Toque Compagnon). */
    fun buildPhone(p: LinearLayout) {
        companionText = Ui.text(c, "", 18f, Ui.TEXT).apply { setLineSpacing(0f, 1.15f) }
        p.addView(ui.setting(companionText, Ui.button(c, tr("Appairer un téléphone"), Ui.Style.SECONDARY, Icon.Kind.PHONE, height = 52, textSize = 18f) {
            if (a.app.companion != null) a.push(PairingScreen(a)) else a.toast(tr("Compagnon indisponible : voyez le journal"), Ui.WARN)
        }), Ui.lp(t = 10, b = 8))
        // Les téléphones appairés, ici même : les retirer ne demande plus d'ouvrir l'écran d'appairage.
        phonesBox = Ui.vertical(c)
        p.addView(phonesBox, Ui.lp(b = 12))
        ui.line(p)
        p.addView(ui.toggle(tr("Lancement depuis le téléphone"), a.prefs.remoteStart) { on ->
            val comp = a.app.companion
            if (comp != null) comp.setRemoteStart(on) else a.prefs.remoteStart = on
        }, Ui.lp(t = 8))
        p.addView(ui.hint(tr("Un téléphone appairé peut lancer une cuisson manuelle, couvercle fermé et bol en place.")), Ui.lp(t = 4, b = 8))
    }

    fun buildLanguageAndTime(p: LinearLayout) {
        // Nom bilingue, jamais traduit : la langue se retrouve quelle que soit celle qui est affichée.
        val options = listOf(I18n.AUTO to tr("Automatique (langue du système)")) + I18n.languages.map { it.code to it.name }
        p.addView(ui.choice("Langue · Language", ui.dropdown(options, a.prefs.language) { code ->
            a.prefs.language = code
            // L'activité est recréée : les réglages rouverts reviennent sur cette famille (voir [SettingsScreen.reopened]).
            a.applyLanguage()
        }, 380), Ui.lp(t = 10, b = 8))

        // Les claviers du robot : celui d'Android 6 et ceux installés en plus, chacun avec ses propres réglages.
        keyboardBox = Ui.vertical(c)
        p.addView(keyboardBox)
        KeyboardJob.forget()
        // La liste se lit quand la page s'ouvre (onFamilyOpened, onShow) : pas à chaque ouverture des Réglages.

        ui.group(p, tr("Date et heure"))
        val zones = listOf(ZoneLookup.AUTO to tr("Automatique (d'après la connexion Internet)")) +
            (ZoneLookup.COMMON + listOf(TimeSync.current(), a.prefs.timeZone))
                .filter { it != ZoneLookup.AUTO }.distinct().map { it to it.replace('_', ' ') }
        p.addView(ui.choice(tr("Fuseau horaire"), ui.dropdown(zones, a.prefs.timeZone) { z ->
            a.prefs.timeZone = z
            setClock()
        }, 440), Ui.lp(t = 8, b = 8))
        ui.line(p)
        timeText = Ui.text(c, "", 16f, Ui.TEXT).apply { setLineSpacing(0f, 1.15f) }
        p.addView(ui.setting(timeText, Ui.button(c, tr("Mettre à l'heure"), Ui.Style.SECONDARY, Icon.Kind.SYNC, height = 52, textSize = 18f) { setClock() }),
            Ui.lp(t = 8, b = 8))
        refreshTime()
    }

    fun buildUpdates(p: LinearLayout) {
        updText = Ui.text(c, "", 16f, Ui.TEXT2).apply { setLineSpacing(0f, 1.15f) }
        updButtons = Ui.horizontal(c)
        updBox = LinearLayout(c)
        updBox.minimumHeight = Ui.u(52)
        p.addView(updBox, Ui.lp(t = 10, b = 8))
        ui.line(p)
        p.addView(ui.toggle(tr("Prévenir quand une version sort"), a.prefs.updateAlerts) { a.prefs.updateAlerts = it }, Ui.lp(t = 8, b = 8))
        a.updates.available?.let { release = it; upd = Upd.AVAILABLE }
        renderUpdate()
    }

    fun onLanguageTimeOpened() {
        if (::keyboardBox.isInitialized) refreshKeyboards()
    }

    fun onShow(showingLanguageTime: Boolean) {
        KeyboardJob.onChange = followKeyboards
        // Retour des réglages d'un clavier (ou d'un autre écran) : la liste a pu changer.
        if (showingLanguageTime) refreshKeyboards()
        refreshCompanion()
        unsubCompanion = a.app.companion?.onChange { ch ->
            if (ch == RobotCompanion.Change.PHONES || ch == RobotCompanion.Change.SERVER) refreshCompanion()
        }
    }

    fun onHide() {
        if (KeyboardJob.onChange === followKeyboards) KeyboardJob.onChange = null
        unsubCompanion?.invoke()
        unsubCompanion = null
        if (settingTime) {
            settingTime = false
            if (::timeText.isInitialized) refreshTime()
        }
        if (upd == Upd.CHECKING) {
            upd = if (release != null && updater.isNewer(release!!)) Upd.AVAILABLE else Upd.IDLE
            if (::updBox.isInitialized) renderUpdate()
        }
    }

    /**
     * Le groupe « Clavier » : les claviers installés, celui du robot d'abord. Chacun ouvre ses propres réglages,
     * et, s'il y en a plusieurs, « Utiliser » fait de l'un d'eux le clavier du robot. Ce que dit un changement
     * (en cours, refusé) s'écrit sous le nom du clavier qu'il concerne. Rien tant qu'Android n'en liste aucun.
     */
    private fun refreshKeyboards() {
        keyboardBox.removeAllViews()
        val all = keyboards.list()
        if (all.isEmpty()) return
        ui.group(keyboardBox, tr("Clavier"), separated = true)
        val busy = KeyboardJob.running
        for ((i, k) in all.withIndex()) {
            if (i > 0) ui.line(keyboardBox)
            val names = Ui.vertical(c)
            names.addView(Ui.text(c, k.name, 18f, Ui.TEXT))
            KeyboardJob.message?.takeIf { KeyboardJob.about == k.id }?.let { said ->
                names.addView(Ui.text(c, said, 16f, if (KeyboardJob.failed) Ui.WARN else Ui.ACCENT_INK).apply { setLineSpacing(0f, 1.15f) }, Ui.lp(t = 2))
            }
            val buttons = Ui.horizontal(c)
            if (all.size > 1) {
                if (k.current) {
                    buttons.addView(Ui.chip(c, tr("Utilisé"), Icon.Kind.CHECK, Ui.ACCENT_INK, Ui.ACCENT_DIM, 16f))
                } else {
                    val use = Ui.button(c, tr("Utiliser"), Ui.Style.SECONDARY, height = 52, textSize = 18f) { useKeyboard(k) }
                    Ui.setButtonEnabled(use, !busy)
                    buttons.addView(use)
                }
            }
            k.settings?.let { intent ->
                // Sans le bouton « Retour à Toque » : ces réglages ont leur propre flèche de retour.
                buttons.addView(Ui.button(c, tr("Réglages"), Ui.Style.GHOST, Icon.Kind.SETTINGS, height = 52, textSize = 18f) {
                    a.openWithItsOwnWayBack(Intent(intent))
                }, Ui.lp(Ui.WRAP, Ui.WRAP, l = if (all.size > 1) 12 else 0))
            }
            keyboardBox.addView(ui.setting(names, buttons), Ui.lp(t = 6, b = 6))
        }
    }

    /** Fait de [k] le clavier du robot, hors du fil de l'interface : sa ligne le dit, puis un bandeau, ou la cause du refus. */
    private fun useKeyboard(k: Keyboards.Entry) {
        KeyboardJob.start(k.id, tr("Changement de clavier…"), { keyboards.use(k.id) }) { a.toast(tr("Clavier du robot : %s", k.name), Ui.OK) }
    }

    private fun refreshTime(message: String? = null) {
        val zone = TimeSync.current()
        val mode = if (a.prefs.timeZone == ZoneLookup.AUTO) tr("automatique") else tr("choisi à la main")
        timeText.text = tr("Il est %s · fuseau %s (%s)", TimeSync.clock(), zone.replace('_', ' '), mode) +
            (message?.let { "\n" + it } ?: "")
    }

    private fun setClock() {
        if (settingTime) return
        settingTime = true
        timeText.text = tr("Réglage de l'heure…")
        tasks.launch(
            name = "heure",
            work = {
                try {
                    TimeSync(a, a.prefs, a.app.log).run()
                } catch (e: Exception) {
                    TimeSync.Result(false, TimeSync.current(), e.message ?: e.toString())
                }
            },
            onUi = { r ->
                settingTime = false
                refreshTime(if (r.ok) null else r.message)
                if (r.ok) a.toast(r.message, Ui.OK)
            },
        )
    }

    private fun refreshCompanion() {
        val comp = a.app.companion
        val n = comp?.hub?.pairing?.list?.size ?: 0
        PairedPhones.fill(a, phonesBox)
        phonesBox.visibility = if (n > 0) View.VISIBLE else View.GONE
        companionText.text = when (n) {
            0 -> tr("Aucun téléphone appairé")
            1 -> tr("1 téléphone appairé")
            else -> tr("%d téléphones appairés", n)
        }
        val error = comp?.serverError.orEmpty()
        companionText.setTextColor(if (error.isNotEmpty() && n > 0) Ui.WARN else Ui.TEXT)
        if (comp == null) companionText.text = tr("Compagnon indisponible : voyez le journal")
        else if (error.isNotEmpty() && n > 0) companionText.text = companionText.text.toString() + "\n" + tr("Les téléphones ne joignent pas le robot pour l'instant : nouvel essai toutes les 30 s.")
    }

    private fun renderUpdate() {
        val r = release
        val installed = tr("Version installée : %s", updater.installedVersion)
        updText.setTextColor(if (upd == Upd.ERROR) Ui.WARN else if (upd == Upd.AVAILABLE) Ui.TEXT else Ui.TEXT2)
        updText.text = when (upd) {
            Upd.IDLE -> installed + "\n" + tr("Les nouvelles versions sont publiées sur GitHub.")
            Upd.CHECKING -> installed + "\n" + tr("Recherche sur GitHub…")
            Upd.UP_TO_DATE -> installed + "\n" + tr("Toque est à jour.")
            Upd.AVAILABLE -> installed + "\n" + tr("Nouvelle version disponible : %s", r?.version) +
                UpdateFlow.notes(r).let { if (it.isEmpty()) "" else "\n\n" + it }
            Upd.ERROR -> installed + "\n" + updMessage
        }
        // Une version à installer : ses notes prennent la largeur, les boutons dessous. Sinon le bouton à droite du texte.
        val stacked = upd == Upd.AVAILABLE
        updBox.removeAllViews()
        updBox.orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        updBox.gravity = if (stacked) Gravity.START else Gravity.CENTER_VERTICAL
        if (stacked) {
            updBox.addView(updText, Ui.lp())
            updBox.addView(updButtons, Ui.lp(Ui.WRAP, Ui.WRAP, t = 12))
        } else {
            updBox.addView(updText, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(16) })
            updBox.addView(updButtons, Ui.lp(Ui.WRAP, Ui.WRAP))
        }
        updButtons.removeAllViews()
        when (upd) {
            Upd.IDLE, Upd.UP_TO_DATE, Upd.ERROR ->
                updButtons.addView(Ui.button(c, tr("Rechercher une mise à jour"), Ui.Style.PRIMARY, Icon.Kind.SYNC, height = 52, textSize = 18f) { checkUpdate() })
            Upd.AVAILABLE -> {
                updButtons.addView(Ui.button(c, tr("Installer la version %s", r?.version), Ui.Style.PRIMARY, Icon.Kind.CHECK, height = 58) { installUpdate() },
                    Ui.lp(Ui.WRAP, Ui.WRAP, r = 10))
                updButtons.addView(Ui.button(c, tr("Plus tard"), Ui.Style.GHOST, height = 58) { upd = Upd.IDLE; renderUpdate() })
            }
            Upd.CHECKING -> {}
        }
    }

    private fun checkUpdate() {
        if (upd == Upd.CHECKING) return
        upd = Upd.CHECKING
        renderUpdate()
        tasks.launch(
            name = "maj-verif",
            work = {
                try {
                    Result.success(updater.latest())
                } catch (e: Updater.Failure) {
                    Result.failure(e)
                } catch (e: Exception) {
                    a.app.log.crash("maj", e)
                    Result.failure(e)
                }
            },
            onUi = { result ->
                result.fold(
                    onSuccess = { r ->
                        release = r
                        val newer = updater.isNewer(r)
                        a.updates.known(r, newer)
                        upd = if (newer) Upd.AVAILABLE else Upd.UP_TO_DATE
                        renderUpdate()
                        if (upd == Upd.AVAILABLE) installUpdate()
                    },
                    onFailure = { e ->
                        upd = Upd.ERROR
                        updMessage = if (e is Updater.Failure) e.message ?: tr("Erreur")
                        else tr("Erreur inattendue : %s", e.message)
                        renderUpdate()
                    },
                )
            },
        )
    }

    /** Propose l'installation dans une fenêtre (toujours visible, quelle que soit la famille ouverte). */
    private fun installUpdate() {
        val r = release ?: return
        UpdateFlow.offer(a, r) { msg -> upd = Upd.ERROR; updMessage = msg; renderUpdate() }
    }
}
