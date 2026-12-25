package org.fossify.commons.interfaces

interface CopyMoveListener {
    fun copySucceeded(copyOnly: Boolean, copiedAll: Boolean, destinationPath: String, wasCopyingOneFileOnly: Boolean)

    /**
     * Azu 相簿（12/25）：同上，多帶「來源 → 實際的目的路徑」（「保留兩者」會改成「名稱(1)」；跳過的、失敗的不在裡面），
     * 拍攝日期、收藏、標籤、重新掃描都要用這份，不能自己拿「目的資料夾/原檔名」去猜。
     *
     * azu27 審查（Codex 第 12 項）：[keptSources] 是搬移時原檔最後還在的來源（Android 11 以上系統刪除確認按取消、刪除失敗），
     * 這些只算複製：收藏、標籤、日期要留在原檔。複製時一律是空的。
     */
    fun copySucceededWithResults(
        copyOnly: Boolean, copiedAll: Boolean, destinationPath: String, wasCopyingOneFileOnly: Boolean, results: List<kotlin.Pair<String, String>>,
        keptSources: Set<String> = emptySet()
    ) {
        copySucceeded(copyOnly, copiedAll, destinationPath, wasCopyingOneFileOnly)
    }

    fun copyFailed()
}
