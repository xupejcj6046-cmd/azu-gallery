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

    /**
     * 抄的結果：[copied] 抄好的；沒抄的照原因分：[unknownTaken] 查不到拍攝時間、[keepFailed] 同名舊檔移不開、[failed] 抄失敗、
     * [busy] 回收桶裡同一路徑上一份還在處理中（azu27 第六輪 Codex 第 2 項）
     */
    class Result(val copied: List<Copied>, val unknownTaken: Int, val keepFailed: Int, val failed: Int, val busy: Int = 0)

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

        /**
         * azu27 第六輪（原則 2）：系統刪除確認送出去了、結果收不到，原檔現在還在：系統確認框可能還開著，使用者之後按允許照樣會刪。
         * 兩份都留，回收桶那份繼續受保護（不撤回、不解除處理中），之後照實際檔案狀態結算（[AzuTrashReconcile]）。
         */
        UNSURE,
    }

    /**
     * 刪完原檔之後，每一張怎麼結算。[sourceExists] 原檔現在在不在；[trashExists] 回收桶那份在不在；
     * [sameBytes] 兩份內容是不是一模一樣（要的時候才比，比不出來回傳 false）。
     * 撤回會刪掉回收桶那份，所以要「原檔確定還在，而且是同一份內容」才撤回；只要有一點不確定就兩份都留著。
     */
    fun after(c: Copied, sourceExists: Boolean, sourceNow: Stat?, trashExists: Boolean, sameBytes: () -> Boolean): After =
        after(c, sourceExists, sourceNow, trashExists, unknown = false, sameBytes = sameBytes)

    /**
     * [unknown]：這一張的系統刪除確認結果收不到（azu27 第六輪 原則 2）。原檔不在了＝真的丟進去了；
     * 原檔還在＝[After.UNSURE]（絕不撤回：回收桶那份刪了之後系統還可能刪原檔）。
     * 回收桶那份已經不見了的話，撤回只是把紀錄改回原處（不刪任何檔），照舊 [After.UNDO]。
     */
    fun after(c: Copied, sourceExists: Boolean, sourceNow: Stat?, trashExists: Boolean, unknown: Boolean, sameBytes: () -> Boolean): After = when {
        !sourceExists -> After.GONE
        !trashExists -> After.UNDO
        unknown -> After.UNSURE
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
        unsure: (Copied) -> Unit = {},
        outcome: ((Copied, After) -> Unit)? = null,
    ): List<String> {
        val gone = ArrayList<String>()
        copied.forEach { c ->
            val a = inLock {
                val r = try {
                    look(c)
                } catch (e: Exception) {
                    After.KEEP_BOTH
                }
                var result = r
                try {
                    if (r == After.UNDO) undo(c)
                } catch (ignored: Exception) {
                    // 撤回出錯（回收桶那份刪不掉…）：兩份都還在（Codex 第 16 項：提示要說兩份都留著）
                    result = After.KEEP_BOTH
                } finally {
                    // 結果不明的繼續受保護（不解除處理中），其他的都解除
                    if (r == After.UNSURE) unsure(c) else done(c)
                }
                result
            }
            outcome?.invoke(c, a)
            if (a == After.GONE) gone.add(c.source)
        }
        return gone
    }

    /**
     * azu27 第六輪（原則 3；Codex 第 4 項）：刪這一張原檔之前最後一刻的核對（[org.fossify.commons.helpers.AzuDeleteWatch] 用）：
     * 原檔還是抄的那一份（大小、修改時間）、回收桶那份還在而且還歸這一次管（[AzuTrashLock.owns]）、兩份逐位元組一樣，
     * 而且比完之後原檔的大小、修改時間還是沒變（比的時候被換掉也抓得到）。
     */
    fun stillSameBeforeDelete(c: Copied, sourceStat: (String) -> Stat?, trashStat: (String) -> Stat?, sameBytes: (Copied) -> Boolean): Boolean {
        val before = sourceStat(c.source)
        return readyToDelete(c, before, trashStat(c.trash)) && AzuTrashLock.owns(c.op, c.trash) && sameBytes(c) && sourceStat(c.source) == before
    }

    /**
     * azu27 第六輪（原則 2；Codex 第 1、2 項，Claude 必修 1）：刪完（或系統確認有結果、結果收不到）之後的結算，azuTrashPaths 跟單元測試跑同一個。
     * - 回收桶那份已經不歸這一次管：兩份都留，不撤回、不改紀錄（Codex 第 2 項）。
     * - [unknown] 裡的（系統確認結果收不到）原檔還在：[After.UNSURE]，回收桶那份繼續受保護、標成結果不明，之後由 [AzuTrashReconcile] 結算。
     * - 其他照 [after]：撤回只在「系統確實沒刪、兩份一模一樣」的時候。
     * 回傳（原檔確定不在了的原檔路徑, 每一張的結果）。
     */
    fun settleAfterDelete(
        copied: List<Copied>,
        unknown: Set<String>,
        inLock: (() -> After) -> After,
        sourceExists: (String) -> Boolean,
        sourceStat: (String) -> Stat?,
        trashExists: (String) -> Boolean,
        sameBytes: (Copied) -> Boolean,
        undo: (Copied) -> Unit,
    ): Pair<List<String>, List<After>> {
        val outcomes = ArrayList<After>()
        val gone = settle(
            copied,
            inLock,
            look = { c ->
                if (!AzuTrashLock.owns(c.op, c.trash)) {
                    After.KEEP_BOTH
                } else {
                    after(c, sourceExists(c.source), sourceStat(c.source), trashExists(c.trash), unknown = c.source in unknown) { sameBytes(c) }
                }
            },
            undo = undo,
            done = { AzuTrashLock.clearPending(it.op) },
            unsure = { AzuTrashLock.markUnsure(it.op) },
            outcome = { _, a -> outcomes.add(a) },
        )
        return gone to outcomes
    }

    /**
     * 結算完的數字：沒丟進去的照原因分，[notDeleted] 抄好了但原檔沒刪掉（＝[undone]＋[bothKept]＋[unsure]）。
     * azu27 第六輪（Codex 第 16 項、Claude 小問題 5）：分開講——
     * [undone] 原檔沒刪、回收桶那份撤回了（只剩原處那張）；[bothKept] 兩份都留著（原檔中途被改過、比不出來、撤回失敗）；
     * [unsure] 系統刪除確認結果收不到，兩份都先留著（之後照實際狀態結算）；[busy] 同名照片還在處理中。
     */
    data class Summary(
        val gone: Int,
        val unknownTaken: Int,
        val keepFailed: Int,
        val failed: Int,
        val notDeleted: Int,
        val bothKept: Int = 0,
        val unsure: Int = 0,
        val busy: Int = 0,
    ) {
        val kept get() = unknownTaken + keepFailed + failed + notDeleted + busy
        val undone get() = (notDeleted - bothKept - unsure).coerceAtLeast(0)
    }

    fun summary(result: Result, gone: Int): Summary =
        Summary(gone, result.unknownTaken, result.keepFailed, result.failed, (result.copied.size - gone).coerceAtLeast(0), busy = result.busy)

    /** 照每一張的結算結果算（[outcomes] 是 [settle] 的 outcome 收集到的） */
    fun summary(result: Result, outcomes: Collection<After>): Summary {
        val gone = outcomes.count { it == After.GONE }
        return Summary(
            gone, result.unknownTaken, result.keepFailed, result.failed, (result.copied.size - gone).coerceAtLeast(0),
            bothKept = outcomes.count { it == After.KEEP_BOTH },
            unsure = outcomes.count { it == After.UNSURE },
            busy = result.busy,
        )
    }
}
