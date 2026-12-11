package com.magd.tanweer.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magd.tanweer.BuildConfig
import com.magd.tanweer.R
import com.magd.tanweer.data.remote.SystemVersionResponse
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.GlassButton
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.*
import com.magd.tanweer.util.AppVersionInfo
import com.magd.tanweer.util.AppVersionManager
import com.magd.tanweer.util.VersionSource
import kotlinx.coroutines.launch

@Composable
fun VersionCheckScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val installedVersionName = BuildConfig.VERSION_NAME
    val installedVersionCode = BuildConfig.VERSION_CODE

    var isChecking by remember { mutableStateOf(false) }
    val notCheckedLabel = stringResource(R.string.version_not_checked)
    var lastCheckedTime by remember { mutableStateOf<String?>(notCheckedLabel) }
    var checkErrorMessage by remember { mutableStateOf<String?>(null) }
    var versionInfoState by remember { mutableStateOf<AppVersionInfo?>(null) }

    val defaultChangelog = listOf(
        stringResource(R.string.version_changelog_1),
        stringResource(R.string.version_changelog_2),
        stringResource(R.string.version_changelog_3),
        stringResource(R.string.version_changelog_4),
        stringResource(R.string.version_changelog_5),
        stringResource(R.string.version_changelog_6)
    )

    fun performVersionCheck() {
        scope.launch {
            isChecking = true
            checkErrorMessage = null
            val result = AppVersionManager.checkVersion()
            isChecking = false
            result.fold(
                onSuccess = { res ->
                    versionInfoState = res
                    lastCheckedTime = context.getString(R.string.version_moments_ago)
                    if (res.isUpdateAvailable) {
                        Toast.makeText(context, context.getString(R.string.version_update_available_toast, res.currentVersionName), Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(context, context.getString(R.string.version_up_to_date), Toast.LENGTH_SHORT).show()
                    }
                },
                onFailure = { err ->
                    checkErrorMessage = err.localizedMessage ?: context.getString(R.string.version_server_unreachable)
                    lastCheckedTime = context.getString(R.string.version_connection_failed)
                    Toast.makeText(context, context.getString(R.string.version_check_failed_toast), Toast.LENGTH_SHORT).show()
                }
            )
        }
    }

    LaunchedEffect(Unit) {
        performVersionCheck()
    }

    val versionInfo = versionInfoState
    val isUpdateAvailable = versionInfo?.isUpdateAvailable == true
    val changelogToDisplay = versionInfo?.changelog?.takeIf { it.isNotEmpty() } ?: defaultChangelog

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = 48.dp)
    ) {
        // App Version Hero Card
        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = MidnightSurface,
                borderColor = CyanAccent.copy(alpha = 0.4f)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(
                                    listOf(CyanAccent.copy(alpha = 0.2f), ElectricBlue.copy(alpha = 0.3f))
                                )
                            )
                            .border(2.dp, CyanAccent, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("✨", fontSize = tanweerTextSize(34f))
                    }

                    Text(
                        text = stringResource(R.string.version_hero_title),
                        fontSize = tanweerTextSize(20f),
                        fontWeight = FontWeight.Black,
                        color = TextPrimary
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GlassPill(
                            text = stringResource(R.string.version_badge_version, installedVersionName),
                            color = CyanAccent,
                            bgColor = CyanGlow
                        )
                        GlassPill(
                            text = "Build $installedVersionCode",
                            color = TextSecondary,
                            bgColor = GlassSurface
                        )
                        GlassPill(
                            text = if (isUpdateAvailable) stringResource(R.string.version_badge_update) else stringResource(R.string.version_badge_official),
                            color = if (isUpdateAvailable) WarmAmber else EmeraldGreen,
                            bgColor = if (isUpdateAvailable) WarmAmber.copy(alpha = 0.15f) else EmeraldGreen.copy(alpha = 0.15f)
                        )
                    }

                    Text(
                        text = stringResource(R.string.version_hero_subtitle),
                        fontSize = tanweerTextSize(12f),
                        color = TextSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        GlassButton(
                            text = if (isChecking) stringResource(R.string.version_checking_btn) else stringResource(R.string.version_check_btn),
                            icon = Icons.Default.Refresh,
                            onClick = { performVersionCheck() },
                            modifier = Modifier.weight(1f),
                            enabled = !isChecking
                        )
                    }

                    Text(
                        text = stringResource(R.string.version_last_checked, lastCheckedTime ?: stringResource(R.string.version_now)),
                        fontSize = tanweerTextSize(11f),
                        color = TextMuted
                    )
                }
            }
        }

        // Status Card / Update Notice
        item {
            if (isUpdateAvailable && versionInfo != null) {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = MidnightSurface,
                    borderColor = if (versionInfo.isMandatory) Color(0xFFFF5252).copy(alpha = 0.8f) else WarmAmber.copy(alpha = 0.7f)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .background((if (versionInfo.isMandatory) Color(0xFFFF5252) else WarmAmber).copy(alpha = 0.15f))
                                    .border(1.dp, if (versionInfo.isMandatory) Color(0xFFFF5252) else WarmAmber, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.Notifications,
                                    contentDescription = null,
                                    tint = if (versionInfo.isMandatory) Color(0xFFFF5252) else WarmAmber,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = stringResource(R.string.version_new_available, versionInfo.currentVersionName),
                                        fontSize = tanweerTextSize(14f),
                                        fontWeight = FontWeight.Bold,
                                        color = if (versionInfo.isMandatory) Color(0xFFFF5252) else WarmAmber
                                    )
                                    GlassPill(
                                        text = versionInfo.source.label,
                                        color = CyanAccent,
                                        bgColor = CyanGlow.copy(alpha = 0.2f)
                                    )
                                }
                                Text(
                                    text = stringResource(
                                        R.string.version_release_meta,
                                        versionInfo.releaseDate ?: stringResource(R.string.version_approved_date),
                                        versionInfo.installedVersionName
                                    ),
                                    fontSize = tanweerTextSize(11f),
                                    color = TextSecondary
                                )
                            }
                        }

                        if (versionInfo.isMandatory) {
                            Text(
                                text = stringResource(R.string.version_mandatory_notice),
                                fontSize = tanweerTextSize(12f),
                                color = Color(0xFFFF8A80),
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        // Check if APK was already downloaded in Downloads directory
                        val downloadsDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                        val expectedApkFile = java.io.File(downloadsDir, "tanweer-${versionInfo.currentVersionName}.apk")
                        val isApkDownloaded = expectedApkFile.exists() && expectedApkFile.length() > 0L

                        if (isApkDownloaded) {
                            GlassButton(
                                text = stringResource(R.string.version_install_downloaded_btn),
                                icon = Icons.Default.InstallMobile,
                                color = EmeraldGreen,
                                onClick = {
                                    val verification = AppVersionManager.verifyDownloadedApk(
                                        context = context,
                                        apkFile = expectedApkFile,
                                        expectedSha256 = versionInfo.sha256
                                    )
                                    when (verification) {
                                        is com.magd.tanweer.util.ApkVerificationResult.Valid -> {
                                            Toast.makeText(
                                                context,
                                                context.getString(R.string.version_apk_verified_toast, verification.versionName),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            AppVersionManager.launchPackageInstaller(context, expectedApkFile)
                                        }
                                        is com.magd.tanweer.util.ApkVerificationResult.Invalid -> {
                                            Toast.makeText(
                                                context,
                                                context.getString(R.string.version_apk_invalid_toast, verification.reason),
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else if (!versionInfo.directApkUrl.isNullOrBlank()) {
                            GlassButton(
                                text = stringResource(R.string.version_download_apk_btn),
                                icon = Icons.Default.Download,
                                color = EmeraldGreen,
                                onClick = {
                                    AppVersionManager.startNativeApkDownload(
                                        context,
                                        versionInfo.directApkUrl,
                                        versionInfo.currentVersionName
                                    )
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        Text(
                            text = stringResource(R.string.version_android_install_note),
                            fontSize = tanweerTextSize(11f),
                            color = TextMuted,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )

                        // Honest Web Page button
                        GlassButton(
                            text = stringResource(R.string.version_open_browser_btn),
                            icon = Icons.Default.OpenInBrowser,
                            color = WarmAmber,
                            onClick = {
                                try {
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(versionInfo.webpageUrl))
                                    context.startActivity(intent)
                                } catch (e: Exception) {
                                    Toast.makeText(context, context.getString(R.string.version_browser_error), Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            } else if (checkErrorMessage != null) {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = GlassSurface,
                    borderColor = Color(0xFFFF5252).copy(alpha = 0.3f)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFFF5252).copy(alpha = 0.15f))
                                .border(1.dp, Color(0xFFFF5252), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFF5252), modifier = Modifier.size(24.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.version_offline_title),
                                fontSize = tanweerTextSize(14f),
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            Text(
                                text = checkErrorMessage ?: stringResource(R.string.version_offline_default_msg),
                                fontSize = tanweerTextSize(11f),
                                color = TextSecondary
                            )
                        }
                    }
                }
            } else {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = GlassSurface,
                    borderColor = EmeraldGreen.copy(alpha = 0.3f)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(EmeraldGreen.copy(alpha = 0.15f))
                                .border(1.dp, EmeraldGreen, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EmeraldGreen, modifier = Modifier.size(24.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.version_up_to_date),
                                fontSize = tanweerTextSize(14f),
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            Text(
                                text = stringResource(R.string.version_installed_subtitle, installedVersionName),
                                fontSize = tanweerTextSize(11f),
                                color = TextSecondary
                            )
                        }
                    }
                }
            }
        }

        // Changelog Section
        item {
            Text(
                text = stringResource(R.string.version_changelog_heading, versionInfo?.currentVersionName ?: installedVersionName),
                fontSize = tanweerTextSize(14f),
                fontWeight = FontWeight.Bold,
                color = CyanAccent,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        items(changelogToDisplay) { change ->
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = MidnightSurface.copy(alpha = 0.7f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = change,
                        fontSize = tanweerTextSize(13f),
                        color = TextPrimary,
                        lineHeight = tanweerLineHeight(18f)
                    )
                }
            }
        }

        // System Compatibility Card
        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = MidnightSurface,
                borderColor = GlassBorderSubtle
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.version_compat_heading),
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                    Text(stringResource(R.string.version_compat_1), fontSize = tanweerTextSize(12f), color = TextSecondary)
                    Text(stringResource(R.string.version_compat_2), fontSize = tanweerTextSize(12f), color = TextSecondary)
                    Text(stringResource(R.string.version_compat_3), fontSize = tanweerTextSize(12f), color = TextSecondary)
                }
            }
        }
    }
}
