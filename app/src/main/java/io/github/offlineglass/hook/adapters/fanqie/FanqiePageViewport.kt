package io.github.offlineglass.hook.adapters.fanqie

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.WebView
import android.widget.AbsListView
import android.widget.ScrollView
import kotlin.math.abs

/** Releases page containers' exact bottom-bar reservation so content extends behind the floating glass bar. */
internal class FanqiePageViewport {
    private enum class Inset { MARGIN, PADDING }

    private class Binding(val view: ViewGroup, val inset: Inset, val reserve: Int) {
        private var original: Int? = null

        fun apply(): Boolean {
            if (inset == Inset.PADDING) {
                val padding = view.paddingBottom
                if (padding > 0 && abs(padding - reserve) <= TOLERANCE_PX) {
                    original = padding
                    setBottomPadding(0)
                    return true
                }
                return false
            }
            val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return false
            if (params.bottomMargin > 0 && abs(params.bottomMargin - reserve) <= TOLERANCE_PX) {
                original = params.bottomMargin
                params.bottomMargin = 0
                view.layoutParams = params
                view.requestLayout()
                return true
            }
            return false
        }

        fun restore() {
            val previous = original ?: return
            if (inset == Inset.PADDING) {
                if (view.paddingBottom == 0) setBottomPadding(previous)
                return
            }
            val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return
            if (params.bottomMargin == 0) {
                params.bottomMargin = previous
                view.layoutParams = params
                view.requestLayout()
            }
        }

        private fun setBottomPadding(bottom: Int) {
            if (view.isPaddingRelative) {
                view.setPaddingRelative(view.paddingStart, view.paddingTop, view.paddingEnd, bottom)
            } else {
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, bottom)
            }
        }
    }

    private var root: ViewGroup? = null
    private var shell: View? = null
    private var page = -1
    private var reserve = 0
    private val bindings = LinkedHashMap<ViewGroup, Binding>()
    private var observer: ViewTreeObserver? = null
    private var dirty = true
    private var nextScan = 0L
    private val onLayout = ViewTreeObserver.OnGlobalLayoutListener { dirty = true }
    private val onScroll = ViewTreeObserver.OnScrollChangedListener { dirty = true }
    private val origin = IntArray(2)
    private val location = IntArray(2)

    fun update(scene: ViewGroup, bottomChrome: View, selected: Int): Boolean {
        val height = bottomChrome.height
        if (height !in 1..(scene.height / 5)) {
            clear()
            return false
        }
        if (root !== scene || shell !== bottomChrome || reserve != height) {
            clear()
            root = scene
            shell = bottomChrome
            page = selected
            reserve = height
            observer = scene.viewTreeObserver.also {
                it.addOnGlobalLayoutListener(onLayout)
                it.addOnScrollChangedListener(onScroll)
            }
        } else if (page != selected) {
            page = selected
            dirty = true
            nextScan = 0L
        }

        var changed = false
        val iterator = bindings.entries.iterator()
        while (iterator.hasNext()) {
            val (view, binding) = iterator.next()
            if (!view.isAttachedToWindow) {
                iterator.remove()
            } else if (binding.apply()) {
                changed = true
            }
        }

        val now = SystemClock.uptimeMillis()
        if (dirty && now >= nextScan) {
            dirty = false
            nextScan = now + SCAN_INTERVAL_MS
            if (discoverAndBind(scene, bottomChrome, height)) {
                changed = true
            }
        }
        return changed
    }

    private fun discoverAndBind(scene: ViewGroup, chrome: View, height: Int): Boolean {
        val chromeBranch = generateSequence(chrome) { it.parent as? View }
            .firstOrNull { it.parent === scene } ?: return false
        scene.getLocationInWindow(origin)
        val viewportBottom = origin[1] + scene.height - height
        val queue = ArrayDeque<Pair<ViewGroup, Int>>()
        for (i in 0 until scene.childCount) {
            val child = scene.getChildAt(i) as? ViewGroup ?: continue
            if (child !== chromeBranch) queue.add(child to 1)
        }
        var added = false
        var budget = MAX_DISCOVERY_BUDGET
        while (queue.isNotEmpty() && budget-- > 0) {
            val (view, depth) = queue.removeFirst()
            if (!isFullWidthPage(view, scene)) continue
            if (view !in bindings) {
                val bottom = location[1] + view.height
                val marginParams = view.layoutParams as? ViewGroup.MarginLayoutParams
                val inset = when {
                    marginParams != null && marginParams.bottomMargin > 0 &&
                        abs(marginParams.bottomMargin - height) <= TOLERANCE_PX &&
                        abs(bottom - viewportBottom) <= TOLERANCE_PX -> Inset.MARGIN
                    view.paddingBottom > 0 && abs(view.paddingBottom - height) <= TOLERANCE_PX &&
                        abs(bottom - view.paddingBottom - viewportBottom) <= TOLERANCE_PX -> Inset.PADDING
                    else -> null
                }
                if (inset != null && hasPageViewport(view, viewportBottom)) {
                    val binding = Binding(view, inset, height)
                    bindings[view] = binding
                    if (binding.apply()) added = true
                }
            }
            if (depth < MAX_DISCOVERY_DEPTH && !shouldStopDescent(view)) {
                for (i in 0 until view.childCount) {
                    val child = view.getChildAt(i) as? ViewGroup ?: continue
                    queue.add(child to depth + 1)
                }
            }
        }
        return added
    }

    private fun isFullWidthPage(view: View, scene: ViewGroup): Boolean {
        if (view.visibility != View.VISIBLE || view.alpha <= .01f ||
            view.width < scene.width * .9f || view.height < scene.height / 3
        ) return false
        view.getLocationInWindow(location)
        return abs(location[0] - origin[0]) <= scene.width * .06f
    }

    private fun hasPageViewport(owner: ViewGroup, expectedBottom: Int): Boolean {
        val queue = ArrayDeque<Pair<View, Int>>()
        queue.add(owner to 0)
        var budget = 96
        while (queue.isNotEmpty() && budget-- > 0) {
            val (view, depth) = queue.removeFirst()
            if (view.visibility != View.VISIBLE || view.width < owner.width * .8f ||
                view.height < owner.height / 3
            ) continue
            view.getLocationInWindow(location)
            if (abs(location[0] - origin[0]) > owner.width * .1f) continue
            if (location[1] < expectedBottom &&
                location[1] + view.height >= expectedBottom - TOLERANCE_PX &&
                isViewportTarget(view)
            ) return true
            if (view is ViewGroup && depth < 9 && !shouldStopDescent(view)) {
                for (i in 0 until view.childCount) queue.add(view.getChildAt(i) to depth + 1)
            }
        }
        return false
    }

    private fun isViewportTarget(view: View): Boolean =
        shouldStopDescent(view) || hasTypeIn(view, pagerTypes)

    private fun shouldStopDescent(view: View): Boolean =
        view is ScrollView || view is AbsListView || view is WebView || hasTypeIn(view, leafViewportTypes)

    private fun hasTypeIn(view: View, names: Set<String>): Boolean =
        generateSequence(view.javaClass as Class<*>) { it.superclass }.any { it.name in names }

    fun clear() {
        bindings.values.forEach { it.restore() }
        bindings.clear()
        observer?.takeIf { it.isAlive }?.let {
            it.removeOnGlobalLayoutListener(onLayout)
            it.removeOnScrollChangedListener(onScroll)
        }
        observer = null
        root = null
        shell = null
        page = -1
        reserve = 0
        dirty = true
        nextScan = 0L
    }

    private companion object {
        const val TOLERANCE_PX = 4
        const val MAX_DISCOVERY_DEPTH = 14
        const val MAX_DISCOVERY_BUDGET = 384
        const val SCAN_INTERVAL_MS = 120L
        val leafViewportTypes = setOf(
            "androidx.compose.ui.platform.ComposeView",
            "androidx.recyclerview.widget.RecyclerView",
            "androidx.core.widget.NestedScrollView",
        )
        val pagerTypes = setOf(
            "androidx.viewpager.widget.ViewPager",
            "androidx.viewpager2.widget.ViewPager2",
        )
    }
}
