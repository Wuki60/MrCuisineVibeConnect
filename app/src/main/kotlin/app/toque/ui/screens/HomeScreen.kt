package app.toque.ui.screens

import android.graphics.Outline
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.toque.companion.RobotCompanion
import app.toque.core.companion.WaitingEnd
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.machine.Snapshot
import app.toque.core.recipes.CommunityRecipes
import app.toque.core.recipes.Portions
import app.toque.core.recipes.SearchIndex
import app.toque.core.recipes.UserRecipes
import app.toque.ui.Icon
import app.toque.ui.ImageLoader
import app.toque.ui.KnobFocus
import app.toque.ui.MachineBar
import app.toque.ui.MainActivity
import app.toque.ui.PlanCard
import app.toque.ui.PlanText
import app.toque.ui.Screen
import app.toque.ui.SideRail
import app.toque.ui.TouchWatch
import app.toque.ui.Ui
import app.toque.ui.WallClock
import java.text.SimpleDateFormat
import java.util.Date
import app.toque.core.robot.Feature
import app.toque.core.robot.RobotProfiles

class HomeScreen(a: MainActivity) : Screen(a) {
    // Pas de titre sur l'accueil : la barre du haut ne garde que l'état de la machine et l'heure.
    // Rail layout: the greeting is the bar's title; the day goes beside the time, at the end of the bar.
    override val title: String get() = if (rail) greetingLine else ""
    override val barShowsDate: Boolean get() = rail
    override val railItem get() = SideRail.Item.HOME
    private var greetingLine = ""
    /**
     * The layout this screen was built with. The theme can change while the screen still lives (the
     * activity is recreated just after): it keeps answering with the views it has.
     */
    private val rail = Ui.rail
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var greeting: TextView
    private lateinit var recipesSub: TextView
    private lateinit var favSub: TextView
    private lateinit var settingsSub: TextView
    private lateinit var resumeCard: LinearLayout
    private lateinit var resumeText: TextView
    private lateinit var knobChip: LinearLayout
    private lateinit var shortcuts: LinearLayout
    private lateinit var planRow: LinearLayout
    private lateinit var weekButton: LinearLayout
    private lateinit var todayButton: LinearLayout
    private lateinit var todayTitle: TextView
    private lateinit var listButton: LinearLayout
    /** Forme de la ligne du planning déjà en place (0 : deux boutons, 1 : avec la recette du jour). */
    private var planShape = -1
    private var unsubPlan: (() -> Unit)? = null
    private lateinit var receivedCard: LinearLayout
    private lateinit var receivedTitle: TextView
    private lateinit var receivedLabel: TextView
    private lateinit var searchHint: TextView
    /** Éléments que la molette parcourt, dans l'ordre de lecture, avec le rayon de leurs coins. */
    private val knobTargets = ArrayList<Pair<View, Float>>()
    private lateinit var recipesTile: View
    private val knob by lazy { KnobFocus(view, if (rail) RailKnob() else HomeKnob()) }
    /** Titre de la recette guidée cherché dans la base (catalogue pas encore chargé) : une fois par recette. */
    private var titleLookup = ""
    private var unsub: (() -> Unit)? = null
    private var unsubCompanion: (() -> Unit)? = null
    /** Ce qui s'adapte dans une tuile quand la barre du bas lui prend de la hauteur. */
    private class TileParts(val top: View, val text: View, val sub: TextView)
    private val tiles = ArrayList<TileParts>()
    private var compact = false
    private val tick = object : Runnable {
        override fun run() {
            refreshClock()
            // Heure pas encore réglée : on regarde souvent, pour l'afficher dès qu'elle l'est.
            view.postDelayed(this, WallClock.nextMs(10_000))
        }
    }

    override fun build(): View {
        if (rail) return buildRail()
        val root = Ui.horizontal(c, Gravity.TOP)
        root.setPadding(Ui.u(28), Ui.u(10), Ui.u(24), Ui.u(24))

        val left = Ui.vertical(c)
        greeting = Ui.fitText(c, 24f, 16f, Ui.TEXT2, Ui.LIGHT)
        left.addView(greeting, Ui.lp(t = 8))
        clock = Ui.text(c, "", 132f, Ui.TEXT, Ui.THIN)
        left.addView(clock, Ui.lp(t = 2))
        date = Ui.text(c, "", 22f, Ui.TEXT2, Ui.LIGHT)
        left.addView(date, Ui.lp(t = 2))

        // Rappel tant que le bouton rotatif n'est ni réglé ni vu en marche.
        knobChip = Ui.chip(c, tr("Bouton rotatif à régler"), Icon.Kind.WARNING, Ui.WARN, Ui.WARN_DIM, 18f)
        knobChip.isClickable = true
        knobChip.setOnClickListener { a.push(KnobSetupScreen(a)) }
        left.addView(knobChip, Ui.lp(Ui.WRAP, Ui.WRAP, t = 12))

        val search = Ui.horizontal(c)
        search.setPadding(Ui.u(24), 0, Ui.u(24), 0)
        search.background = Ui.pressable(if (Ui.theme.raisedControls) Ui.reliefSurface(36f, inset = true)
            else Ui.round(Ui.SURFACE, 36f, Ui.STROKE, 1f), 36f)
        search.addView(Icon(c, Icon.Kind.SEARCH, Ui.TEXT2), LinearLayout.LayoutParams(Ui.u(28), Ui.u(28)).apply { rightMargin = Ui.u(14) })
        searchHint = Ui.ellipsize(Ui.text(c, tr("Rechercher une recette…"), 21f, Ui.TEXT3))
        search.addView(searchHint, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        search.isClickable = true
        search.setOnClickListener { a.push(RecipesScreen(a, focusSearch = true)) }
        left.addView(search, Ui.lp(Ui.MATCH, Ui.u(72), t = 34))

        // Raccourcis sous la recherche : dernières recettes cuisinées, et les plus cuisinées.
        shortcuts = Ui.horizontal(c)
        val recent = Ui.button(c, tr("Récentes"), Ui.Style.SECONDARY, Icon.Kind.CLOCK, height = 56, textSize = 18f) {
            a.push(RecipesScreen(a, initialUsage = RecipesScreen.Usage.RECENT))
        }
        shortcuts.addView(recent, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(12) })
        val most = Ui.button(c, tr("Fréquentes"), Ui.Style.SECONDARY, Icon.Kind.FLAME, height = 56, textSize = 18f) {
            a.push(RecipesScreen(a, initialUsage = RecipesScreen.Usage.MOST))
        }
        shortcuts.addView(most, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        left.addView(shortcuts, Ui.lp(Ui.MATCH, Ui.WRAP, t = 14))
        planRow = planRow()
        left.addView(planRow, Ui.lp(Ui.MATCH, Ui.WRAP, t = 12))

        // Recette envoyée par un téléphone : elle attend ici, rien ne démarre.
        receivedCard = receivedCard()
        left.addView(receivedCard, Ui.lp(Ui.MATCH, Ui.WRAP, t = 16))

        resumeCard = resumeCard()
        knobTargets += search to 36f
        knobTargets += recent to 28f
        knobTargets += most to 28f
        knobTargets += weekButton to 28f
        knobTargets += todayButton to 28f
        knobTargets += listButton to 28f
        knobTargets += receivedCard to 24f
        knobTargets += resumeCard to 24f
        left.addView(resumeCard, Ui.lp(Ui.MATCH, Ui.WRAP, t = 16))
        root.addView(left, LinearLayout.LayoutParams(0, Ui.MATCH, 0.42f).apply { rightMargin = Ui.u(28) })

        val grid = Ui.vertical(c)
        val row1 = Ui.horizontal(c)
        val row2 = Ui.horizontal(c)
        if (Ui.theme.raisedControls) {
            // Let native shadows extend into existing tile gaps without moving the hit targets.
            for (parent in listOf(grid, row1, row2)) { parent.clipChildren = false; parent.clipToPadding = false }
        }
        val (t1, s1) = tile(Icon.Kind.BOOK, tr("Recettes")) { a.push(RecipesScreen(a)) }
        recipesSub = s1
        recipesTile = t1
        row1.addView(t1, tileLp(true))
        row1.addView(tile(Icon.Kind.POT, tr("Cuisson\nmanuelle"), hasSub = false) { a.push(ManualScreen(a)) }.first, tileLp(true))
        row1.addView(tile(Icon.Kind.KNEAD, tr("Programmes"), if (RobotProfiles.active.capabilities.has(Feature.YOGURT))
            tr("Pétrir, vapeur, yaourt, nettoyage") else tr("Pétrir, vapeur, rissoler, nettoyage")) { a.push(ProgramsScreen(a)) }.first, tileLp(false))
        row2.addView(tile(Icon.Kind.SCALE, tr("Balance"), tr("Peser au gramme")) { a.push(ScaleScreen(a)) }.first, tileLp(true))
        val (t5, s5) = tile(Icon.Kind.STAR, tr("Favoris")) { a.push(RecipesScreen(a, favorites = true)) }
        favSub = s5
        row2.addView(t5, tileLp(true))
        // Sous-titre seulement quand une nouvelle version de Toque attend d'être installée.
        val (t6, s6) = tile(Icon.Kind.SETTINGS, tr("Réglages")) { a.push(SettingsScreen(a)) }
        settingsSub = s6
        settingsSub.setTextColor(Ui.ACCENT_INK)
        row2.addView(t6, tileLp(false))
        grid.addView(row1, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f).apply { bottomMargin = Ui.u(16) })
        grid.addView(row2, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        root.addView(grid, LinearLayout.LayoutParams(0, Ui.MATCH, 0.58f))
        // Un toucher de l'écran efface le cadre de la molette.
        val watch = TouchWatch(c) { knob.hide() }
        watch.addView(root, Ui.flp())
        return watch
    }

    /** La carte « Reprendre » de la recette guidée en cours ; un appui la rouvre à son étape, rien ne démarre. */
    private fun resumeCard(): LinearLayout {
        val card = Ui.horizontal(c)
        card.setPadding(Ui.u(22), Ui.u(16), Ui.u(18), Ui.u(16))
        card.background = Ui.pressable(Ui.round(Ui.ACCENT_DIM, 24f), 24f)
        card.addView(Icon(c, Icon.Kind.PLAY, Ui.ACCENT_INK), LinearLayout.LayoutParams(Ui.u(26), Ui.u(26)).apply { rightMargin = Ui.u(14) })
        resumeText = Ui.ellipsize(Ui.text(c, "", 19f, Ui.TEXT, Ui.MEDIUM), 2)
        card.addView(resumeText, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        // Zone de toucher plus grande que l'icône (au doigt, sur la carte).
        val cancel = android.widget.FrameLayout(c)
        cancel.addView(Icon(c, Icon.Kind.CLOSE, Ui.TEXT2), Ui.flp(Ui.u(24), Ui.u(24), Gravity.CENTER))
        cancel.background = Ui.pressable(Ui.round(0, 28f), 28f)
        cancel.isClickable = true
        cancel.contentDescription = tr("Abandonner la recette")
        cancel.setOnClickListener { abandonGuided() }
        card.addView(cancel, LinearLayout.LayoutParams(Ui.u(56), Ui.u(56)).apply { leftMargin = Ui.u(8) })
        card.isClickable = true
        card.setOnClickListener {
            val r = a.app.recipes.getAdjusted(a.prefs.guidedRecipe)
            if (r != null) {
                val problem = if (r.aiAssisted) app.toque.core.ai.AiRecipes.problem(r) else null
                if (problem != null) a.toast(problem, Ui.WARN) else a.push(CookScreen(a, r, a.prefs.guidedStep))
            } else { a.prefs.guidedRecipe = ""; refresh() }
        }
        return card
    }

    // ---- Rail layout ([app.toque.ui.ThemePalette.Layout.RAIL]) ----
    // Same content as the classic Home, arranged differently: what needs attention in one line, the
    // week's plan as a row of photos (or one line with the time and the day when nothing is planned),
    // four tiles, and the recipes cooked last (a card in their place until one is). Further down, reached
    // by scrolling, the recipes cooked most and the favourites. Recipes, search, the week and the settings
    // are on the side rail.

    private lateinit var railRoot: LinearLayout
    private lateinit var railNotices: LinearLayout
    private lateinit var updateChip: LinearLayout
    private lateinit var railIdle: LinearLayout
    private lateinit var railIdleText: TextView
    private lateinit var railPlanButton: View
    private lateinit var railPlan: PhotoRow
    private lateinit var railRecent: PhotoRow
    private lateinit var railEmpty: LinearLayout
    private lateinit var railEmptyButton: View
    private lateinit var railNoFavorites: LinearLayout
    private lateinit var railMost: PhotoRow
    private lateinit var railFavorites: PhotoRow
    private var railRows: List<PhotoRow> = emptyList()
    private lateinit var railScroll: ScrollView
    private lateinit var railListLabel: TextView
    private val railTiles = ArrayList<View>()
    private var railSlots: List<Pair<View, Float>> = emptyList()

    private fun buildRail(): View {
        val root = Ui.vertical(c)
        root.setPadding(Ui.u(8), Ui.u(2), 0, Ui.u(16))
        root.clipChildren = false
        railRoot = root

        railNotices = Ui.horizontal(c)
        resumeCard = resumeCard()
        resumeCard.setPadding(Ui.u(20), Ui.u(4), Ui.u(10), Ui.u(4))
        resumeCard.background = Ui.pressable(Ui.round(Ui.ACCENT_DIM, 20f), 20f)
        railNotices.addView(resumeCard, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(12) })
        receivedCard = receivedCard()
        receivedCard.setPadding(Ui.u(20), Ui.u(4), Ui.u(6), Ui.u(4))
        receivedCard.background = Ui.pressable(Ui.round(Ui.ACCENT_DIM, 20f), 20f)
        railNotices.addView(receivedCard, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(12) })
        knobChip = Ui.chip(c, tr("Bouton rotatif à régler"), Icon.Kind.WARNING, Ui.WARN, Ui.WARN_DIM, 17f)
        knobChip.isClickable = true
        knobChip.setOnClickListener { a.push(KnobSetupScreen(a)) }
        railNotices.addView(knobChip, LinearLayout.LayoutParams(Ui.WRAP, Ui.u(48)).apply { rightMargin = Ui.u(12) })
        // The classic Home says it under the Settings tile; here the settings are on the rail.
        updateChip = Ui.chip(c, "", Icon.Kind.DOWNLOAD, Ui.ACCENT_INK, Ui.ACCENT_DIM, 17f)
        updateChip.isClickable = true
        updateChip.setOnClickListener { a.push(SettingsScreen(a)) }
        railNotices.addView(updateChip, LinearLayout.LayoutParams(Ui.WRAP, Ui.u(48)))
        root.addView(railNotices, Ui.lp(Ui.MATCH, Ui.WRAP, l = 16, r = 24, b = 10))

        // Nothing planned: one quiet line says so, with the way to the week's plan. The day and the
        // time are in the top bar; the height the line leaves goes to the recent recipes.
        railIdle = Ui.horizontal(c, Gravity.CENTER_VERTICAL)
        railIdleText = Ui.ellipsize(Ui.text(c, "", 20f, Ui.TEXT2, Ui.LIGHT))
        railIdle.addView(railIdleText, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        railPlanButton = Ui.button(c, tr("Planning"), Ui.Style.SECONDARY, Icon.Kind.CALENDAR, height = 52, textSize = 18f) {
            a.push(PlannerScreen(a))
        }
        railIdle.addView(railPlanButton)
        root.addView(railIdle, Ui.lp(Ui.MATCH, Ui.u(RAIL_IDLE), l = 16, r = 24))

        railPlan = PhotoRow(tr("Planning"))
        root.addView(railPlan.box, Ui.lp(Ui.MATCH, Ui.u(RAIL_ROW)))

        val tiles = Ui.horizontal(c)
        tiles.clipChildren = false
        fun add(icon: Icon.Kind, label: String, last: Boolean = false, onClick: () -> Unit): TextView {
            val (tile, text) = railTile(icon, label, onClick)
            tiles.addView(tile, LinearLayout.LayoutParams(0, Ui.u(84 + Ui.SOFT_BELOW), 1f).apply { if (!last) rightMargin = Ui.u(8) })
            railTiles += tile
            return text
        }
        add(Icon.Kind.POT, tr("Cuisson manuelle")) { a.push(ManualScreen(a)) }
        add(Icon.Kind.KNEAD, tr("Programmes")) { a.push(ProgramsScreen(a)) }
        add(Icon.Kind.SCALE, tr("Balance")) { a.push(ScaleScreen(a)) }
        railListLabel = add(Icon.Kind.CART, tr("Liste de courses"), last = true) { a.push(ShoppingScreen(a)) }
        root.addView(tiles, Ui.lp(Ui.MATCH, Ui.WRAP, l = 13, t = 12, r = 21))

        railRecent = PhotoRow(tr("Récentes"))
        root.addView(railRecent.box, Ui.lp(Ui.MATCH, Ui.WRAP, t = 10))
        // A robot that has not cooked yet: each of the two rows it will fill first has a quiet card in its
        // place, with the words of the same empty list of the recipes. The first leads to the recipes.
        railEmptyButton = Ui.button(c, tr("Recettes"), Ui.Style.SECONDARY, Icon.Kind.BOOK, height = 52, textSize = 18f) {
            a.push(RecipesScreen(a))
        }
        railEmpty = railHint(tr("Récentes"), Icon.Kind.CLOCK,
            tr("Aucune recette cuisinée pour l'instant.\nLes recettes apparaissent ici dès leur première cuisson."), railEmptyButton)
        root.addView(railEmpty, Ui.lp(Ui.MATCH, Ui.WRAP, t = 10))
        // Below the first screen: the same lists as the "Fréquentes" and "Favoris" filters of the recipes.
        railMost = PhotoRow(tr("Fréquentes"))
        root.addView(railMost.box, Ui.lp(Ui.MATCH, Ui.WRAP, t = 22))
        railFavorites = PhotoRow(tr("Favoris"))
        root.addView(railFavorites.box, Ui.lp(Ui.MATCH, Ui.WRAP, t = 22))
        railNoFavorites = railHint(tr("Favoris"), Icon.Kind.STAR,
            tr("Aucun favori pour l'instant.\nTouchez l'étoile d'une recette pour l'ajouter."))
        root.addView(railNoFavorites, Ui.lp(Ui.MATCH, Ui.WRAP, t = 22))
        railRows = listOf(railPlan, railRecent, railMost, railFavorites)

        // Not used by this layout, kept so the shared refreshes have their views.
        greeting = Ui.text(c)
        clock = Ui.text(c)
        date = Ui.text(c)
        // The page scrolls down once its rows are taller than the screen; shorter, it fills it.
        railScroll = ScrollView(c).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(root, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        }
        val watch = TouchWatch(c) { knob.hide() }
        watch.addView(railScroll, Ui.flp())
        return watch
    }

    /** A lifted tile: line icon above a short label. */
    private fun railTile(icon: Icon.Kind, label: String, onClick: () -> Unit): Pair<LinearLayout, TextView> {
        val t = Ui.vertical(c, Gravity.CENTER)
        t.setPadding(Ui.u(10), 0, Ui.u(10), Ui.u(Ui.SOFT_BELOW))
        t.background = Ui.pressable(Ui.softSurface(14f), 14f)
        t.addView(Icon(c, icon, Ui.TEXT), LinearLayout.LayoutParams(Ui.u(30), Ui.u(30)))
        val text = Ui.fitText(c, 16f, 12f, Ui.TEXT, Ui.MEDIUM)
        text.gravity = Gravity.CENTER
        text.text = label
        t.addView(text, Ui.lp(Ui.MATCH, Ui.WRAP, t = 7))
        t.isClickable = true
        t.setOnClickListener { onClick() }
        return t to text
    }

    /**
     * In the place of a row that has no recipe yet: its heading over a quiet card with [text] (a first
     * line, then what to do) and, if any, a [button]. Flat, unlike what is pressed.
     */
    private fun railHint(heading: String, icon: Icon.Kind, text: String, button: View? = null): LinearLayout {
        val box = Ui.vertical(c)
        box.addView(Ui.text(c, heading, 19f, Ui.TEXT, Ui.MEDIUM), Ui.lp(l = 16, b = 8))
        val card = Ui.horizontal(c, Gravity.CENTER_VERTICAL)
        card.setPadding(Ui.u(24), Ui.u(20), Ui.u(20), Ui.u(20))
        card.minimumHeight = Ui.u(92)
        card.background = Ui.round(Ui.SURFACE2, 20f)
        card.addView(Icon(c, icon, Ui.TEXT3), LinearLayout.LayoutParams(Ui.u(36), Ui.u(36)))
        val lines = text.split('\n', limit = 2)
        val texts = Ui.vertical(c)
        texts.addView(Ui.text(c, lines[0], 19f, Ui.TEXT))
        if (lines.size > 1) texts.addView(Ui.text(c, lines[1], 16f, Ui.TEXT2), Ui.lp(t = 2))
        card.addView(texts, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = Ui.u(18); rightMargin = Ui.u(16) })
        if (button != null) card.addView(button)
        box.addView(card, Ui.lp(Ui.MATCH, Ui.WRAP, l = 16, r = 24))
        return box
    }

    private class Photo(val key: String, val title: String, val line: String, val lineColor: Int,
                        val image: java.io.File?, val open: () -> Unit)

    /** A titled row of recipe photos that scrolls sideways; rebuilt only when its recipes change. */
    private inner class PhotoRow(header: String) {
        val box = Ui.vertical(c)
        val cards = ArrayList<View>()
        private val strip = Ui.horizontal(c, Gravity.TOP)
        private val scroller = HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            setPadding(Ui.u(16), 0, Ui.u(8), 0)
            addView(strip)
        }
        private var keys: List<String> = emptyList()
        private var large = false

        init {
            // The heading has to be seen between two rows of photos: the ink and the weight of a title.
            box.addView(Ui.text(c, header, 19f, Ui.TEXT, Ui.MEDIUM), Ui.lp(l = 16, b = 8))
            box.addView(scroller)
        }

        /** True when the row was rebuilt (its cards are new views). [large]: the photos of a row that has the height. */
        fun set(items: List<Photo>, large: Boolean = false): Boolean {
            val next = items.map { it.key }
            if (next == keys && large == this.large) return false
            keys = next
            this.large = large
            val w = if (large) PHOTO_W_LARGE else PHOTO_W
            val h = if (large) PHOTO_H_LARGE else PHOTO_H
            strip.removeAllViews()
            cards.clear()
            for (p in items) {
                val card = photoCard(p, w, h)
                strip.addView(card, LinearLayout.LayoutParams(Ui.u(w), Ui.WRAP).apply { rightMargin = Ui.u(16) })
                cards += card
            }
            scroller.scrollTo(0, 0)
            return true
        }

        fun reveal(card: View) {
            val left = card.left - Ui.u(8)
            val right = card.right + Ui.u(24) - scroller.width
            val x = scroller.scrollX
            if (left < x) scroller.smoothScrollTo(left.coerceAtLeast(0), 0) else if (right > x) scroller.smoothScrollTo(right, 0)
        }
    }

    private fun photoCard(p: Photo, w: Int, h: Int): View {
        val card = Ui.vertical(c)
        val frame = FrameLayout(c)
        frame.background = Ui.gradient(Ui.placeholderColors(p.title), 14f)
        frame.addView(Ui.text(c, Ui.initials(p.title), 44f, 0x66FFFFFF, Ui.THIN), Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.CENTER))
        val image = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        frame.addView(image, Ui.flp())
        frame.clipToOutline = true
        frame.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, Ui.uf(14f))
        }
        ImageLoader.load(image, p.image, Ui.u(w))
        card.addView(frame, LinearLayout.LayoutParams(Ui.MATCH, Ui.u(h)))
        card.addView(Ui.ellipsize(Ui.text(c, p.line, 14f, p.lineColor)), Ui.lp(t = 8))
        card.addView(Ui.ellipsize(Ui.text(c, p.title, 17f, Ui.TEXT, Ui.BOLD)), Ui.lp(t = 2))
        card.background = Ui.pressable(Ui.round(0, 14f), 14f)
        card.contentDescription = p.title
        card.isClickable = true
        card.setOnClickListener { p.open() }
        return card
    }

    private fun imageOf(recipeId: String): java.io.File? {
        val repo = a.app.recipes
        val e = if (repo.loaded) repo.index.entry(recipeId) else null
        return e?.let { repo.imageFile(it.image) }
    }

    /** What is planned from today on, the next seven days, soonest first; cooked meals have left the row. */
    private fun plannedPhotos(): List<Photo> {
        if (!WallClock.known) return emptyList()
        val store = a.app.plan
        val today = store.today
        return store.plan.meals.filter { it.day >= today && it.day < today + 7 && !it.cooked }.sortedBy { it.day }.take(RAIL_MAX).map { m ->
            val file = imageOf(m.recipeId)
            val line = if (m.day == today) tr("Aujourd'hui") else PlanText.day(m.day).replaceFirstChar { it.uppercaseChar() }
            Photo("${m.key}|${m.day}|${m.title}|${file?.name}", m.title, line, if (m.day == today) Ui.ACCENT_INK else Ui.TEXT2, file) {
                PlanCard.open(a, m)
            }
        }
    }

    /** The recipes cooked last, with the day they were. */
    private fun recentPhotos(): List<Photo> {
        val repo = a.app.recipes
        if (!repo.loaded) return emptyList()
        val format = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, I18n.locale)
        return repo.recentIds(RAIL_MAX).mapNotNull { id ->
            val e = repo.index.entry(id) ?: return@mapNotNull null
            val last = repo.usage(id)?.lastMs ?: 0L
            val line = if (last > 0L) format.format(Date(last)) else ""
            Photo("$id|$line|${e.title}|${e.image}", e.title, line, Ui.TEXT2, repo.imageFile(e.image)) {
                repo.get(id)?.let { a.push(RecipeScreen(a, it)) }
            }
        }
    }

    /** The recipes cooked most often, with how many times. */
    private fun mostPhotos(): List<Photo> {
        val repo = a.app.recipes
        if (!repo.loaded) return emptyList()
        return repo.mostCookedIds(RAIL_MAX).mapNotNull { id ->
            val e = repo.index.entry(id) ?: return@mapNotNull null
            val n = repo.usage(id)?.count ?: 0
            val line = if (n == 1) tr("1 fois") else tr("%d fois", n)
            Photo("$id|$line|${e.title}|${e.image}", e.title, line, Ui.TEXT2, repo.imageFile(e.image)) {
                repo.get(id)?.let { a.push(RecipeScreen(a, it)) }
            }
        }
    }

    /** The favourites, those cooked last first and the others by title, with how long they take. */
    private fun favoritePhotos(): List<Photo> {
        val repo = a.app.recipes
        if (!repo.loaded) return emptyList()
        val byTitle = java.text.Collator.getInstance(I18n.locale)
        return repo.index.entries.filter { it.favorite }
            .sortedWith(compareByDescending<SearchIndex.Entry> { repo.usage(it.id)?.lastMs ?: 0L }.thenBy(byTitle) { it.title })
            .take(RAIL_FAVORITES).map { e ->
                val line = if (e.totalMinutes > 0) "${e.totalMinutes} min" else ""
                Photo("${e.id}|$line|${e.title}|${e.image}", e.title, line, Ui.TEXT2, repo.imageFile(e.image)) {
                    repo.get(e.id)?.let { a.push(RecipeScreen(a, it)) }
                }
            }
    }

    private fun refreshRail() {
        val update = a.updates.available
        updateChip.visibility = if (update != null) View.VISIBLE else View.GONE
        if (update != null) Ui.setText(Ui.chipText(updateChip), tr("Version %s disponible", update.version))
        knobChip.visibility = if (a.prefs.knobReady) View.GONE else View.VISIBLE
        val title = guidedTitle()
        resumeCard.visibility = if (title != null) View.VISIBLE else View.GONE
        if (title != null) resumeText.text = tr("Reprendre « %s » — étape %d", title, a.prefs.guidedStep + 1)
        val w = a.app.companion?.hub?.waitingRecipe
        receivedCard.visibility = if (w != null) View.VISIBLE else View.GONE
        if (w != null) {
            receivedTitle.text = w.title
            val unit = a.app.recipes.get(w.recipeId)?.servingUnit.orEmpty()
            receivedLabel.text = if (w.servings > 0) tr("Reçue du téléphone") + " · " + Portions.label(w.servings, unit) else tr("Reçue du téléphone")
        }
        // Two cards take the line: the reminders (also in the settings) come back when one leaves.
        if (title != null && w != null) {
            knobChip.visibility = View.GONE
            updateChip.visibility = View.GONE
        }
        resumeText.maxLines = if (w != null) 1 else 2
        railNotices.visibility = if (listOf(resumeCard, receivedCard, knobChip, updateChip).any { it.visibility == View.VISIBLE }) View.VISIBLE else View.GONE
        refreshRailRows()
    }

    private fun refreshRailRows() {
        val planned = plannedPhotos()
        val recent = recentPhotos()
        val most = mostPhotos()
        val favorites = favoritePhotos()
        val planShown = planned.isNotEmpty()
        val notices = railNotices.visibility == View.VISIBLE
        // Under the one line of an empty week the recent recipes have the height for larger photos, unless
        // the notices or the machine bar take some of it. The rows that do not fit are scrolled to.
        val rebuilt = railPlan.set(planned) or railRecent.set(recent, large = !planShown && !compact && !notices) or
            railMost.set(most) or railFavorites.set(favorites)
        railPlan.box.visibility = if (planShown) View.VISIBLE else View.GONE
        railIdle.visibility = if (planShown) View.GONE else View.VISIBLE
        Ui.setButtonEnabled(railPlanButton, WallClock.known)
        railRecent.box.visibility = if (recent.isNotEmpty()) View.VISIBLE else View.GONE
        railMost.box.visibility = if (most.isNotEmpty()) View.VISIBLE else View.GONE
        railFavorites.box.visibility = if (favorites.isNotEmpty()) View.VISIBLE else View.GONE
        // A robot that has not cooked yet: a card takes the place of the recent recipes, so the page keeps
        // its shape. Not before the recipes are read: at start-up it would show for a moment. The card of
        // the favourites only with it: later it would stay at the bottom for whoever stars no recipe.
        val nothingCooked = recent.isEmpty() && a.app.recipes.loaded
        railEmpty.visibility = if (nothingCooked) View.VISIBLE else View.GONE
        railNoFavorites.visibility = if (nothingCooked && favorites.isEmpty()) View.VISIBLE else View.GONE
        val open = a.app.plan.shopping.open
        Ui.setText(railListLabel, if (open > 0) tr("Courses · %d", open) else tr("Liste de courses"))
        if (rebuilt || railSlots.isEmpty()) {
            knob.reset()
            val slots = ArrayList<Pair<View, Float>>()
            slots += resumeCard to 20f
            slots += receivedCard to 20f
            slots += knobChip to 24f
            slots += updateChip to 24f
            slots += railPlanButton to 31f
            for (v in railPlan.cards) slots += v to 14f
            for (v in railTiles) slots += v to 14f
            for (v in railRecent.cards) slots += v to 14f
            slots += railEmptyButton to 31f
            for (v in railMost.cards) slots += v to 14f
            for (v in railFavorites.cards) slots += v to 14f
            for (v in a.railTargets) slots += v to 12f
            railSlots = slots
        }
    }

    /** Rail layout: back to the top of the page. */
    fun toTop() {
        if (::railScroll.isInitialized) railScroll.scrollTo(0, 0)
    }

    /** Scrolls the page so that [v], with the heading of its row, is on screen (the side rail is not on the page). */
    private fun revealOnPage(v: View) {
        var top = 0
        var p: View = v
        while (p !== railRoot) {
            top += p.top
            p = p.parent as? View ?: return
        }
        val y = railScroll.scrollY
        val upper = (top - Ui.u(ROW_HEAD)).coerceAtLeast(0)
        val lower = top + v.height + Ui.u(12) - railScroll.height
        if (upper < y) railScroll.smoothScrollTo(0, upper) else if (lower > y) railScroll.smoothScrollTo(0, lower)
    }

    /** The knob in the rail layout: notices, the plan (or its button), the tiles, the rows of recipes, then the rail. */
    private inner class RailKnob : KnobFocus.Slots {
        override val size: Int get() = railSlots.size
        override fun start(): Int {
            val resume = railSlots.indexOfFirst { it.first === resumeCard }
            if (usable(resume)) return resume
            val first = railSlots.indexOfFirst { v -> railPlan.cards.any { it === v.first } || v.first === railTiles.firstOrNull() }
            return if (usable(first)) first else railSlots.indices.firstOrNull { usable(it) } ?: -1
        }
        override fun usable(i: Int): Boolean {
            if (i !in railSlots.indices) return false
            var v: View? = railSlots[i].first
            while (v != null) {
                if (v.visibility != View.VISIBLE) return false
                v = v.parent as? View
            }
            return railSlots[i].first.isEnabled
        }
        override fun mark(i: Int, on: Boolean) {
            val (v, radius) = railSlots[i]
            KnobFocus.frame(v, on, radius)
            if (!on) return
            railRows.firstOrNull { row -> row.cards.any { it === v } }?.reveal(v)
            revealOnPage(v)
        }
        override fun activate(i: Int) {
            railSlots[i].first.performClick()
        }
    }

    /** La molette sur l'accueil : recherche, raccourcis, cartes, puis les six tuiles. */
    private inner class HomeKnob : KnobFocus.Slots {
        override val size: Int get() = knobTargets.size
        /** Au premier cran : la recette en cours s'il y en a une, sinon « Recettes ». */
        override fun start(): Int {
            val resume = knobTargets.indexOfFirst { it.first === resumeCard }
            if (usable(resume)) return resume
            return knobTargets.indexOfFirst { it.first === recipesTile }
        }
        override fun usable(i: Int): Boolean {
            if (i !in knobTargets.indices) return false
            var v: View? = knobTargets[i].first
            while (v != null && v !== view) {
                if (v.visibility != View.VISIBLE) return false
                v = v.parent as? View
            }
            return knobTargets[i].first.isEnabled
        }
        override fun mark(i: Int, on: Boolean) = KnobFocus.frame(knobTargets[i].first, on, knobTargets[i].second)
        override fun activate(i: Int) {
            knobTargets[i].first.performClick()
        }
    }

    override fun onKnob(delta: Int): Boolean {
        knob.turn(delta)
        return true
    }

    override fun onKnobPress(): Boolean {
        knob.press()
        return true
    }

    /**
     * Sous les raccourcis : le planning de la semaine et la liste de courses. Quand une recette est
     * prévue aujourd'hui, elle prend le milieu de la ligne (un appui ouvre sa fiche, rien ne démarre)
     * et les deux boutons se réduisent à leur icône.
     */
    private fun planRow(): LinearLayout {
        val row = Ui.horizontal(c)
        weekButton = Ui.button(c, tr("Semaine"), Ui.Style.SECONDARY, Icon.Kind.CALENDAR, height = 56, textSize = 18f, padH = 16) {
            a.push(PlannerScreen(a))
        }
        weekButton.contentDescription = tr("Planning")
        row.addView(weekButton)
        todayButton = Ui.horizontal(c)
        todayButton.minimumHeight = Ui.u(56)
        todayButton.setPadding(Ui.u(18), 0, Ui.u(12), 0)
        todayButton.background = Ui.pressable(Ui.round(Ui.ACCENT_DIM, 28f), 28f)
        val col = Ui.vertical(c)
        col.addView(Ui.ellipsize(Ui.text(c, tr("Prévu aujourd'hui"), 13f, Ui.TEXT2)))
        todayTitle = Ui.ellipsize(Ui.text(c, "", 17f, Ui.TEXT, Ui.MEDIUM))
        col.addView(todayTitle)
        todayButton.addView(col, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        todayButton.addView(Icon(c, Icon.Kind.CHEVRON, Ui.TEXT2), LinearLayout.LayoutParams(Ui.u(20), Ui.u(20)).apply { leftMargin = Ui.u(8) })
        todayButton.isClickable = true
        todayButton.setOnClickListener { a.app.plan.todayMeal()?.let { PlanCard.open(a, it) } }
        row.addView(todayButton)
        listButton = Ui.button(c, tr("Courses"), Ui.Style.SECONDARY, Icon.Kind.CART, height = 56, textSize = 18f, padH = 16) {
            a.push(ShoppingScreen(a))
        }
        listButton.contentDescription = tr("Liste de courses")
        row.addView(listButton)
        return row
    }

    private fun refreshPlan() {
        if (rail) { refreshRailRows(); return }
        val store = a.app.plan
        // Recette en cours sur l'accueil : c'est elle qu'on reprend, celle du jour n'est pas proposée en plus.
        val meal = if (WallClock.known && resumeCard.visibility != View.VISIBLE) store.todayMeal() else null
        val open = store.shopping.open
        val wide = meal == null
        todayButton.visibility = if (wide) View.GONE else View.VISIBLE
        if (meal != null) Ui.setText(todayTitle, meal.title)
        buttonLabel(weekButton, if (wide) tr("Semaine") else "")
        buttonLabel(listButton, when {
            open > 0 && wide -> tr("Courses · %d", open)
            open > 0 -> open.toString()
            wide -> tr("Courses")
            else -> ""
        })
        val shape = if (wide) 0 else 1
        if (shape == planShape) return
        planShape = shape
        weekButton.layoutParams = LinearLayout.LayoutParams(if (wide) 0 else Ui.WRAP, Ui.WRAP, if (wide) 1f else 0f)
        todayButton.layoutParams = LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = Ui.u(10) }
        listButton.layoutParams = LinearLayout.LayoutParams(if (wide) 0 else Ui.WRAP, Ui.WRAP, if (wide) 1f else 0f).apply {
            leftMargin = Ui.u(if (wide) 12 else 10)
        }
    }

    /** Le texte d'un bouton à icône ; vide : l'icône seule. */
    private fun buttonLabel(button: LinearLayout, text: String) {
        val icon = button.getChildAt(0)
        val label = button.getChildAt(1) as TextView
        Ui.setText(label, text)
        val shown = if (text.isEmpty()) View.GONE else View.VISIBLE
        if (label.visibility == shown) return
        label.visibility = shown
        (icon.layoutParams as LinearLayout.LayoutParams).rightMargin = if (text.isEmpty()) 0 else Ui.u(10)
        icon.requestLayout()
    }

    private fun receivedCard(): LinearLayout {
        val card = Ui.horizontal(c)
        card.setPadding(Ui.u(22), Ui.u(16), Ui.u(12), Ui.u(16))
        card.background = Ui.pressable(Ui.round(Ui.ACCENT_DIM, 24f), 24f)
        card.addView(Icon(c, Icon.Kind.PHONE, Ui.ACCENT_INK), LinearLayout.LayoutParams(Ui.u(26), Ui.u(26)).apply { rightMargin = Ui.u(14) })
        val col = Ui.vertical(c)
        receivedLabel = Ui.ellipsize(Ui.text(c, tr("Reçue du téléphone"), 15f, Ui.TEXT2))
        col.addView(receivedLabel)
        receivedTitle = Ui.ellipsize(Ui.text(c, "", 19f, Ui.TEXT, Ui.MEDIUM))
        col.addView(receivedTitle, Ui.lp(t = 2))
        card.addView(col, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        card.addView(Icon(c, Icon.Kind.CHEVRON, Ui.TEXT2), LinearLayout.LayoutParams(Ui.u(24), Ui.u(24)).apply { leftMargin = Ui.u(14) })
        val remove = android.widget.FrameLayout(c)
        remove.addView(Icon(c, Icon.Kind.CLOSE, Ui.TEXT2), Ui.flp(Ui.u(24), Ui.u(24), Gravity.CENTER))
        remove.background = Ui.pressable(Ui.round(0, 28f), 28f)
        remove.isClickable = true
        remove.contentDescription = tr("Retirer la recette reçue")
        remove.setOnClickListener { a.app.companion?.hub?.clearWaiting(WaitingEnd.REMOVED) }
        card.addView(remove, LinearLayout.LayoutParams(Ui.u(56), Ui.u(56)).apply { leftMargin = Ui.u(8) })
        card.isClickable = true
        card.setOnClickListener { openReceived() }
        return card
    }

    private fun openReceived() {
        val hub = a.app.companion?.hub ?: return
        val w = hub.waitingRecipe ?: return
        val r = a.app.recipes.get(w.recipeId)
        if (r != null) a.push(RecipeScreen(a, r))
        else {
            // Supprimée depuis l'envoi (synchronisation) : rien à cuisiner.
            a.toast(tr("Recette introuvable"), Ui.WARN)
            hub.clearWaiting(WaitingEnd.REMOVED)
        }
    }

    private fun tileLp(gap: Boolean) = LinearLayout.LayoutParams(0, Ui.MATCH, 1f).apply { if (gap) rightMargin = Ui.u(16) }

    private fun tile(icon: Icon.Kind, title: String, sub: String = "", hasSub: Boolean = true, onClick: () -> Unit): Pair<LinearLayout, TextView> {
        // Tuile centrée : grande pastille d'icône, titre et sous-titre dessous. La pastille est à la
        // même hauteur dans toutes les tuiles, quel que soit le texte (une ou deux lignes, avec ou
        // sans sous-titre) : espace fixe au-dessus, texte accroché sous la pastille.
        val t = Ui.vertical(c, Gravity.CENTER_HORIZONTAL)
        t.setPadding(Ui.u(14), Ui.u(14), Ui.u(14), Ui.u(14))
        t.background = Ui.pressable(if (Ui.theme.raisedControls) Ui.reliefSurface(26f)
            else Ui.round(Ui.SURFACE, 26f, Ui.STROKE, 1f), 26f)
        if (Ui.theme.raisedControls) t.elevation = Ui.uf(Ui.theme.cardElevation)
        t.addView(View(c), LinearLayout.LayoutParams(1, 0, 1f))
        val badge = android.widget.FrameLayout(c)
        // Le rond prend la couleur choisie (Réglages › Apparence) et l'icône se dessine dessus en foncé.
        // Pastille un peu plus grande : sur l'écran 7" du robot, les traits fins paraissaient flous.
        if (!Ui.theme.raisedControls) badge.background = Ui.round(Ui.ACCENT, 48f)
        val iconSize = if (Ui.theme.raisedControls) 68 else 52
        badge.addView(Icon(c, icon, if (Ui.theme.raisedControls) { if (Ui.light) Ui.TEXT2 else Ui.ACCENT_INK } else Ui.ON_ACCENT),
            Ui.flp(Ui.u(iconSize), Ui.u(iconSize), Gravity.CENTER))
        t.addView(badge, LinearLayout.LayoutParams(Ui.u(92), Ui.u(92)))
        val text = Ui.vertical(c, Gravity.CENTER_HORIZONTAL or Gravity.TOP)
        text.addView(Ui.text(c, title, 22f, Ui.TEXT, Ui.MEDIUM).apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP, Ui.WRAP, t = 12))
        val s = Ui.ellipsize(Ui.text(c, sub, 15f, Ui.TEXT2).apply { gravity = Gravity.CENTER }, 2)
        if (hasSub) text.addView(s, Ui.lp(Ui.WRAP, Ui.WRAP, t = 4))
        // Deux tiers de la place libre au texte : deux lignes de sous-titre y tiennent en entier.
        t.addView(text, LinearLayout.LayoutParams(Ui.MATCH, 0, 2f))
        t.isClickable = true
        t.setOnClickListener { onClick() }
        tiles += TileParts(t.getChildAt(0), text, s)
        knobTargets += t to 26f
        return t to s
    }

    /**
     * La barre du bas (programme, Turbo, alerte) prend de la hauteur aux tuiles : la pastille remonte
     * et le sous-titre tient sur une ligne, pour que le texte ne soit pas rogné. La pastille reste à
     * la même hauteur dans toutes les tuiles.
     */
    private fun setCompact(on: Boolean) {
        if (on == compact) return
        compact = on
        if (rail) { refreshRailRows(); return }
        for (p in tiles) {
            (p.text.layoutParams as LinearLayout.LayoutParams).weight = if (on) 8f else 2f
            p.sub.maxLines = if (on) 1 else 2
            p.text.requestLayout()
        }
    }

    override fun onSnapshot(s: Snapshot) = setCompact(MachineBar.shownFor(s))

    private fun refreshClock() {
        // À minuit, la recette prévue « aujourd'hui » change.
        refreshPlan()
        val name = a.prefs.greetingName
        val suffix = if (name.isNotEmpty()) ", $name" else ""
        // Après une coupure de courant, la tablette se croit en 2010 : rien de faux tant que l'heure n'est pas réglée.
        if (!WallClock.known) {
            clock.text = WallClock.UNKNOWN
            date.text = tr("Réglage de l'heure…")
            // Salut neutre : « Bonjour » se traduit ailleurs par « Good morning ».
            greeting.text = tr("Bonjour !").let { if (name.isEmpty()) it else it.trim('!', '¡', ' ', '\u00A0', '\u202F') + suffix }
            railHeader()
            return
        }
        clock.text = MainActivity.now()
        date.text = SimpleDateFormat(tr("EEEE d MMMM"), I18n.locale).format(Date()).replaceFirstChar { it.uppercaseChar() }
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        greeting.text = when (h) {
            in 5..11 -> tr("Bonjour") + suffix
            in 12..17 -> tr("Bon après-midi") + suffix
            else -> tr("Bonsoir") + suffix
        }
        railHeader()
    }

    /** Rail layout: the greeting just computed goes to the top bar. */
    private fun railHeader() {
        if (!rail) return
        // The line of a week without a plan says so, or that the clock is still being set.
        Ui.setText(railIdleText, if (WallClock.known) tr("Rien de prévu") else date.text.toString())
        val g = greeting.text.toString()
        if (g == greetingLine) return
        greetingLine = g
        if (a.current === this) a.refreshTitle()
    }

    private fun refresh() {
        if (rail) { refreshRail(); return }
        val repo = a.app.recipes
        val n = repo.count
        val perso = repo.index.entries.count { UserRecipes.isUser(it.id) }
        val community = repo.index.entries.count { CommunityRecipes.isCommunity(it.id) }
        val lidl = n - perso - community
        recipesSub.text = when {
            !repo.loaded -> tr("Chargement…")
            n == 0 -> tr("Aucune recette pour l'instant")
            else -> {
                // Deux lignes au plus sous la tuile : s'il y a aussi des recettes perso, celles de la communauté
                // sont comptées avec les autres (leur nombre reste dans Réglages › Recettes de la communauté).
                val merged = perso > 0 && community > 0
                val others = if (merged) lidl + community else lidl
                listOfNotNull(
                    when (others) { 0 -> null; 1 -> tr("1 recette"); else -> tr("%d recettes", others) },
                    when (perso) { 0 -> null; 1 -> tr("1 recette perso"); else -> tr("%d recettes perso", perso) },
                    if (merged) null else when (community) { 0 -> null; 1 -> tr("1 de la communauté"); else -> tr("%d de la communauté", community) },
                ).joinToString("\n")
            }
        }
        val favs = repo.index.entries.count { it.favorite }
        favSub.text = when {
            !repo.loaded -> tr("Chargement…")
            favs == 0 -> tr("Aucun favori")
            favs == 1 -> tr("1 favori")
            else -> tr("%d favoris", favs)
        }
        searchHint.text = if (repo.loaded) tr("Rechercher une recette…") else tr("Catalogue en préparation…")
        knobChip.visibility = if (a.prefs.knobReady) View.GONE else View.VISIBLE
        val update = a.updates.available
        settingsSub.text = if (update != null) tr("Version %s disponible", update.version) else ""
        settingsSub.visibility = if (update != null) View.VISIBLE else View.GONE
        val title = guidedTitle()
        resumeCard.visibility = if (title != null) View.VISIBLE else View.GONE
        if (title != null) resumeText.text = tr("Reprendre « %s » — étape %d", title, a.prefs.guidedStep + 1)
        refreshReceived()
    }

    /**
     * Titre de la recette guidée en cours, ou null (aucune, ou retirée du catalogue). Catalogue pas
     * encore chargé : le titre gardé dans les préférences, sinon lu dans la base à part (une ligne),
     * pour que la carte « Reprendre » soit là tout de suite.
     */
    private fun guidedTitle(): String? {
        val guided = a.prefs.guidedRecipe
        if (guided.isEmpty()) return null
        val repo = a.app.recipes
        if (repo.loaded) {
            val title = repo.index.entry(guided)?.title ?: return null
            if (a.prefs.guidedTitle != "$guided\t$title") a.prefs.guidedTitle = "$guided\t$title"
            return title
        }
        val kept = a.prefs.guidedTitle
        if (kept.startsWith("$guided\t")) return kept.substring(guided.length + 1)
        if (titleLookup != guided) {
            titleLookup = guided
            Thread {
                val title = try { repo.get(guided)?.title } catch (_: Exception) { null }
                if (title != null) {
                    a.prefs.guidedTitle = "$guided\t$title"
                    view.post { if (a.current === this) refresh() }
                }
            }.apply { name = "toque-reprise" }.start()
        }
        return null
    }

    /**
     * Carte de la recette reçue, au-dessus de celle de la recette en cours. Sous la recherche, il y a
     * la place de deux lignes de boutons, ou d'une ligne et d'une carte, ou de deux cartes : dès
     * qu'une carte est là, les raccourcis « Récentes » et « Fréquentes » (aussi dans Recettes) lui
     * laissent leur place ; avec deux cartes, la ligne du planning et des courses aussi.
     */
    private fun refreshReceived() {
        if (rail) { refreshRail(); return }
        val w = a.app.companion?.hub?.waitingRecipe
        receivedCard.visibility = if (w != null) View.VISIBLE else View.GONE
        if (w != null) {
            receivedTitle.text = w.title
            // Le nombre de personnes choisi (sur la page de la recette ou depuis un téléphone).
            val unit = a.app.recipes.get(w.recipeId)?.servingUnit.orEmpty()
            receivedLabel.text = if (w.servings > 0) tr("Reçue du téléphone") + " · " + Portions.label(w.servings, unit) else tr("Reçue du téléphone")
        }
        val resumed = resumeCard.visibility == View.VISIBLE
        val both = w != null && resumed
        shortcuts.visibility = if (w != null || resumed) View.GONE else View.VISIBLE
        planRow.visibility = if (both) View.GONE else View.VISIBLE
        refreshPlan()
        // Les deux cartes plus serrées, la recette en cours sur une ligne ; le rappel du bouton rotatif
        // (aussi dans Réglages › Avancé) revient dès qu'une carte s'en va.
        if (both) knobChip.visibility = View.GONE
        val pad = if (both) 10 else 16
        receivedCard.setPadding(Ui.u(22), Ui.u(pad), Ui.u(12), Ui.u(pad))
        resumeCard.setPadding(Ui.u(22), Ui.u(pad), Ui.u(18), Ui.u(pad))
        resumeText.maxLines = if (both) 1 else 2
        (resumeCard.layoutParams as LinearLayout.LayoutParams).topMargin = Ui.u(if (both) 10 else 16)
        resumeCard.requestLayout()
    }

    override fun onShow() {
        refreshClock()
        refresh()
        unsub = a.app.recipes.onChange { refresh() }
        unsubPlan = a.app.plan.listen { refreshPlan() }
        unsubCompanion = a.app.companion?.onChange { ch -> if (ch == RobotCompanion.Change.WAITING) refreshReceived() }
        a.updates.onChange = { refresh() }
        view.removeCallbacks(tick)
        view.postDelayed(tick, WallClock.nextMs(10_000))
    }

    override fun onHide() {
        // De retour sur l'accueil, le premier cran repart de la recette en cours (ou de « Recettes »).
        knob.reset()
        unsub?.invoke()
        unsubCompanion?.invoke()
        unsubCompanion = null
        unsubPlan?.invoke()
        unsubPlan = null
        a.updates.onChange = null
        view.removeCallbacks(tick)
    }

    private companion object {
        /** Rail layout: a photo of a row, the height of a row (title, photo, two lines), and how many recipes it holds. */
        const val PHOTO_W = 196
        const val PHOTO_H = 126
        /** Three photos and the edge of a fourth across the screen. */
        const val PHOTO_W_LARGE = 288
        const val PHOTO_H_LARGE = 186
        const val RAIL_ROW = 204
        /** The line that stands for the week's plan, when nothing is planned. */
        const val RAIL_IDLE = 68
        const val RAIL_MAX = 8
        /** The favourites have no order of their own to cut by: the row holds more of them. */
        const val RAIL_FAVORITES = 12
        /** The heading above the photos of a row. */
        const val ROW_HEAD = 50
    }

    /** Retire la recette en cours de l'accueil (sans toucher à un programme qui tourne). */
    private fun abandonGuided() {
        if (a.snapshot.busy) {
            a.toast(tr("Arrêtez d'abord le programme en cours"), Ui.WARN)
            return
        }
        a.confirm(tr("Abandonner la recette"), tr("Elle ne sera plus proposée sur l'accueil. Vous pourrez la recommencer depuis les recettes."),
            tr("Abandonner"), icon = Icon.Kind.CLOSE) {
            a.prefs.guidedRecipe = ""
            a.prefs.guidedStep = 0
            a.app.companion?.hub?.clearSuspended()
            refresh()
        }
    }
}
