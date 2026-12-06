package com.magd.tanweer.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Policy
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Swipe
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magd.tanweer.BuildConfig
import com.magd.tanweer.R
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.SubScreen
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.GlassBorderSubtle
import com.magd.tanweer.ui.theme.MidnightBackground
import com.magd.tanweer.ui.theme.MidnightSurface
import com.magd.tanweer.ui.theme.TextMuted
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary

@Composable
fun AboutScreen(viewModel: TanweerViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var isBookOpen by rememberSaveable { mutableStateOf(false) }
    var bookPage by rememberSaveable { mutableIntStateOf(0) }
    val openFraction by animateFloatAsState(
        targetValue = if (isBookOpen) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 260f),
        label = "about-book-open"
    )
    val developer = BuildConfig.ABOUT_DEVELOPER_NAME.trim()
    val supportEmail = BuildConfig.ABOUT_SUPPORT_EMAIL.trim()
    val supportPhone = BuildConfig.ABOUT_SUPPORT_PHONE.trim()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            backgroundColor = MidnightSurface,
            borderColor = CyanAccent.copy(alpha = 0.34f)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(20.dp))
                    Text(
                        text = stringResource(R.string.about_title),
                        color = TextPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
                Text(
                    text = stringResource(R.string.about_tagline),
                    color = TextSecondary,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(250.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .semantics { contentDescription = context.getString(R.string.about_book_cover) }
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val radius = 22.dp.toPx()
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                listOf(Color(0xFF182B4B), Color(0xFF0C172D), Color(0xFF142D44))
                            ),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius)
                        )
                        drawRoundRect(
                            color = CyanAccent.copy(alpha = 0.24f),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius),
                            style = Stroke(width = 1.dp.toPx())
                        )
                        val centerX = size.width / 2f
                        val centerY = size.height / 2f
                        val open = openFraction.coerceIn(0f, 1f)
                        if (open < 0.99f) {
                            val coverWidth = size.width * (0.56f - 0.06f * open)
                            drawRoundRect(
                                brush = Brush.horizontalGradient(listOf(Color(0xFF1C4563), Color(0xFF15304E))),
                                topLeft = androidx.compose.ui.geometry.Offset(centerX - coverWidth / 2f, size.height * 0.12f),
                                size = androidx.compose.ui.geometry.Size(coverWidth, size.height * 0.76f),
                                cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx())
                            )
                        }
                        val spreadAlpha = open
                        if (spreadAlpha > 0f) {
                            val pageTop = size.height * 0.13f
                            val pageHeight = size.height * 0.74f
                            val pageWidth = size.width * 0.39f * spreadAlpha
                            drawRoundRect(
                                color = Color(0xFFE7F0F7).copy(alpha = 0.95f * spreadAlpha),
                                topLeft = androidx.compose.ui.geometry.Offset(centerX - pageWidth, pageTop),
                                size = androidx.compose.ui.geometry.Size(pageWidth - 2.dp.toPx(), pageHeight),
                                cornerRadius = androidx.compose.ui.geometry.CornerRadius(9.dp.toPx())
                            )
                            drawRoundRect(
                                color = Color(0xFFF5F7FA).copy(alpha = 0.96f * spreadAlpha),
                                topLeft = androidx.compose.ui.geometry.Offset(centerX + 2.dp.toPx(), pageTop),
                                size = androidx.compose.ui.geometry.Size(pageWidth - 2.dp.toPx(), pageHeight),
                                cornerRadius = androidx.compose.ui.geometry.CornerRadius(9.dp.toPx())
                            )
                            drawLine(
                                color = Color(0xFF21364D).copy(alpha = 0.23f * spreadAlpha),
                                start = androidx.compose.ui.geometry.Offset(centerX, pageTop + 4.dp.toPx()),
                                end = androidx.compose.ui.geometry.Offset(centerX, pageTop + pageHeight - 4.dp.toPx()),
                                strokeWidth = 3.dp.toPx()
                            )
                            val curl = Path().apply {
                                moveTo(centerX + pageWidth, pageTop + pageHeight * 0.77f)
                                quadraticTo(centerX + pageWidth * 0.68f, pageTop + pageHeight * 0.86f, centerX + pageWidth * 0.73f, pageTop + pageHeight)
                                lineTo(centerX + pageWidth, pageTop + pageHeight)
                                close()
                            }
                            drawPath(curl, Color(0xFF97B5C9).copy(alpha = 0.34f * spreadAlpha))
                        }
                    }

                    if (!isBookOpen) {
                        Column(
                            modifier = Modifier.align(Alignment.Center).padding(horizontal = 26.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(stringResource(R.string.app_name), color = Color.White, fontSize = 29.sp, fontWeight = FontWeight.Black)
                            Text(stringResource(R.string.about_book_cover), color = Color(0xFFBFEFFF), fontSize = 12.sp)
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 22.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            BookPage(
                                modifier = Modifier.weight(1f),
                                title = stringResource(R.string.about_book_page_one),
                                body = stringResource(R.string.about_book_page_one_body),
                                number = "01"
                            )
                            BookPage(
                                modifier = Modifier.weight(1f),
                                title = stringResource(R.string.about_book_page_two),
                                body = stringResource(R.string.about_book_page_two_body),
                                number = "02"
                            )
                        }
                    }
                }

                if (!isBookOpen) {
                    Button(
                        onClick = { isBookOpen = true; bookPage = 0 },
                        colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = MidnightBackground)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null)
                        Text(stringResource(R.string.about_book_open), modifier = Modifier.padding(start = 8.dp))
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { bookPage = if (bookPage == 0) 1 else 0 }) {
                            Icon(Icons.Default.Swipe, contentDescription = null)
                            Text(if (bookPage == 0) stringResource(R.string.about_book_page_two) else stringResource(R.string.about_book_page_one))
                        }
                        TextButton(onClick = { isBookOpen = false }) {
                            Text(stringResource(R.string.about_book_close))
                        }
                    }
                    AnimatedContent(targetState = bookPage, label = "about-book-page") { page ->
                        Text(
                            text = if (page == 0) stringResource(R.string.about_book_page_one_body) else stringResource(R.string.about_book_page_two_body),
                            color = TextSecondary,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                    color = TextMuted,
                    fontSize = 12.sp
                )
            }
        }

        if (developer.isNotBlank()) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.about_developer, developer),
                    color = TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        if (supportEmail.isNotBlank() || supportPhone.isNotBlank()) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.SupportAgent, contentDescription = null, tint = CyanAccent)
                        Text(stringResource(R.string.about_support_title), color = TextPrimary, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
                    }
                    if (supportEmail.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Email, contentDescription = null, tint = TextSecondary)
                            TextButton(onClick = {
                                runCatching {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Tanweer support", supportEmail))
                                }.onSuccess {
                                    Toast.makeText(context, R.string.about_email_copied, Toast.LENGTH_SHORT).show()
                                }.onFailure {
                                    Toast.makeText(context, R.string.about_email_copy_failed, Toast.LENGTH_SHORT).show()
                                }
                            }) { Text(stringResource(R.string.about_support_email)) }
                            Spacer(Modifier.weight(1f))
                            Icon(Icons.Default.ContentCopy, contentDescription = null, tint = TextMuted)
                        }
                    }
                    if (supportPhone.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Phone, contentDescription = null, tint = TextSecondary)
                            TextButton(onClick = {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(supportPhone)}")))
                                }
                            }) { Text(stringResource(R.string.about_support_phone)) }
                        }
                    }
                }
            }
        }

        GlassCard(modifier = Modifier.fillMaxWidth(), onClick = { viewModel.setSubScreen(SubScreen.PRIVACY) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Policy, contentDescription = null, tint = CyanAccent)
                Text(stringResource(R.string.about_open_privacy), color = TextPrimary, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = TextSecondary)
            }
        }
        GlassCard(modifier = Modifier.fillMaxWidth(), onClick = { viewModel.setSubScreen(SubScreen.BUG_REPORT) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.BugReport, contentDescription = null, tint = CyanAccent)
                Text(stringResource(R.string.about_open_bug_report), color = TextPrimary, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = TextSecondary)
            }
        }
        Spacer(Modifier.height(18.dp))
    }
}

@Composable
private fun BookPage(modifier: Modifier, title: String, body: String, number: String) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFFF0F5F8))
            .padding(horizontal = 9.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(number, color = Color(0xFF3C829D), fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(title, color = Color(0xFF122A40), fontSize = 13.sp, fontWeight = FontWeight.Bold, lineHeight = 16.sp)
        Text(
            text = body,
            color = Color(0xFF355064),
            fontSize = 12.sp,
            lineHeight = 14.sp,
            maxLines = 8
        )
    }
}

@Composable
fun PrivacyScreen(viewModel: TanweerViewModel) {
    val sections = listOf(
        R.string.privacy_data_title to R.string.privacy_data_body,
        R.string.privacy_storage_title to R.string.privacy_storage_body,
        R.string.privacy_access_title to R.string.privacy_access_body,
        R.string.privacy_permissions_title to R.string.privacy_permissions_body,
        R.string.privacy_chat_title to R.string.privacy_chat_body,
        R.string.privacy_retention_title to R.string.privacy_retention_body,
        R.string.privacy_choices_title to R.string.privacy_choices_body,
        R.string.privacy_security_title to R.string.privacy_security_body
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            backgroundColor = MidnightSurface,
            borderColor = CyanAccent.copy(alpha = 0.35f)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Security, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(26.dp))
                Column(modifier = Modifier.padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.privacy_title), color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.privacy_updated), color = TextMuted, fontSize = 12.sp)
                }
            }
            Text(stringResource(R.string.privacy_intro), color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
        }
        sections.forEachIndexed { index, (titleRes, bodyRes) ->
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("%02d".format(index + 1), color = CyanAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(stringResource(titleRes), color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 10.dp))
                }
                Text(
                    text = stringResource(bodyRes),
                    color = TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
        GlassCard(modifier = Modifier.fillMaxWidth(), onClick = { viewModel.setSubScreen(SubScreen.ABOUT) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.SupportAgent, contentDescription = null, tint = CyanAccent)
                Text(stringResource(R.string.about_title), color = TextPrimary, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 10.dp))
            }
        }
        Spacer(Modifier.height(18.dp))
    }
}