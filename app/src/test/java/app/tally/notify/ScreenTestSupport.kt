package app.tally.notify

/** 假的屏幕节点树。 */
class FakeNode(
    override val text: CharSequence? = null,
    override val description: CharSequence? = null,
    override val visible: Boolean = true,
    override val packageName: String? = null,
    val children: List<FakeNode?> = emptyList(),
) : ScreenNode {
    override val childCount: Int get() = children.size
    override fun child(index: Int): ScreenNode? = children[index]
}

/** 一屏从上到下的文字。 */
fun page(packageName: String, vararg lines: String) =
    FakeNode(packageName = packageName, children = lines.map { FakeNode(it) })

/** 读任何内容都抛异常：用来证明根本没有读。 */
class UntouchableNode(override val packageName: String?) : ScreenNode {
    var reads = 0
    private fun touched(): Nothing {
        reads++
        throw AssertionError("screen content was read")
    }

    override val text: CharSequence? get() = touched()
    override val description: CharSequence? get() = touched()
    override val visible: Boolean get() = touched()
    override val childCount: Int get() = touched()
    override fun child(index: Int): ScreenNode? = touched()
}
