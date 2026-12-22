package com.livetranslator.app

import android.app.Application
import com.google.android.material.color.DynamicColors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Colours follow the wallpaper on Android 12 and later.
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
