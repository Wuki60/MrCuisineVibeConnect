package app.toque.ui

import android.app.Activity
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.core.i18n.tr
import app.toque.core.machine.Verdict

/**
 * Contrôleur des fenêtres modales, des bandeaux de notification ([toast]) et du clavier virtuel.
 *
 * En mode plein écran immersif, Android ne réduit pas toujours le contenu au-dessus du clavier :
 * ce contrôleur mesure la zone réellement visible, remonte l'écran courant, les fenêtres modales et
 * les messages au-dessus du clavier, et referme le clavier lors d'un appui hors d'un champ.
 */
class OverlayController(
    private val a: MainActivity,
    private val root: FrameLayout,
    private val column: LinearLayout,
    private val overlay: FrameLayout,
    private val topBar: TopBar,
    private val machineBar: MachineBar,
    private val currentScreen: () -> Screen?,
    private val spareTimerAlarm: (Int) -> Unit,
    private val onImmersionNeeded: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val visibleFrame = Rect()
    private val rootLoc = IntArray(2)
    private val imm by lazy { a.getSystemService(Activity.INPUT_METHOD_SERVICE) as InputMethodManager }

    /** Hauteur du clavier virtuel à l'écran (0 quand il est fermé). */
    var keyboardHeight = 0
        private set

    /** Marge basse à appliquer dans [root] au-dessus du clavier (0 si [adjustResize] a déjà réduit [root]). */
    var keyboardMargin = 0
        private set

    /** Appelé quand le clavier s'ouvre ou se ferme pendant qu'une fenêtre modale est ouverte. */
    var overlayOnKeyboard: ((Boolean) -> Unit)? = null

    /** Bas de la partie de la fenêtre que le clavier laisse visible (les essais, sans clavier, le remplacent). */
    var visibleBottom: () -> Int = {
        a.window.decorView.getWindowVisibleDisplayFrame(visibleFrame)
        visibleFrame.bottom
    }

    /** Ce que fait la molette dans la fenêtre ouverte ; effacé quand elle se ferme. */
    var overlayKnob: MainActivity.OverlayKnob? = null

    val overlayShown: Boolean get() = overlay.visibility == View.VISIBLE

    /** La fenêtre ouverte laisse la barre machine (et son bouton Stop) hors du voile. */
    private var overlaySparesBar = false
    private var toastView: TextView? = null

    private var tapField: EditText? = null
    private var tapArmed = false
    private var tapX = 0f
    private var tapY = 0f

    /** Hauteur de la barre machine quand elle est affichée (à laisser libre), 0 sinon. */
    fun machineBarSpace(): Int =
        if (machineBar.visibility == View.VISIBLE) machineBar.height.takeIf { it > 0 } ?: Ui.u(MachineBar.HEIGHT) else 0

    private fun setBottomMargin(v: View, want: Int) {
        val lp = v.layoutParams as FrameLayout.LayoutParams
        if (lp.bottomMargin != want) {
            lp.bottomMargin = want
            v.layoutParams = lp
        }
    }

    /**
     * Marge basse de l'écran au-dessus du clavier. Sous une fenêtre ouverte, l'écran du dessous ne bouge pas
     * (c'est la fenêtre qui se place au-dessus du clavier), sauf quand la barre machine est affichée : son
     * bouton Stop reste toujours au-dessus du clavier.
     */
    private fun columnKeyboardMargin(): Int = if (overlayShown && machineBarSpace() == 0) 0 else keyboardMargin

    fun spareMachineBar() {
        val bottom = machineBarSpace()
        setBottomMargin(column, columnKeyboardMargin())
        spareTimerAlarm(keyboardMargin + bottom)
        if (overlayShown) setBottomMargin(overlay, keyboardMargin + if (overlaySparesBar) bottom else 0)
        toastView?.let { setBottomMargin(it, maxOf(Ui.u(110), keyboardMargin + bottom + Ui.u(16))) }
    }

    /**
     * Mesure la zone réellement visible ([getWindowVisibleDisplayFrame]) pour remonter l'écran,
     * les fenêtres modales et les messages au-dessus du clavier, et proposer de le masquer.
     */
    fun updateKeyboardInset() {
        // Appelé à chaque mise en page de l'écran (plusieurs fois par seconde pendant une cuisson) : sans champ de
        // saisie ni clavier ouvert, rien à mesurer, et la zone visible n'est pas demandée au système.
        if (keyboardHeight == 0 && a.window.currentFocus !is EditText) return
        val decorH = a.window.decorView.height
        if (decorH <= 0 || root.height <= 0) return
        val visible = visibleBottom()
        val rawKb = (decorH - visible).coerceAtLeast(0)
        val kb = if (rawKb > Ui.u(90)) rawKb else 0
        val margin = if (kb > 0) {
            root.getLocationInWindow(rootLoc)
            (rootLoc[1] + root.height - visible).coerceAtLeast(0)
        } else 0
        if (kb == keyboardHeight && margin == keyboardMargin) return
        val wasShown = keyboardHeight > 0
        keyboardHeight = kb
        keyboardMargin = margin
        val nowShown = kb > 0
        topBar.setKeyboardVisible(nowShown && !overlayShown)
        spareMachineBar()
        if (wasShown != nowShown) {
            // L'écran sous une fenêtre ouverte ne se resserre pas pour un clavier qui sert à la fenêtre.
            if (!nowShown || !overlayShown) currentScreen()?.onKeyboard(nowShown)
            overlayOnKeyboard?.invoke(nowShown)
            if (!nowShown) onImmersionNeeded()
        }
        if (nowShown) (a.currentFocus as? EditText)?.let { f ->
            f.post { f.bringPointIntoView(f.selectionEnd.coerceAtLeast(0)) }
        }
    }

    fun showKeyboard(field: View, afterPost: (() -> Unit)? = null) {
        field.requestFocus()
        field.post {
            imm.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
            afterPost?.invoke()
        }
    }

    fun hideKeyboard() {
        // Le champ en cours est demandé à la fenêtre : les essais ne le suivent que par elle.
        val focused = a.window.currentFocus
        val token = focused?.windowToken ?: a.window.decorView.windowToken
        imm.hideSoftInputFromWindow(token, 0)
        if (focused is EditText) {
            focused.clearFocus()
            root.requestFocus()
        }
        // Une fenêtre ouverte apprend tout de suite que son clavier part, sans attendre qu'Android le
        // constate : elle se replace pendant qu'il se referme, pas après.
        if (keyboardHeight > 0) overlayOnKeyboard?.invoke(false)
    }

    /** Hauteur dont dispose une fenêtre ouverte quand le clavier est fermé (la barre machine épargnée, s'il y a lieu). */
    fun overlayRoom(): Int = root.height - (if (overlaySparesBar) machineBarSpace() else 0)

    fun noteTap(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tapField = a.window.currentFocus as? EditText
                tapArmed = tapField != null || keyboardHeight > 0
                tapX = event.x
                tapY = event.y
            }
            MotionEvent.ACTION_CANCEL -> tapArmed = false
        }
    }

    /**
     * Ce robot n'a pas de bouton Retour, donc rien pour refermer le clavier : un appui bref ailleurs que sur
     * un champ le referme, sur une page comme dans une fenêtre ouverte (sa carte, le voile autour). Un
     * bouton garde son effet et décide lui-même ; une ligne de liste aussi. Faire défiler ne le referme pas.
     */
    fun closeKeyboardAfterTapOutside(up: MotionEvent) {
        if (!tapArmed) return
        tapArmed = false
        val field = tapField
        tapField = null
        val slop = ViewConfiguration.get(a).scaledTouchSlop
        if (Math.abs(up.x - tapX) > slop || Math.abs(up.y - tapY) > slop) return
        // L'appui a donné la main à un autre champ : le clavier sert encore.
        val now = a.window.currentFocus
        if (now is EditText && now !== field) return
        var v: View? = viewAt(a.window.decorView, tapX, tapY)
        while (v != null) {
            if (v is EditText) return
            // Le voile d'une fenêtre ouverte : rien à y presser, même s'il écoute les appuis pour se fermer.
            if (v === overlay) break
            if (v.hasOnClickListeners() || v.parent is AdapterView<*>) return
            v = v.parent as? View
        }
        hideKeyboard()
    }

    /** La vue affichée sous le point ([x], [y] dans le repère du parent de [v]), la plus au-dessus. */
    private fun viewAt(v: View, x: Float, y: Float): View? {
        // Là où la vue est dessinée : sa place, plus son décalage (une carte qui glisse).
        if (v.visibility != View.VISIBLE || x < v.x || x >= v.x + v.width || y < v.y || y >= v.y + v.height) return null
        if (v is ViewGroup) {
            val cx = x - v.x + v.scrollX
            val cy = y - v.y + v.scrollY
            for (i in v.childCount - 1 downTo 0) viewAt(v.getChildAt(i), cx, cy)?.let { return it }
        }
        return v
    }

    fun toast(message: String, color: Int = Ui.TEXT) {
        toastView?.let { root.removeView(it) }
        val t = Ui.text(a, message, 19f, color, Ui.MEDIUM)
        t.setPadding(Ui.u(24), Ui.u(14), Ui.u(24), Ui.u(14))
        t.background = Ui.round(Ui.SURFACE3, 40f, Ui.STROKE, 1f)
        t.gravity = Gravity.CENTER
        t.maxWidth = Ui.u(820)
        val lp = Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        lp.bottomMargin = maxOf(Ui.u(110), keyboardMargin + machineBarSpace() + Ui.u(16))
        root.addView(t, lp)
        toastView = t
        t.alpha = 0f
        t.animate().alpha(1f).setDuration(150).start()
        main.postDelayed({
            if (toastView === t) {
                t.animate().alpha(0f).setDuration(200).withEndAction {
                    root.removeView(t)
                    if (toastView === t) toastView = null
                }.start()
            }
        }, 3_200)
    }

    fun refusal(v: Verdict) {
        if (!v.ok) toast(v.message, Ui.WARN)
    }

    /**
     * Affiche une carte modale au centre de l'écran. [spareMachineBar] : la barre machine reste hors du voile
     * (son bouton Stop reste à portée) quand un programme tourne.
     */
    fun showOverlay(card: View, width: Int = 640, dismissOnScrim: Boolean = true, spareMachineBar: Boolean = false) {
        // Avant de refermer le clavier : la fenêtre d'avant, qu'on remplace, n'a plus à suivre son départ.
        overlayOnKeyboard = null
        hideKeyboard()
        overlayKnob = null
        overlaySparesBar = spareMachineBar
        column.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        topBar.setKeyboardVisible(false)
        overlay.removeAllViews()
        overlay.setBackgroundColor(Ui.SCRIM)
        overlay.isClickable = true
        overlay.setOnClickListener { if (dismissOnScrim) closeOverlay() }
        card.isClickable = true
        overlay.addView(card, Ui.flp(Ui.u(width), Ui.WRAP, Gravity.CENTER))
        overlay.visibility = View.VISIBLE
        spareMachineBar()
        overlay.alpha = 0f
        overlay.animate().alpha(1f).setDuration(120).start()
    }

    fun closeOverlay() {
        // Avant de refermer le clavier : la fenêtre s'en va, elle n'a plus à suivre son départ.
        overlayOnKeyboard = null
        if (keyboardHeight > 0 || a.currentFocus is EditText) hideKeyboard()
        overlay.visibility = View.GONE
        overlay.removeAllViews()
        overlayKnob = null
        overlaySparesBar = false
        column.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        topBar.setKeyboardVisible(false)
        spareMachineBar()
    }

    /** Dialogue de confirmation. */
    fun confirm(
        title: String,
        message: String,
        yes: String,
        no: String = tr("Annuler"),
        danger: Boolean = false,
        icon: Icon.Kind = Icon.Kind.WARNING,
        spareMachineBar: Boolean = false,
        onYes: () -> Unit,
    ) {
        val card = Ui.card(a, 28f, Ui.SURFACE2)
        card.setPadding(Ui.u(32), Ui.u(28), Ui.u(32), Ui.u(26))
        val head = Ui.horizontal(a)
        head.addView(Icon(a, icon, if (danger) Ui.DANGER else Ui.ACCENT_INK), LinearLayout.LayoutParams(Ui.u(34), Ui.u(34)).apply { rightMargin = Ui.u(14) })
        head.addView(Ui.text(a, title, 26f, Ui.TEXT, Ui.MEDIUM))
        card.addView(head)
        card.addView(Ui.text(a, message, 19f, Ui.TEXT2).apply { setLineSpacing(0f, 1.2f) }, Ui.lp(t = 16, b = 26))
        val row = Ui.horizontal(a, Gravity.END or Gravity.CENTER_VERTICAL)
        row.addView(Ui.button(a, no, Ui.Style.GHOST, height = 60) { closeOverlay() })
        row.addView(Ui.spacer(a, w = 14))
        row.addView(Ui.button(a, yes, if (danger) Ui.Style.DANGER else Ui.Style.PRIMARY, height = 60) {
            closeOverlay()
            onYes()
        })
        card.addView(row)
        showOverlay(card, 680, spareMachineBar = spareMachineBar)
    }

    fun dispose() {
        main.removeCallbacksAndMessages(null)
    }
}
