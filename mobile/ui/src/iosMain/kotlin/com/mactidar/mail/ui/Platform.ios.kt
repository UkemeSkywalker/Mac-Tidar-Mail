@file:OptIn(ExperimentalForeignApi::class)

package com.mactidar.mail.ui

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.window.ComposeUIViewController
import com.mactidar.mail.core.DatabaseFiles
import com.mactidar.mail.core.KeychainStore
import com.mactidar.mail.core.NativeAuth
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.delay
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.writeToFile
import platform.PDFKit.PDFDocument
import platform.UIKit.*
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.UniformTypeIdentifiers.UTTypeUTF8PlainText
import platform.WebKit.WKContentRuleListStore
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKNavigationTypeLinkActivated
import platform.WebKit.WKNavigationTypeOther
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebsiteDataStore
import platform.darwin.NSObject
import platform.posix.memcpy

private fun ByteArray.data(): NSData = if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }
private fun NSData.toBytes(): ByteArray = ByteArray(length.toInt()).also { out -> if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), this.bytes, this.length) } }

private val handlers = mutableListOf<() -> Unit>()

@Composable
internal actual fun BackGesture(onBack: () -> Unit) {
    val latest by rememberUpdatedState(onBack)
    DisposableEffect(Unit) { val h = { latest() }; handlers += h; onDispose { handlers -= h } }
}

private var statusBar: (Boolean) -> Unit = {}

@Composable
internal actual fun StatusBar(darkIcons: Boolean) { SideEffect { statusBar(darkIcons) } }

private class IosDevice : Device {
    override val iphone = true
    private var holding: Any? = null // UIKit keeps delegates weakly
    private fun top(): UIViewController? {
        var c = UIApplication.sharedApplication.connectedScenes.firstNotNullOfOrNull { s -> (s as? UIWindowScene)?.windows?.firstOrNull { (it as UIWindow).isKeyWindow() } as? UIWindow }?.rootViewController
        while (c?.presentedViewController != null) c = c.presentedViewController
        return c
    }

    override fun copy(text: String, secret: Boolean) {
        if (!secret) { UIPasteboard.generalPasteboard.string = text; return }
        UIPasteboard.generalPasteboard.setItems(listOf(mapOf<Any?, Any?>(UTTypeUTF8PlainText.identifier to text)), mapOf<Any?, Any?>(UIPasteboardOptionLocalOnly to true, UIPasteboardOptionExpirationDate to NSDate.dateWithTimeIntervalSinceNow(300.0)))
    }
    override fun paste() = UIPasteboard.generalPasteboard.string
    override fun openLink(url: String) {
        val u = NSURL.URLWithString(url) ?: return
        if (u.scheme?.lowercase() in setOf("https", "http", "mailto")) UIApplication.sharedApplication.openURL(u, emptyMap<Any?, Any>(), null)
    }

    /** iOS only shares files, so the copy sits in the app's temporary folder until the sheet closes, then it's deleted. */
    override fun save(file: PickedFile, done: (Boolean) -> Unit) {
        val folder = NSTemporaryDirectory() + NSUUID().UUIDString
        val files = NSFileManager.defaultManager
        files.createDirectoryAtPath(folder, true, mapOf<Any?, Any?>(platform.Foundation.NSFileProtectionKey to platform.Foundation.NSFileProtectionComplete), null)
        val path = folder + "/" + file.name.replace(Regex("[/:\\\\]"), "-").trimStart('.').take(120).ifEmpty { "file" }
        file.bytes.data().writeToFile(path, true)
        val sheet = UIActivityViewController(listOf(NSURL.fileURLWithPath(path)), null)
        sheet.completionWithItemsHandler = { _, completed, _, _ -> files.removeItemAtPath(folder, null); done(completed) }
        top()?.presentViewController(sheet, true, null)
    }

    override fun pick(many: Boolean, done: (List<PickedFile>) -> Unit) {
        val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeItem), asCopy = true)
        picker.allowsMultipleSelection = many
        val delegate = object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                holding = null
                done(didPickDocumentsAtURLs.mapNotNull { it as? NSURL }.mapNotNull { u ->
                    val bytes = NSData.dataWithContentsOfURL(u)?.toBytes()
                    // "asCopy" leaves a copy in the app's inbox; it has been read, so it goes.
                    NSFileManager.defaultManager.removeItemAtURL(u, null)
                    val name = u.lastPathComponent ?: "file"
                    bytes?.let { PickedFile(name, UTType.typeWithFilenameExtension(name.substringAfterLast('.', ""))?.preferredMIMEType ?: "application/octet-stream", it) }
                })
            }
            override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) { holding = null }
        }
        holding = delegate
        picker.delegate = delegate
        top()?.presentViewController(picker, true, null)
    }

    var covered = true
    override fun hideInSwitcher(on: Boolean) { covered = on }
    override fun hideKeyboard() { UIApplication.sharedApplication.sendAction(platform.objc.sel_registerName("resignFirstResponder"), null, null, null) }
}

private fun Color.ui() = UIColor(red = red.toDouble(), green = green.toDouble(), blue = blue.toDouble(), alpha = alpha.toDouble())

private class Links(val onLink: (String) -> Unit, val onReady: (WKWebView) -> Unit) : NSObject(), WKNavigationDelegateProtocol {
    override fun webView(webView: WKWebView, decidePolicyForNavigationAction: WKNavigationAction, decisionHandler: (WKNavigationActionPolicy) -> Unit) {
        val url = decidePolicyForNavigationAction.request.URL?.absoluteString.orEmpty()
        // The message itself is the only page this view may ever load.
        if (decidePolicyForNavigationAction.navigationType == WKNavigationTypeOther && url == "about:blank") return decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyAllow)
        decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
        if (decidePolicyForNavigationAction.navigationType == WKNavigationTypeLinkActivated) onLink(url)
    }
    override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) = onReady(webView)
}

@Composable
internal actual fun HtmlView(html: String, images: Boolean, onLink: (String) -> Unit, modifier: Modifier) {
    var tall by remember { mutableStateOf(60.0) }
    var view by remember { mutableStateOf<WKWebView?>(null) }
    var ready by remember { mutableStateOf(0) }
    val link by rememberUpdatedState(onLink)
    val back = colors.surface.ui()
    val delegate = remember { Links({ link(it) }) { ready++ } }
    // Pictures and fonts settle after loading, so the height is read a few times.
    LaunchedEffect(ready, html) { repeat(12) { view?.scrollView?.contentSize?.useContents { if (height > 0) tall = height }; delay(if (it < 6) 80 else 500) } }
    UIKitView(
        factory = {
            val config = WKWebViewConfiguration()
            config.defaultWebpagePreferences.allowsContentJavaScript = false
            config.websiteDataStore = WKWebsiteDataStore.nonPersistentDataStore()
            config.dataDetectorTypes = 0u
            WKWebView(CGRectZero.readValue(), config).apply {
                opaque = false; backgroundColor = UIColor.clearColor
                scrollView.scrollEnabled = false; scrollView.backgroundColor = UIColor.clearColor
                scrollView.contentInsetAdjustmentBehavior = UIScrollViewContentInsetAdjustmentBehavior.UIScrollViewContentInsetAdjustmentNever
                allowsLinkPreview = false
                navigationDelegate = delegate
                view = this
            }
        },
        modifier = modifier.height(tall.dp),
        update = { it.backgroundColor = back; it.scrollView.backgroundColor = back },
        onRelease = { it.navigationDelegate = null; it.stopLoading() },
        properties = UIKitInteropProperties(interactionMode = UIKitInteropInteractionMode.Cooperative(), isNativeAccessibilityEnabled = true),
    )
    // Everything but https pictures is blocked by a rule too, in case the page's own policy were ever ignored.
    LaunchedEffect(html, view) {
        val web = view ?: return@LaunchedEffect
        val rules = """[{"trigger":{"url-filter":".*"},"action":{"type":"block"}}""" +
            (if (images) """,{"trigger":{"url-filter":"^https://","resource-type":["image"]},"action":{"type":"ignore-previous-rules"}}""" else "") + "]"
        WKContentRuleListStore.defaultStore()?.compileContentRuleListForIdentifier(if (images) "mail-images" else "mail-none", rules) { list, _: NSError? ->
            web.configuration.userContentController.removeAllContentRuleLists()
            // No rule, no page: better an empty message than an unblocked one.
            if (list != null) { web.configuration.userContentController.addContentRuleList(list); web.loadHTMLString(html, null) }
        }
    }
}

@Composable
internal actual fun PdfView(bytes: ByteArray, modifier: Modifier, onPages: (Int) -> Unit) {
    val document = remember(bytes) { PDFDocument(data = bytes.data()) }
    LaunchedEffect(document) { onPages(document.pageCount.toInt()) }
    UIKitView(factory = { platform.PDFKit.PDFView(CGRectZero.readValue()).apply { this.document = document; autoScales = true; backgroundColor = UIColor.clearColor } }, modifier = modifier, properties = UIKitInteropProperties(interactionMode = UIKitInteropInteractionMode.NonCooperative, isNativeAccessibilityEnabled = true))
}

private class Typing(var onChange: (String) -> Unit) : NSObject(), UITextViewDelegateProtocol {
    private var first = true
    override fun textViewDidChange(textView: UITextView) = onChange(textView.text)
    // With nothing written yet, a first tap anywhere starts above the signature.
    override fun textViewDidChangeSelection(textView: UITextView) {
        if (!first || !textView.isFirstResponder()) return
        first = false
        if (textView.text.startsWith("\n")) textView.beginningOfDocument.let { textView.selectedTextRange = textView.textRangeFromPosition(it, it) }
    }
}

@Composable
internal actual fun TextArea(value: String, onChange: (String) -> Unit, label: String, style: TextStyle, cursor: Color, focus: Boolean, background: Color, modifier: Modifier) {
    val change by rememberUpdatedState(onChange)
    val delegate = remember { Typing { change(it) } }
    val size = style.fontSize.value.toDouble()
    // Native views sit in a hole in the page, so see-through would show white in dark themes.
    val back = background.ui()
    UIKitView(
        factory = {
            UITextView(CGRectZero.readValue(), null).apply {
                backgroundColor = UIColor.clearColor
                textContainerInset = UIEdgeInsetsMake(0.0, 0.0, 0.0, 0.0); textContainer.lineFragmentPadding = 0.0
                font = UIFontMetrics.metricsForTextStyle(UIFontTextStyleBody!!).scaledFontForFont(UIFont.systemFontOfSize(size)); adjustsFontForContentSizeCategory = true
                alwaysBounceVertical = true; keyboardDismissMode = UIScrollViewKeyboardDismissMode.UIScrollViewKeyboardDismissModeInteractive
                accessibilityLabel = label
                text = value; this.delegate = delegate
                if (focus) { becomeFirstResponder(); selectedTextRange = textRangeFromPosition(beginningOfDocument, beginningOfDocument) }
            }
        },
        modifier = modifier,
        update = { it.backgroundColor = back; it.textColor = style.color.ui(); it.tintColor = cursor.ui(); if (it.text != value) it.text = value },
        properties = UIKitInteropProperties(interactionMode = UIKitInteropInteractionMode.NonCooperative, isNativeAccessibilityEnabled = true),
    )
}

/** Called once by the iPhone app. [onStatusBar] gets true for dark icons. */
fun MainViewController(auth: NativeAuth, offerSample: Boolean, onStatusBar: (Boolean) -> Unit): UIViewController {
    statusBar = onStatusBar
    val phone = IosDevice()
    device = phone
    val core = MailCore(DatabaseFiles(), KeychainStore(), "Mac Tidar Mail on iPhone", auth, offerSample)
    watch(core, phone)
    return ComposeUIViewController {
        Box(Modifier.fillMaxSize()) {
            MailRoot(core)
            // The usual swipe from the left edge.
            Box(Modifier.width(16.dp).fillMaxHeight().pointerInput(Unit) {
                var far = 0f
                detectHorizontalDragGestures(onDragStart = { far = 0f }, onDragEnd = { if (far > 60.dp.toPx()) handlers.lastOrNull()?.invoke() }) { _, x -> far += x }
            })
        }
    }
}

private fun watch(core: MailCore, phone: IosDevice) {
    val center = NSNotificationCenter.defaultCenter
    var cover: UIView? = null
    fun window() = UIApplication.sharedApplication.connectedScenes.firstNotNullOfOrNull { s -> (s as? UIWindowScene)?.windows?.firstOrNull() as? UIWindow }
    center.addObserverForName(UIApplicationWillResignActiveNotification, null, null) { _ ->
        val w = window()
        if (phone.covered && cover == null && w != null) cover = UIView(w.bounds).also { it.backgroundColor = palettes[0].sb.ui(); it.autoresizingMask = UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight; w.addSubview(it) }
    }
    center.addObserverForName(UIApplicationDidBecomeActiveNotification, null, null) { _ -> cover?.removeFromSuperview(); cover = null }
    center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, null) { _ -> core.client.wentToBackground() }
    center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, null) { _ -> core.client.cameToForeground() }
}
