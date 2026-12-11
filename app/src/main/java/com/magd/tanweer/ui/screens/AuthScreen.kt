package com.magd.tanweer.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.model.SchoolHierarchy
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.GlassButton
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.GlassOutlinedButton
import com.magd.tanweer.ui.components.GlassTextField
import com.magd.tanweer.ui.theme.*
import com.magd.tanweer.util.ArabicNameValidator
import com.magd.tanweer.util.PasswordAnalysisResult
import com.magd.tanweer.util.PasswordStrengthAnalyzer
import com.magd.tanweer.util.PasswordStrengthLevel
import com.magd.tanweer.util.PhoneValidationResult
import com.magd.tanweer.util.YemenPhoneValidator

enum class AuthMode {
    REGISTER,
    LOGIN_PHONE_PASS,
    LOGIN_RECOVERY_CODE
}

@Composable
fun AuthScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val authState by viewModel.authUiState.collectAsStateWithLifecycle()
    val latestDiagnosticReport by viewModel.latestDiagnosticReport.collectAsStateWithLifecycle()
    val recoveryReadyNotice by viewModel.recoveryReadyNotice.collectAsStateWithLifecycle()

    val authMode = authState.authMode
    val fullName = authState.fullName
    val rawPhoneDigits = authState.rawPhoneDigits
    val password = authState.password
    val isPasswordVisible = authState.isPasswordVisible
    val recoveryCodeInput = authState.recoveryCodeInput
    val selectedGradeId = authState.selectedGradeId
    val selectedSectionId = authState.selectedSectionId
    val errorMessage = authState.errorMessage
    val isLoading = authState.isSubmitting

    // Live Validation States
    val nameValidation = remember(fullName) {
        if (fullName.isEmpty()) null else ArabicNameValidator.validate(fullName)
    }

    val phoneValidation = remember(rawPhoneDigits) {
        if (rawPhoneDigits.isEmpty()) null else YemenPhoneValidator.formatAndValidate(rawPhoneDigits)
    }

    val passwordAnalysis = remember(password) {
        if (password.isEmpty()) null else PasswordStrengthAnalyzer.analyze(password)
    }

    val currentGrade = SchoolHierarchy.grades.find { it.id == selectedGradeId } ?: SchoolHierarchy.grades[4]

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("auth_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            // App Brand Header with Canvas Glow
            Text(
                text = stringResource(R.string.auth_brand_title),
                fontSize = tanweerTextSize(36f),
                fontWeight = FontWeight.Black,
                color = CyanAccent,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.auth_brand_subtitle),
                fontSize = tanweerTextSize(14f),
                color = TextSecondary,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(R.string.auth_brand_motto),
                fontSize = tanweerTextSize(12f),
                color = WarmAmber,
                fontWeight = FontWeight.Normal,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp)
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Auth Mode Selector Tabs
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MidnightSurface)
                    .border(1.dp, GlassBorderSubtle, RoundedCornerShape(16.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Register Tab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (authMode == AuthMode.REGISTER) CyanAccent else Color.Transparent)
                        .clickable(enabled = !isLoading) {
                            viewModel.updateAuthMode(AuthMode.REGISTER)
                        }
                        .padding(vertical = 10.dp)
                        .testTag("auth_tab_register"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.auth_tab_register),
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = if (authMode == AuthMode.REGISTER) TextOnAccent else TextSecondary
                    )
                }

                // Phone/Pass Login Tab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (authMode == AuthMode.LOGIN_PHONE_PASS) CyanAccent else Color.Transparent)
                        .clickable(enabled = !isLoading) {
                            viewModel.updateAuthMode(AuthMode.LOGIN_PHONE_PASS)
                        }
                        .padding(vertical = 10.dp)
                        .testTag("auth_tab_login"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.auth_tab_login),
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = if (authMode == AuthMode.LOGIN_PHONE_PASS) TextOnAccent else TextSecondary
                    )
                }

                // Recovery Code Login Tab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (authMode == AuthMode.LOGIN_RECOVERY_CODE) CyanAccent else Color.Transparent)
                        .clickable(enabled = !isLoading) {
                            viewModel.updateAuthMode(AuthMode.LOGIN_RECOVERY_CODE)
                        }
                        .padding(vertical = 10.dp)
                        .testTag("auth_tab_recovery"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.auth_tab_recovery),
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = if (authMode == AuthMode.LOGIN_RECOVERY_CODE) TextOnAccent else TextSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Error & Diagnostic Banner
            AnimatedVisibility(
                visible = errorMessage != null || recoveryReadyNotice != null,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (recoveryReadyNotice != null) {
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("auth_recovery_ready_banner"),
                            backgroundColor = EmeraldGreen.copy(alpha = 0.14f),
                            borderColor = EmeraldGreen
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = EmeraldGreen,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = stringResource(recoveryReadyNotice!!.messageRes),
                                        color = TextPrimary,
                                        fontSize = tanweerTextSize(12f),
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                if (authState.canRetryLastAttempt) {
                                    GlassButton(
                                        text = stringResource(R.string.conn_help_action_retry),
                                        icon = Icons.Default.Refresh,
                                        color = EmeraldGreen,
                                        textColor = TextOnAccent,
                                        enabled = !isLoading,
                                        onClick = { viewModel.retryLastAuthAttempt() },
                                        testTag = "auth_recovery_retry_btn",
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }

                    if (errorMessage != null) {
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("auth_error_banner"),
                            backgroundColor = Color(0x33FF3366),
                            borderColor = RubyRed
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(text = "⚠️", fontSize = tanweerTextSize(16f))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = errorMessage,
                                        color = Color.White,
                                        fontSize = tanweerTextSize(13f),
                                        lineHeight = tanweerLineHeight(19f),
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                if (latestDiagnosticReport != null && authState.classifiedError?.isNetworkOrTransportIssue == true) {
                                    Text(
                                        text = stringResource(latestDiagnosticReport!!.causeExplanationRes),
                                        color = TextSecondary,
                                        fontSize = tanweerTextSize(12f),
                                        lineHeight = tanweerLineHeight(17f)
                                    )
                                }

                                if (authMode == AuthMode.REGISTER) {
                                    Text(
                                        text = stringResource(R.string.conn_help_retry_auth_safe_notice),
                                        color = CyanAccent,
                                        fontSize = tanweerTextSize(11f),
                                        lineHeight = tanweerLineHeight(16f)
                                    )
                                }

                                GlassOutlinedButton(
                                    text = stringResource(R.string.conn_help_open_action),
                                    icon = Icons.Default.NetworkCheck,
                                    borderColor = CyanAccent.copy(alpha = 0.65f),
                                    textColor = CyanAccent,
                                    onClick = { viewModel.openAuthConnectionHelp() },
                                    testTag = "auth_connection_help_btn",
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }

            // Main Auth Form
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = GlassSurface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    when (authMode) {
                        AuthMode.REGISTER -> {
                            // 1. Full Name with Smart Arabic/English Validator
                            Column {
                                Text(
                                    text = stringResource(R.string.auth_full_name_label),
                                    fontSize = tanweerTextSize(13f),
                                    color = TextSecondary,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(bottom = 6.dp)
                                )
                                GlassTextField(
                                    value = fullName,
                                    onValueChange = { viewModel.updateAuthFullName(it) },
                                    label = "",
                                    placeholder = stringResource(R.string.auth_full_name_placeholder),
                                    leadingIcon = Icons.Default.Person,
                                    isError = nameValidation != null && !nameValidation.isValid,
                                    errorMessage = nameValidation?.errorMessage,
                                    enabled = !isLoading,
                                    testTag = "register_fullname_input"
                                )
                                if (nameValidation?.isValid == true) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                                    ) {
                                        Icon(Icons.Default.Check, contentDescription = null, tint = EmeraldGreen, modifier = Modifier.size(14.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        val langTag = stringResource(
                                            if (nameValidation.detectedLanguage == "AR") R.string.auth_lang_arabic_tag
                                            else R.string.auth_lang_english_tag
                                        )
                                        Text(
                                            text = stringResource(R.string.auth_full_name_valid_banner, langTag),
                                            color = EmeraldGreen,
                                            fontSize = tanweerTextSize(12f),
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }

                            // 2. Fixed Yemen Phone Input (+967 locked, exactly 7XX XXX XXX)
                            YemenPhoneInputField(
                                phoneDigits = rawPhoneDigits,
                                onPhoneChange = { digits ->
                                    viewModel.updateAuthPhoneDigits(digits)
                                },
                                phoneValidation = phoneValidation
                            )

                            // 3. Password Field with Canvas Eye Icon & Animated Strength Meter
                            CanvasPasswordInputField(
                                password = password,
                                onPasswordChange = { viewModel.updateAuthPassword(it) },
                                isPasswordVisible = isPasswordVisible,
                                onToggleVisibility = { viewModel.toggleAuthPasswordVisibility() },
                                analysis = passwordAnalysis
                            )

                            // 4. Grade and Section Selector
                            Column {
                                Text(
                                    text = stringResource(R.string.auth_grade_section_label),
                                    fontSize = tanweerTextSize(13f),
                                    color = TextSecondary,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(bottom = 6.dp)
                                )

                                // Grade selector row
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    listOf(
                                        7 to R.string.auth_grade_short_7,
                                        8 to R.string.auth_grade_short_8,
                                        9 to R.string.auth_grade_short_9,
                                        10 to R.string.auth_grade_short_10,
                                        11 to R.string.auth_grade_short_11,
                                        12 to R.string.auth_grade_short_12
                                    ).forEach { (gId, gLabelRes) ->
                                        val isSelected = selectedGradeId == gId
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .defaultMinSize(minHeight = 40.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (isSelected) CyanGlow else MidnightSurface)
                                                .border(1.dp, if (isSelected) CyanAccent else GlassBorderSubtle, RoundedCornerShape(10.dp))
                                                .clickable(enabled = !isLoading) { viewModel.updateAuthGrade(gId) }
                                                .padding(vertical = 8.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = stringResource(gLabelRes),
                                                fontSize = tanweerTextSize(11f),
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isSelected) CyanAccent else TextPrimary
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                // Section selector row
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(R.string.auth_section_label),
                                        fontSize = tanweerTextSize(12f),
                                        color = TextMuted
                                    )
                                    currentGrade.allowedSections.forEach { secCode ->
                                        val isSelected = selectedSectionId == secCode
                                        val secName = SchoolHierarchy.getSectionArabicName(secCode)
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(if (isSelected) CyanAccent else GlassSurfaceLight)
                                                .border(1.dp, if (isSelected) CyanAccent else GlassBorderSubtle, CircleShape)
                                                .clickable(enabled = !isLoading) { viewModel.updateAuthSection(secCode) },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = secName,
                                                fontSize = tanweerTextSize(13f),
                                                fontWeight = FontWeight.Bold,
                                                color = if (isSelected) TextOnAccent else TextPrimary
                                            )
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(4.dp))

                            // Submit Button
                            val isRegisterReady = (nameValidation?.isValid == true) &&
                                    (phoneValidation?.isValid == true) &&
                                    (passwordAnalysis?.isAcceptable == true)

                            GlassButton(
                                text = stringResource(if (isLoading) R.string.auth_register_loading else R.string.auth_register_submit),
                                enabled = isRegisterReady && !isLoading,
                                onClick = {
                                    if (isLoading) return@GlassButton
                                    focusManager.clearFocus()
                                    viewModel.register(
                                        fullName = fullName.trim(),
                                        phone = phoneValidation!!.fullE164,
                                        pass = password.trim(),
                                        gradeId = selectedGradeId,
                                        sectionId = selectedSectionId,
                                        onSuccess = {
                                            Toast.makeText(context, context.getString(R.string.auth_register_success_toast), Toast.LENGTH_SHORT).show()
                                        },
                                        onError = { /* Error rendered by authUiState banner */ }
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                                testTag = "submit_register_btn"
                            )
                        }

                        AuthMode.LOGIN_PHONE_PASS -> {
                            // Phone login
                            YemenPhoneInputField(
                                phoneDigits = rawPhoneDigits,
                                onPhoneChange = { viewModel.updateAuthPhoneDigits(it) },
                                phoneValidation = phoneValidation
                            )

                            // Password login with Canvas eye
                            CanvasPasswordInputField(
                                password = password,
                                onPasswordChange = { viewModel.updateAuthPassword(it) },
                                isPasswordVisible = isPasswordVisible,
                                onToggleVisibility = { viewModel.toggleAuthPasswordVisibility() },
                                analysis = null // No strength meter on login
                            )

                            val isLoginReady = rawPhoneDigits.length == 9 && rawPhoneDigits.startsWith("7") && password.isNotBlank()

                            GlassButton(
                                text = stringResource(if (isLoading) R.string.auth_login_loading else R.string.auth_login_submit),
                                enabled = isLoginReady && !isLoading,
                                onClick = {
                                    if (isLoading) return@GlassButton
                                    focusManager.clearFocus()
                                    val fullPhone = "+967$rawPhoneDigits"
                                    viewModel.login(
                                        phone = fullPhone,
                                        pass = password.trim(),
                                        onSuccess = {
                                            Toast.makeText(context, context.getString(R.string.auth_login_success_toast), Toast.LENGTH_SHORT).show()
                                        },
                                        onError = { /* Error rendered by authUiState banner */ }
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                                testTag = "submit_login_btn"
                            )
                        }

                        AuthMode.LOGIN_RECOVERY_CODE -> {
                            Column {
                                Text(
                                    text = stringResource(R.string.auth_recovery_label),
                                    fontSize = tanweerTextSize(13f),
                                    color = TextSecondary,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(bottom = 6.dp)
                                )
                                GlassTextField(
                                    value = recoveryCodeInput,
                                    onValueChange = { viewModel.updateAuthRecoveryCode(it.uppercase()) },
                                    label = "",
                                    placeholder = stringResource(R.string.auth_recovery_placeholder),
                                    leadingIcon = Icons.Default.Key,
                                    enabled = !isLoading,
                                    testTag = "recovery_code_input"
                                )
                                Text(
                                    text = stringResource(R.string.auth_recovery_hint),
                                    fontSize = tanweerTextSize(11f),
                                    color = TextMuted,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }

                            val isRecoveryReady = recoveryCodeInput.trim().length >= 4

                            GlassButton(
                                text = stringResource(if (isLoading) R.string.auth_recovery_loading else R.string.auth_recovery_submit),
                                enabled = isRecoveryReady && !isLoading,
                                color = WarmAmber,
                                textColor = TextOnAccent,
                                onClick = {
                                    if (isLoading) return@GlassButton
                                    focusManager.clearFocus()
                                    viewModel.loginWithRecoveryCode(
                                        code = recoveryCodeInput.trim(),
                                        onSuccess = {
                                            Toast.makeText(context, context.getString(R.string.auth_recovery_success_toast), Toast.LENGTH_SHORT).show()
                                        },
                                        onError = { /* Error rendered by authUiState banner */ }
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                                testTag = "submit_recovery_btn"
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            GlassOutlinedButton(
                text = stringResource(R.string.conn_help_open_action),
                icon = Icons.Default.NetworkCheck,
                borderColor = GlassBorder,
                textColor = TextSecondary,
                onClick = { viewModel.openAuthConnectionHelp() },
                testTag = "auth_footer_connection_help_btn",
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (authState.isConnectionHelpOpen) {
            ConnectionHelpOverlay(
                viewModel = viewModel,
                retrySafeNoticeRes = if (authMode == AuthMode.REGISTER) {
                    R.string.conn_help_retry_auth_safe_notice
                } else {
                    null
                },
                onRetryAuthOperation = if (authState.canRetryLastAttempt) {
                    { viewModel.retryLastAuthAttempt() }
                } else {
                    null
                },
                onDismiss = { viewModel.closeAuthConnectionHelp() }
            )
        }
    }
}

// -------------------------------------------------------------
// YEMEN PHONE INPUT FIELD (LOCKED +967 PREFIX, 7XX XXX XXX)
// -------------------------------------------------------------
@Composable
fun YemenPhoneInputField(
    phoneDigits: String,
    onPhoneChange: (String) -> Unit,
    phoneValidation: PhoneValidationResult?,
    modifier: Modifier = Modifier
) {
    val isError = phoneValidation != null && !phoneValidation.isValid && phoneDigits.isNotEmpty()
    val isValid = phoneValidation?.isValid == true

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.auth_phone_label),
            fontSize = tanweerTextSize(13f),
            color = TextSecondary,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(bottom = 6.dp)
        )

        // Custom Phone Box with locked +967 and pure formatted digits
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(GlassSurface)
                .border(
                    1.dp,
                    when {
                        isError -> RubyRed
                        isValid -> EmeraldGreen
                        else -> GlassBorderSubtle
                    },
                    RoundedCornerShape(16.dp)
                )
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                // Fixed Country Flag & +967 Badge
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0x2200E5FF))
                        .border(1.dp, CyanAccent.copy(alpha = 0.3f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(text = "🇾🇪", fontSize = tanweerTextSize(15f))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "+967",
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = CyanAccent
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                // Digits TextField with Custom Formatter
                BasicTextField(
                    value = phoneDigits,
                    onValueChange = { input ->
                        // Strictly extract only digits, max 9
                        var clean = input.filter { it.isDigit() }.take(9)
                        if (clean.isNotEmpty() && !clean.startsWith("7")) {
                            clean = "7" + clean.take(8)
                        }
                        onPhoneChange(clean)
                    },
                    visualTransformation = YemenPhoneVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    textStyle = TextStyle(
                        color = TextPrimary,
                        fontSize = tanweerTextSize(16f),
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.sp
                    ),
                    cursorBrush = SolidColor(CyanAccent),
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("yemen_phone_input"),
                    decorationBox = { innerTextField ->
                        if (phoneDigits.isEmpty()) {
                            Text(
                                text = "7XX XXX XXX",
                                color = TextMuted,
                                fontSize = tanweerTextSize(14f)
                            )
                        }
                        innerTextField()
                    }
                )

                // State Icon
                if (isValid) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = stringResource(R.string.auth_phone_valid_cd),
                        tint = EmeraldGreen,
                        modifier = Modifier.size(20.dp)
                    )
                } else if (isError) {
                    Icon(
                        imageVector = Icons.Default.Error,
                        contentDescription = stringResource(R.string.auth_phone_invalid_cd),
                        tint = RubyRed,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // Live Validation Error or Helper Text
        if (isError && phoneValidation?.errorMessage != null) {
            Text(
                text = phoneValidation.errorMessage,
                color = RubyRed,
                fontSize = tanweerTextSize(12f),
                modifier = Modifier.padding(top = 4.dp, start = 4.dp)
            )
        } else if (isValid) {
            Text(
                text = stringResource(R.string.auth_phone_valid_helper, phoneValidation.formattedDisplay),
                color = EmeraldGreen,
                fontSize = tanweerTextSize(12f),
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(top = 4.dp, start = 4.dp)
            )
        }
    }
}

// -------------------------------------------------------------
// VISUAL TRANSFORMATION FOR 7XX XXX XXX (NO CURSOR JUMPING)
// -------------------------------------------------------------
class YemenPhoneVisualTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val formatted = buildString {
            for (i in raw.indices) {
                append(raw[i])
                if ((i == 2 || i == 5) && i != raw.lastIndex) {
                    append(" ")
                }
            }
        }

        val offsetMapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int {
                return when {
                    offset <= 3 -> offset
                    offset <= 6 -> offset + 1
                    else -> (offset + 2).coerceAtMost(formatted.length)
                }
            }

            override fun transformedToOriginal(offset: Int): Int {
                return when {
                    offset <= 3 -> offset
                    offset <= 7 -> offset - 1
                    else -> (offset - 2).coerceAtMost(raw.length)
                }
            }
        }

        return TransformedText(AnnotatedString(formatted), offsetMapping)
    }
}

// -------------------------------------------------------------
// CANVAS PASSWORD INPUT FIELD WITH ANIMATED EYE & STRENGTH GAUGE
// -------------------------------------------------------------
@Composable
fun CanvasPasswordInputField(
    password: String,
    onPasswordChange: (String) -> Unit,
    isPasswordVisible: Boolean,
    onToggleVisibility: () -> Unit,
    analysis: PasswordAnalysisResult?,
    label: String? = null,
    placeholder: String? = null,
    modifier: Modifier = Modifier
) {
    val effectiveLabel = label ?: stringResource(R.string.auth_password_label)
    val effectivePlaceholder = placeholder ?: stringResource(R.string.auth_password_placeholder)
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = effectiveLabel,
            fontSize = tanweerTextSize(13f),
            color = TextSecondary,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(bottom = 6.dp)
        )

        // Password Box
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(GlassSurface)
                .border(
                    1.dp,
                    if (analysis != null && analysis.score > 0.7f) EmeraldGreen else GlassBorderSubtle,
                    RoundedCornerShape(16.dp)
                )
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = CyanAccent,
                    modifier = Modifier.size(20.dp)
                )

                Spacer(modifier = Modifier.width(10.dp))

                BasicTextField(
                    value = password,
                    onValueChange = onPasswordChange,
                    visualTransformation = if (isPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    textStyle = TextStyle(
                        color = TextPrimary,
                        fontSize = tanweerTextSize(15f),
                        fontWeight = FontWeight.Medium
                    ),
                    cursorBrush = SolidColor(CyanAccent),
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("password_input_field"),
                    decorationBox = { innerTextField ->
                        if (password.isEmpty()) {
                            Text(
                                text = effectivePlaceholder,
                                color = TextMuted,
                                fontSize = tanweerTextSize(13f)
                            )
                        }
                        innerTextField()
                    }
                )

                Spacer(modifier = Modifier.width(8.dp))

                // Canvas Animated Eye Toggle Icon Button
                CanvasAnimatedEyeToggle(
                    isVisible = isPasswordVisible,
                    onClick = onToggleVisibility,
                    modifier = Modifier.size(36.dp)
                )
            }
        }

        // Animated Canvas Password Strength Gauge & Checklist
        if (analysis != null && password.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            CanvasPasswordStrengthMeter(analysis = analysis)
        }
    }
}

// -------------------------------------------------------------
// CANVAS ANIMATED EYE ICON (PUPIL & SLASH ANIMATION)
// -------------------------------------------------------------
@Composable
fun CanvasAnimatedEyeToggle(
    isVisible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val slashProgress by animateFloatAsState(
        targetValue = if (isVisible) 0f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "eyeSlash"
    )

    val pupilScale by animateFloatAsState(
        targetValue = if (isVisible) 1f else 0.4f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "pupilScale"
    )

    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(GlassSurfaceLight)
            .clickable { onClick() }
            .padding(6.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h / 2f

            val eyeColor = if (isVisible) Color(0xFF00E5FF) else Color(0xFF9E9E9E)

            // Outer Eye Arc Profile
            val eyePath = androidx.compose.ui.graphics.Path().apply {
                moveTo(2f, cy)
                quadraticTo(cx, cy - h * 0.42f, w - 2f, cy)
                quadraticTo(cx, cy + h * 0.42f, 2f, cy)
                close()
            }

            drawPath(
                path = eyePath,
                color = eyeColor,
                style = Stroke(width = 2f, cap = StrokeCap.Round)
            )

            // Pupil Circle in Center
            if (pupilScale > 0.1f) {
                drawCircle(
                    color = eyeColor,
                    radius = (w * 0.18f) * pupilScale,
                    center = Offset(cx, cy)
                )
                if (isVisible) {
                    // White eye gleam
                    drawCircle(
                        color = Color.White,
                        radius = w * 0.06f,
                        center = Offset(cx - 2f, cy - 2f)
                    )
                }
            }

            // Slash line through eye when hidden
            if (slashProgress > 0.05f) {
                val start = Offset(4f, 4f)
                val currentEnd = Offset(
                    4f + (w - 8f) * slashProgress,
                    4f + (h - 8f) * slashProgress
                )
                drawLine(
                    color = Color(0xFFFF3366),
                    start = start,
                    end = currentEnd,
                    strokeWidth = 2.5f,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

// -------------------------------------------------------------
// CANVAS PASSWORD STRENGTH METER (ANIMATED GAUGE & METRICS)
// -------------------------------------------------------------
@Composable
fun CanvasPasswordStrengthMeter(
    analysis: PasswordAnalysisResult
) {
    val animatedScore by animateFloatAsState(
        targetValue = analysis.score,
        animationSpec = tween(500, easing = FastOutSlowInEasing),
        label = "strengthScore"
    )

    val meterColor = remember(analysis.level) {
        Color(analysis.level.colorHex)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.auth_password_strength_prefix, analysis.level.label),
                fontSize = tanweerTextSize(12f),
                fontWeight = FontWeight.Bold,
                color = meterColor
            )
            Text(
                text = "${(animatedScore * 100).toInt()}%",
                fontSize = tanweerTextSize(12f),
                fontWeight = FontWeight.Black,
                color = meterColor
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Canvas Multi-Segment Strength Bar
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
        ) {
            val w = size.width
            val h = size.height
            val segments = 5
            val gap = 4f
            val segWidth = (w - (segments - 1) * gap) / segments

            for (i in 0 until segments) {
                val segStart = i * (segWidth + gap)
                val segThreshold = (i + 1).toFloat() / segments
                val isFilled = animatedScore >= (i.toFloat() / segments + 0.05f)

                val brush = if (isFilled) {
                    Brush.horizontalGradient(
                        colors = listOf(meterColor.copy(alpha = 0.7f), meterColor),
                        startX = segStart,
                        endX = segStart + segWidth
                    )
                } else {
                    Brush.horizontalGradient(
                        colors = listOf(Color(0xFF1B2433), Color(0xFF1B2433))
                    )
                }

                drawRoundRect(
                    brush = brush,
                    topLeft = Offset(segStart, 0f),
                    size = Size(segWidth, h),
                    cornerRadius = CornerRadius(4f, 4f)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Strength Checklist Chips
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StrengthPill(text = stringResource(R.string.auth_strength_pill_length), isPassed = analysis.hasMinLength, modifier = Modifier.weight(1f))
            StrengthPill(text = stringResource(R.string.auth_strength_pill_letters), isPassed = analysis.hasLetters, modifier = Modifier.weight(1f))
            StrengthPill(text = stringResource(R.string.auth_strength_pill_numbers), isPassed = analysis.hasNumbers, modifier = Modifier.weight(1f))
            StrengthPill(text = stringResource(R.string.auth_strength_pill_symbols), isPassed = analysis.hasSymbols, modifier = Modifier.weight(1f))
        }

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = analysis.feedbackMessage,
            fontSize = tanweerTextSize(11f),
            color = if (analysis.isAcceptable) EmeraldGreen else TextSecondary,
            modifier = Modifier.padding(start = 2.dp)
        )
    }
}

@Composable
private fun StrengthPill(
    text: String,
    isPassed: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (isPassed) Color(0x2200E676) else Color(0x221B2433))
            .border(
                1.dp,
                if (isPassed) EmeraldGreen.copy(alpha = 0.6f) else GlassBorderSubtle,
                RoundedCornerShape(8.dp)
            )
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = if (isPassed) "✓ $text" else "• $text",
            fontSize = tanweerTextSize(10f),
            fontWeight = if (isPassed) FontWeight.Bold else FontWeight.Normal,
            color = if (isPassed) EmeraldGreen else TextMuted,
            textAlign = TextAlign.Center
        )
    }
}
