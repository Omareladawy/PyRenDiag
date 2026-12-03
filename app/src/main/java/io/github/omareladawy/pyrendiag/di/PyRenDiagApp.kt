package io.github.omareladawy.pyrendiag.di

import android.app.Application

class PyRenDiagApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(applicationContext)
    }
}
