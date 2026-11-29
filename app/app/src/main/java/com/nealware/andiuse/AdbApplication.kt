package com.nealware.andiuse

import agent.brain.LocalAgentLlmClient
import android.app.Application
import android.content.ComponentCallbacks2

class AdbApplication : Application() {
    internal val runtime by lazy { AdbRuntime(this) }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val taskActive = runtime.taskId != null
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                LocalAgentLlmClient.releaseModels()
            }
            !taskActive && level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                LocalAgentLlmClient.releaseModels()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                LocalAgentLlmClient.releaseLfmModel()
            }
        }
    }
}
