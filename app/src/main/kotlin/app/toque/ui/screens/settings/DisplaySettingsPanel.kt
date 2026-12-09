package app.toque.ui.screens.settings

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.core.i18n.tr
import app.toque.core.qr.QrCode
import app.toque.core.robot.RobotProfiles
import app.toque.ui.AccentWheel
import app.toque.ui.Icon
import app.toque.ui.QrView
import app.toque.ui.Sounds
import app.toque.ui.Ui
import app.toque.ui.screens.AccentWheelScreen
import app.toque.ui.screens.KnobLightScreen
import app.toque.ui.screens.KnobScreen
import app.toque.ui.screens.StandbyScreen

/**
 * Panneau des réglages d'écran, de molette/sons et de soutien (« Écran », « Molette et sons », « Soutien »).
 */
internal class DisplaySettingsPanel(private val ui: SettingsUi) {
    private val a = ui.a
    private val c = ui.c
    private lateinit var standbyText: TextView
    /** Code QR de la page « Soutien » : calculé à la première ouverture de la famille seulement. */
    private lateinit var supportQr: QrView

    fun buildScreen(p: LinearLayout) {
        ui.group(p, tr("Démarrage"))
        p.addView(ui.toggle(tr("Ouvrir sur la cuisson manuelle"), a.prefs.startManual) { a.prefs.startManual = it }, Ui.lp(t = 8))
        p.addView(ui.hint(tr("Au démarrage, Toque ouvre directement la cuisson manuelle, comme l'appli d'origine ; le bouton retour ramène à l'accueil.")),
            Ui.lp(t = 4, b = 8))
        ui.group(p, tr("Apparence"))
        // Persiste des identifiants stables ; les libellés sont traduits dans la langue courante.
        val themes = Ui.themes.map { it.id to it.displayName }
        p.addView(ui.choice(tr("Thème"), ui.dropdown(themes, a.prefs.themeId) { id ->
            a.applyTheme(id)
        }), Ui.lp(t = 8, b = 8))
        ui.line(p)
        // Couleur d'accent : les dix d'origine sur une ligne ; toute autre couleur par la roue. Une couleur
        // prise sur la roue est montrée cochée, devant le bouton.
        val colour = Ui.vertical(c)
        colour.addView(Ui.text(c, tr("Couleur"), 18f, Ui.TEXT))
        colour.addView(ui.hint(tr("Couleur des boutons, des icônes et des repères.")), Ui.lp(t = 4))
        val wheel = Ui.horizontal(c)
        if (Ui.ACCENT !in Ui.ACCENTS)
            wheel.addView(swatch(Ui.ACCENT) { openWheel() }, LinearLayout.LayoutParams(Ui.u(52), Ui.u(52)).apply { rightMargin = Ui.u(12) })
        wheel.addView(Ui.button(c, tr("Roue des couleurs"), Ui.Style.SECONDARY, height = 52, textSize = 18f) { openWheel() })
        p.addView(ui.setting(colour, wheel), Ui.lp(t = 8))
        val ten = Ui.horizontal(c)
        for (color in Ui.ACCENTS) ten.addView(swatch(color), LinearLayout.LayoutParams(Ui.u(52), Ui.u(52)).apply { rightMargin = Ui.u(12) })
        p.addView(ten, Ui.lp(t = 10, b = 10))
        p.addView(Ui.button(c, tr("Réinitialiser les couleurs"), Ui.Style.SECONDARY, height = 52, textSize = 18f) {
            a.resetThemeColours()
        }, Ui.lp(t = 4))
        p.addView(ui.hint(tr("Rétablit les couleurs du thème sans modifier la lumière de la molette.")), Ui.lp(t = 4, b = 8))
        // L'image de l'anneau se prépare déjà (une fois par processus) : la roue s'ouvre complète.
        AccentWheel.Ring.get(Ui.u(AccentWheelScreen.RING)) {}

        ui.group(p, tr("Veille"))
        // Le délai au repos, et ce que fait l'écran pendant un programme : sur leur écran.
        p.addView(ui.link(tr("Veille de l'écran")) { a.push(StandbyScreen(a)) })
        standbyText = ui.hint("")
        p.addView(standbyText, Ui.lp(b = 8))
        refreshStandby()
        // Extinction totale (#74) : la base du Connect sait couper ses relais, pas celle du Smart. Ici plutôt que sur
        // l'écran Veille de l'écran, qui tient en entier sur l'écran du robot.
        if (RobotProfiles.active === RobotProfiles.MC_CONNECT) {
            ui.line(p)
            p.addView(ui.toggle(tr("Extinction totale"), a.prefs.deepSleep) { a.prefs.deepSleep = it }, Ui.lp(t = 8))
            p.addView(ui.hint(tr("Au repos, la mise en veille éteint aussi la base moteur et tout l'écran. Un appui sur l'écran ou la molette réveille tout ; rien ne peut démarrer avant, pas même depuis un téléphone.")),
                Ui.lp(t = 4, b = 8))
        }
    }

    /**
     * Ce qui est réglé pour la veille, sous son lien, dans les mots de son écran et une situation par ligne :
     * « Au repos : après 10 min », « Pendant un programme : jamais ». Pendant un programme, la mise en veille si
     * elle est réglée, sinon la luminosité qui baisse.
     */
    fun refreshStandby() {
        val p = a.prefs
        fun after(minutes: Int) = if (minutes <= 0) tr("jamais") else tr("après %d min", minutes)
        val job = if (p.jobStandbyMinutes <= 0 && p.jobDimMinutes > 0) tr("luminosité réduite") else after(p.jobStandbyMinutes)
        standbyText.text = listOf(tr("Au repos : %s", after(p.standbyMinutes)), tr("Pendant un programme : %s", job)).joinToString("\n")
    }

    fun buildKnobAndSounds(p: LinearLayout) {
        ui.group(p, tr("Molette"))
        // L'anneau lumineux : code couleur, luminosité et couleurs, sur leur écran.
        p.addView(ui.link(tr("Lumière de la molette")) { a.push(KnobLightScreen(a)) })
        ui.line(p)
        // Les touches que la molette envoie : à côté de ses autres réglages (c'était dans « Avancé »).
        p.addView(ui.link(tr("Bouton rotatif")) { a.push(KnobScreen(a)) })
        ui.line(p)
        // Pas de la durée en cuisson manuelle, à chaque cran de la molette ou appui sur + / −.
        val durationSteps = listOf(
            "toque" to tr("Toque : 5 s, 30 s, 1 min"),
            "original" to tr("D'origine : 1 s, 10 s, 30 s, 1 min"),
            "fine" to tr("Fin : 1 s, 30 s, 1 min"),
        )
        p.addView(ui.choice(tr("Pas de la durée"), ui.dropdown(durationSteps, a.prefs.durationSteps) { a.prefs.durationSteps = it }), Ui.lp(t = 8))
        p.addView(ui.hint(tr("Toque : 5 s jusqu'à 1 min, 30 s jusqu'à 10 min, puis 1 min. D'origine, comme le robot d'usine : 1 s jusqu'à 1 min, 10 s jusqu'à 5 min, 30 s jusqu'à 20 min, puis 1 min. Fin : 1 s jusqu'à 1 min, puis comme Toque. Durée minimale : 5 s.")),
            Ui.lp(t = 4, b = 8))

        ui.group(p, tr("Sons"))
        p.addView(ui.toggle(tr("Activer les sons"), a.prefs.sound) { a.prefs.sound = it }, Ui.lp(t = 8, b = 8))
        ui.line(p)
        p.addView(ui.choice(tr("Son quand la quantité à peser est atteinte"), ui.dropdown(Sounds.WEIGH_SOUNDS.map { it.first to tr(it.second) }, a.prefs.weighSound) { k ->
            a.prefs.weighSound = k
            Sounds.weighReached(k)
        }), Ui.lp(t = 8, b = 8))
    }

    /**
     * Famille « Soutien » : de quoi offrir un café au projet. Un code QR à scanner avec son téléphone
     * (le robot n'a pas de navigateur) et l'adresse écrite en clair. Rien n'est envoyé ni ouvert depuis le
     * robot ; le code n'est calculé qu'à la première ouverture de la famille (voir [ensureSupportQr]).
     */
    fun buildSupport(p: LinearLayout) {
        ui.group(p, tr("Soutenir Toque"))
        p.addView(ui.hint(tr("Toque est gratuit et sans publicité. Si l'appli vous rend service, vous pouvez soutenir son développement en offrant un café : scannez le code avec l'appareil photo de votre téléphone.")),
            Ui.lp(t = 6, b = 14))
        val row = Ui.horizontal(c, Gravity.CENTER_VERTICAL)
        supportQr = QrView(c)
        row.addView(supportQr, LinearLayout.LayoutParams(Ui.u(SUPPORT_QR), Ui.u(SUPPORT_QR)).apply { rightMargin = Ui.u(24) })
        val col = Ui.vertical(c)
        col.addView(Icon(c, Icon.Kind.COFFEE, Ui.ACCENT_INK), LinearLayout.LayoutParams(Ui.u(44), Ui.u(44)))
        col.addView(Ui.text(c, tr("Offrir un café"), 20f, Ui.TEXT, Ui.MEDIUM), Ui.lp(t = 10))
        col.addView(Ui.text(c, DONATE_URL.removePrefix("https://"), 17f, Ui.TEXT2), Ui.lp(t = 4))
        col.addView(Ui.text(c, tr("Merci pour votre soutien !"), 16f, Ui.TEXT2).apply { setLineSpacing(0f, 1.15f) }, Ui.lp(t = 14))
        row.addView(col, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        p.addView(row, Ui.lp(b = 12))
    }

    fun ensureSupportQr() {
        if (supportQr.code == null) {
            supportQr.code = try { QrCode.encode(DONATE_URL) } catch (_: Throwable) { null }
        }
    }

    private fun openWheel() = a.push(AccentWheelScreen(a))

    /** Pastille de couleur : un disque, entouré et coché quand c'est la couleur en cours. */
    private fun swatch(color: Int, onPick: (() -> Unit)? = null): View {
        val box = FrameLayout(c)
        val selected = color == Ui.ACCENT
        val dot = FrameLayout(c).apply {
            background = Ui.pressable(Ui.round(color, 26f, if (selected) Ui.TEXT else 0, if (selected) 3f else 0f), 26f)
            if (selected) addView(Icon(c, Icon.Kind.CHECK, Ui.ON_ACCENT), Ui.flp(Ui.u(24), Ui.u(24), Gravity.CENTER))
            isClickable = true
            setOnClickListener { if (onPick != null) onPick() else if (!selected) a.applyAccent(color) }
        }
        box.addView(dot, Ui.flp(Ui.u(52), Ui.u(52), Gravity.CENTER))
        return box
    }

    companion object {
        /** Page « Soutien » : la page Buy Me a Coffee du projet et le côté de son code QR. */
        private const val DONATE_URL = "https://buymeacoffee.com/toqueapp"
        private const val SUPPORT_QR = 220
    }
}
