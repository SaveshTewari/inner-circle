package com.example

import com.example.ui.connections.KeyQr
import com.example.ui.connections.QrCodec
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class KeyQrTest {
    @Test fun roundTripCameraFramesOutOfOrderWithDuplicates() {
        for (length in listOf(232, 1995, 2160)) {
            val original = Random(length).nextBytes(length)
            val parts = KeyQr.frames(original).reversed()
            val reader = KeyQr.Reader()
            parts.forEachIndexed { i, frame ->
                val matrix = QrCodec.matrix(frame)
                val pixels = ByteArray(matrix.width * matrix.height) {
                    if (matrix[it % matrix.width, it / matrix.width]) 0 else -1
                }
                val decoded = requireNotNull(QrCodec.decode(pixels, matrix.width, matrix.height))
                if (i < parts.lastIndex) {
                    repeat(2) { assertNull(reader.add(decoded)) }
                    assertEquals(i + 1, reader.count)
                } else assertArrayEquals(original, reader.add(decoded))
            }
        }
    }

    @Test fun rejectMixedConflictingOversizedAndCorruptedFrames() {
        val frames = KeyQr.frames(ByteArray(400))
        val reader = KeyQr.Reader()
        assertNull(reader.add(frames.first()))
        for (bad in listOf("IC2I-invitation", "x".repeat(521), "ICK1.${"0".repeat(24)}.8.0.A",
            frames.first().dropLast(1) + "B", KeyQr.frames(ByteArray(400) { 1 }).last(),
            frames.last().dropLast(2) + "BA")) {
            assertThrows(IllegalArgumentException::class.java) { reader.add(bad) }
        }
    }
}
