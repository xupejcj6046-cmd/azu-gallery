package org.fossify.commons.helpers

/**
 * Azu 相簿（12/25，azu27 審查第 13 項）：多選用的選取編號，一個完整路徑一個、不會重複。
 *
 * 原本用路徑的 hashCode 當選取編號，不同路徑可能撞號（例如 "Aa" 跟 "BB" 的 hashCode 一樣）：
 * 撞號的兩個資料夾會一起被選、背景重新整理保留選取時選取可能轉到另一個資料夾，之後刪除就刪錯。
 * 這裡照第一次看到的順序發號，同一個路徑永遠拿到同一個號（重新整理後還認得），不同路徑一定不同號。
 *
 * azu27 審查（12/25 第四輪）：
 * - Claude 第 4 項：可以從編號反查路徑（[pathOf]），清單用對照表找位置，不用每查一次就把整個清單重算編號。
 * - Codex 第 24 項：清單換過之後收回「不在清單裡、也沒被選著」的編號（[retain]，原本只增不減）；
 *   號碼用獨立的計數器發，收回的號不會再發給別的路徑（不會撞號）。
 */
class AzuPathKeys {
    private val keys = HashMap<String, Int>()
    private val paths = HashMap<Int, String>()
    private var next = 0

    fun keyOf(path: String): Int = synchronized(keys) {
        keys[path] ?: (++next).also {
            keys[path] = it
            paths[it] = path
        }
    }

    /** 這個編號是哪個路徑（沒發過、已經收回的回傳 null）；不會發新號 */
    fun pathOf(key: Int): String? = synchronized(keys) { paths[key] }

    /** 收回不在 [current] 裡、也不在 [selected] 裡的編號 */
    fun retain(current: Collection<String>, selected: Collection<Int>) = synchronized(keys) {
        val keepPaths = current as? Set<String> ?: current.toHashSet()
        val keepKeys = selected as? Set<Int> ?: selected.toHashSet()
        val it = keys.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.key !in keepPaths && entry.value !in keepKeys) {
                paths.remove(entry.value)
                it.remove()
            }
        }
    }

    /** 只給測試用：目前記著幾個路徑 */
    internal fun sizeForTest(): Int = synchronized(keys) { keys.size }
}
