package org.fossify.gallery.azu

import java.util.concurrent.atomic.AtomicLong

/**
 * azu27 第五輪（Codex 第 1、3、5 項，Claude 第 1 項）：丟進回收桶的逐張結果和結算規則（純邏輯，單元測試直接跑）。
 *
 * 原本「抄進回收桶」只回報整批成不成功：有一張被擋下（查不到拍攝時間、同名舊檔移不開）整批就算失敗，
 * 抄好的那幾張原檔也不刪（相簿、回收桶各一份）；「整理照片」自己用「回收桶裡有一份一樣大的」猜哪些抄好了，
 * 回收桶裡剛好有一張同名、同大小的舊檔時，會把這次根本沒抄的新照片刪掉。
 * 改成：抄的那一步逐張回報「這次真的抄好、驗證過」的清單（[Copied]），5 個入口都只照這份清單刪原檔，
 * 刪之前、刪之後各核對一次（[readyToDelete]、[after]）。
 */
object AzuTrashBatch {
    /**
     * 這次真的抄進回收桶、驗證過的一張：[source] 原檔，[trash] 回收桶那份，
     * [size]／[modified] 抄的時候原檔的大小和修改時間（刪之前核對原檔還是不是這一份），[op] 這次的操作編號（記拍攝時間用）
     */
    data class Copied(val source: String, val trash: String, val size: Long, val modified: Long, val op: String)

    /** 抄的結果：[copied] 抄好的；沒抄的照原因分：[unknownTaken] 查不到拍攝時間、[keepFailed] 同名舊檔移不開、[failed] 抄失敗 */
    class Result(val copied: List<Copied>, val unknownTaken: Int, val keepFailed: Int, val failed: Int)

    /** 一個檔現在的大小和修改時間 */
    data class Stat(val size: Long, val modified: Long)

    private val counter = AtomicLong()

    /** 每一張每一次丟都不一樣的編號（之後清拍攝時間紀錄時比對，免得清到同一路徑後來又丟進來的另一張） */
    fun newOp(now: Long = System.currentTimeMillis()): String = "$now-${counter.incrementAndGet()}"

    /**
     * 刪原檔之前（Codex 第 3 項）：原檔還是抄的那一份（大小、修改時間都沒變），回收桶那份還在、一樣大，才可以刪。
     * 抄完之後原檔被別的程式換掉、回收桶那份不見了，都不刪。
     */
    fun readyToDelete(c: Copied, sourceNow: Stat?, trashNow: Stat?): Boolean =
        sourceNow != null && sourceNow.size == c.size && sourceNow.modified == c.modified &&
            trashNow != null && trashNow.size == c.size

    enum class After {
        /** 原檔不在了：真的丟進去了 */
        GONE,

        /** 原檔還在、回收桶那份是多出來的一模一樣的副本（或已經不見了）：撤回——回收桶那份刪掉、紀錄改回原處 */
        UNDO,

        /** 原檔還在，但跟回收桶那份不一樣（中途被別的程式改過）或比不出來：兩份都留著，不會少任何一份 */
        KEEP_BOTH,
    }

    /**
     * 刪完原檔之後，每一張怎麼結算。[sourceExists] 原檔現在在不在；[trashExists] 回收桶那份在不在；
     * [sameBytes] 兩份內容是不是一模一樣（要的時候才比，比不出來回傳 false）。
     * 撤回會刪掉回收桶那份，所以要「原檔確定還在，而且是同一份內容」才撤回；只要有一點不確定就兩份都留著。
     */
    fun after(c: Copied, sourceExists: Boolean, sourceNow: Stat?, trashExists: Boolean, sameBytes: () -> Boolean): After = when {
        !sourceExists -> After.GONE
        !trashExists -> After.UNDO
        sourceNow != null && sourceNow.size == c.size && sourceNow.modified == c.modified && sameBytes() -> After.UNDO
        else -> After.KEEP_BOTH
    }

    /**
     * 刪原檔之前逐張核對，回傳可以刪的。只會是這次抄好、驗證過的那些（[Result.copied]）：
     * 被擋下、沒抄的照片永遠不在裡面（Codex 第 1 項：回收桶裡剛好有同名、同大小的舊檔也一樣）。
     */
    fun toDelete(result: Result, sourceStat: (String) -> Stat?, trashStat: (String) -> Stat?): List<Copied> =
        result.copied.filter { readyToDelete(it, sourceStat(it.source), trashStat(it.trash)) }

    /**
     * 刪完原檔之後逐張結算，回傳原檔確定不在了的原檔路徑。每一張都在 [inLock]（回收桶的鎖）裡看、撤回、解除「處理中」：
     * [look] 算出這張怎麼結算（出錯當成兩份都留著）；結果是 [After.UNDO] 才叫 [undo]；[done] 不管結果、出不出錯都叫。
     */
    fun settle(
        copied: List<Copied>,
        inLock: (() -> After) -> After,
        look: (Copied) -> After,
        undo: (Copied) -> Unit,
        done: (Copied) -> Unit,
    ): List<String> {
        val gone = ArrayList<String>()
        copied.forEach { c ->
            val a = inLock {
                val r = try {
                    look(c)
                } catch (e: Exception) {
                    After.KEEP_BOTH
                }
                try {
                    if (r == After.UNDO) undo(c)
                } catch (ignored: Exception) {
                } finally {
                    done(c)
                }
                r
            }
            if (a == After.GONE) gone.add(c.source)
        }
        return gone
    }

    /** 結算完的數字：沒丟進去的照原因分，[notDeleted] 抄好了但原檔沒刪掉（按了取消、系統不讓刪、中途被改過） */
    data class Summary(val gone: Int, val unknownTaken: Int, val keepFailed: Int, val failed: Int, val notDeleted: Int) {
        val kept get() = unknownTaken + keepFailed + failed + notDeleted
    }

    fun summary(result: Result, gone: Int): Summary =
        Summary(gone, result.unknownTaken, result.keepFailed, result.failed, (result.copied.size - gone).coerceAtLeast(0))
}
