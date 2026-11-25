package agent.stabilizer

import agent.model.SemanticNode
import android.graphics.Rect
import org.junit.Assert.*
import org.junit.Test

class UiStabilizerTest {

    private fun makeNode(
        id: Int,
        resId: String?,
        className: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        isChecked: Boolean = false,
        isEnabled: Boolean = true
    ): SemanticNode {
        val r = Rect()
        r.left = left
        r.top = top
        r.right = right
        r.bottom = bottom
        return SemanticNode(
            id = id,
            rawNode = null,
            resId = resId,
            className = className,
            text = null,
            contentDescription = null,
            bounds = r,
            isClickable = true,
            isEditable = false,
            isCheckable = false,
            isChecked = isChecked,
            isScrollable = false,
            isEnabled = isEnabled,
            isFocused = false,
            packageName = "com.test"
        )
    }

    @Test
    fun testStructuralHashIsDeterministicAcrossOrderings() {
        val node1 = makeNode(1, "button1", "android.widget.Button", 100, 200, 300, 260)
        val node2 = makeNode(2, "switch1", "android.widget.Switch", 400, 500, 600, 550)
        val node3 = makeNode(3, "edit1", "android.widget.EditText", 100, 100, 400, 150)

        val hashA = UiStabilizer.computeStructuralHash("com.test", "MainActivity", listOf(node1, node2, node3))
        val hashB = UiStabilizer.computeStructuralHash("com.test", "MainActivity", listOf(node3, node1, node2))
        val hashC = UiStabilizer.computeStructuralHash("com.test", "MainActivity", listOf(node2, node3, node1))

        assertEquals("Hash must be identical regardless of input order", hashA, hashB)
        assertEquals("Hash must be identical regardless of input order", hashB, hashC)
    }

    @Test
    fun testStructuralHashQuantizationIgnoresSubPixelAnd1pxJitter() {
        // Quantization is grid 20px: left / 20, top / 20
        // (102, 201) and (105, 204) both map to 100/20=5, 200/20=10
        val nodeNormal = makeNode(1, "button1", "android.widget.Button", 100, 200, 300, 260)
        val nodeJittered = makeNode(1, "button1", "android.widget.Button", 102, 201, 303, 262)

        val hashNormal = UiStabilizer.computeStructuralHash("com.test", "MainActivity", listOf(nodeNormal))
        val hashJittered = UiStabilizer.computeStructuralHash("com.test", "MainActivity", listOf(nodeJittered))

        assertEquals("1-2px layout jitter within the same 20px cell must produce identical structural hash", hashNormal, hashJittered)

        // But crossing a 20px boundary produces a different hash
        val nodeMoved = makeNode(1, "button1", "android.widget.Button", 160, 260, 360, 320)
        val hashMoved = UiStabilizer.computeStructuralHash("com.test", "MainActivity", listOf(nodeMoved))

        assertNotEquals("Movement across 20px cells must produce a different structural hash", hashNormal, hashMoved)
    }

    @Test
    fun testStructuralHashChangesOnStateChange() {
        val nodeOff = makeNode(1, "switch1", "android.widget.Switch", 100, 200, 300, 260, isChecked = false)
        val nodeOn = makeNode(1, "switch1", "android.widget.Switch", 100, 200, 300, 260, isChecked = true)

        val hashOff = UiStabilizer.computeStructuralHash("com.test", "MainActivity", listOf(nodeOff))
        val hashOn = UiStabilizer.computeStructuralHash("com.test", "MainActivity", listOf(nodeOn))

        assertNotEquals("Hash must change when isChecked changes", hashOff, hashOn)
    }
}
