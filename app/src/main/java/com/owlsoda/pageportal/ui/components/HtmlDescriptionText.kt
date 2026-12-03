package com.owlsoda.pageportal.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * Renders HTML-formatted Storyteller book descriptions (`<p>`, `<b>`, `<i>`, `<br>`, `<ul>`, `<a>`)
 * cleanly as Compose [AnnotatedString] with proper spacing and styling.
 */
@Composable
fun HtmlDescriptionText(
    html: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    lineHeight: TextUnit = 24.sp
) {
    val linkColor = MaterialTheme.colorScheme.primary
    val formatted = remember(html, linkColor) {
        formatDescriptionHtml(html, linkColor)
    }

    Text(
        text = formatted,
        modifier = modifier,
        style = style,
        color = color,
        lineHeight = lineHeight
    )
}

internal fun formatDescriptionHtml(raw: String, linkColor: Color = Color(0xFF6B5CE7)): AnnotatedString {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return AnnotatedString("")
    val looksLikeHtml = trimmed.contains('<') && trimmed.contains('>')
    if (!looksLikeHtml) return AnnotatedString(trimmed)

    return runCatching {
        val annotated = AnnotatedString.fromHtml(
            htmlString = trimmed,
            linkStyles = TextLinkStyles(
                style = SpanStyle(
                    color = linkColor,
                    textDecoration = TextDecoration.Underline
                )
            )
        )
        // Trim excess trailing newlines inserted by closing </p> tags
        val cleanText = annotated.text.trimEnd('\n', '\r', ' ')
        if (cleanText.length < annotated.length) {
            annotated.subSequence(0, cleanText.length)
        } else {
            annotated
        }
    }.getOrElse {
        AnnotatedString(trimmed.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim())
    }
}
