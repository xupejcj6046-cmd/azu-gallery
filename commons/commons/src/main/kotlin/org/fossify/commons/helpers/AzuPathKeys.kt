package org.fossify.commons.helpers

/**
 * Azu 相簿（12/25，azu27 審查第 13 項）：多選用的選取編號，一個完整路徑一個、不會重複。
 *
 * 原本用路徑的 hashCode 當選取編號，不同路徑可能撞號（例如 "Aa" 跟 "BB" 的 hashCode 一樣）：
 * 撞號的兩個資料夾會一起被選、背景重新整理保留選取時選取可能轉到另一個資料夾，之後刪除就刪錯。
 * 這裡照第一次看到的順序發號，同一個路徑永遠拿到同一個號（重新整理後還認得），不同路徑一定不同號。
 */
class AzuPathKeys {
    private val keys = HashMap<String, Int>()

    fun keyOf(path: String): Int = synchronized(keys) { keys.getOrPut(path) { keys.size + 1 } }
}
