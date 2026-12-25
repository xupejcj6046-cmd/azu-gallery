package org.fossify.commons.helpers

import java.util.Collections

/**
 * azu27 第六輪（原則 2、3）：一次刪除裡每一張的實際狀況，給要分清楚「確定沒刪」和「不知道刪了沒」的呼叫端（例如丟回收桶）。
 *
 * - [check]：每一張刪之前最後一刻的核對（回收桶：原檔沒被換掉、回收桶那份跟原檔逐位元組一樣）。不過的那張不刪，記進 [skipped]。
 *   直接刪的（File.delete、系統文件介面）核對完馬上刪；要送系統確認框的，輪到它、送出前一刻核對
 *   （確認框開著的期間原檔被換掉，App 沒辦法知道，這是剩下的空窗）。
 * - [unknown]：已經送給系統確認、但結果收不到的那幾張（畫面被關掉、結果丟了）。系統確認框可能還開著，
 *   使用者之後按允許照樣會刪：呼叫端絕不能把它們當成「沒刪」去撤回（刪回收桶那份）。
 */
class AzuDeleteWatch(private val check: ((String) -> Boolean)? = null) {
    val unknown: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
    val skipped: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())

    /** 這一張現在可以刪嗎（核對出錯也算不行）；不行就記進 [skipped] */
    fun passes(path: String): Boolean {
        val ok = try {
            check?.invoke(path) ?: true
        } catch (e: Exception) {
            false
        }
        if (!ok) skipped.add(path)
        return ok
    }

    fun markUnknown(paths: Collection<String>) {
        unknown.addAll(paths)
    }
}
