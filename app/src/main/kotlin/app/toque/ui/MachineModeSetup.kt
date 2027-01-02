package app.toque.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import app.toque.Prefs
import app.toque.core.i18n.tr
import app.toque.core.machine.RootShell
import app.toque.core.machine.Verdict
import app.toque.core.robot.RobotProfile
import app.toque.recipes.LidlSync

/** Shared mode confirmation and root preparation for Settings and the first-run assistant. */
object MachineModeSetup {
    var applying = false
        private set

    // A timed-out request may still take effect. Reapply the saved configuration before releasing the port.
    private fun rejected(a: MainActivity, verdict: Verdict, done: (Boolean) -> Unit) {
        a.refusal(verdict)
        if (verdict.has("timeout") || verdict.has("ipc")) {
            a.machine.reconfigure { restored ->
                if (!restored.ok) a.refusal(restored)
                done(restored.ok)
            }
        } else done(true)
    }

    fun selectRobot(a: MainActivity, robot: RobotProfile, simulation: Boolean, done: (Boolean) -> Unit) {
        if (applying || a.snapshot.busy) {
            a.toast(if (applying) tr("Vérifications…") else tr("Impossible pendant un programme"), Ui.WARN)
            done(false)
            return
        }
        val prefs = a.prefs
        val real = prefs.mode == Prefs.Mode.HARDWARE
        if (real && (simulation || (prefs.robotConfirmed && prefs.robotId != robot.id))) {
            a.toast(tr("Passez d'abord en mode Démo pour changer de robot."), Ui.WARN)
            done(false)
            return
        }
        applying = true
        val previousId = if (simulation) prefs.simulationRobot?.id.orEmpty() else prefs.robotId
        fun complete(ok: Boolean) {
            applying = false
            done(ok)
        }
        fun result(verdict: Verdict) {
            if (verdict.ok) {
                if (real || prefs.saveRobotSelection(robot.id, simulation)) complete(true)
                else {
                    if (!prefs.saveRobotSelection(previousId, simulation)) a.app.log.write("machine", "échec de restauration du modèle")
                    rejected(a, Verdict.refuse("ipc", tr("écriture impossible"))) { complete(false) }
                }
            } else {
                if (real && !prefs.saveRobotSelection(previousId, simulation = false))
                    a.app.log.write("machine", "échec de restauration du modèle")
                rejected(a, verdict) { complete(false) }
            }
        }
        if (real) {
            // The legacy model picker can confirm a robot while already in hardware mode.
            // The service must read that confirmation from disk, never from a simulation request.
            if (!prefs.saveRobotSelection(robot.id, simulation = false)) {
                if (!prefs.saveRobotSelection(previousId, simulation = false))
                    a.app.log.write("machine", "échec de restauration du modèle")
                a.refusal(Verdict.refuse("ipc", tr("écriture impossible")))
                complete(false)
                return
            }
            a.machine.reconfigure(::result)
        } else {
            val effective = if (simulation) robot else prefs.simulationRobot ?: robot
            a.machine.reconfigureModel(effective, ::result)
        }
    }

    fun bowlSwitch(a: MainActivity, invert: Boolean, pending: (Boolean) -> Unit = {}, changed: () -> Unit = {}) =
        Ui.confirmedSwitchRow(a, if (invert) tr("Inverser le capteur du bol") else tr("Exiger la détection du bol"),
            if (invert) a.prefs.invertBowl else a.prefs.requireBowl) { on, confirm ->
            if (applying || a.snapshot.busy) {
                a.toast(if (applying) tr("Vérifications…") else tr("Arrêtez d'abord le programme en cours"), Ui.WARN)
                return@confirmedSwitchRow
            }
            applying = true
            pending(true)
            fun finished() {
                applying = false
                pending(false)
            }
            val previousRequire = a.prefs.requireBowl
            val previousInvert = a.prefs.invertBowl
            val require = if (invert) previousRequire else on
            val inverted = if (invert) on else previousInvert
            a.machine.reconfigureBowl(require, inverted) { v ->
                if (!v.ok) {
                    rejected(a, v) { finished() }
                    return@reconfigureBowl
                }
                if (!a.prefs.saveBowlSettings(require, inverted)) {
                    if (!a.prefs.saveBowlSettings(previousRequire, previousInvert))
                        a.app.log.write("machine", "échec de restauration du capteur du bol")
                    rejected(a, Verdict.refuse("ipc", tr("écriture impossible"))) { finished() }
                    return@reconfigureBowl
                }
                if (!invert) a.app.companion?.setRequireBowl(require)
                confirm()
                finished()
                changed()
            }
        }

    fun apply(a: MainActivity, mode: Prefs.Mode, host: String, port: Int,
              pending: (Boolean) -> Unit = {}, done: (Boolean) -> Unit) =
        changeMode(a, mode, host, port, false, pending, done)

    fun restoreVendor(a: MainActivity, done: (Boolean) -> Unit) =
        changeMode(a, Prefs.Mode.DEMO, a.prefs.twinHost, a.prefs.twinPort, true, {}, done)

    fun recoverVendor(a: MainActivity) {
        if (applying || a.prefs.vendorSetupRollback == null) return
        applying = true
        a.machine.reconfigure { verdict ->
            if (!verdict.ok) a.refusal(verdict)
            restoreVendorAfterSetup(a, verdict.ok) { applying = false }
        }
    }

    private fun restoreVendorAfterSetup(a: MainActivity, portReleased: Boolean, done: () -> Unit) {
        if (a.prefs.vendorSetupRollback == null) {
            done()
            return
        }
        Thread {
            val restored = try {
                portReleased && LidlSync(a.app, a.prefs, a.app.recipes, a.app.log).restoreAfterSetup()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                a.app.log.crash("machine", e)
                false
            } catch (e: SecurityException) {
                a.app.log.crash("machine", e)
                false
            } catch (e: IllegalStateException) {
                a.app.log.crash("machine", e)
                false
            }
            a.runOnUiThread {
                if (!restored) {
                    val message = tr("Le service moteur de l'appli d'origine n'a pas pu être rétabli.")
                    a.app.log.write("machine", message)
                    a.confirm(tr("Machine réelle indisponible"), message, "OK", tr("Fermer")) {}
                }
                done()
            }
        }.start()
    }

    private fun changeMode(a: MainActivity, mode: Prefs.Mode, host: String, port: Int, returnToVendor: Boolean,
                           pending: (Boolean) -> Unit, done: (Boolean) -> Unit) {
        a.hideKeyboard()
        if (applying) {
            a.toast(tr("Vérifications…"), Ui.WARN)
            done(false)
            return
        }
        if (mode == Prefs.Mode.TWIN && port !in 1..65535) {
            a.toast(tr("Port invalide"), Ui.WARN)
            done(false)
            return
        }
        if (a.snapshot.busy) {
            a.toast(tr("Arrêtez d'abord le programme en cours"), Ui.WARN)
            done(false)
            return
        }
        if (mode == Prefs.Mode.HARDWARE && !a.prefs.robotConfirmed) {
            a.toast(tr("Choisissez d'abord votre robot"), Ui.WARN)
            done(false)
            return
        }
        if (a.prefs.vendorSetupRollback != null) {
            recoverVendor(a)
            done(false)
            return
        }
        fun begin() {
            applying = true
            pending(true)
        }
        fun complete(ok: Boolean) {
            applying = false
            pending(false)
            done(ok)
        }
        fun fail(portReleased: Boolean) = restoreVendorAfterSetup(a, portReleased) { complete(false) }
        fun requestMode() {
            if (a.snapshot.busy) {
                a.toast(tr("Arrêtez d'abord le programme en cours"), Ui.WARN)
                fail(true)
                return
            }
            val prefs = a.prefs
            val targetHost = host.trim().ifEmpty { "127.0.0.1" }
            a.machine.reconfigureMode(mode, targetHost, port) { verdict ->
                if (!verdict.ok) {
                    rejected(a, verdict, ::fail)
                    return@reconfigureMode
                }
                val before = prefs.mode
                val beforeHost = prefs.twinHost
                val beforePort = prefs.twinPort
                val beforeBoot = prefs.bootLaunch
                val beforeRobot = prefs.robot
                val rollback = prefs.vendorSetupRollback
                if (!prefs.saveMachineMode(mode, targetHost, port, !returnToVendor || beforeBoot)) {
                    // SharedPreferences updates its in-memory copy even when the disk write fails.
                    if (!prefs.saveMachineMode(before, beforeHost, beforePort, beforeBoot, rollback))
                        a.app.log.write("machine", "échec de restauration du mode")
                    rejected(a, Verdict.refuse("ipc", tr("écriture impossible")), ::fail)
                    return@reconfigureMode
                }
                a.refreshActiveRobot(beforeRobot)
                a.refreshTitle()
                if (returnToVendor) {
                    launchVendor(a, ::complete)
                } else {
                    a.toast(tr("Mode : %s", mode.label), Ui.OK)
                    complete(true)
                }
            }
        }
        if (mode != Prefs.Mode.HARDWARE || a.prefs.mode == Prefs.Mode.HARDWARE) {
            begin()
            requestMode()
            return
        }
        a.confirm(tr("Piloter la vraie machine"),
            tr("Toque va prendre le contrôle du moteur et de la chauffe à la place de l'appli d'origine.\n\n" +
                "Premier essai : bol vide, couvercle fermé, à portée de l'interrupteur principal. " +
                "Si quoi que ce soit semble anormal, coupez l'interrupteur."),
            tr("Continuer"), danger = true) {
            if (applying || a.snapshot.busy) {
                a.toast(if (applying) tr("Vérifications…") else tr("Arrêtez d'abord le programme en cours"), Ui.WARN)
                done(false)
                return@confirm
            }
            begin()
            a.toast(tr("Vérifications…"))
            Thread {
                val problems = ArrayList<String>()
                try {
                    if (!RootShell.available()) problems += tr("accès root refusé")
                    val sync = LidlSync(a, a.prefs, a.app.recipes, a.app.log)
                    if (problems.isEmpty() && sync.installed()) {
                        sync.disableForSetup()
                        if (!sync.forceStop()) problems += tr("impossible de couper l'appli d'origine du moteur")
                    }
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    a.app.log.crash("machine", e)
                    problems += tr("impossible de couper l'appli d'origine du moteur")
                } catch (e: SecurityException) {
                    a.app.log.crash("machine", e)
                    problems += tr("accès root refusé")
                } catch (e: IllegalStateException) {
                    problems += e.message ?: e.toString()
                }
                a.runOnUiThread {
                    if (problems.isNotEmpty()) {
                        a.confirm(tr("Machine réelle indisponible"), problems.joinToString("\n") { "• $it" }, "OK", tr("Fermer")) {}
                        fail(true)
                    } else requestMode()
                }
            }.start()
        }

    }

    private fun launchVendor(a: MainActivity, done: (Boolean) -> Unit) {
        Thread {
            val launch = try {
                val sync = LidlSync(a.app, a.prefs, a.app.recipes, a.app.log)
                sync.components().launch?.takeIf { sync.setVendorHardware(true) }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                a.app.log.crash("machine", e)
                null
            } catch (e: SecurityException) {
                a.app.log.crash("machine", e)
                null
            }
            a.runOnUiThread {
                if (launch == null) {
                    a.toast(tr("Appli d'origine indisponible (root ?)"), Ui.WARN)
                    done(false)
                    return@runOnUiThread
                }
                val started = try {
                    a.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                } catch (e: ActivityNotFoundException) {
                    a.toast(tr("Appli d'origine introuvable"), Ui.WARN)
                    false
                } catch (e: SecurityException) {
                    a.toast(tr("Appli d'origine indisponible (root ?)"), Ui.WARN)
                    false
                }
                if (started) a.prefs.bootLaunch = false
                done(started)
            }
        }.start()
    }
}
