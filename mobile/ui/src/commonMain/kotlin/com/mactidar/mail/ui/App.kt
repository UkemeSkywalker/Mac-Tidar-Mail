package com.mactidar.mail.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mactidar.mail.core.ApiError
import com.mactidar.mail.core.Auth
import com.mactidar.mail.core.AuthError
import com.mactidar.mail.core.CannotSend
import com.mactidar.mail.core.DatabaseFiles
import com.mactidar.mail.core.MailApi
import com.mactidar.mail.core.MailClient
import com.mactidar.mail.core.NativeAuth
import com.mactidar.mail.core.Recovery
import com.mactidar.mail.core.SampleServer
import com.mactidar.mail.core.SecureStore
import com.mactidar.mail.core.Service
import com.mactidar.mail.core.Stage
import com.mactidar.mail.core.WrongPassword
import com.mactidar.mail.ui.res.Res
import com.mactidar.mail.ui.res.mark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.painterResource

/** Everything that lives as long as the app does. One per process. */
class MailCore(private val files: DatabaseFiles, private val secure: SecureStore, private val deviceName: String, native: NativeAuth, val offerSample: Boolean) {
    private val live: MailClient = Auth(native).let { auth -> MailClient(MailApi(Service.API, MailApi.client(), auth::token), auth, files, secure, deviceName) }
    var client: MailClient by mutableStateOf(live); private set
    /** Set while the made-up mailbox is open. It lives in memory and never touches the internet. */
    var sample by mutableStateOf<SampleServer?>(null); private set

    init { live.start() }

    private var arriving: Job? = null

    suspend fun openSample() {
        val server = SampleServer()
        val auth = Auth(server)
        val next = MailClient(MailApi("https://sample.invalid", server.http, auth::token), auth, files, SampleSecrets(secure), deviceName, "sample-")
        next.forget(SampleServer.ADDRESS)
        next.start()
        next.signIn(SampleServer.ADDRESS, SampleServer.PASSWORD)
        sample = server; client = next
        // Someone writes while you're looking, so new mail can be seen arriving.
        arriving = CoroutineScope(Dispatchers.Default).launch {
            delay(45_000)
            server.deliver(SampleServer.ADDRESS, "Amara Nwosu", "amara@mactidar.com", "Lunch tomorrow?", "I’m near your office from twelve. The place on the corner?\n\nAmara")
        }
    }

    suspend fun closeSample() {
        arriving?.cancel()
        val old = client
        client = live; sample = null
        old.forget(SampleServer.ADDRESS)
    }
}

private class SampleSecrets(private val store: SecureStore) : SecureStore {
    override val biometry get() = store.biometry
    override fun get(name: String) = store.get("sample:$name")
    override fun put(name: String, value: ByteArray) = store.put("sample:$name", value)
    override fun remove(name: String) = store.remove("sample:$name")
    override suspend fun putProtected(name: String, value: ByteArray) = store.putProtected("sample:$name", value)
    override suspend fun getProtected(name: String, reason: String) = store.getProtected("sample:$name", reason)
    override fun hasProtected(name: String) = store.hasProtected("sample:$name")
    override fun removeProtected(name: String) = store.removeProtected("sample:$name")
}

/** An error as something to show. Anything unexpected gets one plain sentence, never internals. */
internal fun words(e: Throwable): String = when {
    e is CancellationException -> throw e
    e is WrongPassword -> "That password isn’t right."
    e is AuthError || e is CannotSend || e is Recovery.Invalid -> e.message!!
    e is ApiError && e.offline -> "You’re offline. Check your connection and try again."
    e is ApiError && e.status in 400..499 && e.status != 401 && !e.message.isNullOrBlank() -> e.message!!
    else -> "Something went wrong. Please try again."
}

@Composable
fun MailRoot(core: MailCore) {
    val client = core.client
    val stage by client.stage.collectAsState()
    val prefs by client.preferences.collectAsState()
    val id = if (prefs.followSystem && isSystemInDarkTheme()) prefs.darkTheme else prefs.theme
    LaunchedEffect(prefs.hideInSwitcher) { device.hideInSwitcher(prefs.hideInSwitcher) }
    var splash by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { delay(650); splash = false }
    var retired by remember { mutableStateOf(false) }
    LaunchedEffect(client) { if (core.sample == null) retired = client.tooOld() }

    MailTheme(palettes.find { it.id == id } ?: palettes[0]) {
        Box(Modifier.fillMaxSize().background(colors.surface)) {
            if (retired) UpdateNeeded()
            else AnimatedContent(if (splash) Stage.Starting else stage, contentKey = { if (it is Stage.Open) it.store else it::class }, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) }) { now ->
                when (now) {
                    Stage.Starting -> Splash()
                    is Stage.SignedOut -> GettingIn(core, client, now.note)
                    is Stage.Choose -> ChooseMailbox(client, now.mailboxes)
                    is Stage.SaveRecovery -> SaveRecovery(client, now)
                    is Stage.PasswordChanged -> PasswordChanged(client, now.address)
                    is Stage.CompanySetup -> CompanyOnWeb(onBack = null, address = now.address, client = client)
                    is Stage.Locked -> LockedScreen(core, client, now)
                    is Stage.Open -> OpenMailbox(core, client, now)
                }
            }
        }
    }
}

/** Only for a version with a security problem; mail stays safe on the server. */
@Composable
private fun UpdateNeeded() = Page {
    val tone = colors.tones.getValue("invoices")
    Badge("refresh", tone.background, tone.text)
    Heading("Update to keep reading")
    Lead("This version has a security problem, so it can’t open mail any more. Update Mac Tidar Mail in ${if (device.iphone) "the App Store" else "Google Play"}. Your mail is safe.")
}

@Composable
private fun Splash() {
    StatusBar(darkIcons = false)
    Column(Modifier.fillMaxSize().background(palettes[0].sb), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Image(painterResource(Res.drawable.mark), null, Modifier.size(118.dp, 81.dp))
        Text("Mac Tidar Mail", 25, 32, 600, androidx.compose.ui.graphics.Color.White, heading = true, spacing = -.025)
    }
}
