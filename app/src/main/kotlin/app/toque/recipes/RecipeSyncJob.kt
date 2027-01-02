package app.toque.recipes

import app.toque.ToqueApp
import app.toque.core.i18n.tr
import android.os.Handler
import android.os.Looper

/** Start an online sync from Settings or at the end of first-run setup. Must be called on the UI thread. */
object RecipeSyncJob {
    fun start(app: ToqueApp, done: (LidlSync.Report) -> Unit = {}): Boolean {
        if (SyncProgress.running || OnlineSync.isRunning) return false
        SyncProgress.start(tr("Synchronisation en cours… (quelques minutes)"))
        Thread {
            val result = OnlineSync(app, app.prefs, app.recipes, app.log).sync()
            Handler(Looper.getMainLooper()).post { done(result) }
        }.start()
        return true
    }
}
