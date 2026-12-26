package org.fossify.commons.helpers

import java.io.File

/**
 * Azu 相簿（azu23）：改檔名要不要直接改。
 * Android 11 以上（儲存空間走 FUSE），舊做法「先建空白暫存檔 → 把照片改名蓋上去 → 再改成新名字」偶爾會讓照片變成 0 位元組
 * （系統在背景處理那個新建的空白檔，處理完時照片已經搬到那個名字上了）。所以直接改名，不建空白檔。
 * 資料夾維持舊做法；只改大小寫的見 [tryDirect]。
 */
object AzuRenameMode {
    fun direct(sdkInt: Int, isFile: Boolean, oldPath: String, newPath: String): Boolean =
        sdkInt >= 30 && isFile && !oldPath.equals(newPath, ignoreCase = true)

    enum class Result {
        /** 改好了 */
        RENAMED,
        /** 不適用（Android 10 以下、資料夾）：照舊做法 */
        NOT_TRIED,
        /** 沒改成，照片原封不動（例如沒有寫入權限）：呼叫的人改走舊做法（系統授權對話框那條路） */
        FAILED,
        /** 只改大小寫時搬到暫時名後卡住、也搬不回來：照片停在暫時名（紀錄留著，下次開 App 修好），不要再試別的做法 */
        STUCK,
        /**
         * azu27 第九輪（Codex 抽查第 7 項）：只改大小寫要先搬到暫時名，改名紀錄卻建不起來（例如手機儲存空間滿了）：
         * 沒有開始，照片原封不動。不要再試別的做法，跟使用者說一聲就停
         */
        NO_RECORD,
    }

    /**
     * Android 11 以上的檔案直接改名，不先建空白暫存檔。只改大小寫時（大小寫不分的儲存空間），
     * 先搬到自己取、確定沒有人用的暫時名再搬到新名字，一樣不建空白檔，中間被砍掉靠改名紀錄修好。
     */
    fun tryDirect(sdkInt: Int, oldFile: File, newFile: File): Result {
        if (sdkInt < 30 || !oldFile.isFile) return Result.NOT_TRIED
        if (!oldFile.path.equals(newFile.path, ignoreCase = true)) {
            return if (oldFile.renameTo(newFile)) Result.RENAMED else Result.FAILED
        }
        val dir = oldFile.parentFile ?: return Result.FAILED
        val ext = oldFile.extension.let { if (it.isEmpty()) "" else ".$it" }
        var temp = File(dir, "azu_case_${System.currentTimeMillis() % 1_000_000}$ext")
        var n = 0
        while (temp.exists()) temp = File(dir, "azu_case_${System.currentTimeMillis() % 1_000_000}_${++n}$ext")
        // azu27 第九輪（Codex 抽查第 7 項）：紀錄建不起來就不搬。原本照樣搬：搬到暫時名之後被砍掉，照片就停在 azu_case_… 這個名字上，
        // 沒有紀錄可以把它改成新名字或改回來
        val journal = AzuRenameJournal.begin(oldFile.path, temp.path, newFile.path) ?: return Result.NO_RECORD
        if (!oldFile.renameTo(temp)) {
            AzuRenameJournal.end(journal)
            return Result.FAILED
        }
        if (temp.renameTo(newFile)) {
            AzuRenameJournal.end(journal)
            return Result.RENAMED
        }
        if (temp.renameTo(oldFile)) {
            AzuRenameJournal.end(journal)
            return Result.FAILED
        }
        return Result.STUCK
    }
}
