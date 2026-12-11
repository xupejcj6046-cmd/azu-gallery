package org.fossify.gallery.azu

/**
 * Azu 相簿：App 資料庫（快取）裡一張照片要記的日期。
 *
 * 原版 Fossify 在媒體庫有變動時（新照片、改名、搬移都會觸發）直接把「現在」當成拍攝和修改時間寫進快取，
 * 批次改名後「標籤」、搜尋、統計就把舊照片算成今天拍的（試用1205-4 實機測試問題 1）。
 * 現在一律照這個順序：App 自己記的拍攝日期 → 媒體庫的拍攝日期 → 檔案的修改時間，絕不用「現在」。
 * 寫成不碰 Android 的函式，才能用一般的單元測試驗證（見 test/AzuMediaDatesTest）。
 */
object AzuMediaDates {
    /** 回傳 [修改時間, 拍攝時間]（毫秒）。fileModified 是檔案本身的修改時間；savedTaken 是 App 記的；storeTaken 是媒體庫的 */
    fun forCache(fileModified: Long, savedTaken: Long, storeTaken: Long): Pair<Long, Long> {
        val modified = if (fileModified > 0L) fileModified else 0L
        val taken = when {
            savedTaken > 0L -> savedTaken
            storeTaken > 0L -> storeTaken
            else -> modified
        }
        return modified to taken
    }

    /**
     * 從回收桶還原、重新掃描之後，媒體庫要改回的日期（毫秒，null = 不用改）：[修改時間, 拍攝時間]。
     * Android 8～10 不讓 App 改共用空間裡檔案的修改時間，還原出來的檔是今天的，掃描也就把媒體庫寫成今天。
     * 檔案時間對的就不用改；拍攝時間只有「掃描拿檔案時間充當的」（沒有 EXIF 日期）才改，EXIF 的日期本來就對。
     */
    fun afterRestore(wanted: Long, fileModified: Long, storeTaken: Long): Pair<Long?, Long?> {
        if (wanted <= 0L || Math.abs(fileModified - wanted) < 2000L) return null to null
        val taken = if (storeTaken <= 0L || Math.abs(storeTaken - fileModified) < 2000L) wanted else null
        return wanted to taken
    }

}
