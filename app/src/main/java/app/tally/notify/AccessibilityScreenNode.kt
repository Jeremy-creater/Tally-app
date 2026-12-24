package app.tally.notify

import android.view.accessibility.AccessibilityNodeInfo

/** 系统的节点对象 → [ScreenNode]。 */
class AccessibilityScreenNode(private val node: AccessibilityNodeInfo) : ScreenNode {
    override val packageName: String? get() = node.packageName?.toString()
    override val text: CharSequence? get() = node.text
    override val description: CharSequence? get() = node.contentDescription
    override val visible: Boolean get() = node.isVisibleToUser
    override val childCount: Int get() = node.childCount
    override fun child(index: Int): ScreenNode? = node.getChild(index)?.let(::AccessibilityScreenNode)
}
