package agent.brain

import android.content.Context
import android.provider.ContactsContract
import java.util.Locale

interface IntentEnricher {
    fun enrich(userPrompt: String, context: Context? = null): String

    companion object : IntentEnricher {
        var current: IntentEnricher
            get() = IntentEnricherModule.current
            set(value) {
                IntentEnricherModule.current = value
            }

        var customContactResolver: ((String) -> String?)?
            get() = (IntentEnricherModule.current as? RuleBasedIntentEnricher)?.customContactResolver
            set(value) {
                (IntentEnricherModule.current as? RuleBasedIntentEnricher)?.customContactResolver = value
            }

        override fun enrich(userPrompt: String, context: Context?): String {
            return IntentEnricherModule.current.enrich(userPrompt, context)
        }

        fun enrich(
            userPrompt: String,
            contactResolver: ((String) -> String?)?
        ): String {
            val curr = IntentEnricherModule.current
            return if (curr is RuleBasedIntentEnricher) {
                curr.enrich(userPrompt, contactResolver)
            } else {
                curr.enrich(userPrompt, null)
            }
        }

        fun enrich(
            userPrompt: String,
            context: Context?,
            contactResolver: ((String) -> String?)?
        ): String {
            val curr = IntentEnricherModule.current
            return if (curr is RuleBasedIntentEnricher) {
                curr.enrich(userPrompt, context, contactResolver)
            } else {
                curr.enrich(userPrompt, context)
            }
        }
    }
}

object IntentEnricherModule {
    @Volatile
    var current: IntentEnricher = RuleBasedIntentEnricher()

    fun reset() {
        current = RuleBasedIntentEnricher()
    }
}

typealias IntentEnricherRegistry = IntentEnricherModule

class NoOpIntentEnricher : IntentEnricher {
    override fun enrich(userPrompt: String, context: Context?): String {
        return userPrompt
    }
}

open class RuleBasedIntentEnricher(
    var customContactResolver: ((String) -> String?)? = null
) : IntentEnricher {

    companion object {
        val KNOWN_RELATION_ALIASES = listOf(
            "mom", "mother", "dad", "father", "wife", "husband",
            "brother", "sister", "grandma", "grandmother", "grandpa",
            "grandfather", "son", "daughter", "boss"
        )
    }

    override fun enrich(userPrompt: String, context: Context?): String {
        return enrich(userPrompt, context, null)
    }

    fun enrich(
        userPrompt: String,
        contactResolver: ((String) -> String?)?
    ): String {
        return enrich(userPrompt, null, contactResolver)
    }

    fun enrich(
        userPrompt: String,
        context: Context?,
        contactResolver: ((String) -> String?)?
    ): String {
        if (userPrompt.isBlank()) return userPrompt
        if (userPrompt.contains("Grounding Constraints:")) return userPrompt

        val constraints = mutableListOf<String>()
        val lowerPrompt = userPrompt.lowercase(Locale.US)

        // 1. Temporal Grounding
        if (Regex("\\bmorning\\b").containsMatchIn(lowerPrompt)) {
            constraints.add("[Grounding: Time window between 05:00 AM and 11:59 AM]")
        }
        if (Regex("\\bafternoon\\b").containsMatchIn(lowerPrompt)) {
            constraints.add("[Grounding: Time window between 12:00 PM and 04:59 PM]")
        }
        if (Regex("\\b(evening|tonight|night)\\b").containsMatchIn(lowerPrompt)) {
            constraints.add("[Grounding: Time window between 05:00 PM and 10:59 PM]")
        }
        if (Regex("\\bearliest\\b").containsMatchIn(lowerPrompt)) {
            constraints.add("[Grounding: Sort ascending by time of day (12:00 AM < 1:00 AM < ...)]")
        }
        if (Regex("\\blatest\\b").containsMatchIn(lowerPrompt)) {
            constraints.add("[Grounding: Sort descending by time of day]")
        }

        // 2. State Grounding
        if (Regex("\\b(inactive|disabled|currently off|that (?:is|are) off)\\b").containsMatchIn(lowerPrompt)) {
            constraints.add("[Grounding: Target elements with checked=false or toggle=off]")
        } else if (Regex("\\b(active|enabled|currently on|that (?:is|are) on)\\b").containsMatchIn(lowerPrompt)) {
            constraints.add("[Grounding: Target elements with checked=true or toggle=on]")
        } else if (Regex("\\b(turn off|switch off|shut off)\\b").containsMatchIn(lowerPrompt)) {
            constraints.add("[Grounding: Target elements with checked=true or toggle=on to switch off]")
        } else if (Regex("\\b(turn on|switch on)\\b").containsMatchIn(lowerPrompt)) {
            constraints.add("[Grounding: Target elements with checked=false or toggle=off to switch on]")
        } else if (Regex("\\boff\\b").containsMatchIn(lowerPrompt)) {
            constraints.add("[Grounding: Target elements with checked=false or toggle=off]")
        } else if (Regex("\\bon\\b").containsMatchIn(lowerPrompt)) {
            constraints.add("[Grounding: Target elements with checked=true or toggle=on]")
        }

        // 3. Contact Alias Disambiguation with Fallback to ContentResolver
        val resolver: (String) -> String? = { alias ->
            val custom = (contactResolver ?: customContactResolver)?.invoke(alias)
            if (!custom.isNullOrBlank()) {
                custom
            } else if (context != null) {
                resolveContactFromContentResolver(context, alias)
            } else {
                null
            }
        }

        for (alias in KNOWN_RELATION_ALIASES) {
            if (Regex("\\b$alias\\b").containsMatchIn(lowerPrompt)) {
                val matchedName = try {
                    resolver(alias)
                } catch (_: Exception) {
                    null
                }
                if (!matchedName.isNullOrBlank() && constraints.none { it.contains("'$matchedName'") }) {
                    constraints.add("[Grounding: Contact '$alias' resolved to '$matchedName']")
                }
            }
        }

        if (constraints.isEmpty()) {
            return userPrompt
        }

        return buildString {
            append(userPrompt.trim())
            append("\n\nGrounding Constraints:\n")
            for (c in constraints) {
                append("- ").append(c).append("\n")
            }
        }.trimEnd()
    }

    private fun resolveContactFromContentResolver(context: Context, alias: String): String? {
        return try {
            if (androidx.core.content.ContextCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.READ_CONTACTS
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                return null
            }
            val uri = ContactsContract.Contacts.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY
            )
            val selection = "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} LIKE ?"
            val selectionArgs = arrayOf("%$alias%")
            context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                    if (nameIndex >= 0) cursor.getString(nameIndex) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
