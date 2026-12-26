package org.fossify.commons.helpers

import java.util.Collections

/**
 * azu27 第六輪（原則 2、3）：一次刪除裡每一張的實際狀況，給要分清楚「確定沒刪」和「不知道刪了沒」的呼叫端（例如丟回收桶）。
 *
 * - [check]：每一張刪之前最後一刻的核對（回收桶：原檔沒被換掉、回收桶那份跟抄進去時記下的雜湊一樣）。不過的那張不刪，記進 [skipped]。
 *   直接刪的（File.delete、系統文件介面）核對完馬上刪；要送系統確認框的，輪到它、送出前一刻核對
 *   （確認框開著的期間原檔被換掉，App 沒辦法知道，這是剩下的空窗）。
 * - [unknown]：已經送給系統確認、但結果收不到的那幾張（畫面被關掉、結果丟了、等太久）。系統確認框可能還開著，
 *   使用者之後按允許照樣會刪：呼叫端絕不能把它們當成「沒刪」去撤回（刪回收桶那份）。
 *
 * azu27 第七輪（原則 1、2）：系統請求有自己的編號，呼叫端可以照編號記著「哪一個系統請求管哪幾張」：
 * - [beforeRequest]：送系統確認之前（背景執行緒）叫，帶這個請求的編號和核對過、準備送的那幾張；回傳真的可以送的
 *   （回收桶：處理中紀錄確實寫上這個編號的才送，寫不進去的那張不送、算跳過）。出錯就一張都不送。
 * - [afterRequest]：那個系統請求有結果了。over = 這個請求確定結束了（系統回了允許或取消、或根本沒送出去）；
 *   false = 送出去了但結果收不到，系統畫面可能還開著（之後晚到的結果照編號通知，見 [AzuSystemAsk.onLate]）。
 */
class AzuDeleteWatch(
    private val check: ((String) -> Boolean)? = null,
    private val beforeRequest: ((requestId: Int, paths: List<String>) -> Collection<String>)? = null,
    private val afterRequest: ((requestId: Int, over: Boolean) -> Unit)? = null,
) {
    val unknown: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
    val skipped: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())

    /**
     * 系統確認回了「允許」的那幾張（系統說它刪了）。呼叫端看不到原檔的時候拿來當證據用：
     * 只允許部分相片、沒有完整讀取權的時候，「看不到」本身不能當成「不在了」。
     */
    val allowed: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())

    /**
     * 這個 App 自己直接刪掉、刪除動作回報成功的那幾張（File.delete() 回 true）。跟 [allowed] 一樣是「原檔不在了」的證據：
     * 沒有完整讀取權的時候，刪完「看不到」本身不能當成「不在了」，但自己刪成功的可以。
     */
    val deleted: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())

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

    /** 編號 [requestId] 的系統請求準備送這幾張：回傳真的可以送的；不能送的記進 [skipped] */
    fun requesting(requestId: Int, paths: List<String>): List<String> {
        val allowed: Collection<String> = try {
            beforeRequest?.invoke(requestId, paths) ?: paths
        } catch (e: Exception) {
            emptyList()
        }
        val ok = paths.filter { it in allowed }
        paths.forEach { if (it !in allowed) skipped.add(it) }
        return ok
    }

    /** 編號 [requestId] 的系統請求有結果了（見類別說明的 [afterRequest]）。這裡出錯不能影響結算 */
    fun requestDone(requestId: Int, over: Boolean) {
        try {
            afterRequest?.invoke(requestId, over)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun markUnknown(paths: Collection<String>) {
        unknown.addAll(paths)
    }

    fun markAllowed(paths: Collection<String>) {
        allowed.addAll(paths)
    }

    fun markDeleted(path: String) {
        deleted.add(path)
    }
}
