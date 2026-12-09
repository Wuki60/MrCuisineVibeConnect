package app.toque.ui

import android.os.Handler
import android.os.Looper
import android.view.View
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Exécuteur léger d'arrière-plan pour l'interface : un pool de fils démons partagé et des
 * portées annulables liées au détachement d'une vue, au masquage d'un écran ou à la destruction
 * de l'activité. Les retours vers l'interface ne sont exécutés que tant que la tâche est active.
 */
object UiTasks {
    private val main = Handler(Looper.getMainLooper())
    private val seq = AtomicInteger(0)
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "toque-ui-${seq.incrementAndGet()}").apply { isDaemon = true }
    }

    /** Poignée d'une tâche en cours, annulable individuellement ou avec sa portée. */
    interface Handle {
        val active: Boolean
        fun cancel()
    }

    /** Contexte transmis aux tâches qui publient une progression ou plusieurs étapes vers l'interface. */
    interface TaskContext : Handle {
        fun postUi(block: () -> Unit)
    }

    /**
     * Portée de tâches : [cancelAll] annule les tâches en cours tout en laissant la portée
     * réutilisable (écran masqué puis réaffiché) ; [dispose] la ferme définitivement.
     */
    class Scope internal constructor() {
        private val lock = Any()
        private var disposed = false
        private var generation = 0
        private val running = CopyOnWriteArraySet<TaskHandle>()

        /** Lance [work] en arrière-plan, puis [onUi] sur le fil principal si encore actif. */
        fun <T> launch(
            name: String,
            work: () -> T,
            onUi: (T) -> Unit,
        ): Handle = launchContext(name) { task ->
            val result = work()
            task.postUi { onUi(result) }
        }

        /** Lance [work] avec accès à [TaskContext.postUi] pour poster sur l'interface si actif. */
        fun launchContext(
            name: String,
            work: (TaskContext) -> Unit,
        ): Handle {
            val handle: TaskHandle
            synchronized(lock) {
                if (disposed) return CancelledHandle
                handle = TaskHandle(this, generation, name)
                running.add(handle)
            }
            handle.submit(work)
            return handle
        }

        /** Annule les tâches en cours ; la portée reste utilisable pour de nouvelles tâches. */
        fun cancelAll() {
            val toCancel: List<TaskHandle>
            synchronized(lock) {
                generation++
                toCancel = running.toList()
                running.clear()
            }
            for (h in toCancel) h.markCancelled()
        }

        /** Ferme définitivement la portée (destruction de l'activité). */
        fun dispose() {
            val toCancel: List<TaskHandle>
            synchronized(lock) {
                disposed = true
                generation++
                toCancel = running.toList()
                running.clear()
            }
            for (h in toCancel) h.markCancelled()
        }

        internal fun isAlive(gen: Int): Boolean = synchronized(lock) { !disposed && generation == gen }
        internal fun finish(h: TaskHandle) { running.remove(h) }
    }

    fun scope(): Scope = Scope()

    /**
     * Portée liée au détachement d'une vue : les tâches en cours sont annulées dès que [view]
     * quitte la fenêtre (ex. fermeture d'une carte modale).
     */
    fun forView(view: View): Scope {
        val scope = Scope()
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                scope.cancelAll()
            }
        })
        return scope
    }

    /** Tâche simple en arrière-plan sans retour vers l'interface (ex. commande root système). */
    fun run(name: String, block: () -> Unit): Handle {
        val cancelled = AtomicBoolean(false)
        val future = AtomicReference<Future<*>?>(null)
        val handle = object : Handle {
            override val active: Boolean get() = !cancelled.get()
            override fun cancel() {
                if (cancelled.compareAndSet(false, true)) future.get()?.cancel(false)
            }
        }
        future.set(pool.submit {
            if (cancelled.get()) return@submit
            val prev = Thread.currentThread().name
            Thread.currentThread().name = "toque-$name"
            try {
                block()
            } finally {
                Thread.currentThread().name = prev
            }
        })
        return handle
    }

    private object CancelledHandle : Handle {
        override val active: Boolean = false
        override fun cancel() {}
    }

    internal class TaskHandle(
        private val scope: Scope,
        private val gen: Int,
        private val name: String,
    ) : TaskContext {
        private val cancelled = AtomicBoolean(false)
        private val future = AtomicReference<Future<*>?>(null)

        override val active: Boolean
            get() = !cancelled.get() && scope.isAlive(gen)

        override fun cancel() {
            markCancelled()
            scope.finish(this)
        }

        internal fun markCancelled() {
            if (cancelled.compareAndSet(false, true)) future.get()?.cancel(false)
        }

        internal fun submit(work: (TaskContext) -> Unit) {
            future.set(pool.submit {
                if (!active) {
                    scope.finish(this)
                    return@submit
                }
                val prev = Thread.currentThread().name
                Thread.currentThread().name = "toque-$name"
                try {
                    work(this)
                } finally {
                    Thread.currentThread().name = prev
                    scope.finish(this)
                }
            })
        }

        override fun postUi(block: () -> Unit) {
            if (!active) return
            main.post {
                if (active) block()
            }
        }
    }
}
