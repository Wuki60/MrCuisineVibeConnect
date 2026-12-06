package app.toque

import android.os.SystemClock
import app.toque.core.time.ZoneLookup
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.IOException
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ScreenshotApp::class)
class TimeSyncTest {
    @Test fun failedAutomaticLookupsBackOffAcrossWakeups() {
        SystemClock.setCurrentTimeMillis(ZoneLookup.PLAUSIBLE_SINCE_MS + 86_400_000L)
        val app = RuntimeEnvironment.getApplication() as ScreenshotApp
        app.prefs.timeZone = ZoneLookup.AUTO
        val attempted = mutableListOf<String>()
        val providers = ZoneLookup.PROVIDERS.map { it.url }
        val background = TimeSync(app, app.prefs, app.log) { url ->
            attempted += url
            throw IOException("Provider unreachable")
        }

        background.run()
        assertEquals(providers, attempted)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        background.run()
        assertEquals(providers, attempted)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        background.run()
        assertEquals(providers + providers, attempted)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        background.run()
        assertEquals(providers + providers, attempted)

        // The Settings action creates a new instance and can try the providers immediately.
        val requested = mutableListOf<String>()
        TimeSync(app, app.prefs, app.log) { url ->
            requested += url
            throw IOException("Provider unreachable")
        }.run()
        assertEquals(providers, requested)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        background.run()
        assertEquals(providers + providers + providers, attempted)
    }
}
