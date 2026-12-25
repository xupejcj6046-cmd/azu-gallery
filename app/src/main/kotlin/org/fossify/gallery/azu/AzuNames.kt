package org.fossify.gallery.azu

/**
 * 檔名長度：Android 的檔名上限是 255「位元組」，中日文一個字在 UTF-8 是 3 個位元組。
 * 原本暫存檔名用 take(80) 取前 80 個「字」，80 個中文字就 240 位元組，加上尾巴超過上限、暫存檔建不出來（點子 12/25 A5）。
 * 純邏輯，見 test/AzuNamesTest。
 */
object AzuNames {
    /** 暫存檔名裡原檔名最多留多少位元組（再加開頭的點、計數、「.azusave.tmp」也還在 255 以內） */
    const val TMP_STEM_BYTES = 150

    /** 從頭取到 UTF-8 不超過 maxBytes 位元組為止，不會切在一個字（含表情符號這種兩個 char 的字）的中間 */
    fun fitBytes(text: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        var bytes = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val size = when {
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }
            if (bytes + size > maxBytes) break
            bytes += size
            i += Character.charCount(cp)
        }
        return text.substring(0, i)
    }

    /** 暫存檔名用的原檔名前段 */
    fun tmpStem(name: String): String = fitBytes(name, TMP_STEM_BYTES)
}

/** 相簿縮圖查「編輯過」時，哪些路徑字串比不到就能直接說沒有（純邏輯，見 test/AzuNamesTest） */
object AzuEditedLookup {
    /** 媒體庫給的一般路徑：/storage/ 開頭、沒有 ./、../、連續斜線（這種路徑本身就是真正的路徑，不用再換算） */
    fun isPlainStoragePath(path: String): Boolean =
        path.startsWith("/storage/") && !path.contains("//") && !path.contains("/./") && !path.contains("/../") &&
            !path.endsWith("/.") && !path.endsWith("/..") && !path.startsWith("/storage/self/")
}
