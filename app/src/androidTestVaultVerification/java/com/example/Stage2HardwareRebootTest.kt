package com.example

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.pairing.AnchoredIdentity
import com.example.pairing.AndroidHardware
import com.example.security.AndroidKeyStoreMasterKeyProvider
import com.example.security.DatabasePassphraseVault
import com.example.security.FileSecretBlobStore
import com.example.security.LocalIdentityManager
import java.io.File
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Run after onboarding and opening Add Connection in the isolated verification app. */
@RunWith(AndroidJUnit4::class)
class Stage2HardwareRebootTest {
    @Test fun existingHardwareAndIdentitiesSurviveReboot() {
        val phase = InstrumentationRegistry.getArguments().getString("stage2Hardware")
        assumeTrue("Specify stage2Hardware capture or compare.", phase != null)
        require(phase == "capture" || phase == "compare")
        val context = verificationContext()
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val aes = SecretKeyFactory.getInstance("AES", "AndroidKeyStore")
        for (alias in listOf(DatabasePassphraseVault.DB_MASTER_KEY_ALIAS,
            LocalIdentityManager.IDENTITY_MASTER_KEY_ALIAS, AnchoredIdentity.ALIAS)) {
            val key = checkNotNull(store.getKey(alias, null) as? SecretKey) { "Missing $alias" }
            requireHardware(aes.getKeySpec(key, KeyInfo::class.java) as KeyInfo)
        }
        val signing = checkNotNull(store.getKey("inner_circle_device_identity_ec_v1", null) as? PrivateKey)
        requireHardware(KeyFactory.getInstance("EC", "AndroidKeyStore").getKeySpec(signing, KeyInfo::class.java))

        val blobs = FileSecretBlobStore(File(context.noBackupFilesDir, "inner_circle_vault"))
        val master = AndroidKeyStoreMasterKeyProvider()
        val local = checkNotNull(LocalIdentityManager(master, blobs).verifyConsistencyAndRead(true))
        // Require the existing anchor and proof of possession. Never provision a replacement.
        val pair = AnchoredIdentity(master, blobs, AndroidHardware::load).verified(established = true)
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(local.encodeToByteArray())
        val commitment = digest.digest(pair.public.encoded).toHexString()
        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        require(boot >= 0)
        val record = context.getSharedPreferences("stage2-hardware-reboot", Context.MODE_PRIVATE)
        if (phase == "capture") {
            check(record.edit().putInt("boot", boot).putString("commitment", commitment).commit())
        } else {
            val previous = record.getInt("boot", -1)
            assertTrue("Capture then reboot before comparison.", previous in 0 until boot)
            assertTrue("Verification app identity changed.", record.getString("commitment", null) == commitment)
        }
    }

    @Suppress("DEPRECATION")
    private fun requireHardware(info: KeyInfo) {
        val backed = if (Build.VERSION.SDK_INT >= 31) {
            info.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
        } else info.isInsideSecureHardware
        assertTrue("Hardware backing unavailable for ${info.keystoreAlias}", backed)
    }
}
