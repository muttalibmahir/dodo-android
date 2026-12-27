package com.dodo.agent

import android.app.Application
import com.dodo.agent.models.ModelDownloadManager
import com.dodo.agent.storage.DodoPreferences

class DodoApplication : Application() {
    lateinit var preferences: DodoPreferences
        private set

    lateinit var modelManager: ModelDownloadManager
        private set

    override fun onCreate() {
        super.onCreate()
        preferences = DodoPreferences(this)
        modelManager = ModelDownloadManager(this)
    }
}
