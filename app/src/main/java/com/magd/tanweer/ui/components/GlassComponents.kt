package com.magd.tanweer.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.ripple.rememberRipple
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magd.tanweer.ui.theme.*

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    borderColor: Color = GlassBorder,
    backgroundColor: Color = GlassSurface,
    borderWidth: Dp = 1.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val baseModifier = modifier
        .clip(shape)
        .background(
            brush = Brush.verticalGradient(
                colors = listOf(
                    backgroundColor,
                    backgroundColor.copy(alpha = 0.85f)
                )
            )
        )
        .border(
            border = BorderStroke(
                borderWidth,
                brush = Brush.linearGradient(
                    colors = listOf(
                        borderColor.copy(alpha = 0.6f),
                        borderColor.copy(alpha = 0.15f),
                        GlassBorderSubtle
                    )
                )
            ),
            shape = shape
        )

    val clickableModifier = if (onClick != null) {
        baseModifier.clickable(onClick = onClick)
    } else {
        baseModifier
    }

    Box(
        modifier = clickableModifier.padding(16.dp),
        content = content
    )
}

enum class GlassButtonSize {
    NORMAL,
    COMPACT
}

@Composable
fun GlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: GlassButtonSize = GlassButtonSize.NORMAL,
    icon: ImageVector? = null,
    color: Color = CyanAccent,
    textColor: Color = TextOnAccent,
    enabled: Boolean = true,
    testTag: String = "glass_button"
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.96f else 1f,
        animationSpec = tween(150),
        label = "btnScale"
    )

    val minHeight = if (size == GlassButtonSize.COMPACT) 36.dp else 48.dp
    val horizontalPadding = if (size == GlassButtonSize.COMPACT) 12.dp else 20.dp
    val verticalPadding = if (size == GlassButtonSize.COMPACT) 6.dp else 12.dp
    val fontSize = if (size == GlassButtonSize.COMPACT) 12.sp else 15.sp
    val iconSize = if (size == GlassButtonSize.COMPACT) 16.dp else 20.dp
    val shape = if (size == GlassButtonSize.COMPACT) RoundedCornerShape(10.dp) else RoundedCornerShape(16.dp)

    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = textColor,
            disabledContainerColor = color.copy(alpha = 0.4f),
            disabledContentColor = textColor.copy(alpha = 0.6f)
        ),
        shape = shape,
        modifier = modifier
            .scale(scale)
            .defaultMinSize(minHeight = minHeight)
            .testTag(testTag),
        contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = verticalPadding)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(iconSize)
                )
                Spacer(modifier = Modifier.width(if (size == GlassButtonSize.COMPACT) 4.dp else 8.dp))
            }
            Text(
                text = text,
                fontSize = fontSize,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                softWrap = true,
                textAlign = TextAlign.Center,
                lineHeight = if (size == GlassButtonSize.COMPACT) 16.sp else 20.sp
            )
        }
    }
}

@Composable
fun GlassOutlinedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: GlassButtonSize = GlassButtonSize.NORMAL,
    icon: ImageVector? = null,
    borderColor: Color = GlassBorder,
    textColor: Color = TextPrimary,
    enabled: Boolean = true,
    testTag: String = "glass_outline_button"
) {
    val minHeight = if (size == GlassButtonSize.COMPACT) 36.dp else 48.dp
    val horizontalPadding = if (size == GlassButtonSize.COMPACT) 12.dp else 16.dp
    val verticalPadding = if (size == GlassButtonSize.COMPACT) 6.dp else 10.dp
    val fontSize = if (size == GlassButtonSize.COMPACT) 12.sp else 14.sp
    val iconSize = if (size == GlassButtonSize.COMPACT) 16.dp else 18.dp
    val shape = if (size == GlassButtonSize.COMPACT) RoundedCornerShape(10.dp) else RoundedCornerShape(16.dp)

    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        border = BorderStroke(1.dp, if (enabled) borderColor else borderColor.copy(alpha = 0.3f)),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = GlassSurfaceLight,
            contentColor = textColor,
            disabledContentColor = textColor.copy(alpha = 0.4f)
        ),
        modifier = modifier
            .defaultMinSize(minHeight = minHeight)
            .testTag(testTag),
        contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = verticalPadding)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(iconSize)
                )
                Spacer(modifier = Modifier.width(if (size == GlassButtonSize.COMPACT) 4.dp else 6.dp))
            }
            Text(
                text = text,
                fontSize = fontSize,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                softWrap = true,
                textAlign = TextAlign.Center,
                lineHeight = if (size == GlassButtonSize.COMPACT) 16.sp else 20.sp
            )
        }
    }
}

@Composable
fun GlassTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    leadingIcon: ImageVector? = null,
    isError: Boolean = false,
    errorMessage: String? = null,
    singleLine: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    testTag: String = "glass_text_field",
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 5,
    enabled: Boolean = true
) {
    Column(modifier = modifier) {
        if (label.isNotBlank()) {
            Text(
                text = label,
                fontSize = tanweerTextSize(13f),
                color = TextSecondary,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(bottom = 6.dp)
            )
        }
        OutlinedTextField(
            enabled = enabled,
            value = value,
            onValueChange = onValueChange,
            placeholder = { Text(placeholder, color = TextMuted, fontSize = tanweerTextSize(14f)) },
            leadingIcon = if (leadingIcon != null) {
                { Icon(leadingIcon, contentDescription = null, tint = CyanAccent) }
            } else null,
            isError = isError,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = GlassSurface,
                unfocusedContainerColor = GlassSurfaceLight,
                focusedBorderColor = CyanAccent,
                unfocusedBorderColor = GlassBorderSubtle,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary,
                cursorColor = CyanAccent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag)
        )
        if (isError && errorMessage != null) {
            Text(
                text = errorMessage,
                color = RubyRed,
                fontSize = tanweerTextSize(12f),
                modifier = Modifier.padding(top = 4.dp, start = 4.dp)
            )
        }
    }
}

@Composable
fun GlassPill(
    text: String,
    color: Color = CyanAccent,
    bgColor: Color = CyanGlow,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .wrapContentSize()
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .border(BorderStroke(1.dp, color.copy(alpha = 0.4f)), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = color,
            fontSize = tanweerTextSize(12f),
            fontWeight = FontWeight.Bold,
            softWrap = true,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun GlassProgressBar(
    progress: Float, // 0.0 to 1.0
    modifier: Modifier = Modifier,
    primaryColor: Color = CyanAccent
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(600),
        label = "progress"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(CircleShape)
            .background(Color(0xFF162238))
            .border(BorderStroke(0.5.dp, GlassBorderSubtle), CircleShape)
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(animatedProgress)
                .clip(CircleShape)
                .background(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            primaryColor.copy(alpha = 0.7f),
                            primaryColor
                        )
                    )
                )
        )
    }
}

@Composable
fun EmptyStateGlass(
    title: String,
    subtitle: String,
    icon: String = "✨",
    actionButtonText: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        backgroundColor = GlassSurface.copy(alpha = 0.5f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = icon,
                fontSize = tanweerTextSize(40f),
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = title,
                fontSize = tanweerTextSize(17f),
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                fontSize = tanweerTextSize(13f),
                color = TextSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp)
            )
            if (actionButtonText != null && onActionClick != null) {
                Spacer(modifier = Modifier.height(16.dp))
                GlassButton(
                    text = actionButtonText,
                    onClick = onActionClick,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
            }
        }
    }
}
