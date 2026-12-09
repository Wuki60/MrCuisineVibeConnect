package app.toque.ui.screens.settings

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import app.toque.ui.Icon
import app.toque.ui.MainActivity
import app.toque.ui.Ui

/**
 * Briques communes des pages de réglages : titres de groupe, lignes à interrupteur ou choix,
 * liens, filets séparateurs et listes déroulantes positionnées dans la zone visible.
 */
internal class SettingsUi(
    val a: MainActivity,
    private val overlayArea: () -> View,
) {
    val c: Context get() = a

    /** La liste déroulante ouverte, s'il y en a une : refermée quand on change de famille ou de source. */
    private var openList: PopupWindow? = null

    fun dismissOpenList() {
        openList?.dismiss()
    }

    /** Texte d'explication : gris clair, 16 px au moins, lisible à bout de bras. */
    fun hint(s: String): TextView =
        Ui.text(c, Ui.guillemets(s), 16f, Ui.TEXT2).apply { setLineSpacing(0f, 1.15f) }

    fun groupTitle(title: String): TextView = Ui.text(c, title, 14f, Ui.TEXT2, Ui.BOLD).apply {
        isAllCaps = true
        letterSpacing = 0.08f
    }

    /** Titre d'un groupe de réglages dans une page, séparé du groupe d'avant par un trait. */
    fun group(page: LinearLayout, title: String, separated: Boolean = page.childCount > 0) {
        if (separated) line(page)
        page.addView(groupTitle(title), Ui.lp(t = 14, b = 2))
    }

    /** Trait fin entre deux réglages. */
    fun line(page: LinearLayout) {
        page.addView(Ui.divider(c), LinearLayout.LayoutParams(Ui.MATCH, maxOf(1, Ui.u(1))))
    }

    /** Une ligne de réglage : ce qu'on règle à gauche, la commande à droite. */
    fun setting(left: View, right: View, width: Int = Ui.WRAP, height: Int = Ui.WRAP): LinearLayout {
        val row = Ui.horizontal(c)
        row.minimumHeight = Ui.u(52)
        row.addView(left, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(16) })
        row.addView(right, LinearLayout.LayoutParams(width, height))
        return row
    }

    /** Un choix dans une liste : son nom à gauche, la liste à droite ([width] en pixels de référence). */
    fun choice(label: String, list: View, width: Int = 340): LinearLayout =
        setting(Ui.text(c, label, 18f, Ui.TEXT), list, Ui.u(width), Ui.u(52))

    /** Lien vers un autre écran, en case (deux par ligne dans « Avancé »). */
    fun tile(label: String, onClick: () -> Unit): LinearLayout {
        val row = Ui.horizontal(c)
        row.setPadding(Ui.u(16), 0, Ui.u(12), 0)
        row.addView(
            Ui.fitText(c, 18f, 14f, Ui.TEXT).apply { text = label },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(8) },
        )
        row.addView(Icon(c, Icon.Kind.CHEVRON, Ui.TEXT2), LinearLayout.LayoutParams(Ui.u(20), Ui.u(20)))
        row.background = Ui.pressable(Ui.round(Ui.SURFACE2, 16f, Ui.STROKE, 1f), 16f)
        row.isClickable = true
        row.setOnClickListener { onClick() }
        return row
    }

    fun toggle(label: String, initial: Boolean, onChange: (Boolean) -> Unit): LinearLayout =
        Ui.switchRow(c, label, initial, onChange)

    fun link(label: String, onClick: () -> Unit): LinearLayout {
        val row = Ui.horizontal(c)
        row.setPadding(0, Ui.u(14), 0, Ui.u(14))
        row.addView(Ui.text(c, label, 18f, Ui.TEXT), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        row.addView(Icon(c, Icon.Kind.CHEVRON, Ui.TEXT3), LinearLayout.LayoutParams(Ui.u(20), Ui.u(20)))
        row.background = Ui.pressable(Ui.round(0, 8f), 8f)
        row.isClickable = true
        row.setOnClickListener { onClick() }
        return row
    }

    /**
     * Menu déroulant : la valeur choisie, et la liste qui s'ouvre sous la case, ou au-dessus quand la place
     * manque en dessous (voir [listPlace]). Android 6 l'ouvrait toujours en dessous : une case en bas de page
     * ne montrait qu'un choix, le reste hors de l'écran.
     */
    fun dropdown(options: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit): View {
        val box = Ui.horizontal(c)
        box.setPadding(Ui.u(16), 0, Ui.u(14), 0)
        box.background = Ui.pressable(Ui.round(Ui.SURFACE2, 16f, Ui.STROKE, 1f), 16f)
        var current = selected
        fun labelOf(code: String) = options.firstOrNull { it.first == code }?.second ?: options.first().second
        val label = Ui.text(c, labelOf(current), 19f, Ui.TEXT)
        box.addView(label, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        box.addView(Icon(c, Icon.Kind.CHEVRON, Ui.TEXT2).apply { rotation = 90f }, LinearLayout.LayoutParams(Ui.u(22), Ui.u(22)))
        box.isClickable = true
        // Poser le doigt hors de la liste la ferme, y compris sur la case elle-même, qui reçoit aussi cet
        // appui : il faut s'en souvenir, sinon le même appui la rouvre aussitôt.
        var shown: PopupWindow? = null
        var boxDownAt = 0L
        var closedByDownAt = -1L
        box.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) boxDownAt = e.downTime
            false
        }
        box.setOnClickListener {
            shown?.let {
                if (it.isShowing) {
                    it.dismiss()
                    return@setOnClickListener
                }
            }
            if (closedByDownAt == boxDownAt) {
                closedByDownAt = -1L
                return@setOnClickListener
            }
            val list = Ui.vertical(c)
            list.setPadding(0, Ui.u(6), 0, Ui.u(6))
            val scroll = ScrollView(c).apply {
                addView(list)
                background = Ui.round(Ui.SURFACE3, 16f, Ui.STROKE, 1f)
            }
            val popup = PopupWindow(scroll, box.width, ViewGroup.LayoutParams.WRAP_CONTENT, false)
            var chosen: View? = null
            for ((code, name) in options) {
                val row = Ui.text(c, name, 19f, if (code == current) Ui.ACCENT_INK else Ui.TEXT)
                if (code == current) chosen = row
                row.setPadding(Ui.u(16), Ui.u(14), Ui.u(16), Ui.u(14))
                row.background = Ui.pressable(Ui.round(0, 0f), 0f)
                row.isClickable = true
                row.setOnClickListener {
                    popup.dismiss()
                    if (code != current) {
                        // Le choix s'affiche tout de suite (avant, il fallait rouvrir les réglages).
                        current = code
                        label.text = labelOf(code)
                        onPick(code)
                    }
                }
                list.addView(row, Ui.lp(Ui.MATCH, Ui.WRAP))
            }
            popup.setBackgroundDrawable(ColorDrawable(0))
            popup.isOutsideTouchable = true
            popup.setTouchInterceptor { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) closedByDownAt = e.downTime
                false
            }
            popup.setOnDismissListener {
                if (shown === popup) shown = null
                if (openList === popup) openList = null
            }
            popup.elevation = Ui.uf(8f)
            // La liste reste dans la zone de l'écran des réglages : ni sur la barre du haut, ni hors de l'écran.
            scroll.measure(
                View.MeasureSpec.makeMeasureSpec(box.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val at = IntArray(2)
            box.getLocationInWindow(at)
            val areaView = overlayArea()
            val area = IntArray(2)
            areaView.getLocationInWindow(area)
            val (y, height) = listPlace(
                at[1],
                at[1] + box.height,
                minOf(scroll.measuredHeight, Ui.u(LIST_MAX)),
                area[1] + Ui.u(LIST_MARGIN),
                area[1] + areaView.height - Ui.u(LIST_MARGIN),
                Ui.u(6),
            )
            popup.height = height
            popup.showAtLocation(box, Gravity.TOP or Gravity.START, at[0], y)
            // Une liste plus longue que sa fenêtre s'ouvre sur le choix en cours, au milieu.
            val row = chosen
            if (row != null && scroll.measuredHeight > height)
                scroll.post { scroll.scrollTo(0, maxOf(0, row.top + row.height / 2 - height / 2)) }
            shown = popup
            openList = popup
        }
        return box
    }

    companion object {
        /** Hauteur la plus grande d'une liste déroulante (au-delà elle défile), et sa marge avec le bord de l'écran. */
        private const val LIST_MAX = 400
        private const val LIST_MARGIN = 8

        /**
         * Où ouvrir une liste déroulante haute de [wanted], pour une case allant de [anchorTop] à
         * [anchorBottom], dans la zone de [top] à [bottom] (tout en pixels, dans la fenêtre) : sous la case
         * si elle y tient ; sinon au-dessus si elle y tient ; sinon remontée juste assez pour finir en bas de
         * la zone (elle recouvre alors la case), et pas plus haute que la zone (elle défile).
         * @return le haut de la liste et sa hauteur.
         */
        internal fun listPlace(anchorTop: Int, anchorBottom: Int, wanted: Int, top: Int, bottom: Int, gap: Int): Pair<Int, Int> {
            val height = minOf(wanted, bottom - top).coerceAtLeast(0)
            val below = anchorBottom + gap
            val above = anchorTop - gap - height
            return when {
                below + height <= bottom -> below to height
                above >= top -> above to height
                else -> maxOf(top, bottom - height) to height
            }
        }
    }
}
