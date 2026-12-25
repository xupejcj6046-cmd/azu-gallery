package org.fossify.gallery.azu

/**
 * Azu 相簿：看圖頁重新讀清單後，要停在哪一頁。
 *
 * 原本只留著「第幾頁」（mPos）。編輯後覆蓋原檔，修改時間 +1 秒，照修改時間排序的資料夾順序就會變，
 * 同一個位置換成別張，回到看圖頁顯示的不是剛編輯的那張（12/25 平板、realme 都重現）。
 * 改成跟著「原本那一頁的檔案路徑」走：新清單裡找得到就跳到它的新位置，找不到（被刪掉、搬走）才照舊用原本的位置。
 */
object AzuPagerPosition {
    /**
     * @param currentPath 重新讀清單前正在看的那張（空字串表示不知道）
     * @param newPaths 新清單的路徑，順序跟畫面一樣
     * @param fallback 找不到時用的位置（原本的 mPos）
     */
    fun follow(currentPath: String, newPaths: List<String>, fallback: Int): Int {
        if (currentPath.isNotEmpty()) {
            val exact = newPaths.indexOf(currentPath)
            if (exact != -1) return exact
            // 原本比對路徑就不分大小寫（getPositionInList），這裡一樣
            val loose = newPaths.indexOfFirst { it.equals(currentPath, ignoreCase = true) }
            if (loose != -1) return loose
        }
        return fallback
    }
}
