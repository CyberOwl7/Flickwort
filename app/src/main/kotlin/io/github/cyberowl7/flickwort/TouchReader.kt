// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.customview.widget.ExploreByTouchHelper

/** Something that is drawn and not a view of its own, as screen readers and switches see it. */
class Spoken(
    /** Stays the same for as long as this is the same thing. */
    val id: Any,
    val place: RectF,
    val text: String,
    /** Whether it types, so that screen readers can let people type by lifting their finger from it. */
    val isKey: Boolean = false,
    val isEnabled: Boolean = true,
    /** Whether it is the chosen one of several. */
    val isSelected: Boolean = false,
    /** What holding it does, if [onHold] is not null. */
    val holdText: String? = null,
    val onHold: (() -> Unit)? = null,
    /** What else it can do, with a name for each. */
    val more: List<Pair<String, () -> Unit>> = emptyList(),
    val onTap: () -> Unit,
)

/** Tells screen readers such as TalkBack what is on a [view] that draws everything itself, and does what they ask for. */
class TouchReader(private val view: View, private val source: Source) : ExploreByTouchHelper(view) {
    interface Source {
        /** All that is visible, in the order to read it. Places are measured from the top left of the view. */
        fun spoken(): List<Spoken>

        /** Whether there is more to see further [forward] or back. */
        fun canScroll(forward: Boolean) = false

        fun scroll(forward: Boolean) = Unit
    }

    private val manager = view.context.getSystemService(AccessibilityManager::class.java)
    private val numbers = HashMap<Any, Int>()
    private val place = Rect()

    /** Something was moved, or says something else now. */
    fun update() {
        if (manager.isEnabled) invalidateRoot()
    }

    private fun numberOf(spoken: Spoken) = numbers.getOrPut(spoken.id) { numbers.size }

    private fun find(number: Int) = source.spoken().find { numberOf(it) == number }

    override fun getVirtualViewAt(x: Float, y: Float) = source.spoken().find { it.place.contains(x, y) }?.let(::numberOf) ?: HOST_ID

    override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
        source.spoken().mapTo(virtualViewIds, ::numberOf)
    }

    override fun onPopulateNodeForVirtualView(virtualViewId: Int, node: AccessibilityNodeInfoCompat) {
        val spoken = find(virtualViewId)
        if (spoken == null) { // it is gone, but Android insists on a text and a place
            node.contentDescription = ""
            place.set(0, 0, 1, 1)
        } else {
            node.contentDescription = spoken.text
            spoken.place.round(place)
            node.isEnabled = spoken.isEnabled
            node.isSelected = spoken.isSelected
            node.isTextEntryKey = spoken.isKey
            if (spoken.isEnabled) {
                node.addAction(AccessibilityActionCompat.ACTION_CLICK)
                node.isClickable = true
            }
            if (spoken.isEnabled && spoken.onHold != null) {
                node.addAction(AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_LONG_CLICK, spoken.holdText))
                node.isLongClickable = true
            }
            spoken.more.forEachIndexed { index, (name, _) -> node.addAction(AccessibilityActionCompat(FIRST_MORE + index, name)) }
        }
        node.className = "android.widget.Button"
        @Suppress("DEPRECATION") // this is how the helper wants it
        node.setBoundsInParent(place)
    }

    override fun onPerformActionForVirtualView(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
        val spoken = find(virtualViewId)?.takeIf { it.isEnabled } ?: return false
        when (action) {
            AccessibilityNodeInfoCompat.ACTION_CLICK -> spoken.onTap()
            AccessibilityNodeInfoCompat.ACTION_LONG_CLICK -> (spoken.onHold ?: return false)()
            else -> (spoken.more.getOrNull(action - FIRST_MORE) ?: return false).second()
        }
        update()
        return true
    }

    override fun onPopulateNodeForHost(node: AccessibilityNodeInfoCompat) {
        val (canGoOn, canGoBack) = source.canScroll(forward = true) to source.canScroll(forward = false)
        node.isScrollable = canGoOn || canGoBack
        if (canGoOn) node.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
        if (canGoBack) node.addAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
        val isForward = when (action) {
            AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD -> true
            AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD -> false
            else -> return super.performAccessibilityAction(host, action, args)
        }
        if (!source.canScroll(isForward)) return false
        source.scroll(isForward)
        view.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
        update()
        return true
    }

    private companion object {
        /** Numbers of actions that no resource of the app has. */
        const val FIRST_MORE = 0x7FFF0000
    }
}
