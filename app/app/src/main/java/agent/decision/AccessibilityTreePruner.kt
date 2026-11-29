package agent.decision

import agent.model.PerceptionSnapshot
import agent.model.SemanticNode

data class PrunedUiTree(
    val compactText: String,
    val indexedNodes: List<SemanticNode>,
    val scrollableNodes: List<SemanticNode>,
    val nodeIdToCompactIndex: Map<Int, Int>,
    val compactIndexToNode: Map<Int, SemanticNode>,
    val tokenEstimate: Int
)

/**
 * Prunes a [PerceptionSnapshot] into a compact, indexed representation `[1..N]`
 * targeting ~150-300 tokens for fast single-pass decision model evaluation.
 */
object AccessibilityTreePruner {
    private const val MAX_INTERACTIVE_NODES = 24
    private const val MAX_CHARS = 1100

    fun prune(
        snapshot: PerceptionSnapshot,
        lastAttemptedNodeId: Int? = null
    ): PrunedUiTree {
        val candidates = snapshot.nodes.filter { node ->
            (node.isInteractive || node.effectiveLabel.isNotBlank()) &&
                (node.isInteractive || node.isCheckable || node.isEditable)
        }.ifEmpty {
            snapshot.interactiveNodes
        }

        val prioritized = candidates
            .sortedWith(
                compareByDescending<SemanticNode> { !it.isDeadNode }
                    .thenByDescending { it.effectiveLabel.isNotBlank() }
                    .thenBy { it.bounds.top / 40 }
                    .thenBy { it.bounds.left / 40 }
            )
            .take(MAX_INTERACTIVE_NODES)

        val scrollable = prioritized.filter { it.isScrollable }
            .ifEmpty { snapshot.nodes.filter { it.isScrollable }.take(4) }

        val idToIdx = LinkedHashMap<Int, Int>(prioritized.size)
        val idxToNode = LinkedHashMap<Int, SemanticNode>(prioritized.size)

        val sb = StringBuilder()
        sb.append("APP: ").append(snapshot.windowTitle.ifBlank { snapshot.windowPackageName })
        if (snapshot.imeActive) sb.append(" [IME]")
        if (snapshot.isModalDialog) sb.append(" [DIALOG]")
        sb.append("\n")

        for ((i, node) in prioritized.withIndex()) {
            val idx = i + 1
            idToIdx[node.id] = idx
            idxToNode[idx] = node

            val role = when {
                node.isEditable -> "input"
                node.isCheckable -> if (node.isChecked) "checked" else "unchecked"
                node.isScrollable && !node.isClickable -> "scroll"
                else -> "btn"
            }
            val label = node.effectiveLabel
                .ifBlank { node.resId ?: node.className?.substringAfterLast('.') ?: "unlabeled" }
                .replace("\n", " ")
                .take(42)

            val flags = buildString {
                if (node.id == lastAttemptedNodeId) append(" [LAST_TRIED]")
                if (node.isDeadNode) append(" [DEAD]")
                if (!node.isEnabled) append(" [DISABLED]")
            }
            val line = "[$idx] $role \"$label\"$flags\n"
            if (sb.length + line.length > MAX_CHARS) break
            sb.append(line)
        }

        val compact = sb.toString().trimEnd()
        val tokenEst = (compact.length + 3) / 4
        return PrunedUiTree(
            compactText = compact,
            indexedNodes = prioritized,
            scrollableNodes = scrollable,
            nodeIdToCompactIndex = idToIdx,
            compactIndexToNode = idxToNode,
            tokenEstimate = tokenEst
        )
    }
}
