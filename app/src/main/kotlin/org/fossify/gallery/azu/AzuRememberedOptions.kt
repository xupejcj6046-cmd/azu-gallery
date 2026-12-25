package org.fossify.gallery.azu

/**
 * 記住上次的選項（點子 12/25 B2 批次改名、B7 拼圖）。
 * 存成「名字 → 字串」，讀回來時每一項都檢查，存壞或舊版沒有的就用預設值，不會讓畫面打不開。
 * 純邏輯，見 test/AzuRememberedOptionsTest。
 */
object AzuRememberedOptions {
    // ===== 批次改名 =====
    private const val PREFIX = "prefix"
    private const val SUFFIX = "suffix"
    private const val FIND = "find"
    private const val REPLACE = "replace"
    private const val IGNORE_CASE = "ignore_case"
    private const val NUMBERING = "numbering"
    private const val PATTERN = "pattern"
    private const val START = "start"
    private const val ORDER = "order"
    private const val DESCENDING = "descending"

    fun renameToMap(o: AzuRenamePlan.Options): Map<String, String> = mapOf(
        PREFIX to o.prefix,
        SUFFIX to o.suffix,
        FIND to o.find,
        REPLACE to o.replace,
        IGNORE_CASE to o.ignoreCase.toString(),
        NUMBERING to o.numbering.toString(),
        PATTERN to o.pattern,
        START to o.start.toString(),
        ORDER to o.order.name,
        DESCENDING to o.descending.toString(),
    )

    /** isFolders：資料夾沒有「拍攝時間」排序，存的是那個就改回照名字 */
    fun renameFromMap(map: Map<String, String?>, isFolders: Boolean): AzuRenamePlan.Options {
        val default = AzuRenamePlan.Options()
        var order = map[ORDER]?.let { name -> AzuRenamePlan.Order.values().firstOrNull { it.name == name } } ?: default.order
        if (isFolders && order == AzuRenamePlan.Order.TAKEN) order = AzuRenamePlan.Order.NAME
        return AzuRenamePlan.Options(
            prefix = map[PREFIX] ?: default.prefix,
            suffix = map[SUFFIX] ?: default.suffix,
            find = map[FIND] ?: default.find,
            replace = map[REPLACE] ?: default.replace,
            ignoreCase = map[IGNORE_CASE]?.toBooleanStrictOrNull() ?: default.ignoreCase,
            numbering = map[NUMBERING]?.toBooleanStrictOrNull() ?: default.numbering,
            pattern = map[PATTERN]?.takeIf { it.isNotEmpty() } ?: default.pattern,
            start = map[START]?.toIntOrNull()?.takeIf { it in 0..999_999_999 } ?: default.start,
            order = order,
            descending = map[DESCENDING]?.toBooleanStrictOrNull() ?: default.descending,
        )
    }

    // ===== 拼圖 =====
    data class Collage(val layout: Int, val spacing: Int, val blackBackground: Boolean)

    /** layout：0 直向、1 橫向、2 格狀；spacing：0 無、1 細、2 粗；超出範圍的用預設（直向、無間距、白底） */
    fun collage(layout: Int, spacing: Int, blackBackground: Boolean): Collage =
        Collage(layout.takeIf { it in 0..2 } ?: 0, spacing.takeIf { it in 0..2 } ?: 0, blackBackground)
}

/** 主畫面搜尋框的「最近搜尋」：最近的在前、最多 5 筆、同一個字不重複（點子 12/25 B5） */
object AzuRecentSearches {
    const val MAX = 5

    fun add(list: List<String>, text: String): List<String> {
        val clean = text.replace('\n', ' ').trim()
        if (clean.isEmpty()) return list
        return (listOf(clean) + list.filterNot { it.equals(clean, ignoreCase = true) }).take(MAX)
    }

    fun remove(list: List<String>, text: String): List<String> = list.filterNot { it == text }

    fun encode(list: List<String>): String = list.joinToString("\n")

    fun decode(saved: String?): List<String> =
        saved.orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX)
}
