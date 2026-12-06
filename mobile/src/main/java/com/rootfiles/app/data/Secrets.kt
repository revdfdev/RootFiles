package com.rootfiles.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Seals saved passwords with a key that never leaves the device's keystore. */
object Secrets {
    private const val KEY = "saved-passwords-256"
    /** Earlier versions left the key size to the device default; kept only until its passwords are moved. */
    private const val OLD_KEY = "saved-passwords"
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val IV_SIZE = 12

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(): SecretKey {
        (store().getKey(KEY, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }

    fun seal(text: String): String {
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    /** The original text, or null when it can no longer be read (the key is gone or the data damaged). */
    fun open(sealed: String): String? = open(sealed) { key() }

    /** Like [open], for text sealed by earlier versions. */
    fun openOld(sealed: String): String? = open(sealed) { store().getKey(OLD_KEY, null) as? SecretKey }

    fun forgetOld() = store().deleteEntry(OLD_KEY)

    /** A keystore that fails to hand out [key] makes the text unreadable, like a damaged one. */
    private fun open(sealed: String, key: () -> SecretKey?): String? = try {
        key()?.let { key ->
            val bytes = Base64.decode(sealed, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV_SIZE))
            String(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE))
        }
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: ProviderException) {
        null
    } catch (_: IOException) {
        null
    }
}
