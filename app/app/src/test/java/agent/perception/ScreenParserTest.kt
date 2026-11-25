package agent.perception

import android.graphics.Rect
import agent.model.SemanticNode
import agent.supervisor.SelfHealingSupervisor
import org.junit.Assert.*
import org.junit.Test

class ScreenParserTest {

    @Test
    fun testListRowGroupingCollapsesFragmentedNodes() {
        val supervisor = SelfHealingSupervisor()
        val allNodes = mutableListOf<SemanticNode>()

        // Root container
        val root = SemanticNode(
            id = 1,
            resId = "root",
            className = "android.widget.FrameLayout",
            text = null,
            contentDescription = null,
            bounds = Rect(0, 0, 1080, 2400),
            isClickable = false,
            isEditable = false,
            isCheckable = false,
            isChecked = false,
            isScrollable = false,
            isEnabled = true,
            isFocused = false,
            packageName = "com.google.android.apps.messaging"
        )
        allNodes.add(root)

        // Top bar search button
        val searchBtn = SemanticNode(
            id = 2,
            resId = "search_btn",
            className = "android.widget.Button",
            text = null,
            contentDescription = "Search messages",
            bounds = Rect(800, 100, 950, 200),
            isClickable = true,
            isEditable = false,
            isCheckable = false,
            isChecked = false,
            isScrollable = false,
            isEnabled = true,
            isFocused = false,
            packageName = "com.google.android.apps.messaging",
            parent = root
        )
        root.children.add(searchBtn)
        allNodes.add(searchBtn)

        // RecyclerView list
        val recyclerView = SemanticNode(
            id = 3,
            resId = "list",
            className = "androidx.recyclerview.widget.RecyclerView",
            text = null,
            contentDescription = "Conversation list",
            bounds = Rect(0, 220, 1080, 2300),
            isClickable = false,
            isEditable = false,
            isCheckable = false,
            isChecked = false,
            isScrollable = true,
            isEnabled = true,
            isFocused = false,
            packageName = "com.google.android.apps.messaging",
            parent = root
        )
        root.children.add(recyclerView)
        allNodes.add(recyclerView)

        // Helper to add a message row
        fun addConversationRow(
            rowId: Int,
            topY: Int,
            contact: String,
            snippet: String,
            timestamp: String,
            unread: String? = null
        ): SemanticNode {
            val row = SemanticNode(
                id = rowId,
                resId = "swipeableContainer",
                className = "android.view.ViewGroup",
                text = null,
                contentDescription = null,
                bounds = Rect(0, topY, 1080, topY + 180),
                isClickable = true,
                isEditable = false,
                isCheckable = false,
                isChecked = false,
                isScrollable = false,
                isEnabled = true,
                isFocused = false,
                packageName = "com.google.android.apps.messaging",
                parent = recyclerView
            )
            recyclerView.children.add(row)
            allNodes.add(row)

            val nameNode = SemanticNode(
                id = rowId + 1,
                resId = "conversation_name",
                className = "android.widget.TextView",
                text = contact,
                contentDescription = null,
                bounds = Rect(150, topY + 10, 500, topY + 70),
                isClickable = false,
                isEditable = false,
                isCheckable = false,
                isChecked = false,
                isScrollable = false,
                isEnabled = true,
                isFocused = false,
                packageName = "com.google.android.apps.messaging",
                parent = row
            )
            row.children.add(nameNode)
            allNodes.add(nameNode)

            val snippetNode = SemanticNode(
                id = rowId + 2,
                resId = "conversation_snippet",
                className = "android.widget.TextView",
                text = snippet,
                contentDescription = null,
                bounds = Rect(150, topY + 80, 800, topY + 160),
                isClickable = false,
                isEditable = false,
                isCheckable = false,
                isChecked = false,
                isScrollable = false,
                isEnabled = true,
                isFocused = false,
                packageName = "com.google.android.apps.messaging",
                parent = row
            )
            row.children.add(snippetNode)
            allNodes.add(snippetNode)

            val timeNode = SemanticNode(
                id = rowId + 3,
                resId = "conversation_timestamp",
                className = "android.widget.TextView",
                text = timestamp,
                contentDescription = null,
                bounds = Rect(850, topY + 10, 1000, topY + 60),
                isClickable = false,
                isEditable = false,
                isCheckable = false,
                isChecked = false,
                isScrollable = false,
                isEnabled = true,
                isFocused = false,
                packageName = "com.google.android.apps.messaging",
                parent = row
            )
            row.children.add(timeNode)
            allNodes.add(timeNode)

            if (unread != null) {
                val unreadNode = SemanticNode(
                    id = rowId + 4,
                    resId = "unread_badge",
                    className = "android.widget.TextView",
                    text = unread,
                    contentDescription = null,
                    bounds = Rect(950, topY + 80, 1000, topY + 140),
                    isClickable = false,
                    isEditable = false,
                    isCheckable = false,
                    isChecked = false,
                    isScrollable = false,
                    isEnabled = true,
                    isFocused = false,
                    packageName = "com.google.android.apps.messaging",
                    parent = row
                )
                row.children.add(unreadNode)
                allNodes.add(unreadNode)
            }

            return row
        }

        // Add 6 rows
        addConversationRow(10, 240, "Balcfd Balaclava", "You: ah oaky i love you", "28 min")
        addConversationRow(20, 420, "Dad", "You: Test", "Sat")
        addConversationRow(30, 600, "Miles Olen", "You: I'm at the e", "Draft")
        addConversationRow(40, 780, "Mom Neal", "Remember the gym on campus is FREE!!!", "Sat", "1")
        addConversationRow(50, 960, "Father Neal", "You: Image", "Sat")
        addConversationRow(60, 1140, "Ballista Stafford", "Image", "Sat", "2")

        val snapshot = ScreenParser.buildPerceptionSnapshot(
            windowPackageName = "com.google.android.apps.messaging",
            windowTitle = "Messages",
            allNodes = allNodes,
            imeActive = false,
            imeBounds = null,
            displayWidth = 1080,
            displayHeight = 2400,
            supervisor = supervisor
        )

        // Verify row containers
        assertEquals(6, snapshot.rowContainers.size)
        assertEquals(10, snapshot.rowContainers[0].id)
        assertEquals("Balcfd Balaclava | You: ah oaky i love you | 28 min", snapshot.rowContainers[0].label)
        assertEquals("Mom Neal | Remember the gym on campus is FREE!!! | Sat | 1", snapshot.rowContainers[3].label)

        // Verify prompt representation format
        val prompt = snapshot.promptRepresentation
        assertTrue(prompt.contains("[ID: 10] Row (clickable): \"Balcfd Balaclava | You: ah oaky i love you | 28 min\""))
        assertTrue(prompt.contains("[ID: 20] Row (clickable): \"Dad | You: Test | Sat\""))
        assertTrue(prompt.contains("[ID: 40] Row (clickable): \"Mom Neal | Remember the gym on campus is FREE!!! | Sat | 1\""))
        assertTrue(prompt.contains("[ID: 60] Row (clickable): \"Ballista Stafford | Image | Sat | 2\""))

        // Verify fragmented children are NOT printed individually
        assertFalse(prompt.contains("conversation_name"))
        assertFalse(prompt.contains("conversation_snippet"))
        assertFalse(prompt.contains("conversation_timestamp"))

        // Verify standalone button is included
        assertTrue(prompt.contains("[ID: 2] Button \"Search messages\""))

        // Readability and interactive nodes (6 rows + 1 search button + 1 scrollable RecyclerView)
        assertEquals(8, snapshot.totalInteractiveNodes)
        assertEquals(8, snapshot.labeledInteractiveNodes)
        assertEquals(1.0f, snapshot.readabilityScore, 0.001f)

        // Verify auto-vision gating condition
        val autoVisionDisabled = snapshot.labeledInteractiveNodes >= 5 && snapshot.readabilityScore >= 0.75f
        assertTrue(autoVisionDisabled)
    }

    @Test
    fun testTop45Capping() {
        val supervisor = SelfHealingSupervisor()
        val allNodes = mutableListOf<SemanticNode>()

        val root = SemanticNode(
            id = 1,
            resId = "root",
            className = "android.widget.FrameLayout",
            text = null,
            contentDescription = null,
            bounds = Rect(0, 0, 1080, 2400),
            isClickable = false,
            isEditable = false,
            isCheckable = false,
            isChecked = false,
            isScrollable = false,
            isEnabled = true,
            isFocused = false,
            packageName = "com.test.app"
        )
        allNodes.add(root)

        // Create 60 standalone interactive buttons
        for (i in 2..61) {
            val btn = SemanticNode(
                id = i,
                resId = "btn_$i",
                className = "android.widget.Button",
                text = "Button $i",
                contentDescription = null,
                bounds = Rect(10, (i - 2) * 35, 200, (i - 2) * 35 + 30),
                isClickable = true,
                isEditable = false,
                isCheckable = false,
                isChecked = false,
                isScrollable = false,
                isEnabled = true,
                isFocused = false,
                packageName = "com.test.app",
                parent = root
            )
            root.children.add(btn)
            allNodes.add(btn)
        }

        val snapshot = ScreenParser.buildPerceptionSnapshot(
            windowPackageName = "com.test.app",
            windowTitle = "Test App",
            allNodes = allNodes,
            imeActive = false,
            imeBounds = null,
            displayWidth = 1080,
            displayHeight = 2400,
            supervisor = supervisor
        )

        val prompt = snapshot.promptRepresentation
        assertTrue(prompt.contains("[ID: 2] Button \"Button 2\""))
        assertTrue(prompt.contains("[ID: 46] Button \"Button 46\""))
        // 45 elements shown, rest omitted
        assertTrue(prompt.contains("15 lower-priority elements omitted"))
    }
}
