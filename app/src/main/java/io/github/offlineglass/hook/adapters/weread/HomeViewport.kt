package io.github.offlineglass.hook.adapters.weread

import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.ScrollView
import io.github.offlineglass.hook.adapters.adaptive.AdaptiveViewportEngine
import kotlin.math.abs
import kotlin.math.roundToInt

/** Home owns the fixed reservation; each vertical list owns its scrollable end inset.
 * Observe layout and scroll changes, including lazy pager mounts and native inset redispatch.
 * Never walk a list's items or change the window, a reader, or a detail fragment. */
internal class HomeViewport :
    ViewTreeObserver.OnGlobalLayoutListener,
    ViewTreeObserver.OnScrollChangedListener,
    Runnable {
    private var home: WeReadBinding? = null
    private var observer: ViewTreeObserver? = null
    private var gap = 0
    private var selected: Int? = null
    private var scheduled = false
    private var outer: Reservation? = null

    // Only the bound home wrapper inside the swipe-back page may own this gap.
    private fun extendHome(binding: WeReadBinding) {
        val wrapper = binding.pager.parent as? ViewGroup ?: return
        val page = wrapper.parent as? ViewGroup ?: return
        val missing = page.height - wrapper.bottom
        if (missing <= 0 || wrapper.top != 0 || wrapper.width != page.width ||
            page.height != page.rootView.height || wrapper.parent !== page) return
        val insets = page.rootWindowInsets ?: return
        if (insets.isVisible(WindowInsets.Type.ime())) return
        val nav = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
        if (nav <= 0 || abs(missing - nav) > TOLERANCE_PX) return
        val lp = wrapper.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val reservation = when {
            lp.bottomMargin == missing -> Reservation(page, wrapper, missing, true)
            page.paddingBottom == missing -> Reservation(page, page, missing, false)
            else -> return
        }
        outer = reservation
        reservation.write(0)
    }
    private val reservations = mutableMapOf<ViewGroup, Reservation>()
    private val ends = mutableMapOf<ViewGroup, EndInset>()

    fun update(binding: WeReadBinding, clearance: Int) {
        val tab = binding.selected()
        if (binding === home && gap == clearance && selected == tab && observer?.isAlive == true) return
        if (binding !== home || observer?.isAlive != true) {
            restore()
            home = binding
            observer = binding.pager.viewTreeObserver.also {
                it.addOnGlobalLayoutListener(this)
                it.addOnScrollChangedListener(this)
            }
        }
        extendHome(binding)
        selected = tab
        gap = clearance
        refresh(binding)
    }

    private fun reapplyReservations() {
        outer?.reapply()
        for (res in reservations.values) {
            res.reapply()
        }
    }

    private fun scheduleRefresh(delayMs: Long) {
        if (scheduled) return
        scheduled = home?.pager?.postDelayed(this, delayMs) == true
    }

    override fun onGlobalLayout() {
        val binding = home ?: return
        if (!binding.active()) return
        extendHome(binding)
        reapplyReservations()
        scheduleRefresh(100L)
    }

    override fun onScrollChanged() {
        val binding = home ?: return
        if (!binding.active()) return
        extendHome(binding)
        reapplyReservations()
        scheduleRefresh(120L)
    }

    override fun run() {
        scheduled = false
        home?.takeIf { it.active() }?.let(::refresh)
    }

    private fun refresh(binding: WeReadBinding) {
        val pager = binding.pager
        val nativeHeight = binding.bar.height
        if (nativeHeight <= 0 || pager.height <= 0 || pager.width <= 0) return
        reservations.entries.removeAll { (view, value) ->
            if (view.isAttachedToWindow && value.page.parent === pager) false
            else { value.restore(); true }
        }
        ends.entries.removeAll { (list, value) ->
            if (list.isAttachedToWindow && value.page.parent === pager) false
            else { value.restore(); true }
        }
        for (i in 0 until pager.childCount) {
            val page = pager.getChildAt(i) as? ViewGroup ?: continue
            if (page.height != pager.height || page.width != pager.width || page.visibility != View.VISIBLE) continue
            val owner = when (page.entry()) {
                "discover_page", "personal_page" -> {
                    // RN refresh wrapper (match_parent) or constrained profile root (0dp).
                    val wrapper = page.uniqueChild<ViewGroup> {
                        val lp = it.layoutParams as? ViewGroup.MarginLayoutParams
                        lp != null && (lp.height == 0 || lp.height == ViewGroup.LayoutParams.MATCH_PARENT) &&
                            it.width == page.width && it.top == 0 &&
                            (reservations.containsKey(it) || (lp.bottomMargin > 0 && abs(lp.bottomMargin - nativeHeight) <= TOLERANCE_PX &&
                                abs(page.height - it.bottom - nativeHeight) <= TOLERANCE_PX))
                    } ?: continue
                    reserve(page, wrapper, nativeHeight, margin = true)
                    wrapper
                }
                "shelf_page" -> {
                    val inner = page.named("shelf_inner_container") ?: continue
                    val scroller = inner.named("shelf_scroller") ?: continue
                    val body = scroller.uniqueChild<ViewGroup> { it.named("shelf_top_toolbar_layout") != null }
                        ?: continue
                    val shelf = body.named("shelf_top_toolbar_layout")?.named("shelf_viewpager") ?: continue
                    reserve(page, shelf, nativeHeight, margin = false)
                    shelf
                }
                else -> {
                    // This page has no id. Its direct pager and native 44dp inset identify it.
                    val browse = page.named("browse_viewpager")
                    if (browse != null) {
                        val inset = (44f * page.resources.displayMetrics.density).roundToInt()
                        if (browse.width != page.width || abs(page.height - browse.bottom - page.paddingBottom) > TOLERANCE_PX) continue
                        reserve(page, page, inset, margin = false)
                        browse
                    } else if (page.paddingBottom > 0 && abs(page.paddingBottom - nativeHeight) <= TOLERANCE_PX) {
                        reserve(page, page, nativeHeight, margin = false)
                        page
                    } else {
                        val fallback = page.uniqueChild<ViewGroup> {
                            val lp = it.layoutParams as? ViewGroup.MarginLayoutParams
                            lp != null && it.width == page.width && it.height >= page.height / 2 &&
                                (reservations.containsKey(it) ||
                                    (lp.bottomMargin > 0 && abs(lp.bottomMargin - nativeHeight) <= TOLERANCE_PX))
                        } ?: continue
                        reserve(page, fallback, nativeHeight, margin = true)
                        fallback
                    }
                }
            }
            // Avoid walking the offscreen RN trees during a scroll.
            if (page.right <= pager.scrollX || page.left >= pager.scrollX + pager.width) continue
            if (reservations.containsKey(owner) || reservations.containsKey(page)) {
                bindLists(page, owner, 0, 96)
            }
        }
    }

    private fun ViewGroup.named(name: String) = uniqueChild<ViewGroup> { it.entry() == name }

    private fun reserve(page: ViewGroup, view: ViewGroup, expected: Int, margin: Boolean) {
        val value = if (margin) (view.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin
            ?: return else view.paddingBottom
        if (value == 0 || abs(value - expected) > TOLERANCE_PX) return
        reservations.putIfAbsent(view, Reservation(page, view, value, margin))
        reservations[view]?.write(0)
    }

    // Follow only large viewport branches, stopping at the first vertical scroller.
    // The audiobook feed has two independent half-width columns, each with its own end.
    private fun bindLists(page: ViewGroup, parent: ViewGroup, depth: Int, remaining: Int): Int {
        if (depth > 12 || remaining <= 0) return remaining
        var budget = remaining
        val nativeHeight = home?.bar?.height ?: 0
        for (i in 0 until parent.childCount) {
            if (--budget <= 0) break
            val child = parent.getChildAt(i) as? ViewGroup ?: continue
            if (child.visibility != View.VISIBLE || child.height < page.height / 2 ||
                child.width < page.width * .4f || child.bottom < parent.height - TOLERANCE_PX) continue
            if (child is ScrollView || child.isRecycler()) {
                // ViewPager2 also uses RecyclerView, but scrolls horizontally.
                if (child !is ScrollView && !child.canScrollVertically(1) && !child.canScrollVertically(-1) &&
                    (child.canScrollHorizontally(1) || child.canScrollHorizontally(-1))) {
                    budget = bindLists(page, child, depth + 1, budget)
                    continue
                }
                if (child !is ScrollView && AdaptiveViewportEngine.hasNestedFeedChild(child, nativeHeight, TOLERANCE_PX)) {
                    ends.remove(child)?.restore()
                    budget = bindLists(page, child, depth + 1, budget)
                    continue
                }
                ends.getOrPut(child) { EndInset(page, child) }.applyGap(gap)
            } else budget = bindLists(page, child, depth + 1, budget)
        }
        return budget
    }

    private fun ViewGroup.isRecycler(): Boolean {
        var type: Class<*>? = javaClass
        while (type != null) {
            if (type.name == "androidx.recyclerview.widget.RecyclerView") return true
            type = type.superclass
        }
        return false
    }

    fun restore() {
        observer?.takeIf { it.isAlive }?.let {
            it.removeOnGlobalLayoutListener(this)
            it.removeOnScrollChangedListener(this)
        }
        home?.pager?.removeCallbacks(this)
        scheduled = false
        observer = null
        home = null
        outer?.restore()
        outer = null
        ends.values.forEach { it.restore() }
        reservations.values.forEach { it.restore() }
        ends.clear()
        reservations.clear()
    }

    private class Reservation(val page: ViewGroup, val view: ViewGroup, val original: Int, val margin: Boolean) {
        fun write(value: Int) {
            if (margin) {
                val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return
                lp.bottomMargin = value
                view.layoutParams = lp
            } else view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, value)
        }
        fun reapply() {
            if (!view.isAttachedToWindow) return
            val current = if (margin) (view.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin
                else view.paddingBottom
            if (current != null && current > 0 && abs(current - original) <= TOLERANCE_PX) {
                write(0)
            }
        }
        fun restore() {
            val current = if (margin) (view.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin
                else view.paddingBottom
            if (current == 0) write(original)
        }
    }

    private companion object {
        const val TOLERANCE_PX = AdaptiveViewportEngine.DEFAULT_TOLERANCE_PX
    }

    private class EndInset(val page: ViewGroup, val list: ViewGroup) {
        private val originalClip = list.clipToPadding
        private var original = list.paddingBottom
        private var applied = original
        fun applyGap(gap: Int) {
            if (list.paddingBottom != applied) original = list.paddingBottom
            applied = maxOf(original, gap)
            if (list.clipToPadding) list.clipToPadding = false
            if (list.paddingBottom != applied) list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, applied)
        }
        fun restore() {
            if (list.paddingBottom == applied) list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, original)
            if (!list.clipToPadding) list.clipToPadding = originalClip
        }
    }
}
