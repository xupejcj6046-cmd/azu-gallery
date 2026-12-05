package org.fossify.gallery.azu

/**
 * Azu 相簿：照片在不在上鎖的資料夾裡。
 * 跟相簿上鎖的規則一樣，只看照片所在的那一層資料夾（子資料夾不算）。
 * 寫成不碰 Android 的函式，才能用一般的單元測試驗證（見 test/AzuLockTest）。
 */
object AzuLock {
    /** 照片所在的資料夾（「/a/b/c.jpg」→「/a/b」） */
    fun parentOf(path: String): String = path.trimEnd('/').substringBeforeLast('/', "")

    fun inLockedFolder(path: String, isProtected: (String) -> Boolean): Boolean {
        val parent = parentOf(path)
        return parent.isNotEmpty() && isProtected(parent)
    }

    /** 拿掉上鎖資料夾裡的項目（「我的最愛」的數量、封面、內容都靠這個過濾） */
    fun <T> withoutLocked(items: Collection<T>, pathOf: (T) -> String, isProtected: (String) -> Boolean): List<T> =
        items.filterNot { inLockedFolder(pathOf(it), isProtected) }
}
