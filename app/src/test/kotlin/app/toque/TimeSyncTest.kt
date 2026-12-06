package app.toque

import android.net.Network
import android.os.SystemClock
import app.toque.core.time.ZoneLookup
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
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
        var network: Network? = null
        val attempted = mutableListOf<String>()
        val providers = ZoneLookup.PROVIDERS.map { it.url }
        val background = TimeSync(app, app.prefs, app.log, activeNetwork = { network }) { url ->
            attempted += url
            throw IOException("Provider unreachable")
        }

        background.run()
        assertEquals(emptyList<String>(), attempted)

        // Wi-Fi becoming available for the first time should trigger a lookup immediately.
        network = ShadowNetwork.newInstance(100)
        assertEquals(60_000L, background.run().retryAfterMs)
        assertEquals(providers, attempted)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        assertEquals(30_000L, background.run().retryAfterMs)
        assertEquals(providers, attempted)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        assertEquals(120_000L, background.run().retryAfterMs)
        assertEquals(providers + providers, attempted)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        assertEquals(60_000L, background.run().retryAfterMs)
        assertEquals(providers + providers, attempted)

        // The Settings action creates a new instance and can try the providers immediately.
        val requested = mutableListOf<String>()
        TimeSync(app, app.prefs, app.log, activeNetwork = { network }) { url ->
            requested += url
            throw IOException("Provider unreachable")
        }.run()
        assertEquals(providers, requested)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        assertEquals(240_000L, background.run().retryAfterMs)
        assertEquals(providers + providers + providers, attempted)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(240))
        assertEquals(300_000L, background.run().retryAfterMs)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300))
        assertEquals(300_000L, background.run().retryAfterMs)

        val beforeReconnect = attempted.size
        network = null
        background.run()
        assertEquals(beforeReconnect, attempted.size)
        network = ShadowNetwork.newInstance(101)
        assertEquals(60_000L, background.run().retryAfterMs)
        assertEquals(providers, attempted.drop(beforeReconnect))
    }

    @Test fun anAccurateClockUnlocksTheHttpsProvidersDuringCooldown() {
        val app = RuntimeEnvironment.getApplication() as ScreenshotApp
        app.prefs.timeZone = ZoneLookup.AUTO
        val network = ShadowNetwork.newInstance(100)
        val attempted = mutableListOf<String>()
        val background = TimeSync(app, app.prefs, app.log, activeNetwork = { network }) { url ->
            attempted += url
            throw IOException("Provider unreachable")
        }

        background.run()
        assertEquals(listOf(ZoneLookup.PROVIDERS.last().url), attempted)

        SystemClock.setCurrentTimeMillis(ZoneLookup.PLAUSIBLE_SINCE_MS + 86_400_000L)
        background.run()
        assertEquals(ZoneLookup.PROVIDERS.map { it.url }, attempted.drop(1))
    }
}
