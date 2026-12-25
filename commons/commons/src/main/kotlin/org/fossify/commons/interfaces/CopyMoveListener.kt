package org.fossify.commons.interfaces

interface CopyMoveListener {
    fun copySucceeded(copyOnly: Boolean, copiedAll: Boolean, destinationPath: String, wasCopyingOneFileOnly: Boolean)

    /**
     * Azu 相簿（12/25）：同上，多帶「來源 → 實際的目的路徑」（「保留兩者」會改成「名稱(1)」；跳過的、失敗的不在裡面），
     * 拍攝日期、收藏、標籤、重新掃描都要用這份，不能自己拿「目的資料夾/原檔名」去猜。
     */
    fun copySucceededWithResults(
        copyOnly: Boolean, copiedAll: Boolean, destinationPath: String, wasCopyingOneFileOnly: Boolean, results: List<kotlin.Pair<String, String>>
    ) {
        copySucceeded(copyOnly, copiedAll, destinationPath, wasCopyingOneFileOnly)
    }

    fun copyFailed()
}
