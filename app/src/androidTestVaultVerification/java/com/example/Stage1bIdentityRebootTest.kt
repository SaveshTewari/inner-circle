package com.example

import android.content.Context
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.security.AndroidKeyStoreMasterKeyProvider
import com.example.security.FileSecretBlobStore
import com.example.security.LocalIdentityManager
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Stage1bIdentityRebootTest {
    @Test
    fun compareFullIdentityAcrossOsReboot() {
        val mode = InstrumentationRegistry.getArguments().getString("stage1bIdentity")
        assumeTrue("Run separately with stage1bIdentity capture or compare.", mode != null)
        require(mode == "capture" || mode == "compare")

        val context = verificationContext()
        val record = context.getSharedPreferences("stage1b-identity-reboot", Context.MODE_PRIVATE)
        val manager = LocalIdentityManager(
            AndroidKeyStoreMasterKeyProvider(),
            FileSecretBlobStore(File(context.noBackupFilesDir, "stage1b-identity-reboot")),
        )
        val bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        assertTrue("Android boot counter must be available for this test.", bootCount >= 0)

        if (mode == "capture") {
            val id = manager.getOrCreateLocalIdentity()
            assertTrue(id.matches(Regex("[0-9a-f]{64}")))
            assertTrue(record.edit().putInt("boot", bootCount).putString("digest", digest(id)).commit())
        } else {
            val earlierBoot = record.getInt("boot", -1)
            val expectedDigest = record.getString("digest", null)
            assertTrue("Capture identity evidence before rebooting.", earlierBoot >= 0 && expectedDigest != null)
            assertTrue("A full OS reboot must occur between capture and comparison.", bootCount > earlierBoot)
            val id = checkNotNull(manager.verifyConsistencyAndRead(onboardingCompleted = true))
            assertTrue(id.matches(Regex("[0-9a-f]{64}")))
            // Expose only the match result even when comparison fails.
            assertEquals("Full local identity changed across reboot.", true, expectedDigest == digest(id))
        }
    }

    private fun digest(identity: String): String {
        val encoded = identity.encodeToByteArray()
        return try {
            MessageDigest.getInstance("SHA-256").digest(encoded).joinToString("") { "%02x".format(it) }
        } finally {
            encoded.fill(0)
        }
    }
}
