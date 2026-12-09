package app.toque.ui.screens.settings

import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.Prefs
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.mealie.MealieRecipes
import app.toque.core.recipes.CommunityRecipes
import app.toque.core.recipes.McOnline
import app.toque.core.recipes.UserRecipes
import app.toque.recipes.LidlSync
import app.toque.recipes.OnlineSync
import app.toque.recipes.RecipeFiles
import app.toque.recipes.SyncProgress
import app.toque.ui.Icon
import app.toque.ui.Ui
import app.toque.ui.screens.MealieLinkScreen
import app.toque.ui.screens.SiteLinkScreen

/**
 * Panneau « Recettes » : les cinq sources (Lidl, toqueapp.org, Mealie, Mes recettes, Appli d'origine),
 * la synchronisation, l'import/export et le suivi des comptes liés.
 */
internal class RecipesSettingsPanel(private val ui: SettingsUi) {
    /** D'où viennent les recettes : une pastille chacune, en haut de la famille « Recettes ». */
    private enum class Source { LIDL, SITE, MEALIE, MINE, STOCK }

    private val a = ui.a
    private val c = ui.c
    private var source = Source.LIDL
    private lateinit var sourceRow: LinearLayout
    private val sourcePages = ArrayList<LinearLayout>()
    private lateinit var syncText: TextView
    private lateinit var syncBtn: View
    private lateinit var stopSyncBtn: View
    /** Absent sur un robot dont la base de l'appli d'origine n'est pas encore lue (Smart). */
    private var importBtn: View? = null
    private lateinit var accountText: TextView
    private lateinit var accountButtons: LinearLayout
    private lateinit var siteText: TextView
    private lateinit var siteBtn: View
    private lateinit var mealieText: TextView
    private lateinit var mealieButtons: LinearLayout

    private var unsubSync: (() -> Unit)? = null
    private var unsubSite: (() -> Unit)? = null
    private var unsubMealie: (() -> Unit)? = null

    fun build(p: LinearLayout) {
        sourceRow = Ui.horizontal(c)
        // Cinq pastilles : dans une langue aux mots longs, la rangée défile plutôt que de couper la dernière.
        p.addView(HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(sourceRow)
        }, Ui.lp(t = 10, b = 10))
        ui.line(p)
        for (s in Source.values()) {
            val page = Ui.vertical(c)
            sourcePages += page
            p.addView(page, Ui.lp())
            when (s) {
                Source.LIDL -> lidlPage(page)
                Source.SITE -> communityPage(page)
                Source.MEALIE -> mealiePage(page)
                Source.MINE -> myRecipesPage(page)
                Source.STOCK -> stockAppPage(page)
            }
        }
        renderSources()
    }

    fun onShow() {
        refreshSync()
        renderAccount()
        refreshSite()
        refreshMealie()
        unsubSync = SyncProgress.onChange { refreshSync() }
        unsubSite = a.app.site.onChange { renderAccount(); refreshSite() }
        unsubMealie = a.app.mealie.onChange { refreshMealie() }
    }

    fun onHide() {
        unsubSync?.invoke()
        unsubSync = null
        unsubSite?.invoke()
        unsubSite = null
        unsubMealie?.invoke()
        unsubMealie = null
    }

    fun onRecipesChanged() {
        refreshSync()
        refreshSite()
        refreshMealie()
    }

    /** Les pastilles des sources de recettes, et la page de celle qui est choisie. */
    private fun renderSources() {
        ui.dismissOpenList()
        sourceRow.removeAllViews()
        for (s in Source.values()) {
            sourceRow.addView(Ui.toggleChip(c, when (s) {
                Source.LIDL -> "Lidl"
                Source.SITE -> "toqueapp.org"
                Source.MEALIE -> "Mealie"
                Source.MINE -> tr("Mes recettes")
                Source.STOCK -> tr("Appli d'origine")
            }, source == s) { source = s; renderSources() }.apply { setPadding(Ui.u(15), Ui.u(10), Ui.u(15), Ui.u(10)) },
                Ui.lp(Ui.WRAP, Ui.WRAP, r = if (s == Source.values().last()) 0 else 8))
            sourcePages[s.ordinal].visibility = if (source == s) View.VISIBLE else View.GONE
        }
    }

    /** Recettes Lidl, téléchargées de monsieur-cuisine.com. */
    private fun lidlPage(p: LinearLayout) {
        val chosen = a.prefs.robot
        val texts = Ui.vertical(c)
        syncText = Ui.text(c, "", 16f, Ui.TEXT).apply { setLineSpacing(0f, 1.15f) }
        texts.addView(syncText)
        texts.addView(ui.hint(if (chosen.lidlDevice == "MC2.0") tr("Toque télécharge lui-même les recettes officielles du Monsieur Cuisine connect sur monsieur-cuisine.com (sans compte).")
            else tr("Toque télécharge lui-même les recettes officielles du %s sur monsieur-cuisine.com (sans compte).", chosen.displayName)), Ui.lp(t = 6))
        val buttons = Ui.horizontal(c)
        syncBtn = Ui.button(c, tr("Synchroniser"), Ui.Style.PRIMARY, Icon.Kind.SYNC, height = 52, textSize = 18f) { sync(online = true) }
        buttons.addView(syncBtn)
        // Visible seulement pendant une synchronisation ; ce qui est déjà fait est gardé.
        stopSyncBtn = Ui.button(c, tr("Arrêter"), Ui.Style.SECONDARY, Icon.Kind.STOP, height = 52, textSize = 18f) { SyncProgress.requestStop() }
        buttons.addView(stopSyncBtn, Ui.lp(Ui.WRAP, Ui.WRAP, l = 10))
        p.addView(ui.setting(texts, buttons), Ui.lp(t = 8, b = 8))
        ui.line(p)
        val recipeLangs = McOnline.RECIPE_LANGUAGES.map { code ->
            code to when (code) {
                "auto" -> tr("Automatique (selon l'interface)")
                "es-ES" -> "Español"
                "fr-FR" -> "Français"
                "en-US" -> "English"
                "de-DE" -> "Deutsch"
                "it-IT" -> "Italiano"
                "pt-PT" -> "Português"
                "nl-NL" -> "Nederlands"
                "pl-PL" -> "Polski"
                else -> code
            }
        }
        p.addView(ui.choice(tr("Langue des recettes"), ui.dropdown(recipeLangs, a.prefs.recipeLanguage) { code ->
            a.prefs.recipeLanguage = code
            a.toast(tr("Pris en compte à la prochaine synchronisation"))
        }), Ui.lp(t = 8, b = 8))
        ui.line(p)
        p.addView(ui.toggle(tr("Synchro automatique chaque nuit"), a.prefs.autoSync) { a.prefs.autoSync = it }, Ui.lp(t = 8, b = 8))
        ui.line(p)
        p.addView(ui.toggle(tr("Recettes des autres langues"), a.prefs.foreignRecipes) {
            a.prefs.foreignRecipes = it
            a.toast(tr("Pris en compte à la prochaine synchronisation"))
        }, Ui.lp(t = 8))
        p.addView(ui.hint(tr("Ajoute les recettes qui n'existent pas dans votre langue, prises en anglais, français, allemand, espagnol… Chacune n'apparaît qu'une fois, avec sa langue sur la vignette.")),
            Ui.lp(t = 4, b = 8))
    }

    /** Recettes de la communauté (toqueapp.org), reçues sans compte ; et le compte Toque, facultatif. */
    private fun communityPage(p: LinearLayout) {
        p.addView(ui.toggle(tr("Recevoir les recettes de la communauté"), a.prefs.siteCommunity) { on ->
            a.app.site.setCommunity(on)
            refreshSite()
        }, Ui.lp(t = 8))
        p.addView(ui.hint(tr("Les recettes partagées sur toqueapp.org, reçues sans compte. Celles que la communauté a traduites arrivent dans votre langue.")),
            Ui.lp(t = 4, b = 8))
        ui.line(p)
        siteText = Ui.text(c, "", 16f, Ui.TEXT).apply { setLineSpacing(0f, 1.15f) }
        siteBtn = Ui.button(c, tr("Synchroniser"), Ui.Style.SECONDARY, Icon.Kind.SYNC, height = 52, textSize = 18f) {
            a.app.site.sync { r -> r?.let { a.toast(it.message, if (it.ok) Ui.OK else Ui.WARN) } }
        }
        p.addView(ui.setting(siteText, siteBtn), Ui.lp(t = 8, b = 8))

        ui.group(p, tr("Compte Toque"))
        accountText = ui.hint("")
        accountButtons = Ui.horizontal(c)
        p.addView(ui.setting(accountText, accountButtons), Ui.lp(t = 8, b = 8))
    }

    /** Un serveur Mealie auto-hébergé : ses recettes arrivent en lecture seule, réglages proposés à vérifier. */
    private fun mealiePage(p: LinearLayout) {
        p.addView(ui.hint(tr("Vous hébergez vos recettes avec Mealie ? Reliez le robot à votre serveur : toutes ses recettes arrivent dans Toque, chaque nuit et à la demande. Les réglages écrits dans les étapes (« 5 min/100 °C/vitesse 1 ») sont proposés, à vérifier avant de lancer.")),
            Ui.lp(t = 6, b = 8))
        mealieText = Ui.text(c, "", 16f, Ui.TEXT).apply { setLineSpacing(0f, 1.15f) }
        mealieButtons = Ui.horizontal(c)
        p.addView(ui.setting(mealieText, mealieButtons), Ui.lp(t = 8, b = 8))
    }

    private fun refreshMealie() {
        if (!::mealieText.isInitialized) return
        val m = a.app.mealie
        val prefs = a.prefs
        mealieButtons.removeAllViews()
        if (!prefs.mealieLinked) {
            mealieText.text = tr("Aucun serveur Mealie relié.")
            mealieButtons.addView(Ui.button(c, tr("Relier mon serveur"), Ui.Style.PRIMARY, Icon.Kind.LINK, height = 52, textSize = 18f) { a.push(MealieLinkScreen(a)) })
            return
        }
        val last = prefs.mealieLastResult
        val first = when {
            m.busy -> tr("Synchronisation en cours…")
            last.isEmpty() -> tr("Jamais synchronisé")
            else -> tr("Dernière synchro le %s", lastLine(last, prefs.mealieLastLang, prefs.mealieLastMs))
        }
        val repo = a.app.recipes
        val n = if (repo.loaded) repo.index.entries.count { MealieRecipes.isMealie(it.id) } else 0
        mealieText.text = tr("Relié à %s", prefs.mealieUrl) + "\n" + first + if (repo.loaded) "\n" + tr("%d recettes Mealie dans Toque", n) else ""
        val sync = Ui.button(c, tr("Synchroniser"), Ui.Style.SECONDARY, Icon.Kind.SYNC, height = 52, textSize = 18f) {
            m.sync { r -> r?.let { a.toast(it.message, if (it.ok) Ui.OK else Ui.WARN) } }
        }
        Ui.setButtonEnabled(sync, !m.busy)
        mealieButtons.addView(sync, Ui.lp(Ui.WRAP, Ui.WRAP, r = 10))
        mealieButtons.addView(Ui.button(c, tr("Délier"), Ui.Style.GHOST, Icon.Kind.CLOSE, height = 52, textSize = 18f) {
            a.confirm(tr("Délier le serveur Mealie ?"), tr("Les recettes Mealie partent du robot ; elles restent sur votre serveur. Vos versions dans Mes recettes restent."), tr("Délier")) {
                m.unlink()
                a.toast(tr("Serveur Mealie délié"))
            }
        })
    }

    /** Les recettes écrites sur ce robot : un fichier pour les sauvegarder ou les passer à un autre robot. */
    private fun myRecipesPage(p: LinearLayout) {
        p.addView(ui.hint(tr("Sauvegardez vos recettes, ou passez-les à un autre robot, avec le fichier %s du dossier Download.", UserRecipes.FILE_NAME)), Ui.lp(t = 12))
        val files = Ui.horizontal(c)
        files.addView(Ui.button(c, tr("Exporter"), Ui.Style.SECONDARY, Icon.Kind.UPLOAD, height = 52, textSize = 18f) { recipeFiles(export = true) }, Ui.lp(Ui.WRAP, Ui.WRAP, r = 10))
        files.addView(Ui.button(c, tr("Importer"), Ui.Style.SECONDARY, Icon.Kind.DOWNLOAD, height = 52, textSize = 18f) { recipeFiles(export = false) })
        p.addView(files, Ui.lp(t = 12, b = 8))
    }

    /** L'appli d'origine du robot : y reprendre ses recettes (là où Toque sait lire sa base), ou l'ouvrir. */
    private fun stockAppPage(p: LinearLayout) {
        val buttons = Ui.horizontal(c)
        if (a.prefs.robot.stockImport) {
            p.addView(ui.hint(tr("Autre source : les recettes déjà présentes dans l'appli d'origine du robot (remplacent celles du site).")), Ui.lp(t = 12))
            val btn = Ui.button(c, tr("Importer de l'appli d'origine"), Ui.Style.SECONDARY, height = 52, textSize = 18f) { sync(online = false) }
            buttons.addView(btn, Ui.lp(Ui.WRAP, Ui.WRAP, r = 10))
            importBtn = btn
        }
        buttons.addView(Ui.button(c, tr("Ouvrir l'appli d'origine"), Ui.Style.GHOST, Icon.Kind.LINK, height = 52, textSize = 18f) { a.openVendorApp() })
        p.addView(buttons, Ui.lp(t = 12, b = 8))
    }

    private fun sync(online: Boolean) {
        if (SyncProgress.running) return
        if (!online && a.prefs.mode != Prefs.Mode.HARDWARE) {
            a.toast(tr("Disponible une fois Toque installé sur le robot (mode Machine réelle)"), Ui.WARN)
            return
        }
        if (!online && !a.prefs.robot.stockImport) {
            // Base de l'appli d'origine du Smart : format pas encore relevé.
            a.toast(tr("Pas encore possible sur ce robot : utilisez « Synchroniser »"), Ui.WARN)
            return
        }
        // L'avancement vit dans SyncProgress, pas dans cet écran : on peut le quitter et y revenir.
        SyncProgress.start(tr("Synchronisation en cours… (quelques minutes)"), stoppable = online)
        val app = a.app
        a.tasks.launch(
            name = "synchro",
            work = {
                if (online) OnlineSync(app, app.prefs, app.recipes, app.log).sync()
                else try {
                    LidlSync(app, app.prefs, app.recipes, app.log).importNow { SyncProgress.report(it) }
                } finally {
                    SyncProgress.finished()
                }
            },
            onUi = { r -> a.toast(r.message, if (r.ok) Ui.OK else Ui.WARN) },
        )
    }

    private fun recipeFiles(export: Boolean) {
        a.withStorage { ok ->
            if (!ok) { a.toast(tr("Accès au dossier Download refusé"), Ui.WARN); return@withStorage }
            a.tasks.launch(
                name = "recettes-fichiers",
                work = {
                    val files = RecipeFiles(a.app.recipes, a.app.log)
                    if (export) files.export() else files.import()
                },
                onUi = { r -> a.toast(r.message, if (r.ok) Ui.OK else Ui.WARN) },
            )
        }
    }

    private fun refreshSync() {
        val progress = SyncProgress.message
        val running = progress != null
        // Pendant une synchronisation : rien à relancer, et un bouton pour l'arrêter.
        Ui.setButtonEnabled(syncBtn, !running)
        importBtn?.let { Ui.setButtonEnabled(it, !running) }
        stopSyncBtn.visibility = if (running && SyncProgress.stoppable) View.VISIBLE else View.GONE
        Ui.setButtonEnabled(stopSyncBtn, !SyncProgress.stopRequested)
        val last = a.prefs.lastSyncResult
        val first = when {
            progress == null -> if (last.isEmpty()) tr("Jamais synchronisé") else tr("Dernière synchro le %s", lastLine(last, a.prefs.lastSyncLang, a.prefs.lastSyncMs))
            SyncProgress.stopRequested -> tr("Arrêt en cours…")
            else -> progress
        }
        // Le nombre de recettes reste affiché sous l'avancement : « Recettes : 343 / 1667 » compte les fiches relues, pas le catalogue.
        val repo = a.app.recipes
        syncText.text = first + "\n" + if (repo.loaded) tr("%d recettes dans Toque", repo.count) +
            // Recettes enregistrées mais pas faisables sur ce robot (autre robot, programme absent).
            (if (repo.hiddenCount > 0) "\n" + tr("%d recettes masquées : pas faites pour ce robot", repo.hiddenCount) else "")
            else tr("Chargement des recettes…")
    }

    /**
     * Ligne « date : résultat » d'une synchro. Écrite dans une autre langue que celle de l'appli
     * (langue changée depuis) : seulement la date, dans la langue d'aujourd'hui, plutôt qu'un texte
     * dans l'ancienne langue. Le résultat complet revient à la synchro suivante.
     */
    private fun lastLine(text: String, lang: String, ms: Long): String =
        if (lang.isEmpty() || lang == I18n.code || ms <= 0) text
        else java.text.SimpleDateFormat(tr("dd/MM à HH:mm"), I18n.locale).format(java.util.Date(ms))

    private fun renderAccount() {
        accountButtons.removeAllViews()
        val prefs = a.prefs
        if (prefs.siteLinked) {
            accountText.text = tr("Relié au compte « %s ». Vos favoris du site arrivent sur le robot, et vous pouvez publier vos recettes.", prefs.siteUser)
            accountButtons.addView(Ui.button(c, tr("Délier"), Ui.Style.GHOST, Icon.Kind.CLOSE, height = 52, textSize = 18f) {
                a.confirm(tr("Délier le robot ?"), tr("Le robot ne recevra plus vos favoris du site. Les recettes déjà reçues restent."), tr("Délier")) {
                    a.app.site.unlink()
                    a.toast(tr("Robot délié du compte"))
                }
            })
        } else {
            accountText.text = tr("Aucun compte relié. Le compte est facultatif : relié, le robot reçoit vos favoris du site et vous pouvez publier vos recettes depuis le robot.")
            accountButtons.addView(Ui.button(c, tr("Relier mon compte"), Ui.Style.PRIMARY, Icon.Kind.LINK, height = 52, textSize = 18f) { a.push(SiteLinkScreen(a)) })
        }
    }

    private fun refreshSite() {
        val site = a.app.site
        val prefs = a.prefs
        val on = prefs.siteCommunity || prefs.siteLinked
        Ui.setButtonEnabled(siteBtn, on && !site.busy)
        val last = prefs.siteLastResult
        val first = when {
            site.busy -> tr("Synchronisation en cours…")
            last.isEmpty() -> tr("Jamais synchronisé")
            else -> tr("Dernière synchro le %s", lastLine(last, prefs.siteLastLang, prefs.siteLastMs))
        }
        val repo = a.app.recipes
        val n = if (repo.loaded) repo.index.entries.count { CommunityRecipes.isCommunity(it.id) } else 0
        siteText.text = first + if (repo.loaded) "\n" + tr("%d recettes de la communauté dans Toque", n) else ""
    }
}
