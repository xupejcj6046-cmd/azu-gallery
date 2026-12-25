package org.fossify.commons.helpers

/**
 * azu27 審查（Claude 第 4 項）：清單裡「這個路徑在第幾個」用對照表查。原本每查一次都從頭比一遍（還要每一張重算選取編號），
 * 多選幾千張時全選、刪除、取得選取項目都是 n × n，會卡。
 *
 * - 清單換掉（不同物件）或長度變了就重建對照表。
 * - 查到的位置一定再核對那個位置真的是這個路徑（清單被原地搬動過也不會給錯位置），對不上就重建再查。
 * - 對照表裡沒有：照原本的方式從頭找一次（清單被原地換掉內容也不會漏找），找到了就重建。
 * 結果跟原本的 indexOfFirst 一樣：第一個符合的位置，沒有回傳 -1。
 * azu27 第五輪（Claude 第 9 項）：有背景執行緒在查（取選取項目），對照表的讀寫都鎖起來（原本兩條執行緒同時改 HashMap 可能丟例外、閃退）。
 * （Codex 第 26 項）清單換掉時呼叫 [invalidate]，不再拿著上一份大清單。
 */
class AzuPositionIndex<T>(private val pathOf: (T) -> String?) {
    private var list: List<T>? = null
    private var size = -1
    private val index = HashMap<String, Int>()

    @Synchronized
    fun positionOf(items: List<T>, path: String): Int {
        if (items !== list || items.size != size) rebuild(items)
        index[path]?.let { at -> if (at in items.indices && pathOf(items[at]) == path) return at }
        val found = items.indexOfFirst { pathOf(it) == path }
        if (found != -1) rebuild(items)
        return found
    }

    /** 清單換掉了：放掉舊清單和對照表（下次查的時候照新清單重建） */
    @Synchronized
    fun invalidate() {
        index.clear()
        list = null
        size = -1
    }

    /** 測試用：現在是不是還拿著 [items] */
    @Synchronized
    internal fun holds(items: List<T>): Boolean = list === items

    private fun rebuild(items: List<T>) {
        index.clear()
        items.forEachIndexed { i, item -> pathOf(item)?.let { index.putIfAbsent(it, i) } }
        list = items
        size = items.size
    }
}
