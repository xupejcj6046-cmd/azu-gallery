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
     * azu27 第五輪（Codex 第 3 項）：「抄進回收桶了、原檔還沒刪完」的那幾份（回收桶裡的路徑 → 標記的時間）。
     * 刪原檔可能要等系統刪除確認框，這段時間鎖已經放開；清空、還原、從回收桶永久刪除都要跳過這幾份，
     * 免得回收桶那份先被清掉、原檔接著又被刪，兩份都沒了。結算完（[clearPending]）就拿掉。
     * 只記在記憶體：App 中途被關掉的話原檔沒刪、回收桶多一份，照片不會少。
     * 保險：超過 [PENDING_MAX_MS] 還沒結算（等的回呼丟了）就不再擋，免得那幾張永遠救不回來。
     */
    private val pending = HashMap<String, Long>()
    const val PENDING_MAX_MS = 30 * 60 * 1000L

    private fun keyOf(path: String) = File(path).path

    fun markPending(trashPath: String, now: Long = System.currentTimeMillis()) {
        synchronized(pending) { pending[keyOf(trashPath)] = now }
    }

    fun clearPending(trashPath: String) {
        synchronized(pending) { pending.remove(keyOf(trashPath)) }
    }

    fun isPending(trashPath: String, now: Long = System.currentTimeMillis()): Boolean = synchronized(pending) {
        val at = pending[keyOf(trashPath)] ?: return false
        if (now - at > PENDING_MAX_MS) {
            pending.remove(keyOf(trashPath))
            false
        } else true
    }

    fun pendingCount(now: Long = System.currentTimeMillis()): Int = synchronized(pending) {
        pending.entries.removeAll { now - it.value > PENDING_MAX_MS }
        pending.size
    }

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

    /** [makeRoom] 的結果：位置本來就空著／舊檔改名到 [Moved.to] 了／舊檔移不開（這一張不能放進來） */
    sealed class Room {
        object Free : Room()
        class Moved(val to: File) : Room()
        object Blocked : Room()
    }

    /**
     * azu27 審查（Codex 第 9 項）：要把照片放進回收桶的 [trashFile] 這個位置之前，先確定那裡空著：
     * 有同一路徑的舊檔就改名成 [alternative] 給的名字（例如「名稱(1).jpg」）留著；改名失敗（檔名太長…）、
     * 新名字已經有檔、那裡是資料夾，都回傳 [Room.Blocked]，呼叫的地方就不放這一張（絕不蓋掉舊檔）。
     */
    fun makeRoom(trashFile: File, alternative: (File) -> File, rename: (File, File) -> Boolean = { a, b -> a.renameTo(b) }): Room {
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
