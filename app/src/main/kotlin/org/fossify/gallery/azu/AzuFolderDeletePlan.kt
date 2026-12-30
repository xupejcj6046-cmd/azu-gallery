package org.fossify.gallery.azu

/**
 * Azu 相簿：主畫面刪資料夾時，選取裡有「回收桶」那一格，這次要不要清空回收桶。
 * 抽成純函式，方便測試每一種選法（DirectoryAdapter.deleteFolders 照這裡決定）。
 */
object AzuFolderDeletePlan {
    enum class Kind { RECYCLE_BIN, FAVORITES, FOLDER }

    /**
     * 這次要清空回收桶嗎：只有單獨選回收桶才清（askConfirmDelete 對這種選法另外問「清空回收桶嗎」）。
     * 跟任何別的項目一起選（一般資料夾、我的最愛都算）都不清：確認框問的是一般刪除句，沒講會清空回收桶；
     * 跟資料夾一起時，剛丟進回收桶的也可能被一起清掉。
     */
    fun emptiesRecycleBin(selected: List<Kind>): Boolean =
        selected.contains(Kind.RECYCLE_BIN) && selected.all { it == Kind.RECYCLE_BIN }

    /** 選了回收桶、這次卻不清空：要跳提示（azu_bin_not_emptied） */
    fun skipsRecycleBin(selected: List<Kind>): Boolean =
        selected.contains(Kind.RECYCLE_BIN) && !emptiesRecycleBin(selected)
}
