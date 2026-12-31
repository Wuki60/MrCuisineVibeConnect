package app.toque.core

import app.toque.core.update.Releases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class UpdateTest {
    @Test fun compareVersions() {
        assertTrue(Releases.isNewer("v0.2.0", "0.1.0"))
        assertTrue(Releases.isNewer("0.10.0", "0.9.9"))
        assertTrue(Releases.isNewer("1.0", "0.99.99"))
        assertFalse(Releases.isNewer("v0.2.0", "0.2.0"))
        assertFalse(Releases.isNewer("0.2", "0.2.0"))
        assertFalse(Releases.isNewer("0.1.9", "0.2.0"))
        assertEquals(0, Releases.compare("V1.2.3-beta", "1.2.3"))
    }

    @Test fun parseLatestRelease() {
        val json = """
            {"tag_name":"v0.2.0","name":"Toque 0.2.0","body":"- Mises à jour depuis GitHub\r\n",
             "draft":false,"prerelease":false,
             "assets":[
               {"name":"notes.txt","size":12,"browser_download_url":"https://example.invalid/notes.txt"},
               {"name":"Toque-0.2.0.apk","size":2345678,
                "browser_download_url":"https://github.com/Wuki60/MrCuisineVibeConnect/releases/download/v0.2.0/Toque-0.2.0.apk"}
             ]}
        """.trimIndent()
        val r = Releases.parse(json)
        assertEquals("v0.2.0", r.tag)
        assertEquals("0.2.0", r.version)
        assertEquals("Toque 0.2.0", r.title)
        assertEquals("- Mises à jour depuis GitHub", r.notes)
        assertEquals("Toque-0.2.0.apk", r.apkName)
        assertEquals(2345678L, r.apkSize)
        assertTrue(r.apkUrl!!.endsWith("/v0.2.0/Toque-0.2.0.apk"))
    }

    @Test fun eachRobotTakesItsOwnApk() {
        val json = """{"tag_name":"v0.8.0","name":"Toque 0.8.0","body":"","assets":[
            {"name":"Toque-0.8.0.apk","size":10,"browser_download_url":"https://x/v0.8.0/Toque-0.8.0.apk"},
            {"name":"Toque-smart-0.8.0.apk","size":11,"browser_download_url":"https://x/v0.8.0/Toque-smart-0.8.0.apk"}]}"""
        assertEquals("Toque-0.8.0.apk", Releases.parse(json).apkName)
        assertEquals("Toque-smart-0.8.0.apk", Releases.parse(json, smart = true).apkName)
        assertEquals(11L, Releases.parse(json, smart = true).apkSize)
        // Smart déjà joint en premier : le Connect prend quand même le sien.
        val swapped = json.replace("Toque-0.8.0.apk", "TMP").replace("Toque-smart-0.8.0.apk", "Toque-0.8.0.apk").replace("TMP", "Toque-smart-0.8.0.apk")
        assertEquals("Toque-0.8.0.apk", Releases.parse(swapped).apkName)
        // Version sans APK du Smart : pas de mise à jour pour lui (l'APK du Connect plante sur sa tablette).
        val connectOnly = """{"tag_name":"v0.8.1","assets":[{"name":"Toque-0.8.1.apk","browser_download_url":"https://x/a.apk"}]}"""
        assertNull(Releases.parse(connectOnly, smart = true).apkUrl)
        assertEquals("Toque-0.8.1.apk", Releases.parse(connectOnly).apkName)
        // Les versions de test « 0.8.0-smart.N » restent au-dessus de 0.8.0 : un Smart en test ne prend pas
        // l'APK du Connect de la 0.8.0 avec son ancien outil de mise à jour.
        assertFalse(Releases.isNewer("0.8.0", "0.8.0-smart.2"))
        assertTrue(Releases.isNewer("0.8.1", "0.8.0-smart.2"))
        assertTrue(Releases.isNewer("0.8.0", "0.7.1"))
    }

    @Test fun releaseWithoutApk() {
        val r = Releases.parse("""{"tag_name":"v0.3.0","name":"","body":null,"assets":[]}""")
        assertEquals("v0.3.0", r.title)
        assertNull(r.apkUrl)
        assertEquals("", r.notes)
    }

    @Test fun repositoryUrls() {
        assertEquals(Releases.LATEST_URL, Releases.latestUrl(""))
        assertEquals("http://homeassistant.local:8123/local/toque/", Releases.repositoryUrl(" http://homeassistant.local:8123/local/toque/ "))
        assertEquals("https://nas.example/updates/release.json", Releases.latestUrl("https://nas.example/updates"))
        assertEquals("http://[::1]:8080/", Releases.repositoryUrl("http://[::1]:8080"))
        for (invalid in listOf("", "nas.local", "file:///tmp", "http://", "http://user:pass@nas.local", "http://nas.local/updates?x=1", "http://nas.local/#x", "http://nas.local:99999")) {
            assertThrows(IllegalArgumentException::class.java) { Releases.repositoryUrl(invalid) }
        }
    }

    @Test fun mirrorUsesLocalNamesAndPreservesDigest() {
        val digest = "ab".repeat(32)
        val json = """{"tag_name":"v0.18.0","assets":[
            {"name":"Toque-smart-0.18.0.apk","size":2,"browser_download_url":"https://outside.invalid/smart.apk"},
            {"name":"Toque-0.18.0.apk","size":1,"digest":"sha256:$digest","browser_download_url":"https://outside.invalid/connect.apk"}]}"""
        val base = "http://homeassistant.local:8123/local/toque/"
        val connect = Releases.parse(json, repository = base)
        assertEquals(base, connect.repository)
        assertEquals(base + "Toque-0.18.0.apk", connect.apkUrl)
        assertEquals(digest, connect.apkSha256)
        val smart = Releases.parse(json, smart = true, repository = base)
        assertEquals(base + "Toque-smart-0.18.0.apk", smart.apkUrl)
        assertNull(smart.apkSha256)
        assertEquals("https://outside.invalid/connect.apk", Releases.parse(json).apkUrl)
    }

    @Test fun mirrorCannotSelectAnExternalPathOrWrongVersion() {
        val base = "http://nas.local/updates/"
        for (name in listOf("../Toque-0.18.0.apk", "https://outside.invalid/Toque-0.18.0.apk", "Toque-0.19.0.apk", "Toque-%2f0.18.0.apk")) {
            val json = """{"tag_name":"v0.18.0","assets":[{"name":"$name"}]}"""
            assertThrows(IllegalArgumentException::class.java) { Releases.parse(json, repository = base) }
        }
        val connectOnly = """{"tag_name":"v0.18.0","assets":[{"name":"Toque-0.18.0.apk"}]}"""
        assertNull(Releases.parse(connectOnly, smart = true, repository = base).apkUrl)
        assertEquals(base + "Toque-0.18.0.apk", Releases.parse(connectOnly, repository = base).apkUrl)
        val badDigest = """{"tag_name":"v0.18.0","assets":[{"name":"Toque-0.18.0.apk","digest":"sha256:abc"}]}"""
        assertThrows(IllegalArgumentException::class.java) { Releases.parse(badDigest, repository = base) }
    }

}
