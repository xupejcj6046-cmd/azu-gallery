package org.fossify.gallery.azu

/**
 * Azu 相簿：記住看圖頁最後停在哪一張。
 * 從相簿點進去、左右滑了很多張再按返回時，相簿用這個捲到剛剛看的那一張
 * （原本會停在點進去的那一張附近，要自己找看到哪裡）。只放在記憶體，不存檔。
 */
object AzuLastViewed {
    @Volatile
    private var path: String? = null

    fun set(viewedPath: String) {
        path = viewedPath.ifEmpty { null }
    }

    /** 拿出來之後就清掉，下一次返回不會再捲一次 */
    fun take(): String? {
        val result = path
        path = null
        return result
    }
}
