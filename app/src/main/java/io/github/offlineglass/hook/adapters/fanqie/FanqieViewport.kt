package io.github.offlineglass.hook.adapters.fanqie

import android.view.View
import android.view.ViewGroup
import io.github.offlineglass.hook.adapters.adaptive.AdaptiveViewportEngine

/** Policy wrapper around [AdaptiveViewportEngine] for Tomato Free Novel's BookMall,
 * Bookshelf, and KMP Mine pages. */
internal class FanqieViewport {
    private var binding: FanqieBinding? = null
    private var selection: Int? = null
    private val controls = FanqieFloatingControls()
    val video = FanqieVideoControls()

    private val engine = AdaptiveViewportEngine(object : AdaptiveViewportEngine.Policy {
        override fun shouldSkipRefresh(root: ViewGroup, selection: Int?): Boolean =
            selection?.let { binding?.tabs?.getOrNull(it)?.title?.text?.toString() } == "短剧"

        override fun shouldSkipSubtree(parent: ViewGroup): Boolean =
            parent.javaClass.name == SHORT_VIDEO_REFRESH_LAYOUT

        override fun onBeginRefresh(root: ViewGroup, clearance: Int) {
            controls.begin(root, clearance)
        }

        override fun onFinishRefresh() {
            controls.finish()
        }

        override fun onLayoutOrScroll() {
            video.invalidate()
        }

        override fun onVisitParent(
            parent: ViewGroup,
            barHeight: Int,
            registerChannel: (ViewGroup) -> Unit,
        ) {
            controls.inspect(parent)
            if (parent.javaClass.name == BOOKMALL_CHANNEL_PAGER &&
                (parent.parent?.parent as? View)?.javaClass?.name == BOOKMALL_COORDINATOR
            ) {
                for (index in 0 until minOf(parent.childCount, 12)) {
                    val channel = parent.getChildAt(index) as? ViewGroup ?: continue
                    if (channel.width != parent.width || channel.height != parent.height ||
                        channel.childCount !in 1..20
                    ) continue
                    val refresh = (0 until channel.childCount).map(channel::getChildAt).singleOrNull {
                        it.javaClass.name == SUPER_SWIPE_REFRESH
                    } ?: continue
                    if (refresh.width != channel.width || refresh.height < channel.height / 2) continue
                    registerChannel(channel)
                }
            }
        }

        override fun isKnownNestedParent(view: ViewGroup): Boolean =
            generateSequence<Class<*>>(view.javaClass) { it.superclass }.any {
                it.name == BOOKMALL_PARENT_RECYCLER ||
                    it.name == BETTER_PARENT_RECYCLER ||
                    it.name == BOOKSHELF_PARENT_RECYCLER
            }

        override fun isDirectLeafList(view: ViewGroup, inChannel: Boolean): Boolean =
            inChannel && view.javaClass.name == BOOKMALL_CHILD_RECYCLER

        override fun isNestedChildPage(view: ViewGroup): Boolean =
            view.javaClass.name == NESTED_CHILD_LAYOUT
    })

    fun update(home: FanqieBinding, gap: Int) {
        val index = home.selected()
        binding = home
        selection = index
        engine.update(
            root = home.pages,
            barHeightProvider = { binding?.frame?.height ?: 0 },
            selection = index,
            clearance = gap,
            isActive = { binding?.active() == true },
        )
    }

    fun restore() {
        video.restore()
        engine.restore()
        controls.finish()
        binding = null
        selection = null
    }

    private companion object {
        const val SHORT_VIDEO_REFRESH_LAYOUT =
            "com.dragon.read.component.shortvideo.impl.feedtab.PullToRefreshDetectLayout"
        const val BOOKMALL_CHANNEL_PAGER =
            "com.dragon.read.component.biz.impl.ui.global.InterceptSelectViewPager"
        const val BOOKMALL_COORDINATOR =
            "com.dragon.read.component.biz.impl.bookmall.widge.BookMallCoordinatorLayout"
        const val SUPER_SWIPE_REFRESH = "com.dragon.read.widget.refresh.SuperSwipeRefreshLayout"
        const val NESTED_CHILD_LAYOUT = "com.dragon.read.widget.nestedrecycler.NestedChildLayout"
        const val BOOKMALL_CHILD_RECYCLER = "com.dragon.read.widget.nestedrecycler.ChildRecyclerView"
        const val BOOKMALL_PARENT_RECYCLER = "com.dragon.read.widget.nestedrecycler.a"
        const val BETTER_PARENT_RECYCLER = "com.dragon.read.widget.nested2.BetterParentRecyclerView"
        const val BOOKSHELF_PARENT_RECYCLER =
            "com.dragon.read.component.biz.impl.bookshelf.booklayout.recyclerview.NestedBookshelfRecyclerview"
    }
}
