package com.lix.app

import android.app.Application
import com.lix.app.di.AppContainer

class LixApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(applicationContext)
    }
}
