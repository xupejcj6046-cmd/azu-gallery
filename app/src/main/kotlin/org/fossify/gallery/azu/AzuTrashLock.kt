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

    /**
     * azu27 第五輪（Codex 第 3 項）：「抄進回收桶了、原檔還沒刪完」的那幾份。刪原檔可能要等系統刪除確認框，這段時間鎖已經放開；
     * 清空、還原、從回收桶永久刪除、同名照片再丟進來都要跳過這幾份，免得回收桶那份先被清掉、原檔接著又被刪，兩份都沒了。
     * azu27 第六輪（Codex 第 2、3 項，原則 2）：改成記在 [AzuTrashJournal]（檔案）：
     * - 不再因為時間到就解除（原本 30 分鐘就不擋了，系統確認框可能還開著）；App 重開也還在。
     * - 結果收不到的（UNKNOWN）照樣受保護，等 [AzuTrashReconcile] 照實際檔案狀態結算才拿掉。
     */
    fun markPending(entry: AzuTrashJournal.Entry): Boolean = AzuTrashJournal.put(entry)

    /** 結算完：拿掉這一次（[op]）的紀錄；別次丟進來的同名照片不受影響 */
    fun clearPending(op: String) = AzuTrashJournal.remove(op)

    /** 結果收不到：留著保護，標成「結果不明」 */
    fun markUnsure(op: String) = AzuTrashJournal.setState(op, AzuTrashJournal.State.UNKNOWN)

    fun isPending(trashPath: String): Boolean = AzuTrashJournal.protects(trashPath)

    fun pendingCount(): Int = AzuTrashJournal.count()

    /** 這一次（[op]）還擁有回收桶的 [trashPath] 那份嗎（結算時撤回、改紀錄之前要確認，Codex 第 2 項） */
    fun owns(op: String, trashPath: String): Boolean =
        AzuTrashJournal.get(op)?.let { File(it.trash).path == File(trashPath).path } == true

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
