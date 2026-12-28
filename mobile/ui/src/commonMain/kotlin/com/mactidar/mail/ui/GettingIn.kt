package com.mactidar.mail.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mactidar.mail.core.AuthError
import com.mactidar.mail.core.Biometry
import com.mactidar.mail.core.MailClient
import com.mactidar.mail.core.Rules
import com.mactidar.mail.core.SampleServer
import com.mactidar.mail.core.ServerMailbox
import com.mactidar.mail.core.SignInStep
import com.mactidar.mail.core.SignUpForm
import com.mactidar.mail.core.Stage
import com.mactidar.mail.ui.res.Res
import com.mactidar.mail.ui.res.mark
import com.mactidar.mail.ui.res.tour1
import com.mactidar.mail.ui.res.tour2
import com.mactidar.mail.ui.res.tour3
import com.mactidar.mail.ui.res.welcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource

/** Runs one job at a time for a screen, and keeps its problem to show. */
internal class Work(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false); private set
    var problem by mutableStateOf<String?>(null)
    fun run(onError: (Throwable) -> String? = { words(it) }, block: suspend () -> Unit) {
        if (busy) return
        busy = true; problem = null
        scope.launch { try { block() } catch (e: Exception) { problem = onError(e) } finally { busy = false } }
    }
}
@Composable internal fun rememberWork(): Work { val scope = rememberCoroutineScope(); return remember { Work(scope) } }

internal fun unlockName(client: MailClient) = if (client.biometry == Biometry.Face) "Face ID" else if (device.iphone) "Touch ID" else "your fingerprint"
internal fun unlockIcon(client: MailClient) = if (client.biometry == Biometry.Face) "face" else "fingerprint"

private enum class Step { Welcome, Tour, Kind, Company, SignIn, Forgot, Reset, ResetDone, SignUp }

/** What sign-in decided, used once the mailbox opens. */
internal object Entering { var useBiometrics = false; var recoverOlder = false }

@Composable
internal fun GettingIn(core: MailCore, client: MailClient, note: String?) {
    val path = remember { mutableStateListOf(if (note != null) Step.SignIn else Step.Welcome) }
    var address by remember { mutableStateOf("") }
    var forward by remember { mutableStateOf(true) }
    fun go(s: Step) { forward = true; path += s }
    fun back() { forward = false; if (path.size > 1) path.removeAt(path.lastIndex) else path[0] = Step.Welcome }
    fun replace(vararg s: Step) { forward = true; path.clear(); path += s }
    AnimatedContent(path.last(), transitionSpec = {
        val sign = if (forward) 1 else -1
        (slideInHorizontally { sign * it / 4 } + fadeIn()) togetherWith (slideOutHorizontally { -sign * it / 6 } + fadeOut())
    }) { step ->
        when (step) {
            Step.Welcome -> Welcome(core, onCreate = { go(if (client.preferences.value.seenTour) Step.Kind else Step.Tour) }, onSignIn = { go(Step.SignIn) })
            Step.Tour -> Tour(onBack = ::back) { client.setPreferences { it.copy(seenTour = true) }; path[path.lastIndex] = Step.Kind }
            Step.Kind -> Kind(::back, onMe = { go(Step.SignUp) }, onCompany = { go(Step.Company) }, onSignIn = { replace(Step.Welcome, Step.SignIn) })
            Step.Company -> CompanyOnWeb(::back, null, client)
            Step.SignIn -> SignIn(client, address, note, core.sample != null, { address = it }, ::back, onForgot = { go(Step.Forgot) }, onSignUp = { go(Step.SignUp) })
            Step.Forgot -> Forgot(client, address, { address = it }, ::back) { go(Step.Reset) }
            Step.Reset -> Reset(client, address, ::back) { go(Step.ResetDone) }
            Step.ResetDone -> Unit
            Step.SignUp -> SignUp(client, ::back)
        }
    }
}

// ── Welcome and tour ──

@Composable
private fun Picture(image: DrawableResource, about: String, tall: Int, modifier: Modifier = Modifier) =
    Image(painterResource(image), about, modifier.fillMaxWidth(), Alignment.TopCenter, ContentScale.Crop)

@Composable
private fun Welcome(core: MailCore, onCreate: () -> Unit, onSignIn: () -> Unit) {
    val forest = palettes[0]
    StatusBar(darkIcons = true)
    val work = rememberWork()
    Box(Modifier.fillMaxSize().background(Color(0xFF8CE2B5))) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Picture(Res.drawable.welcome, "A woman smiling as she reads a message on her phone", 540, Modifier.fillMaxSize().offset(y = 6.dp))
                Image(painterResource(Res.drawable.mark), "Mac Tidar Mail", Modifier.windowInsetsPadding(WindowInsets.statusBars).padding(24.dp, 8.dp).size(44.dp, 30.dp))
            }
            Column(
                Modifier.offset(y = (-28).dp).fillMaxWidth().background(forest.surface, RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)).padding(24.dp, 32.dp, 24.dp, 0.dp).readable(472),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Email only\nyou can read", 36, 40, 600, forest.text, heading = true, spacing = -.034, align = TextAlign.Center, modifier = Modifier.semantics { heading() })
                Text("A private mailbox with your own address.", 16.5, 25, color = forest.muted, align = TextAlign.Center, modifier = Modifier.padding(top = 12.dp, bottom = 28.dp))
                CompositionPalette(forest) {
                    Button("Create an account", height = 56, modifier = Modifier.fillMaxWidth(), enabled = !work.busy, onClick = onCreate)
                    Button("Sign in", Look.Plain, modifier = Modifier.fillMaxWidth(), enabled = !work.busy, onClick = onSignIn)
                    if (core.sample != null) Button("Leave the sample", Look.Plain, "logout", modifier = Modifier.fillMaxWidth(), busy = work.busy) { work.run { core.closeSample() } }
                    else if (core.offerSample) Button("Try it with sample mail", Look.Soft, busy = work.busy, height = 46, size = 15, modifier = Modifier.fillMaxWidth()) { work.run { core.openSample() } }
                    Problem(work.problem)
                }
                Spacer(Modifier.windowInsetsPadding(WindowInsets.navigationBars))
            }
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(29.dp).background(forest.surface))
    }
}

@Composable
internal fun CompositionPalette(palette: Palette, content: @Composable () -> Unit) = androidx.compose.runtime.CompositionLocalProvider(LocalPalette provides palette, content = content)

private class TourPage(val image: DrawableResource, val about: String, val background: Color, val onDark: Boolean, val title: String, val text: String)
private val tour get() = listOf(
    TourPage(Res.drawable.tour1, "A woman on tiptoe puts a personal letter on a bright shelf marked Primary. Updates and Newsletters have their own shelves below.", Color(0xFF153E2D), true, "Real mail comes first", "People land in Primary. Updates and newsletters wait in their own tabs."),
    TourPage(Res.drawable.tour2, "A woman holding a sealed letter with a shield on it, beside a man holding an open letter", Color(0xFF8CE2B5), false, "Write to anyone", "The shield means only the two of you can read it. Everyone else gets regular email."),
    TourPage(Res.drawable.tour3, "A builder, a doctor, a musician and an office worker walk together carrying one giant letter, with a colleague sitting on top working on a laptop", Color(0xFFF8BFA3), false, "Bring your whole team", "Use your company’s own domain and logo. It’s free for up to 25 people."),
)

@Composable
private fun Tour(onBack: () -> Unit, onDone: () -> Unit) {
    var at by remember { mutableIntStateOf(0) }
    BackGesture { if (at > 0) at-- else onBack() }
    val pages = remember { tour }
    StatusBar(darkIcons = !pages[at].onDark)
    CompositionPalette(palettes[0]) {
        AnimatedContent(at, transitionSpec = { fadeIn() togetherWith fadeOut() }) { i ->
            val p = pages[i]
            Box(Modifier.fillMaxSize().background(p.background)) {
                Column(Modifier.fillMaxSize()) {
                    Picture(p.image, p.about, 602, Modifier.weight(1f))
                    Column(Modifier.offset(y = (-28).dp).fillMaxWidth().background(colors.surface, RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)).padding(24.dp, 32.dp, 24.dp, 0.dp).readable(472)) {
                        Heading(p.title)
                        Lead(p.text, Modifier.heightIn(min = 82.dp))
                        Row(Modifier.fillMaxWidth().padding(top = 22.dp).windowInsetsPadding(WindowInsets.navigationBars), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).semantics { contentDescription = "Step ${i + 1} of 3" }, Arrangement.spacedBy(7.dp)) {
                                repeat(3) { d -> val w by animateDpAsState(if (d == i) 26.dp else 8.dp); Box(Modifier.size(w, 8.dp).clip(CircleShape).background(if (d == i) colors.primary else colors.faint)) }
                            }
                            Button(if (i == 2) "Get started" else "Next", modifier = Modifier.padding(horizontal = 0.dp)) { if (i == 2) onDone() else at++ }
                        }
                    }
                }
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(29.dp).background(colors.surface))
                Box(Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.statusBars).padding(end = 12.dp).heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).tap(onClick = onDone).padding(horizontal = 12.dp), Alignment.Center) {
                    Text("Skip", 16, 22, 600, if (p.onDark) Color.White else palettes[0].sb, heading = true)
                }
            }
        }
    }
}

@Composable
private fun BigChoice(title: String, detail: String, icon: String, strong: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    val tone = colors.tones.getValue("engineering")
    Row(Modifier.fillMaxWidth().clip(shape).background(colors.card).border(1.dp, colors.faint, shape).tap(onClick = onClick).padding(20.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Box(Modifier.size(54.dp).clip(RoundedCornerShape(17.dp)).background(if (strong) colors.primary else tone.background), Alignment.Center) { Icon(icon, 28, if (strong) colors.onBrand else tone.text) }
        Column(Modifier.weight(1f)) {
            Text(title, 18, 24, 600, heading = true, spacing = -.012)
            Text(detail, 14.5, 20, color = colors.muted, modifier = Modifier.padding(top = 3.dp))
        }
        Icon("chevron_right", 22, colors.text)
    }
}

@Composable
private fun Kind(onBack: () -> Unit, onMe: () -> Unit, onCompany: () -> Unit, onSignIn: () -> Unit) = Page(onBack, bottom = { Button("I already have an account", Look.Plain, modifier = Modifier.fillMaxWidth(), onClick = onSignIn) }) {
    Heading("Who is this for?")
    Spacer(Modifier.height(26.dp))
    BigChoice("Just me", "Your own @mactidar.com address", "person", true, onMe)
    Spacer(Modifier.height(12.dp))
    BigChoice("My company", "Addresses on a domain you own", "apartment", false, onCompany)
}

/** Setting up a domain needs access to its DNS, which people do on a computer. It moves into the app after the first release. */
@Composable
internal fun CompanyOnWeb(onBack: (() -> Unit)?, address: String?, client: MailClient) {
    val work = rememberWork()
    Page(onBack, bottom = {
        Button("Open Mac Tidar Mail on the web", modifier = Modifier.fillMaxWidth()) { device.openLink(com.mactidar.mail.core.Service.WEB) }
        if (address != null) Button("Sign out", Look.Plain, busy = work.busy, modifier = Modifier.fillMaxWidth()) { work.run { client.signOut() } }
    }) {
        val tone = colors.tones.getValue("engineering")
        Badge("apartment", tone.background, tone.text)
        Heading(if (address == null) "Set up your company on the web" else "Finish setting up your domain")
        Lead(if (address == null) "You’ll connect your domain on a computer. After that, everyone signs in here with their new address." else "$address isn’t ready yet. Connect your domain on a computer, then sign in here again.")
        Spacer(Modifier.height(20.dp))
        Note("group_add", "Free for up to 25 people", "Everyone gets an address on your domain, with your company’s name and logo.")
    }
}

@Composable
internal fun Badge(icon: String, background: Color, content: Color, size: Int = 64) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape((size / 3).dp)).background(background), Alignment.Center) { Icon(icon, size / 2, content) }
    Spacer(Modifier.height(20.dp))
}

// ── Signing in ──

@Composable
private fun SignIn(client: MailClient, address: String, note: String?, sample: Boolean, onAddress: (String) -> Unit, onBack: () -> Unit, onForgot: () -> Unit, onSignUp: () -> Unit) {
    val work = rememberWork()
    var password by remember { mutableStateOf("") }
    var keep by remember { mutableStateOf(true) }
    var next by remember { mutableStateOf(SignInStep.Done) }
    fun handle(step: SignInStep) { next = step; if (step == SignInStep.Unsupported) work.problem = "This account needs a sign-in step the app doesn’t support yet. Please use the web." }
    fun signIn() = work.run { Entering.useBiometrics = keep && client.biometry != Biometry.None; Entering.recoverOlder = false; handle(client.signIn(Rules.username(address), password)) }

    when (next) {
        SignInStep.NewPassword -> return NewPassword(work, { next = SignInStep.Done }) { work.run { handle(client.answer(it, true)) } }
        SignInStep.Totp -> return CodePage("Two-step code", "Enter the 6-digit code from your authenticator app.", work, { next = SignInStep.Done }) { work.run { handle(client.answer(it, false)) } }
        SignInStep.ConfirmSignUp -> return CodePage("Check your email", "Finish creating your account with the 6-digit code we sent to your backup email.", work, { next = SignInStep.Done }, onResend = { client.resendCode(Rules.username(address)) }) { code ->
            work.run { client.confirmSignUp(Rules.username(address), code); handle(client.signIn(Rules.username(address), password)) }
        }
        SignInStep.ResetPassword -> LaunchedEffect(Unit) { next = SignInStep.Done; onForgot() }
        else -> Unit
    }
    Page(onBack, bottom = {
        Button("Sign in", busy = work.busy, enabled = address.isNotBlank() && password.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { signIn() }
        Button("Forgot password?", Look.Plain, enabled = !work.busy, modifier = Modifier.fillMaxWidth(), onClick = onForgot)
    }) {
        Heading("Sign in")
        Lead(note ?: "Use your @mactidar.com address, or your address on your company’s domain.")
        Column(Modifier.padding(top = 24.dp), Arrangement.spacedBy(16.dp)) {
            Field(address, onAddress, "Mac Tidar Mail address", keyboard = KeyboardType.Email, enabled = !work.busy)
            Field(password, { password = it; work.problem = null }, "Password", secret = true, last = true, enabled = !work.busy, problem = work.problem, onDone = { signIn() })
        }
        if (client.biometry != Biometry.None) Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Keep me signed in", 15.5, 21, 500); Text("Unlock with ${unlockName(client)} next time", 13.5, 19, color = colors.muted) }
            Toggle(keep, "Keep me signed in") { keep = it }
        }
        if (sample) Note("info", "Sample mailbox", "Address: ${SampleServer.ADDRESS}\nPassword: ${SampleServer.PASSWORD}\nAny code: ${SampleServer.CODE}", Modifier.padding(top = 20.dp))
    }
}

@Composable
private fun NewPassword(work: Work, onBack: () -> Unit, onDone: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    Page(onBack, bottom = { Button("Continue", busy = work.busy, enabled = Rules.password(password).ok, modifier = Modifier.fillMaxWidth()) { onDone(password) } }) {
        Heading("Choose your password")
        Lead("You signed in with a temporary one. Your new password also locks your mailbox key, so Mac Tidar never sees your mail.")
        Spacer(Modifier.height(24.dp))
        Field(password, { password = it }, "New password", secret = true, last = true, hint = Rules.PASSWORD_HELP, problem = work.problem)
    }
}

/** Six boxes that are really one text field, so pasting and autofill work. */
@Composable
internal fun CodeBoxes(code: String, onChange: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(250); runCatching { focus.requestFocus() } }
    BasicTextField(code, { onChange(it.filter(Char::isDigit).take(6)) }, Modifier.focusRequester(focus).semantics { contentDescription = "6-digit code" }, textStyle = style(1, 1, color = Color.Transparent), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)) { inner ->
        Box {
            Box(Modifier.size(1.dp)) { inner() }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                repeat(6) { i ->
                    val shape = RoundedCornerShape(14.dp)
                    Box(Modifier.weight(1f).height(62.dp).clip(shape).background(colors.card).border(if (i == code.length) 1.5.dp else 1.dp, if (i == code.length) colors.primary else colors.faint, shape), Alignment.Center) {
                        Text(code.getOrNull(i)?.toString() ?: "", 26, 32, 600, heading = true)
                    }
                }
            }
        }
    }
}

@Composable
internal fun CodePage(title: String, text: String, work: Work, onBack: () -> Unit, step: Int? = null, onResend: (suspend () -> Unit)? = null, onCode: (String) -> Unit) {
    var code by remember { mutableStateOf("") }
    var wait by remember { mutableIntStateOf(0) }
    val resend = rememberWork()
    LaunchedEffect(wait) { if (wait > 0) { delay(1000); wait-- } }
    Page(onBack, step, bottom = { Button("Verify", busy = work.busy, enabled = code.length == 6, modifier = Modifier.fillMaxWidth()) { onCode(code) } }) {
        Heading(title)
        Lead(text)
        Spacer(Modifier.height(24.dp))
        CodeBoxes(code) { if (it != code) { code = it; work.problem = null; if (it.length == 6) onCode(it) } }
        Spacer(Modifier.height(8.dp))
        Problem(work.problem ?: resend.problem)
        if (onResend != null) Button(if (wait > 0) "New code sent. Try again in ${wait}s" else "Send a new code", Look.Plain, enabled = wait == 0 && !resend.busy, size = 15, modifier = Modifier.offset(x = (-16).dp)) { resend.run { onResend(); wait = 30 } }
    }
}

@Composable
private fun Forgot(client: MailClient, address: String, onAddress: (String) -> Unit, onBack: () -> Unit, onSent: () -> Unit) {
    val work = rememberWork()
    fun send() = work.run { client.startReset(Rules.username(address)); onSent() }
    Page(onBack, bottom = { Button("Send code", busy = work.busy, enabled = address.isNotBlank(), modifier = Modifier.fillMaxWidth()) { send() } }) {
        Heading("Reset your password")
        Lead("Enter your Mac Tidar Mail address. We’ll send a code to its backup email.")
        Spacer(Modifier.height(24.dp))
        Field(address, onAddress, "Mac Tidar Mail address", keyboard = KeyboardType.Email, last = true, problem = work.problem, onDone = { send() })
    }
}

@Composable
private fun Reset(client: MailClient, address: String, onBack: () -> Unit, onDone: () -> Unit) {
    val work = rememberWork()
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Page(onBack, bottom = {
        Button("Reset password", busy = work.busy, enabled = code.length == 6 && Rules.password(password).ok, modifier = Modifier.fillMaxWidth()) {
            work.run {
                val user = Rules.username(address)
                client.finishReset(user, code, password)
                Entering.useBiometrics = false; Entering.recoverOlder = true
                // Opens with a new key when the old one can't be unlocked; the next screen explains older mail.
                client.signIn(user, password)
            }
        }
    }) {
        Heading("Choose a new password")
        Lead("Enter the 6-digit code we sent to your backup email.")
        Column(Modifier.padding(top = 24.dp, bottom = 20.dp), Arrangement.spacedBy(16.dp)) {
            Field(code, { code = it.filter(Char::isDigit).take(6) }, "Code", keyboard = KeyboardType.Number, problem = work.problem, trailing = {
                Box(Modifier.heightIn(min = 44.dp).tap { work.run { client.startReset(Rules.username(address)) } }.padding(horizontal = 14.dp), Alignment.Center) { Text("Resend", 15, 20, 600, colors.primary, heading = true) }
            })
            Field(password, { password = it }, "New password", secret = true, last = true, hint = Rules.PASSWORD_HELP)
        }
        Note("history", "Your mail isn’t lost", "New mail works straight away. You can recover older mail next.")
    }
}

@Composable
internal fun ChooseMailbox(client: MailClient, boxes: List<ServerMailbox>) {
    val work = rememberWork()
    Page(bottom = { Button("Sign out", Look.Plain, busy = work.busy, modifier = Modifier.fillMaxWidth()) { work.run { client.signOut() } } }) {
        Heading("Choose a mailbox")
        Lead("You can use more than one address.")
        Spacer(Modifier.height(24.dp))
        boxes.forEach { box ->
            val shape = RoundedCornerShape(18.dp)
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(shape).background(colors.card).border(1.dp, colors.line, shape).tap(enabled = !work.busy) { work.run { client.choose(box) } }.padding(14.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Avatar(box.displayName, box.address)
                Column(Modifier.weight(1f)) { Text(box.brand?.name ?: box.displayName, 16, 22, 600, heading = true); Hint(box.address) }
                Icon("chevron_right", 22)
            }
        }
        Problem(work.problem)
    }
}

/** After a reset or a change made elsewhere: the previous password opens everything, or a new key starts fresh. */
@Composable
internal fun PasswordChanged(client: MailClient, address: String) {
    val work = rememberWork()
    var previous by remember { mutableStateOf("") }
    var sure by remember { mutableStateOf(false) }
    if (Entering.recoverOlder) return ResetDone(client, work)
    Box {
        Page({ work.run { client.signOut() } }, bottom = { Button("Unlock my mail", busy = work.busy, enabled = previous.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { work.run { client.openWithPrevious(previous) } } }) {
            Heading("Your password changed")
            Lead("Your mail is still locked with your previous one. Enter it to open everything.")
            Spacer(Modifier.height(24.dp))
            Field(previous, { previous = it; work.problem = null }, "Previous password", secret = true, last = true, problem = work.problem)
            Spacer(Modifier.height(20.dp))
            Note(null, "Don’t remember it?", "Start with a new key. New mail works straight away, and older mail stays locked until you recover it.", action = "Start with a new key") { sure = true }
        }
        Ask(sure, "Start with a new key?", "New mail will open as usual. Mail you already have in $address stays locked until you use your recovery file, your recovery code or your previous password.", "Start with a new key", busy = work.busy, onClose = { sure = false }) {
            sure = false; work.run { client.openWithNewKey() }
        }
    }
}

@Composable
private fun ResetDone(client: MailClient, work: Work) {
    val tone = colors.tones.getValue("engineering")
    Page(bottom = {
        Button("Recover older mail", busy = work.busy, modifier = Modifier.fillMaxWidth()) { work.run { client.openWithNewKey() } }
        Button("Go to inbox", Look.Plain, enabled = !work.busy, modifier = Modifier.fillMaxWidth()) { Entering.recoverOlder = false; work.run { client.openWithNewKey() } }
    }) {
        Badge("check", tone.background, tone.text)
        Heading("Password changed")
        Lead("You can send and receive mail now. Mail from before the reset is still locked.")
        Spacer(Modifier.height(20.dp))
        Note("key", "Have your recovery file?", "Use it to open your older mail in a minute or so.")
        Problem(work.problem)
    }
}

// ── Creating an account ──

@Composable
private fun SignUp(client: MailClient, onLeave: () -> Unit) {
    var step by remember { mutableIntStateOf(1) }
    val work = rememberWork()
    var name by remember { mutableStateOf("") }
    var first by remember { mutableStateOf("") }; var middle by remember { mutableStateOf("") }; var last by remember { mutableStateOf("") }
    var born by remember { mutableStateOf<LocalDate?>(null) }
    var country by remember { mutableStateOf<Country?>(null) }
    var phone by remember { mutableStateOf("") }
    var gender by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var backup by remember { mutableStateOf("") }
    var taken by remember { mutableStateOf<String?>(null) }
    var tried by remember { mutableIntStateOf(0) }
    var picking by remember { mutableStateOf("") }
    val address = "$name@${Rules.DOMAIN}"
    fun back() { work.problem = null; tried = 0; if (step > 1) step-- else onLeave() }

    AnimatedContent(step, transitionSpec = { fadeIn() togetherWith fadeOut() }) { at ->
        when (at) {
            1 -> {
                val bad = if (tried == 1 && !Rules.isAddressName(name)) "Use 3 to 30 letters or numbers. Dots, dashes and underscores can go in between." else null
                Page(::back, 1, bottom = { Button("Continue", modifier = Modifier.fillMaxWidth()) { tried = 1; if (Rules.isAddressName(name) && name != taken && first.isNotBlank() && last.isNotBlank()) { tried = 0; step = 2 } } }) {
                    Heading("Pick your address")
                    Lead("This is how you sign in, and it can’t be changed later.")
                    Column(Modifier.padding(top = 24.dp), Arrangement.spacedBy(14.dp)) {
                        Field(name, { name = it.lowercase().trim(); tried = 0 }, "Your new address", suffix = "@${Rules.DOMAIN}", keyboard = KeyboardType.Email,
                            hint = "3 to 30 letters or numbers. Dots, dashes and underscores can go in between.", problem = if (name.isNotEmpty() && name == taken) "That address is taken. Try one of these." else bad)
                        if (name.isNotEmpty() && name == taken) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ideas(first, last, name).forEach { s -> Box(Modifier.heightIn(min = 44.dp).clip(PillShape).background(colors.low).tap { name = s }.padding(horizontal = 16.dp), Alignment.Center) { Text(s, 15, 20, 500) } }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Field(first, { first = it }, "First name", Modifier.weight(1f), caps = true, problem = "Needed".takeIf { tried == 1 && first.isBlank() })
                            Field(last, { last = it }, "Last name", Modifier.weight(1f), caps = true, problem = "Needed".takeIf { tried == 1 && last.isBlank() })
                        }
                        Field(middle, { middle = it }, "Middle name (optional)", caps = true, last = true)
                    }
                }
            }
            2 -> Box {
                val youngest = nowLocal().date.minus(13, DateTimeUnit.YEAR)
                val digits = phone.count(Char::isDigit)
                val phoneOk = digits in 6..15 && (country != null || phone.trim().startsWith("+"))
                Page(::back, 2, bottom = { Button("Continue", modifier = Modifier.fillMaxWidth()) { tried = 2; if (born != null && born!! <= youngest && country != null && phoneOk && gender.isNotEmpty()) { tried = 0; step = 3 } } }) {
                    Heading("About you")
                    Column(Modifier.padding(top = 24.dp), Arrangement.spacedBy(16.dp)) {
                        PickField(born?.let(::longDate).orEmpty(), "Date of birth", "calendar_month", "Choose a date", when { tried != 2 -> null; born == null -> "Choose your date of birth"; born!! > youngest -> "You need to be at least 13"; else -> null }) { picking = "date" }
                        PickField(country?.name.orEmpty(), "Country", "expand_more", "Choose a country", "Choose your country".takeIf { tried == 2 && country == null }) { picking = "country" }
                        Field(phone, { phone = it }, "Phone number", prefix = country?.let { "+${it.dial}" }, keyboard = KeyboardType.Phone, last = true, problem = "Enter your phone number".takeIf { tried == 2 && !phoneOk })
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Gender", 13, 18, 500, colors.muted)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("male" to "Male", "female" to "Female", "rather_not_say" to "Rather not say").forEach { (id, text) ->
                                    val on = gender == id; val shape = RoundedCornerShape(14.dp); val tone = colors.tones.getValue("engineering")
                                    Row(Modifier.heightIn(min = 48.dp).clip(shape).background(if (on) tone.background else colors.card).border(if (on) 2.dp else 1.dp, if (on) colors.primary else colors.faint, shape).tap(role = androidx.compose.ui.semantics.Role.RadioButton) { gender = id }.padding(8.dp, 10.dp, 11.dp, 10.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                                        Icon(if (on) "radio_button_checked" else "radio_button_unchecked", 20, if (on) colors.primary else colors.outline); Text(text, 14.5, 20, color = if (on) tone.text else colors.text)
                                    }
                                }
                            }
                            Problem("Choose one".takeIf { tried == 2 && gender.isEmpty() })
                        }
                    }
                }
                DateSheet(picking == "date", "Date of birth", born ?: LocalDate(1995, 6, 15), 1920..youngest.year, { picking = "" }) { born = it; picking = "" }
                CountrySheet(picking == "country", { picking = "" }) { country = it; picking = "" }
            }
            3 -> {
                val check = Rules.password(password)
                val backupOk = Rules.isEmail(backup.trim()) && !Rules.isMacTidar(backup.trim())
                Page(::back, 3, bottom = {
                    Button("Create account", busy = work.busy, enabled = check.ok && backup.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                        tried = 3
                        if (backupOk) work.run({ e ->
                            if ((e as? AuthError)?.code == "UsernameExistsException") { taken = name; tried = 0; step = 1; null } else words(e)
                        }) {
                            client.signUp(SignUpForm(address, password, backup.trim().lowercase(), first.trim(), middle.trim(), last.trim(), born.toString(), Rules.e164(country!!.dial, phone), gender, country!!.code))
                            tried = 0; step = 4
                        }
                    }
                }) {
                    Heading("Choose a password")
                    Lead("It also locks your mailbox key. Mac Tidar never sees it.")
                    Spacer(Modifier.height(24.dp))
                    Field(password, { password = it }, "Password", secret = true)
                    Row(Modifier.padding(top = 12.dp, bottom = 20.dp)) {
                        Column(Modifier.weight(1.2f), Arrangement.spacedBy(10.dp)) { Need(check.length, "8 or more characters"); Need(check.cases, "Upper and lower case") }
                        Column(Modifier.weight(1f), Arrangement.spacedBy(10.dp)) { Need(check.number, "A number"); Need(check.symbol, "A symbol") }
                    }
                    Field(backup, { backup = it; tried = 0 }, "Backup email", keyboard = KeyboardType.Email, last = true, hint = "An email outside Mac Tidar. We only use it to send sign-up and password reset codes.", problem = "Enter an email address outside Mac Tidar.".takeIf { tried == 3 && !backupOk })
                    Problem(work.problem)
                }
            }
            else -> CodePage("Check your email", "We sent a 6-digit code to ${backup.trim()}. It can take a minute to arrive.", work, { work.problem = null; step = 3 }, 4, onResend = { client.resendCode(address) }) { code ->
                work.run { client.confirmSignUp(address, code); client.signInAfterSignUp(address) }
            }
        }
    }
}

private fun ideas(first: String, last: String, name: String): List<String> {
    fun clean(s: String) = s.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }
    val f = clean(first); val l = clean(last)
    return listOf("$f.$l", "${f.take(1)}$l", "$f-${l.take(1)}", "$name${nowLocal().year % 100}").filter { Rules.isAddressName(it) && it != name }.distinct().take(3)
}

@Composable
private fun Need(ok: Boolean, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(if (ok) "check_circle" else "radio_button_unchecked", 18, if (ok) colors.primary else colors.muted, if (ok) "Done" else "Still needed")
    Text(text, 14, 19, color = if (ok) colors.successText else colors.muted)
}

// ── First time ──

@Composable
internal fun RecoveryCode(code: String) = Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(colors.low).padding(18.dp, 16.dp, 6.dp, 4.dp)) {
    val s = style(15, 20, spacing = .04).copy(fontFamily = fonts.code)
    Column(Modifier.semantics(mergeDescendants = true) { contentDescription = "Recovery code: " + code.toList().joinToString(" ") }, Arrangement.spacedBy(10.dp)) {
        code.split('-').chunked(4).forEach { row -> Row { repeat(4) { i -> Text(androidx.compose.ui.text.AnnotatedString(row.getOrNull(i) ?: ""), s, 1, Modifier.weight(1f)) } } }
    }
    var copied by remember { mutableStateOf(false) }
    Button(if (copied) "Copied" else "Copy code", Look.Plain, if (copied) "check" else "content_copy", height = 44, size = 15, modifier = Modifier.align(Alignment.End)) { device.copy(code, secret = true); copied = true }
}

@Composable
internal fun SaveRecovery(client: MailClient, stage: Stage.SaveRecovery) {
    val work = rememberWork()
    var saved by remember { mutableStateOf(false) }
    val yellow = colors.tones.getValue("invoices")
    Page(bottom = { Button("Open my mailbox", busy = work.busy, enabled = saved, modifier = Modifier.fillMaxWidth()) { work.run { client.setPreferences { it.copy(recoverySavedAt = nowLocal().date.toString()) }; Entering.useBiometrics = false; client.recoverySaved() } } }) {
        Badge("key", yellow.background, yellow.text, 56)
        Heading("Save your recovery file")
        Lead("It’s the only way to open old mail if you forget your password and lose every signed-in device. We can’t recover it for you.")
        Spacer(Modifier.height(20.dp))
        RecoveryCode(stage.code)
        Spacer(Modifier.height(12.dp))
        SaveRecoveryButton(stage.address, stage.file) { saved = true }
        SavedBox(saved) { saved = it }
        Problem(work.problem)
    }
}

@Composable
internal fun SaveRecoveryButton(address: String, file: String, onSaved: () -> Unit) =
    Button(if (device.iphone) "Save to Files" else "Save the file", Look.Outline, "download", modifier = Modifier.fillMaxWidth()) {
        device.save(PickedFile("Mac Tidar recovery - $address.txt", "text/plain", file.encodeToByteArray())) { if (it) onSaved() }
    }

@Composable
internal fun SavedBox(on: Boolean, onChange: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().padding(top = 8.dp).tap(role = androidx.compose.ui.semantics.Role.Checkbox) { onChange(!on) }.padding(vertical = 10.dp), Arrangement.spacedBy(12.dp)) {
    Icon(if (on) "check_box" else "check_box_outline_blank", 24, if (on) colors.primary else colors.outline, if (on) "Ticked" else "Not ticked")
    Text("I’ve saved it somewhere safe, not in this mailbox.", 15, 22)
}

@Composable
internal fun SetBiometrics(client: MailClient, onDone: () -> Unit) {
    val work = rememberWork()
    val name = unlockName(client); val tone = colors.tones.getValue("engineering")
    Page(bottom = {
        Button("Turn on ${name.removePrefix("your ")}", busy = work.busy, modifier = Modifier.fillMaxWidth()) { work.run { if (client.setBiometrics(true)) onDone() else work.problem = "That didn’t work. You can turn it on later in Settings." } }
        Button("Not now", Look.Plain, enabled = !work.busy, modifier = Modifier.fillMaxWidth(), onClick = onDone)
    }) {
        Badge(unlockIcon(client), tone.background, tone.text)
        Heading("Unlock with $name")
        Lead("Your mailbox locks after 15 minutes. ${if (name.startsWith("your")) "Your fingerprint" else name} opens it again without your password.")
        Spacer(Modifier.height(20.dp))
        Note("lock", text = if (name == "Face ID") "Your face never leaves this phone. Mac Tidar can’t see it." else "Your fingerprint never leaves this phone. Mac Tidar can’t see it.")
        Problem(work.problem)
    }
}

@Composable
internal fun PickTheme(client: MailClient, chosen: String, onDone: () -> Unit) = Page(bottom = { Button("Continue", modifier = Modifier.fillMaxWidth(), onClick = onDone) }) {
    Heading("Pick your look")
    Lead("You can change it any time in Settings.")
    Column(Modifier.padding(top = 24.dp), Arrangement.spacedBy(9.dp)) {
        palettes.forEach { p ->
            val on = p.id == chosen; val shape = RoundedCornerShape(18.dp)
            Row(Modifier.fillMaxWidth().heightIn(min = 66.dp).clip(shape).background(colors.card).border(if (on) 2.dp else 1.dp, if (on) colors.primary else colors.line, shape).tap(role = androidx.compose.ui.semantics.Role.RadioButton) { client.setPreferences { it.copy(theme = p.id) } }.padding(start = 10.dp, end = 18.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Box(Modifier.size(70.dp, 46.dp).clip(RoundedCornerShape(12.dp)).background(p.sb).border(1.dp, colors.line, RoundedCornerShape(12.dp))) {
                    Box(Modifier.padding(top = 15.dp).fillMaxSize().background(p.surface, RoundedCornerShape(topStart = 7.dp, topEnd = 7.dp)))
                    Box(Modifier.offset(8.dp, 23.dp).size(14.dp).background(p.primary, CircleShape))
                    Box(Modifier.align(Alignment.BottomEnd).offset((-7).dp, (-7).dp).size(22.dp, 12.dp).background(p.sbCta, RoundedCornerShape(5.dp)))
                }
                Text(p.name, 16, 22, if (on) 600 else 500, modifier = Modifier.weight(1f))
                Radio(on)
            }
        }
    }
}

@Composable
private fun DarkPage(center: Boolean, bottom: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val light = colors.lightBar
    StatusBar(darkIcons = light)
    Column(Modifier.fillMaxSize().background(colors.sb).windowInsetsPadding(WindowInsets.statusBars)) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).readable().padding(28.dp, 24.dp, 28.dp, 0.dp), Arrangement.Center, if (center) Alignment.CenterHorizontally else Alignment.Start, content)
        Column(Modifier.fillMaxWidth().windowInsetsPadding(sideInsets).readable().padding(24.dp, 12.dp), Arrangement.spacedBy(8.dp), content = bottom)
    }
}

@Composable
internal fun AllSet(name: String, address: String, onDone: () -> Unit) = DarkPage(false, bottom = { Button("Open my inbox", Look.Mint, height = 56, modifier = Modifier.fillMaxWidth(), onClick = onDone) }) {
    Box(Modifier.size(76.dp).background(colors.sbCta, CircleShape), Alignment.Center) { Icon("check", 42, colors.sbCtaText) }
    Text("You’re all set, ${name.substringBefore(' ')}", 36, 40, 600, colors.sbStrong, heading = true, spacing = -.034, modifier = Modifier.padding(top = 28.dp).semantics { heading() })
    Text("Your address is ready to give out.", 16.5, 25, color = colors.sbText, modifier = Modifier.padding(top = 12.dp, bottom = 28.dp))
    var copied by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().background(colors.sbTrack, RoundedCornerShape(18.dp)).padding(18.dp, 6.dp, 6.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(address, 16.5, 24, 500, colors.sbStrong, modifier = Modifier.weight(1f))
        IconButton(if (copied) "check" else "content_copy", if (copied) "Copied" else "Copy your address", colors.sbCta) { device.copy(address); copied = true }
    }
}

@Composable
internal fun LockedScreen(core: MailCore, client: MailClient, stage: Stage.Locked) {
    val work = rememberWork()
    val sample = core.sample != null
    var typing by remember { mutableStateOf(!stage.biometric) }
    // Nobody knows the made-up mailbox's password, so it's filled in.
    var password by remember { mutableStateOf(if (sample) SampleServer.PASSWORD else "") }
    var menu by remember { mutableStateOf(false) }
    fun biometrics() = work.run { if (!client.unlockWithBiometrics()) typing = true }
    fun open() = work.run { client.unlock(password) }
    LaunchedEffect(Unit) { if (stage.biometric) { delay(350); biometrics() } }
    val name = unlockName(client)
    val field = if (colors.dark) colors else palettes[0]
    // With the keyboard up there's only room for what matters: whose mailbox this is.
    val tight = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    Box {
        DarkPage(true, bottom = {
            if (typing) {
                CompositionPalette(field) {
                    Box(Modifier.background(field.surface, RoundedCornerShape(22.dp)).padding(16.dp)) {
                        Field(password, { password = it; work.problem = null }, "Password", secret = true, last = true, problem = work.problem, enabled = !work.busy, onDone = { open() })
                    }
                }
                Button("Unlock", Look.Mint, height = 56, busy = work.busy, enabled = password.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { open() }
                if (stage.biometric) Button("Use $name", Look.OnDark, enabled = !work.busy, modifier = Modifier.fillMaxWidth()) { typing = false; biometrics() }
                else Button("Forgot password?", Look.OnDark, enabled = !work.busy, modifier = Modifier.fillMaxWidth()) { menu = true }
            } else {
                Button("Unlock with $name", Look.Mint, unlockIcon(client), height = 56, busy = work.busy, modifier = Modifier.fillMaxWidth()) { biometrics() }
                Button("Use password instead", Look.OnDark, modifier = Modifier.fillMaxWidth()) { typing = true }
            }
        }) {
            Image(painterResource(Res.drawable.mark), null, Modifier.size(94.dp, 64.dp))
            Text("Mailbox locked", 29, 35, 600, colors.sbStrong, heading = true, spacing = -.028, modifier = Modifier.padding(top = if (tight) 14.dp else 34.dp).semantics { heading() })
            if (!tight) Text("Your mail stays encrypted on this phone until you unlock it.", 16, 24, color = colors.sbText, align = TextAlign.Center, modifier = Modifier.padding(top = 10.dp))
            Row(Modifier.padding(top = if (tight) 14.dp else 28.dp).heightIn(min = 52.dp).clip(RoundedCornerShape(26.dp)).background(colors.sbTrack).tap("Account options") { menu = true }.padding(8.dp, 6.dp, 14.dp, 6.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).background(colors.sbBadge, CircleShape), Alignment.Center) { Text(initials(stage.displayName), 13, 16, 600, colors.sbBadgeText, heading = true) }
                Text(stage.address, 15.5, 21, color = colors.sbStrong, lines = 1, modifier = Modifier.weight(1f, false))
                Icon("expand_more", 20, colors.sbStrong)
            }
            Spacer(Modifier.height(12.dp))
        }
        Ask(menu, "Sign out on this phone?", "Do this to use another address or to reset a forgotten password. Mail saved here is removed. It stays safe in your account.", "Sign out", "Keep me here", busy = work.busy, onClose = { menu = false }) { work.run { if (sample) core.closeSample() else client.signOut() } }
    }
}
