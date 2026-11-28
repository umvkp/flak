package dev.flak.ai

import dev.flak.ai.domain.Calculator
import dev.flak.ai.domain.LocalTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** What an agent's local tools accept: numbers as models write them (AGT-08), a connector's path under its base (AGT-09). */
class AgentToolInputsTest {
    @Test fun scientificNotationWithASignedExponentIsANumber() {
        assertEquals(0.0015, Calculator.evaluate("1.5e-3"), 1e-12)
        assertEquals(2500.0, Calculator.evaluate("2.5E+3"), 1e-9)
        assertEquals(3000.0, Calculator.evaluate("3e3"), 1e-9)
        assertEquals(0.003, Calculator.evaluate("2 * 1.5e-3"), 1e-12)
        assertEquals(1.0, Calculator.evaluate("1e-3 * 1000"), 1e-12)
        assertThrows(IllegalArgumentException::class.java) { Calculator.evaluate("2e") }
        assertThrows(IllegalArgumentException::class.java) { Calculator.evaluate("1.2.3") }
    }

    @Test fun aConnectorPathStaysUnderItsBase() {
        val base = "https://api.example.com/v1"
        assertEquals("https://api.example.com/v1/status", LocalTools.connectorUrl(base, "/status").toString())
        assertEquals("https://api.example.com/v1/items?q=1", LocalTools.connectorUrl(base, "items?q=1").toString())
        assertEquals("https://api.example.com/v1/users/7", LocalTools.connectorUrl("$base/", "users/7").toString())
        // Ways out of the base path or to another host: a dot segment, its encoded form, a full address, another authority.
        for (path in listOf("../admin", "%2e%2e/admin", "%2E%2E/%2e%2e/root", "v1/../../x", "https://evil.example/x", "//evil.example/x"))
            runCatching { LocalTools.connectorUrl(base, path) }.onSuccess { url ->
                assertEquals("«$path» stays on the host", "api.example.com", url.host)
                assertTrue("«$path» left the base path: $url", url.encodedPath.startsWith("/v1/"))
            }
        assertThrows(IllegalArgumentException::class.java) { LocalTools.connectorUrl(base, "%2e%2e/admin") }
        assertThrows(IllegalArgumentException::class.java) { LocalTools.connectorUrl("http://api.example.com", "x") }
        // A base at the host's root takes any path on that host.
        assertEquals("https://api.example.com/a/b", LocalTools.connectorUrl("https://api.example.com", "a/b").toString())
    }
}
