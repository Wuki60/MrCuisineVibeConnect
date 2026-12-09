package app.toque

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import app.toque.core.companion.client.CompanionClient
import app.toque.machine.MachineService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import java.io.File

/**
 * Outils communs aux essais Robolectric d'interface dans `:app` : file principale, attente active,
 * parcours de l'arbre de vues, vérifications de mise en page, captures d'écran et compagnon local.
 */

/** Retourne l'application de test [ScreenshotApp]. */
internal fun screenshotApp(): ScreenshotApp = RuntimeEnvironment.getApplication() as ScreenshotApp

/** Fait tourner la file principale Robolectric [rounds] fois avec de courtes pauses. */
internal fun idle(rounds: Int = 1) {
    repeat(rounds) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(20)
    }
    shadowOf(Looper.getMainLooper()).idle()
}

/**
 * Attend que [cond] devienne vraie avant [timeoutMs] ms.
 * Vide la file principale entre chaque essai lorsque [idleMain] est vrai.
 */
internal fun waitFor(
    what: String,
    timeoutMs: Long = 10_000,
    idleMain: Boolean = true,
    stepMs: Long = 30,
    cond: () -> Boolean,
) {
    val end = System.currentTimeMillis() + timeoutMs
    while (!cond()) {
        assertTrue("attente trop longue : $what", System.currentTimeMillis() < end)
        if (idleMain) idle()
        Thread.sleep(stepMs)
    }
}

/** Variante sans vidage du Looper (pour les tests sans activité qui attendent un fil d'arrière-plan). */
internal fun waitForBackground(
    what: String,
    timeoutMs: Long = 20_000,
    stepMs: Long = 10,
    cond: () -> Boolean,
) = waitFor(what, timeoutMs = timeoutMs, idleMain = false, stepMs = stepMs, cond = cond)

/** Exécute [block] hors du fil principal tout en laissant tourner le Looper (requêtes HTTP du compagnon). */
internal fun <T> offMain(block: () -> T): T {
    var out: Any? = null
    var error: Throwable? = null
    val t = Thread { try { out = block() } catch (e: Throwable) { error = e } }
    t.start()
    val end = System.currentTimeMillis() + 15_000
    while (t.isAlive && System.currentTimeMillis() < end) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(10)
    }
    t.join(1_000)
    error?.let { throw it }
    @Suppress("UNCHECKED_CAST")
    return out as T
}

/** Démarre le service machine simulé et le lie à [app]. */
internal fun bindMachineService(app: Application): ServiceController<MachineService> {
    val controller = Robolectric.buildService(MachineService::class.java).create()
    val service = controller.get()
    shadowOf(app).setComponentNameAndServiceForBindService(
        ComponentName(app, MachineService::class.java),
        service.onBind(Intent(app, MachineService::class.java)),
    )
    return controller
}

/** Ouvre le pairage sur le compagnon de [app], appaire un client local et referme le pairage. */
internal fun pairPhone(app: ToqueApp): CompanionClient {
    val hub = app.companion!!.hub
    val o = hub.pairing.open()
    idle()
    waitFor("serveur ouvert") { hub.running && hub.port > 0 }
    val phone = CompanionClient("127.0.0.1", hub.port)
    offMain { phone.pairWithCode(o.code) }
    hub.pairing.close()
    return phone
}

/** Premier [TextView] de texte exact [text] trouvé dans l'arbre [v], ou `null`. */
internal fun findText(v: View, text: String): TextView? {
    if (v is TextView && v.text.toString() == text) return v
    if (v is ViewGroup) for (i in 0 until v.childCount) findText(v.getChildAt(i), text)?.let { return it }
    return null
}

/** Tous les [TextView] de texte exact [text] dans l'arbre [v], dans l'ordre de parcours. */
internal fun findAll(v: View, text: String, out: MutableList<TextView> = ArrayList()): MutableList<TextView> {
    if (v is TextView && v.text.toString() == text) out += v
    if (v is ViewGroup) for (i in 0 until v.childCount) findAll(v.getChildAt(i), text, out)
    return out
}

/** Tous les [TextView] contenus dans l'arbre [v]. */
internal fun texts(v: View, out: MutableList<TextView> = ArrayList()): List<TextView> {
    if (v is TextView) out += v
    if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
    return out
}

/** Vrai si [v] et tous ses parents ont la visibilité `View.VISIBLE`. */
internal fun shown(v: View?): Boolean {
    var x: View? = v ?: return false
    while (x != null) {
        if (x.visibility != View.VISIBLE) return false
        x = x.parent as? View
    }
    return true
}

/** Vrai si un [TextView] de texte exact [text] est visible quelque part dans [root]. */
internal fun onScreen(root: View, text: String): Boolean =
    texts(root).any { it.text.toString() == text && shown(it) }

/** Dernier [TextView] visible portant exactement [text] dans [root], ou `null`. */
internal fun findShown(root: View, text: String): TextView? = findAll(root, text).lastOrNull { shown(it) }

/** Nombre de [TextView] visibles portant exactement [text] dans [root]. */
internal fun countShown(root: View, text: String): Int = findAll(root, text).count { shown(it) }

/** Remonte depuis le [TextView] portant [text] dans [root] jusqu'au premier ancêtre cliquable. */
internal fun clickable(root: View, text: String): View {
    var v: View = findText(root, text) ?: throw AssertionError("texte absent : $text")
    while (!v.isClickable) v = v.parent as View
    return v
}

/** Clique sur l'élément portant [text] dans [root] puis laisse l'interface se stabiliser. */
internal fun click(root: View, text: String) {
    clickable(root, text).performClick()
    idle(3)
}

/**
 * Rien de coupé ni de poussé hors de sa carte : chaque vue visible tient dans son parent, chaque
 * texte affiche toutes ses lignes, sans points de suspension.
 */
internal fun assertNothingCut(v: View, where: String) {
    if (v.visibility != View.VISIBLE) return
    val parent = v.parent as? View
    // Une zone qui défile contient plus grand qu'elle : c'est voulu (la rangée des sources, dans une langue aux mots longs).
    if (parent != null && parent !is ScrollView && parent !is HorizontalScrollView) {
        assertTrue("$where : ${describeView(v)} dépasse à droite (${v.right} > ${parent.width})", v.right <= parent.width)
        assertTrue("$where : ${describeView(v)} dépasse en bas (${v.bottom} > ${parent.height})", v.bottom <= parent.height)
    }
    if (v is TextView && v !is EditText && v.text.isNotEmpty()) {
        val l = v.layout
        assertNotNull("$where : ${describeView(v)} sans mise en page", l)
        assertTrue(
            "$where : ${describeView(v)} coupé (${l.height} > ${v.height - v.paddingTop - v.paddingBottom})",
            l.height <= v.height - v.paddingTop - v.paddingBottom,
        )
        for (line in 0 until l.lineCount) assertEquals("$where : ${describeView(v)} abrégé", 0, l.getEllipsisCount(line))
    }
    if (v is ViewGroup) for (i in 0 until v.childCount) assertNothingCut(v.getChildAt(i), where)
}

private fun describeView(v: View): String = if (v is TextView) "« ${v.text} »" else v.javaClass.simpleName

/** Mesure, place et enregistre une capture PNG de [root] sous `[outDir]/[name].png`. */
internal fun captureShot(
    root: View,
    outDir: File,
    name: String,
    idleRounds: Int = 3,
    width: Int = 1024,
    height: Int = 600,
) {
    if (idleRounds > 0) idle(idleRounds)
    root.measure(
        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
    )
    root.layout(0, 0, width, height)
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    root.draw(Canvas(bmp))
    File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
