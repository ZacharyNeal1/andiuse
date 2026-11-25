package com.nealware.andiuse

import android.util.Log

object AndiuseLog {
    const val TAG = "Andiuse"

    fun d(category: String, message: String, elapsedMs: Long? = null) {
        val prefix = if (elapsedMs != null) "[${category.uppercase()}] +${elapsedMs}ms: " else "[${category.uppercase()}]: "
        Log.d(TAG, "$prefix$message")
    }

    fun i(category: String, message: String, elapsedMs: Long? = null) {
        val prefix = if (elapsedMs != null) "[${category.uppercase()}] +${elapsedMs}ms: " else "[${category.uppercase()}]: "
        Log.i(TAG, "$prefix$message")
    }

    fun w(category: String, message: String, elapsedMs: Long? = null, throwable: Throwable? = null) {
        val prefix = if (elapsedMs != null) "[${category.uppercase()}] +${elapsedMs}ms: " else "[${category.uppercase()}]: "
        if (throwable != null) {
            Log.w(TAG, "$prefix$message", throwable)
        } else {
            Log.w(TAG, "$prefix$message")
        }
    }

    fun e(category: String, message: String, elapsedMs: Long? = null, throwable: Throwable? = null) {
        val prefix = if (elapsedMs != null) "[${category.uppercase()}] +${elapsedMs}ms: " else "[${category.uppercase()}]: "
        if (throwable != null) {
            Log.e(TAG, "$prefix$message", throwable)
        } else {
            Log.e(TAG, "$prefix$message")
        }
    }

    fun e(category: String, message: String, throwable: Throwable?) {
        e(category, message, null, throwable)
    }

    fun w(category: String, message: String, throwable: Throwable?) {
        w(category, message, null, throwable)
    }
}
