package com.example.ui.connections

import java.security.MessageDigest
import kotlin.io.encoding.Base64

// QR framing only. The assembled bytes must still pass the signed SignalBundle checks.
// Keep symbols small enough for the camera and bound all state from untrusted frames.
internal object KeyQr {
    private const val CHUNK = 480
    private const val MAX = 6
    private val encoding = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
    private fun id(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).copyOf(12).toHexString()

    fun frames(bytes: ByteArray): List<String> {
        require(bytes.size in 1..(MAX * CHUNK * 3 / 4))
        val chunks = encoding.encode(bytes).chunked(CHUNK)
        val tag = id(bytes)
        return chunks.mapIndexed { index, chunk -> "ICK1.$tag.${chunks.size}.$index.$chunk" }
    }

    class Reader {
        private val parts = mutableMapOf<Int, String>()
        private var tag: String? = null
        var total = 0
            private set
        val count get() = parts.size

        fun add(frame: String): ByteArray? {
            require(frame.length <= CHUNK + 40)
            val fields = frame.split('.', limit = 5)
            require(fields.size == 5 && fields[0] == "ICK1" && fields[1].length == 24)
            val size = fields[2].toInt()
            val index = fields[3].toInt()
            val chunk = fields[4]
            require(size in 1..MAX && index in 0 until size && chunk.length in 1..CHUNK)
            require(index == size - 1 || chunk.length == CHUNK)
            require(tag == null || (tag == fields[1] && total == size))
            require(parts[index]?.let { it == chunk } != false)
            tag = fields[1]
            total = size
            parts[index] = chunk
            if (count < total) return null
            val encoded = (0 until total).joinToString("") { parts.getValue(it) }
            val bytes = encoding.decode(encoded)
            require(id(bytes) == tag && encoding.encode(bytes) == encoded)
            return bytes
        }
    }
}
