package io.github.offlineglass.targets

/** These adapters target Xiaomi system software, including Xiaomi's SystemUI implementation. */
internal object XiaomiSystemTargets {
    fun isAvailable(packageName: String): Boolean = true

    fun isVisibleInManager(target: TargetSpec, installedPackages: Set<String>): Boolean =
        target.packageName in installedPackages
}
