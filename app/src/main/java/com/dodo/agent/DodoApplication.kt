package com.dodo.agent

import android.app.Application
import com.dodo.agent.models.ModelDownloadManager
import com.dodo.agent.storage.DodoMemoryStore
import com.dodo.agent.storage.DodoPreferences
import com.dodo.agent.voice.DodoEarcons

class DodoApplication : Application() {
    lateinit var preferences: DodoPreferences
        private set

    lateinit var modelManager: ModelDownloadManager
        private set

    lateinit var memoryStore: DodoMemoryStore
        private set

    override fun onCreate() {
        super.onCreate()
        preferences = DodoPreferences(this)
        modelManager = ModelDownloadManager(this)
        memoryStore = DodoMemoryStore(this)
        DodoEarcons.setEnabled(preferences.settings.value.earconsEnabled)
    }
}
