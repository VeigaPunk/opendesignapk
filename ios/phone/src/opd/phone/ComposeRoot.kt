@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package opd.phone

import androidx.compose.ui.Modifier
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireOwner
import androidx.compose.ui.semantics.SemanticsNode

/** Gives [found] a way to the top of what the screen publishes for VoiceOver, which only Android has a door to. */
fun Modifier.semanticsRoot(found: (() -> SemanticsNode) -> Unit): Modifier = this then RootElement(found)

private class RootElement(private val found: (() -> SemanticsNode) -> Unit) : ModifierNodeElement<RootNode>() {
    override fun create() = RootNode(found)
    override fun update(node: RootNode) = Unit
    override fun equals(other: Any?) = other is RootElement
    override fun hashCode() = 1
}

private class RootNode(private val found: (() -> SemanticsNode) -> Unit) : Modifier.Node() {
    override fun onAttach() {
        val owner = requireOwner().semanticsOwner
        found { owner.unmergedRootSemanticsNode }
    }
}
