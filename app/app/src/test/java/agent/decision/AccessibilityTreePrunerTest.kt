package agent.decision

import agent.model.PerceptionSnapshot
import agent.model.SemanticNode
import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AccessibilityTreePrunerTest {

    private fun makeNode(
        id: Int,
        label: String,
        clickable: Boolean = true,
        scrollable: Boolean = false,
        dead: Boolean = false
    ): SemanticNode = SemanticNode(
        id = id,
        rawNode = null,
        resId = "btn_$id",
        className = "android.widget.Button",
        text = label,
        contentDescription = null,
        bounds = Rect(0, id * 50, 200, id * 50 + 40),
        isClickable = clickable,
        isEditable = false,
        isCheckable = false,
        isChecked = false,
        isScrollable = scrollable,
        isEnabled = true,
        isFocused = false,
        packageName = "com.example.app",
        isDeadNode = dead
    )

    @Test
    fun `prune maps interactive nodes to compact 1-based indices within token budget`() {
        val nodes = listOf(
            makeNode(10, "Settings"),
            makeNode(20, "Alarms"),
            makeNode(30, "ScrollList", clickable = false, scrollable = true)
        )
        val snapshot = PerceptionSnapshot(
            windowPackageName = "com.example.app",
            windowTitle = "Clock",
            readabilityScore = 1.0f,
            totalInteractiveNodes = 3,
            labeledInteractiveNodes = 3,
            nodes = nodes,
            nodeMap = nodes.associateBy { it.id },
            rowContainers = emptyList(),
            imeActive = false,
            imeBounds = null,
            structuralHash = "hash1",
            promptRepresentation = ""
        )

        val pruned = AccessibilityTreePruner.prune(snapshot, lastAttemptedNodeId = 10)
        assertEquals(3, pruned.indexedNodes.size)
        assertEquals(1, pruned.scrollableNodes.size)
        assertTrue(pruned.compactText.contains("[LAST_TRIED]"))
        assertTrue(pruned.tokenEstimate in 1..350)
    }

    @Test
    fun `gguf manifest inspector validates header and reports missing files`() {
        val missing = File("non_existent_readout.gguf")
        val missingInfo = GgufManifestInspector.inspect(missing)
        assertFalse(missingInfo.validMagic)

        val tmp = File.createTempFile("test_readout", ".gguf")
        try {
            RandomAccessFile(tmp, "rw").use { raf ->
                val buf = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                buf.putInt(0x46554747) // GGUF
                buf.putInt(3)          // version 3
                buf.putLong(4L)        // 4 tensors
                buf.putLong(12L)       // 12 metadata kv
                raf.write(buf.array())
            }
            val info = GgufManifestInspector.inspect(tmp)
            assertTrue(info.validMagic)
            assertEquals(3, info.version)
            assertEquals(4L, info.tensorCount)
            assertEquals(12L, info.metadataKvCount)
        } finally {
            tmp.delete()
        }
    }
}
