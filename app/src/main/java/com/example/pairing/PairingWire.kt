package com.example.pairing

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.X509EncodedKeySpec
import kotlin.io.encoding.Base64

private val encoding = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
private val random = SecureRandom()
private val names = listOf("invite", "accept", "confirm", "ack")
private val prefixes = listOf("IC2I-", "IC2A-", "IC2C-", "IC2K-")
private val header = "3059301306072a8648ce3d020106082a8648ce3d03010703420004".hexToByteArray()

internal fun ByteArray.url() = encoding.encode(this)
private fun domain(label: String) = "inner-circle:$label\u0000".encodeToByteArray()
internal fun digest(label: String, bytes: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(domain(label) + bytes)
internal fun peerId(key: ByteArray) = digest("device-id:v2", key).toHexString()

internal fun fingerprint(a: ByteArray, b: ByteArray): String {
    val ordered = if (a.toHexString() < b.toHexString()) a + b else b + a
    return digest("safety-fp:v2", ordered).toHexString().take(32).uppercase().chunked(4).joinToString(" ")
}

internal fun validName(value: String): Boolean =
    value.isNotBlank() && value.codePointCount(0, value.length) in 1..40 &&
        value.none { it.isISOControl() || it.code in 0x202a..0x202e ||
            it.code in 0x2066..0x2069 || it.code in 0x200e..0x200f || it.code == 0x61c } &&
        value.encodeToByteArray(throwOnInvalidSequence = true).size <= 120

internal fun publicKey(bytes: ByteArray): ECPublicKey {
    require(bytes.size == 91 && bytes.copyOfRange(0, header.size).contentEquals(header))
    val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes)) as ECPublicKey
    val curve = key.params.curve
    val p = (curve.field as ECFieldFp).p
    val x = key.w.affineX
    val y = key.w.affineY
    require(x.signum() >= 0 && x < p && y.signum() >= 0 && y < p)
    require((y*y - x.pow(3) - curve.a*x - curve.b).mod(p) == BigInteger.ZERO)
    require(key.encoded.contentEquals(bytes))
    return key
}

private fun ByteBuffer.bytes(count: Int) = ByteArray(count).also { get(it) }
private fun ByteBuffer.u8() = get().toInt() and 255
private fun strictDer(signature: ByteArray, order: BigInteger) {
    val data = ByteBuffer.wrap(signature)
    require(signature.size in 8..72 && data.u8() == 48 && data.u8() == signature.size - 2)
    repeat(2) {
        require(data.u8() == 2)
        val length = data.u8()
        require(length in 1..33)
        val bytes = data.bytes(length)
        val number = BigInteger(bytes)
        require(number.signum() > 0 && number < order && number.toByteArray().contentEquals(bytes))
    }
    require(!data.hasRemaining())
}

internal class PairMessage private constructor(
    val token: String,
    val nonces: List<ByteArray>,
    val start: Long,
    val expires: Long,
    val issued: Long,
    val previous: ByteArray,
    val a: ByteArray,
    val b: ByteArray?,
    val name: String?,
    val hash: ByteArray,
) {
    val step get() = nonces.size
    val id get() = nonces.first().toHexString()
    val sender get() = if (step % 2 == 1) a else requireNotNull(b)

    fun follows(prior: PairMessage): Boolean =
        step == prior.step + 1 && previous.contentEquals(prior.hash) &&
            start == prior.start && expires == prior.expires &&
            a.contentEquals(prior.a) && (prior.b == null || prior.b.contentEquals(b)) &&
            prior.nonces.indices.all { nonces[it].contentEquals(prior.nonces[it]) }

    companion object {
        private fun signed(step: Int, previous: ByteArray, body: ByteArray) =
            domain("pair:v2:m$step:" + names[step - 1]) + previous + body

        fun issue(keys: KeyPair, now: Long, prior: PairMessage? = null, name: String? = null,
                  hour: Boolean = false): PairMessage {
            val step = (prior?.step ?: 0) + 1
            require(step in 1..4)
            val previous = prior?.hash ?: byteArrayOf()
            val stream = ByteArrayOutputStream()
            val data = DataOutputStream(stream)
            with(data) {
                write(byteArrayOf(73, 67, 2, step.toByte(), (2 - step % 2).toByte()))
                prior?.nonces?.forEach { write(it) }
                write(ByteArray(16).also(random::nextBytes))
                writeLong(prior?.start ?: now)
                writeLong(prior?.expires ?: Math.addExact(now, if (hour) 3600000L else 900000L))
                if (prior != null) writeLong(maxOf(now, prior.start))
                write(previous)
                write(prior?.a ?: keys.public.encoded)
                if (step >= 2) write(prior?.b ?: keys.public.encoded)
                if (step <= 2) {
                    require(name != null && validName(name))
                    val bytes = name.encodeToByteArray()
                    writeShort(bytes.size)
                    write(bytes)
                }
            }
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(keys.private)
                update(signed(step, previous, stream.toByteArray()))
                sign()
            }
            data.writeShort(signature.size)
            data.write(signature)
            return parse(prefixes[step - 1] + stream.toByteArray().url(), now).also {
                require(it.sender.contentEquals(keys.public.encoded))
            }
        }

        fun parse(token: String, now: Long): PairMessage {
            require(token.length in 6..1024 && now > 0)
            val step = prefixes.indexOf(token.take(5)) + 1
            require(step > 0)
            val raw = encoding.decode(token.substring(5))
            require(raw.url() == token.substring(5))
            val input = ByteBuffer.wrap(raw)
            require(input.short.toInt() == 0x4943 && input.u8() == 2 && input.u8() == step)
            require(input.u8() == 2 - step % 2)
            val nonces = List(step) { input.bytes(16) }
            require(nonces.distinctBy { it.url() }.size == step)
            val start = input.long
            val expires = input.long
            val issued = if (step == 1) start else input.long
            require(start > 0 && expires > start && expires - start <= 3600000)
            require(issued in start..expires && issued - now <= 120000 && now <= expires)
            val previous = input.bytes(if (step == 1) 0 else 32)
            val a = input.bytes(91)
            val b = if (step > 1) input.bytes(91) else null
            require(!a.contentEquals(b))
            val keyA = publicKey(a)
            val keyB = b?.let(::publicKey)
            val name = if (step <= 2) {
                val length = input.short.toInt()
                require(length in 1..120)
                input.bytes(length).decodeToString(throwOnInvalidSequence = true).also { require(validName(it)) }
            } else null
            val body = raw.copyOf(input.position())
            val length = input.short.toInt()
            require(length == input.remaining())
            val signature = input.bytes(length)
            val key = if (step % 2 == 1) keyA else requireNotNull(keyB)
            strictDer(signature, key.params.order)
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(signed(step, previous, body))
                require(verify(signature))
            }
            return PairMessage(token, nonces, start, expires, issued, previous, a, b, name,
                digest("pair:v2:t$step", previous + body))
        }
    }
}
