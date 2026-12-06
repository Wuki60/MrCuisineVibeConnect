package app.toque

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import app.toque.core.i18n.tr
import app.toque.core.machine.RootShell
import app.toque.core.time.ZoneLookup
import app.toque.recipes.SyncService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Date et heure du robot, réglées toutes seules :
 *  - le fuseau horaire est trouvé d'après la connexion Internet (géolocalisation de l'adresse IP),
 *    ou choisi à la main dans les réglages, puis appliqué au système (root) ;
 *  - l'heure vient du réseau (NTP d'Android, activé ici) ; si elle est encore fausse de plus de
 *    deux minutes, elle est corrigée d'après l'en-tête Date des serveurs interrogés.
 * Le robot n'a pas de pile d'horloge : au démarrage il se croit en 2010 (ou en 1970). Tant que
 * l'horloge est aussi fausse, les certificats HTTPS sont refusés (« pas encore valides ») : l'heure
 * est d'abord prise d'un serveur en HTTP simple, et un réglage ne compte comme réussi qu'une fois
 * l'horloge plausible, même avec un fuseau choisi à la main.
 */
class TimeSync internal constructor(
    context: Context,
    private val prefs: Prefs,
    private val log: Logbook,
    private val activeConnection: () -> Connection? = { connection(context) },
    private val validationEpoch: () -> Long = { networkValidationEpoch.get() },
    private val wallTime: () -> Long = System::currentTimeMillis,
    private val rootAvailable: () -> Boolean = RootShell::available,
    private val serverDate: (String) -> Long = { Http.serverDate(it) },
    private val fetchZone: (String) -> Pair<String, Long> = { url ->
        val response = Http.get(url, mapOf("Accept" to "application/json"), timeoutMs = 10_000, maxBytes = 64 * 1024)
        response.body to response.serverMs
    },
) {
    class Result(val ok: Boolean, val zone: String, val message: String, val retryAfterMs: Long? = null)
    internal data class Connection(val network: Network, val validated: Boolean)

    private var lookupConnection: Connection? = null
    private var lookupWithHttps = false
    private var lookupValidationEpoch = 0L
    private var nextZoneLookupAt = 0L
    private var nextClockLookupAt = 0L
    private var zoneRetryDelayMs = ZONE_RETRY_MIN_MS

    private fun resetZoneRetry() {
        nextZoneLookupAt = 0L
        zoneRetryDelayMs = ZONE_RETRY_MIN_MS
    }

    fun run(): Result {
        val connected = activeConnection()
        val previous = lookupConnection
        val validation = validationEpoch()
        if (connected?.network != previous?.network || validation != lookupValidationEpoch ||
            (connected?.validated == true && previous?.validated == false)) {
            resetZoneRetry()
            nextClockLookupAt = 0L
        }
        lookupConnection = connected
        lookupValidationEpoch = validation

        if (connected != null && wallTime() < MIN_PLAUSIBLE_MS &&
            SystemClock.elapsedRealtime() >= nextClockLookupAt) {
            nextClockLookupAt = 0L
            if (rootAvailable()) {
                fixClock(networkTime())
                if (wallTime() < MIN_PLAUSIBLE_MS) {
                    nextClockLookupAt = SystemClock.elapsedRealtime() + CLOCK_RETRY_MIN_MS
                }
            }
        }
        val wanted = prefs.timeZone
        var zone: String? = null
        var source = tr("choix manuel")
        var serverMs = 0L
        if (wanted == ZoneLookup.AUTO) {
            fun missingZone(retryAfterMs: Long? = null) =
                Result(false, current(), tr("Fuseau horaire introuvable : vérifiez le Wi-Fi."), retryAfterMs)
            if (connected == null) return missingZone()
            val nowMs = wallTime()
            val httpsReady = nowMs >= MIN_PLAUSIBLE_MS
            if (httpsReady && !lookupWithHttps) resetZoneRetry()
            lookupWithHttps = httpsReady
            val remaining = nextZoneLookupAt - SystemClock.elapsedRealtime()
            if (remaining > 0) return missingZone(remaining)
            for (p in ZoneLookup.PROVIDERS) {
                // Horloge pas encore réglée : les services HTTPS échouent (TLS) ; on garde le HTTP.
                if (!ZoneLookup.usable(p.url, nowMs)) {
                    if (deferredLogged.compareAndSet(false, true)) {
                        log.write("heure", "horloge pas encore synchronisée, fuseau reporté")
                    }
                    continue
                }
                try {
                    val (body, date) = fetchZone(p.url)
                    if (date > 0) serverMs = date
                    val z = ZoneLookup.zoneOf(body)
                    if (z != null && z in available) {
                        zone = z
                        source = p.name
                        break
                    }
                    log.write("heure", "${p.name} : pas de fuseau dans la réponse")
                } catch (e: Exception) {
                    log.write("heure", "${p.name} : ${e.message ?: e.toString()}")
                }
            }
            if (zone == null) {
                val delay = zoneRetryDelayMs
                nextZoneLookupAt = SystemClock.elapsedRealtime() + delay
                zoneRetryDelayMs = (delay * 2).coerceAtMost(ZONE_RETRY_MAX_MS)
                return missingZone(delay)
            }
            resetZoneRetry()
        } else {
            zone = wanted.takeIf { it in available } ?: return Result(false, current(), tr("Fuseau horaire inconnu : %s", wanted))
        }
        val z = zone!!
        if (!RootShell.available()) return Result(false, current(), tr("Accès root nécessaire pour régler l'heure du robot."))

        // Heure réseau d'Android (NTP), au cas où elle aurait été désactivée.
        RootShell.run("settings put global auto_time 1")
        if (z != current()) {
            val r = RootShell.run("service call alarm 3 s16 $z")
            if (!r.ok || prop() != z) {
                // Repli : propriété système puis annonce du changement aux applis.
                RootShell.run("setprop persist.sys.timezone $z && am broadcast -a android.intent.action.TIMEZONE_CHANGED --es time-zone $z")
            }
            TimeZone.setDefault(null)
            log.write("heure", "fuseau $z ($source)")
        }
        val fixed = fixClock(serverMs)
        val ok = prop() == z || current() == z
        prefs.lastZone = z
        if (!plausible()) return Result(false, z, tr("Heure pas encore réglée : en attente du réseau."))
        val now = clock()
        return if (ok) Result(true, z, if (fixed) tr("Heure corrigée : %s (%s)", now, z) else tr("Il est %s (%s)", now, z))
        else Result(false, current(), tr("Le système a refusé le fuseau %s", z))
    }

    internal fun retryDelay(result: Result, fallback: () -> Long): Long {
        val clockReady = wallTime() >= MIN_PLAUSIBLE_MS
        if (clockReady && result.retryAfterMs != null) {
            return if (lookupWithHttps) result.retryAfterMs else 1L
        }
        val clockDelay = if (lookupConnection != null && !clockReady && nextClockLookupAt != 0L) {
            (nextClockLookupAt - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
        } else Long.MAX_VALUE
        return minOf(fallback(), result.retryAfterMs ?: Long.MAX_VALUE, clockDelay)
    }

    /** Corrige l'horloge si elle s'écarte de plus de 2 min de l'heure donnée par un serveur. */
    private fun fixClock(serverMs: Long): Boolean {
        if (serverMs < MIN_PLAUSIBLE_MS) return false
        if (Math.abs(System.currentTimeMillis() - serverMs) < 120_000L) return false
        val r = RootShell.run("service call alarm 2 i64 $serverMs")
        if (Math.abs(System.currentTimeMillis() - serverMs) > 60_000L) {
            val utc = SimpleDateFormat("MMddHHmmyyyy.ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            RootShell.run("date -u ${utc.format(Date(serverMs))}")
        }
        val ok = Math.abs(System.currentTimeMillis() - serverMs) < 60_000L
        log.write("heure", if (ok) "horloge corrigée d'après le réseau" else "correction de l'horloge refusée (${r.err.trim()})")
        return ok
    }

    /** Heure d'un serveur en HTTP simple (pas de certificat à valider) ; 0 si aucun ne répond. */
    private fun networkTime(): Long {
        for (url in TIME_URLS) {
            try {
                val ms = serverDate(url)
                if (ms >= MIN_PLAUSIBLE_MS) return ms
            } catch (e: Exception) {
                log.write("heure", "$url : ${e.message ?: e.toString()}")
            }
        }
        return 0
    }

    private fun prop(): String = RootShell.run("getprop persist.sys.timezone").out.trim()

    companion object {
        /** 1er janvier 2025 : en dessous, l'heure d'un serveur n'est pas crédible. */
        /** Même limite que pour le fuseau (ZoneLookup) : une seule « date plausible » dans Toque. */
        private const val MIN_PLAUSIBLE_MS = ZoneLookup.PLAUSIBLE_SINCE_MS
        private const val CLOCK_RETRY_MIN_MS = 60_000L
        private const val ZONE_RETRY_MIN_MS = 60_000L
        private const val ZONE_RETRY_MAX_MS = 300_000L
        private val networkValidationEpoch = AtomicLong()
        private val available: Set<String> by lazy { TimeZone.getAvailableIDs().toHashSet() }

        /** Une seule ligne de journal neutre par processus pendant l'attente de NTP. */
        private val deferredLogged = AtomicBoolean(false)

        /** Serveurs HTTP (sans TLS) dont l'en-tête Date sert à remettre l'horloge à peu près juste. */
        private val TIME_URLS = listOf(
            "http://connectivitycheck.gstatic.com/generate_204",
            "http://ip-api.com/json/?fields=status",
        )

        fun plausible(): Boolean = System.currentTimeMillis() >= MIN_PLAUSIBLE_MS

        fun current(): String = TimeZone.getDefault().id

        fun clock(): String = SimpleDateFormat("HH:mm", Locale.FRANCE).apply { timeZone = TimeZone.getDefault() }.format(Date())

        /** Vrai quand le robot est connecté à un réseau (le Wi-Fi, sur le robot). */
        private fun connection(context: Context): Connection? {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
            val network = manager.activeNetwork ?: return null
            val validated = manager.getNetworkCapabilities(network)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            return Connection(network, validated)
        }

        fun online(context: Context): Boolean = try {
            @Suppress("DEPRECATION")
            (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetworkInfo?.isConnected == true
        } catch (_: Exception) {
            false
        }

        /**
         * L'heure ne s'affiche qu'une fois réglée et le Wi-Fi connecté : sans pile d'horloge, le robot
         * repart en 2010 (ou 1970) à chaque démarrage, et une heure fausse à l'écran trompe plus
         * qu'une heure absente.
         */
        fun showClock(context: Context): Boolean = plausible() && online(context)

        @Volatile private var started = false
        @Volatile private var lastOk = false
        private val lock = Object()
        private var woken = false

        /** Relance tout de suite le réglage (le réseau vient de changer). */
        private fun wake() = synchronized(lock) {
            woken = true
            lock.notifyAll()
        }

        /**
         * Au lancement de l'interface : réglage dès que le réseau répond (le Wi-Fi met un moment à
         * se connecter au démarrage du robot), puis toutes les 12 heures.
         */
        fun start(context: Context, prefs: Prefs, log: Logbook) {
            if (started) return
            started = true
            // Chaque changement de réseau relance le réglage sans attendre le prochain essai, tant
            // que l'heure n'est pas réglée.
            context.applicationContext.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    if (isInitialStickyBroadcast) return
                    if (!lastOk || !plausible()) wake()
                }
            }, @Suppress("DEPRECATION") IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION).apply {
                addAction(Intent.ACTION_TIME_CHANGED)
            })
            // Validation can change without a new default network or connectivity broadcast.
            val connectivity = context.getSystemService(ConnectivityManager::class.java)
            try {
                connectivity?.registerNetworkCallback(
                    NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                    object : ConnectivityManager.NetworkCallback() {
                        private val validated = mutableMapOf<Network, Boolean>()

                        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                            val usable = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                            val previous = validated.put(network, usable)
                            if (usable && previous != true && network == connectivity.activeNetwork) {
                                if (previous == false) networkValidationEpoch.incrementAndGet()
                                if (!lastOk) wake()
                            }
                        }

                        override fun onLost(network: Network) {
                            validated.remove(network)
                        }
                    },
                )
            } catch (e: RuntimeException) {
                log.write("heure", "validation réseau : ${e.message}")
            }
            val t = Thread {
                // Au démarrage, le Wi-Fi arrive au bout de 30 à 60 s : on réessaie souvent d'abord.
                val retries = longArrayOf(3_000, 5_000, 5_000, 5_000, 10_000, 10_000, 10_000, 15_000, 30_000,
                    60_000, 120_000, 300_000, 600_000, 1_800_000)
                // Keep the lookup cooldown even when a connectivity broadcast wakes the scheduler.
                val sync = TimeSync(context, prefs, log)
                var i = 0
                var alarmSet = false
                while (true) {
                    val r = try {
                        sync.run()
                    } catch (e: Throwable) {
                        log.write("heure", "erreur : ${e.message}")
                        Result(false, current(), "")
                    }
                    lastOk = r.ok
                    // L'alarme de la synchro de nuit attend une heure plausible (voir SyncService.schedule).
                    if (!alarmSet && plausible()) {
                        alarmSet = true
                        try {
                            SyncService.schedule(context)
                        } catch (e: Exception) {
                            log.write("heure", "alarme de synchro non posée : $e")
                        }
                    }
                    val wait = if (r.ok) 12 * 3600_000L
                        else sync.retryDelay(r) { retries[minOf(i++, retries.lastIndex)] }
                    if (r.ok) i = 0
                    try {
                        val network = synchronized(lock) {
                            if (!woken) lock.wait(wait)
                            val w = woken
                            woken = false
                            w
                        }
                        if (network) {
                            i = 0
                            Thread.sleep(2_000) // laisse au Wi-Fi le temps d'obtenir le DNS
                        }
                    } catch (_: InterruptedException) {
                        return@Thread
                    }
                }
            }
            t.isDaemon = true
            t.name = "toque-heure"
            t.start()
        }
    }
}
