package io.github.offlineglass.hook.adapters.hongguo

import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.adapters.adaptive.AdaptiveViewportEngine

/** Release non-feed page viewport tab-bar reservations via [AdaptiveViewportEngine]. */
internal class HongguoPageViewport {
    private var sceneRef: ViewGroup? = null
    private var chromeRef: View? = null
    private var chromeBranch: View? = null

    private val engine = AdaptiveViewportEngine(object : AdaptiveViewportEngine.Policy {
        override val applyEndInsets: Boolean = false
        override val tolerancePx: Int = AdaptiveViewportEngine.DEFAULT_TOLERANCE_PX

        override fun shouldSkipSubtree(parent: ViewGroup): Boolean =
            chromeBranch != null && parent === chromeBranch

        override fun isKnownNestedParent(view: ViewGroup): Boolean =
            generateSequence<Class<*>>(view.javaClass) { it.superclass }.any {
                it.name == BOOKMALL_PARENT_RECYCLER || it.name == BETTER_PARENT_RECYCLER
            }
    })

    fun update(scene: ViewGroup, bottomChrome: View, selected: Int) {
        val height = bottomChrome.height
        if (height !in 1..(scene.height / 5)) return clear()
        sceneRef = scene
        chromeRef = bottomChrome
        chromeBranch = generateSequence(bottomChrome) { it.parent as? View }
            .firstOrNull { it.parent === scene }
        engine.update(
            root = scene,
            barHeightProvider = { chromeRef?.height ?: 0 },
            selection = selected,
            clearance = 0,
            isActive = {
                val root = sceneRef
                val chrome = chromeRef
                root != null && chrome != null && root.isAttachedToWindow && chrome.height in 1..(root.height / 5)
            },
        )
    }

    fun clear() {
        engine.restore()
        sceneRef = null
        chromeRef = null
        chromeBranch = null
    }

    private companion object {
        const val BOOKMALL_PARENT_RECYCLER = "com.dragon.read.widget.nestedrecycler.a"
        const val BETTER_PARENT_RECYCLER = "com.dragon.read.widget.nested2.BetterParentRecyclerView"
    }
}
