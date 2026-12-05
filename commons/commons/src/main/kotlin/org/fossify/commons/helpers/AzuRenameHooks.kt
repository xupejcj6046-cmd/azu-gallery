package org.fossify.commons.helpers

import android.content.Context

/**
 * Azu 相簿：批量改名跟 App 之間的接口。
 * - tagsOf：「標籤」欄位（%t）要用 App 存的標籤；App 沒設定時 %t 是空的。
 * - onRenamed：每改好一個檔就通知 App（App 用來把標籤、我的最愛、資料庫的路徑換成新的）。
 */
object AzuRenameHooks {
    var tagsOf: ((Context, String) -> List<String>)? = null
    var onRenamed: ((Context, String, String) -> Unit)? = null

    fun renamed(context: Context, oldPath: String, newPath: String) {
        try {
            onRenamed?.invoke(context, oldPath, newPath)
        } catch (ignored: Exception) {
        }
    }
}
