package com.mactidar.mail.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume

/** Values are AES-GCM encrypted under keys that can't leave the Android Keystore; files are never backed up. */
class KeystoreStore(private val context: Context, private val activity: () -> FragmentActivity?) : SecureStore {
    private val dir = File(context.noBackupFilesDir, "secure").apply { mkdirs() }
    private val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    override val biometry get() =
        if (BiometricManager.from(context).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS) Biometry.Finger else Biometry.None

    private fun file(name: String) = File(dir, name.encodeToByteArray().toHexString())
    private fun protectedAlias(name: String) = "vault:$name"

    private fun key(alias: String, protected: Boolean): SecretKey = (keys.getKey(alias, null) as SecretKey?) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256)
            .apply { if (protected) { setUserAuthenticationRequired(true); setInvalidatedByBiometricEnrollment(true) } }.build())
        generateKey()
    }

    private fun encrypting(alias: String, protected: Boolean) = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(alias, protected)) }
    private fun decrypting(alias: String, protected: Boolean, blob: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(alias, protected), GCMParameterSpec(128, blob, 0, 12)) }

    override fun get(name: String): ByteArray? = runCatching {
        file(name).takeIf { it.exists() }?.readBytes()?.let { decrypting("app", false, it).doFinal(it, 12, it.size - 12) }
    }.getOrNull()

    override fun put(name: String, value: ByteArray) = write(file(name), encrypting("app", false), value)
    override fun remove(name: String) { file(name).delete() }

    private fun write(to: File, cipher: Cipher, value: ByteArray) {
        val next = File(to.path + ".new")
        next.writeBytes(cipher.iv + cipher.doFinal(value))
        check(next.renameTo(to)) { "Couldn’t save" }
    }

    override suspend fun putProtected(name: String, value: ByteArray): Boolean {
        removeProtected(name)
        val cipher = prompt("Turn on fingerprint unlock", "Unlock your mail without typing your password", runCatching { encrypting(protectedAlias(name), true) }.getOrNull() ?: return false) ?: return false
        write(file(protectedAlias(name)), cipher, value)
        return true
    }

    override suspend fun getProtected(name: String, reason: String): ByteArray? {
        val blob = file(protectedAlias(name)).takeIf { it.exists() }?.readBytes() ?: return null
        val cipher = try { decrypting(protectedAlias(name), true, blob) } catch (e: KeyPermanentlyInvalidatedException) { removeProtected(name); return null }
        return runCatching { prompt("Unlock Mac Tidar Mail", reason, cipher)?.doFinal(blob, 12, blob.size - 12) }.getOrNull()
    }

    override fun hasProtected(name: String) = file(protectedAlias(name)).exists()
    override fun removeProtected(name: String) {
        file(protectedAlias(name)).delete()
        runCatching { keys.deleteEntry(protectedAlias(name)) }
    }

    private suspend fun prompt(title: String, reason: String, cipher: Cipher): Cipher? = withContext(Dispatchers.Main) {
        val host = activity() ?: return@withContext null
        suspendCancellableCoroutine { c ->
            val prompt = BiometricPrompt(host, ContextCompat.getMainExecutor(host), object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { if (c.isActive) c.resume(result.cryptoObject?.cipher) }
                override fun onAuthenticationError(code: Int, message: CharSequence) { if (c.isActive) c.resume(null) }
            })
            prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle(reason).setNegativeButtonText("Use password").setAllowedAuthenticators(BIOMETRIC_STRONG).build(), BiometricPrompt.CryptoObject(cipher))
            c.invokeOnCancellation { prompt.cancelAuthentication() }
        }
    }
}
