package com.smartv2ray.app

import android.app.Application
import com.smartv2ray.app.di.AppContainer

class SmartV2RayApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
