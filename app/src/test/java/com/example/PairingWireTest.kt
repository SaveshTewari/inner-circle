package com.example

import com.example.pairing.*
import com.example.ui.connections.QrCodec
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import kotlin.io.encoding.Base64
import org.junit.Assert.*
import org.junit.Test

internal fun testPair() = KeyPairGenerator.getInstance("EC").apply {
    initialize(ECGenParameterSpec("secp256r1"))
}.generateKeyPair()

class PairingWireTest {
    private val a = testPair()
    private val b = testPair()
    private val now = 1700000000000L
    private val invite = PairMessage.issue(a, now, name = "Lindiwe")
    private val acceptance = PairMessage.issue(b, now, invite, "Zoë 🌙")
    private val confirmation = PairMessage.issue(a, now, acceptance)
    private val acknowledgement = PairMessage.issue(b, now, confirmation)
    private val messages = listOf(invite, acceptance, confirmation, acknowledgement)

    @Test fun qrRoundTripAndCommitments() {
        messages.forEachIndexed { index, msg ->
            val matrix = QrCodec.matrix(msg.token)
            val pixels = ByteArray(matrix.width * matrix.height) {
                if (matrix[it % matrix.width, it / matrix.width]) 0 else -1
            }
            val read = requireNotNull(QrCodec.decode(pixels, matrix.width, matrix.height))
            assertEquals(msg.token, read)
            val parsed = PairMessage.parse(read, now)
            assertArrayEquals(msg.hash, parsed.hash)
            if (index > 0) assertTrue(parsed.follows(messages[index - 1]))
            assertEquals(now + 900000L, parsed.expires)
        }
        assertEquals(fingerprint(a.public.encoded, b.public.encoded), fingerprint(b.public.encoded, a.public.encoded))
        assertEquals(39, fingerprint(a.public.encoded, b.public.encoded).length)
    }

    @Test fun cleanSignedConfirmationSurvivesDetectorFailure() {
        // Expired, synthetic public test token that the standard detector consistently missed.
        val token = requireNotNull(javaClass.getResourceAsStream("/qr-confirmation.txt"))
            .bufferedReader().use { it.readText() }
        val matrix = QrCodec.matrix(token)
        val pixels = ByteArray(matrix.width * matrix.height) {
            if (matrix[it % matrix.width, it / matrix.width]) 0 else -1
        }
        val decoded = requireNotNull(QrCodec.decode(pixels, matrix.width, matrix.height))
        assertEquals(token, decoded)
        assertEquals(3, PairMessage.parse(decoded, now).step)
    }

    @Test fun tamperEachByteAndRejectNonCanonicalText() {
        val encoding = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
        messages.forEach { msg ->
            val prefix = msg.token.take(5)
            val raw = encoding.decode(msg.token.drop(5))
            raw.indices.forEach { i ->
                val copy = raw.copyOf()
                copy[i] = (copy[i].toInt() xor 1).toByte()
                assertThrows(Exception::class.java) { PairMessage.parse(prefix + copy.url(), now) }
            }
            listOf(msg.token + "=", msg.token + "\n", "IC2X-" + msg.token.drop(5),
                prefix + (raw + 0.toByte()).url(), prefix + "x".repeat(1024)).forEach {
                assertThrows(Exception::class.java) { PairMessage.parse(it, now) }
            }
        }
    }

    @Test fun namesTimesAndWrongKeys() {
        listOf("", " ", "x".repeat(41), "🌙".repeat(31), "A\u202e", "x\u2068", "A\n", "\ud800").forEach {
            assertThrows(Exception::class.java) { PairMessage.issue(a, now, name = it) }
        }
        assertThrows(Exception::class.java) { PairMessage.issue(a, Long.MAX_VALUE, name = "A") }
        assertThrows(Exception::class.java) { PairMessage.parse(invite.token, now - 120001) }
        assertThrows(Exception::class.java) { PairMessage.parse(acknowledgement.token, invite.expires + 1) }
        assertThrows(Exception::class.java) { PairMessage.issue(testPair(), now, acceptance) }
        assertThrows(Exception::class.java) { PairMessage.issue(a, now, invite, "Self") }
        assertFalse(acceptance.follows(PairMessage.issue(a, now, name = "A")))
        assertEquals(now + 3600000, PairMessage.issue(a, now, name = "A", hour = true).expires)
    }
}
