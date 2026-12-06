package app.toque

import app.toque.core.i18n.I18n
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ScreenshotApp::class)
class LanguageFilesTest {
    private val app = RuntimeEnvironment.getApplication() as ScreenshotApp

    @Test fun bundledPortugueseIsOptInSoAutomaticKeepsTheExistingCatalogueLanguage() {
        assertEquals("en", LanguageFiles.resolve(I18n.AUTO, "pt").code)
        assertEquals("en", LanguageFiles.resolve("", "pt").code)
        assertEquals("fr", LanguageFiles.resolve("pt-BR", "pt").code)
        assertEquals("fr", LanguageFiles.resolve("pt-PT", "pt").code)
        val portuguese = LanguageFiles.options().single { it.second == "Português (Portugal)" }.first
        assertEquals("pt-PT", LanguageFiles.resolve(portuguese, "pt").code)
    }

    @Test fun automaticKeepsUsingAnInstalledPortuguesePack() {
        val dir = checkNotNull(app.getExternalFilesDir("lang"))
        val custom = File(dir, "pt-alt.json")
        val portugal = File(dir, "pt-pt.json")
        try {
            custom.writeText("""{"_name":"Português alternativo"}""")
            LanguageFiles.install(app, app.log)
            assertEquals("pt-alt", LanguageFiles.resolve(I18n.AUTO, "pt").code)

            portugal.writeText("""{"_name":"Português personalizado"}""")
            LanguageFiles.install(app, app.log)
            assertEquals("pt-alt", LanguageFiles.resolve(I18n.AUTO, "pt").code)
            I18n.select(LanguageFiles.resolve("pt-PT", "pt").code)
            assertEquals("Português personalizado", I18n.current.name)
        } finally {
            custom.delete()
            portugal.delete()
            LanguageFiles.install(app, app.log)
        }
    }
}
