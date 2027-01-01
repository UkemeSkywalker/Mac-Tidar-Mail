package com.mactidar.mail.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle

/** A file the person picked. It is read into memory, never copied into the app's storage. */
class PickedFile(val name: String, val type: String, val bytes: ByteArray)

/** What the screens need from the phone. */
interface Device {
    /** "Face ID", "your fingerprint": what the person knows it as is decided by the screens; this only says which phone it is. */
    val iphone: Boolean
    /** Secret text is hidden from clipboard previews and other devices, and cleared after a few minutes where the phone allows it. */
    fun copy(text: String, secret: Boolean = false)
    fun paste(): String?
    fun openLink(url: String)
    /** The person chooses where it goes; nothing is kept by the app. */
    fun save(file: PickedFile, done: (Boolean) -> Unit)
    fun pick(many: Boolean, done: (List<PickedFile>) -> Unit)
    /** Shows a plain cover instead of mail in the app switcher. */
    fun hideInSwitcher(on: Boolean)
    fun hideKeyboard()
}

internal lateinit var device: Device
internal fun hideKeyboard() = device.hideKeyboard()

/** Android's back button or gesture; a swipe from the left edge on iPhone. */
@Composable
internal expect fun BackGesture(onBack: () -> Unit)

@Composable
internal expect fun StatusBar(darkIcons: Boolean)

/** Cleaned HTML in a web view with JavaScript off. Only https images load, and only when [images] is on. */
@Composable
internal expect fun HtmlView(html: String, images: Boolean, onLink: (String) -> Unit, modifier: Modifier)

/** Shows a PDF from memory. */
@Composable
internal expect fun PdfView(bytes: ByteArray, modifier: Modifier, onPages: (Int) -> Unit)

/** Several lines of text. On iPhone this is Apple's own editor, so autocorrect, selection and dictation behave as people expect. */
@Composable
internal expect fun TextArea(value: String, onChange: (String) -> Unit, label: String, style: TextStyle, cursor: Color, focus: Boolean, background: Color, modifier: Modifier)
