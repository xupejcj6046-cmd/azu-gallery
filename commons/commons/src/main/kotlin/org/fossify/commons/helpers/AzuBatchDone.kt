package org.fossify.commons.helpers

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * azu27 第五輪（Codex 第 18 項）：一批非同步的結果（例如逐張刪檔），每一項只算一次，全部回來了才結算一次。
 * 原本 commons 的批次刪檔看「最後一張」回來就結算（前面的可能還沒回來），同一張回報兩次也會重算，
 * 而且只要有一張刪掉就回報成功。[onAll] 帶沒成功的那些（空的 = 全部成功），在最後一個回報的執行緒上叫。
 */
class AzuBatchDone<T>(items: List<T>, private val onAll: (failed: List<T>) -> Unit) {
    private val left = AtomicInteger(items.size)
    private val seen: MutableSet<Int> = Collections.newSetFromMap(ConcurrentHashMap())
    private val failed = Collections.synchronizedList(ArrayList<T>())

    init {
        if (items.isEmpty()) onAll(emptyList())
    }

    /** 第 [index] 項的結果；同一項第二次回報不算 */
    fun report(index: Int, item: T, ok: Boolean) {
        if (!seen.add(index)) return
        if (!ok) failed.add(item)
        if (left.decrementAndGet() == 0) onAll(synchronized(failed) { ArrayList(failed) })
    }
}

/**
 * azu27 第五輪（Codex 第 12 項）：授權框、系統確認框的回呼各只有一格（BaseSimpleActivity 的靜態欄位）。
 * 換上新的回呼時，前一個還在等的先回報「沒成」（false）：原本直接蓋掉，前一個操作永遠等不到結果。
 */
object AzuCallbackSlot {
    fun abandon(old: ((Boolean) -> Unit)?, new: ((Boolean) -> Unit)?) {
        if (old != null && old !== new) old(false)
    }
}
