package io.github.offlineglass.hook.adapters.adaptive

import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ScrollView
import kotlin.math.abs

/** Policy-driven viewport reservation engine with dual layout/scroll observation,
 * idempotent inset clearing, and structural nested-parent-RecyclerView protection. */
internal class AdaptiveViewportEngine(
    private val policy: Policy = Policy.Default,
) : ViewTreeObserver.OnGlobalLayoutListener,
    ViewTreeObserver.OnScrollChangedListener,
    Runnable {

    interface Policy {
        val tolerancePx: Int get() = DEFAULT_TOLERANCE_PX
        val visitBudget: Int get() = DEFAULT_VISIT_BUDGET
        val maxDepth: Int get() = 19
        val applyEndInsets: Boolean get() = true
        val repairLockedNestedChildHeight: Boolean get() = true
        fun shouldSkipRefresh(root: ViewGroup, selection: Int?): Boolean = false
        fun shouldSkipSubtree(parent: ViewGroup): Boolean = false
        fun onBeginRefresh(root: ViewGroup, clearance: Int) = Unit
        fun onFinishRefresh() = Unit
        fun onVisitParent(parent: ViewGroup, barHeight: Int, registerChannel: (ViewGroup) -> Unit) = Unit
        fun onLayoutOrScroll() = Unit
        fun isKnownNestedParent(view: ViewGroup): Boolean = false
        fun isDirectLeafList(view: ViewGroup, inChannel: Boolean): Boolean = false
        fun isNestedChildPage(view: ViewGroup): Boolean = false
        fun shouldDescendNestedItem(item: ViewGroup, parent: ViewGroup, inChannel: Boolean): Boolean =
            !inChannel && item.height >= parent.height / 2

        object Default : Policy
    }

    private class NestedHeight(val original: Int, val applied: Int)

    private var rootView: ViewGroup? = null
    private var barHeightProvider: (() -> Int)? = null
    private var activeProvider: (() -> Boolean)? = null
    private var observer: ViewTreeObserver? = null
    private var pending = false
    private var clearance = 0
    private var selection: Int? = null
    private val margins = mutableMapOf<ViewGroup, Int>()
    private val padding = mutableMapOf<ViewGroup, Int>()
    private val nestedHeights = mutableMapOf<ViewGroup, NestedHeight>()
    private val ends = mutableMapOf<ViewGroup, EndInset>()
    private val channels = mutableSetOf<ViewGroup>()

    fun clearChannelInset(channel: ViewGroup, height: Int) {
        val tol = policy.tolerancePx
        if (height > 0 && abs(channel.paddingBottom - height) <= tol) {
            padding.putIfAbsent(channel, channel.paddingBottom)
            channel.pad(0)
        }
    }

    private fun reapplyTrackedInsets(height: Int) {
        if (height <= 0) return
        val tol = policy.tolerancePx
        for (channel in channels) {
            if (channel.isAttachedToWindow && channel.isShown) clearChannelInset(channel, height)
        }
        for ((view, _) in padding) {
            if (view.isAttachedToWindow && view.isShown &&
                view.paddingBottom > 0 && abs(view.paddingBottom - height) <= tol
            ) {
                view.pad(0)
            }
        }
        for ((view, _) in margins) {
            if (!view.isAttachedToWindow || !view.isShown) continue
            val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            if (lp.bottomMargin > 0 && abs(lp.bottomMargin - height) <= tol) {
                lp.bottomMargin = 0
                view.layoutParams = lp
            }
        }
    }

    private fun scheduleRefresh(delayMs: Long) {
        if (!pending) pending = rootView?.postDelayed(this, delayMs) == true
    }

    fun update(
        root: ViewGroup,
        barHeightProvider: () -> Int,
        selection: Int?,
        clearance: Int,
        isActive: () -> Boolean,
    ) {
        if (rootView === root && observer?.isAlive == true &&
            this.selection == selection && this.clearance == clearance
        ) {
            this.barHeightProvider = barHeightProvider
            this.activeProvider = isActive
            return
        }
        if (rootView !== root || observer?.isAlive != true) {
            restore()
            rootView = root
            observer = root.viewTreeObserver.also {
                it.addOnGlobalLayoutListener(this)
                it.addOnScrollChangedListener(this)
            }
        }
        this.barHeightProvider = barHeightProvider
        this.activeProvider = isActive
        this.selection = selection
        this.clearance = clearance
        refresh(root)
    }

    override fun onGlobalLayout() {
        policy.onLayoutOrScroll()
        val height = barHeightProvider?.invoke() ?: return
        reapplyTrackedInsets(height)
        scheduleRefresh(LAYOUT_RESCAN_DELAY_MS)
    }

    override fun onScrollChanged() {
        policy.onLayoutOrScroll()
        val height = barHeightProvider?.invoke() ?: return
        reapplyTrackedInsets(height)
        scheduleRefresh(SCROLL_RESCAN_DELAY_MS)
    }

    override fun run() {
        pending = false
        val root = rootView ?: return
        if (activeProvider?.invoke() != false) {
            refresh(root)
        }
    }

    private fun refresh(root: ViewGroup) {
        val h = barHeightProvider?.invoke() ?: return
        if (h <= 0 || root.height < h * 4) return
        val tol = policy.tolerancePx
        fun ViewGroup.stale() = !isAttachedToWindow ||
            generateSequence(parent) { it.parent }.take(22).none { it === root }
        margins.entries.removeAll { (v, n) -> v.stale().also { if (it) v.restoreMargin(n) } }
        padding.entries.removeAll { (v, n) -> v.stale().also { if (it && v.paddingBottom == 0) v.pad(n) } }
        nestedHeights.entries.removeAll { (v, nh) -> v.stale().also { if (it) v.restoreHeight(nh) } }
        ends.entries.removeAll { (v, end) -> v.stale().also { if (it) end.restore() } }
        reapplyTrackedInsets(h)

        policy.onBeginRefresh(root, clearance)
        channels.clear()
        if (policy.shouldSkipRefresh(root, selection)) {
            policy.onFinishRefresh()
            return
        }
        val registerChannel: (ViewGroup) -> Unit = { channel ->
            channels.add(channel)
            clearChannelInset(channel, h)
        }
        var budget = policy.visitBudget
        val maxDepth = policy.maxDepth
        fun visit(parent: ViewGroup, depth: Int, expanded: Boolean, inChannel: Boolean = false) {
            if (depth > maxDepth || budget <= 0) return
            if (policy.shouldSkipSubtree(parent)) return
            policy.onVisitParent(parent, h, registerChannel)
            for (i in 0 until parent.childCount) {
                if (--budget < 0) return
                val child = parent.getChildAt(i) as? ViewGroup ?: continue
                if (child.visibility != View.VISIBLE || child.width != root.width ||
                    child.height < root.height / 2 || child.right <= parent.scrollX ||
                    child.left >= parent.scrollX + parent.width
                ) continue
                val gap = parent.height - child.bottom
                val lp = child.layoutParams as? ViewGroup.MarginLayoutParams
                if ((parent in channels || parent in padding) && abs(gap - h) <= tol) {
                    // Allow one layout pass for the new container bounds to reach its child.
                    continue
                } else if (!expanded && abs(gap - h) <= tol) {
                    when {
                        lp != null && abs(lp.bottomMargin - h) <= tol -> {
                            margins.putIfAbsent(child, lp.bottomMargin)
                            lp.bottomMargin = 0
                            child.layoutParams = lp
                        }
                        parent !== root && abs(parent.paddingBottom - h) <= tol -> {
                            padding.putIfAbsent(parent, parent.paddingBottom)
                            parent.pad(0)
                        }
                        else -> continue
                    }
                } else if (gap > tol) {
                    continue
                }
                val reserved = expanded || margins.containsKey(child) || padding.containsKey(parent)
                val channelBranch = inChannel || parent in channels
                val list = child is ScrollView || isScrollContainerType(child)
                if (policy.isDirectLeafList(child, channelBranch)) {
                    if (policy.applyEndInsets) {
                        ends.getOrPut(child) { EndInset(child) }.apply(clearance)
                    }
                } else if (list && parent.javaClass.name != VIEW_PAGER_2 &&
                    (channelBranch || policy.isKnownNestedParent(child) ||
                        hasNestedFeedChild(child, h, tol))
                ) {
                    // Outer nested RecyclerViews hand vertical scrolling off to a full-height
                    // child feed. Padding the outer parent lifts the inner feed up by `clearance`.
                    ends.remove(child)?.restore()
                    for (k in 0 until minOf(child.childCount, 48)) {
                        val item = child.getChildAt(k) as? ViewGroup ?: continue
                        if (item.visibility != View.VISIBLE || item.width != child.width) continue
                        if (policy.isNestedChildPage(item) && item.height >= child.height - h - tol) {
                            if (policy.repairLockedNestedChildHeight && reserved) {
                                repairNestedChildHeight(child, item, h, tol)
                            }
                            visit(item, depth + 2, reserved, true)
                        } else if (policy.shouldDescendNestedItem(item, child, channelBranch)) {
                            visit(item, depth + 1, reserved, false)
                        }
                    }
                } else if (channelBranch) {
                    visit(child, depth + 1, reserved, true)
                } else if (list && (child.canScrollVertically(1) || child.canScrollVertically(-1) ||
                        ends.containsKey(child))
                ) {
                    if (policy.applyEndInsets &&
                        (reserved || abs(child.paddingBottom - h) <= tol || ends.containsKey(child))
                    ) {
                        ends.getOrPut(child) { EndInset(child) }.apply(clearance)
                    }
                } else if (!list || child.canScrollHorizontally(1) || child.canScrollHorizontally(-1) ||
                    parent.javaClass.name == VIEW_PAGER_2
                ) {
                    visit(child, depth + 1, reserved)
                }
            }
        }
        visit(root, 0, false)
        policy.onFinishRefresh()
    }

    private fun repairNestedChildHeight(parent: ViewGroup, page: ViewGroup, h: Int, tol: Int) {
        val lp = page.layoutParams ?: return
        val parentH = parent.height
        if (parentH <= 0 || lp.height <= 0) return
        val existing = nestedHeights[page]
        val pager = (0 until minOf(page.childCount, 12))
            .asSequence()
            .map(page::getChildAt)
            .filterIsInstance<ViewGroup>()
            .firstOrNull { it.visibility == View.VISIBLE && it.javaClass.name == VIEW_PAGER_2 }
        val deficit = when {
            pager != null && pager.height in (parentH - h - tol)..(parentH - 1) ->
                parentH - pager.height
            page.height in (parentH - h - tol)..(parentH - 1) ->
                parentH - page.height
            else -> 0
        }
        if (deficit <= 0) return
        if (abs(deficit - h) > tol && page.height >= parentH) return
        if (existing != null) {
            if (lp.height == existing.original && existing.applied > existing.original) {
                lp.height = existing.applied
                page.layoutParams = lp
            }
            return
        }
        val target = maxOf(lp.height + deficit, parentH)
        nestedHeights[page] = NestedHeight(lp.height, target)
        lp.height = target
        page.layoutParams = lp
    }

    fun restore() {
        observer?.takeIf { it.isAlive }?.let {
            it.removeOnGlobalLayoutListener(this)
            it.removeOnScrollChangedListener(this)
        }
        rootView?.removeCallbacks(this)
        observer = null
        rootView = null
        barHeightProvider = null
        activeProvider = null
        pending = false
        channels.clear()
        policy.onFinishRefresh()
        margins.forEach { (v, n) -> v.restoreMargin(n) }
        padding.forEach { (v, n) -> if (v.paddingBottom == 0) v.pad(n) }
        nestedHeights.forEach { (v, nh) -> v.restoreHeight(nh) }
        ends.values.forEach { it.restore() }
        margins.clear()
        padding.clear()
        nestedHeights.clear()
        ends.clear()
    }

    private fun ViewGroup.restoreMargin(value: Int) {
        val lp = layoutParams as? ViewGroup.MarginLayoutParams ?: return
        if (lp.bottomMargin != 0) return
        lp.bottomMargin = value
        layoutParams = lp
    }

    private fun ViewGroup.restoreHeight(state: NestedHeight) {
        val lp = layoutParams ?: return
        if (lp.height != state.applied) return
        lp.height = state.original
        layoutParams = lp
    }

    private class EndInset(val list: ViewGroup) {
        private var original = list.paddingBottom
        private val clip = list.clipToPadding
        private var applied = original
        fun apply(gap: Int) {
            if (list.paddingBottom != applied) original = list.paddingBottom
            applied = maxOf(original, gap)
            if (list.clipToPadding) list.clipToPadding = false
            if (list.paddingBottom != applied) list.pad(applied)
        }
        fun restore() {
            if (list.paddingBottom == applied) list.pad(original)
            if (!list.clipToPadding) list.clipToPadding = clip
        }
    }

    companion object {
        const val DEFAULT_TOLERANCE_PX = 4
        const val DEFAULT_VISIT_BUDGET = 384
        const val VIEW_PAGER_2 = "androidx.viewpager2.widget.ViewPager2"
        private const val LAYOUT_RESCAN_DELAY_MS = 100L
        private const val SCROLL_RESCAN_DELAY_MS = 120L
        private const val RECYCLER_VIEW = "androidx.recyclerview.widget.RecyclerView"
        private const val NESTED_SCROLL_VIEW = "androidx.core.widget.NestedScrollView"
        private const val NESTED_CHILD_LAYOUT = "com.dragon.read.widget.nestedrecycler.NestedChildLayout"

        fun isScrollContainerType(view: View): Boolean =
            generateSequence<Class<*>>(view.javaClass) { it.superclass }.any {
                it.name == RECYCLER_VIEW || it.name == NESTED_SCROLL_VIEW
            }

        fun hasNestedFeedChild(
            parent: ViewGroup,
            insetHint: Int,
            tolerancePx: Int = DEFAULT_TOLERANCE_PX,
        ): Boolean {
            if (parent.childCount !in 1..48) return false
            val minItemHeight = parent.height - insetHint - tolerancePx
            val minFeedHeight = parent.height / 2
            for (i in 0 until parent.childCount) {
                val item = parent.getChildAt(i) as? ViewGroup ?: continue
                if (item.visibility != View.VISIBLE || item.width != parent.width ||
                    item.height < minItemHeight
                ) {
                    continue
                }
                if (item.javaClass.name == NESTED_CHILD_LAYOUT) return true
                val queue = ArrayDeque<Pair<ViewGroup, Int>>()
                queue.add(item to 0)
                var budget = 32
                while (queue.isNotEmpty() && budget-- > 0) {
                    val (node, depth) = queue.removeFirst()
                    if (depth > 0 && node.width == parent.width && node.height >= minFeedHeight &&
                        (node.javaClass.name == VIEW_PAGER_2 ||
                            (isScrollContainerType(node) &&
                                (node.canScrollVertically(1) || node.canScrollVertically(-1))))
                    ) {
                        return true
                    }
                    if (depth < 5) {
                        for (j in 0 until minOf(node.childCount, 12)) {
                            val child = node.getChildAt(j) as? ViewGroup ?: continue
                            if (child.visibility == View.VISIBLE && child.width == parent.width &&
                                child.height >= minFeedHeight
                            ) {
                                queue.add(child to depth + 1)
                            }
                        }
                    }
                }
            }
            return false
        }

        private fun ViewGroup.pad(bottom: Int) = setPadding(paddingLeft, paddingTop, paddingRight, bottom)
    }
}
