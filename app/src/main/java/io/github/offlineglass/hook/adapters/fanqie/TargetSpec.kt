package io.github.offlineglass.hook.adapters.fanqie

import io.github.offlineglass.targets.AdapterSource
import io.github.offlineglass.targets.TargetSpec

internal const val FANQIE_BRAND_ACCENT = 0xFFFA6725.toInt()

internal val targetSpec = TargetSpec(
    key = "fanqie",
    packageName = "com.dragon.read",
    displayName = "番茄免费小说",
    source = AdapterSource.DEDICATED,
    activityHints = setOf("com.dragon.read.pages.main.MainFragmentActivity"),
    preferredSlots = 2..7,
    defaultAccentColor = FANQIE_BRAND_ACCENT,
    glassAccentColor = FANQIE_BRAND_ACCENT,
    hookSignals = hookSignals(),
)
