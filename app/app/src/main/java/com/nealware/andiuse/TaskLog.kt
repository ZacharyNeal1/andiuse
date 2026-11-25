package com.nealware.andiuse

import org.json.JSONObject

data class TaskLogEntry(val sequence: Int, val elapsedMs: Long, val category: String, val message: String) {
    fun json() = JSONObject().put("sequence", sequence).put("elapsedMs", elapsedMs)
        .put("category", category).put("message", message)
}

data class CreditBalance(val remainingUsd: Double, val allowanceUsd: Double, val reservedUsd: Double,
    val checkedAt: String?) {
    companion object {
        fun parse(response: JSONObject, checkedAt: String): CreditBalance? {
            fun amount(name: String): Double? = (response.opt(name) as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 }
            return CreditBalance(amount("remainingUsd") ?: return null, amount("allowanceUsd") ?: return null,
                amount("reservedUsd") ?: return null, checkedAt)
        }
    }
}
