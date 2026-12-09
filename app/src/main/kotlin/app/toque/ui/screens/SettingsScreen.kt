package app.toque.ui.screens

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.toque.core.i18n.tr
import app.toque.core.machine.Snapshot
import app.toque.ui.Icon
import app.toque.ui.MainActivity
import app.toque.ui.Screen
import app.toque.ui.Ui
import app.toque.ui.screens.settings.AdvancedSettingsPanel
import app.toque.ui.screens.settings.ConnectivitySettingsPanel
import app.toque.ui.screens.settings.CookingAndSafetyPanel
import app.toque.ui.screens.settings.DisplaySettingsPanel
import app.toque.ui.screens.settings.RecipesSettingsPanel
import app.toque.ui.screens.settings.SettingsUi

/**
 * Réglages : à gauche les familles, toujours visibles ; à droite la page de la famille ouverte.
 * [startOn] : la famille à ouvrir (sinon la première). Voir [reopened] quand l'interface est refaite.
 */
class SettingsScreen(a: MainActivity, private val startOn: Family? = null) : Screen(a) {
    /** Les familles de réglages, dans l'ordre du menu : le quotidien d'abord, le technique ensuite, le soutien en dernier. */
    enum class Family { SCREEN, KNOB_SOUNDS, RECIPES, COOKING, SAFETY, PHONE, LANGUAGE_TIME, UPDATES, ADVANCED, SUPPORT }

    override val title = tr("Réglages")
    /** La famille ouverte. */
    var family = startOn ?: Family.SCREEN
        private set
    /** La page de droite. Elle ne défile que si la famille ne tient pas à l'écran (autre langue, texte long). */
    lateinit var pane: ScrollView
        private set
    private lateinit var menu: ScrollView
    private class MenuEntry(val row: LinearLayout, val icon: Icon, val label: TextView)
    private val entries = ArrayList<MenuEntry>()
    private val pages = ArrayList<LinearLayout>()

    private val ui = SettingsUi(a) { view }
    private val displayPanel = DisplaySettingsPanel(ui)
    private val recipesPanel = RecipesSettingsPanel(ui)
    private val cookingSafetyPanel = CookingAndSafetyPanel(ui)
    private val connectivityPanel = ConnectivitySettingsPanel(ui, tasks)
    private val advancedPanel = AdvancedSettingsPanel(ui, tasks) { pane }

    /** Désabonnement du suivi des recettes (le nombre s'affiche une fois la base chargée). */
    private var unsubRecipes: (() -> Unit)? = null

    override fun build(): View {
        val root = Ui.horizontal(c, Gravity.TOP)
        root.setPadding(Ui.u(16), 0, Ui.u(16), Ui.u(16))

        // ---- À gauche, les familles. Elles tiennent toutes à l'écran ; la liste ne défile que si la
        // barre de cuisson prend de la place en bas.
        val list = Ui.vertical(c)
        val families = Family.values()
        for (f in families) list.addView(entry(f), Ui.lp(Ui.MATCH, Ui.u(ENTRY), b = if (f == families.last()) 0 else ENTRY_GAP))
        menu = Ui.scroll(c, list)
        root.addView(menu, LinearLayout.LayoutParams(Ui.u(256), Ui.MATCH).apply { rightMargin = Ui.u(16) })

        // ---- À droite, une page par famille dans une même carte : seule celle de la famille ouverte se voit.
        val box = Ui.vertical(c)
        box.setPadding(Ui.u(24), Ui.u(6), Ui.u(24), Ui.u(10))
        box.clipToPadding = false
        box.clipChildren = false
        for (f in families) {
            val page = Ui.vertical(c)
            pages += page
            box.addView(page, Ui.lp())
            when (f) {
                Family.SCREEN -> displayPanel.buildScreen(page)
                Family.KNOB_SOUNDS -> displayPanel.buildKnobAndSounds(page)
                Family.RECIPES -> recipesPanel.build(page)
                Family.COOKING -> cookingSafetyPanel.buildCooking(page)
                Family.SAFETY -> cookingSafetyPanel.buildSafety(page)
                Family.PHONE -> connectivityPanel.buildPhone(page)
                Family.LANGUAGE_TIME -> connectivityPanel.buildLanguageAndTime(page)
                Family.UPDATES -> connectivityPanel.buildUpdates(page)
                Family.ADVANCED -> advancedPanel.build(page)
                Family.SUPPORT -> displayPanel.buildSupport(page)
            }
        }
        pane = Ui.scroll(c, box)
        val card = FrameLayout(c)
        card.background = Ui.cardSurface(24f)
        card.clipToOutline = true   // la page défile sous les coins arrondis, sans les dépasser
        card.addView(pane, Ui.flp())
        root.addView(card, LinearLayout.LayoutParams(0, Ui.MATCH, 1f))

        advancedPanel.renderMode()
        open(family)
        return root
    }

    // ------------------------------------------------------------------ le menu

    private fun name(f: Family): String = when (f) {
        Family.SCREEN -> tr("Écran")
        Family.KNOB_SOUNDS -> tr("Molette et sons")
        Family.RECIPES -> tr("Recettes")
        Family.COOKING -> tr("Cuisson et balance")
        Family.SAFETY -> tr("Sécurité")
        Family.PHONE -> tr("Téléphone")
        Family.LANGUAGE_TIME -> tr("Langue et heure")
        Family.UPDATES -> tr("Mises à jour")
        Family.ADVANCED -> tr("Avancé")
        Family.SUPPORT -> tr("Soutien")
    }

    private fun icon(f: Family): Icon.Kind = when (f) {
        Family.SCREEN -> Icon.Kind.SCREEN
        Family.KNOB_SOUNDS -> Icon.Kind.KNOB
        Family.RECIPES -> Icon.Kind.BOOK
        Family.COOKING -> Icon.Kind.POT
        Family.SAFETY -> Icon.Kind.WARNING
        Family.PHONE -> Icon.Kind.PHONE
        Family.LANGUAGE_TIME -> Icon.Kind.GLOBE   // le globe se reconnaît quelle que soit la langue affichée
        Family.UPDATES -> Icon.Kind.DOWNLOAD
        Family.ADVANCED -> Icon.Kind.SETTINGS
        Family.SUPPORT -> Icon.Kind.COFFEE
    }

    /** Une ligne du menu : l'icône de la famille et son nom (rapetissé plutôt que coupé dans une langue aux mots longs). */
    private fun entry(f: Family): LinearLayout {
        val row = Ui.horizontal(c)
        row.setPadding(Ui.u(14), 0, Ui.u(12), 0)
        val ic = Icon(c, icon(f), Ui.TEXT2)
        val lbl = Ui.fitText(c, 18f, 14f, Ui.TEXT, Ui.MEDIUM).apply { text = name(f) }
        row.addView(ic, LinearLayout.LayoutParams(Ui.u(24), Ui.u(24)).apply { rightMargin = Ui.u(12) })
        row.addView(lbl, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        if (f == Family.ADVANCED) {
            row.addView(advancedPanel.createMenuDot(), LinearLayout.LayoutParams(Ui.u(10), Ui.u(10)).apply { leftMargin = Ui.u(8) })
        }
        row.isClickable = true
        row.setOnClickListener { open(f) }
        entries += MenuEntry(row, ic, lbl)
        return row
    }

    /** Ouvre la famille [f]. [atEnd] : sa page est montrée par la fin (on y arrive en remontant à la molette). */
    private fun open(f: Family, atEnd: Boolean = false) {
        ui.dismissOpenList()
        a.hideKeyboard()
        family = f
        last = f
        if (f == Family.SUPPORT) displayPanel.ensureSupportQr()
        if (f == Family.LANGUAGE_TIME) connectivityPanel.onLanguageTimeOpened()
        for (x in Family.values()) {
            val on = x == f
            pages[x.ordinal].visibility = if (on) View.VISIBLE else View.GONE
            val entry = entries[x.ordinal]
            entry.row.background = if (on) Ui.round(Ui.SURFACE3, 16f, Ui.STROKE, 1f) else Ui.pressable(Ui.round(0, 16f), 16f)
            entry.row.isSelected = on
            entry.icon.color = if (on) Ui.ACCENT_INK else Ui.TEXT2
            entry.label.typeface = if (on) Ui.BOLD else Ui.MEDIUM
        }
        pane.scrollTo(0, 0)
        if (atEnd) pane.post { pane.scrollTo(0, pane.getChildAt(0).height) }
        // La ligne de la famille reste visible quand le menu lui-même défile.
        val row = entries[f.ordinal].row
        menu.post {
            if (row.top < menu.scrollY) menu.scrollTo(0, row.top)
            else if (row.bottom > menu.scrollY + menu.height) menu.scrollTo(0, row.bottom - menu.height)
        }
    }

    /**
     * La molette parcourt les réglages comme elle parcourait la page unique : elle fait défiler la page
     * ouverte si elle dépasse de l'écran, puis passe à la famille suivante (ou précédente).
     */
    override fun onKnob(delta: Int): Boolean {
        if (delta == 0) return true
        val dir = if (delta > 0) 1 else -1
        if (pane.canScrollVertically(dir)) {
            pane.smoothScrollTo(0, pane.scrollY + delta * Ui.u(KNOB_STEP))
            return true
        }
        val next = family.ordinal + dir
        if (next in Family.values().indices) open(Family.values()[next], atEnd = dir < 0)
        return true
    }

    override fun onShow() {
        advancedPanel.onShow()
        recipesPanel.onShow()
        // Changement de robot : les recettes sont refiltrées, puis cet écran se met à jour.
        unsubRecipes = a.app.recipes.onChange {
            advancedPanel.renderRobot()
            recipesPanel.onRecipesChanged()
        }
        displayPanel.refreshStandby()
        connectivityPanel.onShow(family == Family.LANGUAGE_TIME)
    }

    override fun onHide() {
        ui.dismissOpenList()
        advancedPanel.onHide()
        recipesPanel.onHide()
        connectivityPanel.onHide()
        unsubRecipes?.invoke()
        unsubRecipes = null
    }

    override fun onKeyboard(visible: Boolean) {
        if (family == Family.ADVANCED) advancedPanel.onKeyboard(visible)
    }

    override fun onSnapshot(s: Snapshot) {
        if (family == Family.SAFETY) cookingSafetyPanel.onSnapshot(s)
    }

    companion object {
        /** La dernière famille ouverte, gardée le temps que l'interface soit refaite. */
        private var last = Family.SCREEN

        /**
         * Les réglages rouverts sur la famille qu'on venait de régler, quand l'interface est refaite par
         * un de ses réglages (thème, couleur, langue, robot). Ouverts depuis l'accueil, ils commencent
         * toujours par la première famille.
         */
        fun reopened(a: MainActivity) = SettingsScreen(a, last)

        internal fun listPlace(anchorTop: Int, anchorBottom: Int, wanted: Int, top: Int, bottom: Int, gap: Int): Pair<Int, Int> =
            SettingsUi.listPlace(anchorTop, anchorBottom, wanted, top, bottom, gap)

        /**
         * Hauteur d'une ligne du menu et espace entre deux lignes, en pixels de référence : les 10 familles
         * tiennent dans la hauteur de l'écran du robot (600 − 68 de barre du haut − 16 de marge = 516 ;
         * 10 × 48 + 9 × 4 = 516).
         */
        private const val ENTRY = 48
        private const val ENTRY_GAP = 4
        /** Défilement d'un cran de molette, en pixels de référence. */
        private const val KNOB_STEP = 120
    }
}
