package app.toque.ui.screens

import android.content.Context
import android.graphics.Paint
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.toque.core.i18n.tr
import app.toque.core.plan.ShoppingItem
import app.toque.core.plan.ShoppingList
import app.toque.core.qr.QrCode
import app.toque.ui.Icon
import app.toque.ui.KnobFocus
import app.toque.ui.MainActivity
import app.toque.ui.QrView
import app.toque.ui.Screen
import app.toque.ui.TouchWatch
import app.toque.ui.Ui

/**
 * Liste de courses du robot : les ingrédients des recettes prévues ou ajoutées, une ligne par produit
 * à acheter, à cocher au doigt ou à la molette, plus des articles saisis à la main. À droite, un code QR contient ce qui
 * reste à acheter, en texte, un article par ligne : le téléphone le lit sans application ni réseau, et une note du
 * téléphone en fait une liste à cocher.
 */
class ShoppingScreen(a: MainActivity) : Screen(a) {
    override val title = tr("Liste de courses")
    override val titleCounter: String? get() = store.shopping.open.takeIf { it > 0 }?.toString()

    private val store get() = a.app.plan
    private lateinit var listBox: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var chipsRow: LinearLayout
    private lateinit var chipScroller: HorizontalScrollView
    private lateinit var clearButton: View
    private lateinit var qr: QrView
    private lateinit var qrHint: TextView
    private lateinit var checklistButton: View
    private lateinit var pager: LinearLayout
    private lateinit var pageText: TextView
    private var page = 0
    private var rows: List<Pair<View, ShoppingItem>> = emptyList()
    private val knob by lazy { KnobFocus(view, RowsKnob()) }
    private var unsub: (() -> Unit)? = null

    override fun build(): View {
        val root = Ui.horizontal(c, Gravity.TOP)
        root.setPadding(Ui.u(24), Ui.u(6), Ui.u(24), Ui.u(18))

        val left = Ui.vertical(c)
        val actions = Ui.horizontal(c)
        actions.addView(Ui.button(c, tr("Ajouter un article"), Ui.Style.SECONDARY, Icon.Kind.PLUS, height = 56, textSize = 18f) { askOwn() })
        clearButton = Ui.button(c, tr("Retirer les cochés"), Ui.Style.SECONDARY, Icon.Kind.TRASH, height = 56, textSize = 18f) { store.clearChecked() }
        actions.addView(clearButton, Ui.lp(Ui.WRAP, Ui.WRAP, l = 12))
        left.addView(actions)

        chipsRow = Ui.horizontal(c)
        chipScroller = HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(chipsRow)
        }
        left.addView(chipScroller, Ui.lp(t = 12))

        listBox = Ui.vertical(c)
        scroll = Ui.scroll(c, listBox)
        scroll.isVerticalScrollBarEnabled = true
        val card = FrameLayout(c)
        card.background = Ui.round(Ui.SURFACE, 24f)
        card.setPadding(Ui.u(12), Ui.u(8), Ui.u(12), Ui.u(8))
        card.addView(scroll, Ui.flp())
        left.addView(card, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f).apply { topMargin = Ui.u(12) })
        root.addView(left, LinearLayout.LayoutParams(0, Ui.MATCH, 1f).apply { rightMargin = Ui.u(24) })

        val right = Ui.vertical(c, Gravity.CENTER_HORIZONTAL)
        qr = QrView(c)
        // Le code prend la hauteur qui reste : pendant une cuisson la barre du bas en retire, et le
        // texte comme les flèches doivent rester à l'écran.
        right.addView(Square(c).apply { addView(qr, Ui.flp()) }, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        qrHint = Ui.text(c, "", 16f, Ui.TEXT2).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.1f)
        }
        right.addView(qrHint, Ui.lp(t = 12))
        checklistButton = Ui.button(c, tr("En faire une liste à cocher"), Ui.Style.SECONDARY, Icon.Kind.INFO, height = 46, textSize = 16f, padH = 16) { showChecklistHelp() }
        right.addView(checklistButton, Ui.lp(Ui.WRAP, Ui.WRAP, t = 8))
        pager = Ui.horizontal(c, Gravity.CENTER)
        pageText = Ui.text(c, "", 18f, Ui.TEXT, Ui.MEDIUM).apply { gravity = Gravity.CENTER; minWidth = Ui.u(70); setPadding(Ui.u(10), 0, Ui.u(10), 0) }
        pager.addView(pageButton(Icon.Kind.BACK, tr("Code précédent")) { turnPage(-1) })
        pager.addView(pageText)
        pager.addView(pageButton(Icon.Kind.CHEVRON, tr("Code suivant")) { turnPage(1) })
        right.addView(pager, Ui.lp(Ui.WRAP, Ui.WRAP, t = 6))
        root.addView(right, LinearLayout.LayoutParams(Ui.u(QR_SIZE), Ui.MATCH))

        // Un toucher de l'écran efface le cadre de la molette.
        val watch = TouchWatch(c) { knob.hide() }
        watch.addView(root, Ui.flp())
        return watch
    }

    private fun pageButton(icon: Icon.Kind, label: String, onClick: () -> Unit): View {
        val b = FrameLayout(c)
        b.addView(Icon(c, icon, Ui.TEXT), Ui.flp(Ui.u(22), Ui.u(22), Gravity.CENTER))
        b.background = Ui.pressable(Ui.round(Ui.SURFACE2, 26f, Ui.STROKE, 1f), 26f)
        b.contentDescription = label
        b.isClickable = true
        b.setOnClickListener { onClick() }
        b.layoutParams = LinearLayout.LayoutParams(Ui.u(52), Ui.u(52))
        return b
    }

    private fun turnPage(by: Int) {
        page += by
        renderCode()
    }

    override fun onShow() {
        render()
        unsub = store.listen { render() }
    }

    override fun onHide() {
        knob.reset()
        unsub?.invoke()
        unsub = null
    }

    private fun render() {
        val list = store.shopping
        renderChips(list)
        listBox.removeAllViews()
        val shown = list.shown
        val made = ArrayList<Pair<View, ShoppingItem>>()
        if (shown.isEmpty()) {
            listBox.addView(Ui.text(c, tr("La liste de courses est vide.\nAjoutez les ingrédients d'une recette depuis sa fiche, ou ceux de toute la semaine depuis le planning."),
                18f, Ui.TEXT2).apply { setLineSpacing(0f, 1.15f) }, Ui.lp(l = 12, t = 14, r = 12))
        }
        for ((i, item) in shown.withIndex()) {
            if (i > 0) listBox.addView(Ui.divider(c))
            val row = row(item)
            listBox.addView(row)
            made += row to item
        }
        rows = made
        Ui.setButtonEnabled(clearButton, list.items.any { it.checked })
        renderCode()
        a.refreshTitle()
        // La molette garde sa place quand la liste est refaite (une ligne cochée descend).
        if (knob.shown) {
            if (knob.index in rows.indices) knob.turn(0) else knob.reset()
        }
    }

    /** Les recettes présentes dans la liste ; la croix retire ce que la recette apportait. */
    private fun renderChips(list: ShoppingList) {
        chipsRow.removeAllViews()
        val recipes = list.recipes()
        chipScroller.visibility = if (recipes.isEmpty()) View.GONE else View.VISIBLE
        for ((i, r) in recipes.withIndex()) {
            val (id, title) = r
            val chip = Ui.horizontal(c)
            chip.setPadding(Ui.u(16), 0, Ui.u(4), 0)
            chip.background = Ui.round(Ui.SURFACE2, 40f, Ui.STROKE, 1f)
            chip.addView(Ui.ellipsize(Ui.text(c, title, 16f, Ui.TEXT, Ui.MEDIUM)).apply { maxWidth = Ui.u(240) })
            val remove = FrameLayout(c)
            remove.addView(Icon(c, Icon.Kind.CLOSE, Ui.TEXT2), Ui.flp(Ui.u(18), Ui.u(18), Gravity.CENTER))
            remove.background = Ui.pressable(Ui.round(0, 22f), 22f)
            remove.contentDescription = tr("Retirer « %s » de la liste", title)
            remove.isClickable = true
            remove.setOnClickListener {
                a.confirm(tr("Retirer cette recette de la liste ?"), tr("Les ingrédients de « %s » sont retirés de la liste de courses.", title),
                    tr("Retirer"), icon = Icon.Kind.CART) { store.removeRecipe(id) }
            }
            chip.addView(remove, LinearLayout.LayoutParams(Ui.u(44), Ui.u(44)))
            chipsRow.addView(chip, Ui.lp(Ui.WRAP, Ui.WRAP, l = if (i > 0) 8 else 0))
        }
    }

    /** Case, quantité dans une colonne fixe, nom, et dessous les recettes qui le demandent. */
    private fun row(item: ShoppingItem): View {
        val r = Ui.horizontal(c, Gravity.CENTER_VERTICAL)
        r.minimumHeight = Ui.u(60)
        r.setPadding(Ui.u(12), Ui.u(6), Ui.u(12), Ui.u(6))
        r.background = Ui.pressable(Ui.round(0, 16f), 16f)
        val box = FrameLayout(c)
        box.background = if (item.checked) Ui.round(Ui.ACCENT, 10f) else Ui.round(0, 10f, Ui.TEXT3, 2f)
        if (item.checked) box.addView(Icon(c, Icon.Kind.CHECK, Ui.ON_ACCENT), Ui.flp(Ui.u(22), Ui.u(22), Gravity.CENTER))
        r.addView(box, LinearLayout.LayoutParams(Ui.u(32), Ui.u(32)).apply { rightMargin = Ui.u(16) })
        val ink = if (item.checked) Ui.TEXT3 else Ui.TEXT
        val quantities = item.quantities
        if (quantities.isNotEmpty()) {
            // Une quantité : sur une ligne, rapetissée au besoin. Plusieurs (« 250 g » et « 1 c. à s. ») : l'une sous l'autre.
            val q: TextView = if (quantities.size == 1) Ui.fitText(c, 20f, 14f, ink, Ui.LIGHT)
                else Ui.text(c, "", 16f, ink, Ui.LIGHT).apply { setLineSpacing(0f, 1.05f) }
            q.text = quantities.joinToString("\n+ ")
            r.addView(q, LinearLayout.LayoutParams(Ui.u(120), Ui.WRAP).apply { rightMargin = Ui.u(12) })
        }
        val col = Ui.vertical(c)
        val name = Ui.ellipsize(Ui.text(c, item.name, 19f, ink), 2)
        if (item.checked) name.paintFlags = name.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        col.addView(name)
        val titles = item.titles
        if (titles.isNotEmpty()) col.addView(Ui.ellipsize(Ui.text(c, titles.joinToString(", "), 14f, Ui.TEXT3)), Ui.lp(t = 1))
        r.addView(col, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        r.contentDescription = item.line
        r.isClickable = true
        r.setOnClickListener { store.toggle(item.key) }
        return r
    }

    /** Ce qui reste à acheter, en un code ; une longue liste en plusieurs, pour que chacun reste lisible. */
    private fun renderCode() {
        val pages = store.shopping.codes(QR_BYTES)
        page = page.coerceIn(0, maxOf(0, pages.size - 1))
        val text = pages.getOrNull(page)
        qr.code = if (text == null) null else try {
            // Niveau L : un code affiché sur un écran n'est jamais abîmé ; moins de modules, plus gros.
            QrCode.encode(text, QrCode.ErrorCorrection.L)
        } catch (t: Throwable) {
            null
        }
        qrHint.text = if (text == null) tr("Le code de la liste apparaît ici dès qu'il reste quelque chose à acheter.")
            else tr("Scannez ce code avec le téléphone.")
        checklistButton.visibility = if (text == null) View.GONE else View.VISIBLE
        pager.visibility = if (pages.size > 1) View.VISIBLE else View.GONE
        pageText.text = tr("Code %d sur %d", page + 1, pages.size)
        Ui.setButtonEnabled(pager.getChildAt(0), page > 0)
        Ui.setButtonEnabled(pager.getChildAt(2), page < pages.size - 1)
    }

    /**
     * Par où faire du texte du code une liste à cocher, sur un iPhone et sur un téléphone Android. Beaucoup de
     * téléphones ne proposent, pour un code qui porte du texte, que de le chercher sur le web : la carte dit
     * aussi par où le copier. Tout se passe sur le téléphone, le robot n'envoie rien.
     */
    private fun showChecklistHelp() {
        val card = Ui.card(a, 28f, Ui.SURFACE2)
        card.setPadding(Ui.u(32), Ui.u(22), Ui.u(32), Ui.u(22))
        card.addView(Ui.text(a, tr("En faire une liste à cocher"), 24f, Ui.TEXT, Ui.MEDIUM))
        fun column(title: String, steps: String): View {
            val col = Ui.vertical(a)
            col.addView(Ui.text(a, title, 18f, Ui.ACCENT, Ui.MEDIUM))
            col.addView(Ui.text(a, steps, 16f, Ui.TEXT).apply { setLineSpacing(0f, 1.15f) }, Ui.lp(t = 6))
            return col
        }
        val columns = Ui.horizontal(a, Gravity.TOP)
        columns.addView(column("iPhone", tr("1. Centre de contrôle : ouvrez le lecteur de codes, lisez le code et copiez le texte affiché. L'appareil photo ne propose souvent qu'une recherche.\n2. Notes : créez une note et collez le texte.\n3. Sélectionnez toutes les lignes, puis touchez le bouton de liste à cocher.")),
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(28) })
        columns.addView(column("Android", tr("1. Lisez le code avec l'appareil photo ou Google Lens et copiez le texte.\n2. Google Keep : créez une note et collez le texte.\n3. Touchez « + » en bas à gauche, puis les cases à cocher.")),
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        card.addView(columns, Ui.lp(t = 14))
        card.addView(Ui.text(a, tr("Plusieurs codes : collez-les l'un après l'autre dans la même note, et ne faites la liste à cocher qu'à la fin."), 16f, Ui.TEXT2).apply {
            setLineSpacing(0f, 1.15f)
        }, Ui.lp(t = 14))
        val buttons = Ui.horizontal(a, Gravity.END or Gravity.CENTER_VERTICAL)
        buttons.addView(Ui.button(a, tr("Fermer"), Ui.Style.PRIMARY, Icon.Kind.CHECK, height = 54, textSize = 18f) { a.closeOverlay() })
        card.addView(buttons, Ui.lp(t = 14))
        a.showOverlay(card, 840, spareMachineBar = true)
        // Molette : appuyer referme la carte.
        a.overlayKnob = MainActivity.OverlayKnob({ }, { a.closeOverlay() })
    }

    private fun askOwn() {
        val input = EditText(c).apply {
            hint = tr("Essuie-tout, pain…")
            setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.uf(20f))
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.TEXT3)
            background = Ui.round(Ui.SURFACE, 16f, Ui.STROKE, 1f)
            setPadding(Ui.u(16), Ui.u(10), Ui.u(16), Ui.u(10))
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 1
            filters = arrayOf(android.text.InputFilter.LengthFilter(ShoppingList.MAX_OWN))
        }
        fun finish() {
            val text = ShoppingList.clean(input.text.toString())
            if (text.isEmpty()) return
            if (!store.addOwn(text)) a.toast(tr("Déjà dans la liste"))
            a.closeOverlay()
        }
        input.setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_DONE) { finish(); true } else false }
        val buttons = Ui.horizontal(c, Gravity.END or Gravity.CENTER_VERTICAL)
        buttons.addView(Ui.button(c, tr("Annuler"), Ui.Style.GHOST, height = 50, textSize = 17f) { a.closeOverlay() })
        buttons.addView(Ui.spacer(c, w = 12))
        buttons.addView(Ui.button(c, tr("Ajouter"), Ui.Style.PRIMARY, Icon.Kind.CHECK, height = 50, textSize = 17f) { finish() })
        Ui.showInputOverlay(a, tr("Ajouter un article"), input) {
            addView(input, Ui.lp(t = 8, b = 10))
            addView(buttons)
        }
    }

    /** La molette : tourner passe d'une ligne à l'autre, appuyer coche ou décoche. */
    private inner class RowsKnob : KnobFocus.Slots {
        override val size: Int get() = rows.size
        override fun start(): Int = if (rows.isEmpty()) -1 else 0
        override fun usable(i: Int): Boolean = i in rows.indices
        override fun mark(i: Int, on: Boolean) {
            val row = rows.getOrNull(i)?.first ?: return
            KnobFocus.frame(row, on, 16f)
            if (on) scroll.post { scroll.requestChildRectangleOnScreen(row, android.graphics.Rect(0, 0, row.width, row.height), false) }
        }
        override fun activate(i: Int) {
            rows.getOrNull(i)?.first?.performClick()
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

    /** Un carré, du plus petit des deux côtés qu'on lui laisse. */
    private class Square(c: Context) : FrameLayout(c) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val side = MeasureSpec.makeMeasureSpec(minOf(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec)), MeasureSpec.EXACTLY)
            super.onMeasure(side, side)
        }
    }

    companion object {
        /** Côté du code, et largeur de sa colonne ; moins haut quand la barre de cuisson est là. */
        const val QR_SIZE = 380
        /**
         * Octets par code : jusqu'à la version 15 (77 modules, 520 octets au niveau L), soit des
         * modules de 4 pixels sur l'écran du robot (3 pendant une cuisson), faciles à lire pour un téléphone.
         */
        const val QR_BYTES = 500
    }
}
