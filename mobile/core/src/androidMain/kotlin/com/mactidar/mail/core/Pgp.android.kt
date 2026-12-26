package com.mactidar.mail.core

import com.mactidar.mail.mailcrypto.Mailcrypto
import com.mactidar.mail.mailcrypto.PrivateKeys
import com.mactidar.mail.mailcrypto.PublicKeys
import com.mactidar.mail.mailcrypto.PrivateKey as GoKey

private inline fun <T> go(block: () -> T): T = try {
    block()
} catch (e: Exception) {
    val message = e.message ?: "unknown"
    throw if (Mailcrypto.isWrongPassphrase(message)) WrongPassphrase() else CryptoFailure(message)
}

actual class PrivateKey internal constructor(internal val key: GoKey) {
    actual val fingerprint: String = key.fingerprint()
    actual fun publicKey(): String = go { key.public_().armor() }
    actual fun lock(passphrase: String): String = go { key.lock(passphrase) }
    actual fun export(): ByteArray = go { key.export() }
    actual fun clear() = key.clear()
}

actual object Pgp {
    actual fun passphrase(password: String, address: String): String = Mailcrypto.derivePassphrase(password, address)
    actual fun generate(name: String, address: String) = PrivateKey(go { Mailcrypto.generateKey(name, address) })
    actual fun unlock(armored: String, passphrase: String) = PrivateKey(go { Mailcrypto.unlockKey(armored, passphrase) })
    actual fun import(data: ByteArray) = PrivateKey(go { Mailcrypto.importKey(data) })
    actual fun fingerprint(armored: String): String = go { Mailcrypto.readPublicKey(armored).fingerprint() }

    actual fun encrypt(data: ByteArray, recipients: List<String>, signer: PrivateKey?): ByteArray =
        go { Mailcrypto.encrypt(data, publics(recipients), signer?.key) }

    actual fun encryptArmored(data: ByteArray, recipients: List<String>, signer: PrivateKey?): String =
        go { Mailcrypto.encryptArmored(data, publics(recipients), signer?.key) }

    actual fun decrypt(message: ByteArray, keys: List<PrivateKey>, senders: List<String>): Decrypted =
        go { Mailcrypto.decrypt(message, privates(keys), publics(senders)) }.let { Decrypted(it.data ?: ByteArray(0), signatureOf(it.status)) }

    actual fun decryptArmored(message: String, keys: List<PrivateKey>, senders: List<String>): Decrypted =
        go { Mailcrypto.decryptArmored(message, privates(keys), publics(senders)) }.let { Decrypted(it.data ?: ByteArray(0), signatureOf(it.status)) }

    private fun publics(keys: List<String>): PublicKeys = PublicKeys().apply { keys.forEach { add(Mailcrypto.readPublicKey(it)) } }
    private fun privates(keys: List<PrivateKey>): PrivateKeys = PrivateKeys().apply { keys.forEach { add(it.key) } }
}
