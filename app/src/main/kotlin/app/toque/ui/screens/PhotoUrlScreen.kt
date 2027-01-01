package app.toque.ui.screens

import android.os.SystemClock
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.toque.Prefs
import app.toque.ai.AiKeyReceiver
import app.toque.core.ai.AiKeyOffer
import app.toque.core.ai.AiKeyPageTexts
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.qr.QrCode
import app.toque.ui.Icon
import app.toque.ui.MainActivity
import app.toque.ui.QrView
import app.toque.ui.Screen
import app.toque.ui.Standby
import app.toque.ui.Ui

/**
 * L'adresse des photos de la veille. Elle est longue : le chemin court est de la coller sur son téléphone
 * (QR code à gauche, le même que pour une clé API, voir [AiKeyReceiver]) ; la saisie sur le robot reste possible.
 * Dans les deux cas elle est essayée avant d'être gardée.
 */
internal class PhotoUrlScreen(a: MainActivity) : Screen(a) {
    override val title = tr("Adresse des photos")
    private enum class Code { STARTING, SHOWN, EXPIRED, NO_WIFI }

    private lateinit var qr: QrView
    private lateinit var qrMessage: TextView
    private lateinit var validTime: TextView
    private lateinit var newCode: View
    private lateinit var input: EditText
    private lateinit var save: View
    private lateinit var scroll: ScrollView
    private var receiver: AiKeyReceiver? = null
    private var code = Code.STARTING
    private var until = 0L
    private var trying = false
    private var active = false
    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            if (code == Code.SHOWN && SystemClock.elapsedRealtime() >= until) expire()
            renderCode()
            view.postDelayed(this, 1000)
        }
    }

    override fun build(): View {
        val root = Ui.horizontal(c, Gravity.TOP)
        root.setPadding(Ui.u(24), Ui.u(6), Ui.u(24), Ui.u(18))

        // ---- à gauche : depuis le téléphone
        val left = card()
        left.gravity = Gravity.CENTER_HORIZONTAL
        left.addView(label(tr("Depuis le téléphone")), Ui.lp(Ui.MATCH, Ui.WRAP))
        val qrBox = FrameLayout(c)
        qr = QrView(c)
        qrBox.addView(qr, Ui.flp())
        qrMessage = Ui.text(c, "", 18f, Ui.TEXT2).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.15f)
            setPadding(Ui.u(16), 0, Ui.u(16), 0)
        }
        qrBox.addView(qrMessage, Ui.flp(Ui.MATCH, Ui.WRAP, Gravity.CENTER))
        left.addView(qrBox, LinearLayout.LayoutParams(Ui.u(QR_SIZE), Ui.u(QR_SIZE)).apply { topMargin = Ui.u(10) })
        left.addView(Ui.text(c, tr("1. Téléphone sur le même Wi-Fi.\n2. Scannez le code avec l'appareil photo.\n3. Collez l'adresse et envoyez-la."),
            16f, Ui.TEXT).apply { setLineSpacing(0f, 1.2f) }, Ui.lp(Ui.MATCH, Ui.WRAP, t = 10))
        left.addView(View(c), LinearLayout.LayoutParams(1, 0, 1f))
        val bottom = Ui.horizontal(c)
        validTime = Ui.text(c, "", 15f, Ui.TEXT2)
        bottom.addView(validTime, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        newCode = Ui.button(c, tr("Nouveau code"), Ui.Style.GHOST, height = 46, textSize = 16f) { openCode() }
        bottom.addView(newCode, Ui.lp(Ui.WRAP, Ui.WRAP, l = 12))
        left.addView(bottom, Ui.lp(Ui.MATCH, Ui.WRAP))
        root.addView(left, LinearLayout.LayoutParams(Ui.u(380), Ui.MATCH).apply { rightMargin = Ui.u(24) })

        // ---- à droite : la saisie sur le robot
        val right = Ui.vertical(c)
        val typing = card()
        typing.addView(label(tr("Ou sur le robot")))
        input = EditText(c).apply {
            setText(a.prefs.standbyPhotoUrl)
            hint = "http://192.168.1.20:3000/image"
            setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.uf(20f))
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.TEXT3)
            setSingleLine()
            background = Ui.round(Ui.SURFACE2, 16f, Ui.STROKE, 1f)
            setPadding(Ui.u(16), Ui.u(10), Ui.u(16), Ui.u(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            typeface = Ui.REGULAR
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            contentDescription = tr("Adresse des photos")
            setOnEditorActionListener { _, _, _ -> store(); true }
        }
        typing.addView(input, Ui.lp(Ui.MATCH, Ui.WRAP, t = 10))
        save = Ui.button(c, tr("Enregistrer"), Ui.Style.PRIMARY, Icon.Kind.CHECK, height = 52, textSize = 17f) { store() }
        typing.addView(save, Ui.lp(Ui.WRAP, Ui.WRAP, t = 12))
        right.addView(typing, Ui.lp(Ui.MATCH, Ui.WRAP))
        right.addView(Ui.text(c, tr("Elle doit rendre une image à chaque demande, par exemple celle d'un serveur de photos de la maison."), 16f, Ui.TEXT2)
            .apply { setLineSpacing(0f, 1.15f) }, Ui.lp(Ui.MATCH, Ui.WRAP, t = 12, l = 6))
        scroll = Ui.scroll(c, right)
        root.addView(scroll, LinearLayout.LayoutParams(0, Ui.MATCH, 1f))
        return root
    }

    private fun card(): LinearLayout = Ui.vertical(c).apply {
        background = Ui.round(Ui.SURFACE, 24f)
        setPadding(Ui.u(20), Ui.u(8), Ui.u(20), Ui.u(16))
    }

    private fun label(t: String): TextView =
        Ui.text(c, t.uppercase(I18n.locale), 15f, Ui.TEXT2, Ui.MEDIUM).apply { letterSpacing = 0.08f; setPadding(0, Ui.u(10), 0, 0) }

    override fun onShow() {
        active = true
        openCode()
        view.removeCallbacks(tick)
        view.postDelayed(tick, 1000)
    }

    override fun onHide() {
        active = false
        closeCode()
    }

    /** Appli en arrière-plan : le code ne vaut plus rien. */
    override fun onAppPause() {
        if (code == Code.SHOWN || code == Code.STARTING) expire()
        renderCode()
    }

    override fun onKeyboard(visible: Boolean) { if (visible && input.hasFocus()) Ui.revealInScroll(scroll, input, save) }

    // ------------------------------------------------------------------ depuis le téléphone

    private fun openCode() {
        closeCode()
        code = Code.STARTING
        renderCode()
        val width = a.resources.displayMetrics.widthPixels
        // L'adresse du dernier message : remise à l'écran avec son résultat.
        var url = ""
        val r = AiKeyReceiver(texts(), AiKeyOffer.Kind.ADDRESS,
            { url = complete(it); Standby.photoAt(url, width, PHONE_TIMEOUT_MS) != null }) { ok -> received(url, ok) }
        receiver = r
        r.start { address -> if (receiver === r && active) showCode(address) }
    }

    /** L'adresse du robot que porte le code affiché. */
    internal var phoneUrl: String? = null
        private set

    /** Affiche le code de l'adresse [address] du robot (null : pas de Wi-Fi). */
    private fun showCode(address: String?) {
        phoneUrl = address
        // Niveau L : un code affiché sur un écran n'est jamais abîmé ; moins de modules, plus gros.
        val qrCode = address?.let { try { QrCode.encode(it, QrCode.ErrorCorrection.L) } catch (_: Exception) { null } }
        qr.code = qrCode
        code = if (qrCode == null) Code.NO_WIFI else Code.SHOWN
        until = SystemClock.elapsedRealtime() + AiKeyOffer.VALID_MS
        renderCode()
    }

    private fun expire() {
        code = Code.EXPIRED
        closeCode()
    }

    private fun closeCode() {
        receiver?.stop()
        receiver = null
        qr.code = null
    }

    /** Le téléphone a envoyé une adresse, déjà essayée ; refusée, elle se corrige sur le téléphone. */
    private fun received(url: String, ok: Boolean) {
        if (!active) return
        if (!ok) {
            a.toast(tr("Pas d'image à cette adresse."), Ui.WARN)
            return
        }
        // La réponse au téléphone part encore : le port ne se ferme qu'un instant après.
        val r = receiver
        receiver = null
        a.window.decorView.postDelayed({ r?.stop() }, 2000)
        keep(url)
    }

    private fun renderCode() {
        val shown = code == Code.SHOWN
        qr.visibility = if (shown) View.VISIBLE else View.INVISIBLE
        qrMessage.text = when (code) {
            Code.STARTING -> tr("Préparation du code…")
            Code.SHOWN -> ""
            Code.EXPIRED -> tr("Code expiré")
            Code.NO_WIFI -> tr("Pas de Wi-Fi") + "\n" + tr("Connectez le robot au Wi-Fi de la maison dans les Paramètres Android.")
        }
        val left = ((until - SystemClock.elapsedRealtime()) / 1000).coerceAtLeast(0)
        validTime.text = if (shown) tr("Valable encore") + " %d:%02d".format(left / 60, left % 60) else ""
        newCode.visibility = if (code == Code.STARTING) View.INVISIBLE else View.VISIBLE
    }

    private fun texts() = AiKeyPageTexts(
        title = tr("Adresse des photos"),
        intro = tr("Collez l'adresse ici. Le robot l'essaie avant de la garder."),
        field = "http://192.168.1.20:3000/image",
        show = "",
        send = tr("Envoyer au robot"),
        sending = tr("Envoi…"),
        done = tr("Adresse enregistrée sur le robot. Vous pouvez fermer cette page."),
        failed = tr("L'envoi a échoué. Réessayez."),
        invalid = tr("Cela ne ressemble pas à une adresse."),
        expired = tr("Ce code n'est plus valable. Affichez-en un nouveau sur le robot."),
        refused = tr("Pas d'image à cette adresse."),
    )

    // ------------------------------------------------------------------ sur le robot

    private fun store() {
        if (trying) return
        val url = complete(input.text.toString())
        trying = true
        Ui.setButtonEnabled(save, false)
        Standby.fetchPhoto(url, a.resources.displayMetrics.widthPixels) { bmp ->
            trying = false
            Ui.setButtonEnabled(save, true)
            // Écran quitté pendant l'essai : rien n'est changé.
            if (!active) return@fetchPhoto
            if (bmp == null) a.toast(tr("Pas d'image à cette adresse."), Ui.WARN) else keep(url)
        }
    }

    private fun keep(url: String) {
        a.prefs.standbyPhotoUrl = url
        a.prefs.standbyView = Prefs.StandbyView.PHOTOS
        a.back()
    }

    private companion object {
        const val QR_SIZE = 236
        /** Le serveur du code coupe à 15 s : l'essai répond avant. */
        const val PHONE_TIMEOUT_MS = 6_000
        /** « 192.168.1.20:3000/image » suffit : « http:// » s'ajoute. */
        fun complete(text: String): String = text.trim().let { if (it.isEmpty() || "://" in it) it else "http://$it" }
    }
}
