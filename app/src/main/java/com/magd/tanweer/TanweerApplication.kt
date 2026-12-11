package com.magd.tanweer

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import com.magd.tanweer.util.AppLocaleManager

class TanweerApplication : Application() {
    override fun attachBaseContext(base: Context) {
        val wrapped = AppLocaleManager.wrapContext(base)
        AppLocaleManager.registerApplicationContext(wrapped)
        super.attachBaseContext(wrapped)
    }

    override fun onCreate() {
        super.onCreate()
        AppLocaleManager.registerApplicationContext(this)
        AppLocaleManager.applyToContext(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLocaleManager.applyToContext(this)
    }
}
