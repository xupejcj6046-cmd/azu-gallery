package org.fossify.commons.helpers

/**
 * azu27 第五輪（Codex 第 11 項，Claude 第 2 項）：搬移時一張原檔怎麼刪。每一條路都要等到結果，才結算哪些算搬走
 * （原本交給 deleteFileBg 不等結果：Android 11 以上沒有所有檔案存取權時一張跳一個授權框，還沒按就結算，
 * 原檔還在就當複製；之後按允許原檔才刪掉，收藏、標籤留在不存在的原檔上，提示也說錯）。
 */
object AzuSourceDelete {
    enum class Way {
        /** 已經刪掉了 */
        DELETED,

        /** 等全部抄完一次問系統（一個確認框），按了才結算 */
        ASK_SYSTEM,

        /** 交給 deleteFileBg、等它回報（Android 8～10 記憶卡、隨身碟、Android/data：開始搬之前已經問過權限） */
        WAIT,
    }

    /**
     * [plain]：不是隨身碟、不是 Android/data 這類只能走 SAF 的位置；[rPlus]：Android 11 以上。
     * [deleteNow] 直接刪（File.delete：有所有檔案存取權、App 自己建的、Android 8～10 內部空間刪得掉）；
     * [folderDelete] 已經給過那個資料夾的權限時用它刪（沒給過是 null）；[exists] 刪完核對還在不在。
     */
    fun first(
        path: String,
        rPlus: Boolean,
        plain: Boolean,
        deleteNow: (String) -> Boolean,
        folderDelete: ((String) -> Boolean)?,
        exists: (String) -> Boolean,
    ): Way {
        if (plain && deleteNow(path)) return Way.DELETED
        if (!rPlus || !plain) return Way.WAIT
        if (folderDelete != null && folderDelete(path) && !exists(path)) return Way.DELETED
        return Way.ASK_SYSTEM
    }
}
