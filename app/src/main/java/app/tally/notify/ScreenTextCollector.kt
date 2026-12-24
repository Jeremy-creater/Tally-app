package app.tally.notify

/** 屏幕上的一个节点。 */
interface ScreenNode {
    val packageName: String?
    val text: CharSequence?
    val description: CharSequence?
    val visible: Boolean
    val childCount: Int
    fun child(index: Int): ScreenNode?
}

/**
 * 节点树 → 从上到下的文字：节点的文字，没有就用描述；看不见的节点连同下面的都不读。
 * 深度和节点数有上限（超过的不读），免得异常的页面拖垮服务。
 */
object ScreenTextCollector {
    const val MAX_DEPTH = 80
    const val MAX_NODES = 1500

    fun collect(root: ScreenNode): List<String> {
        val out = mutableListOf<String>()
        var budget = MAX_NODES
        fun visit(node: ScreenNode?, depth: Int) {
            budget--
            if (node == null || !node.visible) return
            val words = node.text?.toString()?.takeIf { it.isNotBlank() }
                ?: node.description?.toString()?.takeIf { it.isNotBlank() }
            if (words != null) out += words
            if (depth == MAX_DEPTH) return
            for (i in 0 until node.childCount) {
                if (budget == 0) return
                visit(node.child(i), depth + 1)
            }
        }
        visit(root, 0)
        return out
    }
}
