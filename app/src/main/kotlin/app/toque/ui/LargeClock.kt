package app.toque.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.core.i18n.tr
import kotlin.random.Random

/**
 * L'écran de veille « Grande » : l'heure en grand, dans l'habit de l'accueil (son fond, son salut, la date). Le bol
 * chaud prend la place du salut ; les minuteurs de cuisine se rangent en bas, seulement quand il y en a.
 */
@SuppressLint("ViewConstructor")
internal class LargeClock(c: Context, private val greetingName: String, maxTimers: Int) : FrameLayout(c) {
    /** Un minuteur à montrer : son nom, ce qui lui reste, et s'il a fini. */
    class Timer(val name: String, val time: String, val ended: Boolean)
    private class Pill(val view: LinearLayout, val name: TextView, val time: TextView)

    private val content = FrameLayout(c)
    private val greeting = Ui.ellipsize(Ui.text(c, "", 36f, Ui.TEXT2, Ui.LIGHT))
    private val date = Ui.text(c, "", 36f, Ui.TEXT2)
    private val clock = Ui.text(c, "", 350f, Ui.TEXT, Ui.LIGHT)
    private val row = Ui.horizontal(c)
    private val pills = List(maxTimers) { pill() }

    init {
        background = Ui.background()
        val top = Ui.horizontal(c)
        top.addView(greeting, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(24) })
        top.addView(date)
        content.addView(top, LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.TOP).apply { setMargins(Ui.u(44), Ui.u(44), Ui.u(44), 0) })
        content.addView(clock, LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.CENTER))
        for ((i, p) in pills.withIndex()) row.addView(p.view, LinearLayout.LayoutParams(Ui.WRAP, Ui.u(54)).apply { if (i > 0) leftMargin = Ui.u(12) })
        content.addView(row, LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = Ui.u(36) })
        addView(content, Ui.flp())
    }

    private fun pill(): Pill {
        val v = Ui.horizontal(context, Gravity.CENTER_VERTICAL)
        v.background = Ui.round(Ui.SURFACE2, 27f)
        v.setPadding(Ui.u(22), 0, Ui.u(22), 0)
        val name = Ui.ellipsize(Ui.text(context, "", 24f, Ui.ACCENT_INK, Ui.MEDIUM)).apply { maxWidth = Ui.u(130) }
        v.addView(name, Ui.lp(Ui.WRAP, Ui.WRAP, r = 12))
        val time = Ui.text(context, "", 24f, Ui.TEXT, Ui.MEDIUM)
        v.addView(time)
        return Pill(v, name, time)
    }

    /** [hot] : la phrase du bol chaud, ou vide. */
    fun update(hot: String, timers: List<Timer>) {
        set(clock, WallClock.text())
        set(date, if (WallClock.known) MainActivity.today(year = true) else "")
        set(greeting, hot.ifEmpty { MainActivity.greeting(greetingName) })
        greeting.setTextColor(if (hot.isEmpty()) Ui.TEXT2 else Ui.WARN)
        for ((i, p) in pills.withIndex()) {
            val t = timers.getOrNull(i)
            p.view.visibility = if (t == null) View.GONE else View.VISIBLE
            if (t == null) continue
            set(p.name, t.name)
            set(p.time, t.time)
            p.time.setTextColor(if (t.ended) Ui.WARN else Ui.TEXT)
        }
    }

    /** Un peu à côté, pour ne pas marquer l'écran ; le fond reste. */
    fun move() {
        val d = Ui.u(MOVE)
        content.translationX = Random.nextInt(-d, d + 1).toFloat()
        content.translationY = Random.nextInt(-d, d + 1).toFloat()
    }

    private fun set(t: TextView, text: String) {
        if (t.text.toString() != text) t.text = text
    }

    private companion object {
        const val MOVE = 14
    }
}
