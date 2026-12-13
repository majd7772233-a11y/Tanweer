package com.magd.tanweer.data.notifications

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.magd.tanweer.BuildConfig
import com.magd.tanweer.data.model.RegisterPushTokenRequest
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.data.remote.TanweerApiService
import com.magd.tanweer.data.remote.UpdateLanguageRequest
import com.magd.tanweer.util.AppLocaleManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Coordinates Firebase Cloud Messaging token retrieval and server registration,
 * along with persisting the active UI language to the backend for localized pushes.
 * Safely degrades to a no-op when google-services.json / FirebaseApp is absent.
 */
object PushTokenSyncManager {
    private const val TAG = "TanweerPushSync"
    private const val PREFS_NAME = "tanweer_prefs"
    private const val KEY_CACHED_FCM_TOKEN = "fcm_cached_push_token"
    private const val KEY_LAST_SYNCED_TOKEN = "fcm_last_synced_push_token"
    private const val KEY_LAST_SYNCED_LANG = "fcm_last_synced_language"
    private const val KEY_LAST_SYNCED_USER_ID = "fcm_last_synced_user_id"

    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun hasFirebaseInitialized(context: Context): Boolean {
        return try {
            FirebaseApp.getApps(context.applicationContext).isNotEmpty()
        } catch (t: Throwable) {
            Log.d(TAG, "FirebaseApp unavailable: ${t.message}")
            false
        }
    }

    suspend fun fetchCurrentTokenOrNull(context: Context): String? {
        val appContext = context.applicationContext
        val cached = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CACHED_FCM_TOKEN, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        if (!hasFirebaseInitialized(appContext)) {
            return cached
        }

        return try {
            suspendCancellableCoroutine { continuation ->
                FirebaseMessaging.getInstance().token
                    .addOnCompleteListener { task ->
                        if (!continuation.isActive) return@addOnCompleteListener
                        val resolved = if (task.isSuccessful) {
                            task.result?.trim()?.takeIf { it.isNotEmpty() }
                        } else {
                            Log.w(TAG, "Failed fetching FCM token: ${task.exception?.message}")
                            null
                        }
                        if (!resolved.isNullOrBlank()) {
                            appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                                .edit()
                                .putString(KEY_CACHED_FCM_TOKEN, resolved)
                                .apply()
                        }
                        continuation.resume(resolved ?: cached)
                    }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            Log.w(TAG, "FirebaseMessaging token fetch skipped: ${t.message}")
            cached
        }
    }

    suspend fun syncLanguageAndPushToken(
        context: Context,
        api: TanweerApiService = NetworkModule.apiService,
        userId: String? = null,
        language: String = AppLocaleManager.getLanguage(context),
        appVersion: String = BuildConfig.VERSION_NAME,
        forcePushTokenSync: Boolean = false
    ) {
        if (NetworkModule.currentAuthToken().isNullOrBlank()) return

        val appContext = context.applicationContext
        val normalizedLang = AppLocaleManager.normalizeLanguage(language)
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastLang = prefs.getString(KEY_LAST_SYNCED_LANG, null)
        val lastToken = prefs.getString(KEY_LAST_SYNCED_TOKEN, null)
        val lastUser = prefs.getString(KEY_LAST_SYNCED_USER_ID, null)
        val cleanUserId = userId?.trim().orEmpty()
        val userChanged = cleanUserId.isNotEmpty() && cleanUserId != lastUser

        if (userChanged || lastLang != normalizedLang) {
            try {
                val res = api.updateMyLanguage(UpdateLanguageRequest(language = normalizedLang))
                if (res.isSuccessful && res.body()?.success != false) {
                    prefs.edit()
                        .putString(KEY_LAST_SYNCED_LANG, normalizedLang)
                        .apply()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                Log.w(TAG, "Language preference sync failed: ${t.message}")
            }
        }

        val token = fetchCurrentTokenOrNull(appContext)
        if (!token.isNullOrBlank() &&
            (forcePushTokenSync || userChanged || token != lastToken || normalizedLang != lastLang)
        ) {
            try {
                val res = api.registerDevicePushToken(
                    RegisterPushTokenRequest(
                        pushToken = token,
                        appVersion = appVersion,
                        language = normalizedLang
                    )
                )
                if (res.isSuccessful && res.body()?.success == true) {
                    prefs.edit()
                        .putString(KEY_LAST_SYNCED_TOKEN, token)
                        .putString(KEY_LAST_SYNCED_LANG, normalizedLang)
                        .apply {
                            if (cleanUserId.isNotEmpty()) putString(KEY_LAST_SYNCED_USER_ID, cleanUserId)
                        }
                        .apply()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                Log.w(TAG, "Push token registration failed: ${t.message}")
            }
        }
    }

    fun onNewTokenReceived(
        context: Context,
        token: String,
        api: TanweerApiService = NetworkModule.apiService
    ) {
        val clean = token.trim()
        if (clean.isEmpty()) return
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_CACHED_FCM_TOKEN, clean).apply()

        if (NetworkModule.currentAuthToken().isNullOrBlank()) return
        backgroundScope.launch {
            syncLanguageAndPushToken(
                context = appContext,
                api = api,
                language = AppLocaleManager.getLanguage(appContext),
                forcePushTokenSync = true
            )
        }
    }

    fun clearLocalSyncState(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_LAST_SYNCED_TOKEN)
            .remove(KEY_LAST_SYNCED_LANG)
            .remove(KEY_LAST_SYNCED_USER_ID)
            .apply()
    }
}
