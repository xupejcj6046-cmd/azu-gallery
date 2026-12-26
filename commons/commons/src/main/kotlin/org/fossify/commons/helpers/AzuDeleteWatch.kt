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
 *
 * azu27 第七輪（原則 3；Codex 第 3、4 項，Claude 建議 4）：
 * - [glance]：整批都核對完、送系統確認之前的最後一眼（很快的檢查：大小、修改時間）。一批很多大檔的時候，
 *   第一張核對完（整份算雜湊）到真的送出可能隔了好幾分鐘；送出前每一張再看一眼，變了的不送。
 * - 核對通過就馬上刪（[deleteIfPasses]）：核對和刪除中間不會被「這次刪除作廢」（[close]）插進來。
 * - [close]：這次刪除作廢。等授權等太久、呼叫端已經不等了的時候叫：之後不管哪一條路回來（授權框很久以後才按），
 *   都不會再刪——工作已經回報完，原檔不能事後才被刪掉。已經送給系統的確認框 App 收不回來（那是 [unknown]）。
 * - [directTried]：呼叫端剛剛已經核對過、試過直接刪，刪不掉（或那個位置本來就不能直接刪）。deleteFileBg 不用再整份核對一次、
 *   再試一次，直接走要授權的那幾條路（每一條真的刪之前都會核對）。
 */
class AzuDeleteWatch(
    private val check: ((String) -> Boolean)? = null,
    private val beforeRequest: ((requestId: Int, paths: List<String>) -> Collection<String>)? = null,
    private val afterRequest: ((requestId: Int, over: Boolean) -> Unit)? = null,
    private val glance: ((String) -> Boolean)? = null,
    val directTried: Boolean = false,
) {
    private val gate = java.util.concurrent.locks.ReentrantLock()
    private val quiet = gate.newCondition()
    private var closed = false
    private var deleting = 0

    /** 這次刪除是不是已經作廢了（見 [close]） */
    val isClosed: Boolean
        get() {
            gate.lock()
            try {
                return closed
            } finally {
                gate.unlock()
            }
        }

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

    /**
     * azu27 第八輪（Claude 小 4）：送系統確認前的核對要重做了（畫面被切走、讓位之後回來）：這幾張上一輪記的「跳過」先拿掉，
     * 照這一輪的結果重記。原本上一輪沒過、這一輪過了也送出去的那一張還留在 [skipped] 裡，之後要補刪時會被略過、整批顯示成失敗。
     */
    fun retrying(paths: Collection<String>) {
        skipped.removeAll(paths.toSet())
    }

    /** 這一張現在可以刪嗎（核對出錯、這次刪除已經作廢也算不行）；不行就記進 [skipped] */
    fun passes(path: String): Boolean {
        val ok = !isClosed && try {
            check?.invoke(path) ?: true
        } catch (e: Exception) {
            false
        }
        if (!ok) skipped.add(path)
        return ok
    }

    /** 送出前的最後一眼（見類別說明的 [glance]）；不行就記進 [skipped]。沒給 [glance] 的呼叫端照舊（只看 [passes]） */
    fun glances(path: String): Boolean {
        val ok = !isClosed && try {
            glance?.invoke(path) ?: true
        } catch (e: Exception) {
            false
        }
        if (!ok) skipped.add(path)
        return ok
    }

    /**
     * 核對通過就馬上刪。[delete] 要是「馬上做完」的刪除（File.delete、系統文件介面的刪除），不能在裡面等使用者按東西。
     * 回傳 [refused] = 沒刪（核對不過，或這次刪除已經作廢）；否則是 [delete] 的結果。
     * 核對的期間被作廢的（核對大檔要算很久）也不刪：算完再看一次。
     */
    fun <T> deleteIfPasses(path: String, refused: T, delete: () -> T): T {
        gate.lock()
        try {
            if (closed) {
                skipped.add(path)
                return refused
            }
            deleting++
        } finally {
            gate.unlock()
        }
        try {
            if (!passes(path)) return refused
            if (isClosed) {
                skipped.add(path)
                return refused
            }
            return delete()
        } finally {
            gate.lock()
            try {
                deleting--
                quiet.signalAll()
            } finally {
                gate.unlock()
            }
        }
    }

    /**
     * 這次刪除作廢：之後 [passes]、[glances]、[deleteIfPasses] 一律不過。
     * 正好核對過、刪除動作已經開始的那一下，等它做完才回來（最多等 [waitMs]），呼叫端接著看原檔還在不在才是真的結果。
     * 回傳 false = 等不到（那一下刪除卡住了，或還在算雜湊——算完也不會刪）。
     */
    fun close(waitMs: Long): Boolean {
        gate.lock()
        try {
            closed = true
            var left = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(maxOf(0L, waitMs))
            while (deleting > 0 && left > 0L) left = quiet.awaitNanos(left)
            return deleting == 0
        } finally {
            gate.unlock()
        }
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

    companion object {
        /**
         * 授權回來之後（可能過了很久）、或任何「現在就要刪」的地方：有 [watch] 就核對通過才刪（[deleteIfPasses]），沒有就直接刪。
         * 回傳有沒有刪掉。
         */
        fun guarded(watch: AzuDeleteWatch?, path: String, delete: () -> Boolean): Boolean =
            if (watch == null) delete() else watch.deleteIfPasses(path, false, delete)
    }
}

/**
 * azu27 第七輪（原則 3；Codex 第 4 項，Claude 建議 4）：送系統刪除確認之前，決定真的要送哪幾張。
 * 輪到這個要求時在背景做；讓位（畫面不在前面）之後回來會整個重做，不拿上一次的結果送。
 *
 * 1. [ids]：媒體庫裡的編號——只接受路徑完全一樣、而且只有一筆的（見 queryExactMediaStoreIds）。查不到的不核對也不送。
 * 2. [verify]：每一張重新核對（原檔、另一份的內容雜湊都等於抄的時候記下的）。
 * 3. [glance]：全部核對完、送出前每一張再很快看一眼（大小、修改時間）。
 * 4. [ids] 再查一次（azu27 第八輪，Codex 第 2 項）：編號是核對之前查的，一批很多大檔時核對可能花好幾分鐘——這段時間照片被別的 App
 *    搬走、原本的位置又放了一份內容一樣的，路徑和雜湊都對得上，可是一開始查到的編號已經是搬走的那一張的。
 *    送出前整批再查一次（一次查完，不是一張查一次），還是唯一的一筆、而且跟第一次同一個編號才送。
 * 回傳要送的（項目 → 媒體庫編號），順序照 [items]。任何一步出錯的那一張不送（原檔留著）。
 */
object AzuDeletePlan {
    fun <T> plan(
        items: List<T>,
        pathOf: (T) -> String,
        ids: (List<String>) -> Map<String, Long>,
        verify: (T) -> Boolean,
        glance: (T) -> Boolean,
    ): List<Pair<T, Long>> {
        if (items.isEmpty()) return emptyList()
        val found = try {
            ids(items.map(pathOf))
        } catch (e: Exception) {
            emptyMap()
        }
        fun safely(check: () -> Boolean): Boolean = try {
            check()
        } catch (e: Exception) {
            false
        }
        val verified = items.filter { item -> found[pathOf(item)] != null && safely { verify(item) } }
        val glanced = verified.filter { item -> safely { glance(item) } }
        if (glanced.isEmpty()) return emptyList()
        val again = try {
            ids(glanced.map(pathOf))
        } catch (e: Exception) {
            emptyMap()
        }
        return glanced.mapNotNull { item ->
            val id = found[pathOf(item)]
            if (id != null && again[pathOf(item)] == id) item to id else null
        }
    }
}
