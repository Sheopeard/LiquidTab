package io.github.offlineglass.hook.adapters.fanqie

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.NavigationCandidate
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.targets.TargetSpec
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * Dedicated adapter for Tomato Free Novel (`com.dragon.read`), designed to coexist with
 * Surification (`BottomNavigationHooks`): reads only VISIBLE tab buttons from
 * `BottomTabBarLayout.getTabButtonList()` and suppresses native visuals solely via alpha/background.
 */
internal object FanqieAdapter : TargetAdapter {
    override val key = "fanqie"
    override val ownsNavigationFinding = true
    override val ownsNavigationTap = true
    override val ownsNavigationDrawing = true
    override val skipNavigationSnapshot = true
    override val suppressPlatformElevation = true
    override val nativeSelectionReliable = true
    override val recheckNavigationBindingOnLayout = true
    override val simpleSceneVisibilityAnimation = true
    override val preserveNativeSourceMetrics = true
    override val foregroundNavigationOverSelection = true
    override val usesNavigationOpticalMix = true
    override val drawsNavigationInOptics = true
    override val foregroundUsesRenderedSelectionOutline = true
    override val foregroundRequiresSubmittedIndicatorArtwork = true
    override val retainsExistingBackdropRenderNode = true
    override val usesContentDarkMode = true
    override val navigationImmersionOverride = true
    override val hasPerFrameScene = true
    override val updatesSceneDuringTapTransition = true

    internal data class VisibleTab(val cell: View, val page: FanqiePage?)

    private val rowAccessors = mutableMapOf<Class<*>, Method?>()
    private val buttonAccessors = mutableMapOf<Class<*>, Method?>()
    private val tabTypeAccessors = mutableMapOf<Class<*>, Method?>()

    override fun findNavigation(root: View, spec: TargetSpec): NavigationCandidate? {
        val queue = ArrayDeque<Pair<View, Int>>()
        queue.add(root to 0)
        var result: NavigationCandidate? = null
        var budget = 4096
        while (queue.isNotEmpty() && budget-- > 0) {
            val (view, depth) = queue.removeFirst()
            if (view !is ViewGroup || !view.isShown) continue
            val tabs = visibleTabs(view)
            if (tabs != null && selectedIndex(tabs.map(VisibleTab::cell)) != null &&
                view.width >= root.width * .65f && view.height in 1..(root.height / 5)
            ) {
                if (result != null) return null
                result = NavigationCandidate(view, tabs.size, 1000)
            }
            if (depth < 16) {
                for (index in 0 until view.childCount) queue.add(view.getChildAt(index) to depth + 1)
            }
        }
        return result.takeIf { queue.isEmpty() }
    }

    override fun acceptsNavigationSource(navigation: ViewGroup): Boolean = visibleTabs(navigation) != null

    override fun estimateSlotCount(group: ViewGroup, spec: TargetSpec): Int? = visibleTabs(group)?.size

    override fun createNavigationState(context: Context): AppNavigationState = FanqieNavigationState()

    override fun hookSignals() = io.github.offlineglass.hook.adapters.fanqie.hookSignals()

    internal fun visibleTabs(row: ViewGroup): List<VisibleTab>? {
        if (!row.isAttachedToWindow) return null
        val buttons = buttons(row) ?: return null
        if (buttons.isEmpty()) return null
        val visible = ArrayList<VisibleTab>(buttons.size)
        for (button in buttons) {
            if (button == null) continue
            val cell = buttonView(button) ?: continue
            if (cell.parent !== row || cell.visibility != View.VISIBLE ||
                !cell.isClickable || cell.width <= 0 || cell.height <= 0
            ) continue
            val type = tabType(button)
            val page = FanqiePage.fromNativeType(type?.name)
                ?: FanqiePage.fromNativeLabel(FanqieNavigationArtwork.title(cell)?.text?.toString())
            visible += VisibleTab(cell, page)
        }
        if (visible.size !in targetSpec.preferredSlots) return null
        visible.sortBy { it.cell.left }
        for (i in 1 until visible.size) {
            if (visible[i - 1].cell.right > visible[i].cell.left + 2) return null
        }
        return visible
    }

    private fun buttons(row: ViewGroup): List<*>? {
        val method = accessor(rowAccessors, row.javaClass, "getTabButtonList", List::class.java) ?: return null
        return runCatching { method.invoke(row) as? List<*> }.getOrNull()
    }

    private fun buttonView(button: Any): View? {
        val method = accessor(buttonAccessors, button.javaClass, "getView", View::class.java) ?: return null
        return runCatching { method.invoke(button) as? View }.getOrNull()
    }

    private fun tabType(button: Any): Enum<*>? {
        val getter = tabTypeAccessors.getOrPutNullable(button.javaClass) {
            runCatching {
                button.javaClass.methods.singleOrNull {
                    !Modifier.isStatic(it.modifiers) && it.parameterCount == 0 && it.returnType.isEnum &&
                        it.returnType.name == "com.dragon.read.rpc.model.BottomTabBarItemType"
                }?.apply { isAccessible = true }
            }.getOrNull()
        }
        return runCatching { getter?.invoke(button) as? Enum<*> }.getOrNull()
    }

    private fun accessor(
        cache: MutableMap<Class<*>, Method?>,
        type: Class<*>,
        name: String,
        result: Class<*>,
    ): Method? = cache.getOrPutNullable(type) {
        runCatching {
            type.getMethod(name).takeIf { result.isAssignableFrom(it.returnType) }
                ?.apply { isAccessible = true }
        }.getOrNull()
    }

    private inline fun MutableMap<Class<*>, Method?>.getOrPutNullable(
        type: Class<*>,
        resolve: () -> Method?,
    ): Method? {
        if (!containsKey(type)) this[type] = resolve()
        return this[type]
    }

    internal fun selectedIndex(cells: List<View>): Int? =
        cells.indices.singleOrNull { hasSelectedArtwork(cells[it], 3) }

    private fun hasSelectedArtwork(view: View, remainingDepth: Int): Boolean {
        if (view.visibility != View.VISIBLE) return false
        if ((view is TextView || view is ImageView || view.isClickable) && view.isSelected) return true
        if (view !is ViewGroup || remainingDepth == 0) return false
        return (0 until view.childCount).any { hasSelectedArtwork(view.getChildAt(it), remainingDepth - 1) }
    }
}

private class FanqieNavigationState : AppNavigationState {
    private val pageViewport = FanqiePageViewport()
    private val artwork = FanqieNavigationArtwork()
    private val transparent = ColorDrawable(Color.TRANSPARENT)

    private var row: ViewGroup? = null
    private var visibleTabs: List<FanqieAdapter.VisibleTab>? = null
    private var nativeIndex: Int? = null
    private var previousTapIndex: Int? = null
    private var selectionAcknowledgementUntil = 0L

    private var chromeSource: ViewGroup? = null
    private var chrome: FrameLayout? = null
    private var nativeBackground: Drawable? = null
    private val suppressedAlphas = WeakHashMap<View, Float>()

    private var drawerOwner: ViewGroup? = null
    private var mainContent: ViewGroup? = null
    private var drawerOpen = false
    private var nativeBarVisible = true

    private var backdropHost: GlassHostLayout? = null
    private var backdropCandidate: View? = null
    private var backdropRecorded: View? = null
    private var backdropSourceParent: View? = null
    private var backdropWidth = 0
    private var backdropHeight = 0
    private var backdropRelativeX = 0
    private var backdropRelativeY = 0
    private var backdropDark = false
    private val hostLocation = IntArray(2)
    private val parentLocation = IntArray(2)

    private fun syncTabs(source: ViewGroup?, host: GlassHostLayout?): List<FanqieAdapter.VisibleTab>? {
        if (source?.isAttachedToWindow != true) return null
        val fresh = FanqieAdapter.visibleTabs(source) ?: return null
        val cached = visibleTabs
        val unchanged = source === row && cached != null && cached.size == fresh.size &&
            cached.indices.all { cached[it].cell === fresh[it].cell }
        if (!unchanged) {
            row = source
            visibleTabs = fresh
            artwork.bind(fresh.map(FanqieAdapter.VisibleTab::cell), fresh.map(FanqieAdapter.VisibleTab::page))
            nativeIndex = FanqieAdapter.selectedIndex(fresh.map(FanqieAdapter.VisibleTab::cell))
            previousTapIndex = null
            if (host != null && fresh.size != host.adapterSlotCount) {
                host.updateAdapterSlotCount(fresh.size, nativeIndex ?: 0)
            }
        }
        return fresh
    }

    override fun resolveSelectedIndex(source: ViewGroup?, slotCount: Int): Int? {
        val tabs = syncTabs(source, backdropHost) ?: return null
        val selected = FanqieAdapter.selectedIndex(tabs.map(FanqieAdapter.VisibleTab::cell))
        if (selected != null) nativeIndex = selected
        return selected
    }

    private fun currentPage(): FanqiePage? = nativeIndex?.let { visibleTabs?.getOrNull(it)?.page }

    override fun surfaceTintFraction(): Float = if (currentPage() == FanqiePage.SERIES) 0f else 1f

    override fun forceDarkMode(selectedIndex: Int): Boolean? =
        if (currentPage() == FanqiePage.SERIES) true else null

    override fun performTap(host: View, source: ViewGroup?, index: Int, slotCount: Int): Boolean {
        if (drawerOpen || !nativeBarVisible) return false
        val glass = host as? GlassHostLayout
        val tabs = syncTabs(source, glass) ?: return false
        val cell = tabs.getOrNull(index)?.cell?.takeIf { it.isShown && it.isEnabled } ?: return false
        val previous = nativeIndex?.takeUnless { it == index }
        previousTapIndex = previous
        selectionAcknowledgementUntil = SystemClock.uptimeMillis() + 300L
        return cell.performClick().also { if (!it) previousTapIndex = null }
    }

    override fun acceptNativeNavigationSelection(index: Int, now: Long): Boolean? {
        val previous = previousTapIndex ?: return null
        if (index == previous && now < selectionAcknowledgementUntil) return false
        previousTapIndex = null
        return null
    }

    override fun onHostWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) previousTapIndex = null
    }

    override fun hostPageAllowsNavigation(host: GlassHostLayout, root: View?): Boolean? =
        if (drawerOpen || !nativeBarVisible) false else null

    override fun allowsHostTouch(): Boolean = !drawerOpen && nativeBarVisible

    override val allowsSoftwareBackdropCapture = false

    override fun resolveBackdropScene(host: View): View? {
        val glass = host as? GlassHostLayout ?: return null
        backdropHost = glass
        val scene = mainContent?.takeIf { it.isAttachedToWindow && it.isShown }
        backdropCandidate = scene
        return scene
    }

    override fun skipLiveBackdrop(selectedIndex: Int): Boolean =
        mainContent?.takeIf { it.isAttachedToWindow && it.isShown } == null

    override fun canReuseLiveBackdrop(selectedIndex: Int): Boolean {
        val glass = backdropHost ?: return false
        val scene = backdropCandidate ?: return false
        val parent = backdropSourceParent ?: return false
        if (scene !== backdropRecorded || scene.parent !== parent ||
            scene.visibility != View.VISIBLE || scene.alpha <= 0.001f ||
            scene.width != backdropWidth || scene.height != backdropHeight ||
            backdropDark != glass.isDarkGlass()
        ) return false
        glass.getLocationInWindow(hostLocation)
        parent.getLocationInWindow(parentLocation)
        return abs(parentLocation[0] - hostLocation[0] - backdropRelativeX) <= 1 &&
            abs(parentLocation[1] - hostLocation[1] - backdropRelativeY) <= 1
    }

    override fun onLiveBackdropRecorded(selectedIndex: Int) {
        val glass = backdropHost ?: return
        val scene = backdropCandidate ?: return
        val parent = scene.parent as? View ?: return
        glass.getLocationInWindow(hostLocation)
        parent.getLocationInWindow(parentLocation)
        backdropRecorded = scene
        backdropSourceParent = parent
        backdropWidth = scene.width
        backdropHeight = scene.height
        backdropRelativeX = parentLocation[0] - hostLocation[0]
        backdropRelativeY = parentLocation[1] - hostLocation[1]
        backdropDark = glass.isDarkGlass()
    }

    override fun pauseBackdropWork(host: View): Boolean = drawerOpen

    override val readyForDrawing: Boolean get() = artwork.ready

    override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) =
        artwork.draw(canvas, frame, currentPage() == FanqiePage.SERIES, nativeIndex)

    override fun navigationOpticalMixEnabled() = artwork.ready

    override fun drawForeground(
        canvas: Canvas,
        frame: AdapterNavigationFrame,
        selectionPath: Path,
        drawSource: () -> Unit,
    ): Boolean {
        val mix = frame.navigationOpticalMix
        if (mix <= 0f || selectionPath.isEmpty) return false
        val outside = canvas.save()
        canvas.clipOutPath(selectionPath)
        try { drawSource() } finally { canvas.restoreToCount(outside) }
        if (mix < 1f) {
            val inside = canvas.save()
            canvas.clipPath(selectionPath)
            canvas.saveLayerAlpha(null, ((1f - mix) * 255f).toInt())
            try { drawSource() } finally { canvas.restoreToCount(inside) }
        }
        return true
    }

    override fun onTapSucceeded(requestRefresh: (Long) -> Unit) {
        requestRefresh(0L)
        requestRefresh(80L)
        if (previousTapIndex != null) requestRefresh(300L)
    }

    override fun onHostPreDraw(
        host: View, source: ViewGroup?, selected: () -> Int, enabled: Boolean,
        density: Float, barHeightPx: Int, surfaceColor: () -> Int,
    ) {
        val glass = host as? GlassHostLayout ?: return
        update(glass, source)
    }

    override fun onHostPreDrawDuringTapTransition(host: View) {
        val glass = host as? GlassHostLayout ?: return
        update(glass, glass.adapterNavigationSource)
    }

    private fun update(glass: GlassHostLayout, source: ViewGroup?) {
        backdropHost = glass
        if (source != null) {
            bindMainScene(source)
            syncTabs(source, glass)?.let { tabs ->
                FanqieAdapter.selectedIndex(tabs.map(FanqieAdapter.VisibleTab::cell))?.let { nativeIndex = it }
            }
        }
        val density = glass.resources.displayMetrics.density
        val owner = drawerOwner?.takeIf { it.isAttachedToWindow }
        val main = mainContent?.takeIf { it.isAttachedToWindow && it.parent === owner }
        drawerOpen = owner != null && main != null && abs(main.x - owner.scrollX) > 2f * density

        if (!glass.config.enabled) {
            nativeBarVisible = true
            restoreChrome()
            pageViewport.clear()
            return
        }
        bindChrome(source)
        val frame = chrome?.takeIf { it.isAttachedToWindow }
        nativeBarVisible = source?.isShown == true &&
            (frame == null || (frame.visibility == View.VISIBLE && frame.translationY < frame.height.coerceAtLeast(1) * 0.5f))

        if (source != null) suppressSourceAlpha(source, frame)
        if (frame != null && frame.background !== transparent && frame.background != null) {
            nativeBackground = frame.background
            frame.background = transparent
        }

        val scene = main
        val selected = nativeIndex ?: glass.adapterSelectedIndex
        if (scene != null && frame != null && nativeBarVisible && glass.barVisibilityTarget && !drawerOpen) {
            if (pageViewport.update(scene, frame, selected)) {
                glass.invalidate()
            }
        } else {
            pageViewport.clear()
        }
    }

    private fun bindMainScene(source: ViewGroup) {
        var child: View? = source
        var parent = source.parent as? ViewGroup
        while (parent != null) {
            if (parent.javaClass.name == DRAWER_CLASS) {
                if (drawerOwner !== parent || mainContent !== child) {
                    drawerOwner = parent
                    mainContent = child as? ViewGroup
                }
                return
            }
            child = parent
            parent = parent.parent as? ViewGroup
        }
    }

    private fun bindChrome(source: ViewGroup?) {
        if (source == null || (source === chromeSource && chrome?.isAttachedToWindow == true)) return
        val nextFrame = generateSequence(source.parent as? View) { it.parent as? View }
            .take(4).filterIsInstance<FrameLayout>().firstOrNull {
                it.javaClass.name == CHROME_FRAME_CLASS
            } ?: generateSequence(source.parent as? View) { it.parent as? View }
            .take(4).filterIsInstance<FrameLayout>()
            .firstOrNull { it.height in 1..(source.height * 2).coerceAtLeast(1) }
        if (nextFrame != null) {
            if (chrome !== nextFrame) restoreChrome()
            chromeSource = source
            chrome = nextFrame
        }
    }

    private fun suppressSourceAlpha(source: ViewGroup, frame: FrameLayout?) {
        suppressAlpha(source)
        val container = frame ?: return
        // Suppress any sibling Lottie/overlay row sharing BottomTabFrameLayout without touching child visibility.
        val sourceBranch = generateSequence(source as View) { it.parent as? View }
            .firstOrNull { it.parent === container }
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child !== source && child !== sourceBranch && child.visibility == View.VISIBLE) {
                suppressAlpha(child)
            }
        }
    }

    private fun suppressAlpha(view: View) {
        if (view.alpha != 0f) {
            if (!suppressedAlphas.containsKey(view)) suppressedAlphas[view] = view.alpha
            view.alpha = 0f
        }
    }

    private fun restoreChrome() {
        suppressedAlphas.entries.forEach { (view, alpha) ->
            if (view.alpha == 0f) view.alpha = alpha
        }
        suppressedAlphas.clear()
        chrome?.takeIf { it.background === transparent }?.background = nativeBackground
        chrome = null
        chromeSource = null
        nativeBackground = null
    }

    override fun onHostDetached() {
        pageViewport.clear()
        artwork.bind(null, null)
        restoreChrome()
        backdropHost = null
        backdropCandidate = null
        backdropRecorded = null
        backdropSourceParent = null
        drawerOwner = null
        mainContent = null
        drawerOpen = false
        nativeBarVisible = true
        row = null
        visibleTabs = null
        nativeIndex = null
        previousTapIndex = null
    }

    override fun dispose() = onHostDetached()

    private companion object {
        const val DRAWER_CLASS = "com.dragon.read.pages.main.MainPageDrawerLayout"
        const val CHROME_FRAME_CLASS = "com.dragon.read.widget.BottomTabFrameLayout"
    }
}
