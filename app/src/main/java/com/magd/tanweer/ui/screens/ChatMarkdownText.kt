package com.magd.tanweer.ui.screens

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit

private val inlineMarkdownPattern = Regex(
    """(\*\*(.+?)\*\*)|(\x60([^\x60]+)\x60)|(?<!\*)\*([^*]+)\*(?!\*)|__([^_]+)__"""
)

/**
 * Small, safe inline Markdown renderer for chat. It deliberately does not interpret
 * HTML or remote links; plain text remains plain text and newline boundaries survive.
 */
@Composable
fun ChatMarkdownText(
    text: String,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE
) {
    val annotated = buildAnnotatedString {
        var cursor = 0
        inlineMarkdownPattern.findAll(text).forEach { match ->
            if (match.range.first > cursor) {
                append(text.substring(cursor, match.range.first))
            }
            when {
                match.groups[2] != null -> {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    append(match.groups[2]?.value.orEmpty())
                    pop()
                }
                match.groups[4] != null -> {
                    pushStyle(SpanStyle(fontFamily = FontFamily.Monospace))
                    append(match.groups[4]?.value.orEmpty())
                    pop()
                }
                match.groups[5] != null -> {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    append(match.groups[5]?.value.orEmpty())
                    pop()
                }
                match.groups[6] != null -> {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    append(match.groups[6]?.value.orEmpty())
                    pop()
                }
            }
            cursor = match.range.last + 1
        }
        if (cursor < text.length) append(text.substring(cursor))
    }

    Text(
        text = annotated,
        color = color,
        fontSize = fontSize,
        modifier = modifier,
        softWrap = true,
        maxLines = maxLines,
        overflow = TextOverflow.Clip
    )
}
