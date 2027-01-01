package app.toque.ui

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.toque.core.i18n.tr

/**
 * Side rail of the rail layout ([ThemePalette.Layout.RAIL]): the main places as line icons, the
 * current one marked by an accent bar. It only navigates between screens that exist in every theme,
 * and Home's rotary knob walks its cells too ([targets]), so nothing here is reachable by touch only.
 */
class SideRail(private val a: MainActivity) : LinearLayout(a) {
    enum class Item(val icon: Icon.Kind) {
        HOME(Icon.Kind.HOME), SEARCH(Icon.Kind.SEARCH), RECIPES(Icon.Kind.BOOK),
        COOK(Icon.Kind.POT), WEEK(Icon.Kind.CALENDAR), SETTINGS(Icon.Kind.SETTINGS);

        /** Read aloud and used by tests; the rail itself shows icons only. */
        val label: String
            get() = when (this) {
                HOME -> tr("Écran d'accueil")
                SEARCH -> tr("Rechercher")
                RECIPES -> tr("Recettes")
                COOK -> tr("Cuisson manuelle")
                WEEK -> tr("Planning")
                SETTINGS -> tr("Réglages")
            }
    }

    private class Cell(val box: FrameLayout, val bar: View, val icon: Icon)
    private val cells = LinkedHashMap<Item, Cell>()

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(Ui.SURFACE2)
        for (item in Item.values()) {
            val box = FrameLayout(a)
            val bar = View(a)
            bar.background = Ui.round(Ui.ACCENT, 1.5f)
            bar.visibility = View.INVISIBLE
            box.addView(bar, Ui.flp(Ui.u(3), Ui.u(32), Gravity.START or Gravity.CENTER_VERTICAL))
            val icon = Icon(a, item.icon, Ui.TEXT2)
            box.addView(icon, Ui.flp(Ui.u(26), Ui.u(26), Gravity.CENTER))
            box.background = Ui.pressable(Ui.round(0, 12f), 12f)
            box.contentDescription = item.label
            box.isClickable = true
            box.setOnClickListener { a.openPlace(item) }
            addView(box, LayoutParams(Ui.u(WIDTH), Ui.u(CELL)).apply { topMargin = Ui.u(3); bottomMargin = Ui.u(3) })
            cells[item] = Cell(box, bar, icon)
        }
    }

    /** Marks [item] as the place shown; null: none of them (a screen opened from one of them). */
    fun select(item: Item?) {
        for ((k, c) in cells) {
            val on = k == item
            c.bar.visibility = if (on) View.VISIBLE else View.INVISIBLE
            c.icon.color = if (on) Ui.ACCENT_INK else Ui.TEXT2
        }
    }

    /** The cells in reading order, for the rotary knob. */
    val targets: List<View> get() = cells.values.map { it.box }

    companion object {
        const val WIDTH = 64
        const val CELL = 56
    }
}
