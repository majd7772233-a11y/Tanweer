package com.magd.tanweer.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Policy
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material.icons.filled.Swipe
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magd.tanweer.BuildConfig
import com.magd.tanweer.R
import com.magd.tanweer.ui.SubScreen
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.AboutAuroraCanvasBackdrop
import com.magd.tanweer.ui.components.AboutOpenGLSurface
import com.magd.tanweer.ui.components.CanvasHexMedallion
import com.magd.tanweer.ui.components.CanvasShieldEmblem
import com.magd.tanweer.ui.components.ColorfulGlassCard
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.ElectricBlue
import com.magd.tanweer.ui.theme.EmeraldGreen
import com.magd.tanweer.ui.theme.GlassBorderSubtle
import com.magd.tanweer.ui.theme.GlassSurface
import com.magd.tanweer.ui.theme.MidnightBackground
import com.magd.tanweer.ui.theme.MidnightSurface
import com.magd.tanweer.ui.theme.PurpleAccent
import com.magd.tanweer.ui.theme.RubyRed
import com.magd.tanweer.ui.theme.TextMuted
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary
import com.magd.tanweer.ui.theme.WarmAmber
import com.magd.tanweer.ui.theme.tanweerTextSize

@Composable
fun AboutScreen(viewModel: TanweerViewModel) {
    val context = LocalContext.current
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
            .background(MidnightBackground)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // -------------------------------------------------------------
        // FLAGSHIP 3D OPENGL + CHROMATIC CANVAS HERO SHOWCASE
        // -------------------------------------------------------------
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(26.dp))
                .background(
                    Brush.linearGradient(
                        listOf(
                            Color(0xFF0B162C),
                            Color(0xFF101C3A),
                            Color(0xFF0A1426)
                        )
                    )
                )
                .border(
                    width = 1.2.dp,
                    brush = Brush.linearGradient(
                        listOf(CyanAccent, ElectricBlue, EmeraldGreen, WarmAmber, RubyRed)
                    ),
                    shape = RoundedCornerShape(26.dp)
                )
        ) {
            AboutAuroraCanvasBackdrop(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(320.dp)
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GlassPill(
                        text = stringResource(R.string.about_hero_badge),
                        color = CyanAccent,
                        bgColor = CyanAccent.copy(alpha = 0.16f)
                    )
                    GlassPill(
                        text = stringResource(R.string.about_build_tag, BuildConfig.VERSION_CODE),
                        color = WarmAmber,
                        bgColor = WarmAmber.copy(alpha = 0.16f)
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .clip(RoundedCornerShape(20.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    AboutOpenGLSurface(modifier = Modifier.fillMaxSize())
                }

                Text(
                    text = stringResource(R.string.about_3d_hint),
                    color = TextMuted,
                    fontSize = tanweerTextSize(10f),
                    textAlign = TextAlign.Center
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CanvasHexMedallion(color = CyanAccent, modifier = Modifier.size(38.dp)) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = CyanAccent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Text(
                        text = stringResource(R.string.app_name),
                        color = TextPrimary,
                        fontSize = tanweerTextSize(26f),
                        fontWeight = FontWeight.Black
                    )
                }

                Text(
                    text = stringResource(R.string.about_tagline),
                    color = TextSecondary,
                    fontSize = tanweerTextSize(13f),
                    textAlign = TextAlign.Center,
                    lineHeight = 20.sp
                )

                // Spectral Version & Status Badges
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GlassPill(
                        text = stringResource(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                        color = EmeraldGreen,
                        bgColor = EmeraldGreen.copy(alpha = 0.14f)
                    )
                }
            }
        }

        // -------------------------------------------------------------
        // COLORFUL 2x2 PILLARS OF TANWEER GRID
        // -------------------------------------------------------------
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(modifier = Modifier.padding(horizontal = 4.dp)) {
                Text(
                    text = stringResource(R.string.about_pillars_title),
                    color = TextPrimary,
                    fontSize = tanweerTextSize(16f),
                    fontWeight = FontWeight.Black
                )
                Text(
                    text = stringResource(R.string.about_pillars_subtitle),
                    color = TextSecondary,
                    fontSize = tanweerTextSize(11f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AboutPillarTile(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Default.Lightbulb,
                    accent = ElectricBlue,
                    title = stringResource(R.string.about_pillar_clarity_title),
                    body = stringResource(R.string.about_pillar_clarity_body)
                )
                AboutPillarTile(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Default.Groups,
                    accent = EmeraldGreen,
                    title = stringResource(R.string.about_pillar_community_title),
                    body = stringResource(R.string.about_pillar_community_body)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AboutPillarTile(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Default.Science,
                    accent = WarmAmber,
                    title = stringResource(R.string.about_pillar_lab_title),
                    body = stringResource(R.string.about_pillar_lab_body)
                )
                AboutPillarTile(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Default.VerifiedUser,
                    accent = RubyRed,
                    title = stringResource(R.string.about_pillar_trust_title),
                    body = stringResource(R.string.about_pillar_trust_body)
                )
            }
        }

        // -------------------------------------------------------------
        // INTERACTIVE GLASS BOOK STORY (PRESERVED & UPGRADED)
        // -------------------------------------------------------------
        ColorfulGlassCard(
            accentColor = PurpleAccent,
            secondaryColor = CyanAccent,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CanvasHexMedallion(color = PurpleAccent, modifier = Modifier.size(38.dp)) {
                        Icon(
                            Icons.AutoMirrored.Filled.MenuBook,
                            contentDescription = null,
                            tint = PurpleAccent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.about_title),
                            color = TextPrimary,
                            fontSize = tanweerTextSize(16f),
                            fontWeight = FontWeight.Black
                        )
                        Text(
                            text = stringResource(R.string.about_book_cover),
                            color = TextSecondary,
                            fontSize = tanweerTextSize(11f)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(242.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .semantics { contentDescription = context.getString(R.string.about_book_cover) }
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val radius = 20.dp.toPx()
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                listOf(Color(0xFF162848), Color(0xFF0B1426), Color(0xFF1A2246))
                            ),
                            cornerRadius = CornerRadius(radius)
                        )
                        drawRoundRect(
                            brush = Brush.linearGradient(
                                listOf(CyanAccent.copy(alpha = 0.55f), PurpleAccent.copy(alpha = 0.45f), WarmAmber.copy(alpha = 0.35f))
                            ),
                            cornerRadius = CornerRadius(radius),
                            style = Stroke(width = 1.2.dp.toPx())
                        )
                        val centerX = size.width / 2f
                        val open = openFraction.coerceIn(0f, 1f)
                        if (open < 0.99f) {
                            val coverWidth = size.width * (0.58f - 0.06f * open)
                            drawRoundRect(
                                brush = Brush.linearGradient(
                                    listOf(Color(0xFF1B4571), Color(0xFF283068), Color(0xFF143456))
                                ),
                                topLeft = Offset(centerX - coverWidth / 2f, size.height * 0.10f),
                                size = Size(coverWidth, size.height * 0.80f),
                                cornerRadius = CornerRadius(14.dp.toPx())
                            )
                            drawRoundRect(
                                color = WarmAmber.copy(alpha = 0.45f * (1f - open)),
                                topLeft = Offset(centerX - coverWidth / 2f + 6.dp.toPx(), size.height * 0.14f),
                                size = Size(coverWidth - 12.dp.toPx(), size.height * 0.72f),
                                cornerRadius = CornerRadius(10.dp.toPx()),
                                style = Stroke(width = 1.dp.toPx())
                            )
                        }
                        if (open > 0f) {
                            val pageTop = size.height * 0.11f
                            val pageHeight = size.height * 0.78f
                            val pageWidth = size.width * 0.41f * open
                            drawRoundRect(
                                color = Color(0xFFE7F2FA).copy(alpha = 0.96f * open),
                                topLeft = Offset(centerX - pageWidth, pageTop),
                                size = Size(pageWidth - 2.dp.toPx(), pageHeight),
                                cornerRadius = CornerRadius(10.dp.toPx())
                            )
                            drawRoundRect(
                                color = Color(0xFFF6F9FC).copy(alpha = 0.97f * open),
                                topLeft = Offset(centerX + 2.dp.toPx(), pageTop),
                                size = Size(pageWidth - 2.dp.toPx(), pageHeight),
                                cornerRadius = CornerRadius(10.dp.toPx())
                            )
                            drawLine(
                                color = Color(0xFF21364D).copy(alpha = 0.25f * open),
                                start = Offset(centerX, pageTop + 4.dp.toPx()),
                                end = Offset(centerX, pageTop + pageHeight - 4.dp.toPx()),
                                strokeWidth = 3.dp.toPx()
                            )
                            val curl = Path().apply {
                                moveTo(centerX + pageWidth, pageTop + pageHeight * 0.77f)
                                quadraticTo(centerX + pageWidth * 0.68f, pageTop + pageHeight * 0.86f, centerX + pageWidth * 0.73f, pageTop + pageHeight)
                                lineTo(centerX + pageWidth, pageTop + pageHeight)
                                close()
                            }
                            drawPath(curl, ElectricBlue.copy(alpha = 0.28f * open))
                        }
                    }

                    if (!isBookOpen) {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.app_name),
                                color = Color.White,
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Black
                            )
                            GlassPill(
                                text = stringResource(R.string.about_book_cover),
                                color = WarmAmber,
                                bgColor = WarmAmber.copy(alpha = 0.18f)
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp, vertical = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            BookPage(
                                modifier = Modifier.weight(1f),
                                title = stringResource(R.string.about_book_page_one),
                                body = stringResource(R.string.about_book_page_one_body),
                                number = "01",
                                accentColor = ElectricBlue
                            )
                            BookPage(
                                modifier = Modifier.weight(1f),
                                title = stringResource(R.string.about_book_page_two),
                                body = stringResource(R.string.about_book_page_two_body),
                                number = "02",
                                accentColor = EmeraldGreen
                            )
                        }
                    }
                }

                if (!isBookOpen) {
                    Button(
                        onClick = { isBookOpen = true; bookPage = 0 },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("about_open_book_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CyanAccent,
                            contentColor = MidnightBackground
                        )
                    ) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.about_book_open), fontWeight = FontWeight.Bold)
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        TextButton(
                            onClick = { bookPage = if (bookPage == 0) 1 else 0 },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.Swipe, contentDescription = null, tint = CyanAccent)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (bookPage == 0) {
                                    stringResource(R.string.about_book_page_two)
                                } else {
                                    stringResource(R.string.about_book_page_one)
                                },
                                color = CyanAccent,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        TextButton(
                            onClick = { isBookOpen = false },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(stringResource(R.string.about_book_close), color = WarmAmber)
                        }
                    }
                    AnimatedContent(targetState = bookPage, label = "about-book-page") { page ->
                        Text(
                            text = if (page == 0) {
                                stringResource(R.string.about_book_page_one_body)
                            } else {
                                stringResource(R.string.about_book_page_two_body)
                            },
                            color = TextSecondary,
                            fontSize = tanweerTextSize(13f),
                            textAlign = TextAlign.Center,
                            lineHeight = 20.sp
                        )
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // DEVELOPER & SUPPORT DESK (COLORFUL GLASS)
        // -------------------------------------------------------------
        if (developer.isNotBlank()) {
            ColorfulGlassCard(
                accentColor = ElectricBlue,
                secondaryColor = EmeraldGreen,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CanvasHexMedallion(color = ElectricBlue) {
                        Icon(Icons.Default.Code, contentDescription = null, tint = ElectricBlue, modifier = Modifier.size(19.dp))
                    }
                    Text(
                        text = stringResource(R.string.about_developer, developer),
                        color = TextPrimary,
                        fontSize = tanweerTextSize(14f),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        if (supportEmail.isNotBlank() || supportPhone.isNotBlank()) {
            ColorfulGlassCard(
                accentColor = EmeraldGreen,
                secondaryColor = CyanAccent,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CanvasHexMedallion(color = EmeraldGreen) {
                            Icon(Icons.Default.SupportAgent, contentDescription = null, tint = EmeraldGreen, modifier = Modifier.size(19.dp))
                        }
                        Text(
                            text = stringResource(R.string.about_support_title),
                            color = TextPrimary,
                            fontSize = tanweerTextSize(15f),
                            fontWeight = FontWeight.Black
                        )
                    }
                    if (supportEmail.isNotBlank()) {
                        Surface(
                            onClick = {
                                runCatching {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Tanweer support", supportEmail))
                                }.onSuccess {
                                    Toast.makeText(context, R.string.about_email_copied, Toast.LENGTH_SHORT).show()
                                }.onFailure {
                                    Toast.makeText(context, R.string.about_email_copy_failed, Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = MidnightSurface.copy(alpha = 0.8f),
                            border = BorderStroke(1.dp, EmeraldGreen.copy(alpha = 0.35f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Email, contentDescription = null, tint = EmeraldGreen)
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = stringResource(R.string.about_support_email),
                                    color = TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    Icons.Default.ContentCopy,
                                    contentDescription = stringResource(R.string.about_support_email),
                                    tint = EmeraldGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                    if (supportPhone.isNotBlank()) {
                        Surface(
                            onClick = {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(supportPhone)}")))
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = MidnightSurface.copy(alpha = 0.8f),
                            border = BorderStroke(1.dp, ElectricBlue.copy(alpha = 0.35f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Phone, contentDescription = null, tint = ElectricBlue)
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = stringResource(R.string.about_support_phone),
                                    color = TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = null,
                                    tint = ElectricBlue,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // QUICK NAVIGATION CARDS (PRIVACY + BUG REPORT)
        // -------------------------------------------------------------
        ColorfulGlassCard(
            accentColor = WarmAmber,
            secondaryColor = PurpleAccent,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("about_privacy_nav_card"),
            onClick = { viewModel.setSubScreen(SubScreen.PRIVACY) }
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CanvasHexMedallion(color = WarmAmber) {
                    Icon(Icons.Default.Policy, contentDescription = null, tint = WarmAmber, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.about_open_privacy),
                        color = TextPrimary,
                        fontSize = tanweerTextSize(14f),
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.about_privacy_subtitle),
                        color = TextSecondary,
                        fontSize = tanweerTextSize(11f)
                    )
                }
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = WarmAmber)
            }
        }

        ColorfulGlassCard(
            accentColor = RubyRed,
            secondaryColor = WarmAmber,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("about_bug_report_nav_card"),
            onClick = { viewModel.setSubScreen(SubScreen.BUG_REPORT) }
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CanvasHexMedallion(color = RubyRed) {
                    Icon(Icons.Default.BugReport, contentDescription = null, tint = RubyRed, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.about_open_bug_report),
                        color = TextPrimary,
                        fontSize = tanweerTextSize(14f),
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.about_bug_report_subtitle),
                        color = TextSecondary,
                        fontSize = tanweerTextSize(11f)
                    )
                }
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = RubyRed)
            }
        }

        Spacer(Modifier.height(22.dp))
    }
}

@Composable
private fun AboutPillarTile(
    modifier: Modifier,
    icon: ImageVector,
    accent: Color,
    title: String,
    body: String
) {
    ColorfulGlassCard(
        accentColor = accent,
        modifier = modifier.height(148.dp),
        contentPadding = 13.dp
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            CanvasHexMedallion(color = accent, modifier = Modifier.size(36.dp)) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = title,
                    color = accent,
                    fontSize = tanweerTextSize(13f),
                    fontWeight = FontWeight.Black,
                    maxLines = 1
                )
                Text(
                    text = body,
                    color = TextSecondary,
                    fontSize = tanweerTextSize(11f),
                    lineHeight = 15.sp,
                    maxLines = 3
                )
            }
        }
    }
}

@Composable
private fun BookPage(
    modifier: Modifier,
    title: String,
    body: String,
    number: String,
    accentColor: Color
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFFF3F7FB))
            .border(1.dp, accentColor.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
            .padding(horizontal = 9.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(accentColor)
            )
            Text(number, color = accentColor, fontSize = 11.sp, fontWeight = FontWeight.Black)
        }
        Text(title, color = Color(0xFF10253D), fontSize = 12.sp, fontWeight = FontWeight.Bold, lineHeight = 15.sp)
        Text(
            text = body,
            color = Color(0xFF334E68),
            fontSize = 11.sp,
            lineHeight = 14.sp,
            maxLines = 7
        )
    }
}

@Composable
fun PrivacyScreen(viewModel: TanweerViewModel) {
    val sectionPalette = listOf(
        ElectricBlue,
        EmeraldGreen,
        WarmAmber,
        RubyRed,
        PurpleAccent,
        CyanAccent,
        EmeraldGreen,
        WarmAmber
    )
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
            .background(MidnightBackground)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Colorful Shield Canvas Hero Header
        ColorfulGlassCard(
            accentColor = EmeraldGreen,
            secondaryColor = ElectricBlue,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CanvasShieldEmblem(
                        modifier = Modifier.size(60.dp),
                        primaryColor = EmeraldGreen,
                        secondaryColor = CyanAccent
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        GlassPill(
                            text = stringResource(R.string.privacy_hero_badge),
                            color = EmeraldGreen,
                            bgColor = EmeraldGreen.copy(alpha = 0.16f)
                        )
                        Text(
                            text = stringResource(R.string.privacy_title),
                            color = TextPrimary,
                            fontSize = tanweerTextSize(19f),
                            fontWeight = FontWeight.Black
                        )
                        Text(
                            text = stringResource(R.string.privacy_updated),
                            color = TextMuted,
                            fontSize = tanweerTextSize(11f)
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.privacy_intro),
                    color = TextSecondary,
                    fontSize = tanweerTextSize(13f),
                    lineHeight = 20.sp
                )
                // Multi-color Highlight Summary Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassPill(
                        text = stringResource(R.string.privacy_summary_storage),
                        color = ElectricBlue,
                        bgColor = ElectricBlue.copy(alpha = 0.16f),
                        modifier = Modifier.weight(1f)
                    )
                    GlassPill(
                        text = stringResource(R.string.privacy_summary_access),
                        color = EmeraldGreen,
                        bgColor = EmeraldGreen.copy(alpha = 0.16f),
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassPill(
                        text = stringResource(R.string.privacy_summary_controls),
                        color = WarmAmber,
                        bgColor = WarmAmber.copy(alpha = 0.16f),
                        modifier = Modifier.weight(1f)
                    )
                    GlassPill(
                        text = stringResource(R.string.privacy_summary_audit),
                        color = RubyRed,
                        bgColor = RubyRed.copy(alpha = 0.16f),
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        sections.forEachIndexed { index, (titleRes, bodyRes) ->
            val accent = sectionPalette[index % sectionPalette.size]
            ColorfulGlassCard(
                accentColor = accent,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CanvasHexMedallion(color = accent, modifier = Modifier.size(34.dp)) {
                            Text(
                                text = "%02d".format(index + 1),
                                color = accent,
                                fontSize = tanweerTextSize(12f),
                                fontWeight = FontWeight.Black
                            )
                        }
                        Text(
                            text = stringResource(titleRes),
                            color = TextPrimary,
                            fontSize = tanweerTextSize(14f),
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        text = stringResource(bodyRes),
                        color = TextSecondary,
                        fontSize = tanweerTextSize(12f),
                        lineHeight = 20.sp
                    )
                }
            }
        }

        ColorfulGlassCard(
            accentColor = CyanAccent,
            secondaryColor = PurpleAccent,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("privacy_open_about_card"),
            onClick = { viewModel.setSubScreen(SubScreen.ABOUT) }
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CanvasHexMedallion(color = CyanAccent) {
                    Icon(Icons.Default.Security, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(19.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.about_title),
                        color = TextPrimary,
                        fontSize = tanweerTextSize(14f),
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.privacy_open_about_subtitle),
                        color = TextSecondary,
                        fontSize = tanweerTextSize(11f)
                    )
                }
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = CyanAccent)
            }
        }

        Spacer(Modifier.height(22.dp))
    }
}