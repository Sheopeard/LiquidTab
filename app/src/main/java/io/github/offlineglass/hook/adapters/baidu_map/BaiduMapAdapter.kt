package io.github.offlineglass.hook.adapters.baidu_map

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.config.GlassConfig
import io.github.offlineglass.hook.GlassHostLayout
import io.github.offlineglass.hook.NavigationCandidate
import io.github.offlineglass.hook.adapters.AdapterBarLayout
import io.github.offlineglass.hook.adapters.AdapterNavigationFrame
import io.github.offlineglass.hook.adapters.AdapterNavigationSearch
import io.github.offlineglass.hook.adapters.AppNavigationState
import io.github.offlineglass.hook.adapters.OpticalCaptureGeometry
import io.github.offlineglass.hook.adapters.TargetAdapter
import io.github.offlineglass.targets.TargetSpec
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap

/** Baidu Map bottom bar adaptation with Meituan-style detached circular AI button. */
internal object BaiduMapAdapter : TargetAdapter {
    override val key = "baidu_map"
    const val AI_INDEX = 2

    override val ownsNavigationFinding = true
    override val recheckNavigationBindingOnLayout = true
    override val keepNavigationOverlayOnTop = true
    override val ownsHostNativeChrome = true
    override val keepsBackdropDuringTapTransition = true
    override val suppressPlatformElevation = true
    override val continuousIndicatorMask = true

    override val ownsNavigationDrawing = true
    override val skipNavigationSnapshot = true
    override val drawsNavigationInOptics = true
    override val foregroundNavigationOverSelection = true
    override val foregroundUsesRenderedSelectionOutline = true
    override val foregroundRequiresSubmittedIndicatorArtwork = true
    override val foregroundMaskInsetDp = 0f
    override val usesNavigationOpticalMix = true
    override val persistentNavigationOpticalMix = true
    override val usesContentDarkMode = true
    override val ownsNavigationTap = true
    override val commitSelectionAfterTap = true
    override val sceneVisibilityAnimation = true
    override val hasTransientPageVisibility = true
    override val sourceSwapGraceMs = 800L
    override val accentColor: Int = 0xFF3385FF.toInt()

    // Tighter rim depth + balanced refraction keeps top-edge cards (e.g. 去公司/回家)
    // refracting through the pill and AI orb instead of being skipped into blank padding.
    override val outerRefractionHeightDp: Float = 10f
    override val outerRefractionScale: Float = 0.75f

    override fun glassSurfaceFillColor(dark: Boolean, selectedIndex: Int, defaultColor: Int): Int =
        if (dark) defaultColor
        else Color.argb(
            (Color.alpha(defaultColor) * 0.45f).toInt().coerceIn(0, 255),
            Color.red(defaultColor),
            Color.green(defaultColor),
            Color.blue(defaultColor),
        )

    // BaiduMap renders its main map via BaiduMapSurfaceView and embeds WebViews/Talos in sub-tabs.
    override val usesOpticalSurfacePipeline = true
    override val usesDirectOpticalBackdropMode = true
    override val allowsSystemBackgroundBlur = false
    override val keepsOpticalSurfaceDuringBarAnimation = true
    override val countsOpticalCompositorCopies = true
    override val reuseOpticalBlur = true
    override val reuseSurfaceBlurDuringBarAnimation = true
    override val deferOpticalRenderDuringBarAnimation = true
    override val observeWindowTouches = true

    override fun isOpticalSurfaceTab(selectedIndex: Int): Boolean = true
    override fun needsContinuousOpticalSurfaceFrames(selectedIndex: Int): Boolean = false

    override fun onWindowTouch(host: View, event: MotionEvent) {
        ((host as? GlassHostLayout)?.appNavigationState as? BaiduMapNavigationState)?.onWindowTouch(event)
    }

    override fun opticalCaptureGeometry(
        rootWidth: Int, rootHeight: Int, left: Int, top: Int, width: Int, height: Int, padding: Int,
    ): OpticalCaptureGeometry? {
        val rect = Rect(
            (left - padding).coerceAtLeast(0),
            (top - padding).coerceAtLeast(0),
            (left + width + padding).coerceAtMost(rootWidth),
            (top + height + padding).coerceAtMost(rootHeight),
        )
        if (rect.isEmpty) return null
        val targetWidth = (rect.width() / 2.5f).toInt().coerceAtLeast(1)
        val targetHeight = (rect.height() / 2.5f).toInt().coerceAtLeast(1)
        return OpticalCaptureGeometry(
            rect, targetWidth, targetHeight, Rect(0, 0, targetWidth, targetHeight),
        )
    }

    override fun acceptsNavigationSource(navigation: ViewGroup): Boolean =
        AdapterNavigationSearch.resourceEntryName(navigation) == "ufo_root" &&
            findNewBtns(navigation)?.childCount == 5

    internal data class ActiveUfoState(
        val ufo: ViewGroup?,
        val allowed: Boolean,
        val isOverlay: Boolean,
    )

    override fun findNavigation(root: View, spec: TargetSpec): NavigationCandidate? {
        val pkg = root.context.packageName
        val persistId = root.resources.getIdentifier("persist_container", "id", pkg)
        val persist = if (persistId != 0) root.findViewById<View>(persistId) else null
        val ufoRoot = (persist?.let(::findVisibleUfoInSubtree))
            ?: AdapterNavigationSearch.findFirst(root) { view ->
                isUsableUfoRoot(view)
            }
            ?: return null
        return NavigationCandidate(ufoRoot, 5, 1_000)
    }

    internal fun resolveActiveUfo(root: ViewGroup?, homeUfo: ViewGroup?): ActiveUfoState {
        if (root == null) {
            val homeOk = homeUfo == null || isUfoActive(homeUfo)
            return ActiveUfoState(if (homeOk) homeUfo else null, allowed = homeOk, isOverlay = false)
        }
        val pkg = root.context.packageName
        val res = root.resources
        val replaceId = res.getIdentifier("replace_container", "id", pkg)
        val luiId = res.getIdentifier("base_stack_lui", "id", pkg)
        val replaceContainer = (if (replaceId != 0) root.findViewById<View>(replaceId) else null) as? ViewGroup
        val luiContainer = (if (luiId != 0) root.findViewById<View>(luiId) else null) as? ViewGroup
        val replaceTop = topmostVisibleChild(replaceContainer)
        val luiTop = topmostVisibleChild(luiContainer)

        if (replaceTop != null) {
            val overlayUfo = findVisibleUfoInSubtree(replaceTop)
                ?: return ActiveUfoState(null, allowed = false, isOverlay = true)
            if (luiTop != null && findVisibleUfoInSubtree(luiTop) == null) {
                return ActiveUfoState(null, allowed = false, isOverlay = true)
            }
            clearUfoChrome(overlayUfo, expandHome = false)
            return ActiveUfoState(overlayUfo, allowed = true, isOverlay = true)
        }
        if (luiTop != null) {
            val overlayUfo = findVisibleUfoInSubtree(luiTop)
                ?: return ActiveUfoState(null, allowed = false, isOverlay = true)
            clearUfoChrome(overlayUfo, expandHome = false)
            return ActiveUfoState(overlayUfo, allowed = true, isOverlay = true)
        }
        if (homeUfo != null && !isUfoActive(homeUfo)) {
            return ActiveUfoState(null, allowed = false, isOverlay = false)
        }
        return ActiveUfoState(homeUfo, allowed = true, isOverlay = false)
    }

    private fun topmostVisibleChild(container: ViewGroup?): View? {
        container ?: return null
        for (i in container.childCount - 1 downTo 0) {
            val child = container.getChildAt(i)
            if (child.isShown && child.alpha > 0.01f && child.width > 0 && child.height > 0) {
                return child
            }
        }
        return null
    }

    private fun findVisibleUfoInSubtree(root: View): ViewGroup? {
        if (root is ViewGroup && isUsableUfoRoot(root)) return root
        val group = root as? ViewGroup ?: return null
        for (i in group.childCount - 1 downTo 0) {
            findVisibleUfoInSubtree(group.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun isUfoActive(view: View): Boolean =
        view.isAttachedToWindow && view.isShown && view.height > 0 && view.translationY <= 24f

    private fun isUsableUfoRoot(view: View): Boolean =
        AdapterNavigationSearch.resourceEntryName(view) == "ufo_root" &&
            isUfoActive(view) && view.width > 0 &&
            (view as? ViewGroup)?.let(::findNewBtns)?.childCount == 5

    override fun barLayout(
        config: GlassConfig, width: Int, height: Int, density: Float, slots: Int,
    ): AdapterBarLayout? {
        if (!config.detachedPublish || slots != 5 || config.hiddenMask and (1 shl AI_INDEX) != 0 ||
            height <= 0 || width <= height + 12f * density
        ) return null
        val navigation = listOf(0, 1, 3, 4).filter { config.hiddenMask and (1 shl it) == 0 }
        if (navigation.isEmpty()) return null
        val actionLeft = width - height.toFloat()
        return AdapterBarLayout(
            mainWidth = actionLeft - 12f * density,
            actionLeft = actionLeft,
            actionSize = height.toFloat(),
            actionIndex = AI_INDEX,
            navigationIndices = navigation,
            actionFillColor = null,
            localActionOptics = true,
            localMainOptics = true,
        )
    }

    override fun suppressNativeBottomChrome(navigation: ViewGroup) {
        clearUfoChrome(navigation, expandHome = false)
    }

    internal fun clearUfoChrome(root: ViewGroup, expandHome: Boolean = true) {
        if (root.alpha != 0f) root.alpha = 0f
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            val id = AdapterNavigationSearch.resourceEntryName(child)
            if (id == "mid" || id == "preventTouchEventUfo" || id == "new_ai_home_top_shadow") {
                runCatching { child.background = ColorDrawable(Color.TRANSPARENT) }
                runCatching { child.alpha = 0f }
            }
        }
        if (expandHome) expandTabPagesFullBleed(root, isNonHomeSelected = false)
    }

    internal fun expandTabPagesFullBleed(
        navigation: ViewGroup,
        isNonHomeSelected: Boolean,
        barClearancePx: Int = 0,
        savedMargins: WeakHashMap<View, Int>? = null,
        savedPaddings: WeakHashMap<View, Int>? = null,
        trackedSheets: WeakHashMap<View, Boolean>? = null,
        cachedSheets: WeakHashMap<View, WeakReference<View>>? = null,
    ) {
        findTabPageContainer(navigation)?.let { tabContainer ->
            if (isNonHomeSelected && tabContainer.paddingBottom > 0) {
                savedPaddings?.putIfAbsent(tabContainer, tabContainer.paddingBottom)
                tabContainer.setPadding(
                    tabContainer.paddingLeft,
                    tabContainer.paddingTop,
                    tabContainer.paddingRight,
                    0,
                )
            }
            for (i in 0 until tabContainer.childCount) {
                val child = tabContainer.getChildAt(i)
                clearBottomInset(child, savedMargins, savedPaddings)
                findSurroundMap(child)?.let { surroundMap ->
                    adjustSurroundMapBottomMargin(
                        surroundMap,
                        barClearancePx,
                        savedMargins,
                        savedPaddings,
                    )
                }
                adjustNearbyBottomSheet(
                    child,
                    barClearancePx,
                    trackedSheets,
                    cachedSheets,
                )
            }
        }
        findHomePanelContainer(navigation)?.let { homePanelContainer ->
            for (i in 0 until homePanelContainer.childCount) {
                val child = homePanelContainer.getChildAt(i)
                val lp = child.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
                if (lp.height == ViewGroup.LayoutParams.MATCH_PARENT && lp.bottomMargin > 0) {
                    savedMargins?.putIfAbsent(child, lp.bottomMargin)
                    lp.bottomMargin = 0
                    child.layoutParams = lp
                }
            }
        }
    }

    private fun findTabPageContainer(navigation: ViewGroup): ViewGroup? {
        val pkg = navigation.context.packageName
        val res = navigation.resources
        val targetId = res.getIdentifier("aihome_tab_page_container", "id", pkg)
        val ufoContainer = navigation.parent as? ViewGroup
        val persistContainer = ufoContainer?.parent as? ViewGroup
        if (persistContainer != null) {
            if (targetId != 0) {
                (persistContainer.findViewById<View>(targetId) as? ViewGroup)?.let { return it }
            }
            for (i in 0 until persistContainer.childCount) {
                val child = persistContainer.getChildAt(i) as? ViewGroup ?: continue
                if (AdapterNavigationSearch.resourceEntryName(child) == "aihome_tab_page_container") {
                    return child
                }
            }
        }
        val root = navigation.rootView ?: return null
        return if (targetId != 0) root.findViewById<View>(targetId) as? ViewGroup else null
    }

    private fun findHomePanelContainer(navigation: ViewGroup): ViewGroup? {
        val pkg = navigation.context.packageName
        val res = navigation.resources
        val targetId = res.getIdentifier("home_panel_container", "id", pkg)
        val root = navigation.rootView ?: return null
        return if (targetId != 0) root.findViewById<View>(targetId) as? ViewGroup else null
    }

    private fun isSurroundMapView(view: View): Boolean =
        view.javaClass.simpleName == "SurroundMapLayout" ||
            ((view.id ushr 24) != 0 && AdapterNavigationSearch.resourceEntryName(view) == "surround_map")

    private fun findSurroundMap(root: View): View? {
        if (isSurroundMapView(root)) return root
        val group = root as? ViewGroup ?: return null
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (isSurroundMapView(child)) return child
        }
        return null
    }

    private const val BM_BOTTOM_SHEET_CLASS = "com.baidu.baidumaps.talos.view.scroll.BMBottomSheet"
    private const val BM_BOTTOM_SHEET_BEHAVIOR_CLASS =
        "com.baidu.baidumaps.talos.view.scroll.BMBottomSheetBehavior"
    private const val SHEET_STATE_TOP = 3
    private const val SHEET_STATE_MIDDLE = 5
    private const val SHEET_STATE_BOTTOM = 6

    private data class SheetReflection(
        val getBottomHeight: Method,
        val getCurrentState: Method,
        val behaviorField: Field,
        val behaviorDField: Field,
        val behaviorEField: Field,
        val behaviorFField: Field,
        val behaviorGField: Field,
        val behaviorHField: Field,
        val behaviorIField: Field,
        val behaviorJField: Field,
    )

    @Volatile
    private var cachedSheetReflection: Pair<Class<*>, SheetReflection>? = null
    private val verifiedBehaviors = WeakHashMap<Any, Boolean>()

    private fun resolveSheetReflection(sheet: View): SheetReflection? {
        val cls = sheet.javaClass
        cachedSheetReflection?.let { (cachedCls, methods) ->
            if (cachedCls === cls) return methods
        }
        return runCatching {
            val behaviorField = cls.declaredFields.firstOrNull {
                it.type.name == BM_BOTTOM_SHEET_BEHAVIOR_CLASS
            }?.apply { isAccessible = true } ?: return null
            val behaviorCls = behaviorField.type
            fun intField(name: String): Field =
                behaviorCls.getDeclaredField(name).apply { isAccessible = true }
            val methods = SheetReflection(
                getBottomHeight = cls.getMethod("getBottomHeight"),
                getCurrentState = cls.getMethod("getCurrentState"),
                behaviorField = behaviorField,
                behaviorDField = intField("d"),
                behaviorEField = intField("e"),
                behaviorFField = intField("f"),
                behaviorGField = intField("g"),
                behaviorHField = intField("h"),
                behaviorIField = intField("i"),
                behaviorJField = intField("j"),
            )
            cachedSheetReflection = cls to methods
            methods
        }.getOrNull()
    }

    private fun isDescendantOf(view: View, ancestor: View): Boolean {
        var parent: Any? = view.parent
        while (parent is View) {
            if (parent === ancestor) return true
            parent = parent.parent
        }
        return false
    }

    private fun findNearbyBottomSheet(
        tabChild: View,
        cachedSheets: WeakHashMap<View, WeakReference<View>>?,
    ): View? {
        val cached = cachedSheets?.get(tabChild)?.get()
        if (cached != null && cached.isAttachedToWindow && isDescendantOf(cached, tabChild)) {
            return cached
        }
        val queue = ArrayDeque<Pair<View, Int>>()
        queue.addLast(tabChild to 0)
        while (queue.isNotEmpty()) {
            val (view, depth) = queue.removeFirst()
            if (view.javaClass.name == BM_BOTTOM_SHEET_CLASS) {
                cachedSheets?.put(tabChild, WeakReference(view))
                return view
            }
            if (depth >= 10 || view !is ViewGroup) continue
            for (i in 0 until view.childCount) {
                queue.addLast(view.getChildAt(i) to (depth + 1))
            }
        }
        return null
    }

    private fun applySheetOffsets(
        reflection: SheetReflection,
        behavior: Any,
        parentH: Int,
        childH: Int,
        bottomH: Int,
    ): Int {
        val newG = (parentH - bottomH).coerceAtLeast(0)
        val newH = (newG - childH).coerceAtLeast(0)
        val d = reflection.behaviorDField.getInt(behavior)
        val e = reflection.behaviorEField.getInt(behavior)
        val newI = maxOf(newG - e, newH)
        val newJ = maxOf(newI - d, newH)
        reflection.behaviorFField.setInt(behavior, bottomH)
        reflection.behaviorGField.setInt(behavior, newG)
        reflection.behaviorHField.setInt(behavior, newH)
        reflection.behaviorIField.setInt(behavior, newI)
        reflection.behaviorJField.setInt(behavior, newJ)
        return newG
    }

    private fun adjustNearbyBottomSheet(
        tabChild: View,
        barClearancePx: Int,
        trackedSheets: WeakHashMap<View, Boolean>?,
        cachedSheets: WeakHashMap<View, WeakReference<View>>?,
    ) {
        if (barClearancePx <= 0) return
        val sheet = findNearbyBottomSheet(tabChild, cachedSheets) as? ViewGroup ?: return
        val parentH = sheet.height
        val child = sheet.getChildAt(0) ?: return
        val childH = child.height
        if (parentH <= 0 || childH <= 0) return
        val reflection = resolveSheetReflection(sheet) ?: return
        runCatching {
            val curState = (reflection.getCurrentState.invoke(sheet) as? Int) ?: return
            if (curState != SHEET_STATE_TOP &&
                curState != SHEET_STATE_MIDDLE &&
                curState != SHEET_STATE_BOTTOM
            ) return
            val originalH = (reflection.getBottomHeight.invoke(sheet) as? Int) ?: return
            if (originalH <= 0) return
            val behavior = reflection.behaviorField.get(sheet) ?: return
            val currentF = reflection.behaviorFField.getInt(behavior)
            val currentG = reflection.behaviorGField.getInt(behavior)
            if (verifiedBehaviors[behavior] != true) {
                val expectedOrigG = (parentH - originalH).coerceAtLeast(0)
                if (currentF != originalH || (currentG != 0 && currentG != expectedOrigG)) return
                verifiedBehaviors[behavior] = true
            }
            val density = sheet.resources.displayMetrics.density
            val targetH = if (originalH > (70f * density).toInt()) {
                originalH + barClearancePx
            } else {
                maxOf(originalH, barClearancePx + (16f * density).toInt())
            }
            val expectedNewG = (parentH - targetH).coerceAtLeast(0)
            if (currentF != targetH || currentG != expectedNewG) {
                val newG = applySheetOffsets(reflection, behavior, parentH, childH, targetH)
                if (curState == SHEET_STATE_BOTTOM) {
                    val dy = newG - child.top
                    if (dy != 0) child.offsetTopAndBottom(dy)
                }
                trackedSheets?.put(sheet, true)
                Log.i(
                    "OfflineGlass",
                    "BaiduMap sheet bottomHeight adjusted: orig=$originalH curF=$currentF target=$targetH newG=$newG clearance=$barClearancePx state=$curState",
                )
            }
        }
    }

    internal fun restoreBottomSheetHeight(sheet: View) {
        val sheetGroup = sheet as? ViewGroup ?: return
        if (!sheetGroup.isAttachedToWindow) return
        val parentH = sheetGroup.height
        val child = sheetGroup.getChildAt(0) ?: return
        val childH = child.height
        if (parentH <= 0 || childH <= 0) return
        val reflection = resolveSheetReflection(sheetGroup) ?: return
        runCatching {
            val originalH = (reflection.getBottomHeight.invoke(sheetGroup) as? Int) ?: return
            if (originalH <= 0) return
            val behavior = reflection.behaviorField.get(sheetGroup) ?: return
            if (verifiedBehaviors[behavior] == true) {
                val curF = reflection.behaviorFField.getInt(behavior)
                val curG = reflection.behaviorGField.getInt(behavior)
                val expectedOrigG = (parentH - originalH).coerceAtLeast(0)
                if (curF != originalH || curG != expectedOrigG) {
                    val restoredG = applySheetOffsets(reflection, behavior, parentH, childH, originalH)
                    val curState = (reflection.getCurrentState.invoke(sheetGroup) as? Int) ?: return
                    if (curState == SHEET_STATE_BOTTOM) {
                        val dy = restoredG - child.top
                        if (dy != 0) child.offsetTopAndBottom(dy)
                    }
                }
            }
        }
    }

    private fun adjustSurroundMapBottomMargin(
        surroundMap: View,
        barClearancePx: Int,
        savedMargins: WeakHashMap<View, Int>?,
        savedPaddings: WeakHashMap<View, Int>?,
    ) {
        if (barClearancePx <= 0) return
        val lp = surroundMap.layoutParams as? ViewGroup.MarginLayoutParams
        if (lp != null) {
            savedMargins?.putIfAbsent(surroundMap, lp.bottomMargin)
            val targetMargin = barClearancePx
            if (lp.bottomMargin != targetMargin) {
                lp.bottomMargin = targetMargin
                surroundMap.layoutParams = lp
            }
        }
        if (surroundMap.paddingBottom != 0) {
            savedPaddings?.putIfAbsent(surroundMap, surroundMap.paddingBottom)
            surroundMap.setPadding(
                surroundMap.paddingLeft,
                surroundMap.paddingTop,
                surroundMap.paddingRight,
                0,
            )
        }
    }

    private fun clearBottomInset(
        view: View,
        savedMargins: WeakHashMap<View, Int>?,
        savedPaddings: WeakHashMap<View, Int>?,
    ) {
        val lp = view.layoutParams as? ViewGroup.MarginLayoutParams
        if (lp != null && lp.bottomMargin != 0) {
            savedMargins?.putIfAbsent(view, lp.bottomMargin)
            lp.bottomMargin = 0
            view.layoutParams = lp
        }
        if (view.paddingBottom != 0) {
            savedPaddings?.putIfAbsent(view, view.paddingBottom)
            view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
        }
    }

    override fun createNavigationState(context: Context): AppNavigationState = BaiduMapNavigationState()
    override fun createNavigationState(context: Context, host: GlassHostLayout): AppNavigationState =
        BaiduMapNavigationState(host)

    override fun drawNavigation(canvas: Canvas, frame: AdapterNavigationFrame) = Unit

    internal fun findNewBtns(ufoRoot: ViewGroup): ViewGroup? {
        val directId = ufoRoot.resources.getIdentifier("new_btns", "id", ufoRoot.context.packageName)
        if (directId != 0) (ufoRoot.findViewById<View>(directId) as? ViewGroup)?.let { return it }
        for (i in 0 until ufoRoot.childCount) {
            val child = ufoRoot.getChildAt(i) as? ViewGroup ?: continue
            if (AdapterNavigationSearch.resourceEntryName(child) == "new_btns") return child
        }
        return null
    }
}
