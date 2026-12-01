package io.github.offlineglass.hook.adapters.fanqie

import io.github.offlineglass.targets.HookSignal

internal fun hookSignals(): List<HookSignal> = listOf(
    HookSignal("com.dragon.read.pages.main.MainFragmentActivity", listOf("onResume", "onWindowFocusChanged")),
    HookSignal("com.dragon.read.widget.BottomTabBarLayout", listOf("onAttachedToWindow", "onLayout")),
)
