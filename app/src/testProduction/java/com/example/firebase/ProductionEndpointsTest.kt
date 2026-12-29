package com.example.firebase

import com.example.BuildConfig
import org.junit.Assert.*
import org.junit.Test

class ProductionEndpointsTest {
    private val pair = "/v1/$ROOT/accounts/user_A/peers/user-B/pairs/" + "a".repeat(64)

    @Test fun routesOnlySupportedRequestsOverHttps() {
        for ((path, host) in mapOf(
            SIGNUP to "identitytoolkit", REFRESH to "securetoken",
            "/v1/$ROOT:commit" to "firestore", pair to "firestore",
            "$pair/inboxes/1:runQuery" to "firestore", "$pair/inboxes/2:runQuery" to "firestore"
        )) {
            val url = productionUrl(path)
            assertTrue(url.toExternalForm() == "https://$host.googleapis.com$path")
            assertEquals(443, url.defaultPort)
        }
    }

    @Test fun rejectsUnexpectedTargets() {
        for (path in listOf("http://127.0.0.1/", "//example.org", SIGNUP + "&extra=1",
            "$pair/../items", "$pair/inboxes/3:runQuery", "$pair?x", "/v1/$ROOT/accounts/", "$pair%2f",
            pair.replace(PROJECT, "demo-other"), "/v1/$ROOT:batchWrite")) {
            assertThrows(IllegalStateException::class.java) { productionUrl(path) }
        }
    }

    @Test fun preparationCannotConnect() {
        assertTrue(BuildConfig.APPLICATION_ID.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")))
        assertFalse(BuildConfig.APPLICATION_ID.endsWith(".firebaselocal"))
        assertFalse(BuildConfig.APPLICATION_ID.endsWith(".pairingpreview"))
        assertFalse(BuildConfig.APPLICATION_ID.endsWith(".vaultverification"))
        System.getenv("IC_APP_ID")?.trim()?.takeIf { it.isNotEmpty() }?.let {
            assertEquals(it, BuildConfig.APPLICATION_ID)
        }
        assertFalse(BuildConfig.DEBUG || BuildConfig.ENABLE_LOCAL_SANDBOX)
        assertEquals(13, BuildConfig.VERSION_CODE)
        assertEquals("1.0.2", BuildConfig.VERSION_NAME)
        if (PROJECT != "DISABLED") {
            assertEquals(BuildConfig.FIREBASE_PROJECT, PROJECT)
            assertTrue(BuildConfig.FIREBASE_PROJECT.matches(Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]")))
            assertFalse(BuildConfig.FIREBASE_PROJECT.startsWith("demo-"))
            System.getenv("IC_EXPECTED_PROJECT_ID")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                assertEquals(it, BuildConfig.FIREBASE_PROJECT)
            }
            assertTrue(BuildConfig.FIREBASE_CLIENT_KEY.matches(Regex("AIza[A-Za-z0-9_-]{35}")))
        }
        if (!BuildConfig.FIREBASE_ACTIVATED) {
            for (path in listOf(SIGNUP, REFRESH, pair, "/v1/$ROOT:commit"))
                assertThrows(IllegalStateException::class.java) { endpoint(path) }
        } else {
            assertNotEquals("DISABLED", PROJECT)
            assertEquals(productionUrl(pair).toString(), endpoint(pair).toString())
        }
    }
}
