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
     * 從回收桶還原、重新掃描之後，媒體庫要改回的修改時間（毫秒，null = 不用改）。
     * Android 8～10 不讓 App 改共用空間裡檔案的修改時間，還原出來的檔是今天的，掃描也就把媒體庫寫成今天。
     * 檔案時間對的就不用改。
     * azu27 審查（Codex 第 1 項）：只管修改時間，拍攝時間一律不推算、不寫（使用者規定拍攝時間只能「保住原值」，
     * 還原時由 AzuTakenKeep 放回丟進回收桶時記下的值，原本 NULL 就維持 NULL）。
     */
    fun afterRestore(wanted: Long, fileModified: Long): Long? {
        if (wanted <= 0L || sameTime(fileModified, wanted)) return null
        return wanted
    }

    /**
     * 讀回來的修改時間 [a] 跟要的 [b] 算不算一樣：差不到 1 秒。
     * azu27 第五輪（Codex 第 10 項）：原本差不到 2 秒都算，「再加 1 秒」完全沒加上去也會當成改好了
     */
    fun sameTime(a: Long, b: Long): Boolean = Math.abs(a - b) < 1000L

    /**
     * 照片內容換過（覆蓋、旋轉、調整尺寸、復原）之後，檔案要用的修改時間（毫秒）：比換之前晚 1 秒。
     * Google 相簿這類 App 看「修改時間」判斷照片有沒有變（12/22 realme 實測：時間原封不動改回去，
     * 它就一直顯示快取裡的舊圖，重開也一樣；加 1 秒馬上換成新圖），所以內容換過不能把時間改回一模一樣。
     * 使用者 12/22 同意這個例外：只加 1 秒，相簿排序位置不變；EXIF 拍攝日期、媒體庫的拍攝時間照舊不動。
     * [targetBefore] 一律是「寫入前這個目標檔」的修改時間（azu27 審查 Codex 第 16 項：底層 AzuSafeWrite 和上層同一個算法，
     * 不再拿來源或原圖備份的時間比大小；另存成新檔的不用這個，沿用來源的時間）。
     * 不知道原本的時間（0 或負數）回傳 0，呼叫的地方照舊不動檔案時間。
     */
    fun afterContentChange(targetBefore: Long): Long = if (targetBefore <= 0L) 0L else targetBefore + CONTENT_CHANGE_STEP_MS

    /**
     * 存檔後要用的修改時間：[targetExisted] 寫入前目標檔已經在（覆蓋）就是 [targetBefore] + 1 秒，
     * 新建的檔沿用來源的 [sourceTime]（azu27 審查 Codex 第 16 項）
     */
    fun afterSave(targetExisted: Boolean, targetBefore: Long, sourceTime: Long): Long =
        if (targetExisted) afterContentChange(targetBefore) else sourceTime

    const val CONTENT_CHANGE_STEP_MS = 1000L
}
