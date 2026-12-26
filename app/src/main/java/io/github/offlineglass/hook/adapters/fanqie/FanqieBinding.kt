package io.github.offlineglass.hook.adapters.fanqie

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.offlineglass.hook.adapters.adaptive.AdaptiveTabSupport

internal class FanqieBinding private constructor(
    val frame: ViewGroup, val inner: ViewGroup, val row: ViewGroup, val pages: ViewGroup,
    val tabs: List<Tab>,
) {
    class Tab(val cell: ViewGroup, val title: TextView) {
        private val owner = title.parent as ViewGroup
        // Resolve dynamically so ViewStub-inflated badges/dots never invalidate
        // the binding and trigger release()/viewport.restore().
        val badge: TextView?
            get() = AdaptiveTabSupport.resolveDynamicBadge(owner, title)
        val dot: View?
            get() = AdaptiveTabSupport.resolveDynamicDot(owner)
        fun valid() = title.isAttachedToWindow && title.parent === owner &&
            (owner === cell || owner.parent === cell) &&
            title.visibility == View.VISIBLE && cell.visibility == View.VISIBLE &&
            cell.isClickable && cell.hasOnClickListeners() && title.text.isNotBlank()
    }

    private val shell = frame.parent as ViewGroup
    private val root = shell.parent as ViewGroup
    private val holder = row.parent as ViewGroup
    fun valid() = frame.isAttachedToWindow && frame.parent === shell && shell.parent === root &&
        pages.parent === root && inner.parent === frame &&
        generateSequence(row.parent) { it.parent }.take(4).any { it === inner } &&
        AdaptiveTabSupport.visibleChildCount(row) == tabs.size && tabs.all {
            it.cell.parent === row && it.valid()
        }

    fun selected() = tabs.indices.singleOrNull { tabs[it].title.isSelected }
    fun active() = valid() && frame.isShown && pages.isShown && row.visibility == View.VISIBLE &&
        holder.visibility == View.VISIBLE && shell.translationY < frame.height && shell.alpha > 0f

    companion object {
        private const val FRAME = "com.dragon.read.widget.BottomTabFrameLayout"
        private const val ROW = "com.dragon.read.widget.BottomTabBarLayout"
        private const val INNER = "com.dragon.read.widget.BottomTabScaleLayout"
        private const val TITLE = "com.dragon.read.base.basescale.ScaleTextView"

        fun discover(root: View): FanqieBinding? {
            val queue = ArrayDeque<View>()
            queue.add(root)
            var result: FanqieBinding? = null
            var budget = 512
            while (queue.isNotEmpty()) {
                val view = queue.removeFirst() as? ViewGroup ?: continue
                if (view.visibility != View.VISIBLE) continue
                if (view.javaClass.name == FRAME) {
                    val binding = bind(view) ?: return null
                    if (result != null || !binding.active() || binding.selected() == null) return null
                    result = binding
                    continue
                }
                // No fragment/list traversal under the main content branch.
                if (view.javaClass.name == "com.dragon.read.widget.ActiveFrameLayout") {
                    for (i in 0 until view.childCount) {
                        val shell = view.getChildAt(i) as? ViewGroup ?: continue
                        if (shell.visibility != View.VISIBLE || shell.height > view.height / 4) continue
                        for (j in 0 until shell.childCount) {
                            if (--budget < 0) return null
                            val child = shell.getChildAt(j)
                            if (child.javaClass.name == FRAME) queue.add(child)
                        }
                    }
                } else {
                    for (i in 0 until view.childCount) {
                        if (--budget < 0) return null
                        queue.add(view.getChildAt(i))
                    }
                }
            }
            return result
        }

        fun bind(frame: ViewGroup): FanqieBinding? {
            if (frame.javaClass.name != FRAME || !frame.isAttachedToWindow) return null
            val shell = frame.parent as? ViewGroup ?: return null
            val root = shell.parent as? ViewGroup ?: return null
            if (root.javaClass.name != "com.dragon.read.widget.ActiveFrameLayout" ||
                root.parent?.javaClass?.name != "com.dragon.read.pages.main.MainPageDrawerLayout" ||
                shell.height != frame.height || frame.height <= 0 || frame.width != root.width) return null
            // The native fragment container precedes the empty floating overlay and tab shell.
            val pages = root.getChildAt(0) as? ViewGroup ?: return null
            if (pages === shell || pages.width != root.width || pages.height != root.height ||
                pages.childCount == 0) return null
            val inner = frame.groups().singleOrNull { it.javaClass.name == INNER }
                ?: frame.groups().singleOrNull {
                    it.visibility == View.VISIBLE && it.width == frame.width &&
                        it.height == frame.height && findRow(it, 3) != null
                } ?: return null
            val row = findRow(inner, 3) ?: return null
            // BottomTabBarLayout adds each native button's getView() in visual order.
            // Filter out hidden/zero-size tabs (e.g. removed by adblock/Surification).
            val visibleCells = AdaptiveTabSupport.visibleHorizontalTabs(row, overlapTolerancePx = 0)
                ?: return null
            val tabs = ArrayList<Tab>(visibleCells.size)
            for (cell in visibleCells) {
                val cellTextViews = (sequenceOf(cell) + cell.groups().filter { it.visibility == View.VISIBLE })
                    .flatMap { it.children() }.filterIsInstance<TextView>()
                val title = cellTextViews.singleOrNull { it.javaClass.name == TITLE }
                    ?: cellTextViews.singleOrNull { it.visibility == View.VISIBLE && it.text.isNotBlank() }
                    ?: return null
                tabs.add(Tab(cell, title))
            }
            if (tabs.size !in targetSpec.preferredSlots) return null
            return FanqieBinding(frame, inner, row, pages, tabs).takeIf { it.valid() }
        }

        private fun findRow(root: ViewGroup, maxDepth: Int): ViewGroup? {
            if (maxDepth <= 0) return null
            var found: ViewGroup? = null
            for (i in 0 until root.childCount) {
                val child = root.getChildAt(i) as? ViewGroup ?: continue
                val match = if (child.javaClass.name == ROW) child else findRow(child, maxDepth - 1)
                if (match != null) {
                    if (found != null) return null
                    found = match
                }
            }
            return found
        }

        private fun ViewGroup.children() = (0 until childCount).asSequence().map(::getChildAt)
        private fun ViewGroup.groups() = children().filterIsInstance<ViewGroup>()
    }
}
