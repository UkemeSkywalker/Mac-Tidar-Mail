package com.mactidar.mail.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mactidar.mail.core.Biometry
import com.mactidar.mail.core.Folders
import com.mactidar.mail.core.Mail
import com.mactidar.mail.core.MailClient
import com.mactidar.mail.core.MailStore
import com.mactidar.mail.core.Stage

internal sealed interface Screen {
    data object List : Screen
    data class Thread(val id: String, val folder: String) : Screen
    data class Write(val draft: DraftState) : Screen
    data class File(val mail: Mail, val index: Int) : Screen
    data class Original(val mail: Mail) : Screen
    data object Search : Screen
    data class Setting(val page: SettingPage) : Screen
}

internal enum class SettingPage { Main, Appearance, Swipe, Notifications, Signature, Security, LockAfter, Trusted, Recover, NewRecovery, Password, Devices, Labels, About, Delete }

/** Navigation and shared state for one open mailbox. Kept in memory only, so no mail reaches the system's saved state. */
internal class Home(val core: MailCore, val client: MailClient, val store: MailStore) {
    val path = mutableStateListOf<Screen>(Screen.List)
    var forward by mutableStateOf(true)
    var folder by mutableStateOf(Folders.INBOX)
    var category by mutableStateOf("primary")
    val chosen = mutableStateListOf<String>()
    var toast by mutableStateOf<Toast?>(null)
    private val lists = HashMap<String, LazyListState>()
    fun list(key: String) = lists.getOrPut(key) { LazyListState() }

    fun go(s: Screen) { forward = true; path += s }
    fun back() { forward = false; if (path.size > 1) path.removeAt(path.lastIndex) }
    fun home() { forward = false; while (path.size > 1) path.removeAt(path.lastIndex) }
    fun show(f: String) { chosen.clear(); folder = f; home() }
    fun say(text: String, undo: (() -> Unit)? = null) { toast = Toast(text, undo) }
    fun settings(page: SettingPage) = go(Screen.Setting(page))

    /** After archiving or deleting from an open conversation. */
    fun leaveThread(id: String, rows: kotlin.collections.List<String>) {
        val next = rows.getOrNull(rows.indexOf(id) + 1)
        if (client.preferences.value.afterArchive == "next" && next != null) path[path.lastIndex] = Screen.Thread(next, folder) else back()
    }
}

private enum class Hello { Biometrics, Theme, Ready, Done }

@Composable
internal fun OpenMailbox(core: MailCore, client: MailClient, stage: Stage.Open) {
    val store = stage.store
    val home = remember(store) { Home(core, client, store) }
    val prefs by client.preferences.collectAsState()
    var hello by remember(store) { mutableStateOf(if (!stage.firstTime) Hello.Done else if (client.biometry != Biometry.None) Hello.Biometrics else Hello.Theme) }

    LaunchedEffect(store) { store.notices.collect { home.toast = Toast(it.text, it.undo) } }
    LaunchedEffect(store) {
        if (Entering.useBiometrics && !client.biometricOn) runCatching { client.setBiometrics(true) }
        Entering.useBiometrics = false
        if (Entering.recoverOlder) { Entering.recoverOlder = false; if (client.lockedKeys > 0) home.settings(SettingPage.Recover) }
    }

    when (hello) {
        Hello.Biometrics -> return SetBiometrics(client) { hello = Hello.Theme }
        Hello.Theme -> return PickTheme(client, prefs.theme) { hello = Hello.Ready }
        Hello.Ready -> return AllSet(store.mailbox.displayName, store.address) { hello = Hello.Done }
        Hello.Done -> Unit
    }

    Box(Modifier.fillMaxSize()) {
        AnimatedContent(home.path.last(), contentKey = { it }, transitionSpec = {
            val sheet = (if (home.forward) targetState else initialState) is Screen.Write
            if (sheet) {
                if (home.forward) (slideInVertically(tween(240)) { it / 3 } + fadeIn(tween(200))) togetherWith fadeOut(tween(200))
                else fadeIn(tween(160)) togetherWith (slideOutVertically(tween(200)) { it / 3 } + fadeOut(tween(160)))
            } else {
                val sign = if (home.forward) 1 else -1
                (slideInHorizontally(tween(240)) { sign * it / 4 } + fadeIn(tween(200))) togetherWith (slideOutHorizontally(tween(240)) { -sign * it / 8 } + fadeOut(tween(160)))
            }
        }) { screen ->
            when (screen) {
                Screen.List -> ListScreen(home)
                is Screen.Thread -> ThreadScreen(home, screen)
                is Screen.Write -> WriteScreen(home, screen.draft)
                is Screen.File -> FileScreen(home, screen)
                is Screen.Original -> OriginalScreen(home, screen.mail)
                Screen.Search -> SearchScreen(home)
                is Screen.Setting -> SettingScreen(home, screen.page)
            }
        }
        val top = home.path.last()
        ToastBar(home.toast, lift = when { top == Screen.List && home.chosen.isEmpty() -> 74.dp; top is Screen.Thread -> 70.dp; else -> 0.dp }) { home.toast = null }
    }
}
