package com.mactidar.mail.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mactidar.mail.core.DatabaseFiles
import com.mactidar.mail.core.KeystoreStore
import com.mactidar.mail.core.NativeAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Lives as long as the process, so turning the phone doesn't lock the mailbox. */
class AppGraph(internal val context: Context, auth: NativeAuth, offerSample: Boolean) {
    var activity: FragmentActivity? = null
    val core = MailCore(DatabaseFiles(context), KeystoreStore(context) { activity }, "Mac Tidar Mail on ${Build.MANUFACTURER.replaceFirstChar(Char::uppercase)} ${Build.MODEL}".take(60), auth, offerSample)
}

private class AndroidDevice(private val graph: AppGraph) : Device {
    override val iphone = false
    var openFiles: (Boolean) -> Unit = {}
    var createFile: (String) -> Unit = {}
    var picked: ((List<PickedFile>) -> Unit)? = null
    var saving: Pair<PickedFile, (Boolean) -> Unit>? = null
    private val clipboard get() = graph.context.getSystemService(ClipboardManager::class.java)

    override fun copy(text: String, secret: Boolean) {
        val clip = ClipData.newPlainText("Mac Tidar Mail", text)
        // Android 13 and later hide it from the preview, and clear the clipboard after an hour.
        if (secret) clip.description.extras = PersistableBundle().apply { putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true) }
        clipboard.setPrimaryClip(clip)
    }
    override fun paste() = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(graph.context)?.toString()
    override fun openLink(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme?.lowercase() !in setOf("https", "http", "mailto")) return
        runCatching { graph.activity?.startActivity(Intent(if (uri.scheme == "mailto") Intent.ACTION_SENDTO else Intent.ACTION_VIEW, uri)) }
    }
    override fun save(file: PickedFile, done: (Boolean) -> Unit) { saving = file to done; createFile(file.name) }
    override fun pick(many: Boolean, done: (List<PickedFile>) -> Unit) { picked = done; openFiles(many) }
    override fun hideInSwitcher(on: Boolean) {
        val a = graph.activity ?: return
        if (Build.VERSION.SDK_INT >= 33) a.setRecentsScreenshotEnabled(!on)
        else if (on) a.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else a.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    override fun hideKeyboard() {
        val a = graph.activity ?: return
        a.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(a.window.decorView.windowToken, 0)
    }
}

private const val MOST = 25 * 1024 * 1024

private fun read(context: Context, uri: Uri): PickedFile? = runCatching {
    var name = "file"; var size = 0L
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst()) { name = c.getString(0) ?: name; size = c.getLong(1) } }
    if (size > MOST) return PickedFile(name, "application/octet-stream", ByteArray(MOST))
    PickedFile(name, context.contentResolver.getType(uri) ?: "application/octet-stream", context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
}.getOrNull()

@Composable
fun MailActivityContent(graph: AppGraph, activity: FragmentActivity) {
    val phone = remember { AndroidDevice(graph).also { device = it } }
    val chosen = { uris: List<Uri> -> phone.picked?.invoke(uris.mapNotNull { read(graph.context, it) }); phone.picked = null }
    val many = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { chosen(it) }
    val one = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { chosen(listOfNotNull(it)) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        phone.saving?.let { (file, done) -> done(uri != null && runCatching { graph.context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(file.bytes) } }.isSuccess) }
        phone.saving = null
    }
    SideEffect { phone.openFiles = { if (it) many.launch(arrayOf("*/*")) else one.launch(arrayOf("*/*")) }; phone.createFile = { create.launch(it) } }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val watcher = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) graph.core.client.wentToBackground() else if (e == Lifecycle.Event.ON_START) graph.core.client.cameToForeground() }
        owner.lifecycle.addObserver(watcher); onDispose { owner.lifecycle.removeObserver(watcher) }
    }
    MailRoot(graph.core)
}

@Composable
internal actual fun BackGesture(onBack: () -> Unit) = BackHandler(onBack = onBack)

@Composable
internal actual fun StatusBar(darkIcons: Boolean) {
    val window = LocalActivity.current?.window ?: return
    SideEffect { WindowCompat.getInsetsController(window, window.decorView).run { isAppearanceLightStatusBars = darkIcons; isAppearanceLightNavigationBars = darkIcons } }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal actual fun HtmlView(html: String, images: Boolean, onLink: (String) -> Unit, modifier: Modifier) {
    val link by rememberUpdatedState(onLink)
    AndroidView(
        factory = { c ->
            WebView(c).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                settings.run {
                    javaScriptEnabled = false; allowFileAccess = false; allowContentAccess = false; domStorageEnabled = false; setGeolocationEnabled(false)
                    cacheMode = WebSettings.LOAD_NO_CACHE; mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW; setSupportZoom(false)
                    textZoom = (100 * c.resources.configuration.fontScale).toInt()
                }
                isVerticalScrollBarEnabled = false
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                webViewClient = object : WebViewClient() {
                    // The message itself is the only page this view may ever load.
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean { if (request.hasGesture()) link(request.url.toString()); return true }
                    override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail) = true
                }
            }
        },
        modifier = modifier,
        update = { web ->
            if (web.tag != html) {
                web.tag = html
                web.settings.blockNetworkLoads = !images
                web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
            }
        },
        onRelease = { it.clearCache(true); it.destroy() },
    )
}

/** Android's PDF reader wants a file, so it gets a pretend one that reads straight from memory. */
private fun openPdf(context: Context, bytes: ByteArray): Pair<PdfRenderer, HandlerThread> {
    val thread = HandlerThread("pdf").apply { start() }
    val file = context.getSystemService(StorageManager::class.java).openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, object : ProxyFileDescriptorCallback() {
        override fun onGetSize() = bytes.size.toLong()
        override fun onRead(offset: Long, size: Int, data: ByteArray): Int { val n = minOf(size.toLong(), bytes.size - offset).toInt().coerceAtLeast(0); bytes.copyInto(data, 0, offset.toInt(), offset.toInt() + n); return n }
        override fun onRelease() {}
    }, Handler(thread.looper))
    return PdfRenderer(file) to thread
}

@Composable
internal actual fun PdfView(bytes: ByteArray, modifier: Modifier, onPages: (Int) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var pages by remember { mutableStateOf(emptyList<Bitmap>()) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(bytes) {
        try {
            withContext(Dispatchers.IO) {
                val (pdf, thread) = openPdf(context, bytes)
                try {
                    withContext(Dispatchers.Main) { onPages(pdf.pageCount) }
                    val wide = context.resources.displayMetrics.widthPixels
                    for (i in 0 until minOf(pdf.pageCount, 40)) pdf.openPage(i).use { p ->
                        val b = Bitmap.createBitmap(wide, (wide.toLong() * p.height / p.width).toInt().coerceIn(1, wide * 4), Bitmap.Config.ARGB_8888)
                        b.eraseColor(android.graphics.Color.WHITE)
                        p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        withContext(Dispatchers.Main) { pages = pages + b }
                    }
                } finally { pdf.close(); thread.quitSafely() }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { failed = true }
    }
    if (failed) Text("This PDF can’t be shown. Save a copy to open it in another app.", color = Color.White, modifier = Modifier)
    LazyColumn(modifier, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(pages.size) { i -> Image(pages[i].asImageBitmap(), "Page ${i + 1}", Modifier.fillMaxWidth().aspectRatio(pages[i].width.toFloat() / pages[i].height)) }
    }
}

@Composable
internal actual fun TextArea(value: String, onChange: (String) -> Unit, label: String, style: TextStyle, cursor: Color, focus: Boolean, background: Color, modifier: Modifier) {
    val requester = remember { FocusRequester() }
    // Starts with the cursor at the top, above the signature.
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(0))) }
    var first by remember { mutableStateOf(true) }
    val shown = if (field.text == value) field else TextFieldValue(value, TextRange(value.length))
    LaunchedEffect(Unit) { if (focus) { delay(300); runCatching { requester.requestFocus() } } }
    BasicTextField(shown, {
        // With nothing written yet, a first tap anywhere starts above the signature.
        val below = first && it.text == value && value.startsWith('\n')
        first = false; field = if (below) it.copy(selection = TextRange(0)) else it
        if (it.text != value) onChange(it.text)
    }, modifier.verticalScroll(rememberScrollState()).focusRequester(requester).semantics { contentDescription = label },
        textStyle = style, cursorBrush = SolidColor(cursor), keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences))
}
