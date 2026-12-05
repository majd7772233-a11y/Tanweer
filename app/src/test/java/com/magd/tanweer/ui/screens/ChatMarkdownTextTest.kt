package com.magd.tanweer.ui.screens

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.sp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatMarkdownTextTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun rendersInlineMarkdownAsReadableTextWithoutMarkupTokens() {
        composeRule.setContent {
            ChatMarkdownText(
                text = "????? **??** ? *?????*? ????? `gradle test`.",
                color = Color.White,
                fontSize = 14.sp
            )
        }

        composeRule.onNodeWithText("????? ?? ? ?????? ????? gradle test.").assertIsDisplayed()
    }

    @Test
    fun preservesMultilineArabicAndEnglishContent() {
        composeRule.setContent {
            ChatMarkdownText(
                text = "????? ?????\nSecond line\n**????? ??????**",
                color = Color.White,
                fontSize = 14.sp
            )
        }

        composeRule.onNodeWithText("????? ?????\nSecond line\n????? ??????").assertIsDisplayed()
    }

    @Test
    fun leavesHtmlAndUnrecognizedMarkdownAsPlainText() {
        composeRule.setContent {
            ChatMarkdownText(
                text = "<script>alert(1)</script> ~~strike~~ [link](example)",
                color = Color.White,
                fontSize = 14.sp
            )
        }

        composeRule.onNodeWithText("<script>alert(1)</script> ~~strike~~ [link](example)").assertIsDisplayed()
    }
}
