package app.toque.core

import app.toque.core.companion.Permission
import app.toque.core.companion.Permissions
import app.toque.core.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests sur les fabriques et la sérialisation de [Permissions]. */
class CompanionPermissionsTest {

    @Test
    fun readOnlyFactoryAllowsOnlyRenamePhoneAndRoundTrips() {
        val perms = Permissions.readOnly()
        assertTrue(perms.renamePhone.allowed)
        val denied = listOf(
            perms.pause,
            perms.resume,
            perms.stop,
            perms.adjust,
            perms.tare,
            perms.sendRecipe,
            perms.removeWaiting,
            perms.start,
            perms.clear,
            perms.favorite,
            perms.stopRecipe,
            perms.editRecipes,
            perms.setAppearance,
            perms.ownSettings,
            perms.skipPreheat,
        )
        for (p in denied) {
            assertFalse(p.allowed)
            assertEquals("read_only", p.code)
            assertTrue(p.reason.isNotEmpty())
        }

        val custom = Permissions.readOnly(reason = "Lecture seule personnalisée", code = "custom_ro")
        assertEquals(Permission.YES, custom.renamePhone)
        assertEquals("custom_ro", custom.pause.code)
        assertEquals("Lecture seule personnalisée", custom.skipPreheat.reason)

        @Suppress("UNCHECKED_CAST")
        val roundTrip = Permissions.fromMap(Json.parse(Json.write(perms.toMap())) as Map<String, Any?>)
        assertEquals(perms, roundTrip)
    }
}
