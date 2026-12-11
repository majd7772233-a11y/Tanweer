package com.magd.tanweer.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Manages Tanweer's in-app language selection.
 *
 * Arabic (`"ar"`) is ALWAYS the primary default language regardless of the host device's OS locale,
 * while users may explicitly switch to English (`"en"`) from Settings at any time.
 */
object AppLocaleManager {
    private const val PREFS_NAME = "tanweer_prefs"
    private const val KEY_APP_LANGUAGE = "app_language"

    const val LANGUAGE_ARABIC = "ar"
    const val LANGUAGE_ENGLISH = "en"
    const val DEFAULT_LANGUAGE = LANGUAGE_ARABIC

    fun normalizeLanguage(code: String?): String =
        if (code?.trim()?.lowercase(Locale.ROOT) == LANGUAGE_ENGLISH) {
            LANGUAGE_ENGLISH
        } else {
            LANGUAGE_ARABIC
        }

    fun getLanguage(context: Context): String {
        val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_APP_LANGUAGE, DEFAULT_LANGUAGE)
        return normalizeLanguage(stored)
    }

    fun setLanguage(context: Context, languageCode: String): String {
        val normalized = normalizeLanguage(languageCode)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_APP_LANGUAGE, normalized)
            .commit()
        applyToContext(context.applicationContext)
        return normalized
    }

    fun isArabic(languageCode: String): Boolean = normalizeLanguage(languageCode) == LANGUAGE_ARABIC

    fun localeFor(languageCode: String): Locale =
        if (normalizeLanguage(languageCode) == LANGUAGE_ENGLISH) {
            Locale.ENGLISH
        } else {
            Locale.forLanguageTag("ar")
        }

    fun buildLocalizedConfiguration(baseConfig: Configuration, languageCode: String): Configuration {
        val locale = localeFor(languageCode)
        Locale.setDefault(locale)
        return Configuration(baseConfig).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val localeList = LocaleList(locale)
                LocaleList.setDefault(localeList)
                setLocales(localeList)
            } else {
                @Suppress("DEPRECATION")
                this.locale = locale
            }
            setLocale(locale)
            setLayoutDirection(locale)
        }
    }

    fun wrapContext(base: Context): Context {
        val language = getLanguage(base)
        val config = buildLocalizedConfiguration(base.resources.configuration, language)
        return base.createConfigurationContext(config)
    }

    @Volatile
    private var appContextRef: Context? = null

    fun registerApplicationContext(context: Context) {
        appContextRef = context.applicationContext
    }

    fun isCurrentArabic(): Boolean =
        appContextRef?.let { isArabic(getLanguage(it)) } ?: (Locale.getDefault().language != LANGUAGE_ENGLISH)

    fun str(resId: Int, fallback: String = "", vararg formatArgs: Any): String {
        val ctx = appContextRef
        if (ctx != null) {
            runCatching {
                val localized = wrapContext(ctx)
                return if (formatArgs.isEmpty()) localized.getString(resId)
                else localized.getString(resId, *formatArgs)
            }
        }
        return if (formatArgs.isEmpty()) fallback else runCatching {
            String.format(Locale.getDefault(), fallback, *formatArgs)
        }.getOrDefault(fallback)
    }

    @Suppress("DEPRECATION")
    fun applyToContext(context: Context) {
        registerApplicationContext(context)
        val language = getLanguage(context)
        val resources = context.resources
        val config = buildLocalizedConfiguration(resources.configuration, language)
        resources.updateConfiguration(config, resources.displayMetrics)
    }
}

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
