package app.toque.ui

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import app.toque.core.i18n.tr
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepMachine

/**
 * Les étapes qui viennent, pendant une recette guidée : la suivante sur une ligne, toutes les autres dans une
 * liste. À lire seulement : rien ne démarre et l'étape en cours ne change pas.
 */
object NextSteps {
    /** L'étape [i] en une ligne : ce qu'on pèse, sinon son texte ; vide après la dernière. */
    fun line(r: Recipe, i: Int, machine: (Int) -> StepMachine?): String {
        val s = r.steps.getOrNull(i) ?: return ""
        val w = s.weigh
        return if (w != null && weighName(s).isNotEmpty()) "${w.grams} g · ${weighName(s)}"
        else s.text.trim().replace(Regex("\\s+"), " ").ifEmpty { machine(i)?.summary.orEmpty() }
    }

    /**
     * Ce qu'on pèse ; vide si l'étiquette n'est que le début du texte de l'étape (recettes Lidl) : la phrase est déjà
     * écrite. Les nombres ne comptent pas (portions, quantités adaptées).
     */
    private fun weighName(s: Step): String {
        val label = s.weigh?.label?.trim().orEmpty()
        fun plain(t: String) = t.lowercase().replace(Regex("[\\d.,/½¼¾⅓⅔\\s]+"), " ").trim()
        return if (plain(s.text).startsWith(plain(label))) "" else label
    }

    /** Étapes après [index] ; [machine] : le réglage qui partira (adapté compris). */
    fun show(a: MainActivity, r: Recipe, index: Int, machine: (Int) -> StepMachine?) {
        val card = Ui.card(a, 28f, Ui.SURFACE2)
        card.setPadding(Ui.u(32), Ui.u(24), Ui.u(32), Ui.u(22))
        card.addView(Ui.text(a, tr("Étapes suivantes"), 26f, Ui.TEXT, Ui.MEDIUM))
        val list = Ui.vertical(a)
        for (i in index + 1 until r.steps.size) {
            if (i > index + 1) list.addView(Ui.divider(a))
            list.addView(row(a, r, i, machine(i)))
        }
        val scroll = MaxHeightScroll(a, Ui.u(600) - a.machineBarSpace() - Ui.u(230))
        scroll.isVerticalScrollBarEnabled = true
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        scroll.addView(list)
        card.addView(scroll, Ui.lp(t = 10))
        val buttons = Ui.horizontal(a, Gravity.END or Gravity.CENTER_VERTICAL)
        buttons.addView(Ui.button(a, tr("Fermer"), Ui.Style.SECONDARY, height = 60, textSize = 19f) { a.closeOverlay() }, Ui.lp(Ui.u(170), Ui.WRAP))
        card.addView(buttons, Ui.lp(t = 14))
        a.showOverlay(card, 760, spareMachineBar = true)
        a.overlayKnob = MainActivity.OverlayKnob({ d -> scroll.smoothScrollBy(0, d * Ui.u(120)) }, { a.closeOverlay() })
    }

    private fun row(a: MainActivity, r: Recipe, i: Int, m: StepMachine?): View {
        val s = r.steps[i]
        val row = Ui.horizontal(a, Gravity.TOP)
        row.setPadding(0, Ui.u(10), 0, Ui.u(10))
        row.addView(Ui.text(a, "${i + 1}", 20f, Ui.TEXT3, Ui.MEDIUM), LinearLayout.LayoutParams(Ui.u(44), Ui.WRAP))
        val col = Ui.vertical(a)
        val name = weighName(s)
        // Le poids seul n'apprend rien quand le texte le donne déjà (sauf adapté : il est en couleur).
        s.weigh?.takeIf { it.originalGrams > 0 || name.isNotEmpty() || !Regex("(?<!\\d)${it.grams}(?!\\d)").containsMatchIn(s.text) }?.let { w ->
            col.addView(Ui.text(a, "${w.grams} g" + if (name.isEmpty()) "" else " · $name", 19f, if (w.originalGrams > 0) Ui.ACCENT else Ui.COOL, Ui.MEDIUM))
        }
        if (s.text.isNotBlank()) col.addView(Ui.text(a, s.text.trim(), 18f, Ui.TEXT).apply { setLineSpacing(0f, 1.1f) })
        if (m != null) col.addView(Ui.text(a, m.summary, 16f, Ui.TEXT2), Ui.lp(t = 2))
        row.addView(col, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        return row
    }
}
