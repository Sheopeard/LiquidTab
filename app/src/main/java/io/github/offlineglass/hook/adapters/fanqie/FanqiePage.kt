package io.github.offlineglass.hook.adapters.fanqie

/** Known main destinations of Tomato Free Novel, including tabs Surification may hide. */
internal enum class FanqiePage(val label: String) {
    STORE("书城"),
    SERIES("短剧"),
    EARN("赚钱"),
    SHELF("书架"),
    MINE("我的"),
    ;

    companion object {
        fun fromNativeType(type: String?): FanqiePage? = when (type) {
            "BookStore" -> STORE
            "VideoSeriesFeedTab" -> SERIES
            "LuckyBenefit" -> EARN
            "Bookshelf", "BookShelf" -> SHELF
            "MyProfile" -> MINE
            else -> null
        }

        fun fromNativeLabel(label: String?): FanqiePage? = when (label?.trim()) {
            "书城" -> STORE
            "短剧" -> SERIES
            "赚钱", "福利" -> EARN
            "书架" -> SHELF
            "我的", "我" -> MINE
            else -> null
        }
    }
}
