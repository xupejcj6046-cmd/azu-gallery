package org.fossify.gallery.azu

import java.util.UUID

/**
 * azu27 第五輪（Codex 第 1、3、5 項，Claude 第 1 項）：丟進回收桶的逐張結果和結算規則（純邏輯，單元測試直接跑）。
 *
 * 原本「抄進回收桶」只回報整批成不成功：有一張被擋下（查不到拍攝時間、同名舊檔移不開）整批就算失敗，
 * 抄好的那幾張原檔也不刪（相簿、回收桶各一份）；「整理照片」自己用「回收桶裡有一份一樣大的」猜哪些抄好了，
 * 回收桶裡剛好有一張同名、同大小的舊檔時，會把這次根本沒抄的新照片刪掉。
 * 改成：抄的那一步逐張回報「這次真的抄好、驗證過」的清單（[Copied]），5 個入口都只照這份清單刪原檔，
 * 刪之前、刪之後各核對一次（[readyToDelete]、[after]）。
 *
 * azu27 第七輪（原則 1、3、7；Codex 第 21、22、23 項，Claude 建議 1、5）：
 * - 抄的時候邊抄邊算內容雜湊、記下來（[Copied.sha]），之後都拿現在的檔算雜湊跟它比，不再兩份整份讀出來逐位元組比。
 * - 原檔在不在分三種（[Presence]）：確定在、確定不在、看不出來（記憶卡拔了、沒有完整的讀取權…）。看不出來的不結算。
 * - 系統刪除確認送出去了、結果收不到的，不管原檔現在看起來在不在，一律等那個請求確定結束才結算（[After.UNSURE]）。
 * - 原檔確定不在了，還要回收桶那份的雜湊跟記下的一樣才算丟進去了；不一樣是 [After.DAMAGED]（繼續保護，告訴使用者）。
 */
object AzuTrashBatch {
    /**
     * 這次真的抄進回收桶、驗證過的一張：[source] 原檔，[trash] 回收桶那份，
     * [size]／[modified] 抄的時候原檔的大小和修改時間（刪之前核對原檔還是不是這一份），[op] 這次的操作編號（記拍攝時間用），
     * [sha] 抄的時候算的內容雜湊（回收桶那份讀回來也是這個值才算抄好）
     */
    data class Copied(val source: String, val trash: String, val size: Long, val modified: Long, val op: String, val sha: String)

    /** 原檔現在在不在：確定在、確定不在、看不出來（儲存裝置沒掛著、沒有完整的讀取權、查的時候出錯） */
    enum class Presence { PRESENT, ABSENT, UNKNOWN }

    /**
     * 抄的結果：[copied] 抄好的；沒抄的照原因分：[unknownTaken] 查不到拍攝時間、[keepFailed] 同名舊檔移不開、[failed] 抄失敗、
     * [busy] 回收桶裡同一路徑上一份還在處理中（azu27 第六輪 Codex 第 2 項）
     */
    class Result(val copied: List<Copied>, val unknownTaken: Int, val keepFailed: Int, val failed: Int, val busy: Int = 0)

    /** 一個檔現在的大小和修改時間 */
    data class Stat(val size: Long, val modified: Long)

    /**
     * 每一張每一次丟都不一樣的編號（之後清拍攝時間紀錄時比對，免得清到同一路徑後來又丟進來的另一張）。
     * azu27 第七輪（Codex 第 23 項）：改用 UUID——原本是「時間＋這個行程裡的流水號」，App 重開後同一毫秒可能撞號，
     * 紀錄檔會互相蓋掉。
     */
    fun newOp(): String = UUID.randomUUID().toString()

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

        /**
         * azu27 第七輪（原則 1）：原檔確定不在了，但回收桶那份跟抄進去時記下的雜湊不一樣（或讀不出來）。
         * 這是唯一剩下的一份：繼續受保護（清空、自動清理、永久刪除都不碰），只開放還原，並告訴使用者。
         */
        DAMAGED,
    }

    /**
     * 刪完原檔（或系統確認有結果、結果收不到）之後，每一張怎麼結算。
     * [source] 原檔現在在不在（三種）；[sourceNow] 原檔現在的大小和修改時間；[trashExists] 回收桶那份在不在；
     * [unknown] 這一張的系統刪除確認真的送出去了、結果收不到；
     * [sourceSha]／[trashSha] 原檔、回收桶那份現在的內容雜湊（要的時候才算，算不出來回傳 null）。
     *
     * - 回收桶那份已經不見了：沒有要保護的東西。原檔確定在＝撤回只是把紀錄改回原處（不刪任何檔）；確定不在＝照原檔不在算。
     * - 結果收不到、原檔看不出在不在：[After.UNSURE]（絕不撤回：回收桶那份刪了之後系統還可能刪原檔；
     *   也不因為原檔「現在看不到」就當成丟進去了，Codex 第 22 項）。
     * - 原檔確定不在：回收桶那份的雜湊跟記下的一樣才是 [After.GONE]，不然 [After.DAMAGED]。
     * - 原檔確定在：大小、修改時間沒變，而且原檔和回收桶那份的雜湊都跟記下的一樣（＝回收桶那份是多出來的一模一樣的副本）才 [After.UNDO]；
     *   只要有一點不確定就兩份都留著（[After.KEEP_BOTH]）。
     */
    fun after(
        c: Copied,
        source: Presence,
        sourceNow: Stat?,
        trashExists: Boolean,
        unknown: Boolean,
        sourceSha: () -> String?,
        trashSha: () -> String?,
    ): After = when {
        !trashExists -> when (source) {
            Presence.PRESENT -> After.UNDO
            Presence.ABSENT -> After.GONE
            Presence.UNKNOWN -> After.UNSURE
        }

        unknown || source == Presence.UNKNOWN -> After.UNSURE
        source == Presence.ABSENT -> if (c.sha.isNotEmpty() && trashSha() == c.sha) After.GONE else After.DAMAGED
        // 兩份都要對得上：回收桶那份壞了（一樣大、內容不一樣）的不撤回，兩份都留著。
        // azu27 第八輪（Codex 第 26 項）：原檔的雜湊放最後算——撤回會刪回收桶那份，原檔算完到刪之間不要再插一次整份讀回收桶那份
        sourceNow != null && sourceNow.size == c.size && sourceNow.modified == c.modified &&
            c.sha.isNotEmpty() && trashSha() == c.sha && sourceSha() == c.sha -> After.UNDO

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
     * [look] 算出這張怎麼結算（出錯當成結果不明：兩份都留、繼續受保護）；結果是 [After.UNDO] 才叫 [undo]；
     * 結果不明叫 [unsure]、回收桶那份對不上叫 [damaged]（都繼續受保護），其他的叫 [done]（解除處理中）。
     */
    fun settle(
        copied: List<Copied>,
        inLock: (() -> After) -> After,
        look: (Copied) -> After,
        undo: (Copied) -> Unit,
        done: (Copied) -> Unit,
        unsure: (Copied) -> Unit = {},
        outcome: ((Copied, After) -> Unit)? = null,
        damaged: (Copied) -> Unit = {},
        /** 每一張進鎖之前先叫（在鎖外面）：要花時間的準備（算雜湊）放這裡，不要拿著回收桶的鎖做 */
        prepare: (Copied) -> Unit = {},
    ): List<String> {
        val gone = ArrayList<String>()
        copied.forEach { c ->
            try {
                prepare(c)
            } catch (ignored: Exception) {
            }
            val a = inLock {
                val r = try {
                    look(c)
                } catch (e: Exception) {
                    // azu27 第七輪（原則 1）：看的時候出錯＝不知道現在是什麼狀態。兩份都不動，而且**繼續受保護**
                    // （原本當成「兩份都留著」就解除處理中；這一張的系統請求萬一還沒結束，回收桶那份就沒人保護了）。
                    // 之後由 AzuTrashReconcile 照實際狀態結算
                    After.UNSURE
                }
                var result = r
                try {
                    if (r == After.UNDO) undo(c)
                } catch (ignored: Exception) {
                    // 撤回出錯（回收桶那份刪不掉…）：兩份都還在（Codex 第 16 項：提示要說兩份都留著）
                    result = After.KEEP_BOTH
                } finally {
                    // 結果不明的、回收桶那份對不上的繼續受保護（不解除處理中），其他的都解除
                    when (r) {
                        After.UNSURE -> unsure(c)
                        After.DAMAGED -> damaged(c)
                        else -> done(c)
                    }
                }
                result
            }
            outcome?.invoke(c, a)
            // 原檔確定不在了的（回收桶那份對不上的也是：原處已經沒有這張）
            if (a == After.GONE || a == After.DAMAGED) gone.add(c.source)
        }
        return gone
    }

    /**
     * azu27 第六輪（原則 3；Codex 第 4 項）：刪這一張原檔之前最後一刻的核對（[org.fossify.commons.helpers.AzuDeleteWatch] 用）。
     * azu27 第七輪（原則 3、7）：原檔還是抄的那一份（大小、修改時間）、回收桶那份還在、一樣大、而且還歸這一次管
     * （[AzuTrashLock.owns]）、**原檔和回收桶那份現在的內容雜湊都等於抄的時候記下的**，而且算完之後原檔的大小、修改時間
     * 還是沒變（算的時候被換掉也抓得到）。兩份各讀一次算雜湊（原本兩份整份讀出來逐位元組比，讀的量一樣，但不用兩邊同時開著比）。
     */
    fun stillSameBeforeDelete(
        c: Copied,
        sourceStat: (String) -> Stat?,
        trashStat: (String) -> Stat?,
        sourceSha: (Copied) -> String?,
        trashSha: (Copied) -> String?,
    ): Boolean {
        val before = sourceStat(c.source)
        return readyToDelete(c, before, trashStat(c.trash)) && AzuTrashLock.owns(c.op, c.trash) &&
            c.sha.isNotEmpty() && trashSha(c) == c.sha && sourceSha(c) == c.sha && sourceStat(c.source) == before
    }

    /** 鎖外面算好的原檔雜湊最多放多久（等鎖等超過這麼久就在鎖裡重算：算完到撤回之間，不能留太長的空檔給別的 App 換檔） */
    const val WARM_MS = 3_000L

    /** 在回收桶的鎖外面先算好的原檔雜湊：[at] 算之前原檔的大小、修改時間，[done] 算完的時間 */
    internal class Warm(val at: Stat, val sha: String, val done: Long) {
        /** 鎖裡可以拿來用嗎：原檔現在（[now]）還是算的時候那個大小、修改時間，而且算完還沒超過 [WARM_MS]（時間倒退也不用） */
        fun usable(now: Stat?, clock: Long): Boolean = now == at && clock >= done && clock - done <= WARM_MS
    }

    /**
     * azu27 第六輪（原則 2；Codex 第 1、2 項，Claude 必修 1）：刪完（或系統確認有結果、結果收不到）之後的結算，azuTrashPaths 跟單元測試跑同一個。
     * - 回收桶那份已經不歸這一次管：兩份都留，不撤回、不改紀錄（Codex 第 2 項）。
     * - [unknown] 裡的（系統確認真的送出去了、結果收不到）：[After.UNSURE]，回收桶那份繼續受保護，
     *   等那個請求確定結束才由 [AzuTrashReconcile] 結算（azu27 第七輪：原檔現在看起來不在也一樣）。
     * - 其他照 [after]：撤回只在「系統確實沒刪、原檔的雜湊跟記下的一樣」的時候。
     * - [deleted]（azu27 第七輪）：有證據已經刪掉的原檔路徑——系統確認對它回了「允許」、或這個 App 自己刪成功了。
     *   先記在處理中紀錄上（[AzuTrashJournal.Entry.gone]）；看不出原檔在不在的時候（沒有完整的讀取權），照「不在了」算。
     *   看得到原檔的時候照看到的算。
     * 回傳（原檔確定不在了的原檔路徑, 每一張的結果）。
     */
    fun settleAfterDelete(
        copied: List<Copied>,
        unknown: Set<String>,
        inLock: (() -> After) -> After,
        source: (Copied) -> Presence,
        sourceStat: (String) -> Stat?,
        trashExists: (String) -> Boolean,
        sourceSha: (Copied) -> String?,
        trashSha: (Copied) -> String?,
        undo: (Copied) -> Unit,
        /** 這一張還有系統請求掛著（請求檔還在＝那個請求可能還沒結束）：不管呼叫的地方怎麼說，一律當成結果不明 */
        requestOpen: (Copied) -> Boolean = { AzuTrashJournal.requestOf(it.op) != null },
        deleted: Set<String> = emptySet(),
        /** 現在的時間（毫秒，只拿來算過了多久；單元測試換成假的） */
        clock: () -> Long = { System.nanoTime() / 1_000_000L },
    ): Pair<List<String>, List<After>> {
        val outcomes = ArrayList<After>()
        // azu27 第八輪（Claude 小 7）：要讀原檔算雜湊的只有一種——原檔還在、看起來還是抄的那一份（可能要撤回）。
        // 先在回收桶的鎖外面算好（[Warm]）；鎖裡原檔還是算的時候那個大小、修改時間，而且是剛剛才算的，才拿來用，不然當場重算。
        // 原本整個在鎖裡算：幾 GB 的影片按了取消之後，別的回收桶操作（還原、清空、自動清理、別的丟入）全部等它讀完
        val warmed = HashMap<String, Warm>()
        val gone = settle(
            copied,
            inLock,
            prepare = { c ->
                if (c.sha.isNotEmpty() && AzuTrashLock.owns(c.op, c.trash) && c.source !in unknown && !requestOpen(c) && trashExists(c.trash)) {
                    // 先看大小、修改時間（便宜）：原檔已經刪掉的（最常見）到這裡就結束，不用多問一次在不在
                    val at = sourceStat(c.source)
                    if (at != null && at.size == c.size && at.modified == c.modified && source(c) == Presence.PRESENT) {
                        val sha = sourceSha(c)
                        if (sha != null) warmed[c.op] = Warm(at, sha, clock())
                    }
                }
            },
            look = { c ->
                if (!AzuTrashLock.owns(c.op, c.trash)) {
                    After.KEEP_BOTH
                } else {
                    if (c.source in deleted) AzuTrashJournal.setGone(c.op)
                    val seen = source(c)
                    val now = if (seen == Presence.UNKNOWN && AzuTrashJournal.get(c.op)?.gone == true) Presence.ABSENT else seen
                    val statNow = sourceStat(c.source)
                    after(
                        c, now, statNow, trashExists(c.trash),
                        unknown = c.source in unknown || requestOpen(c),
                        sourceSha = { warmed[c.op]?.takeIf { it.usable(statNow, clock()) }?.sha ?: sourceSha(c) },
                        trashSha = { trashSha(c) },
                    )
                }
            },
            undo = undo,
            done = { AzuTrashLock.clearPending(it.op) },
            unsure = { AzuTrashLock.markUnsure(it.op) },
            outcome = { _, a -> outcomes.add(a) },
            damaged = { AzuTrashLock.markDamaged(it.op) },
        )
        return gone to outcomes
    }

    /**
     * azu27 第八輪（Codex 第 26 項）：撤回（原檔還在、要把回收桶那份刪掉）之前的最後一眼——原檔現在還是抄的那一份
     * （大小、修改時間都沒變）才可以刪回收桶那份。原本刪之前只看「原檔在、跟回收桶那份一樣大」。
     */
    fun mayDropCopy(c: Copied, sourceNow: Stat?): Boolean =
        sourceNow != null && sourceNow.size == c.size && sourceNow.modified == c.modified

    /**
     * 結算完的數字：沒丟進去的照原因分，[notDeleted] 抄好了但原檔沒刪掉（＝[undone]＋[bothKept]＋[unsure]）。
     * azu27 第六輪（Codex 第 16 項、Claude 小問題 5）：分開講——
     * [undone] 原檔沒刪、回收桶那份撤回了（只剩原處那張）；[bothKept] 兩份都留著（原檔中途被改過、比不出來、撤回失敗）；
     * [unsure] 系統刪除確認結果收不到，兩份都先留著（之後照實際狀態結算）；[busy] 同名照片還在處理中。
     * azu27 第七輪：[damaged] 原檔不在了，但回收桶那份跟丟進去時不一樣（算在 [gone] 裡：原處已經沒有這張；另外提示）。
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
        val damaged: Int = 0,
    ) {
        val kept get() = unknownTaken + keepFailed + failed + notDeleted + busy
        val undone get() = (notDeleted - bothKept - unsure).coerceAtLeast(0)
    }

    fun summary(result: Result, gone: Int): Summary =
        Summary(gone, result.unknownTaken, result.keepFailed, result.failed, (result.copied.size - gone).coerceAtLeast(0), busy = result.busy)

    /** 照每一張的結算結果算（[outcomes] 是 [settle] 的 outcome 收集到的） */
    fun summary(result: Result, outcomes: Collection<After>): Summary {
        val gone = outcomes.count { it == After.GONE || it == After.DAMAGED }
        return Summary(
            gone, result.unknownTaken, result.keepFailed, result.failed, (result.copied.size - gone).coerceAtLeast(0),
            bothKept = outcomes.count { it == After.KEEP_BOTH },
            unsure = outcomes.count { it == After.UNSURE },
            busy = result.busy,
            damaged = outcomes.count { it == After.DAMAGED },
        )
    }
}
