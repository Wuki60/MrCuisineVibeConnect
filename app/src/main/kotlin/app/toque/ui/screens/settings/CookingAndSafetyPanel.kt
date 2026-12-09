package app.toque.ui.screens.settings

import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.Prefs
import app.toque.core.i18n.tr
import app.toque.core.machine.Snapshot
import app.toque.core.robot.Feature
import app.toque.ui.Ui
import app.toque.ui.screens.ProgramsScreen

/**
 * Panneaux « Cuisson et balance » et « Sécurité » : options de recette guidée, tare du bol vide,
 * ordre et affichage des programmes, et capteurs de sécurité.
 */
internal class CookingAndSafetyPanel(private val ui: SettingsUi) {
    private val a = ui.a
    private val c = ui.c
    private lateinit var bowlText: TextView
    private lateinit var invertHint: TextView

    fun buildCooking(p: LinearLayout) {
        ui.group(p, tr("Pendant une recette"))
        p.addView(ui.toggle(tr("Enchaîner les étapes machine des recettes"), a.prefs.chainSteps) { a.prefs.chainSteps = it }, Ui.lp(t = 8))
        p.addView(ui.hint(tr("Les réglages qui se suivent sans geste à faire entre eux partent ensemble d'un seul appui sur Lancer : la lame passe directement à la vitesse et à la température suivantes.")),
            Ui.lp(t = 4, b = 8))
        ui.line(p)
        p.addView(ui.toggle(tr("Tare automatique aux étapes de pesée des recettes"), a.prefs.autoTareSteps) { a.prefs.autoTareSteps = it }, Ui.lp(t = 8))
        p.addView(ui.hint(tr("En passant à une étape « Pesez… », la balance repart de zéro : seul ce que vous ajoutez est compté. Jamais pendant un programme.")),
            Ui.lp(t = 4, b = 8))
        // Vapeur : seulement sur un robot qui mesure la température du bol (le Smart garde son propre programme).
        if (a.prefs.robot.capabilities.measuresTemperature) {
            ui.line(p)
            p.addView(ui.toggle(tr("Préchauffer avant la cuisson vapeur (jusqu'à l'ébullition, 10 min au plus)"), a.prefs.steamPreheat) {
                a.prefs.steamPreheat = it
            }, Ui.lp(t = 8))
            p.addView(ui.hint(tr("Comme l'appli d'origine, le temps de cuisson vapeur ne commence qu'une fois l'eau à ébullition : les durées des recettes sont écrites pour cela. Le préchauffage peut être passé pendant qu'il chauffe.")),
                Ui.lp(t = 4, b = 8))
        }

        // Balance (0.8.2) : zéro au retour du bol vide.
        ui.group(p, tr("Balance"))
        p.addView(ui.toggle(tr("Remettre la balance à zéro quand le bol vide est replacé"), a.prefs.bowlAutoZero) { on ->
            a.prefs.bowlAutoZero = on
            a.machine.reconfigure { a.refusal(it) }
        }, Ui.lp(t = 8))
        p.addView(ui.hint(tr("Toque compare la masse posée au bol vide mémorisé : un bol replacé avec du contenu n'est jamais remis à zéro.")), Ui.lp(t = 4))
        // Le bol vide mémorisé et, à sa droite, le bouton pour l'oublier : montré seulement s'il y en a un.
        val bowlState = ui.hint("")
        var forget: View? = null
        fun showBowl() {
            val g = a.prefs.emptyBowlG
            bowlState.text = Ui.guillemets(if (g > 0) tr("Bol vide mémorisé : %d g.", g)
                else tr("Bol vide pas encore mémorisé : retirez le bol, replacez-le vide (avec son couvercle si vous cuisinez avec), puis appuyez sur Tare."))
            forget?.visibility = if (g > 0) View.VISIBLE else View.GONE
        }
        val button = Ui.button(c, tr("Oublier le bol vide mémorisé"), Ui.Style.SECONDARY, height = 52, textSize = 18f) {
            a.prefs.emptyBowlG = 0
            a.machine.forgetEmptyBowl()
            showBowl()
        }
        forget = button
        showBowl()
        val bowl = Ui.horizontal(c)
        bowl.addView(bowlState, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        bowl.addView(button, Ui.lp(Ui.WRAP, Ui.WRAP, l = 16))
        p.addView(bowl, Ui.lp(t = 2, b = 8))

        // Programmes affichés (#130) et leur ordre : au moins un reste visible, ▲ ▼ déplacent d'un cran.
        ui.line(p)
        // Le titre du groupe et, à sa droite, le bouton d'ordre d'origine (montré seulement si l'ordre a changé).
        val title = ui.groupTitle(tr("Programmes"))
        val list = Ui.vertical(c)
        val reset = Ui.button(c, tr("Ordre par défaut"), Ui.Style.SECONDARY, height = 40, textSize = 16f) {
            a.prefs.programOrder = emptyList()
            renderPrograms(list, it, null)
        }
        // Titre et sous-titre à gauche, le bouton centré sur les deux.
        val texts = Ui.vertical(c)
        texts.addView(title, Ui.lp())
        texts.addView(ui.hint(tr("Programmes affichés sur l'écran Programmes :")), Ui.lp(t = 4))
        val head = Ui.horizontal(c)
        head.addView(texts, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        head.addView(reset, Ui.lp(Ui.WRAP, Ui.WRAP))
        p.addView(head, Ui.lp(t = 14, b = 4))
        // La liste déborde de la marge de la page (24 de chaque côté) pour que le clignotement aille de bord à bord.
        p.clipChildren = false
        list.clipChildren = false
        p.addView(list, Ui.lp(l = -24, r = -24))
        renderPrograms(list, reset, null)

        // Cuisson manuelle : remettre le réglage d'ouverture après une cuisson.
        ui.group(p, tr("Cuisson manuelle"))
        p.addView(ui.toggle(tr("Réinitialiser après cuisson manuelle"), a.prefs.resetManualAfterCook) { a.prefs.resetManualAfterCook = it }, Ui.lp(t = 8))
        p.addView(ui.hint(tr("Après une cuisson manuelle, le bouton OK remet la durée, la température et la vitesse à leur réglage d'ouverture.")), Ui.lp(t = 4, b = 8))
    }

    /** Les lignes de la liste des programmes : ▲ ▼, le nom, l'interrupteur « affiché ». [moved] : la ligne à mettre en évidence. */
    private fun renderPrograms(list: LinearLayout, reset: View, moved: Feature?) {
        val features = ProgramsScreen.features(a.prefs.programOrder)
        list.removeAllViews()
        reset.visibility = if (features == ProgramsScreen.features()) View.GONE else View.VISIBLE
        fun move(f: Feature, by: Int) {
            val order = features.toMutableList()
            val i = order.indexOf(f)
            val j = i + by
            if (j !in order.indices) return
            order[i] = order[j]
            order[j] = f
            a.prefs.programOrder = order.map { it.name }
            renderPrograms(list, reset, f)
        }
        for ((i, f) in features.withIndex()) {
            val hidden = f.name in a.prefs.hiddenPrograms
            // Zone tactile sur toute la hauteur de la ligne ; le rond (38) y est centré, à 8 des deux côtés.
            fun arrow(symbol: String, up: Boolean, enabled: Boolean): View =
                FrameLayout(c).apply {
                    val disc = FrameLayout(c).apply {
                        addView(Ui.text(c, symbol, 16f, Ui.TEXT), Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.CENTER))
                        background = Ui.pressable(Ui.round(Ui.SURFACE3, 19f), 19f)
                        isDuplicateParentStateEnabled = true
                    }
                    addView(disc, Ui.flp(Ui.u(38), Ui.u(38), Gravity.CENTER))
                    isClickable = true
                    isFocusable = true
                    contentDescription = if (up) tr("Monter %s", f.label) else tr("Descendre %s", f.label)
                    setOnClickListener { move(f, if (up) -1 else 1) }
                    Ui.setButtonEnabled(this, enabled)
                }
            val row = ui.toggle(f.label, !hidden) { on ->
                val set = a.prefs.hiddenPrograms.toMutableSet()
                if (on) set.remove(f.name) else set.add(f.name)
                if (features.all { it.name in set }) {
                    a.toast(tr("Gardez au moins un programme affiché"), Ui.WARN)
                    // Remet l'interrupteur sur « affiché » : rien n'a été enregistré.
                } else {
                    a.prefs.hiddenPrograms = set
                }
                renderPrograms(list, reset, null)
            }
            row.setPadding(Ui.u(24), 0, Ui.u(24), 0)
            Ui.switchLabel(row).alpha = if (hidden) 0.55f else 1f
            // Nom, 32, ▲, 0, ▼, 24, interrupteur (zones tactiles : rond de 38 + 8 de chaque côté).
            val zone = Ui.u(38 + 16)
            row.addView(arrow("\u25B2", true, i > 0), 1, Ui.lp(zone, Ui.MATCH, l = 32))
            row.addView(arrow("\u25BC", false, i < features.size - 1), 2, Ui.lp(zone, Ui.MATCH))
            (Ui.switchControl(row).layoutParams as LinearLayout.LayoutParams).leftMargin = Ui.u(24)
            if (f == moved) {
                // Un clignotement de la couleur de l'appli, très transparent.
                row.background = ColorDrawable(Ui.ACCENT_DIM)
                row.postDelayed({ row.background = null }, 300)
                row.post { row.requestRectangleOnScreen(Rect(0, -Ui.u(8), row.width, row.height + Ui.u(8)), false) }
            }
            list.addView(row, Ui.lp(t = 6))
        }
    }

    fun buildSafety(p: LinearLayout) {
        p.addView(ui.toggle(tr("Exiger la détection du bol"), a.prefs.requireBowl) { on ->
            a.prefs.requireBowl = on
            a.machine.reconfigure { a.refusal(it) }
        }, Ui.lp(t = 10))
        bowlText = ui.hint("")
        p.addView(bowlText, Ui.lp(t = 4, b = 8))
        ui.line(p)
        p.addView(ui.toggle(tr("Inverser le capteur du bol"), a.prefs.invertBowl) { on ->
            a.prefs.invertBowl = on
            a.machine.reconfigure { a.refusal(it) }
            showInvertHint(a.snapshot)
        }, Ui.lp(t = 8))
        p.addView(ui.hint(tr("À activer si le capteur indique « bol détecté » quand le bol est retiré, et l'inverse quand il est en place.")),
            Ui.lp(t = 4))
        // Affiché seulement quand le réglage contredit ce que le robot montre (voir onSnapshot).
        invertHint = ui.hint("").apply { setTextColor(Ui.WARN); visibility = View.GONE }
        p.addView(invertHint, Ui.lp(t = 6))
        p.addView(Ui.spacer(c, h = 8))
        ui.line(p)
        p.addView(ui.toggle(tr("Montée progressive de la vitesse si le contenu est chaud"), a.prefs.hotRamp) { on ->
            a.prefs.hotRamp = on
            a.machine.reconfigure { a.refusal(it) }
        }, Ui.lp(t = 8))
        p.addView(ui.hint(tr("À partir de 60 °C, la lame atteint sa vitesse en 2 à 3 secondes pour éviter les projections. À froid, elle y va directement.")),
            Ui.lp(t = 4, b = 8))
    }

    fun onSnapshot(s: Snapshot) {
        Ui.setText(bowlText, if (s.hasSample) tr("Capteur du bol en ce moment : %s. Vérifiez qu'il change quand vous retirez le bol avant d'activer cette option.",
            if (s.bowlDetected) tr("bol détecté") else tr("bol NON détecté")) else tr("Base non connectée"))
        showInvertHint(s)
    }

    /**
     * Le sens du capteur a été constaté couvercle fermé (le bol y est forcément) : signale un réglage
     * contraire. Seulement avec la vraie base : le réglage est fait pour elle, pas pour la démo.
     */
    private fun showInvertHint(s: Snapshot) {
        val wrong = a.prefs.mode == Prefs.Mode.HARDWARE && s.bowlSenseKnown && s.bowlSenseInverted != a.prefs.invertBowl
        invertHint.visibility = if (wrong) View.VISIBLE else View.GONE
        if (wrong) invertHint.text =
            if (s.bowlSenseInverted) tr("Sur ce robot, le capteur du bol se lit à l'envers : activez « Inverser le capteur du bol ».")
            else tr("Sur ce robot, le capteur du bol se lit à l'endroit : désactivez « Inverser le capteur du bol ».")
    }
}
