package com.nealware.andiuse

import android.content.Context
import java.time.Instant

/** Keep the installed disclosure scope so an in-place update preserves the user's choice. */
class AccessibilityConsentStore(context: Context) {
    private val prefs = context.getSharedPreferences("accessibility_consent", Context.MODE_PRIVATE)
    private val scope = "local-agent:offline:accessibility"
    @Volatile private var withdrawn = false
    fun isAccepted(): Boolean = !withdrawn && prefs.getInt("version", 0) >= 3 &&
        prefs.getString("scope", null) == scope && !prefs.getString("acceptedAt", null).isNullOrBlank()
    fun accept(): Boolean {
        val saved = runCatching { prefs.edit().putInt("version", 3).putString("scope", scope)
            .putString("acceptedAt", Instant.now().toString()).commit() }.getOrDefault(false)
        withdrawn = !saved
        return saved
    }
    fun withdraw(): Boolean {
        withdrawn = true
        return runCatching { prefs.edit().clear().commit() }.getOrDefault(false)
    }
}
