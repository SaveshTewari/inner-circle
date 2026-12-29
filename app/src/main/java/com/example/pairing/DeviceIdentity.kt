package com.example.pairing

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import com.example.security.*
import java.security.*
import java.security.spec.ECGenParameterSpec
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

fun interface DeviceIdentity {
    fun verified(established: Boolean): KeyPair
}

internal class IdentityInvalid : Exception()
internal class HardwareUnavailable : Exception()

internal class AnchoredIdentity(
    private val master: MasterKeyProvider,
    private val blobs: SecretBlobStore,
    private val loadHardware: (Boolean) -> KeyPair,
) : DeviceIdentity {
    override fun verified(established: Boolean): KeyPair {
        val anchored = blobs.exists(FILE)
        if (!anchored && established) throw IdentityInvalid()
        if (anchored && !master.hasKey(ALIAS)) throw IdentityInvalid()
        if (!anchored) master.createKeyIfAbsent(ALIAS)
        val keys = loadHardware(!anchored && !established)
        val expected = digest("device-id:v2", keys.public.encoded)
        if (anchored) {
            val stored = master.unwrapWithFormat(ALIAS, blobs.read(FILE) ?: throw IdentityInvalid())
            if (stored.formatVersion != WrappedBlobFormat.FORMAT_V2_AAD ||
                !stored.plaintext.contentEquals(expected)) throw IdentityInvalid()
        } else {
            blobs.writeAtomically(FILE, master.wrap(ALIAS, expected))
        }
        return keys
    }

    companion object {
        const val FILE = "ic_device_anchor_v2.bin"
        const val ALIAS = "inner_circle_device_anchor_v2"
    }
}

internal data class PeerReadout(val name: String, val fingerprint: String, val number: String?, val verified: Boolean,
                                val canShareKeys: Boolean = true)
internal data class DeviceReadout(val backing: String, val fingerprint: String, val peers: List<PeerReadout> = emptyList())

internal fun DeviceIdentity.readout(
    backing: (PrivateKey) -> String = AndroidHardware::signingBacking,
): DeviceReadout {
    // Settings must never bootstrap or replace an identity.
    val pair = verified(established = true)
    return DeviceReadout(backing(pair.private), peerId(pair.public.encoded).chunked(8).joinToString(" "))
}

internal object AndroidHardware {
    private const val STORE = "AndroidKeyStore"
    private const val SIGNING = "inner_circle_device_identity_ec_v1"

    @Suppress("DEPRECATION")
    private fun backed(info: KeyInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 31) {
            info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX ||
                info.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT
        } else info.isInsideSecureHardware

    fun signingBacking(key: PrivateKey): String {
        val info = KeyFactory.getInstance("EC", STORE).getKeySpec(key, KeyInfo::class.java)
        if (!backed(info)) throw HardwareUnavailable()
        return when {
            Build.VERSION.SDK_INT < 31 -> "Hardware-backed"
            info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX -> "StrongBox"
            else -> "Trusted execution environment"
        }
    }

    private fun generate(strong: Boolean) {
        val spec = KeyGenParameterSpec.Builder(SIGNING, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
        if (Build.VERSION.SDK_INT >= 28) spec.setIsStrongBoxBacked(strong)
        KeyPairGenerator.getInstance("EC", STORE).apply {
            initialize(spec.build())
            generateKeyPair()
        }
    }

    fun load(mayCreate: Boolean): KeyPair {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        val aes = SecretKeyFactory.getInstance("AES", STORE)
        for (alias in listOf(DatabasePassphraseVault.DB_MASTER_KEY_ALIAS, LocalIdentityManager.IDENTITY_MASTER_KEY_ALIAS,
            AnchoredIdentity.ALIAS)) {
            if (alias == AnchoredIdentity.ALIAS && !store.containsAlias(alias)) continue
            val key = store.getKey(alias, null) as? SecretKey ?: throw HardwareUnavailable()
            if (!backed(aes.getKeySpec(key, KeyInfo::class.java) as KeyInfo)) throw HardwareUnavailable()
        }
        val fresh = !store.containsAlias(SIGNING)
        if (fresh) {
            if (!mayCreate) throw IdentityInvalid()
            if (Build.VERSION.SDK_INT >= 28) {
                try {
                    generate(true)
                } catch (e: StrongBoxUnavailableException) {
                    if (!store.containsAlias(SIGNING)) generate(false)
                }
            } else generate(false)
        }
        val privateKey = store.getKey(SIGNING, null) as? PrivateKey ?: throw IdentityInvalid()
        val info = KeyFactory.getInstance("EC", STORE).getKeySpec(privateKey, KeyInfo::class.java)
        if (!backed(info)) {
            if (fresh) store.deleteEntry(SIGNING)
            throw HardwareUnavailable()
        }
        val publicKey = store.getCertificate(SIGNING)?.publicKey ?: throw IdentityInvalid()
        val challenge = ByteArray(32).also(SecureRandom()::nextBytes)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(challenge)
            sign()
        }
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey)
            update(challenge)
            if (!verify(signature)) throw IdentityInvalid()
        }
        return KeyPair(publicKey, privateKey)
    }
}
