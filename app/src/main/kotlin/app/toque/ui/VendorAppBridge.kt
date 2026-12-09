package app.toque.ui

import android.content.Intent
import app.toque.core.i18n.tr
import app.toque.recipes.LidlSync

/**
 * Pont vers les applications externes du robot (appli d'origine Monsieur Cuisine, Magisk,
 * Paramètres Android) : prise ou libération du moteur par root, bouton flottant « Retour à Toque »
 * et réimport des recettes au retour.
 */
class VendorAppBridge(private val a: MainActivity) {
    /** Retour au premier plan : retire le bouton flottant et reprend la main si l'appli d'origine était ouverte. */
    fun onResume() {
        a.prefs.returnBubble = false
        ReturnBubble.stop(a)
        if (a.prefs.vendorSession) endVendorSession()
    }

    /** Retour depuis l'appli d'origine : on la coupe du moteur, on reprend la main, on importe. */
    fun endVendorSession() {
        a.prefs.vendorSession = false
        a.toast(tr("Reprise de la main sur le robot…"))
        a.tasks.launchContext("retour-appli") { task ->
            val sync = LidlSync(a, a.prefs, a.app.recipes, a.app.log)
            sync.forceStop()
            sync.setVendorHardware(false)
            task.postUi { a.machine.resumePort() }
            // Base de l'appli d'origine : copiée seulement quand son format est connu (Connect).
            if (!a.prefs.robot.stockImport) return@launchContext
            val r = sync.importNow()
            task.postUi { a.toast(r.message, if (r.ok) Ui.OK else Ui.WARN) }
        }
    }

    fun openVendorApp() {
        if (a.snapshot.busy) {
            a.toast(tr("Arrêtez d'abord le programme en cours"), Ui.WARN)
            return
        }
        a.confirm(
            tr("Ouvrir l'appli d'origine"),
            tr("Toque libère le moteur et lance l'appli Monsieur Cuisine d'origine, qui se synchronise avec les serveurs Lidl comme d'habitude.\n\n" +
                "Revenez ensuite à Toque avec le bouton « Retour à Toque » affiché par-dessus (vous pouvez le déplacer) : les recettes seront importées automatiquement."),
            tr("Ouvrir"), icon = Icon.Kind.SYNC,
        ) {
            a.machine.suspendPort { v ->
                if (!v.ok) { a.refusal(v); return@suspendPort }
                a.tasks.launch(
                    name = "ouvrir-appli",
                    work = {
                        // Sans bouton de retour, impossible de revenir à Toque : on n'ouvre pas.
                        if (!ReturnBubble.ensurePermission(a)) null
                        else {
                            val sync = LidlSync(a, a.prefs, a.app.recipes, a.app.log)
                            sync.setVendorHardware(true) to sync.components().launch
                        }
                    },
                    onUi = { result ->
                        if (result == null) {
                            a.toast(tr("Impossible d'afficher le bouton « Retour à Toque » (root ?) : ouverture annulée"), Ui.WARN)
                            a.machine.resumePort()
                        } else {
                            val (enabled, launch) = result
                            if (!enabled || launch == null) {
                                a.toast(tr("Appli d'origine indisponible (root ?)"), Ui.WARN)
                                a.machine.resumePort()
                            } else {
                                a.prefs.vendorSession = true
                                a.prefs.returnBubble = true
                                ReturnBubble.start(a)
                                a.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                        }
                    },
                )
            }
        }
    }

    /** Paramètres Android (accès caché), avec le bouton « Retour à Toque » pour en revenir. */
    fun openAndroidSettings() = openOutside(Intent(android.provider.Settings.ACTION_SETTINGS))

    /**
     * L'appli Magisk (ses notifications, les droits accordés), sans passer par un PC. Elle est ouverte par
     * son lanceur : le nom de son écran change d'une version à l'autre. Introuvable (désinstallée, ou masquée
     * sous un autre nom par son propre réglage) : un message. Avant d'ouvrir, un rappel : Magisk propose une
     * réinstallation qui réécrit le démarrage du robot.
     */
    fun openMagisk() {
        val launch = a.packageManager.getLaunchIntentForPackage(MAGISK_PACKAGE)
        if (launch == null) {
            a.toast(tr("Magisk est introuvable sur ce robot : désinstallé, ou masqué sous un autre nom."), Ui.WARN)
            return
        }
        a.confirm(
            tr("Ouvrir Magisk ?"),
            tr("Magisk donne à Toque l'accès root dont il a besoin. Vous pouvez y régler ses notifications. N'y lancez jamais « Installation directe » et refusez toute réinstallation proposée : elle réécrit le démarrage du robot."),
            tr("Ouvrir"),
        ) { openOutside(launch) }
    }

    /** Ouvre [intent] hors de Toque, avec le bouton « Retour à Toque » : le robot n'a pas de touche Retour. */
    fun openOutside(intent: Intent) {
        a.tasks.launch(
            name = "hors-toque",
            work = { ReturnBubble.ensurePermission(a) },
            onUi = { ok ->
                if (!ok) {
                    a.toast(tr("Impossible d'afficher le bouton « Retour à Toque » (root ?) : ouverture annulée"), Ui.WARN)
                    return@launch
                }
                a.prefs.returnBubble = true
                ReturnBubble.start(a)
                try {
                    a.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                    a.prefs.returnBubble = false
                    ReturnBubble.stop(a)
                }
            },
        )
    }

    /**
     * Ouvre [intent] hors de Toque sans le bouton « Retour à Toque » : pour un écran qui a sa propre flèche de
     * retour et se referme sur Toque (les réglages du clavier d'Android 6 et ceux de HeliBoard, essayés sur un
     * SKMC 1100 A1). Sans ce bouton, Android 6 ne refuse pas les demandes de permission de cet écran.
     */
    fun openWithItsOwnWayBack(intent: Intent) {
        try {
            a.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            a.toast(tr("Cet écran ne s'ouvre pas depuis Toque."), Ui.WARN)
        }
    }

    companion object {
        /** L'appli Magisk sous son nom d'origine (son réglage « Masquer l'appli » lui en donne un autre). */
        const val MAGISK_PACKAGE = "com.topjohnwu.magisk"
    }
}
