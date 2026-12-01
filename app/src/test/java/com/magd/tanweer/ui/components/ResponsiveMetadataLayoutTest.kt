package com.magd.tanweer.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.EmeraldGreen
import com.magd.tanweer.ui.theme.PurpleAccent
import com.magd.tanweer.ui.theme.RubyRed
import com.magd.tanweer.ui.theme.TanweerTheme
import com.magd.tanweer.ui.theme.WarmAmber
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalLayoutApi::class)
class ResponsiveMetadataLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    private data class LayoutCase(
        val screenWidth: Int,
        val fontScale: Float,
        val direction: LayoutDirection
    )

    @Test
    fun statsAndMetadataStayReadableAt320360400ForBothDirectionsAndFontScales() {
        val cases = buildList {
            listOf(320, 360, 400).forEach { width ->
                listOf(1.0f, 1.1667f, 1.3333f).forEach { scale ->
                    add(LayoutCase(width, scale, LayoutDirection.Rtl))
                    add(LayoutCase(width, scale, LayoutDirection.Ltr))
                }
            }
        }
        val current = mutableStateOf(cases.first())

        composeRule.setContent {
            val layoutCase = current.value
            TanweerTheme(fontScale = layoutCase.fontScale) {
                CompositionLocalProvider(LocalLayoutDirection provides layoutCase.direction) {
                    Column(
                        modifier = Modifier
                            .width((layoutCase.screenWidth - 32).dp)
                            .testTag("layout-container")
                    ) {
                        CatchupStatsGrid(
                            items = listOf(
                                CatchupStatItem("lessons", "📝", 12, "دروس موثقة", CyanAccent),
                                CatchupStatItem("homework", "📋", 8, "واجبات وتكليفات مدرسية", WarmAmber),
                                CatchupStatItem("exams", "🔴", 3, "اختبارات", RubyRed),
                                CatchupStatItem("events", "🎪", 2, "فعاليات وأنشطة مدرسية", EmeraldGreen)
                            ),
                            onItemClick = {}
                        )
                        GlassMetadataBlock(
                            supportingContent = {
                                androidx.compose.material3.Text(
                                    text = "تاريخ مستقل: 2026-12-01",
                                    modifier = Modifier.testTag("metadata-date")
                                )
                            }
                        ) {
                            GlassPill(
                                text = "اللغة العربية والعلوم الاجتماعية",
                                color = CyanAccent,
                                bgColor = CyanAccent.copy(alpha = 0.12f)
                            )
                            GlassPill(
                                text = "تكليف دراسي بمحتوى طويل متعدد الأسطر",
                                color = WarmAmber,
                                bgColor = WarmAmber.copy(alpha = 0.12f)
                            )
                            GlassPill(
                                text = "حالة المراجعة: قيد التنفيذ والمزامنة",
                                color = PurpleAccent,
                                bgColor = PurpleAccent.copy(alpha = 0.12f)
                            )
                            GlassPill(
                                text = "مطلوب قبل نهاية الأسبوع",
                                color = RubyRed,
                                bgColor = RubyRed.copy(alpha = 0.12f)
                            )
                        }
                    }
                }
            }
        }

        cases.forEach { layoutCase ->
            composeRule.runOnIdle { current.value = layoutCase }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("layout-container").assertIsDisplayed()
            listOf("lessons", "homework", "exams", "events").forEach { key ->
                val card = composeRule.onNodeWithTag("catchup-stat-card-" + key)
                    .assertIsDisplayed()
                card.assertWidthIsAtLeast(100.dp)
                card.assertHeightIsAtLeast(104.dp)
            }

            listOf(
                "اللغة العربية والعلوم الاجتماعية",
                "تكليف دراسي بمحتوى طويل متعدد الأسطر",
                "حالة المراجعة: قيد التنفيذ والمزامنة",
                "مطلوب قبل نهاية الأسبوع"
            ).forEach { label ->
                composeRule.onNodeWithText(label)
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(22.dp)
            }
            composeRule.onNodeWithTag("metadata-date").assertIsDisplayed()
        }
    }
}
