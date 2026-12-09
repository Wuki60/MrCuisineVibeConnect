package app.toque.core

import app.toque.core.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/** Tests de sérialisation et lecture JSON ([Json]). */
class JsonTest {

    @Test
    fun rejectsNonFiniteDoublesAndFloats() {
        val badValues: List<Any> = listOf(
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY,
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
        )
        for (value in badValues) {
            try {
                Json.write(value)
                fail("valeur non finie acceptée : $value")
            } catch (_: IllegalArgumentException) {
            }
            try {
                Json.write(mapOf("v" to value))
                fail("valeur non finie acceptée dans un objet : $value")
            } catch (_: IllegalArgumentException) {
            }
            try {
                Json.write(listOf(1, value))
                fail("valeur non finie acceptée dans un tableau : $value")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun serializesFiniteDoublesAndFloats() {
        assertEquals("0", Json.write(0.0))
        assertEquals("0", Json.write(-0.0))
        assertEquals("42", Json.write(42.0))
        assertEquals("3.5", Json.write(3.5))
        assertEquals("1.5", Json.write(1.5f))
        assertEquals("10", Json.write(10.0f))
        assertEquals("1.0E20", Json.write(1e20))

        @Suppress("UNCHECKED_CAST")
        val roundTrip = Json.parse(Json.write(mapOf("a" to 4.5, "b" to 7.0))) as Map<String, Any?>
        assertEquals(4.5, roundTrip["a"])
        assertEquals(7L, roundTrip["b"])
    }
}
