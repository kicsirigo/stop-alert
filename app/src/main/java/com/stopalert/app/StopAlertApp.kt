package com.stopalert.app

import android.app.Application
import org.maplibre.android.MapLibre

class StopAlertApp : Application() {
    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this)
    }
}
