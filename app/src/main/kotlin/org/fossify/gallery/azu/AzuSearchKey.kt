package org.fossify.gallery.azu

/**
 * Azu 相簿：主畫面搜尋框按下鍵盤的「搜尋」鍵要做什麼。
 *
 * 新的主畫面搜尋（常用條件＋符合的檔案）不管設定都會出現；
 * 「在主畫面搜尋所有檔案」只決定按鍵盤搜尋鍵時要不要直接進完整的搜尋頁（試用1205-4 問題 2：
 * 以前這個設定開著時一點搜尋就跳舊搜尋頁，看不到新的主畫面搜尋）。
 */
object AzuSearchKey {
    enum class Action { OPEN_FULL_SEARCH, HIDE_KEYBOARD }

    fun onSearchKey(searchAllFilesByDefault: Boolean, query: String): Action =
        if (searchAllFilesByDefault && query.isNotBlank()) Action.OPEN_FULL_SEARCH else Action.HIDE_KEYBOARD
}
