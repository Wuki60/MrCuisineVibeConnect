package app.toque.ai

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.toque.companion.LanAddress
import app.toque.core.ai.AiKeyOffer
import app.toque.core.ai.AiKeyPageTexts
import app.toque.core.ai.AiKeyTransfer
import app.toque.core.ai.AiProvider
import app.toque.core.companion.HttpServer
import app.toque.core.i18n.tr
import java.net.InetAddress
import java.security.SecureRandom

/**
 * Réception d'une clé API collée sur un téléphone (voir [AiKeyTransfer]) : un petit serveur à part, sur un
 * port libre du Wi-Fi, ouvert seulement tant que l'écran de la clé est affiché et cinq minutes au plus.
 * Il ne sert qu'une page et n'accepte qu'un message chiffré ; il n'a aucun accès au compagnon du téléphone,
 * à la machine ni aux recettes. L'adresse des photos de la veille prend le même chemin. Rien de ce qui passe ici n'est écrit au journal.
 */
internal class AiKeyReceiver(
    private val texts: AiKeyPageTexts,
    private val kind: AiKeyOffer.Kind,
    /** Garde ce qui est reçu, hors du fil de l'interface ; faux : refusé. */
    private val keep: (String) -> Boolean,
    private val onResult: (Boolean) -> Unit,
) {
    constructor(context: Context, provider: AiProvider, onResult: (Boolean) -> Unit) :
        this(keyTexts(provider), AiKeyOffer.Kind.KEY, { AiSettings(context.applicationContext).saveKey(provider, it) }, onResult)

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var server: HttpServer? = null
    @Volatile private var offer: AiKeyOffer? = null
    @Volatile private var stopped = false

    /** L'offre en cours est-elle encore valable (ni utilisée, ni échue) ? */
    val open: Boolean get() = offer?.closed == false && server != null

    /**
     * Ouvre la réception, hors du fil de l'interface, et rend à [ready] l'adresse à mettre dans le QR code
     * (null : pas de Wi-Fi, ou port impossible à ouvrir).
     */
    fun start(ready: (String?) -> Unit) {
        Thread {
            val url = try { listen() } catch (_: Exception) { null }
            main.post { if (!stopped) ready(url) }
        }.apply { isDaemon = true }.start()
    }

    private fun listen(): String? {
        if (!enabled) return null
        val address = LanAddress.ipv4() ?: return null
        val random = SecureRandom()
        val secret = ByteArray(AiKeyTransfer.SECRET_BYTES).also { random.nextBytes(it) }
        val id = AiKeyTransfer.encode(ByteArray(9).also { random.nextBytes(it) })
        val made = AiKeyOffer(id, secret, texts, System.currentTimeMillis() + AiKeyOffer.VALID_MS, { System.currentTimeMillis() }, kind) { text ->
            val saved = keep(text)
            main.post { if (!stopped) onResult(saved) }
            saved
        }
        val http = HttpServer(made, 0, InetAddress.getByName(address), AiKeyOffer.limits())
        synchronized(this) {
            if (stopped) return null
            http.start()
            server = http
            offer = made
        }
        return made.url(address, http.boundPort)
    }

    companion object {
        /** Faux dans les essais d'écran : ils n'ouvrent aucun port sur la machine qui les exécute. */
        @Volatile internal var enabled = true

        private fun keyTexts(provider: AiProvider) = AiKeyPageTexts(
            title = tr("Clé API %s", provider.label),
            intro = tr("Collez votre clé API ici. Elle est chiffrée avant d'être envoyée au robot."),
            field = tr("Clé API %s", provider.label),
            show = tr("Afficher la clé"),
            send = tr("Envoyer au robot"),
            sending = tr("Envoi…"),
            done = tr("Clé enregistrée sur le robot. Vous pouvez fermer cette page."),
            failed = tr("L'envoi a échoué. Réessayez."),
            invalid = tr("Cela ne ressemble pas à une clé API."),
            expired = tr("Ce code n'est plus valable. Affichez-en un nouveau sur le robot."),
        )
    }

    /** Ferme l'offre et le port. Sans effet si rien n'est ouvert. */
    fun stop() {
        val http: HttpServer?
        synchronized(this) {
            stopped = true
            offer?.close()
            http = server
            server = null
        }
        if (http != null) Thread { runCatching { http.stop() } }.apply { isDaemon = true }.start()
    }
}
