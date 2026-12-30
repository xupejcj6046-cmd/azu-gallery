package org.fossify.gallery.azu

import org.fossify.gallery.R

/**
 * Azu 相簿 12/30 審查（Opus 3）：刪除確認的問句。
 * 回收桶關掉、或是在回收桶裡刪，其實都是永久刪除，原本問句還是一般的「確定要刪除…嗎？」，看不出救不回來。
 * 只換問句，實際怎麼刪不變（跟上游選問句的條件一模一樣：會放進回收桶＝有開回收桶、沒有暫時略過、不在回收桶裡）。
 */
object AzuDeleteWording {
    enum class Kind { MOVE_TO_BIN, PERMANENT, PERMANENT_FROM_BIN }

    fun kind(useRecycleBin: Boolean, tempSkipRecycleBin: Boolean, inRecycleBin: Boolean): Kind = when {
        inRecycleBin -> Kind.PERMANENT_FROM_BIN
        useRecycleBin && !tempSkipRecycleBin -> Kind.MOVE_TO_BIN
        else -> Kind.PERMANENT
    }

    /**
     * 12/31：刪資料夾（DirectoryAdapter）的問句。實際刪除（MainActivity.deleteFolders）：有開回收桶、沒有暫時略過 → 丟回收桶，
     * 否則永久刪除；問句跟著講明永久刪除、救不回來（跟多選刪除、看圖頁刪除同一句）。
     * 只選「我的最愛」那一格時只是清掉最愛標記、不刪檔，照上游用一般問句。
     */
    fun folderQuestionRes(useRecycleBin: Boolean, tempSkipRecycleBin: Boolean, onlyFavorites: Boolean): Int =
        if (onlyFavorites) {
            org.fossify.commons.R.string.deletion_confirmation
        } else {
            questionRes(kind(useRecycleBin, tempSkipRecycleBin, inRecycleBin = false))
        }

    /** 問句的字串（裡面一個 %s 放檔名和大小） */
    fun questionRes(kind: Kind): Int = when (kind) {
        Kind.MOVE_TO_BIN -> org.fossify.commons.R.string.move_to_recycle_bin_confirmation
        Kind.PERMANENT -> R.string.azu_delete_permanently_confirmation
        Kind.PERMANENT_FROM_BIN -> R.string.azu_delete_from_bin_confirmation
    }
}
