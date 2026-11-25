package agent.brain

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class IntentEnricherTest {

    @After
    fun tearDown() {
        IntentEnricherModule.reset()
    }

    @Test
    fun testTemporalGroundingMorning() {
        val prompt = "delete morning alarms"
        val enriched = IntentEnricher.enrich(prompt)
        assertTrue(enriched.contains("[Grounding: Time window between 05:00 AM and 11:59 AM]"))
        assertTrue(enriched.startsWith("delete morning alarms"))
    }

    @Test
    fun testTemporalGroundingAfternoon() {
        val prompt = "schedule afternoon meeting"
        val enriched = IntentEnricher.enrich(prompt)
        assertTrue(enriched.contains("[Grounding: Time window between 12:00 PM and 04:59 PM]"))
    }

    @Test
    fun testTemporalGroundingEveningAndTonight() {
        val promptEvening = "check evening alarms"
        val enrichedEvening = IntentEnricher.enrich(promptEvening)
        assertTrue(enrichedEvening.contains("[Grounding: Time window between 05:00 PM and 10:59 PM]"))

        val promptTonight = "set alarm for tonight"
        val enrichedTonight = IntentEnricher.enrich(promptTonight)
        assertTrue(enrichedTonight.contains("[Grounding: Time window between 05:00 PM and 10:59 PM]"))

        val promptNight = "set alarm for night"
        val enrichedNight = IntentEnricher.enrich(promptNight)
        assertTrue(enrichedNight.contains("[Grounding: Time window between 05:00 PM and 10:59 PM]"))
    }

    @Test
    fun testTurnOffImperativeDoesNotTargetCheckedFalseWhenActiveSpecified() {
        val prompt = "turn off active alarm"
        val enriched = IntentEnricher.enrich(prompt)
        assertFalse(enriched.contains("checked=false"))
        assertTrue(enriched.contains("[Grounding: Target elements with checked=true or toggle=on]"))
    }

    @Test
    fun testTurnOffMorningAlarmGroundsProperly() {
        val prompt = "turn off morning alarm"
        val enriched = IntentEnricher.enrich(prompt)
        assertTrue(enriched.contains("[Grounding: Time window between 05:00 AM and 11:59 AM]"))
        assertTrue(enriched.contains("[Grounding: Target elements with checked=true or toggle=on to switch off]"))
    }

    @Test
    fun testTemporalAndStateGroundingCombination() {
        val prompt = "clear earliest inactive alarm"
        val enriched = IntentEnricher.enrich(prompt)
        assertTrue(enriched.contains("[Grounding: Sort ascending by time of day (12:00 AM < 1:00 AM < ...)]"))
        assertTrue(enriched.contains("[Grounding: Target elements with checked=false or toggle=off]"))

        val promptActive = "disable latest active alarm"
        val enrichedActive = IntentEnricher.enrich(promptActive)
        assertTrue(enrichedActive.contains("[Grounding: Sort descending by time of day]"))
        assertTrue(enrichedActive.contains("[Grounding: Target elements with checked=true or toggle=on]"))
    }

    @Test
    fun testContactAliasMatching() {
        val prompt = "send text to mom saying running 5 mins late"
        val enriched = IntentEnricher.enrich(
            userPrompt = prompt,
            contactResolver = { alias ->
                if (alias.equals("mom", ignoreCase = true)) "Mom Neal" else null
            }
        )
        assertTrue(enriched.contains("[Grounding: Contact 'mom' resolved to 'Mom Neal']"))
        assertTrue(enriched.startsWith(prompt))
    }

    @Test
    fun testContactAliasUnresolvedDoesNotAddConstraint() {
        val prompt = "send text to mom saying hello"
        val enriched = IntentEnricher.enrich(
            userPrompt = prompt,
            contactResolver = { null }
        )
        assertFalse(enriched.contains("Grounding Constraints"))
        assertEquals(prompt, enriched)
    }

    @Test
    fun testNoConstraintsMatchedReturnsOriginalPrompt() {
        val prompt = "open calculator and add 5 plus 5"
        val enriched = IntentEnricher.enrich(prompt)
        assertEquals(prompt, enriched)
    }

    @Test
    fun testBlankPrompt() {
        assertEquals("", IntentEnricher.enrich(""))
        assertEquals("   ", IntentEnricher.enrich("   "))
    }

    @Test
    fun testNoOpIntentEnricherReturnsPromptUnmodified() {
        val noOp = NoOpIntentEnricher()
        val morningPrompt = "delete morning alarms"
        assertEquals(morningPrompt, noOp.enrich(morningPrompt))

        val statePrompt = "turn off active alarm"
        assertEquals(statePrompt, noOp.enrich(statePrompt))

        val contactPrompt = "send text to mom"
        assertEquals(contactPrompt, noOp.enrich(contactPrompt))

        assertEquals("", noOp.enrich(""))
        assertEquals("   ", noOp.enrich("   "))
    }

    @Test
    fun testRuleBasedIntentEnricherDirectInstantiation() {
        val ruleBased = RuleBasedIntentEnricher()
        val enriched = ruleBased.enrich("turn off morning alarm")
        assertTrue(enriched.contains("[Grounding: Time window between 05:00 AM and 11:59 AM]"))
        assertTrue(enriched.contains("[Grounding: Target elements with checked=true or toggle=on to switch off]"))
    }

    @Test
    fun testRuleBasedIntentEnricherCustomContactResolver() {
        val enricher = RuleBasedIntentEnricher(
            customContactResolver = { alias ->
                if (alias == "dad") "Dad Neal" else null
            }
        )
        val enriched = enricher.enrich("send text to dad")
        assertTrue(enriched.contains("[Grounding: Contact 'dad' resolved to 'Dad Neal']"))
    }

    @Test
    fun testRuleBasedIntentEnricherIdempotency() {
        val ruleBased = RuleBasedIntentEnricher()
        val prompt = "turn off morning alarm"
        val once = ruleBased.enrich(prompt)
        val twice = ruleBased.enrich(once)
        assertEquals(once, twice)
    }

    @Test
    fun testIntentEnricherModulePluggabilityWithNoOp() {
        IntentEnricherModule.current = NoOpIntentEnricher()
        assertTrue(IntentEnricherModule.current is NoOpIntentEnricher)
        assertTrue(IntentEnricher.current is NoOpIntentEnricher)

        val prompt = "delete morning alarms"
        val enriched = IntentEnricher.enrich(prompt)
        assertEquals(prompt, enriched)
        assertFalse(enriched.contains("Grounding Constraints"))
    }

    @Test
    fun testIntentEnricherModulePluggabilityWithCustomImplementation() {
        val custom = object : IntentEnricher {
            override fun enrich(userPrompt: String, context: android.content.Context?): String {
                return "$userPrompt [CustomGrounding]"
            }
        }
        IntentEnricherModule.current = custom
        assertEquals("open camera [CustomGrounding]", IntentEnricher.enrich("open camera"))
    }

    @Test
    fun testIntentEnricherModuleResetRestoresRuleBased() {
        IntentEnricherModule.current = NoOpIntentEnricher()
        assertEquals("delete morning alarms", IntentEnricher.enrich("delete morning alarms"))

        IntentEnricherModule.reset()
        assertTrue(IntentEnricherModule.current is RuleBasedIntentEnricher)
        val enriched = IntentEnricher.enrich("delete morning alarms")
        assertTrue(enriched.contains("[Grounding: Time window between 05:00 AM and 11:59 AM]"))
    }

    @Test
    fun testIntentEnricherRegistryAlias() {
        val previous = IntentEnricherRegistry.current
        assertTrue(previous is RuleBasedIntentEnricher)

        IntentEnricherRegistry.current = NoOpIntentEnricher()
        assertEquals(IntentEnricherRegistry.current, IntentEnricherModule.current)
    }

    @Test
    fun testContactAliasDeduplicationForSameContact() {
        val prompt = "call my mom or mother"
        val enriched = IntentEnricher.enrich(
            userPrompt = prompt,
            contactResolver = { alias ->
                if (alias == "mom" || alias == "mother") "Mom Neal" else null
            }
        )
        val occurrences = enriched.split("Mom Neal").size - 1
        assertEquals(1, occurrences)
    }

    @Test
    fun testRuleBasedIntentEnricherFallbackWhenCustomResolverReturnsNull() {
        // When contactResolver returns a value, use it; when null, does not crash with null context
        val enricher = RuleBasedIntentEnricher(
            customContactResolver = { alias ->
                if (alias == "boss") "Director John" else null
            }
        )
        val enriched = enricher.enrich("send message to dad", context = null)
        assertFalse(enriched.contains("Grounding Constraints:"))
        assertEquals("send message to dad", enriched)

        val enrichedBoss = enricher.enrich("send message to boss", context = null)
        assertTrue(enrichedBoss.contains("[Grounding: Contact 'boss' resolved to 'Director John']"))
    }
}
