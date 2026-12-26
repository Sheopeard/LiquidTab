package io.github.offlineglass.hook.adapters.adaptive

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.offlineglass.hook.adapters.AdapterNavigationSearch

/** Reusable, zero-reflection helpers for visible-tab filtering and resilient sibling lookup. */
internal object AdaptiveTabSupport {
    fun visibleHorizontalTabs(row: ViewGroup?, overlapTolerancePx: Int = 2): List<ViewGroup>? {
        if (row == null) return null
        val visible = ArrayList<ViewGroup>(row.childCount)
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i) as? ViewGroup ?: continue
            if (child.visibility == View.VISIBLE && child.width > 0 && child.height > 0) {
                visible.add(child)
            }
        }
        if (visible.isEmpty()) return null
        visible.sortBy { it.left }
        for (i in 1 until visible.size) {
            if (visible[i - 1].right > visible[i].left + overlapTolerancePx) return null
        }
        return visible
    }

    fun visibleHorizontalTabViews(row: ViewGroup?, overlapTolerancePx: Int = 2): List<View>? {
        if (row == null) return null
        val visible = ArrayList<View>(row.childCount)
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i)
            if (child.visibility == View.VISIBLE && child.width > 0 && child.height > 0) {
                visible.add(child)
            }
        }
        if (visible.isEmpty()) return null
        visible.sortBy { it.left }
        for (i in 1 until visible.size) {
            if (visible[i - 1].right > visible[i].left + overlapTolerancePx) return null
        }
        return visible
    }

    fun visibleChildCount(row: ViewGroup): Int {
        var count = 0
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i)
            if (child is ViewGroup && child.visibility == View.VISIBLE && child.width > 0 && child.height > 0) {
                count++
            }
        }
        return count
    }

    fun resolveDynamicBadge(owner: ViewGroup, title: View): TextView? {
        var fallback: TextView? = null
        for (i in 0 until owner.childCount) {
            val child = owner.getChildAt(i)
            if (child === title || child.isClickable || child !is TextView) continue
            if (child.visibility == View.VISIBLE) return child
            if (fallback == null) fallback = child
        }
        return fallback
    }

    fun resolveDynamicDot(owner: ViewGroup): View? {
        var fallback: View? = null
        for (i in 0 until owner.childCount) {
            val child = owner.getChildAt(i)
            if (child.isClickable || child.javaClass != View::class.java) continue
            if (child.visibility == View.VISIBLE) return child
            if (fallback == null) fallback = child
        }
        return fallback
    }

    fun captureSafeAlpha(view: View): Float = view.alpha.takeIf { it > 0f } ?: 1f

    fun findBestContentSibling(
        container: ViewGroup,
        exclude: View,
        preferredIdName: String? = null,
    ): View? {
        if (!preferredIdName.isNullOrEmpty()) {
            val resId = container.resources.getIdentifier(
                preferredIdName, "id", container.context.packageName,
            )
            if (resId != 0) {
                val direct = container.findViewById<View>(resId)
                if (direct != null && direct.parent === container && direct !== exclude) {
                    return direct
                }
            }
            for (i in 0 until container.childCount) {
                val child = container.getChildAt(i)
                if (child !== exclude &&
                    AdapterNavigationSearch.resourceEntryName(child) == preferredIdName
                ) {
                    return child
                }
            }
        }
        val minWidth = container.width * 0.85f
        val minHeight = container.height / 3
        val strongHeight = container.height / 2
        var best: View? = null
        var candidateCount = 0
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child === exclude || child.visibility != View.VISIBLE ||
                child.width < minWidth || child.height < minHeight
            ) {
                continue
            }
            candidateCount++
            if (best == null || child.height > best.height) {
                best = child
            }
        }
        return when {
            candidateCount == 1 -> best
            best != null && best.height >= strongHeight -> best
            else -> null
        }
    }
}
