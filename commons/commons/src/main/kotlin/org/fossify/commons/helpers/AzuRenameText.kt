package org.fossify.commons.helpers

/**
 * Azu 相簿：批次改名「格式」分頁的小工具（不碰 Android，才能用一般的單元測試驗證）。
 * - 插入欄位時，前面緊貼著文字就自動補「_」（以前日期＋流水號＋標籤會黏成「20230703_1200001travel」）。
 * - 找出格式裡不認得的 % 代號（例如打錯的 %q），預覽下面提醒；不認得的會照原樣變成檔名的一部分。
 */
object AzuRenameText {
    /** 認得的代號，跟 RenamePatternTab 的 AZU_TOKEN 一樣 */
    const val KNOWN_CODES = "YMDhmsinfxt"

    private val SEPARATORS = setOf(' ', '_', '-', '.', '(', '[', '{', '　', '・')

    /** 在 [start, end) 換成 token；前一個字不是分隔符號就先補「_」。回傳 [新文字, 游標位置] */
    fun insert(text: String, start: Int, end: Int, token: String): Pair<String, Int> {
        val a = minOf(start, end).coerceIn(0, text.length)
        val b = maxOf(start, end).coerceIn(0, text.length)
        val before = if (a > 0) text[a - 1] else null
        val piece = if (before != null && before !in SEPARATORS && token.isNotEmpty() && token[0] !in SEPARATORS) "_$token" else token
        return (text.substring(0, a) + piece + text.substring(b)) to (a + piece.length)
    }

    /**
     * 格式裡不認得的 % 代號（照出現順序、不重複）。跟改名的規則一樣掃（AZU_TOKEN 是 %[YMDhmsinfxt]）：
     * 認得的代號吃掉兩個字；其他的 % 只吃一個字，所以「%%n」是單獨一個 % 加上 %n，結尾單獨一個 % 也算。
     */
    fun unknownCodes(pattern: String): List<String> {
        val result = LinkedHashSet<String>()
        var i = 0
        while (i < pattern.length) {
            if (pattern[i] == '%') {
                val next = pattern.getOrNull(i + 1)
                if (next != null && next in KNOWN_CODES) {
                    i += 2
                    continue
                }
                result.add(if (next == null || next == '%') "%" else "%$next")
            }
            i++
        }
        return result.toList()
    }
}
