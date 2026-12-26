package com.v2fin.app

import android.app.Application
import com.v2fin.app.data.remote.BootstrapResolver
import com.v2fin.app.data.remote.CrashAndDiagnosticUploader
import com.v2fin.app.di.AppContainer

class SmartV2RayApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        CrashAndDiagnosticUploader.installUncaughtHandler(this)
        BootstrapResolver.init(this)
        container = AppContainer(this)
    }
}
