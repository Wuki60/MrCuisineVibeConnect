package app.toque.ui.screens.settings

import android.content.Intent
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.toque.Prefs
import app.toque.adb.AdbWifi
import app.toque.adb.AdbWifiJob
import app.toque.core.i18n.tr
import app.toque.core.machine.RootShell
import app.toque.recipes.LidlSync
import app.toque.ui.Icon
import app.toque.ui.Ui
import app.toque.ui.UiTasks
import app.toque.ui.screens.AdbWifiScreen
import app.toque.ui.screens.DiagnosticsScreen
import app.toque.ui.screens.LogScreen

/**
 * Panneau « Avancé » : choix du robot, mode de pilotage (Démo, Jumeau PC, Machine réelle),
 * outils système (diagnostic, journal, Paramètres Android, Magisk, ADB par Wi-Fi, retour d'origine)
 * et mentions de version.
 */
internal class AdvancedSettingsPanel(
    private val ui: SettingsUi,
    private val tasks: UiTasks.Scope,
    private val pane: () -> ScrollView,
) {
    private val a = ui.a
    private val c = ui.c

    private lateinit var robotText: TextView
    private lateinit var modeRow: LinearLayout
    private lateinit var twinBox: LinearLayout
    private lateinit var applyRow: LinearLayout
    private lateinit var host: EditText
    private lateinit var port: EditText
    private lateinit var linkText: TextView
    /** Point sur « Avancé » et phrase au-dessus de « Machine » : tant que Toque ne pilote pas le vrai moteur. */
    private var modeDot: View? = null
    /** Point vert sur la case « ADB par Wi-Fi » quand il est ouvert. */
    private lateinit var adbDot: View
    private lateinit var modeText: TextView
    private var mode = a.prefs.mode
    private val followAdb: () -> Unit = { renderAdbDot() }

    /** Crée le point d'état attaché à l'entrée « Avancé » du menu de gauche. */
    fun createMenuDot(): View = View(c).apply {
        background = Ui.round(Ui.ACCENT_INK, 5f)
        modeDot = this
    }

    /** Ce qu'on règle à l'installation ou pour un dépannage. */
    fun build(p: LinearLayout) {
        // Robot (fiche : protocole, programmes, recettes montrées), choisi au premier démarrage.
        val robot = Ui.vertical(c)
        robot.addView(Ui.text(c, tr("Robot"), 18f, Ui.TEXT))
        robotText = ui.hint("")
        robot.addView(robotText, Ui.lp(t = 4))
        p.addView(ui.setting(robot, Ui.button(c, tr("Changer de robot"), Ui.Style.SECONDARY, height = 52, textSize = 18f) { a.askRobot() }), Ui.lp(t = 10, b = 8))
        renderRobot()
        ui.line(p)

        // Machine : la base simulée, le jumeau sur un PC, ou le vrai moteur. Rien ne change avant « Appliquer ».
        modeText = ui.hint("").apply { setTextColor(Ui.ACCENT_INK) }
        p.addView(modeText, Ui.lp(t = 8))
        modeRow = Ui.horizontal(c)
        p.addView(ui.setting(Ui.text(c, tr("Machine"), 18f, Ui.TEXT), modeRow), Ui.lp(t = 4))
        twinBox = Ui.horizontal(c)
        host = Ui.field(c, a.prefs.twinHost, tr("Hôte")).apply {
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NEXT
            setOnFocusChangeListener { _, has -> if (has && a.keyboardHeight > 0) Ui.revealInScroll(pane(), twinBox, applyRow, 10) }
        }
        port = Ui.field(c, a.prefs.twinPort.toString(), "Port", inputType = InputType.TYPE_CLASS_NUMBER).apply {
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { _, _, _ -> a.hideKeyboard(); true }
            setOnFocusChangeListener { _, has -> if (has && a.keyboardHeight > 0) Ui.revealInScroll(pane(), twinBox, applyRow, 10) }
        }
        twinBox.addView(host, LinearLayout.LayoutParams(0, Ui.u(52), 1f).apply { rightMargin = Ui.u(10) })
        twinBox.addView(port, LinearLayout.LayoutParams(Ui.u(120), Ui.u(52)))
        p.addView(twinBox, Ui.lp(t = 8))
        linkText = ui.hint("")
        applyRow = ui.setting(linkText, Ui.button(c, tr("Appliquer"), Ui.Style.PRIMARY, Icon.Kind.CHECK, height = 52, textSize = 18f) { applyMode() })
        p.addView(applyRow, Ui.lp(t = 8, b = 8))
        renderModes()
        ui.line(p)

        // Les outils, deux par ligne (une ligne incomplète laisse son dernier prendre toute la largeur).
        val adb = tr("ADB par Wi-Fi")
        val tools = listOf<Pair<String, () -> Unit>>(
            tr("Diagnostic de la base moteur") to { a.push(DiagnosticsScreen(a)) },
            tr("Journal") to { a.push(LogScreen(a)) },
            tr("Paramètres Android") to { a.openAndroidSettings() },
            // Régler Magisk (ses notifications pendant la cuisine, par exemple) sans PC ; un nom propre, pas traduit.
            "Magisk" to { a.openMagisk() },
            // ADB par Wi-Fi (#63) : à côté de la dernière case, la page ne grandit pas.
            adb to { a.push(AdbWifiScreen(a)) },
            tr("Revenir à l'appli d'origine") to { restoreVendor() },
        )
        for (pair in tools.chunked(2)) {
            val two = Ui.horizontal(c)
            for ((i, tool) in pair.withIndex()) {
                val t = ui.tile(tool.first, tool.second)
                if (tool.first == adb) {
                    // Un point tant qu'ADB par Wi-Fi est ouvert, d'après le dernier état lu (aucune commande root ici).
                    adbDot = View(c).apply { background = Ui.round(Ui.OK, 5f); contentDescription = tr("Activé") }
                    t.addView(adbDot, t.childCount - 1, LinearLayout.LayoutParams(Ui.u(10), Ui.u(10)).apply { rightMargin = Ui.u(10) })
                }
                two.addView(t, LinearLayout.LayoutParams(0, Ui.u(52), 1f).apply { if (i == 0 && pair.size > 1) rightMargin = Ui.u(8) })
            }
            p.addView(two, Ui.lp(t = 8))
        }
        renderAdbDot()
        p.addView(Ui.spacer(c, h = 8))
        ui.line(p)

        val version = try { a.packageManager.getPackageInfo(a.packageName, 0).versionName } catch (_: Exception) { "?" }
        p.addView(ui.hint(tr("Toque %s · protocole d'après le Monsieur Cuisine Developer SDK (licence MIT). " +
            "Projet indépendant, non affilié à Lidl ni à SilverCrest.", version)), Ui.lp(t = 10))
        a.prefs.robot.let { r -> r.credit?.let { who ->
            p.addView(ui.hint(tr("%s : protocole d'après %s (licence MIT).", r.displayName, who)), Ui.lp(t = 4))
        } }
    }

    fun onShow() {
        mode = a.prefs.mode
        renderModes()
        renderMode()
        renderRobot()
        renderAdbDot()
        AdbWifiJob.onChange = followAdb
    }

    fun onHide() {
        if (AdbWifiJob.onChange === followAdb) AdbWifiJob.onChange = null
    }

    fun onKeyboard(visible: Boolean) {
        if (visible && (host.hasFocus() || port.hasFocus())) Ui.revealInScroll(pane(), twinBox, applyRow, 10)
    }

    fun renderRobot() {
        val p = a.prefs.robot
        robotText.text = if (!a.prefs.robotConfirmed) tr("Pas encore choisi : la liaison avec la base reste fermée en « Machine réelle ».")
            else p.displayName + " (" + p.models.joinToString(", ") + ")" + if (p.tested) "" else
                "\n" + tr("En test : le projet ne l'a pas essayé lui-même, vos retours sont attendus sur GitHub.")
    }

    /** Tant que le mode appliqué n'est pas la machine réelle : un point sur « Avancé », une phrase au-dessus de « Machine ». */
    fun renderMode() {
        val m = a.prefs.mode
        val real = m == Prefs.Mode.HARDWARE
        val text = tr("Mode %s : le moteur du robot n'est pas piloté.", m.label)
        modeDot?.let { dot ->
            dot.visibility = if (real) View.GONE else View.VISIBLE
            dot.contentDescription = if (real) null else text
        }
        modeText.visibility = if (real) View.GONE else View.VISIBLE
        modeText.text = text
    }

    /** Le point de la case « ADB par Wi-Fi » : le dernier état lu par son écran, sans commande root. */
    private fun renderAdbDot() {
        adbDot.background = Ui.round(Ui.OK, 5f)
        adbDot.visibility = if (AdbWifi.active) View.VISIBLE else View.GONE
    }

    private fun renderModes() {
        modeRow.removeAllViews()
        for (m in Prefs.Mode.values()) {
            modeRow.addView(Ui.toggleChip(c, when (m) {
                Prefs.Mode.DEMO -> tr("Démo")
                Prefs.Mode.TWIN -> tr("Jumeau (PC)")
                Prefs.Mode.HARDWARE -> tr("Machine réelle")
            }, mode == m) { mode = m; renderModes() }, Ui.lp(Ui.WRAP, Ui.WRAP, l = 8))
        }
        twinBox.visibility = if (mode == Prefs.Mode.TWIN) View.VISIBLE else View.GONE
        linkText.text = when (mode) {
            Prefs.Mode.DEMO -> tr("Base moteur simulée : pour essayer l'appli sur n'importe quel appareil Android.")
            Prefs.Mode.TWIN -> tr("Jumeau numérique du SDK lancé sur un PC (tools/twin.py). Avec « adb reverse tcp:8765 tcp:8765 », gardez 127.0.0.1.")
            Prefs.Mode.HARDWARE -> tr("Pilote le vrai moteur par le port série. Exige le root. L'appli d'origine est coupée du moteur (réversible).")
        }
    }

    private fun applyMode() {
        a.hideKeyboard()
        if (a.snapshot.busy) {
            a.toast(tr("Arrêtez d'abord le programme en cours"), Ui.WARN)
            return
        }
        if (mode == Prefs.Mode.HARDWARE && !a.prefs.robotConfirmed) {
            // Jamais de trame vers la base sans savoir quel robot c'est.
            a.toast(tr("Choisissez d'abord votre robot"), Ui.WARN)
            a.askRobot()
            return
        }
        if (mode == Prefs.Mode.HARDWARE && a.prefs.mode != Prefs.Mode.HARDWARE) {
            a.confirm(
                tr("Piloter la vraie machine"),
                tr("Toque va prendre le contrôle du moteur et de la chauffe à la place de l'appli d'origine.\n\n" +
                    "Premier essai : bol vide, couvercle fermé, à portée de l'interrupteur principal. " +
                    "Si quoi que ce soit semble anormal, coupez l'interrupteur."),
                tr("Continuer"), danger = true,
            ) { prepareHardware() }
            return
        }
        save()
    }

    private fun save() {
        a.prefs.mode = mode
        a.prefs.bootLaunch = true
        a.prefs.twinHost = host.text.toString().trim().ifEmpty { "127.0.0.1" }
        a.prefs.twinPort = port.text.toString().trim().toIntOrNull() ?: 8765
        a.machine.reconfigure { v -> if (v.ok) a.toast(tr("Mode : %s", mode.label), Ui.OK) else a.refusal(v) }
        a.refreshTitle()
        renderMode()
    }

    private fun prepareHardware() {
        a.toast(tr("Vérifications…"))
        tasks.launch(
            name = "verif-machine",
            work = {
                val problems = ArrayList<String>()
                if (!RootShell.available()) problems += tr("accès root refusé")
                val sync = LidlSync(a, a.prefs, a.app.recipes, a.app.log)
                if (problems.isEmpty() && sync.installed()) {
                    if (sync.components().hardwareService != null && !sync.setVendorHardware(false))
                        problems += tr("impossible de couper l'appli d'origine du moteur")
                    sync.forceStop()
                }
                problems
            },
            onUi = { problems ->
                if (problems.isNotEmpty()) {
                    a.confirm(tr("Machine réelle indisponible"), problems.joinToString("\n") { "• $it" }, "OK", tr("Fermer")) {}
                } else save()
            },
        )
    }

    private fun restoreVendor() {
        a.confirm(
            tr("Revenir à l'appli d'origine"),
            tr("Toque libère le moteur, rend l'accès à l'appli Monsieur Cuisine d'origine et passe en mode Démo. " +
                "Toque ne s'ouvrira plus au démarrage du robot."),
            tr("Revenir"),
        ) {
            a.prefs.mode = Prefs.Mode.DEMO
            a.prefs.bootLaunch = false
            mode = Prefs.Mode.DEMO
            renderModes()
            renderMode()
            a.machine.reconfigure {
                a.tasks.launch(
                    name = "retour-origine",
                    work = {
                        val sync = LidlSync(a, a.prefs, a.app.recipes, a.app.log)
                        sync.setVendorHardware(true)
                        sync.components().launch
                    },
                    onUi = { launch ->
                        if (launch != null) a.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        else a.toast(tr("Appli d'origine introuvable"), Ui.WARN)
                    },
                )
            }
        }
    }
}
