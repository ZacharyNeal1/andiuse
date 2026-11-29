package agent.decision

import android.content.Context

/**
 * Runtime registry/factory for swappable [DecisionEngine] adapters.
 * Supports switching between `d1-2B` and `Ivonnet-0.8B` (or custom fine-tunes)
 * without restarting the app or orchestrator architecture.
 */
object DecisionEngineFactory {
    @Volatile
    private var activeEngine: DecisionEngine? = null

    @Synchronized
    fun getOrCreate(
        context: Context,
        spec: DecisionModelSpec = DecisionModelManager.getSelectedModel(context)
    ): DecisionEngine {
        val existing = activeEngine
        if (existing != null && existing.modelSpec == spec) {
            return existing
        }
        existing?.close()
        val created = when (spec.family) {
            DecisionModelFamily.D1_2B -> D1DecisionEngineAdapter(context, spec)
            DecisionModelFamily.IVONNET_0_8B -> IvonnetDecisionEngineAdapter(context, spec)
        }
        activeEngine = created
        return created
    }

    @Synchronized
    fun release() {
        activeEngine?.close()
        activeEngine = null
    }
}
