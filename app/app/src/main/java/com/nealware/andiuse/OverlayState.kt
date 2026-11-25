package com.nealware.andiuse

/** Synchronous task ownership; capture never changes display visibility. */
internal class OverlayState {
    data class Snapshot(val taskId: String?, val generation: Long, val status: String, val visible: Boolean)
    private var generation = 0L
    private var taskId: String? = null
    private var status = ""

    @Synchronized fun start(id: String, message: String) {
        if (taskId != id) generation++
        taskId = id
        status = message
    }
    @Synchronized fun update(id: String, message: String) { if (taskId == id) status = message }
    @Synchronized fun stop(id: String): Boolean {
        if (taskId != id) return false
        taskId = null
        status = ""
        generation++
        return true
    }
    @Synchronized fun snapshot() = Snapshot(taskId, generation, status, taskId != null)
}
