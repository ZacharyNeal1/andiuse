package com.nealware.andiuse

import org.json.JSONObject

data class TaskLogEntry(val sequence: Int, val elapsedMs: Long, val category: String, val message: String) {
    fun json() = JSONObject().put("sequence", sequence).put("elapsedMs", elapsedMs)
        .put("category", category).put("message", message)
}
