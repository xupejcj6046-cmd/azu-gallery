package org.fossify.commons.interfaces

import org.fossify.commons.activities.BaseSimpleActivity

interface RenameTab {
    fun initTab(activity: BaseSimpleActivity, paths: ArrayList<String>)

    fun dialogConfirmed(useMediaFileExtension: Boolean, callback: (success: Boolean) -> Unit)

    /**
     * Azu 相簿：改名預覽。在畫面執行緒讀好目前的輸入，回傳一個在背景跑的工作；
     * 工作算出前 limit 張的「舊名 → 新名」。
     */
    fun azuPreviewTask(useMediaFileExtension: Boolean, limit: Int): (() -> AzuRenamePreview)? = null

    /** Azu 相簿：輸入一改就呼叫 onChanged（給預覽用） */
    fun azuWatch(onChanged: () -> Unit) {}

    /** Azu 相簿：在游標位置插入一個欄位代號（只有「格式」分頁用得到） */
    fun azuInsert(token: String) {}
}

/**
 * Azu 相簿：改名預覽的結果。
 * error 不是 null 時表示目前的輸入不能用（空白、有不能用的字），「確定」要變灰。
 */
class AzuRenamePreview(
    val rows: List<Row>,
    val total: Int,
    val error: Int? = null,
    /** 格式裡不認得的 % 代號（只提醒，不擋） */
    val unknownCodes: List<String> = emptyList(),
) {
    /** newName 是 null 表示這張不會改（note 說明原因） */
    class Row(val oldName: String, val newName: String?, val note: Int? = null)
}
