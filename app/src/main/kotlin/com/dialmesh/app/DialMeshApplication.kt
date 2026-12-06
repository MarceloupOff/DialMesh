package com.dialmesh.app

import android.app.Application
import com.dialmesh.app.di.DialMeshContainer

class DialMeshApplication : Application() {

    lateinit var container: DialMeshContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = DialMeshContainer.createProduction(
            context = this,
            mainActivityClass = MainActivity::class.java,
        )
    }

    override fun onTerminate() {
        if (::container.isInitialized) {
            container.close()
        }
        super.onTerminate()
    }
}
