package com.mactidar.mail.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

internal enum class Look { Primary, Outline, Soft, Plain, Danger, Mint, OnDark }

internal fun Modifier.tap(label: String? = null, role: Role = Role.Button, enabled: Boolean = true, onClick: () -> Unit) =
    clickable(enabled = enabled, onClickLabel = label, role = role, onClick = onClick)

@Composable
internal fun Button(text: String, look: Look = Look.Primary, icon: String? = null, enabled: Boolean = true, busy: Boolean = false, height: Int = 52, size: Number = 16, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = colors
    val (background, content) = when (look) {
        Look.Primary -> c.primary to c.onBrand
        Look.Outline -> c.card to c.text
        Look.Soft -> c.low to c.text
        Look.Plain -> Color.Transparent to c.primary
        Look.Danger -> c.errorSoft to c.onErrorSoft
        Look.Mint -> c.sbCta to c.sbCtaText
        Look.OnDark -> Color.Transparent to c.sbStrong
    }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.heightIn(min = height.dp).clip(shape).background(background).then(if (look == Look.Outline) Modifier.border(1.dp, c.faint, shape) else Modifier)
            .clickable(source, null, enabled = enabled && !busy, role = Role.Button, onClick = onClick).alpha(if (!enabled) .45f else if (pressed) .7f else 1f)
            .padding(horizontal = 16.dp, vertical = 8.dp).semantics { if (busy) stateDescription = "Working" },
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), content, 2.5.dp)
        else {
            if (icon != null) Icon(icon, 20, content)
            Text(text, size, 22, 600, content, heading = true, align = TextAlign.Center)
        }
    }
}

@Composable
internal fun IconButton(icon: String, label: String, color: Color = colors.muted, size: Number = 23, box: Int = 44, background: Color = Color.Transparent, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) =
    Box(modifier.size(box.dp).clip(CircleShape).background(background).tap(enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else .4f).semantics { contentDescription = label }, Alignment.Center) { Icon(icon, size, color) }

@Composable
internal fun Heading(text: String, modifier: Modifier = Modifier, color: Color = colors.text, align: TextAlign = TextAlign.Unspecified) =
    Text(text, 29, 35, 600, color, heading = true, spacing = -.028, align = align, modifier = modifier.semantics { heading() })

@Composable
internal fun Lead(text: String, modifier: Modifier = Modifier) = Text(text, 16, 24, color = colors.muted, modifier = modifier.padding(top = 10.dp))

@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier) = Text(text, 13, 18, color = colors.muted, modifier = modifier)

@Composable
internal fun Problem(text: String?, modifier: Modifier = Modifier) {
    if (text != null) Row(modifier.padding(top = 2.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(6.dp)) {
        Icon("error", 18, colors.error)
        Text(text, 14, 19, color = colors.error)
    }
}

/** A labelled text box, 52 high like the designs. */
@Composable
internal fun Field(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, hint: String? = null, problem: String? = null, secret: Boolean = false,
    prefix: String? = null, suffix: String? = null, placeholder: String = "", keyboard: KeyboardType = KeyboardType.Text, caps: Boolean = false, last: Boolean = false,
    enabled: Boolean = true, focus: FocusRequester? = null, trailing: @Composable (() -> Unit)? = null, onDone: () -> Unit = {},
) {
    val c = colors
    var focused by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    Column(modifier, Arrangement.spacedBy(6.dp)) {
        Text(label, 13, 18, 500, c.muted)
        BasicTextField(
            value, { onChange(it.replace("\n", "")) }, Modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier).onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = label; if (problem != null) error(problem) },
            enabled = enabled, textStyle = style(16, 22), singleLine = true, cursorBrush = SolidColor(c.primary),
            visualTransformation = if (secret && !shown) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                capitalization = if (caps) KeyboardCapitalization.Words else KeyboardCapitalization.None, autoCorrectEnabled = false,
                keyboardType = if (secret) KeyboardType.Password else keyboard, imeAction = if (last) ImeAction.Go else ImeAction.Next,
            ),
            keyboardActions = KeyboardActions(onGo = { onDone() }, onNext = { focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Down) }),
        ) { inner ->
            val shape = RoundedCornerShape(14.dp)
            Row(
                Modifier.heightIn(min = 52.dp).clip(shape).background(c.card).border(if (focused) 1.5.dp else 1.dp, if (problem != null) c.error else if (focused) c.primary else c.faint, shape).padding(start = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (prefix != null) Text(prefix, 16, 22, color = c.muted, modifier = Modifier.padding(end = 12.dp))
                Box(Modifier.weight(1f).padding(end = if (secret || trailing != null || suffix != null) 0.dp else 14.dp), Alignment.CenterStart) {
                    if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, 16, 22, color = c.muted)
                    inner()
                }
                if (suffix != null) Text(suffix, 16, 22, color = c.muted, modifier = Modifier.padding(horizontal = 14.dp))
                if (secret) IconButton(if (shown) "visibility_off" else "visibility", if (shown) "Hide password" else "Show password") { shown = !shown }
                trailing?.invoke()
            }
        }
        if (problem != null) Problem(problem) else if (hint != null) Hint(hint)
    }
}

/** Looks like a field, opens something when tapped. */
@Composable
internal fun PickField(value: String, label: String, icon: String, placeholder: String, problem: String? = null, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = colors; val shape = RoundedCornerShape(14.dp)
    Column(modifier, Arrangement.spacedBy(6.dp)) {
        Text(label, 13, 18, 500, c.muted)
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(shape).background(c.card).border(1.dp, if (problem != null) c.error else c.faint, shape).tap(onClick = onClick).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(value.ifEmpty { placeholder }, 16, 22, color = if (value.isEmpty()) c.muted else c.text, modifier = Modifier.weight(1f))
            Icon(icon, 22)
        }
        Problem(problem)
    }
}

@Composable
internal fun Toggle(on: Boolean, label: String, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val x by animateDpAsState(if (on) 20.dp else 0.dp, tween(160))
    Box(
        Modifier.size(52.dp, 44.dp).clickable(remember { MutableInteractionSource() }, null, enabled = enabled, role = Role.Switch) { onChange(!on) }
            .semantics { contentDescription = label; toggleableState = if (on) ToggleableState.On else ToggleableState.Off }.alpha(if (enabled) 1f else .45f), Alignment.Center,
    ) {
        Box(Modifier.size(50.dp, 30.dp).clip(RoundedCornerShape(15.dp)).background(if (on) colors.primary else colors.outline).padding(3.dp)) {
            Box(Modifier.offset(x).size(24.dp).clip(CircleShape).background(if (on) colors.onBrand else Color.White))
        }
    }
}

@Composable
internal fun Radio(on: Boolean) = Icon(if (on) "radio_button_checked" else "radio_button_unchecked", 23, if (on) colors.primary else colors.outline)

/** A white rounded group of rows, with an optional title above and note below. */
@Composable
internal fun Group(title: String? = null, note: String? = null, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 20.dp)) {
    if (title != null) Text(title, 13.5, 18, 500, colors.muted, modifier = Modifier.padding(4.dp, 0.dp, 4.dp, 8.dp).semantics { heading() })
    val shape = RoundedCornerShape(20.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(colors.card).border(1.dp, colors.line, shape).padding(vertical = 4.dp), content = content)
    if (note != null) Hint(note, Modifier.padding(4.dp, 8.dp, 4.dp, 0.dp))
}

@Composable
internal fun Line(text: String, icon: String? = null, detail: String? = null, value: String? = null, color: Color = colors.text, arrow: Boolean = false, padding: Int = 16, min: Int = 52, enabled: Boolean = true, onClick: (() -> Unit)? = null, trailing: @Composable (RowScope.() -> Unit)? = null) = Row(
    Modifier.fillMaxWidth().heightIn(min = min.dp).then(if (onClick != null) Modifier.tap(enabled = enabled, onClick = onClick) else Modifier).padding(horizontal = padding.dp, vertical = 6.dp).alpha(if (enabled) 1f else .5f),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
) {
    if (icon != null) Icon(icon, 22, if (color == colors.text) colors.muted else color)
    Column(Modifier.weight(1f)) {
        Text(text, 16, 22, color = color)
        if (detail != null) Hint(detail)
    }
    if (value != null || arrow) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (value != null) Text(value, 15, 20, color = colors.muted)
        if (arrow) Icon("chevron_right", 21)
    }
    trailing?.invoke(this)
}

@Composable
internal fun Choice(text: String, on: Boolean, detail: String? = null, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.RadioButton, onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp).semantics { stateDescription = if (on) "Selected" else "Not selected" },
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) { Text(text, 16, 22); if (detail != null) Hint(detail) }
    Radio(on)
}

@Composable
internal fun Rule(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(1.dp).background(colors.line))

/** Soft grey note with an icon, used all over the designs. */
@Composable
internal fun Note(icon: String?, title: String? = null, text: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) = Row(
    modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.low).padding(16.dp, 14.dp), Arrangement.spacedBy(12.dp),
) {
    if (icon != null) Icon(icon, 21, colors.primary)
    Column {
        if (title != null) Text(title, 15, 21, 600, heading = true)
        Text(text, 14.5, 21, color = colors.muted)
        if (action != null) Text(action, 15, 22, 600, colors.primary, heading = true, modifier = Modifier.padding(top = 8.dp).tap(onClick = onAction).padding(vertical = 6.dp))
    }
}

internal fun initials(name: String): String {
    val words = name.substringBefore('@').split(' ', '.', '-', '_').filter { it.firstOrNull()?.isLetterOrDigit() == true }
    return when (words.size) { 0 -> "?"; 1 -> words[0].take(1); else -> words.first().take(1) + words.last().take(1) }.uppercase()
}

private val avatarTones = listOf("product", "engineering", "investors", "design", "invoices", "security")

@Composable
internal fun Avatar(name: String, email: String, size: Int = 40, me: Boolean = false, modifier: Modifier = Modifier) {
    val tone = colors.tones.getValue(avatarTones[email.sumOf { it.code } % avatarTones.size])
    val font = when { size >= 48 -> 17; size >= 44 -> 16; size >= 40 -> 14; size >= 36 -> 13; size >= 30 -> 12; else -> 9 }
    Box(modifier.size(size.dp).clip(CircleShape).background(if (me) colors.primary else tone.background), Alignment.Center) {
        // Fixed size: the circle doesn't grow with the text setting.
        androidx.compose.foundation.text.BasicText(initials(name), style = style(font, font + 4, 600, if (me) colors.onBrand else tone.text, heading = true).let { s ->
            val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            s.copy(fontSize = s.fontSize / scale, lineHeight = s.lineHeight / scale)
        }, maxLines = 1)
    }
}

@Composable
internal fun Chip(text: String, tone: String = "custom") {
    val t = colors.tones[tone]
    Text(text, 11.5, 16, 600, t?.text ?: colors.muted, lines = 1, modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(t?.background ?: colors.mid).padding(8.dp, 2.dp))
}

@Composable
internal fun ToneDot(tone: String, size: Int = 12) = Box(Modifier.size(size.dp).clip(CircleShape).background(colors.tones[tone]?.dot ?: colors.outline))

// ── Page frames ──

internal val sideInsets @Composable get() = WindowInsets.navigationBars.union(WindowInsets.ime)

/** Keeps lines and buttons a comfortable width on tablets, in the middle of the page. */
internal fun Modifier.readable(max: Int = 520) = fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = max.dp).fillMaxWidth()

/** Onboarding-style page: optional back arrow, scrolling content, buttons pinned at the bottom. */
@Composable
internal fun Page(onBack: (() -> Unit)? = null, step: Int? = null, title: String? = null, close: Boolean = false, background: Color = colors.surface, bottom: @Composable ColumnScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    if (onBack != null) BackGesture(onBack)
    StatusBar(darkIcons = !colors.dark)
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxSize().background(background).pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }.windowInsetsPadding(WindowInsets.statusBars)) {
        if (onBack != null || step != null || title != null) Row(Modifier.fillMaxWidth().padding(6.dp, 4.dp, 20.dp, 4.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(if (close) "close" else "arrow_back", if (close) "Close" else "Back", colors.text, onClick = onBack)
            if (step != null) {
                Row(Modifier.weight(1f).padding(10.dp, 0.dp, 16.dp, 0.dp), Arrangement.spacedBy(6.dp)) {
                    repeat(4) { Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(if (it < step) colors.primary else colors.high)) }
                }
                Text("$step of 4", 13.5, 18, color = colors.muted)
            }
            if (title != null) Text(title, 19, 26, 600, heading = true, spacing = -.015, modifier = Modifier.padding(start = 6.dp).semantics { heading() })
        } else Spacer(Modifier.height(20.dp))
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).readable().padding(24.dp, 14.dp, 24.dp, 16.dp), content = content)
        Column(Modifier.fillMaxWidth().windowInsetsPadding(sideInsets).readable().padding(24.dp, 12.dp, 24.dp, 12.dp), Arrangement.spacedBy(8.dp), content = bottom)
    }
}

/** Settings-style page. */
@Composable
internal fun ListPage(title: String, onBack: () -> Unit, action: @Composable RowScope.() -> Unit = {}, bottom: @Composable (ColumnScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    BackGesture(onBack)
    StatusBar(darkIcons = !colors.dark)
    Column(Modifier.fillMaxSize().background(colors.canvas).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().padding(6.dp, 4.dp, 12.dp, 4.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton("arrow_back", "Back", colors.text, onClick = onBack)
            Text(title, 19, 26, 600, heading = true, spacing = -.015, lines = 1, modifier = Modifier.weight(1f).padding(start = 6.dp).semantics { heading() })
            action()
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 8.dp).then(if (bottom == null) Modifier.windowInsetsPadding(sideInsets) else Modifier).readable(680), content = content)
        if (bottom != null) Column(Modifier.fillMaxWidth().windowInsetsPadding(sideInsets).readable(680).padding(20.dp, 12.dp), Arrangement.spacedBy(8.dp), content = bottom)
    }
}

/** A sheet from the bottom. Tap outside, swipe down or go back to close it. */
@Composable
internal fun Sheet(open: Boolean, title: String, onClose: () -> Unit, showTitle: Boolean = true, action: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    if (open) { BackGesture(onClose); LaunchedEffect(Unit) { hideKeyboard() } }
    Box(Modifier.fillMaxSize(), Alignment.BottomCenter) {
        AnimatedVisibility(open, enter = fadeIn(tween(180)), exit = fadeOut(tween(160))) {
            Box(Modifier.fillMaxSize().background(Color(0x7005140E)).clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close", onClick = onClose))
        }
        AnimatedVisibility(open, enter = slideInVertically(tween(240)) { it }, exit = slideOutVertically(tween(180)) { it }) {
            var drag by remember { mutableFloatStateOf(0f) }
            Column(
                Modifier.offset { IntOffset(0, drag.toInt().coerceAtLeast(0)) }.widthIn(max = 640.dp).fillMaxWidth().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(colors.card)
                    .pointerInput(Unit) { detectVerticalDragGestures(onDragEnd = { if (drag > 120) onClose(); drag = 0f }, onDragCancel = { drag = 0f }) { _, y -> drag += y } }
                    .semantics { paneTitle = title }.windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(sideInsets).padding(top = 10.dp, bottom = 12.dp),
            ) {
                Box(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 4.dp).clip(CircleShape).background(colors.faint))
                Spacer(Modifier.height(10.dp))
                if (showTitle) Row(Modifier.fillMaxWidth().padding(20.dp, 4.dp, 8.dp, 8.dp).heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, 20, 26, 600, heading = true, spacing = -.015, modifier = Modifier.weight(1f).semantics { heading() })
                    action()
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), content = content)
            }
        }
    }
}

/** Yes-or-no question as a sheet. */
@Composable
internal fun Ask(open: Boolean, title: String, text: String, yes: String, no: String = "Cancel", danger: Boolean = false, busy: Boolean = false, onClose: () -> Unit, onYes: () -> Unit) = Sheet(open, title, onClose, showTitle = false) {
    Column(Modifier.padding(24.dp, 4.dp, 24.dp, 8.dp)) {
        Text(title, 22, 28, 600, heading = true, spacing = -.02, modifier = Modifier.semantics { heading() })
        Lead(text)
        Spacer(Modifier.height(22.dp))
        Button(yes, if (danger) Look.Danger else Look.Primary, busy = busy, modifier = Modifier.fillMaxWidth(), onClick = onYes)
        Spacer(Modifier.height(8.dp))
        Button(no, Look.Soft, enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = onClose)
    }
}

internal class Toast(val text: String, val undo: (() -> Unit)?)

@Composable
internal fun BoxScope.ToastBar(toast: Toast?, lift: Dp, onDone: () -> Unit) {
    var last by remember { mutableStateOf(toast) }
    if (toast != null) last = toast
    LaunchedEffect(toast) { if (toast != null) { kotlinx.coroutines.delay(if (toast.undo != null) 5500 else 3200); onDone() } }
    AnimatedVisibility(toast != null, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(sideInsets).padding(16.dp, 0.dp, 16.dp, 12.dp + lift), enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut()) {
        val shown = last ?: return@AnimatedVisibility
        Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().shadow(12.dp, RoundedCornerShape(14.dp)).background(Color(0xFF191C17), RoundedCornerShape(14.dp)).heightIn(min = 52.dp).padding(start = 18.dp, end = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
            Text(shown.text, 15, 21, color = Color(0xFFF1F3EA), modifier = Modifier.weight(1f).padding(vertical = 12.dp))
            if (shown.undo != null) Box(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp)).tap { shown.undo.invoke(); onDone() }.padding(horizontal = 14.dp), Alignment.Center) { Text("Undo", 15, 21, 600, Color(0xFF8CE2B5), heading = true) }
        }
    }
}

internal val PillShape: Shape = RoundedCornerShape(24.dp)
internal fun pad(h: Int, v: Int) = PaddingValues(h.dp, v.dp)
