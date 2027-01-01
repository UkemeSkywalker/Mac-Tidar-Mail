package com.mactidar.mail.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.mactidar.mail.ui.res.Res
import com.mactidar.mail.ui.res.geist
import com.mactidar.mail.ui.res.inter
import com.mactidar.mail.ui.res.jetbrains_mono
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.FontResource

internal class Fonts(val heading: FontFamily, val body: FontFamily, val code: FontFamily)

internal val LocalPalette = staticCompositionLocalOf { palettes[0] }
private val LocalFonts = staticCompositionLocalOf { Fonts(FontFamily.Default, FontFamily.Default, FontFamily.Monospace) }

internal val colors: Palette @Composable get() = LocalPalette.current
internal val fonts: Fonts @Composable get() = LocalFonts.current

@OptIn(ExperimentalResourceApi::class)
@Composable
private fun family(font: FontResource, vararg weights: Int) =
    FontFamily(weights.map { Font(font, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) })

@Composable
internal fun MailTheme(palette: Palette, content: @Composable () -> Unit) {
    val heading = family(Res.font.geist, 400, 500, 600, 700)
    val body = family(Res.font.inter, 400, 500, 600)
    val code = family(Res.font.jetbrains_mono, 400, 500)
    val fonts = remember(heading, body, code) { Fonts(heading, body, code) }
    CompositionLocalProvider(LocalPalette provides palette, LocalFonts provides fonts, content = content)
}

@Composable
internal fun style(size: Number = 16, line: Number = 24, weight: Int = 400, color: Color = colors.text, heading: Boolean = false, spacing: Double = 0.0, align: TextAlign = TextAlign.Unspecified) = TextStyle(
    color = color, fontSize = size.toDouble().sp, lineHeight = line.toDouble().sp, fontWeight = FontWeight(weight),
    fontFamily = if (heading) fonts.heading else fonts.body, letterSpacing = spacing.em, textAlign = align,
)

@Composable
internal fun Text(
    text: String, size: Number = 16, line: Number = 24, weight: Int = 400, color: Color = colors.text, heading: Boolean = false, spacing: Double = 0.0,
    lines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Unspecified, modifier: Modifier = Modifier,
) = BasicText(text, modifier, style(size, line, weight, color, heading, spacing, align), overflow = TextOverflow.Ellipsis, maxLines = lines)

@Composable
internal fun Text(text: AnnotatedString, style: TextStyle, lines: Int = Int.MAX_VALUE, modifier: Modifier = Modifier, onLayout: (TextLayoutResult) -> Unit = {}) =
    BasicText(text, modifier, style, overflow = TextOverflow.Ellipsis, maxLines = lines, onTextLayout = onLayout)

private val paths = HashMap<String, Path>()

/** An icon from the designs. Give it a [label] only when nothing next to it says the same. */
@Composable
internal fun Icon(name: String, size: Number = 23, color: Color = colors.muted, label: String? = null, modifier: Modifier = Modifier) {
    val path = remember(name) { paths.getOrPut(name) { PathParser().parsePathString(iconPaths[name] ?: error("No icon $name")).toPath() } }
    val side: Dp = size.toDouble().dp
    Canvas(modifier.size(side).then(if (label == null) Modifier else Modifier.semantics { contentDescription = label })) {
        scale(this.size.width / 960f, this.size.height / 960f, androidx.compose.ui.geometry.Offset.Zero) { drawPath(path, color) }
    }
}
