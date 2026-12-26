package com.mactidar.mail.core

/** What a message's signature says. Same meanings as `SignatureStatus` in the web app. */
enum class Signature { Verified, Invalid, Unverified, Unsigned }

class Decrypted(val data: ByteArray, val signature: Signature)

class WrongPassphrase : Exception("Wrong passphrase")
class CryptoFailure(message: String) : Exception(message)

/** An unlocked private key. Lives in memory only; call [clear] when the mailbox locks. */
expect class PrivateKey {
    val fingerprint: String
    fun publicKey(): String
    fun lock(passphrase: String): String
    /** The unlocked key in binary form. A secret: only ever stored inside something encrypted. */
    fun export(): ByteArray
    fun clear()
}

/**
 * Every OpenPGP call in the app, backed by the Go library in mobile/crypto-go. Public keys are passed
 * as armored text. Calls block and unlocking is slow on purpose, so keep them off the main thread.
 */
expect object Pgp {
    fun passphrase(password: String, address: String): String
    fun generate(name: String, address: String): PrivateKey
    fun unlock(armored: String, passphrase: String): PrivateKey
    fun import(data: ByteArray): PrivateKey
    /** Throws unless [armored] is a public key; returns its fingerprint. */
    fun fingerprint(armored: String): String
    fun encrypt(data: ByteArray, recipients: List<String>, signer: PrivateKey? = null): ByteArray
    fun encryptArmored(data: ByteArray, recipients: List<String>, signer: PrivateKey? = null): String
    fun decrypt(message: ByteArray, keys: List<PrivateKey>, senders: List<String> = emptyList()): Decrypted
    fun decryptArmored(message: String, keys: List<PrivateKey>, senders: List<String> = emptyList()): Decrypted
}

internal fun signatureOf(status: String) = when (status) {
    "verified" -> Signature.Verified
    "unsigned" -> Signature.Unsigned
    "unverified" -> Signature.Unverified
    else -> Signature.Invalid
}
