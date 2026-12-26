package org.fossify.gallery.azu

import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * azu27 審查（Codex 第 10 項、Claude 第 5 項）：回收桶的丟入、舊檔改名、還原、補建紀錄、清空、自動清理共用這一把鎖，
 * 一次只做一件，免得互相踩到：
 * - 自動清理查出「31 天前丟進來的 A.jpg」之後，使用者剛好又丟了一張同名的新照片（舊的改名成 A(1).jpg、新的放進 A.jpg），
 *   清理照舊清單刪 A.jpg，刪到的是剛丟進來的新照片。
 * - 補建紀錄碰到丟到一半的半份檔、或還原到一半（紀錄已經改回原處、回收桶那份還沒刪），會多出一筆假的回收桶紀錄。
 * 每張照片各自鎖一次（不是整批一直鎖著），回呼一律在鎖外面叫，免得回呼裡又等這把鎖。
 */
object AzuTrashLock {
    private val lock = ReentrantLock()

    fun <T> withLock(block: () -> T): T = lock.withLock(block)

    /** 這條執行緒現在是不是拿著回收桶的鎖（單元測試用：證明要讀整個檔的事是在鎖外面做的） */
    fun heldByCurrentThread(): Boolean = lock.isHeldByCurrentThread

    /**
     * azu27 第五輪（Codex 第 3 項）：「抄進回收桶了、原檔還沒刪完」的那幾份。刪原檔可能要等系統刪除確認框，這段時間鎖已經放開；
     * 清空、還原、從回收桶永久刪除、同名照片再丟進來都要跳過這幾份，免得回收桶那份先被清掉、原檔接著又被刪，兩份都沒了。
     * azu27 第六輪（Codex 第 2、3 項，原則 2）：改成記在 [AzuTrashJournal]（檔案）：
     * - 不再因為時間到就解除（原本 30 分鐘就不擋了，系統確認框可能還開著）；App 重開也還在。
     * - 結果收不到的（UNKNOWN）照樣受保護，等 [AzuTrashReconcile] 照實際檔案狀態結算才拿掉。
     */
    fun markPending(entry: AzuTrashJournal.Entry): Boolean {
        // 先登記「這個行程的流程還在跑」再寫紀錄：紀錄一出現，結算就可能看到它，那時它一定已經在名單上
        flying.add(entry.op)
        if (AzuTrashJournal.put(entry)) return true
        flying.remove(entry.op)
        return false
    }

    /**
     * azu27 第七輪（原則 1）：這個行程裡「丟回收桶的流程還在跑」的那幾筆（剛抄好、在等刪原檔、在排隊等系統確認、等結果回來）。
     * [AzuTrashReconcile] 不碰它們（流程自己會結算）；流程結束——不管是結算完、結果不明還是中途出錯——就從這裡拿掉，
     * 留下來的紀錄才交給 [AzuTrashReconcile]。只在記憶體：App 被砍掉再開，上一個行程的流程一定已經不在了。
     */
    private val flying: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    fun isFlying(op: String): Boolean = op in flying

    /** 單元測試用：像 App 重開（上一個行程的流程都不在了） */
    fun resetForTest() {
        flying.clear()
    }

    /** 這幾筆的流程結束了（紀錄還在的就交給 [AzuTrashReconcile]）。流程中途出錯也要叫，不然那幾筆永遠沒人結算 */
    fun flowEnded(ops: Collection<String>) {
        flying.removeAll(ops.toSet())
    }

    /** 結算完：拿掉這一次（[op]）的紀錄；別次丟進來的同名照片不受影響 */
    fun clearPending(op: String) {
        AzuTrashJournal.remove(op)
        flying.remove(op)
        // azu27 第八輪（Claude 小 7）：這一次驗過的回收桶副本（AzuTrashWorld.verified）也不用記著了。
        // 結算完、撤回、重開後的結算都從這裡結案，所以放在這裡
        AzuTrashWorld.verified.forget(op)
    }

    /** 結果收不到：留著保護，標成「結果不明」（之後由 [AzuTrashReconcile] 等那個系統請求確定結束才結算） */
    fun markUnsure(op: String): Boolean {
        val ok = AzuTrashJournal.setState(op, AzuTrashJournal.State.UNKNOWN)
        flying.remove(op)
        return ok
    }

    /** azu27 第七輪：原檔確定不在了，但回收桶那份跟抄進去時記下的雜湊不一樣：留著保護（只開放還原） */
    fun markDamaged(op: String): Boolean {
        val ok = AzuTrashJournal.setState(op, AzuTrashJournal.State.DAMAGED)
        flying.remove(op)
        return ok
    }

    /** 清空、自動清理、永久刪除、同名照片再丟進來都不能碰的（有處理中紀錄指著它；有讀不懂的紀錄時每一份都算） */
    fun isPending(trashPath: String): Boolean = AzuTrashJournal.protects(trashPath)

    /**
     * azu27 第七輪：這一份現在不能還原嗎。處理中的不行（原檔可能還在等刪：還原會把回收桶那份刪掉）；
     * 「回收桶那份對不上」的（[AzuTrashJournal.State.DAMAGED]）例外——原檔已經確定不在了，這是唯一剩下的一份，
     * 要讓使用者拿得出來。有讀不懂的紀錄時全部先不給還原。
     */
    fun blocksRestore(trashPath: String): Boolean {
        if (AzuTrashJournal.brokenCount() > 0) return true
        val e = AzuTrashJournal.entryOf(trashPath) ?: return false
        return e.state != AzuTrashJournal.State.DAMAGED
    }

    /** 還原成功、回收桶那份已經刪掉之後：這個路徑上「對不上」的紀錄可以拿掉了（別的狀態不碰） */
    fun clearDamaged(trashPath: String) {
        val e = AzuTrashJournal.entryOf(trashPath) ?: return
        if (e.state == AzuTrashJournal.State.DAMAGED) clearPending(e.op)
    }

    /** 受保護的有幾份；讀不懂的紀錄也算（不知道它保護哪一份：清空回收桶不能說「全部清掉了」） */
    fun pendingCount(): Int = AzuTrashJournal.count() + AzuTrashJournal.brokenCount()

    /** 這一次（[op]）還擁有回收桶的 [trashPath] 那份嗎（結算時撤回、改紀錄之前要確認，Codex 第 2 項） */
    fun owns(op: String, trashPath: String): Boolean =
        AzuTrashJournal.get(op)?.let { AzuTrashJournal.keyOf(it.trash) == AzuTrashJournal.keyOf(trashPath) } == true

    /**
     * 自動清理刪檔前（鎖裡面）重新核對：這個回收桶路徑「現在」那一筆的刪除時間還是過期的嗎？
     * [currentDeletedTs] 是現在資料庫裡的值（沒有那一筆給 null）。被換成同名的新照片、已經還原、已經刪掉的，都不刪。
     */
    fun stillExpired(currentDeletedTs: Long?, listedDeletedTs: Long, threshold: Long): Boolean =
        currentDeletedTs != null && currentDeletedTs != 0L && currentDeletedTs == listedDeletedTs && currentDeletedTs < threshold

    /**
     * Claude 第 2 項：丟進回收桶的照片，App 日期表原路徑那筆什麼時候可以清——原檔確定不在了才清
     * （回收桶裡的路徑不管；系統刪除確認框按取消、刪除失敗的，原檔還在，不清）。
     */
    fun shouldForgetAppDate(path: String, binPath: String, exists: (String) -> Boolean = { File(it).exists() }): Boolean =
        !path.startsWith(binPath) && !exists(path)

    /** [makeRoom] 的結果：位置本來就空著／舊檔改名到 [Moved.to] 了／舊檔移不開、還在處理中（這一張不能放進來） */
    sealed class Room {
        object Free : Room()
        class Moved(val to: File) : Room()
        object Blocked : Room()

        /** 同一路徑上一份還在處理中（等刪原檔、或結果不明） */
        object Busy : Room()
    }

    /**
     * azu27 審查（Codex 第 9 項）：要把照片放進回收桶的 [trashFile] 這個位置之前，先確定那裡空著：
     * 有同一路徑的舊檔就改名成 [alternative] 給的名字（例如「名稱(1).jpg」）留著；改名失敗（檔名太長…）、
     * 新名字已經有檔、那裡是資料夾，都回傳 [Room.Blocked]，呼叫的地方就不放這一張（絕不蓋掉舊檔）。
     */
    fun makeRoom(
        trashFile: File,
        alternative: (File) -> File,
        rename: (File, File) -> Boolean = { a, b -> a.renameTo(b) },
        pending: (File) -> Boolean = { isPending(it.path) },
    ): Room {
        // azu27 第六輪（Codex 第 2 項）：同一路徑上一份還在處理中（原檔還在等刪）：不能把它改名移走
        // （保護跟著舊路徑、改了名就沒人保護，清空回收桶會刪到它）。這一張這次不放進來
        if (pending(trashFile)) return Room.Busy
        if (!trashFile.exists()) return Room.Free
        if (trashFile.isDirectory) return Room.Blocked
        val renamed = try {
            alternative(trashFile)
        } catch (e: Exception) {
            return Room.Blocked
        }
        if (renamed.exists()) return Room.Blocked
        val ok = try {
            rename(trashFile, renamed)
        } catch (e: Exception) {
            false
        }
        return if (ok && !trashFile.exists() && renamed.isFile) Room.Moved(renamed) else Room.Blocked
    }
}
