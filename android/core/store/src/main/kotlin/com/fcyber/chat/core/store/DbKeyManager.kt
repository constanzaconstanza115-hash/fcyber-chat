package com.fcyber.chat.core.store

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val KEYSTORE_ALIAS = "fcyber_chat_db_wrap_v1"
private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val GCM_TAG_BITS = 128
private const val GCM_IV_BYTES = 12
private const val HEADER_UNLOCKED_REQUIRED: Byte = 1
private const val HEADER_NO_REQUIREMENT: Byte = 0
const val DB_KEY_LEN = 32

/**
 * The 32-byte SQLCipher DB key, wrapped at rest by an Android Keystore AES-256-GCM key
 * (StrongBox if the device has it, TEE otherwise). Ported from the design in
 * PRODUCTION_PLAN.md B.2/A6. The wrapped blob lives in a plain file OUTSIDE the SQLCipher
 * database -- the DB cannot be opened without this key, so the key cannot live inside it.
 *
 * `setUnlockedDeviceRequired(true)` (the wrapping key cannot be used while the device is locked)
 * is tried first, but a device with NO secure lock screen configured (no PIN/pattern/password)
 * makes Android Keystore key generation for this tier fail outright (verified on a real device:
 * `ProviderException: Keystore key generation failed` / "User ECDH key missing" -- the Keystore's
 * "super encryption key" for this tier doesn't exist until a lock screen is set). Owner decision
 * (2026-11-08): do not require a lock screen to use the app -- messages already vanish 30 seconds
 * after being opened, which is the thing actually at risk, and an attacker with a stolen, unlocked
 * phone has a much easier path to the content than defeating this tier would stop. So this falls
 * back to a wrapping key WITHOUT that requirement rather than failing, and reports whether the
 * stronger tier is actually active (`unlockedDeviceRequired`) so the UI can nudge the user to set
 * a lock screen, without blocking them.
 */
/** Audit 21: the DB key could not be read right now, but nothing says it is lost. Try again later; never reset. */
class DbKeyUnavailableException(cause: Throwable) : Exception("db_key_unavailable", cause)

sealed class DbKeyResult {
    data class Ready(val key: ByteArray, val unlockedDeviceRequired: Boolean) : DbKeyResult()
    /** The wrapped key could not be recovered (missing/invalidated Keystore key, corrupt file). The caller resets, never crashes. */
    data object ResetRequired : DbKeyResult()
}

class DbKeyManager(context: Context, private val wrappedKeyFile: File = File(context.filesDir, "db_key.enc")) {

    fun loadOrCreate(): DbKeyResult {
        if (!wrappedKeyFile.exists()) {
            return try {
                createAndWrapNewKey()
            } catch (_: Exception) {
                DbKeyResult.ResetRequired
            }
        }
        return try {
            val blob = wrappedKeyFile.readBytes()
            if (blob.size <= 1 + GCM_IV_BYTES) return DbKeyResult.ResetRequired
            val protectedTier = blob[0] == HEADER_UNLOCKED_REQUIRED
            val iv = blob.copyOfRange(1, 1 + GCM_IV_BYTES)
            val ct = blob.copyOfRange(1 + GCM_IV_BYTES, blob.size)
            val wrapKey = loadWrappingKey() ?: return DbKeyResult.ResetRequired
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, wrapKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            val key = cipher.doFinal(ct)
            if (key.size != DB_KEY_LEN) DbKeyResult.ResetRequired else DbKeyResult.Ready(key, protectedTier)
        } catch (_: android.security.keystore.KeyPermanentlyInvalidatedException) {
            DbKeyResult.ResetRequired // the wrapping key is gone for good
        } catch (_: javax.crypto.AEADBadTagException) {
            DbKeyResult.ResetRequired // the wrapped-key file is corrupt or belongs to another key
        } catch (e: Exception) {
            // Audit 21 (2026-12-28): EVERY other failure used to mean "reset", which deletes the
            // identity, every contact and every group. But most of them are temporary: the phone
            // locked between the "is it unlocked?" check and this call (the wrapping key refuses
            // to work while locked), a busy Keystore right after boot, a file read error. Those
            // now throw, the service waits and tries again, and nothing is lost.
            throw DbKeyUnavailableException(e)
        }
    }

    /** Deletes the wrapped-key file and the wrapping key itself, then creates a fresh DB key. The caller must also delete the (now unopenable) SQLCipher DB file. */
    /** Deletes the wrapped key and the Keystore entry for good (account handed to another phone). */
    fun destroy() {
        wrappedKeyFile.delete()
        try {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(KEYSTORE_ALIAS)
        } catch (_: Exception) {
        }
    }

    fun reset(): DbKeyResult.Ready {
        wrappedKeyFile.delete()
        try {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(KEYSTORE_ALIAS)
        } catch (_: Exception) {
            // best effort: a missing or already-broken entry is exactly what we're recovering from
        }
        return createAndWrapNewKey()
    }

    private fun createAndWrapNewKey(): DbKeyResult.Ready {
        val dbKey = ByteArray(DB_KEY_LEN).also { SecureRandom().nextBytes(it) }
        val (wrapKey, unlockedDeviceRequired) = loadWrappingKey()?.let { it to isUnlockedDeviceRequired(it) } ?: generateWrappingKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrapKey)
        val ct = cipher.doFinal(dbKey)
        val header = byteArrayOf(if (unlockedDeviceRequired) HEADER_UNLOCKED_REQUIRED else HEADER_NO_REQUIREMENT)
        wrappedKeyFile.writeBytes(header + cipher.iv + ct)
        return DbKeyResult.Ready(dbKey, unlockedDeviceRequired)
    }

    private fun loadWrappingKey(): SecretKey? {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
    }

    // Lint NewApi: guarded by the catch (Throwable) below on purpose; marked so lint can check everything else.
    @android.annotation.SuppressLint("NewApi")
    private fun isUnlockedDeviceRequired(key: SecretKey): Boolean = try {
        val factory = javax.crypto.SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE)
        val info = factory.getKeySpec(key, android.security.keystore.KeyInfo::class.java) as android.security.keystore.KeyInfo
        info.isUnlockedDeviceRequired
    } catch (_: Throwable) {
        // Not just Exception: on a real Android 14 device, `KeyInfo.isUnlockedDeviceRequired()`
        // itself throws NoSuchMethodError (a LinkageError, not an Exception) -- the method exists
        // in the API 37 android.jar this compiles against but not in that device's actual
        // framework classes. Caught broadly on purpose: this is a "can't prove it" query, not
        // something that should ever crash the caller.
        false // can't prove it's protected, so report the weaker (safe) answer
    }

    /** Returns the key and whether `setUnlockedDeviceRequired(true)` is actually active on it. */
    private fun generateWrappingKey(): Pair<SecretKey, Boolean> {
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        fun spec(strongBox: Boolean, unlockedDeviceRequired: Boolean) = KeyGenParameterSpec.Builder(KEYSTORE_ALIAS, purposes)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUnlockedDeviceRequired(unlockedDeviceRequired)
            .setIsStrongBoxBacked(strongBox)
            .build()
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)

        fun tryGenerate(strongBox: Boolean, unlockedDeviceRequired: Boolean): SecretKey {
            gen.init(spec(strongBox, unlockedDeviceRequired))
            return gen.generateKey()
        }

        // Preference order: StrongBox+unlocked-required, TEE+unlocked-required, StrongBox only, TEE only.
        // The unlocked-device tier can fail for a reason that has nothing to do with StrongBox (no
        // secure lock screen configured at all) -- verified on a real device -- so that fallback is
        // tried independently of the StrongBox one, not nested inside it.
        return try {
            tryGenerate(strongBox = true, unlockedDeviceRequired = true) to true
        } catch (_: StrongBoxUnavailableException) {
            try {
                tryGenerate(strongBox = false, unlockedDeviceRequired = true) to true
            } catch (_: Exception) {
                generateWithoutUnlockedDeviceRequirement(::tryGenerate)
            }
        } catch (_: Exception) {
            generateWithoutUnlockedDeviceRequirement(::tryGenerate)
        }
    }

    private fun generateWithoutUnlockedDeviceRequirement(tryGenerate: (Boolean, Boolean) -> SecretKey): Pair<SecretKey, Boolean> =
        try {
            tryGenerate(true, false) to false
        } catch (_: StrongBoxUnavailableException) {
            tryGenerate(false, false) to false
        }
}
