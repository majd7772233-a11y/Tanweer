package com.magd.tanweer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    val isEnglish = context.resources.configuration.locales[0].language == "en"
    val expectedAppName = when {
      BuildConfig.FLAVOR == "staging" && isEnglish -> "Tanweer (Staging)"
      BuildConfig.FLAVOR == "staging" -> "\u062a\u0646\u0648\u064a\u0631 (\u062a\u062c\u0631\u064a\u0628\u064a)"
      isEnglish -> "Tanweer"
      else -> "\u062a\u0646\u0648\u064a\u0631"
    }
    assertEquals(expectedAppName, appName)
  }
}
