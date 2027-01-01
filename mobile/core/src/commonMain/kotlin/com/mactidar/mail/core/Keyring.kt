package com.mactidar.mail.core

import kotlinx.serialization.encodeToString
import kotlin.time.Clock

class WrongPassword(message: String = "Wrong password") : Exception(message)
class MailboxLocked : Exception("Mailbox is locked")
/** Opened with Face ID or a fingerprint, so the password is needed before keys can be locked again. */
class PasswordNeeded : Exception("Enter your password to continue")

/** The saved result of anything that may bring locked keys back. Upload [state] when [restored] isn't empty. */
class Restored(val state: KeyState, val restored: List<String>)

class NewMailbox(val state: KeyState, val session: MailboxSession, val recoveryCode: String, val recoveryFile: String)

/**
 * One mailbox's unlocked keys: a port of `MailboxSession` and its helpers in
 * components/mail/crypto/keyring.ts. The server only ever sees [KeyState].
 *
 * [passphrase] is what the keys are locked under on the server. It stays in memory only and is null
 * after a Face ID or fingerprint unlock; [providePassword] brings it back when something needs it.
 */
class MailboxSession internal constructor(
    val address: String,
    val primaryFingerprint: String,
    keys: List<PrivateKey>,
    private var passphrase: String?,
) {
    private var open: LinkedHashMap<String, PrivateKey>? = LinkedHashMap<String, PrivateKey>().apply { keys.forEach { put(it.fingerprint, it) } }

    init { check(primaryFingerprint in open!!) { "Primary key missing from session" } }

    val locked get() = open == null

    /** Every unlocked key, primary first. */
    fun keys(): List<PrivateKey> {
        val all = open ?: throw MailboxLocked()
        val primary = all.getValue(primaryFingerprint)
        return listOf(primary) + all.values.filter { it !== primary }
    }

    fun signingKey(): PrivateKey = (open ?: throw MailboxLocked()).getValue(primaryFingerprint)
    fun publicKey(): String = signingKey().publicKey()
    val hasPassword get() = passphrase != null
    internal fun passphrase(): String = passphrase ?: throw PasswordNeeded()

    fun providePassword(state: KeyState, password: String) {
        val candidate = Pgp.passphrase(password, address)
        val primary = state.keys.first { it.fingerprint == primaryFingerprint }
        try { Pgp.unlock(primary.privateKey, candidate).clear() } catch (_: WrongPassphrase) { throw WrongPassword() }
        passphrase = candidate
    }

    fun lock() {
        open?.values?.forEach { it.clear() }
        open = null
        passphrase = null
    }

    fun header(armored: String, senders: List<String> = emptyList()): Pair<Header, Signature> =
        Pgp.decryptArmored(armored, keys(), senders).let { json.decodeFromString<Header>(it.data.decodeToString()) to it.signature }

    fun body(message: ByteArray, senders: List<String> = emptyList()): Pair<Body, Signature> =
        Pgp.decrypt(message, keys(), senders).let { json.decodeFromString<Body>(it.data.decodeToString()) to it.signature }

    /** Settings and drafts: encrypted to ourselves and signed. */
    fun sealText(text: String): String = Pgp.encryptArmored(text.encodeToByteArray(), listOf(publicKey()), signingKey())
    fun openText(armored: String): String {
        val message = Pgp.decryptArmored(armored, keys(), keys().map { it.publicKey() })
        return message.data.decodeToString()
    }

    /** Puts recovered keys back under the current password and into this session. */
    private fun adopt(state: KeyState, recovered: List<PrivateKey>): Restored {
        val all = open ?: throw MailboxLocked()
        val found = recovered.associateBy { it.fingerprint }
        val restored = mutableListOf<String>()
        val next = state.keys.map { stored ->
            val key = if (stored.active) null else found[stored.fingerprint]
            if (key == null) stored else {
                all[stored.fingerprint] = key
                restored += stored.fingerprint
                stored.copy(privateKey = key.lock(passphrase()), status = "active")
            }
        }
        return Restored(state.copy(keys = next), restored)
    }

    fun unlockWithOldPassword(state: KeyState, oldPassword: String): Restored {
        val old = Pgp.passphrase(oldPassword, address)
        val recovered = state.keys.filterNot { it.active }.mapNotNull { stored ->
            try { Pgp.unlock(stored.privateKey, old).takeIf { it.fingerprint == stored.fingerprint } } catch (_: WrongPassphrase) { null }
        }
        if (recovered.isEmpty()) throw WrongPassword("That password doesn’t open any older mail")
        return adopt(state, recovered)
    }

    /** Copies of keys this phone kept (in the encrypted database) from before a reset. */
    fun restoreFrom(state: KeyState, copies: List<PrivateKey>): Restored =
        if (state.lockedKeys == 0) Restored(state, emptyList()) else adopt(state, copies)

    /** Returns the recovery fingerprint to trust from now on, along with the restored state. */
    fun restoreWithRecovery(state: KeyState, fileOrCode: String): Pair<Restored, String> {
        val input = Recovery.parse(fileOrCode)
        if (input.address != null && input.address.trim().lowercase() != address) throw Recovery.Invalid("This recovery file belongs to another mailbox")
        val recovery = state.recovery ?: throw Recovery.Invalid("This mailbox has no recovery key set up")
        val key = try { Pgp.unlock(recovery.privateKey, input.code) } catch (_: WrongPassphrase) { throw Recovery.Invalid("Wrong recovery code") }
        try {
            if ((input.fingerprint != null && input.fingerprint.lowercase() != key.fingerprint) || recovery.fingerprint != key.fingerprint) {
                throw Recovery.Invalid("The recovery key on the server does not match this recovery file")
            }
            val recovered = state.keys.filterNot { it.active }.mapNotNull { stored ->
                val copy = recovery.copies[stored.fingerprint] ?: return@mapNotNull null
                // A corrupt copy only loses that one key.
                runCatching { Pgp.import(Pgp.decryptArmored(copy, listOf(key)).data).takeIf { it.fingerprint == stored.fingerprint } }.getOrNull()
            }
            val result = adopt(state, recovered)
            // The recovery key is proven ours now, so cover any keys it doesn't have yet.
            val publicKey = key.publicKey()
            val copies = recovery.copies + keys().filter { it.fingerprint !in recovery.copies }.associate { it.fingerprint to Keyring.copyFor(it, publicKey) }
            return Restored(result.state.copy(recovery = recovery.copy(copies = copies)), result.restored) to key.fingerprint
        } finally { key.clear() }
    }

    /**
     * Every active key locked again under [newPassword]. Nothing changes in this session until
     * [commit] is called, after both Cognito and the key upload have succeeded.
     */
    fun relock(state: KeyState, newPassword: String): Relocked {
        val next = Pgp.passphrase(newPassword, address)
        val all = open ?: throw MailboxLocked()
        val keys = state.keys.map { stored ->
            if (!stored.active) stored else stored.copy(privateKey = (all[stored.fingerprint] ?: throw CryptoFailure("An active key isn't open")).lock(next))
        }
        return Relocked(state.copy(keys = keys), next)
    }

    fun commit(change: Relocked) { passphrase = change.passphrase }

    /** A fresh recovery key and code covering every open key; the old recovery file stops working. */
    fun newRecovery(state: KeyState): Triple<KeyState, String, String> {
        val (recovery, code) = Keyring.recoveryFor(address, keys())
        return Triple(state.copy(recovery = recovery), code, Recovery.file(address, code, recovery.fingerprint))
    }
}

class Relocked internal constructor(val state: KeyState, internal val passphrase: String)

object Keyring {
    internal fun copyFor(key: PrivateKey, recoveryPublicKey: String): String {
        val bytes = key.export()
        try { return Pgp.encryptArmored(bytes, listOf(recoveryPublicKey)) } finally { bytes.fill(0) }
    }

    private fun stored(key: PrivateKey, passphrase: String) =
        StoredKey(key.fingerprint, key.publicKey(), key.lock(passphrase), "active", Clock.System.now().toString())

    internal fun recoveryFor(address: String, keys: List<PrivateKey>): Pair<StoredRecoveryKey, String> {
        val code = Recovery.newCode()
        val recovery = Pgp.generate("Mac Tidar Mail recovery", address)
        try {
            val publicKey = recovery.publicKey()
            return StoredRecoveryKey(recovery.fingerprint, publicKey, recovery.lock(code), keys.associate { it.fingerprint to copyFor(it, publicKey) }) to code
        } finally { recovery.clear() }
    }

    /** First sign-in: a mailbox key locked by the password and a recovery key locked by a one-time code. */
    fun create(address: String, password: String, displayName: String): NewMailbox {
        val passphrase = Pgp.passphrase(password, address)
        val key = Pgp.generate(displayName, address)
        val (recovery, code) = recoveryFor(address, listOf(key))
        val state = KeyState(address = address, primaryFingerprint = key.fingerprint, keys = listOf(stored(key, passphrase)), recovery = recovery)
        return NewMailbox(state, MailboxSession(address, key.fingerprint, listOf(key), passphrase), code, Recovery.file(address, code, recovery.fingerprint))
    }

    /** Opens with the keys kept in the encrypted database (Face ID or fingerprint unlock). */
    fun resume(address: String, primaryFingerprint: String, keys: List<PrivateKey>) = MailboxSession(address, primaryFingerprint, keys, null)

    fun unlock(state: KeyState, password: String): MailboxSession {
        val passphrase = Pgp.passphrase(password, state.address)
        val primary = state.keys.find { it.fingerprint == state.primaryFingerprint && it.active } ?: throw CryptoFailure("Mailbox has no active primary key")
        val key = try { Pgp.unlock(primary.privateKey, passphrase) } catch (_: WrongPassphrase) { throw WrongPassword() }
        if (key.fingerprint != state.primaryFingerprint) throw CryptoFailure("Primary key does not match its fingerprint")
        val others = state.keys.filter { it.active && it !== primary }.mapNotNull { stored ->
            runCatching { Pgp.unlock(stored.privateKey, passphrase).takeIf { it.fingerprint == stored.fingerprint } }.getOrNull()
        }
        return MailboxSession(state.address, state.primaryFingerprint, listOf(key) + others, passphrase)
    }

    /**
     * After a password reset the account always works again: a new key becomes primary and older ones
     * wait, locked, for a recovery file, the old password or a copy on a phone. The new key is only
     * backed up to a recovery key this phone already trusts ([pinnedRecovery]); otherwise a dishonest
     * server could offer its own and receive a copy.
     */
    fun reset(state: KeyState, newPassword: String, displayName: String?, pinnedRecovery: String?): Pair<KeyState, MailboxSession> {
        val passphrase = Pgp.passphrase(newPassword, state.address)
        val fresh = Pgp.generate(displayName.orEmpty(), state.address)
        val recovery = state.recovery?.let { r ->
            val trusted = pinnedRecovery != null && r.fingerprint == pinnedRecovery && runCatching { Pgp.fingerprint(r.publicKey) }.getOrNull() == pinnedRecovery
            if (trusted) r.copy(copies = r.copies + (fresh.fingerprint to copyFor(fresh, r.publicKey))) else r
        }
        val next = state.copy(
            primaryFingerprint = fresh.fingerprint,
            keys = listOf(stored(fresh, passphrase)) + state.keys.map { it.copy(status = "locked") },
            recovery = recovery,
        )
        return next to MailboxSession(state.address, fresh.fingerprint, listOf(fresh), passphrase)
    }
}
