package org.fossify.commons.helpers

/**
 * azu27 第八輪（Codex 第 3、4 項）：Android 11 以上直接改名改不動、改成「抄到新名字，再刪原檔」的那條路，抄好之後怎麼收尾。
 *
 * 原本三個呼叫點（單張改名、批次加字、批次套格式）各寫一份：抄好就照當初的網址刪原檔，刪除不看結果；
 * 只改大小寫時暫存名改不成新名字也回報成功。而且抄好之後只比過原檔的大小、修改時間，
 * 抄好到刪除之間原檔被別的程式改過（大小、時間剛好一樣）的話，會把改過的那一份刪掉。
 *
 * 現在統一走 [run]，每一步都看結果：
 * 1. 刪原檔之前：原檔還是抄的那一份嗎（大小、修改時間、整份內容的雜湊）。被改過就不刪，抄的那一份收掉；
 *    看不出來（讀不到）就兩份都留著。
 * 2. 刪原檔，然後看原檔是不是真的不在了（不看刪除回報的筆數）。
 * 3. 原檔還在（刪不掉）：確定它還是完好的那一份，才把抄的那一份收掉（回到改名前的樣子）；證明不了就兩份都留著。
 * 4. 原檔不在了：照片只剩抄的那一份，絕不收掉；把名字改好（只改大小寫時：暫存名 → 新名字）。改不成就照實回報，
 *    改名紀錄留著，下次開 App 補完。
 *
 * 不碰 Android 的東西，檔案操作都由呼叫端給（單元測試用假的磁碟直接跑 [run]）。
 */
object AzuRenameCopy {
    /** 抄好的那一份：抄的時候原檔的大小、修改時間，還有抄過去的內容的雜湊（關檔後整份讀回比過） */
    class Copied(val size: Long, val modified: Long, val sha: String)

    enum class Result {
        /** 改好了：原檔不在了，新名字那一份是整份核對過的 */
        DONE,

        /** 沒抄成：原檔沒動，沒有留下東西 */
        NOT_COPIED,

        /** 抄好之後原檔被別的程式改過：原檔沒刪（留著改過的內容），抄的那一份收掉了 */
        SOURCE_CHANGED,

        /** 原檔刪不掉：抄的那一份收掉了，照片還在原本的名字 */
        SOURCE_KEPT,

        /** 原檔還在（刪不掉、被改過或讀不到），抄的那一份也留著：兩份都在 */
        BOTH_KEPT,

        /** 原檔刪掉了，可是暫存名改不成新名字：照片在暫存名，改名紀錄留著，下次開 App 補完 */
        STUCK_ON_TEMP,
    }

    private enum class Source { SAME, CHANGED, UNSURE }

    /**
     * [copy]：抄過去（沒抄成回 null；沒抄好的那一份它自己會照規則清掉）。
     * [sourceStat]：原檔現在的（大小, 修改時間），不在了回 null。[sourceSha]：原檔現在整份內容的雜湊，讀不到回 null。
     * [deleteSource]：刪原檔（結果不看回傳值，看 [sourceExists]）。[dropCopy]：把抄的那一份收掉——只在證明得了是這次寫的那一份時才刪，
     * 回傳是不是不在了。[finishName]：原檔不在了之後把名字改好（目的檔本來就是新名字的話不用做，回 true）。
     */
    fun run(
        copy: () -> Copied?,
        sourceStat: () -> Pair<Long, Long>?,
        sourceSha: () -> String?,
        deleteSource: () -> Unit,
        sourceExists: () -> Boolean,
        dropCopy: () -> Boolean,
        finishName: () -> Boolean = { true },
    ): Result {
        val copied = copy() ?: return Result.NOT_COPIED

        fun quietly(step: () -> Boolean): Boolean = try {
            step()
        } catch (e: Exception) {
            false
        }

        // 看不出來原檔還在不在（出錯）：當成還在，絕不能當成刪掉了
        fun stillThere(): Boolean = try {
            sourceExists()
        } catch (e: Exception) {
            true
        }

        // 原檔現在還是抄的那一份嗎。大小或修改時間不一樣 = 被改過（不用再讀整份）；一樣的話整份算雜湊比
        fun source(): Source = try {
            val stat = sourceStat()
            if (stat == null) {
                Source.UNSURE
            } else if (stat != (copied.size to copied.modified)) {
                Source.CHANGED
            } else {
                when (sourceSha()) {
                    null -> Source.UNSURE
                    copied.sha -> Source.SAME
                    else -> Source.CHANGED
                }
            }
        } catch (e: Exception) {
            Source.UNSURE
        }

        if (stillThere()) {
            when (source()) {
                // 讀不到原檔：不知道它好不好，抄的那一份可能是唯一完好的，兩份都不動
                Source.UNSURE -> return Result.BOTH_KEPT
                // 抄好之後原檔被改過：不能刪原檔。抄的那一份是改之前的內容，收掉；收不掉就兩份都留著
                Source.CHANGED -> return if (quietly(dropCopy)) Result.SOURCE_CHANGED else Result.BOTH_KEPT
                Source.SAME -> Unit
            }
            try {
                deleteSource()
            } catch (e: Exception) {
                // 刪不掉：下面照原檔還在不在算
            }
            if (stillThere()) {
                // 原檔沒刪掉。確定它還是完好的那一份，才把抄的那一份收掉（回到改名前的樣子）；證明不了就兩份都留著
                return if (source() == Source.SAME && quietly(dropCopy)) Result.SOURCE_KEPT else Result.BOTH_KEPT
            }
        }
        // 原檔不在了（刪掉了，或抄好之後被別的程式拿走）：照片只剩抄的那一份，絕不能收掉；把名字改好
        return if (quietly(finishName)) Result.DONE else Result.STUCK_ON_TEMP
    }

    /**
     * azu27 第八輪（Codex 第 4 項）：目的地已經有一個檔在那裡，可以直接寫進去嗎。只有呼叫端明說「這是我剛建的暫存檔」（[ownTemp]，
     * 只改大小寫那條路）、而且它是空的檔案，才可以。原本任何長度 0 的同名檔都算——別的 App 正在建立、暫時還是空的照片也會被寫進去，
     * 失敗時還可能把它刪掉。
     */
    fun mayWriteInto(ownTemp: Boolean, isFile: Boolean, length: Long): Boolean = ownTemp && isFile && length == 0L

    /** 改名紀錄（AzuRenameJournal）可以結案了嗎：照片停在暫存名、或兩份都留著的不行（下次開 App 還要照紀錄補完） */
    fun journalDone(result: Result): Boolean = result != Result.STUCK_ON_TEMP && result != Result.BOTH_KEPT

    /**
     * azu27 第九輪（Codex 抽查第 7 項）：只改大小寫的那條路。照片要先抄到暫存名、刪掉原檔、再把暫存名改成新名字；
     * 刪掉原檔之後、改好名字之前被砍掉，照片就停在沒有副檔名的暫存名上（相簿看不到），只有改名紀錄能把它修好。
     *
     * 所以紀錄建好了才開始（[work]：抄、核對、刪原檔、改名字）。建不起來（[begin] 回 null 或丟例外，例如手機儲存空間滿了）就不做：
     * 原檔不動，呼叫端剛建的空白暫存檔收掉（[dropTemp]），回 null。原本紀錄建不成照樣往下抄、往下刪。
     * 做完照結果決定紀錄結不結案（[journalDone]）：照片停在暫存名、或兩份都留著的留著，下次開 App 照它補完。
     */
    fun <J : Any> viaTemp(begin: () -> J?, dropTemp: () -> Unit, work: () -> Result, end: (J) -> Unit): Result? {
        val journal = try {
            begin()
        } catch (e: Exception) {
            null
        }
        if (journal == null) {
            try {
                dropTemp()
            } catch (ignored: Exception) {
            }
            return null
        }
        val result = work()
        if (journalDone(result)) end(journal)
        return result
    }

    /** 沒改成的各有幾個（給使用者看的提示用） */
    class Tally(val notRenamed: Int, val bothKept: Int, val stuck: Int) {
        val nothingToSay: Boolean get() = notRenamed == 0 && bothKept == 0 && stuck == 0
    }

    fun tally(results: List<Result>): Tally = Tally(
        notRenamed = results.count { it == Result.NOT_COPIED || it == Result.SOURCE_CHANGED || it == Result.SOURCE_KEPT },
        bothKept = results.count { it == Result.BOTH_KEPT },
        stuck = results.count { it == Result.STUCK_ON_TEMP },
    )
}
