package io.github.offlineglass.hook.adapters.pdd

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.os.SystemClock
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AdapterOwnedOverlay
import io.github.offlineglass.hook.adapters.AppNavigationState
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Pinduoduo's five-slot artwork, badge separation and native shell ownership. */
internal class PddNavigationState : AppNavigationState {
    private val itemPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val staticItems = arrayOfNulls<Bitmap>(5)
    private val badgeItems = arrayOfNulls<Bitmap>(5)
    private val iconBounds = arrayOfNulls<Rect>(5)
    private val itemHasChromatic = BooleanArray(5)
    private var artworkPixels = IntArray(0)
    private var activeHost: GlassHostLayout? = null
    private var selectedIndex = 0
    private var shell: NativeShell? = null
    private var lastShellProbe = 0L
    private var reportedShellMismatch = false
    private var mainContent: View? = null
    private var originalMainBottomMargin: Int? = null
    private var originalMainHeight: Int? = null
    private val promotionBackdrop = PddPromotionBackdrop()
    private val transitionOptics = PddTransitionOptics()
    private var promotionHandoffUntil = 0L
    private var leavingPromotion = false
    private val topActionBaseTranslations = java.util.WeakHashMap<View, Float>()
    private var topActionTarget: View? = null
    private var lastTopActionProbe = 0L
    private var hasCompositorContent = false
    private var lastCompositorProbe = 0L
    private var compositorProbeDirty = true
    private var compositorObservedRoot: View? = null
    private var compositorObserver: android.view.ViewTreeObserver? = null
    private val compositorScrollListener = android.view.ViewTreeObserver.OnScrollChangedListener {
        compositorProbeDirty = true
    }
    private val compositorLayoutListener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
        compositorProbeDirty = true
    }
    private val compositorClassCache = java.util.WeakHashMap<Class<*>, Boolean>()
    private val probeRootRect = Rect()
    private val probeChildRect = Rect()

    override fun onHostFrame(host: View) {
        val glassHost = host as? GlassHostLayout ?: return
        activeHost = glassHost
        val next = glassHost.adapterResolvedSelection() ?: selectedIndex
        if (next != selectedIndex && next != PDD_PROMOTION_INDEX) transitionOptics.clear()
        if (next != selectedIndex) {
            compositorProbeDirty = true
            lastCompositorProbe = 0L
        }
        if (next != selectedIndex && (next == PDD_PROMOTION_INDEX || selectedIndex == PDD_PROMOTION_INDEX)) {
            leavingPromotion = next != PDD_PROMOTION_INDEX
            val handoffMillis = if (leavingPromotion) PROMOTION_HANDOFF_MS else PROMOTION_ENTRY_MS
            val deadline = SystemClock.uptimeMillis() + handoffMillis
            promotionHandoffUntil = deadline
            glassHost.postDelayed({
                if (promotionHandoffUntil == deadline && glassHost.isAttachedToWindow) {
                    glassHost.postInvalidateOnAnimation()
                }
            }, handoffMillis)
        }
        selectedIndex = next
        suppressNativeChrome(glassHost.adapterNavigationSource)
        updateCompositorBackdropGuard(glassHost)
        if (selectedIndex == PDD_PROMOTION_INDEX) {
            promotionBackdrop.update(glassHost, mainContent)
            if (promotionBackdrop.scene() != null) transitionOptics.clear()
        } else if (leavingPromotion && !promotionBackdrop.isSourceVisible() &&
            SystemClock.uptimeMillis() >= promotionHandoffUntil
        ) {
            leavingPromotion = false
            promotionBackdrop.release()
        }
        if (selectedIndex != PDD_PROMOTION_INDEX && !leavingPromotion) {
            transitionOptics.prepare(glassHost) { selectedIndex == next && !leavingPromotion }
        }
    }

    override fun skipLiveBackdrop(selectedIndex: Int): Boolean {
        if (selectedIndex == PDD_PROMOTION_INDEX) return true
        activeHost?.let { updateCompositorBackdropGuard(it) }
        return hasCompositorContent
    }

    override val allowsSoftwareBackdropCapture: Boolean
        get() = selectedIndex != PDD_PROMOTION_INDEX && !leavingPromotion

    override fun retainBackdropDuringTransition(now: Long): Boolean =
        now < promotionHandoffUntil && when {
            selectedIndex == PDD_PROMOTION_INDEX ->
                promotionBackdrop.scene() == null && transitionStrip() == null
            leavingPromotion -> promotionBackdrop.isSourceVisible()
            else -> false
        }

    override val suppliesRetainedNavigationBackdrop: Boolean
        get() = selectedIndex == PDD_PROMOTION_INDEX ||
            (leavingPromotion && promotionBackdrop.isSourceVisible())

    override fun retainedNavigationBackdrop() = promotionBackdrop.retainedScene() ?: transitionStrip()

    private fun transitionStrip() = activeHost?.takeIf {
        selectedIndex == PDD_PROMOTION_INDEX && SystemClock.uptimeMillis() < promotionHandoffUntil
    }?.let(transitionOptics::backdrop)

    override fun onLiveBackdropRecorded(selectedIndex: Int) {
        if (!leavingPromotion || selectedIndex == PDD_PROMOTION_INDEX ||
            promotionBackdrop.isSourceVisible()) return
        // The host has replaced its scene with the destination. Only now
        // release the old WebView layer without clearing the destination.
        leavingPromotion = false
        promotionHandoffUntil = 0L
        promotionBackdrop.release(sceneReplaced = true)
    }

    override fun onHostDetached() {
        clearCompositorObserver()
        transitionOptics.clear()
        leavingPromotion = false
        promotionHandoffUntil = 0L
        promotionBackdrop.release()
        restoreContentInset()
    }

    private fun clearCompositorObserver() {
        compositorObserver?.takeIf { it.isAlive }?.let {
            it.removeOnScrollChangedListener(compositorScrollListener)
            it.removeOnGlobalLayoutListener(compositorLayoutListener)
        }
        compositorObserver = null
        compositorObservedRoot = null
    }

    private fun updateCompositorBackdropGuard(host: GlassHostLayout) {
        val content = mainContent?.takeIf { it.isAttachedToWindow && it.isShown }
        if (content == null) {
            if (hasCompositorContent) {
                hasCompositorContent = false
            }
            return
        }
        if (compositorObservedRoot !== content || compositorObserver?.isAlive != true) {
            clearCompositorObserver()
            compositorObservedRoot = content
            compositorObserver = content.viewTreeObserver.also {
                it.addOnScrollChangedListener(compositorScrollListener)
                it.addOnGlobalLayoutListener(compositorLayoutListener)
            }
            compositorProbeDirty = true
        }
        val now = SystemClock.uptimeMillis()
        if (!compositorProbeDirty && now - lastCompositorProbe < COMPOSITOR_PROBE_INTERVAL_MS) return
        if (now - lastCompositorProbe < COMPOSITOR_PROBE_MIN_GAP_MS) return
        compositorProbeDirty = false
        lastCompositorProbe = now
        val detected = containsVisibleCompositorSurface(content)
        if (detected != hasCompositorContent) {
            hasCompositorContent = detected
            if (detected) {
                host.invalidateOpticalSceneForAdapter()
            } else {
                host.invalidateProjectionCache()
            }
        }
    }

    private fun isCompositorView(view: View): Boolean {
        if (view is android.view.SurfaceView || view is android.view.TextureView || view is android.webkit.WebView) {
            return true
        }
        return compositorClassCache.getOrPut(view.javaClass) {
            var current: Class<*>? = view.javaClass
            var depth = 0
            while (current != null && depth < 5) {
                val lower = current.name.lowercase()
                if (lower.contains("meco") || lower.contains("webview") || lower.contains("x5")) {
                    return@getOrPut true
                }
                current = current.superclass
                depth++
            }
            false
        }
    }

    private fun containsVisibleCompositorSurface(root: View): Boolean {
        if (!root.isShown || root.width <= 0 || root.height <= 0) return false
        if (!root.getGlobalVisibleRect(probeRootRect)) return false
        val stack = ArrayDeque<View>()
        stack += root
        var visited = 0
        while (stack.isNotEmpty() && visited++ < MAX_COMPOSITOR_PROBE_NODES) {
            val view = stack.removeLast()
            if (view.visibility != View.VISIBLE || view.alpha <= .01f || view.width <= 0 || view.height <= 0) continue
            // ViewPager keeps offscreen WebView/Meco pages with VISIBLE state;
            // only disable live RenderNode sampling when one overlaps the viewport.
            if (view !== root && (!view.getGlobalVisibleRect(probeChildRect) ||
                    !Rect.intersects(probeRootRect, probeChildRect))) {
                continue
            }
            if (isCompositorView(view)) return true
            if (view is ViewGroup) {
                for (i in view.childCount - 1 downTo 0) stack += view.getChildAt(i)
            }
        }
        return false
    }

    override fun retainNavigationWhenNativeRowHidden(selectedIndex: Int): Boolean =
        selectedIndex == HOME_INDEX

    override fun hostPageAllowsNavigation(host: GlassHostLayout, root: View?): Boolean =
        !isCoveredByFullscreenSibling(host)

    override fun skipNavigationExitAnimation(root: View?): Boolean =
        activeHost?.let(::isCoveredByFullscreenSibling) == true

    private fun isCoveredByFullscreenSibling(host: GlassHostLayout): Boolean {
        val hostParent = host.parent as? ViewGroup ?: return false
        val mainFrameChild = shell?.frame?.takeIf { it.parent === hostParent } ?: run {
            var cursor: View? = host.adapterNavigationSource
            while (cursor != null && cursor.parent !== hostParent) {
                cursor = cursor.parent as? View
            }
            cursor
        } ?: return false
        val mainFrameIndex = hostParent.indexOfChild(mainFrameChild)
        if (mainFrameIndex < 0) return false
        val minWidth = (hostParent.width * 0.85f).toInt()
        val minHeight = (hostParent.height * 0.70f).toInt()
        for (index in (mainFrameIndex + 1) until hostParent.childCount) {
            val child = hostParent.getChildAt(index)
            if (child === host || child is AdapterOwnedOverlay || child !is ViewGroup) continue
            if (child.childCount > 0 &&
                child.visibility == View.VISIBLE &&
                child.alpha > 0.05f &&
                child.width >= minWidth &&
                child.height >= minHeight
            ) {
                return true
            }
        }
        return false
    }

    override fun suppressNativeChrome(source: ViewGroup?) {
        val host = activeHost ?: return
        if (source !== host.adapterNavigationSource) return
        val existing = shell
        val binding = if (existing != null && existing.matches(source)) existing else {
            val now = SystemClock.uptimeMillis()
            if (now - lastShellProbe < SHELL_PROBE_MS) return
            lastShellProbe = now
            restoreContentInset()
            bindNativeShell(source).also {
                shell = it
                mainContent = it?.content
                if (existing?.content !== it?.content) host.invalidateOpticalBackdropForAdapter()
                if (it == null && !reportedShellMismatch && selectedIndex == PDD_PROMOTION_INDEX) {
                    reportedShellMismatch = true
                    val frame = source?.parent as? ViewGroup
                    android.util.Log.w("LiquidTabPdd", "Promotion shell did not match: tabs=${source?.childCount}" +
                        " frame=${frame?.javaClass?.simpleName} children=" +
                        (0 until (frame?.childCount ?: 0)).joinToString { index ->
                            val child = frame?.getChildAt(index)
                            val params = child?.layoutParams as? RelativeLayout.LayoutParams
                            "${child?.javaClass?.simpleName}(w=${params?.width},h=${params?.height}," +
                                "margin=${params?.bottomMargin},rules=${params?.rules?.contentToString()})"
                        })
                }
            }
        } ?: return
        if (binding.tabs.alpha != 0f) binding.tabs.alpha = 0f
        if (binding.tabs.backgroundTintList != null) binding.tabs.backgroundTintList = null
        if (binding.tabs.background != null) binding.tabs.background = null
        if (binding.tabs.foreground != null) binding.tabs.foreground = null
        binding.divider?.let { if (it.alpha != 0f) it.alpha = 0f }

        // The native tab row is hidden for the entire lifetime of this binding.
        // Its reserved space would expose the frame background under the floating bar.
        val params = binding.content.layoutParams as? RelativeLayout.LayoutParams ?: return
        val needsHeight = params.height != ViewGroup.LayoutParams.MATCH_PARENT
        if (params.bottomMargin > 0 || needsHeight) {
            if (params.bottomMargin > 0) {
                originalMainBottomMargin = params.bottomMargin
                params.bottomMargin = 0
            }
            if (needsHeight) {
                originalMainHeight = params.height
                params.height = ViewGroup.LayoutParams.MATCH_PARENT
            }
            binding.content.layoutParams = params
        }
    }

    private fun restoreContentInset() {
        val margin = originalMainBottomMargin
        val height = originalMainHeight
        if (margin == null && height == null) return
        originalMainBottomMargin = null
        originalMainHeight = null
        val content = mainContent ?: return
        val params = content.layoutParams as? RelativeLayout.LayoutParams ?: return
        if (margin != null && params.bottomMargin == 0) params.bottomMargin = margin
        if (height != null && params.height == ViewGroup.LayoutParams.MATCH_PARENT) params.height = height
        content.layoutParams = params
    }

    private data class NativeShell(
        val frame: RelativeLayout,
        val tabs: ViewGroup,
        val content: FrameLayout,
        val divider: View?,
        val childCount: Int,
    ) {
        fun matches(source: ViewGroup?): Boolean =
            source === tabs && tabs.parent === frame && frame.childCount == childCount &&
                content.parent === frame && (divider == null || divider.parent === frame)
    }

    private fun bindNativeShell(source: ViewGroup?): NativeShell? {
        val tabs = source as? LinearLayout ?: return null
        val frame = tabs.parent as? RelativeLayout ?: return null
        val tabParams = tabs.layoutParams as? RelativeLayout.LayoutParams ?: return null
        if (tabs.orientation != LinearLayout.HORIZONTAL || tabs.childCount != 5 ||
            tabParams.width != ViewGroup.LayoutParams.MATCH_PARENT || tabParams.height <= 0 ||
            tabParams.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM) == 0
        ) return null

        var divider: View? = null
        var content: FrameLayout? = null
        for (index in 0 until frame.childCount) {
            val child = frame.getChildAt(index)
            val params = child.layoutParams as? RelativeLayout.LayoutParams ?: continue
            if (params.width != ViewGroup.LayoutParams.MATCH_PARENT) continue
            if (child.javaClass == View::class.java && params.height == 1 &&
                params.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM) != 0 &&
                params.bottomMargin in 1..tabParams.height
            ) {
                if (divider != null) return null
                divider = child
            }
            if (child is FrameLayout &&
                (params.height == ViewGroup.LayoutParams.MATCH_PARENT || child.height >= frame.height * .70f) &&
                params.getRule(RelativeLayout.ALIGN_PARENT_TOP) != 0
            ) {
                if (content != null) return null
                content = child
            }
        }
        val scene = content ?: return null
        return NativeShell(frame, tabs, scene, divider, frame.childCount)
    }

    override fun resolveBackdropScene(host: View): View? =
        if (selectedIndex == PDD_PROMOTION_INDEX) promotionBackdrop.scene() else mainContent

    override fun enforceContentClipping() {
        (mainContent as? ViewGroup)?.let { it.clipChildren = true; it.clipToPadding = true }
    }

    override fun adjustFloatingActions(host: View, source: ViewGroup?) {
        val glassHost = host as? GlassHostLayout ?: return
        if (!glassHost.isAttachedToWindow || glassHost.width <= 0 || glassHost.height <= 0) return
        val root = glassHost.rootView as? ViewGroup ?: return
        val density = glassHost.resources.displayMetrics.density
        val hostTop = IntArray(2).also(glassHost::getLocationOnScreen)[1]
        if (hostTop <= 0) return
        val bottomGap = ((glassHost.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0)
            .coerceAtLeast((10f * density).roundToInt())
        val desiredBottom = hostTop - bottomGap
        val now = SystemClock.uptimeMillis()
        var target = topActionTarget?.takeIf { it.isAttachedToWindow && it.isShown }
        if (target == null && now - lastTopActionProbe >= TOP_ACTION_PROBE_MS) {
            lastTopActionProbe = now
            val minSize = (34f * density).roundToInt(); val maxSize = (112f * density).roundToInt()
            var labelled: View? = null; var fallback: View? = null; var fallbackScore = Float.MAX_VALUE
            val stack = ArrayDeque<Pair<View, Int>>(); stack += root to 0
            while (stack.isNotEmpty()) {
                val (view, depth) = stack.removeLast()
                if (view === glassHost || view === source || !view.isShown || view.alpha <= .02f) continue
                val label = if (view is TextView) view.text?.toString().orEmpty() else view.contentDescription?.toString().orEmpty()
                val idName = runCatching { view.resources.getResourceEntryName(view.id) }.getOrDefault("").lowercase()
                if (label.contains("顶部") || label.contains("回顶部") || idName.contains("back_top") || idName.contains("backtop") || idName.contains("to_top")) {
                    var current: View? = view; var best = view
                    repeat(7) {
                        val candidate = current ?: return@repeat
                        if (candidate.width in minSize..maxSize && candidate.height in minSize..maxSize) {
                            best = candidate; if (candidate.isClickable) labelled = candidate
                        }
                        current = candidate.parent as? View
                    }
                    if (labelled == null) labelled = best
                }
                if (view.width in minSize..maxSize && view.height in minSize..maxSize && view.isClickable) {
                    val location = IntArray(2).also(view::getLocationOnScreen)
                    val bottom = location[1] + view.height
                    if (location[0] + view.width * .5f >= root.width * .72f && bottom > desiredBottom && location[1] < hostTop + glassHost.height) {
                        val score = kotlin.math.abs(view.width - view.height) + kotlin.math.abs(bottom - hostTop) * .1f
                        if (score < fallbackScore) { fallbackScore = score; fallback = view }
                    }
                }
                if (view is ViewGroup && depth < 16) for (index in view.childCount - 1 downTo 0) stack += view.getChildAt(index) to depth + 1
            }
            target = labelled ?: fallback
            if (topActionTarget !== target) {
                topActionTarget?.let { old -> topActionBaseTranslations[old]?.let { old.translationY = it } }
                topActionTarget = target
            }
        }
        target?.let { action ->
            val base = topActionBaseTranslations.getOrPut(action) { action.translationY }
            val location = IntArray(2).also(action::getLocationOnScreen)
            val currentBottom = location[1] + action.height
            action.translationY = base - (currentBottom - desiredBottom).coerceAtLeast(0)
        }
    }

    override fun captureNavigation(source: ViewGroup, target: Bitmap): Boolean {
        val container = findSlotContainer(source) ?: return false
        val density = source.resources.displayMetrics.density
        for (index in 0 until 5) {
            val child = container.getChildAt(index)
            if (child.visibility != View.VISIBLE || child.width <= 0 || child.height <= 0) continue
            val separated = if (index == CHAT_INDEX && child is ViewGroup) {
                captureWithViewBadges(child, density)
            } else null
            val item: Bitmap
            val badge: Bitmap?
            if (separated != null) {
                item = separated.first
                badge = separated.second
            } else {
                val raw = Bitmap.createBitmap(child.width, child.height, Bitmap.Config.ARGB_8888)
                Canvas(raw).apply {
                    drawColor(Color.TRANSPARENT, BlendMode.CLEAR)
                    child.draw(this)
                }
                val bounds = opaqueBounds(raw) ?: run { raw.recycle(); continue }
                val cropped = Bitmap.createBitmap(raw, bounds.left, bounds.top, bounds.width(), bounds.height())
                raw.recycle()
                val extracted = if (index == CHAT_INDEX) extractBadge(cropped) else null
                item = if (extracted != null) removeBadge(cropped, extracted).also { cropped.recycle() } else cropped
                badge = extracted
            }
            val iconBand = findIconBand(item, density)
            staticItems[index]?.takeUnless(Bitmap::isRecycled)?.recycle()
            badgeItems[index]?.takeUnless(Bitmap::isRecycled)?.recycle()
            staticItems[index] = item
            badgeItems[index] = badge
            iconBounds[index] = iconBand
            itemHasChromatic[index] = hasChromaticPixels(item, iconBand)
        }
        Canvas(target).drawColor(Color.TRANSPARENT, BlendMode.CLEAR)
        return true
    }

    override fun draw(canvas: Canvas, frame: AdapterNavigationFrame) {
        if (frame.slotCount != 5 || frame.width <= 0 || frame.height <= 0) return
        val maxWidth = frame.slotWidth * .86f
        val maxHeight = 49f * frame.density
        val color = if (frame.darkGlass) Color.rgb(238, 238, 242) else Color.rgb(38, 38, 40)
        val horizontalPadding = 4f * frame.density
        frame.enabledIndices.forEachIndexed { visualIndex, index ->
            val bitmap = staticItems[index]?.takeUnless(Bitmap::isRecycled) ?: return@forEachIndexed
            val scale = min(maxWidth / bitmap.width, maxHeight / bitmap.height) *
                frame.iconScale * CONTENT_SCALE * frame.extraScale
            val drawWidth = bitmap.width * scale
            val drawHeight = bitmap.height * scale
            val centerX = horizontalPadding + (visualIndex + .5f) * frame.slotWidth
            val icon = iconBounds[index].takeIf { frame.iconOnly }
            val centerY = frame.height / 2f + (icon?.let { bitmap.height / 2f - it.exactCenterY() } ?: 0f) * scale
            val destination = RectF(centerX - drawWidth / 2f, centerY - drawHeight / 2f,
                centerX + drawWidth / 2f, centerY + drawHeight / 2f)
            itemPaint.colorFilter = when {
                index != frame.selectedIndex -> BlendModeColorFilter(color, BlendMode.SRC_IN)
                itemHasChromatic[index] -> null
                else -> BlendModeColorFilter(frame.accentColor, BlendMode.SRC_IN)
            }
            itemPaint.alpha = if (index == frame.selectedIndex) 255 else 248
            if (icon == null) {
                canvas.drawBitmap(bitmap, null, destination, itemPaint)
            } else {
                val iconDestination = RectF(destination.left + icon.left * scale,
                    destination.top + icon.top * scale, destination.left + icon.right * scale,
                    destination.top + icon.bottom * scale)
                canvas.drawBitmap(bitmap, icon, iconDestination, itemPaint)
            }
            badgeItems[index]?.takeUnless(Bitmap::isRecycled)?.let {
                itemPaint.colorFilter = null
                itemPaint.alpha = 255
                canvas.drawBitmap(it, null, destination, itemPaint)
            }
        }
        itemPaint.colorFilter = null
        itemPaint.alpha = 255
    }

    override fun dispose() {
        clearCompositorObserver()
        compositorClassCache.clear()
        hasCompositorContent = false
        transitionOptics.clear()
        staticItems.forEachIndexed { index, bitmap -> bitmap?.takeUnless(Bitmap::isRecycled)?.recycle(); staticItems[index] = null }
        badgeItems.forEachIndexed { index, bitmap -> bitmap?.takeUnless(Bitmap::isRecycled)?.recycle(); badgeItems[index] = null }
        iconBounds.fill(null)
        itemHasChromatic.fill(false)
        artworkPixels = IntArray(0)
        promotionBackdrop.release()
        activeHost = null
        restoreContentInset()
        shell = null
        topActionBaseTranslations.forEach { (view, base) -> view.translationY = base }
        topActionBaseTranslations.clear(); topActionTarget = null; mainContent = null
    }

    private fun findSlotContainer(root: ViewGroup): ViewGroup? {
        val stack = ArrayDeque<Pair<ViewGroup, Int>>(); stack += root to 0
        while (stack.isNotEmpty()) {
            val (group, depth) = stack.removeLast()
            if (group.childCount == 5 && (0 until 5).all { group.getChildAt(it).width > 0 && group.getChildAt(it).height > 0 }) return group
            if (depth < 5) for (index in 0 until group.childCount) (group.getChildAt(index) as? ViewGroup)?.let { stack += it to depth + 1 }
        }
        return null
    }

    private fun opaqueBounds(bitmap: Bitmap): Rect? {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var left = bitmap.width; var top = bitmap.height; var right = -1; var bottom = -1
        pixels.forEachIndexed { i, color -> if (Color.alpha(color) > 8) {
            val x = i % bitmap.width; val y = i / bitmap.width
            left = min(left, x); top = min(top, y); right = max(right, x); bottom = max(bottom, y)
        } }
        return if (right >= left && bottom >= top) Rect(left, top, right + 1, bottom + 1) else null
    }

    /** Resolve the two artwork bands in the already-bound native slot, after
     * badge separation. Reject ambiguous or single-band images unchanged. */
    private fun findIconBand(item: Bitmap, density: Float): Rect? {
        val w = item.width
        val h = item.height
        if (artworkPixels.size < w * h) artworkPixels = IntArray(w * h)
        item.getPixels(artworkPixels, 0, w, 0, 0, w, h)
        val split = PddTabArtworkBands.iconEnd(artworkPixels, w, h, density)
        if (split <= 0) return null
        var left = w; var right = -1; var top = split; var bottom = -1
        for (y in 0 until split) for (x in 0 until w) {
            if (Color.alpha(artworkPixels[y * w + x]) <= 24) continue
            left = min(left, x); right = max(right, x)
            top = min(top, y); bottom = max(bottom, y)
        }
        return if (right >= left && bottom >= top) Rect(left, top, right + 1, bottom + 1) else null
    }

    private fun captureWithViewBadges(slot: ViewGroup, density: Float): Pair<Bitmap, Bitmap?>? {
        val badgeViews = findBadgeViews(slot, density)
        if (badgeViews.isEmpty()) return null
        val savedVis = badgeViews.map { it to it.visibility }
        val rawIcon = Bitmap.createBitmap(slot.width, slot.height, Bitmap.Config.ARGB_8888)
        val rawBadge = Bitmap.createBitmap(slot.width, slot.height, Bitmap.Config.ARGB_8888)
        try {
            savedVis.forEach { (view, _) -> view.visibility = View.INVISIBLE }
            Canvas(rawIcon).apply {
                drawColor(Color.TRANSPARENT, BlendMode.CLEAR)
                slot.draw(this)
            }
        } finally {
            savedVis.forEach { (view, vis) -> view.visibility = vis }
        }
        val iconRect = opaqueBounds(rawIcon)
        if (iconRect == null) {
            rawIcon.recycle()
            rawBadge.recycle()
            return null
        }
        val badgeCanvas = Canvas(rawBadge).apply {
            drawColor(Color.TRANSPARENT, BlendMode.CLEAR)
        }
        for (view in badgeViews) {
            val offset = offsetRelativeTo(view, slot) ?: continue
            val save = badgeCanvas.save()
            badgeCanvas.translate(offset[0], offset[1])
            view.draw(badgeCanvas)
            badgeCanvas.restoreToCount(save)
        }
        val badgeRect = opaqueBounds(rawBadge)
        val union = Rect(iconRect)
        if (badgeRect != null) union.union(badgeRect)
        val item = Bitmap.createBitmap(rawIcon, union.left, union.top, union.width(), union.height())
        val badge = badgeRect?.let {
            Bitmap.createBitmap(rawBadge, union.left, union.top, union.width(), union.height())
        }
        rawIcon.recycle()
        rawBadge.recycle()
        return item to badge
    }

    private fun findBadgeViews(slot: ViewGroup, density: Float): List<View> {
        val results = ArrayList<View>()
        val maxW = slot.width * 0.65f
        val maxH = slot.height * 0.55f
        val dotMaxPx = (18f * density).roundToInt().coerceAtLeast(1)
        val stack = ArrayDeque<Pair<View, Int>>()
        for (i in slot.childCount - 1 downTo 0) stack.addLast(slot.getChildAt(i) to 1)
        while (stack.isNotEmpty()) {
            val (view, depth) = stack.removeLast()
            if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) continue
            val offset = offsetRelativeTo(view, slot)
            val fitsBadgeSize = view.width <= maxW && view.height <= maxH
            val isBadge = if (offset != null && fitsBadgeSize) {
                val relLeft = offset[0]
                val relTop = offset[1]
                val relRight = relLeft + view.width
                val relBottom = relTop + view.height
                val relCenterX = (relLeft + relRight) * 0.5f
                val relCenterY = (relTop + relBottom) * 0.5f
                val inUpperRight = relCenterX >= slot.width * 0.45f && relCenterY <= slot.height * 0.52f
                if (inUpperRight) {
                    val idName = if (view.id != View.NO_ID) {
                        runCatching { view.resources.getResourceEntryName(view.id) }.getOrDefault("").lowercase()
                    } else ""
                    val text = (view as? TextView)?.text?.toString()?.trim().orEmpty()
                    val isChatCaption = text == "聊天"
                    val shortUnreadText = view is TextView && text.isNotEmpty() && !isChatCaption &&
                        relBottom <= slot.height * 0.62f && (
                        text == "..." ||
                            text.matches(Regex("^\\d+\\+?$")) ||
                            text.length <= 4
                        )
                    val idMatches = !isChatCaption && (
                        idName.contains("badge") ||
                            idName.contains("unread") ||
                            idName.contains("red_dot") ||
                            idName.contains("reddot") ||
                            idName.contains("red_point") ||
                            idName.contains("msg_count") ||
                            idName.contains("num") ||
                            idName.contains("dot")
                        )
                    val smallDot = view !is TextView && view !is ViewGroup &&
                        view.width <= dotMaxPx && view.height <= dotMaxPx &&
                        relLeft >= slot.width * 0.48f && relBottom <= slot.height * 0.48f
                    shortUnreadText || idMatches || smallDot
                } else false
            } else false
            if (isBadge) {
                results += view
                continue
            }
            if (view is ViewGroup && depth < 5) {
                for (i in view.childCount - 1 downTo 0) stack.addLast(view.getChildAt(i) to (depth + 1))
            }
        }
        return results
    }

    private fun offsetRelativeTo(view: View, ancestor: ViewGroup): FloatArray? {
        var dx = 0f
        var dy = 0f
        var cur: View? = view
        while (cur != null && cur !== ancestor) {
            dx += cur.left + cur.translationX
            dy += cur.top + cur.translationY
            val parent = cur.parent as? View ?: return null
            dx -= parent.scrollX
            dy -= parent.scrollY
            cur = parent
        }
        return if (cur === ancestor) floatArrayOf(dx, dy) else null
    }

    private fun hasChromaticPixels(bitmap: Bitmap, region: Rect?): Boolean {
        val left = region?.left?.coerceIn(0, bitmap.width) ?: 0
        val top = region?.top?.coerceIn(0, bitmap.height) ?: 0
        val right = region?.right?.coerceIn(left, bitmap.width) ?: bitmap.width
        val bottom = region?.bottom?.coerceIn(top, bitmap.height) ?: bitmap.height
        val w = right - left
        val h = bottom - top
        if (w <= 0 || h <= 0) return false
        val size = w * h
        if (artworkPixels.size < size) artworkPixels = IntArray(size)
        bitmap.getPixels(artworkPixels, 0, w, left, top, w, h)
        var chromaticCount = 0
        for (i in 0 until size) {
            val c = artworkPixels[i]
            if (Color.alpha(c) < 80) continue
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            val spread = max(r, max(g, b)) - min(r, min(g, b))
            if (spread >= 40 && ++chromaticCount >= 12) return true
        }
        return false
    }

    private fun extractBadge(item: Bitmap): Bitmap? {
        val scanBottom = (item.height * .62f).roundToInt().coerceIn(1, item.height)
        val pixels = IntArray(item.width * scanBottom)
        item.getPixels(pixels, 0, item.width, 0, 0, item.width, scanBottom)
        var left = item.width; var top = scanBottom; var right = -1; var bottom = -1
        for (y in 0 until scanBottom) for (x in 0 until item.width) {
            val c = pixels[y * item.width + x]; val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            if (Color.alpha(c) >= 80 && r >= 175 && r > g * 1.28f && r > b * 1.20f) {
                left = min(left, x); top = min(top, y); right = max(right, x); bottom = max(bottom, y)
            }
        }
        if (right < left || bottom < top) return null
        if (left < (item.width * 0.35f).roundToInt() ||
            (right - left + 1) > (item.width * 0.58f).roundToInt() ||
            (bottom - top + 1) > (item.height * 0.42f).roundToInt()
        ) return null
        val rect = Rect((left - 1).coerceAtLeast(0), (top - 1).coerceAtLeast(0),
            (right + 2).coerceAtMost(item.width), (bottom + 2).coerceAtMost(item.height))
        return Bitmap.createBitmap(item.width, item.height, Bitmap.Config.ARGB_8888).also { badge ->
            Canvas(badge).apply {
                clipPath(Path().apply { addRoundRect(RectF(rect), rect.height() * .5f, rect.height() * .5f, Path.Direction.CW) })
                drawBitmap(item, 0f, 0f, null)
            }
        }
    }

    private fun removeBadge(item: Bitmap, badge: Bitmap): Bitmap {
        val result = item.copy(Bitmap.Config.ARGB_8888, true)
        val items = IntArray(item.width * item.height); val badges = IntArray(items.size)
        result.getPixels(items, 0, item.width, 0, 0, item.width, item.height)
        badge.getPixels(badges, 0, item.width, 0, 0, item.width, item.height)
        for (index in items.indices) if (Color.alpha(badges[index]) > 0) items[index] = Color.TRANSPARENT
        result.setPixels(items, 0, item.width, 0, 0, item.width, item.height)
        return result
    }

    private companion object {
        const val HOME_INDEX = 0
        const val CHAT_INDEX = 3
        const val CONTENT_SCALE = .80f
        const val TOP_ACTION_PROBE_MS = 120L
        const val COMPOSITOR_PROBE_MIN_GAP_MS = 48L
        const val COMPOSITOR_PROBE_INTERVAL_MS = 240L
        const val MAX_COMPOSITOR_PROBE_NODES = 600
        const val SHELL_PROBE_MS = 160L
        const val PROMOTION_HANDOFF_MS = 420L
        const val PROMOTION_ENTRY_MS = 1_200L
    }
}
