package agent.perception

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import agent.model.PerceptionSnapshot
import agent.model.RowContainer
import agent.model.SemanticNode
import agent.stabilizer.UiStabilizer
import agent.supervisor.SelfHealingSupervisor

object ScreenParser {

    fun parse(
        service: AccessibilityService,
        supervisor: SelfHealingSupervisor
    ): PerceptionSnapshot {
        val displayMetrics = service.resources.displayMetrics
        val displayArea = (displayMetrics.widthPixels * displayMetrics.heightPixels).toLong()

        val rawWindows = try {
            service.windows
        } catch (_: Exception) {
            emptyList<AccessibilityWindowInfo>()
        }

        // Sort descending by layer (highest layer on top)
        val sortedWindows = rawWindows.sortedByDescending { it.layer }

        // Find active IME (soft keyboard)
        var imeActive = false
        var imeBounds: Rect? = null
        for (win in sortedWindows) {
            if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                imeActive = true
                val r = Rect()
                win.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0) {
                    imeBounds = r
                }
                break
            }
        }

        // Filter out windows belonging to our own package
        val ourPackage = service.packageName.orEmpty()
        val nonIgnoredWindows = sortedWindows.filter { win ->
            val winPkg = win.root?.packageName?.toString().orEmpty()
            winPkg != ourPackage && win.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD
        }

        // Modal Dialog Isolation:
        // Among TYPE_APPLICATION and TYPE_SYSTEM windows, if the top-most window is focused
        // and is a modal dialog (bounds area < 85% of display area, or title/class indicates Dialog/modal),
        // parse ONLY that top modal window.
        val candidateWindows = nonIgnoredWindows.filter {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM
        }

        val topWindow = candidateWindows.firstOrNull()
        val isTopModal = if (topWindow != null) {
            val winRect = Rect()
            topWindow.getBoundsInScreen(winRect)
            val winArea = winRect.width().toLong() * winRect.height().toLong()
            val titleStr = topWindow.title?.toString().orEmpty()
            val rootClass = topWindow.root?.className?.toString().orEmpty()

            val isModalArea = winArea > 0 && winArea < (displayArea * 0.85).toLong()
            val isModalTitle = titleStr.contains("Dialog", ignoreCase = true) ||
                    titleStr.contains("Alert", ignoreCase = true) ||
                    rootClass.contains("Dialog", ignoreCase = true) ||
                    rootClass.contains("AlertDialog", ignoreCase = true)

            topWindow.isFocused && (isModalArea || isModalTitle)
        } else false

        val windowsToParse: List<AccessibilityWindowInfo> = if (topWindow != null) {
            if (isTopModal) {
                listOf(topWindow)
            } else {
                val appWindows = candidateWindows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                val otherWindows = candidateWindows.filter { it.type != AccessibilityWindowInfo.TYPE_APPLICATION }
                appWindows + otherWindows
            }
        } else {
            emptyList()
        }

        val appWindow = candidateWindows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val primaryWindow = if (isTopModal) topWindow else (appWindow
            ?: candidateWindows.firstOrNull { it.isFocused }
            ?: topWindow)
        val windowPackageName = primaryWindow?.root?.packageName?.toString()
            ?: service.rootInActiveWindow?.packageName?.toString().orEmpty()
        val windowTitle = primaryWindow?.title?.toString().orEmpty()

        // Extract nodes
        var nextId = 1
        val allNodes = mutableListOf<SemanticNode>()

        fun extractHierarchy(raw: AccessibilityNodeInfo, parent: SemanticNode?): SemanticNode? {
            // Aggressive pruning: skip invisible views and views belonging to our package
            if (!raw.isVisibleToUser) {
                return null
            }
            if (raw.packageName?.toString() == ourPackage) {
                return null
            }

            val bounds = Rect()
            raw.getBoundsInScreen(bounds)
            if (bounds.width() <= 0 || bounds.height() <= 0) {
                return null
            }
            if (bounds.right <= 0 || bounds.bottom <= 0 ||
                bounds.left >= displayMetrics.widthPixels || bounds.top >= displayMetrics.heightPixels) {
                return null
            }

            val rawResId = raw.viewIdResourceName
            val strippedResId = rawResId?.substringAfter(":id/")?.substringAfter("/") ?: rawResId

            val node = SemanticNode(
                id = nextId++,
                rawNode = raw,
                resId = strippedResId,
                className = raw.className?.toString(),
                text = raw.text?.toString()?.takeIf { it.isNotBlank() },
                contentDescription = raw.contentDescription?.toString()?.takeIf { it.isNotBlank() },
                bounds = bounds,
                isClickable = raw.isClickable,
                isEditable = raw.isEditable,
                isCheckable = raw.isCheckable,
                isChecked = raw.isChecked,
                isScrollable = raw.isScrollable,
                isEnabled = raw.isEnabled,
                isFocused = raw.isFocused,
                packageName = raw.packageName?.toString(),
                parent = parent
            )
            allNodes.add(node)

            for (i in 0 until raw.childCount) {
                val rawChild = raw.getChild(i) ?: continue
                val child = extractHierarchy(rawChild, node)
                if (child != null) {
                    node.children.add(child)
                }
            }
            return node
        }

        if (windowsToParse.isNotEmpty()) {
            for (win in windowsToParse) {
                val root = win.root ?: continue
                extractHierarchy(root, null)
            }
        } else {
            service.rootInActiveWindow?.let { extractHierarchy(it, null) }
        }

        val dominantPackage = allNodes.asSequence()
            .filter { it.isInteractive }
            .mapNotNull { it.packageName }
            .filter { it != ourPackage && it != "com.android.systemui" }
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }?.key
            ?: windowPackageName

        val appLabel = try {
            val pm = service.packageManager
            val appInfo = pm.getApplicationInfo(dominantPackage, 0)
            pm.getApplicationLabel(appInfo).toString()
        } catch (_: Exception) {
            ""
        }
        val resolvedTitle = when {
            appLabel.isNotBlank() && windowTitle.isNotBlank() && !windowTitle.contains(appLabel, ignoreCase = true) -> "$appLabel - $windowTitle"
            appLabel.isNotBlank() -> appLabel
            windowTitle.isNotBlank() -> windowTitle
            else -> dominantPackage
        }

        return buildPerceptionSnapshot(
            windowPackageName = dominantPackage,
            windowTitle = resolvedTitle,
            allNodes = allNodes,
            imeActive = imeActive,
            imeBounds = imeBounds,
            displayWidth = displayMetrics.widthPixels,
            displayHeight = displayMetrics.heightPixels,
            isModalDialog = isTopModal,
            supervisor = supervisor
        )
    }

    fun buildPerceptionSnapshot(
        windowPackageName: String,
        windowTitle: String,
        allNodes: List<SemanticNode>,
        imeActive: Boolean,
        imeBounds: Rect?,
        displayWidth: Int,
        displayHeight: Int,
        isModalDialog: Boolean = false,
        supervisor: SelfHealingSupervisor
    ): PerceptionSnapshot {
        val genericDescriptions = setOf(
            "conversation icon", "avatar", "profile picture", "profile icon", "image", "icon"
        )

        fun collectAllText(node: SemanticNode): List<String> {
            val list = mutableListOf<String>()
            val text = node.text?.trim()
            if (!text.isNullOrBlank()) {
                list.add(text)
            } else {
                val desc = node.contentDescription?.trim()
                if (!desc.isNullOrBlank() && desc.lowercase() !in genericDescriptions) {
                    list.add(desc)
                }
            }
            val sortedChildren = node.children.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
            for (child in sortedChildren) {
                list.addAll(collectAllText(child))
            }
            return list
        }

        fun collectNonInteractiveText(node: SemanticNode): List<String> {
            val result = mutableListOf<String>()
            for (child in node.children) {
                if (!child.isInteractive) {
                    val label = when {
                        !child.text.isNullOrBlank() -> child.text.trim()
                        !child.contentDescription.isNullOrBlank() -> child.contentDescription.trim()
                        else -> null
                    }
                    if (label != null && label.lowercase() !in genericDescriptions) {
                        result.add(label)
                    }
                    result.addAll(collectNonInteractiveText(child))
                }
            }
            return result
        }

        // Bottom-up text absorption for standalone interactive nodes
        for (node in allNodes) {
            if (node.isInteractive && node.text.isNullOrBlank() && node.contentDescription.isNullOrBlank()) {
                val absorbed = collectNonInteractiveText(node).distinct().filter { it.isNotBlank() }
                if (absorbed.isNotEmpty()) {
                    node.absorbedText = absorbed.joinToString(" | ")
                }
            }
        }

        // Compute Structural Hash
        val interactiveNodes = allNodes.filter { it.isInteractive }
        val structuralHash = UiStabilizer.computeStructuralHash(
            packageName = windowPackageName,
            windowTitle = windowTitle,
            interactiveNodes = interactiveNodes
        )

        // Check Dead Nodes via Supervisor
        for (node in allNodes) {
            if (supervisor.isDeadNode(structuralHash, node)) {
                node.isDeadNode = true
            }
        }

        // List item row grouping
        val rowContainers = mutableListOf<RowContainer>()
        val groupedNodeIds = mutableSetOf<Int>()
        val maxRowHeight = if (displayHeight > 0) (displayHeight * 0.45f).toInt() else 1000

        fun isListContainer(node: SemanticNode): Boolean {
            val cls = node.className.orEmpty()
            val res = node.resId.orEmpty()
            return cls.contains("RecyclerView") ||
                    cls.contains("ListView") ||
                    cls.contains("GridView") ||
                    cls.contains("LazyColumn") ||
                    cls.contains("LazyVerticalGrid") ||
                    res.contains("list", ignoreCase = true) ||
                    res.contains("recycler", ignoreCase = true) ||
                    (node.isScrollable && node.children.size >= 2)
        }

        fun isReasonableRow(node: SemanticNode): Boolean {
            val h = if (node.bounds.height() > 0) node.bounds.height() else (node.bounds.bottom - node.bounds.top)
            return h <= 0 || h <= maxRowHeight
        }

        val listContainers = allNodes.filter { isListContainer(it) }
        val candidateRows = mutableListOf<SemanticNode>()

        for (list in listContainers) {
            for (child in list.children) {
                if (isReasonableRow(child)) {
                    candidateRows.add(child)
                }
            }
        }

        // Also detect standalone row containers (e.g. settings rows or cards)
        for (node in allNodes) {
            if (node in candidateRows || candidateRows.any { isAncestor(it, node) } || node.id in groupedNodeIds) continue
            val resLower = node.resId?.lowercase().orEmpty()
            if (resLower.contains("navigation_bar") || resLower.contains("tab_menu") || resLower.contains("bottom_nav")) continue
            if (isReasonableRow(node) && node.children.isNotEmpty()) {
                val hasInteractive = node.isInteractive || node.children.any { it.isInteractive }
                val hasText = collectAllText(node).isNotEmpty()
                val isRowRes = node.resId?.let { r ->
                    r.contains("container", ignoreCase = true) ||
                    r.contains("row", ignoreCase = true) ||
                    r.contains("item", ignoreCase = true) ||
                    r.contains("card", ignoreCase = true) ||
                    r.contains("swipeable", ignoreCase = true)
                } ?: false
                if (hasInteractive && hasText && (node.isClickable || isRowRes)) {
                    candidateRows.add(node)
                }
            }
        }

        fun markAllDescendants(n: SemanticNode) {
            groupedNodeIds.add(n.id)
            for (c in n.children) {
                markAllDescendants(c)
            }
        }

        for (rowNode in candidateRows) {
            if (rowNode.id in groupedNodeIds) continue

            val rawTexts = collectAllText(rowNode)
            val dedupTexts = mutableListOf<String>()
            for (t in rawTexts) {
                if (dedupTexts.isEmpty() || dedupTexts.last() != t) {
                    dedupTexts.add(t)
                }
            }
            val combinedLabel = dedupTexts.joinToString(" | ")
            if (combinedLabel.isBlank()) continue

            // Determine target clickable ID: row itself if clickable, else first clickable descendant, else row ID
            val childInteractive = mutableListOf<SemanticNode>()
            fun findInteractive(n: SemanticNode) {
                if (n.isInteractive) childInteractive.add(n)
                for (c in n.children) findInteractive(c)
            }
            findInteractive(rowNode)

            val primaryClickable = if (rowNode.isClickable) rowNode else childInteractive.firstOrNull { it.isClickable } ?: rowNode
            val targetId = primaryClickable.id
            val otherInteractive = childInteractive.filter { it.id != targetId }

            val row = RowContainer(
                id = targetId,
                label = combinedLabel,
                bounds = rowNode.bounds,
                rowNode = rowNode,
                interactiveChildren = otherInteractive
            )
            rowContainers.add(row)
            markAllDescendants(rowNode)
        }

        val standaloneInteractive = interactiveNodes.filter { it.id !in groupedNodeIds }

        // Readability Score
        val totalInteractive = rowContainers.size + standaloneInteractive.size
        val labeledInteractive = rowContainers.count { it.label.isNotBlank() } +
                standaloneInteractive.count { it.effectiveLabel.isNotBlank() }
        val readabilityScore = if (totalInteractive == 0) 0.0f else labeledInteractive.toFloat() / totalInteractive.toFloat()

        // Build Prompt Representation
        val promptBuilder = StringBuilder()
        promptBuilder.append("Active Package: $windowPackageName")
        if (windowTitle.isNotBlank()) promptBuilder.append(" ($windowTitle)")
        promptBuilder.append("\nKeyboard: ").append(if (imeActive) "VISIBLE (bounds=$imeBounds)" else "HIDDEN")
        promptBuilder.append("\nInteractive Elements:\n")

        val formattedElements = mutableListOf<String>()

        // Format grouped rows
        for (row in rowContainers) {
            val deadTag = if (row.rowNode?.isDeadNode == true) " [DEAD_NODE_DO_NOT_TAP]" else ""
            val childActionsSuffix = if (row.interactiveChildren.isNotEmpty()) {
                " [child_actions: " + row.interactiveChildren.joinToString(", ") {
                    val desc = it.effectiveLabel.ifBlank { it.className?.substringAfterLast('.') ?: "Action" }
                    val checkedInfo = if (it.isCheckable) " | checked=${it.isChecked}" else ""
                    "ID: ${it.id} ($desc$checkedInfo)"
                } + "]"
            } else ""

            formattedElements.add("[ID: ${row.id}$deadTag] Row (clickable): \"${row.label}\"$childActionsSuffix")
        }

        val (navTabs, nonNavControls) = standaloneInteractive.partition { node ->
            val res = node.resId?.lowercase().orEmpty()
            val cls = node.className?.lowercase().orEmpty()
            res.contains("navigation_bar") || res.contains("tab_menu") || res.contains("bottom_nav") ||
            res.contains("tab_bar") || cls.contains("bottomnavigation") || cls.contains("tabitem")
        }

        val (appBarControls, inScreenControls) = nonNavControls.partition { node ->
            val res = node.resId?.lowercase().orEmpty()
            res.contains("overflow_action_button") ||
            res.contains("action_menu_item") ||
            node.effectiveLabel.equals("More options", ignoreCase = true)
        }

        // Prioritize action buttons (Button, FloatingActionButton, or resId/text with action keywords)
        val sortedStandalone = inScreenControls.sortedWith(
            compareByDescending<SemanticNode> {
                val isActionBtn = it.className?.contains("Button", ignoreCase = true) == true ||
                        it.resId?.contains("button", ignoreCase = true) == true ||
                        it.resId?.contains("delete", ignoreCase = true) == true ||
                        it.resId?.contains("send", ignoreCase = true) == true ||
                        it.effectiveLabel.equals("Delete", ignoreCase = true) ||
                        it.effectiveLabel.equals("Send", ignoreCase = true)
                isActionBtn
            }.thenBy { it.bounds.top }
        )

        // Format standalone interactive nodes
        for (node in sortedStandalone) {
            val deadTag = if (node.isDeadNode) " [DEAD_NODE_DO_NOT_TAP]" else ""
            val simpleClass = node.className?.substringAfterLast('.')?.ifBlank { "View" } ?: "View"
            val checkedInfo = if (node.isCheckable) " | checked=${node.isChecked}" else ""
            val resInfo = node.resId?.let { " | res_id=\"$it\"" }.orEmpty()
            val labelInfo = if (node.effectiveLabel.isNotBlank()) " \"${node.effectiveLabel}\"" else ""
            val editableInfo = if (node.isEditable) " | editable=true" else ""
            val scrollInfo = if (node.isScrollable) " | scrollable=true" else ""
            formattedElements.add("[ID: ${node.id}$deadTag] $simpleClass$labelInfo$checkedInfo$editableInfo$scrollInfo$resInfo | bounds=[${node.bounds.left},${node.bounds.top},${node.bounds.right},${node.bounds.bottom}]")
        }

        // Cap at top 45 highest-signal elements
        val cappedElements = formattedElements.take(45)
        for (elem in cappedElements) {
            promptBuilder.append(elem).append("\n")
        }
        if (formattedElements.size > 45) {
            promptBuilder.append("... (${formattedElements.size - 45} lower-priority elements omitted)\n")
        }

        if (navTabs.isNotEmpty()) {
            promptBuilder.append("\nNavigation Tabs (use ONLY to switch app sections):\n")
            for (tab in navTabs) {
                val deadTag = if (tab.isDeadNode) " [DEAD_NODE_DO_NOT_TAP]" else ""
                val label = if (tab.effectiveLabel.isNotBlank()) " \"${tab.effectiveLabel}\"" else ""
                promptBuilder.append("[ID: ${tab.id}$deadTag] Tab$label | res_id=\"${tab.resId.orEmpty()}\"\n")
            }
        }

        if (appBarControls.isNotEmpty()) {
            promptBuilder.append("\nApp Bar Menus (do NOT tap unless specifically navigating app menus):\n")
            for (ctl in appBarControls) {
                val deadTag = if (ctl.isDeadNode) " [DEAD_NODE_DO_NOT_TAP]" else ""
                val label = if (ctl.effectiveLabel.isNotBlank()) " \"${ctl.effectiveLabel}\"" else ""
                promptBuilder.append("[ID: ${ctl.id}$deadTag] Menu$label | res_id=\"${ctl.resId.orEmpty()}\"\n")
            }
        }

        val nodeMap = allNodes.associateBy { it.id }

        return PerceptionSnapshot(
            windowPackageName = windowPackageName,
            windowTitle = windowTitle,
            readabilityScore = readabilityScore,
            totalInteractiveNodes = totalInteractive,
            labeledInteractiveNodes = labeledInteractive,
            nodes = allNodes,
            nodeMap = nodeMap,
            rowContainers = rowContainers,
            imeActive = imeActive,
            imeBounds = imeBounds,
            structuralHash = structuralHash,
            promptRepresentation = promptBuilder.toString(),
            isModalDialog = isModalDialog
        )
    }

    private fun isAncestor(ancestor: SemanticNode, node: SemanticNode): Boolean {
        var current: SemanticNode? = node.parent
        while (current != null) {
            if (current == ancestor) return true
            current = current.parent
        }
        return false
    }
}
