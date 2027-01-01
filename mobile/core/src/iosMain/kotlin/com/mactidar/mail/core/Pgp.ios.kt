@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.mactidar.mail.core

import mailcrypto.*
import kotlinx.cinterop.*
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.create
import platform.posix.memcpy

/** Runs a Go call that reports failure through an NSError. */
private inline fun <T> go(block: (CPointer<ObjCObjectVar<NSError?>>) -> T): T = memScoped {
    val error = alloc<ObjCObjectVar<NSError?>>()
    val result = block(error.ptr)
    error.value?.let {
        val message = it.localizedDescription
        throw if (MailcryptoIsWrongPassphrase(message)) WrongPassphrase() else CryptoFailure(message)
    }
    result
}

/** The same for the wrapped C functions in mailcrypto.def, which put the error in a list. */
private inline fun <T> call(block: (MutableList<Any?>) -> T?): T {
    val errors = mutableListOf<Any?>()
    val result = block(errors)
    (errors.firstOrNull() as NSError?)?.let {
        val message = it.localizedDescription
        throw if (MailcryptoIsWrongPassphrase(message)) WrongPassphrase() else CryptoFailure(message)
    }
    return result ?: throw CryptoFailure("No result")
}

internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }

internal fun NSData.toByteArray(): ByteArray = ByteArray(length.toInt()).also { out ->
    if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
}

actual class PrivateKey internal constructor(internal val key: MailcryptoPrivateKey) {
    actual val fingerprint: String = key.fingerprint()
    actual fun publicKey(): String = go { e -> key.public(e)!!.armor(e) }
    actual fun lock(passphrase: String): String = go { key.lock(passphrase, it) }
    actual fun export(): ByteArray = go { key.export(it) }!!.toByteArray()
    actual fun clear() = key.clear()
}

actual object Pgp {
    actual fun passphrase(password: String, address: String): String = MailcryptoDerivePassphrase(password, address)
    actual fun generate(name: String, address: String) = PrivateKey(call { mcGenerate(name, address, it) })
    actual fun unlock(armored: String, passphrase: String) = PrivateKey(call { mcUnlock(armored, passphrase, it) })
    actual fun import(data: ByteArray) = PrivateKey(call { mcImport(data.toNSData(), it) })
    actual fun fingerprint(armored: String): String = read(armored).fingerprint()

    actual fun encrypt(data: ByteArray, recipients: List<String>, signer: PrivateKey?): ByteArray =
        publics(recipients).let { to -> call { mcEncrypt(data.toNSData(), to, signer?.key, it) } }.toByteArray()

    actual fun encryptArmored(data: ByteArray, recipients: List<String>, signer: PrivateKey?): String =
        publics(recipients).let { to -> call { mcEncryptArmored(data.toNSData(), to, signer?.key, it) } }

    actual fun decrypt(message: ByteArray, keys: List<PrivateKey>, senders: List<String>): Decrypted =
        publics(senders).let { from -> call { mcDecrypt(message.toNSData(), privates(keys), from, it) } }.result()

    actual fun decryptArmored(message: String, keys: List<PrivateKey>, senders: List<String>): Decrypted =
        publics(senders).let { from -> call { mcDecryptArmored(message, privates(keys), from, it) } }.result()

    private fun MailcryptoDecrypted.result() = Decrypted(data()?.toByteArray() ?: ByteArray(0), signatureOf(status()))
    private fun read(armored: String) = call { mcReadPublic(armored, it) }
    private fun publics(keys: List<String>) = MailcryptoNewPublicKeys()!!.apply { keys.forEach { add(read(it)) } }
    private fun privates(keys: List<PrivateKey>) = MailcryptoNewPrivateKeys()!!.apply { keys.forEach { add(it.key) } }
}
