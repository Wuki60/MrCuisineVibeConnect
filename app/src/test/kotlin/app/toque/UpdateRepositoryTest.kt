package app.toque

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import app.toque.core.companion.HttpHandler
import app.toque.core.companion.HttpRequest
import app.toque.core.companion.HttpResponse
import app.toque.core.companion.HttpServer
import app.toque.core.i18n.tr
import app.toque.core.robot.RobotProfiles
import app.toque.update.Updater
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ScreenshotApp::class)
class UpdateRepositoryTest {
    private lateinit var app: ToqueApp
    private lateinit var server: HttpServer
    private lateinit var base: String
    private val requests = CopyOnWriteArrayList<String>()
    @Volatile private var redirect = ""
    @Volatile private var status = 200
    @Volatile private var body = ""
    private val apk = "abc"
    @Volatile private var apkRedirect = false

    @Before fun setup() {
        app = RuntimeEnvironment.getApplication() as ToqueApp
        server = HttpServer(object : HttpHandler {
            override fun handle(request: HttpRequest): HttpResponse {
                val path = request.path
                requests += path
                val isMetadata = path.endsWith("release.json")
                val location = if (isMetadata) redirect else if (apkRedirect) "/outside.apk" else ""
                val code = if (location.isNotEmpty()) 302 else if (isMetadata) status else 200
                val headers = if (location.isNotEmpty()) mapOf("Location" to location) else emptyMap()
                return HttpResponse(code, "application/octet-stream", (if (isMetadata) body else apk).toByteArray(), headers)
            }
        }, 0, InetAddress.getByName("127.0.0.1"))
        server.start()
        base = "http://127.0.0.1:${server.boundPort}/updates/"
        assertEquals("", app.prefs.updateRepository)
        app.prefs.updateRepository = base
    }

    @After fun close() {
        server.stop()
    }

    private fun metadata(digest: String? = null, size: Int = 3): String = """{"tag_name":"v9.0.0","assets":[
        {"name":"Toque-9.0.0.apk","size":$size,"browser_download_url":"https://outside.invalid/connect.apk"${digest?.let { ",\"digest\":\"sha256:$it\"" }.orEmpty()}},
        {"name":"Toque-smart-9.0.0.apk","size":$size,"browser_download_url":"https://outside.invalid/smart.apk"}]}"""

    @Test fun selectsTheCorrectLocalAssetAndPersistsTheSource() {
        body = metadata()
        assertEquals(base, Prefs(app).updateRepository)
        val updater = Updater(app)
        assertEquals(base + "Toque-9.0.0.apk", updater.latest().apkUrl)
        app.prefs.robotId = RobotProfiles.MC_SMART.id
        assertEquals(base + "Toque-smart-9.0.0.apk", updater.latest().apkUrl)
        assertEquals(listOf("/updates/release.json", "/updates/release.json"), requests)
    }

    @Test fun repositoryErrorsAndRedirectsNeverTriggerAnotherRequest() {
        val updater = Updater(app)
        status = 503
        assertThrows(Updater.Failure::class.java) { updater.latest() }
        status = 200
        redirect = base + "elsewhere"
        assertThrows(Updater.Failure::class.java) { updater.latest() }
        redirect = ""
        body = "not json"
        assertThrows(Updater.Failure::class.java) { updater.latest() }
        assertEquals(List(3) { "/updates/release.json" }, requests)
    }

    @Test fun badDigestAndRedirectedApkAreRejectedAndRemoved() {
        body = metadata("00".repeat(32))
        val updater = Updater(app)
        val release = updater.latest()
        val error = assertThrows(Updater.Failure::class.java) { updater.download(release) {} }
        assertEquals(tr("Empreinte SHA-256 de la mise à jour incorrecte"), error.message)
        assertTrue(File(app.cacheDir, "maj").listFiles().orEmpty().isEmpty())
        apkRedirect = true
        assertThrows(Updater.Failure::class.java) { updater.download(release) {} }
        assertEquals(listOf("/updates/release.json", "/updates/Toque-9.0.0.apk", "/updates/Toque-9.0.0.apk"), requests)
    }

    @Test fun checksSizeAndApkValidityAfterMatchingDigest() {
        body = metadata("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", size = 4)
        val updater = Updater(app)
        val short = assertThrows(Updater.Failure::class.java) { updater.download(updater.latest()) {} }
        assertEquals(tr("Téléchargement incomplet, réessayez"), short.message)
        body = metadata("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        val invalid = assertThrows(Updater.Failure::class.java) { updater.download(updater.latest()) {} }
        assertEquals(tr("Le fichier téléchargé n'est pas une appli valide"), invalid.message)
        assertTrue(File(app.cacheDir, "maj").listFiles().orEmpty().isEmpty())
    }

    @Test fun changingSourceInvalidatesPreviouslyFetchedRelease() {
        body = metadata()
        val updater = Updater(app)
        val release = updater.latest()
        app.prefs.updateRepository = ""
        assertThrows(Updater.Failure::class.java) { updater.download(release) {} }
        assertEquals(listOf("/updates/release.json"), requests)
    }

    @Test fun matchingArchiveMustBeNewerAndForTheRightRobot() {
        body = metadata()
        val updater = Updater(app)
        val archive = File(app.cacheDir, "maj/Toque-9.0.0.apk")
        val info = PackageInfo().apply {
            packageName = app.packageName
            versionCode = updater.installedCode + 1
            applicationInfo = ApplicationInfo().apply { flags = 0 }
        }
        shadowOf(app.packageManager).setPackageArchiveInfo(archive.path, info)
        assertEquals(archive, updater.download(updater.latest()) {})
        info.applicationInfo.flags = ApplicationInfo.FLAG_VM_SAFE_MODE
        val wrongRobot = assertThrows(Updater.Failure::class.java) { updater.download(updater.latest()) {} }
        assertEquals(tr("Cette version n'est pas compatible avec ce robot"), wrongRobot.message)
        info.applicationInfo.flags = 0
        info.versionCode = updater.installedCode
        val old = assertThrows(Updater.Failure::class.java) { updater.download(updater.latest()) {} }
        assertEquals(tr("Cette version n'est pas plus récente que celle installée"), old.message)
        info.versionCode++
        info.packageName = "other.app"
        val wrongPackage = assertThrows(Updater.Failure::class.java) { updater.download(updater.latest()) {} }
        assertEquals(tr("Le fichier téléchargé n'est pas Toque"), wrongPackage.message)
    }

}
