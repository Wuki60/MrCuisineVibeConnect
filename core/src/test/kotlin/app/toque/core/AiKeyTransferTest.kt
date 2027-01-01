package app.toque.core

import app.toque.core.ai.AiKeyOffer
import app.toque.core.ai.AiKeyPageTexts
import app.toque.core.ai.AiKeyTransfer
import app.toque.core.companion.HttpRequest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** La clé API collée sur le téléphone : chiffrée par la page, déchiffrée par le robot, une seule fois. */
class AiKeyTransferTest {
    private val secret = ByteArray(32) { it.toByte() }
    private val nonce = ByteArray(16) { (100 + it).toByte() }
    /** Une fausse clé : rien qui ressemble à une vraie. */
    private val key = "TEST-KEY-0123456789-abcdefghijklmnopqrstuvwxyz"
    /** Ce que rend le JavaScript de la page (calculé avec Node) pour ce secret, ce nonce et cette clé. */
    private val sealed = "ZGVmZ2hpamtsbW5vcHFyc-ecczydzWTxkdcrPkLJLTHBQZM6K0AdhuiDdHOkT87_kLxuj6rnoHWB8FyYL-WnUDOfK_yJUhw9aj2tthLpR35Ef-S6nrsCyOAzO_1M-A"
    private val texts = AiKeyPageTexts("Clé <API>", "Collez \"ici\"", "champ", "afficher", "envoyer", "envoi", "c'est fait", "échec", "pas une clé", "plus valable")

    @Test fun theRobotOpensWhatThePageSealed() {
        assertEquals(sealed, AiKeyTransfer.seal(secret, nonce, key))
        assertEquals(key, AiKeyTransfer.open(secret, sealed))
        assertEquals(key, AiKeyTransfer.open(secret, " $sealed\n"))
        // Un autre secret, un message abîmé, tronqué ou qui n'en est pas un : rien.
        assertNull(AiKeyTransfer.open(ByteArray(32) { 1 }, sealed))
        val flipped = sealed.replaceRange(30, 31, if (sealed[30] == 'A') "B" else "A")
        assertNull(AiKeyTransfer.open(secret, flipped))
        assertNull(AiKeyTransfer.open(secret, sealed.dropLast(4)))
        assertNull(AiKeyTransfer.open(secret, ""))
        assertNull(AiKeyTransfer.open(secret, "pas du base64 !"))
        assertNull(AiKeyTransfer.open(ByteArray(8), sealed))
        // Bien chiffré, mais ce n'est pas une clé : trop court, ou avec une espace.
        assertNull(AiKeyTransfer.open(secret, AiKeyTransfer.seal(secret, nonce, "court")))
        assertNull(AiKeyTransfer.open(secret, AiKeyTransfer.seal(secret, nonce, "une cle avec des espaces dedans")))
        // Une clé longue (plusieurs blocs du flux) fait l'aller-retour.
        val long = "k".repeat(200) + "-0123456789_ABC"
        assertEquals(long, AiKeyTransfer.open(secret, AiKeyTransfer.seal(secret, nonce, long)))
        // Le message ne contient la clé nulle part.
        assertFalse(String(AiKeyTransfer.decode(sealed)!!, Charsets.ISO_8859_1).contains("TEST-KEY"))
    }

    @Test fun base64UrlHasNoPaddingAndRoundTrips() {
        for (n in 0..40) {
            val bytes = ByteArray(n) { (it * 37 + n).toByte() }
            val text = AiKeyTransfer.encode(bytes)
            assertTrue(text.all { it.isLetterOrDigit() || it == '-' || it == '_' })
            assertArrayEquals(bytes, AiKeyTransfer.decode(text))
        }
        assertNull(AiKeyTransfer.decode("ab+/"))
        assertNull(AiKeyTransfer.decode("abcde"))
    }

    private fun get(offer: AiKeyOffer, path: String = "/k/${offer.id}") = offer.handle(HttpRequest("GET", path, emptyMap(), emptyMap(), ByteArray(0), "192.168.1.20"))
    private fun post(offer: AiKeyOffer, body: String, path: String = "/k/${offer.id}") =
        offer.handle(HttpRequest("POST", path, emptyMap(), emptyMap(), body.toByteArray(), "192.168.1.20"))

    @Test fun anOfferServesThePageAndTakesOneKeyOnly() {
        var now = 1_000L
        val got = ArrayList<String>()
        val offer = AiKeyOffer("AbCdEfGhIjKl", secret, texts, until = 1_000L + AiKeyOffer.VALID_MS, now = { now }) { got += it; true }
        // L'adresse du QR code : le secret est dans le fragment, que le navigateur n'envoie jamais.
        val url = offer.url("192.168.1.50", 41234)
        assertEquals("http://192.168.1.50:41234/k/AbCdEfGhIjKl#" + AiKeyTransfer.encode(secret), url)
        val page = get(offer)
        assertEquals(200, page.status)
        assertEquals("no-store", page.headers["Cache-Control"])
        val html = String(page.body, Charsets.UTF_8)
        assertTrue(html.contains("toqueSeal") && html.contains("location.hash"))
        // Les phrases sont échappées, et ni le secret ni rien de la clé n'est dans la page.
        assertTrue(html.contains("Clé &lt;API&gt;") && html.contains("Collez &quot;ici&quot;"))
        assertFalse(html.contains(AiKeyTransfer.encode(secret)))
        // Autre adresse, autre méthode : rien.
        assertEquals(404, get(offer, "/k/autre").status)
        assertEquals(404, get(offer, "/").status)
        assertEquals(404, post(offer, sealed, "/api/state").status)
        assertEquals(405, offer.handle(HttpRequest("DELETE", "/k/AbCdEfGhIjKl", emptyMap(), emptyMap(), ByteArray(0), "x")).status)
        assertEquals(AiKeyOffer.MAX_BODY, offer.maxBodyBytes("POST", listOf("k", "AbCdEfGhIjKl"), emptyMap()))
        // Un message illisible est refusé sans fermer l'offre ; le bon message remet la clé.
        assertEquals(400, post(offer, "n-importe-quoi").status)
        assertFalse(offer.closed)
        val ok = post(offer, sealed)
        assertEquals(200, ok.status)
        assertEquals("""{"ok":true}""", String(ok.body, Charsets.UTF_8))
        assertEquals(listOf(key), got)
        // L'offre a servi : plus de page, plus de message, même le bon.
        assertTrue(offer.closed)
        assertEquals(410, post(offer, sealed).status)
        assertEquals(410, get(offer).status)
        assertFalse(String(get(offer).body, Charsets.UTF_8).contains("toqueSeal"))
        assertEquals(listOf(key), got)
        now += 1
    }

    @Test fun anOfferClosesWhenItExpiresIsLeftOrIsGuessedAt() {
        var now = 0L
        val got = ArrayList<String>()
        fun offer(save: Boolean = true) = AiKeyOffer("id", secret, texts, until = AiKeyOffer.VALID_MS, now = { now }) { got += it; save }
        // Cinq minutes, pas plus.
        val late = offer()
        now = AiKeyOffer.VALID_MS - 1
        assertFalse(late.closed)
        now = AiKeyOffer.VALID_MS
        assertTrue(late.closed)
        assertEquals(410, post(late, sealed).status)
        assertEquals(410, get(late).status)
        now = 0L
        // Écran quitté.
        val left = offer()
        left.close()
        assertEquals(410, post(left, sealed).status)
        // Cinq messages illisibles : l'offre meurt, le bon message arrive trop tard.
        val guessed = offer()
        repeat(AiKeyOffer.MAX_FAILURES) { assertEquals(400, post(guessed, AiKeyTransfer.seal(ByteArray(32) { 9 }, nonce, key)).status) }
        assertTrue(guessed.closed)
        assertEquals(410, post(guessed, sealed).status)
        assertTrue(got.isEmpty())
        // Clé reçue mais pas enregistrée (Keystore) : dit au téléphone, et le secret ne sert pas deux fois.
        val unsaved = offer(save = false)
        assertEquals(500, post(unsaved, sealed).status)
        assertEquals(410, post(unsaved, sealed).status)
        assertEquals(listOf(key), got)
    }

    /** Une adresse : courte, visible, et corrigée avec le même code quand le robot la refuse. */
    @Test fun anAddressCanBeCorrectedOnThePhone() {
        val good = "http://10.0.0.5/image"
        val got = ArrayList<String>()
        fun seal(s: String) = AiKeyTransfer.seal(secret, nonce, s)
        fun offer(onText: (String) -> Boolean) = AiKeyOffer("id", secret, texts, until = 10L, now = { 0L }, kind = AiKeyOffer.Kind.ADDRESS, onKey = onText)
        val offer = offer { got += it; it == good }
        val html = String(get(offer).body, Charsets.UTF_8)
        assertTrue(html.contains("type=\"text\"") && html.contains("MIN=8,KEY=false"))
        assertFalse(html.contains("type=\"password\" autocomplete") || html.contains("type=\"checkbox\""))
        assertEquals(400, post(offer, seal("court")).status)
        assertEquals(422, post(offer, seal("10.0.0.5/autre")).status)
        assertFalse(offer.closed)
        assertEquals(200, post(offer, seal(good)).status)
        assertEquals(410, post(offer, seal(good)).status)
        assertEquals(listOf("10.0.0.5/autre", good), got)
        // Cinq refus : le code meurt.
        val wrong = offer { false }
        repeat(AiKeyOffer.MAX_FAILURES) { assertEquals(422, post(wrong, seal(good)).status) }
        assertEquals(410, post(wrong, seal(good)).status)
        // Écran quitté pendant l'essai : le téléphone ne croit pas l'adresse gardée.
        lateinit var left: AiKeyOffer
        left = offer { left.close(); true }
        assertEquals(410, post(left, seal(good)).status)
    }

    /** De bout en bout sur un vrai port (boucle locale) : la page se lit, la clé arrive, un message trop gros est refusé. */
    @Test fun aRealServerCarriesTheOffer() {
        val got = ArrayList<String>()
        val offer = AiKeyOffer("AbCdEfGhIjKl", secret, texts, until = Long.MAX_VALUE, now = { 0L }) { got += it; true }
        val server = app.toque.core.companion.HttpServer(offer, 0, java.net.InetAddress.getLoopbackAddress(), AiKeyOffer.limits())
        server.start()
        try {
            fun call(method: String, path: String, body: String? = null): Pair<Int, String> {
                val conn = java.net.URL("http://127.0.0.1:${server.boundPort}$path").openConnection() as java.net.HttpURLConnection
                conn.requestMethod = method
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "text/plain")
                    conn.outputStream.use { it.write(body.toByteArray()) }
                }
                val status = conn.responseCode
                val text = (if (status < 400) conn.inputStream else conn.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
                conn.disconnect()
                return status to text
            }
            val (status, html) = call("GET", "/k/AbCdEfGhIjKl")
            assertEquals(200, status)
            assertTrue(html.contains("toqueSeal"))
            assertEquals(404, call("GET", "/k/zzz").first)
            assertEquals(404, call("GET", "/api/state").first)
            // Plus gros que MAX_BODY : refusé par le serveur, l'offre n'en voit rien.
            assertTrue(call("POST", "/k/AbCdEfGhIjKl", "A".repeat(AiKeyOffer.MAX_BODY + 1)).first in listOf(400, 413))
            assertFalse(offer.closed)
            assertEquals(200 to """{"ok":true}""", call("POST", "/k/AbCdEfGhIjKl", sealed))
            assertEquals(listOf(key), got)
            assertEquals(410, call("POST", "/k/AbCdEfGhIjKl", sealed).first)
        } finally { server.stop() }
    }

    /** Le JavaScript de la page et le robot s'accordent : vérifié avec Node quand il est installé. */
    @Test fun theBrowserScriptAndTheRobotAgree() {
        val node = listOf("/usr/local/bin/node", "/opt/homebrew/bin/node", "/usr/bin/node").map { File(it) }.firstOrNull { it.canExecute() }
        org.junit.Assume.assumeTrue("Node absent : le vecteur fixe de theRobotOpensWhatThePageSealed fait foi", node != null)
        val script = File.createTempFile("toque-seal", ".js")
        try {
            script.writeText(AiKeyTransfer.SCRIPT + """
                var s=[],n=[],i;for(i=0;i<32;i++)s.push(i);for(i=0;i<16;i++)n.push(100+i);
                console.log(toqueSeal(s,n,process.argv[2]));
                console.log(String(toqueSeal(s,n,"avec une espace dans la cle")));
                console.log(b64e(b64d(process.argv[3])));
            """.trimIndent())
            val long = "Z9_-".repeat(60)
            val p = ProcessBuilder(node!!.path, script.path, long, AiKeyTransfer.encode(secret)).redirectErrorStream(true).start()
            assertTrue(p.waitFor(20, TimeUnit.SECONDS))
            val lines = p.inputStream.bufferedReader().readLines()
            assertEquals(lines.toString(), 3, lines.size)
            assertEquals(AiKeyTransfer.seal(secret, nonce, long), lines[0])
            assertEquals(long, AiKeyTransfer.open(secret, lines[0]))
            assertEquals("null", lines[1])
            assertEquals(AiKeyTransfer.encode(secret), lines[2])
        } finally { script.delete() }
    }
}
