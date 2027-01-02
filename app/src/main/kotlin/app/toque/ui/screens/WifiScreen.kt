package app.toque.ui.screens

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.companion.LanAddress
import app.toque.core.i18n.tr
import app.toque.ui.Icon
import app.toque.ui.MainActivity
import app.toque.ui.Screen
import app.toque.ui.Ui
import app.toque.wifi.WifiJob

/**
 * Réglages › Wi-Fi : interrupteur Wi-Fi, reconnexion rapide en un appui, état du réseau (SSID, IP,
 * signal) et accès direct aux réglages Wi-Fi d'Android.
 */
class WifiScreen(a: MainActivity) : Screen(a) {
    override val title = tr("Wi-Fi")
    private lateinit var sw: FrameLayout
    private lateinit var knob: View
    private lateinit var stateText: TextView
    private lateinit var errorText: TextView
    private lateinit var netLabel: TextView
    private lateinit var netHint: TextView
    private lateinit var ipText: TextView
    private lateinit var reconnectBtn: View
    private lateinit var refreshBtn: View
    private val follow: () -> Unit = { render() }
    private var network: BroadcastReceiver? = null

    override fun build(): View {
        val root = Ui.vertical(c)
        root.setPadding(Ui.u(24), Ui.u(6), Ui.u(24), Ui.u(20))

        val card = Ui.card(c, 24f)
        card.setPadding(Ui.u(24), Ui.u(18), Ui.u(24), Ui.u(18))

        // Ligne principale : interrupteur Wi-Fi ON/OFF
        val row = Ui.horizontal(c)
        row.minimumHeight = Ui.u(60)
        val names = Ui.vertical(c)
        names.addView(Ui.text(c, tr("Activer le Wi-Fi"), 20f, Ui.TEXT, Ui.MEDIUM))
        stateText = Ui.text(c, "", 17f, Ui.TEXT2)
        names.addView(stateText, Ui.lp(t = 4))
        errorText = Ui.text(c, "", 16f, Ui.WARN).apply { setLineSpacing(0f, 1.15f) }
        names.addView(errorText, Ui.lp(t = 4))
        row.addView(names, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))

        sw = FrameLayout(c)
        knob = View(c)
        sw.addView(knob, Ui.flp(Ui.u(34), Ui.u(34), Gravity.CENTER_VERTICAL))
        sw.setPadding(Ui.u(5), 0, Ui.u(5), 0)
        val flip = { _: View -> toggleWifi() }
        sw.setOnClickListener(flip)
        row.setOnClickListener(flip)
        row.addView(sw, LinearLayout.LayoutParams(Ui.u(76), Ui.u(44)).apply { leftMargin = Ui.u(14) })
        card.addView(row)

        card.addView(Ui.divider(c), LinearLayout.LayoutParams(Ui.MATCH, maxOf(1, Ui.u(1))).apply { topMargin = Ui.u(14); bottomMargin = Ui.u(14) })

        // État du réseau + IP
        val infoRow = Ui.horizontal(c)
        val words = Ui.vertical(c)
        netLabel = Ui.text(c, "", 18f, Ui.TEXT, Ui.MEDIUM)
        words.addView(netLabel)
        netHint = Ui.text(c, "", 16f, Ui.TEXT2).apply { setLineSpacing(0f, 1.15f) }
        words.addView(netHint, Ui.lp(t = 6))
        infoRow.addView(words, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(16) })
        ipText = Ui.text(c, "", 28f, Ui.TEXT, Ui.MEDIUM).apply { typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
        infoRow.addView(ipText, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        card.addView(infoRow)

        card.addView(Ui.divider(c), LinearLayout.LayoutParams(Ui.MATCH, maxOf(1, Ui.u(1))).apply { topMargin = Ui.u(16); bottomMargin = Ui.u(16) })

        // Actions : Reconnecter, Actualiser, Paramètres Wi-Fi Android
        val actions = Ui.horizontal(c)
        reconnectBtn = Ui.button(c, tr("Reconnecter le Wi-Fi"), Ui.Style.PRIMARY, Icon.Kind.SYNC, height = 56, textSize = 18f) {
            WifiJob.reconnect(a.app.log)
        }
        refreshBtn = Ui.button(c, tr("Actualiser"), Ui.Style.SECONDARY, height = 56, textSize = 18f) {
            WifiJob.refresh()
        }
        val androidWifiBtn = Ui.button(c, tr("Réseaux Wi-Fi Android"), Ui.Style.SECONDARY, height = 56, textSize = 18f) {
            a.openWifiSettings()
        }
        actions.addView(reconnectBtn, LinearLayout.LayoutParams(0, Ui.u(56), 1.2f).apply { rightMargin = Ui.u(10) })
        actions.addView(refreshBtn, LinearLayout.LayoutParams(0, Ui.u(56), 0.7f).apply { rightMargin = Ui.u(10) })
        actions.addView(androidWifiBtn, LinearLayout.LayoutParams(0, Ui.u(56), 1.1f))
        card.addView(actions)

        root.addView(card, Ui.lp())
        root.addView(
            Ui.text(
                c,
                Ui.guillemets(tr("« Reconnecter le Wi-Fi » coupe puis rallume la puce Wi-Fi pour sortir d'une perte de connexion sans redémarrer le robot.")),
                16f,
                Ui.TEXT2,
            ).apply { setLineSpacing(0f, 1.15f) },
            Ui.lp(l = 8, t = 14, r = 8),
        )
        return Ui.scroll(c, root)
    }

    override fun onShow() {
        WifiJob.onChange = follow
        WifiJob.refresh()
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                WifiJob.refresh()
                render()
            }
        }
        @Suppress("DEPRECATION")
        a.registerReceiver(r, IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION))
        network = r
        render()
    }

    override fun onHide() {
        if (WifiJob.onChange === follow) WifiJob.onChange = null
        network?.let { try { a.unregisterReceiver(it) } catch (_: IllegalArgumentException) {} }
        network = null
    }

    private fun toggleWifi() {
        if (WifiJob.busy || WifiJob.checking) return
        val currentlyOn = WifiJob.status?.enabled ?: (LanAddress.ipv4() != null)
        WifiJob.set(!currentlyOn, a.app.log)
    }

    private fun render() {
        val job = WifiJob
        val s = job.status
        val on = when (job.action) {
            WifiJob.Action.ENABLE, WifiJob.Action.RECONNECT -> true
            WifiJob.Action.DISABLE -> false
            WifiJob.Action.NONE -> s?.enabled ?: (LanAddress.ipv4() != null)
        }
        paintSwitch(on, enabled = !job.busy && !job.checking)
        Ui.setButtonEnabled(reconnectBtn, !job.busy)
        Ui.setButtonEnabled(refreshBtn, !job.busy && !job.checking)

        when (job.action) {
            WifiJob.Action.RECONNECT -> setState(tr("Reconnexion en cours…"), Ui.ACCENT_INK)
            WifiJob.Action.ENABLE -> setState(tr("Activation en cours…"), Ui.ACCENT_INK)
            WifiJob.Action.DISABLE -> setState(tr("Désactivation en cours…"), Ui.ACCENT_INK)
            WifiJob.Action.NONE -> when {
                s == null -> setState(tr("Vérification…"), Ui.TEXT2)
                s.connected -> setState(tr("Connecté"), Ui.OK)
                s.enabled -> setState(tr("Activé · en attente de réseau"), Ui.WARN)
                else -> setState(tr("Désactivé"), Ui.TEXT2)
            }
        }

        val err = job.message.takeIf { job.failed }
        errorText.visibility = if (err != null) View.VISIBLE else View.GONE
        Ui.setText(errorText, err.orEmpty())

        val ip = s?.ip?.ifEmpty { LanAddress.ipv4().orEmpty() } ?: LanAddress.ipv4().orEmpty()
        if (ip.isNotEmpty()) {
            val ssid = s?.ssid?.takeIf { it.isNotEmpty() } ?: tr("Wi-Fi")
            Ui.setText(netLabel, ssid)
            netLabel.setTextColor(Ui.TEXT)
            val details = ArrayList<String>()
            if (s != null && s.rssi != 0) details += "${s.rssi} dBm"
            if (s != null && s.freqMhz > 0) details += "${s.freqMhz} MHz"
            if (s != null && s.linkMbps > 0) details += "${s.linkMbps} Mbps"
            Ui.setText(netHint, details.joinToString(" · "))
            Ui.setText(ipText, ip)
        } else {
            Ui.setText(netLabel, tr("Pas de Wi-Fi"))
            netLabel.setTextColor(Ui.WARN)
            Ui.setText(netHint, tr("Appuyez sur « Reconnecter le Wi-Fi » ou ouvrez les réglages Android."))
            Ui.setText(ipText, "—")
        }
    }

    private fun setState(text: String, color: Int) {
        Ui.setText(stateText, text)
        stateText.setTextColor(color)
    }

    private fun paintSwitch(on: Boolean, enabled: Boolean) {
        sw.isEnabled = enabled
        sw.alpha = if (enabled) 1f else 0.45f
        sw.background = Ui.round(if (on) Ui.ACCENT else Ui.SURFACE2, 22f, if (on) Ui.ACCENT else Ui.STROKE, 1.5f)
        knob.background = Ui.round(if (on) Ui.ON_ACCENT else Ui.TEXT2, 17f)
        val lp = knob.layoutParams as FrameLayout.LayoutParams
        val g = Gravity.CENTER_VERTICAL or if (on) Gravity.END else Gravity.START
        if (lp.gravity != g) {
            lp.gravity = g
            knob.layoutParams = lp
        }
    }
}
