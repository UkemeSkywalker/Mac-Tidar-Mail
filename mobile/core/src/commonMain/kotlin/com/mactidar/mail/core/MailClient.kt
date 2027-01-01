package com.mactidar.mail.core

import com.mactidar.mail.db.MailDb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Where the person is between opening the app and reading mail. */
sealed interface Stage {
    data object Starting : Stage
    data class SignedOut(val note: String? = null) : Stage
    data class Choose(val mailboxes: List<ServerMailbox>) : Stage
    /** First sign-in only: the code is shown once and never again. */
    data class SaveRecovery(val address: String, val code: String, val file: String) : Stage
    /** The password changed somewhere else, so this one doesn't open the mailbox keys. */
    data class PasswordChanged(val address: String) : Stage
    /** A company address whose domain isn't verified yet; that happens on the web. */
    data class CompanySetup(val address: String) : Stage
    data class Locked(val address: String, val displayName: String, val biometric: Boolean) : Stage
    data class Open(val store: MailStore, val firstTime: Boolean) : Stage
}

/** What the phone keeps outside the database for one mailbox. Everything secret in it is encrypted. */
@Serializable
internal data class Account(
    val address: String, val displayName: String, val keyState: KeyState, val keyVersion: Int, val brand: Brand? = null,
    /** The database key, encrypted to the mailbox's own key, so the password opens it offline. */
    val vault: String,
    /** The recovery key this phone has seen proven; a reset only backs up to this one. */
    val recoveryPin: String? = null,
    val sessionId: String? = null,
    /** A password change that was started but maybe not finished. */
    val pending: KeyState? = null,
)

@Serializable
data class Preferences(val theme: String = "forest", val followSystem: Boolean = false, val darkTheme: String = "cyber", val lockAfterMinutes: Int = 15, val lastAddress: String? = null,
    val swipeRight: String = "archive", val swipeLeft: String = "trash", val notifyPreview: Boolean = false, val notify: Boolean = true, val seenTour: Boolean = false,
    val notifyAbout: String = "primary", val quietHours: Boolean = false, val quietFrom: Int = 22, val quietTo: Int = 7,
    val afterArchive: String = "inbox", val hideInSwitcher: Boolean = true, val recoverySavedAt: String? = null)

class MailClient(
    private val api: MailApi, private val auth: Auth, private val files: DatabaseFiles, val secure: SecureStore, private val deviceName: String,
    /** Keeps the made-up sample mailbox apart from a real one with the same address. */
    private val filePrefix: String = "mail-",
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val working = Mutex()
    /** Ending a leftover sign-in at startup. A new sign-in waits for it, or it could end that one instead. */
    private var clearing: Job? = null
    private val _stage = MutableStateFlow<Stage>(Stage.Starting)
    val stage: StateFlow<Stage> = _stage.asStateFlow()
    private val _preferences = MutableStateFlow(secure.get("preferences")?.let { runCatching { json.decodeFromString<Preferences>(it.decodeToString()) }.getOrNull() } ?: Preferences())
    val preferences: StateFlow<Preferences> = _preferences.asStateFlow()

    /** Held only between typing it and opening the mailbox. */
    private var password: String? = null
    private var typedAddress = ""
    private var account: Account? = null
    private var mailbox: ServerMailbox? = null
    private var opening: Pair<ServerMailbox, MailboxSession>? = null
    private var store: MailStore? = null
    private var leftAt: Instant? = null
    var mailboxes: List<ServerMailbox> = emptyList(); private set

    val open: MailStore? get() = store
    val biometry get() = secure.biometry
    val biometricOn: Boolean get() = account?.let { secure.hasProtected(it.address) } == true
    val lockedKeys: Int get() = account?.keyState?.lockedKeys ?: 0
    val brand: Brand? get() = account?.brand

    fun setPreferences(edit: (Preferences) -> Preferences) {
        _preferences.value = edit(_preferences.value)
        secure.put("preferences", json.encodeToString(_preferences.value).encodeToByteArray())
    }

    private fun load(address: String): Account? = secure.get("account:$address")?.let { runCatching { json.decodeFromString<Account>(it.decodeToString()) }.getOrNull() }
    private fun save(a: Account) { account = a; secure.put("account:${a.address}", json.encodeToString(a).encodeToByteArray()) }
    private fun fileFor(address: String) = filePrefix + address.encodeToByteArray().toHexString() + ".db"

    private suspend fun <T> work(block: suspend () -> T): T = working.withLock { withContext(Dispatchers.Default) { block() } }

    /** Removes a mailbox from this phone without signing in, for the sample mailbox. */
    suspend fun forget(address: String) = work { erase(address) }

    fun start() {
        val last = _preferences.value.lastAddress?.let(::load)
        if (last != null) { account = last; _stage.value = Stage.Locked(last.address, last.displayName, secure.hasProtected(last.address)); return }
        // Nothing on this phone to open: a leftover sign-in (iOS keeps them after an uninstall) is ended.
        clearing = scope.launch { runCatching { if (auth.current() != null) auth.signOut(false) } }
        _stage.value = Stage.SignedOut()
    }

    // ── Signing up and in ──

    suspend fun signUp(form: SignUpForm) = work {
        auth.signUp(form)
        typedAddress = form.address; password = form.password
    }
    suspend fun confirmSignUp(address: String, code: String) { auth.confirmSignUp(address, code) }
    suspend fun resendCode(address: String) = auth.resendCode(address)
    suspend fun startReset(address: String) = auth.startReset(address)
    suspend fun finishReset(address: String, code: String, newPassword: String) = auth.finishReset(address, code, newPassword)

    /** The password typed at sign-up, so confirming the code can sign straight in. */
    suspend fun signInAfterSignUp(address: String): SignInStep? = password?.let { signIn(address, it) }

    suspend fun signIn(address: String, typed: String): SignInStep = work {
        clearing?.join()
        password = typed; typedAddress = address
        // Amplify refuses to sign in over an old sign-in.
        if (auth.current() != null) auth.signOut(false)
        next(auth.signIn(address, typed))
    }

    /** The answer to a temporary password (the new password) or a two-step code. */
    suspend fun answer(value: String, isNewPassword: Boolean): SignInStep = work {
        val step = auth.confirmSignIn(value)
        if (isNewPassword) password = value
        next(step)
    }

    private suspend fun next(step: SignInStep): SignInStep {
        if (step == SignInStep.Done) afterSignIn()
        return step
    }

    private suspend fun afterSignIn() {
        var list = api.mailboxes()
        if (list.isEmpty()) list = try { listOf(api.claim()) } catch (e: ApiError) {
            if (e.status == 409 && !Rules.isMacTidar(typedAddress)) { _stage.value = Stage.CompanySetup(typedAddress); return }
            throw e
        }
        mailboxes = list
        val own = list.singleOrNull() ?: list.find { it.address == typedAddress }
        if (own == null) _stage.value = Stage.Choose(list) else openMailbox(own)
    }

    suspend fun choose(box: ServerMailbox) = work { openMailbox(box) }

    private suspend fun openMailbox(box: ServerMailbox) {
        val typed = password ?: run { account = null; _stage.value = Stage.SignedOut(); return }
        mailbox = box
        val state = box.keyState
        if (state == null) {
            val made = Keyring.create(box.address, typed, box.displayName)
            val version = api.saveKeys(box.address, made.state, box.keyVersion)
            val ready = box.copy(keyState = made.state, keyVersion = version)
            opening = ready to made.session
            _stage.value = Stage.SaveRecovery(box.address, made.recoveryCode, made.recoveryFile)
            return
        }
        val pending = load(box.address)?.pending
        val session = try { Keyring.unlock(state, typed) } catch (e: WrongPassword) {
            // A password change that stopped halfway: Cognito has the new password, the server the old keys.
            val resumed = pending?.let { runCatching { Keyring.unlock(it, typed) }.getOrNull() }
            if (resumed == null) { _stage.value = Stage.PasswordChanged(box.address); return }
            val version = api.saveKeys(box.address, pending, box.keyVersion)
            return activate(box.copy(keyState = pending, keyVersion = version), resumed)
        }
        activate(box, session)
    }

    /** After the person has saved (or skipped saving) their recovery file. */
    suspend fun recoverySaved() = work {
        val (box, session) = opening ?: return@work
        opening = null
        activate(box, session, pin = box.keyState?.recovery?.fingerprint, firstTime = true)
    }

    // ── The password changed ──

    /** Opens with the previous password, then locks the keys under the new one. Nothing is lost. */
    suspend fun openWithPrevious(previous: String) = work {
        val box = mailbox ?: return@work
        val session = Keyring.unlock(box.keyState!!, previous)
        val change = session.relock(box.keyState, password!!)
        val version = api.saveKeys(box.address, change.state, box.keyVersion)
        session.commit(change)
        activate(box.copy(keyState = change.state, keyVersion = version), session)
    }

    /** Starts again with a new key. Older mail waits for the recovery file, the old password or this phone's copy. */
    suspend fun openWithNewKey(): Boolean = work {
        val box = mailbox ?: return@work false
        val known = load(box.address)
        val copies = known?.let { keysOnPhone(it.address) }.orEmpty()
        var (state, session) = Keyring.reset(box.keyState!!, password!!, box.displayName, known?.recoveryPin)
        if (copies.isNotEmpty()) state = session.restoreFrom(state, copies).state
        val version = api.saveKeys(box.address, state, box.keyVersion)
        activate(box.copy(keyState = state, keyVersion = version), session)
        state.lockedKeys == 0
    }

    private suspend fun keysOnPhone(address: String): List<PrivateKey> {
        if (!secure.hasProtected(address) || !files.exists(fileFor(address))) return emptyList()
        val vault = secure.getProtected(address, "Bring back your older mail from this phone") ?: return emptyList()
        return runCatching {
            val driver = files.open(fileFor(address), vault)
            try { readKeys(MailDb(driver)) } finally { driver.close() }
        }.getOrDefault(emptyList()).also { vault.fill(0) }
    }

    private fun readKeys(db: MailDb): List<PrivateKey> = json.decodeFromString<List<String>>(db.mailQueries.setting("keys").executeAsOne()).map { Pgp.import(Base64.decode(it)) }

    // ── Opening and locking ──

    private suspend fun activate(box: ServerMailbox, session: MailboxSession, pin: String? = null, firstTime: Boolean = false) {
        val known = load(box.address)
        val existing = known?.let { runCatching { Pgp.decryptArmored(it.vault, session.keys()).data }.getOrNull() }?.takeIf { files.exists(fileFor(box.address)) }
        val vault = existing ?: secureRandom(32).also { files.erase(fileFor(box.address)); secure.removeProtected(box.address) }
        val state = box.keyState!!
        val sessionId = known?.sessionId ?: runCatching { api.startSession(deviceName) }.getOrNull()
        save(Account(box.address, box.displayName, state, box.keyVersion, box.brand, Pgp.encryptArmored(vault, listOf(session.publicKey())), pin ?: known?.recoveryPin, sessionId))
        setPreferences { it.copy(lastAddress = box.address, seenTour = true) }
        password = null
        show(box, session, vault, firstTime)
    }

    private suspend fun show(box: ServerMailbox, session: MailboxSession, vault: ByteArray, firstTime: Boolean = false) {
        store?.close()
        val driver = files.open(fileFor(box.address), vault)
        rememberKeys(MailDb(driver), session)
        vault.fill(0)
        mailbox = box
        leftAt = null
        val next = MailStore(box, session, api, driver, box.keyState?.lockedKeys ?: 0) { scope.launch { signInAgain() } }
        store = next
        next.start()
        _stage.value = Stage.Open(next, firstTime)
        scope.launch { checkWithServer(next) }
    }

    private fun rememberKeys(db: MailDb, session: MailboxSession) {
        val copies = session.keys().map { k -> k.export().let { bytes -> Base64.encode(bytes).also { bytes.fill(0) } } }
        db.mailQueries.putSetting("keys", json.encodeToString(copies))
    }

    private fun boxOf(a: Account) = ServerMailbox(a.address, a.displayName, a.keyState, a.keyVersion, a.brand)

    /** Works offline: the password opens the keys saved on this phone, and they open the database. */
    suspend fun unlock(typed: String) = work {
        val a = account ?: return@work
        val session = Keyring.unlock(a.keyState, typed)
        val vault = try { Pgp.decryptArmored(a.vault, session.keys()).data } catch (e: CryptoFailure) { session.lock(); throw e }
        show(boxOf(a), session, vault)
    }

    /** False if Face ID or the fingerprint didn't match or isn't set up any more. */
    suspend fun unlockWithBiometrics(): Boolean = work {
        val a = account ?: return@work false
        val vault = secure.getProtected(a.address, "Unlock your mailbox") ?: return@work false
        val driver = files.open(fileFor(a.address), vault)
        val keys = try { readKeys(MailDb(driver)) } finally { driver.close() }
        show(boxOf(a), Keyring.resume(a.address, a.keyState.primaryFingerprint, keys), vault)
        true
    }

    suspend fun setBiometrics(on: Boolean): Boolean = work {
        val a = account ?: return@work false
        if (!on) { secure.removeProtected(a.address); return@work true }
        val vault = Pgp.decryptArmored(a.vault, (store ?: return@work false).session.keys()).data
        try { secure.putProtected(a.address, vault) } finally { vault.fill(0) }
    }

    fun lock() {
        val a = account ?: return
        val closing = store
        store = null; password = null
        scope.launch { closing?.close() }
        _stage.value = Stage.Locked(a.address, a.displayName, secure.hasProtected(a.address))
    }

    fun wentToBackground() { if (store != null) { leftAt = Clock.System.now(); if (_preferences.value.lockAfterMinutes == 0) lock() } }
    fun cameToForeground() {
        val left = leftAt ?: return
        leftAt = null
        if (store != null && Clock.System.now() - left >= _preferences.value.lockAfterMinutes.minutes) lock() else store?.refresh()
    }

    /** Was this phone signed out from another one, or were the keys changed elsewhere? */
    private suspend fun checkWithServer(current: MailStore) {
        try {
            val a = account ?: return
            val id = a.sessionId
            if (id == null) runCatching { api.startSession(deviceName) }.getOrNull()?.let { save(account!!.copy(sessionId = it)) }
            else if (!api.sessionAlive(id)) { signedOutElsewhere(); return }
            val list = api.mailboxes()
            mailboxes = list
            val box = list.find { it.address == a.address } ?: return
            if (store !== current || box.keyVersion == account?.keyVersion || box.keyState == null) return
            if (box.keyState.primaryFingerprint != a.keyState.primaryFingerprint) {
                erase(a.address)
                _stage.value = Stage.SignedOut("Your password was reset on another device. Sign in with the new one.")
            } else save(account!!.copy(keyState = box.keyState, keyVersion = box.keyVersion, displayName = box.displayName, brand = box.brand))
        } catch (e: CancellationException) { throw e } catch (_: Exception) {}
    }

    /**
     * The server refused this phone's sign-in. If it was removed under "Your devices", its login was
     * cancelled and everything saved goes. If the sign-in just ran out, saved and unsent mail stays on
     * the phone, encrypted, for when they're back.
     */
    private suspend fun signInAgain() {
        val id = account?.sessionId
        if (id != null && try { !api.sessionAlive(id) } catch (_: ApiError) { false }) return signedOutElsewhere()
        working.withLock {
            store?.close(); store = null
            _stage.value = Stage.SignedOut("Please sign in again. Your saved mail is still here.")
        }
    }

    private suspend fun signedOutElsewhere() = working.withLock {
        val a = account ?: return@withLock
        erase(a.address)
        runCatching { auth.signOut(false) }
        _stage.value = Stage.SignedOut("You were signed out on another device, so mail saved on this phone was erased.")
    }

    private suspend fun erase(address: String) {
        store?.close(); store = null
        secure.removeProtected(address)
        files.erase(fileFor(address))
        secure.remove("account:$address")
        account = null; mailbox = null; password = null; opening = null
        setPreferences { it.copy(lastAddress = null) }
    }

    // ── Signing out and account changes ──

    suspend fun signOut(everywhere: Boolean = false) = work {
        val a = account
        if (everywhere) api.endAllSessions() else a?.sessionId?.let { id -> runCatching { api.endSession(id) } }
        runCatching { auth.signOut(everywhere) }
        if (a != null) erase(a.address)
        _stage.value = Stage.SignedOut()
    }

    /**
     * Keys are locked under the new password and kept here first, then the account password changes, then
     * the keys are uploaded. Stopping anywhere in between loses nothing: see [openMailbox].
     */
    suspend fun changePassword(current: String, new: String) = work {
        val a = account ?: throw MailboxLocked()
        val session = (store ?: throw MailboxLocked()).session
        session.providePassword(a.keyState, current)
        val change = session.relock(a.keyState, new)
        save(a.copy(pending = change.state))
        try { auth.changePassword(current, new) } catch (e: Exception) { save(a); throw e }
        val version = api.saveKeys(a.address, change.state, a.keyVersion)
        session.commit(change)
        save(a.copy(keyState = change.state, keyVersion = version, pending = null))
        // Other phones and browsers have to sign in with the new password.
        runCatching { api.endAllSessions(); save(account!!.copy(sessionId = api.startSession(deviceName))) }
        Unit
    }

    val needsPassword: Boolean get() = store?.session?.hasPassword != true
    suspend fun confirmPassword(typed: String) = work { store?.session?.providePassword(account!!.keyState, typed); Unit }

    /** Opens mail from before a reset, with the recovery file or code. Returns how many keys came back. */
    suspend fun recover(fileOrCode: String): Int = work {
        val a = account ?: throw MailboxLocked()
        val (result, pin) = store!!.session.restoreWithRecovery(a.keyState, fileOrCode)
        finishRestore(result, pin)
    }

    suspend fun recoverWithOldPassword(old: String): Int = work { finishRestore(store!!.session.unlockWithOldPassword(account!!.keyState, old), null) }

    private suspend fun finishRestore(result: Restored, pin: String?): Int {
        if (result.restored.isEmpty()) return 0
        val a = account!!
        val version = api.saveKeys(a.address, result.state, a.keyVersion)
        save(a.copy(keyState = result.state, keyVersion = version, recoveryPin = pin ?: a.recoveryPin))
        store!!.run { rememberKeysInside(); reopenLocked(result.state.lockedKeys) }
        return result.restored.size
    }

    /** A new recovery file; the old one stops working. */
    suspend fun newRecovery(): Pair<String, String> = work {
        val a = account ?: throw MailboxLocked()
        val (state, code, file) = store!!.session.newRecovery(a.keyState)
        val version = api.saveKeys(a.address, state, a.keyVersion)
        save(a.copy(keyState = state, keyVersion = version, recoveryPin = state.recovery!!.fingerprint))
        code to file
    }

    suspend fun devices(): List<Device>? = api.devices()?.map { it.copy(current = it.id == account?.sessionId) }
    /** True when this version has been retired. Anything unclear, such as being offline, counts as fine. */
    suspend fun tooOld(): Boolean = try { isOlder(Service.VERSION, api.minimumVersion() ?: return false) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    suspend fun endDevice(id: String) = api.endSession(id)

    /** False while the server can't do it yet. The password is checked first. */
    suspend fun deleteAccount(typed: String): Boolean = work {
        val a = account ?: throw MailboxLocked()
        store!!.session.providePassword(a.keyState, typed)
        val done = try { api.deleteAccount(a.address) } catch (e: ApiError) {
            if (e.status != 403) throw e
            // The service only accepts this right after a sign-in, so prove the password to it too.
            auth.signOut(false)
            if (auth.signIn(a.address, typed) != SignInStep.Done) throw ApiError(400, "Sign in on the web to delete this account.")
            api.deleteAccount(a.address)
        }
        if (!done) return@work false
        runCatching { auth.signOut(false) }
        erase(a.address)
        _stage.value = Stage.SignedOut("Your account and all its mail have been deleted.")
        true
    }
}

internal fun isOlder(version: String, minimum: String): Boolean {
    val a = version.split('.').map { it.toIntOrNull() ?: 0 }; val b = minimum.split('.').map { it.toIntOrNull() ?: return false }
    for (i in 0 until maxOf(a.size, b.size)) { val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }; if (d != 0) return d < 0 }
    return false
}
