package org.fossify.commons.helpers

/**
 * azu27 第五輪（Codex 第 11 項，Claude 第 2 項）：搬移時一張原檔怎麼刪。每一條路都要等到結果，才結算哪些算搬走
 * （原本交給 deleteFileBg 不等結果：Android 11 以上沒有所有檔案存取權時一張跳一個授權框，還沒按就結算，
 * 原檔還在就當複製；之後按允許原檔才刪掉，收藏、標籤留在不存在的原檔上，提示也說錯）。
 */
object AzuSourceDelete {
    enum class Way {
        /** 已經刪掉了 */
        DELETED,

        /** 等全部抄完一次問系統（一個確認框），按了才結算 */
        ASK_SYSTEM,

        /** 交給 deleteFileBg、等它回報（Android 8～10 記憶卡、隨身碟、Android/data：開始搬之前已經問過權限） */
        WAIT,

        /** azu27 第七輪：刪之前的核對不過（原檔被換過、目的檔不見了或內容對不上）：不刪，兩份都留（結算時當複製） */
        KEEP,
    }

    /**
     * [plain]：不是隨身碟、不是 Android/data 這類只能走 SAF 的位置；[rPlus]：Android 11 以上。
     * [deleteNow] 直接刪（File.delete：有所有檔案存取權、App 自己建的、Android 8～10 內部空間刪得掉）；
     * [folderDelete] 已經給過那個資料夾的權限時用它刪（沒給過是 null）；[exists] 刪完核對還在不在。
     */
    /**
     * 搬過去、核對過的一張：複製當時原檔的大小和修改時間（讀不到時間的位置是 0）。
     * azu27 第七輪（原則 3、7）：[sha] 抄的時候邊抄邊算、目的檔讀回來比對過的內容雜湊；[destinationTime] 抄好、改好日期之後
     * 目的檔的修改時間（讀不到是 0）。
     */
    data class Copied(
        val source: String,
        val destination: String,
        val sourceSize: Long,
        val sourceTime: Long,
        val sha: String = "",
        val destinationTime: Long = 0L,
    )

    /**
     * azu27 第六輪（原則 3；Codex 第 5 項）：刪原檔之前的最後一刻再核對一次——直接刪的在刪之前，要問系統的在送出確認框之前
     * （原本整批抄完才照路徑去刪，前面早就抄好的那張中間可能被改過、目的檔可能被刪掉）。
     * azu27 第七輪（原則 3、7）：原檔沒被換掉（大小、修改時間跟複製當時一樣；讀不到時間的位置跳過這項）、目的檔還在，
     * 而且**兩邊現在的內容雜湊都等於抄的時候記下的那一個**（[shaOf] 讀不到回 null）。
     * 原本是兩邊整份讀出來互相比：兩邊一起被換成同一張別的照片也會過；現在跟抄的時候記下的比，換過就不會過。
     * 算完雜湊再看一次原檔的大小、修改時間還是沒變（算的時候被換掉也抓得到）。
     * 沒記到雜湊（[Copied.sha] 是空的）、任何一項不符、核對時出錯，都不刪（兩份都留，結算時當複製）
     */
    fun stillSame(c: Copied, sourceStat: (String) -> Pair<Long, Long>?, exists: (String) -> Boolean, shaOf: (String) -> String?): Boolean = try {
        val before = sourceStat(c.source)
        val statOk = c.sourceTime <= 0L || before?.let { it.first == c.sourceSize && it.second == c.sourceTime } == true
        statOk && c.sha.isNotEmpty() && exists(c.source) && exists(c.destination) &&
            shaOf(c.destination) == c.sha && shaOf(c.source) == c.sha && sourceStat(c.source) == before
    } catch (e: Exception) {
        false
    }

    /** 目的檔的修改時間可以差多少還算「沒變」：FAT 格式的記憶卡只記到 2 秒，剛寫完讀到的和過一陣子讀到的可能差這麼多 */
    const val DESTINATION_TIME_SLACK_MS = 2000L

    /**
     * azu27 第七輪（原則 3；Codex 第 4 項）：送系統確認之前的最後一眼（很快，不讀內容）：原檔、目的檔的大小和修改時間
     * 都還是抄的時候的樣子（讀不到時間的那一項只看大小）。一批很多大檔時，整份核對完到送出可能隔了好幾分鐘。
     * [stat] 讀不到目的檔（隨身碟、Android/data 這類不能直接讀的位置；抄的時候也讀不到它的時間）：只看它還在不在（[exists]）。
     * 抄的時候讀得到、現在讀不到的，當成不見了。
     */
    fun looksSame(c: Copied, stat: (String) -> Pair<Long, Long>?, exists: (String) -> Boolean): Boolean = try {
        val s = stat(c.source)
        val d = stat(c.destination)
        val sourceOk = s != null && s.first == c.sourceSize && (c.sourceTime <= 0L || s.second == c.sourceTime)
        val destinationOk = if (d != null) {
            d.first == c.sourceSize &&
                (c.destinationTime <= 0L || Math.abs(d.second - c.destinationTime) <= DESTINATION_TIME_SLACK_MS)
        } else {
            c.destinationTime <= 0L && exists(c.destination)
        }
        sourceOk && destinationOk
    } catch (e: Exception) {
        false
    }

    /**
     * azu27 第七輪（原則 3；Codex 第 3 項）：交給 [start] 去刪（它可能要先跳授權框），最多等 [waitMs]。
     * 等不到（授權框沒人按）就把這次刪除作廢（[AzuDeleteWatch.close]）：之後授權框才按下去，也不會再刪——
     * 原本只是不等了，授權和刪除照樣繼續，工作都回報完了原檔才被刪掉。正好在刪的那一下等它做完（最多 [closeWaitMs]）。
     * 回傳 true = 等到回報了；false = 作廢了。兩種都接著看原檔還在不在，那才是結果。
     */
    fun waitFor(watch: AzuDeleteWatch, waitMs: Long, closeWaitMs: Long, start: (done: () -> Unit) -> Unit): Boolean {
        val done = java.util.concurrent.CountDownLatch(1)
        start { done.countDown() }
        if (done.await(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS)) return true
        watch.close(closeWaitMs)
        return false
    }

    /**
     * azu27 第七輪（原則 3、7）：[verify] 是刪之前的核對（[stillSame]），放在第一個「真的會刪」的動作前面——
     * 直接刪、用資料夾權限刪都是核對完馬上刪。不直接刪的位置（隨身碟、Android/data）這裡不核對：
     * 交給 deleteFileBg，它在授權回來之後、真的刪之前核對（[AzuDeleteWatch.deleteIfPasses]），不用整份讀兩次。
     */
    fun first(
        path: String,
        rPlus: Boolean,
        plain: Boolean,
        deleteNow: (String) -> Boolean,
        folderDelete: ((String) -> Boolean)?,
        exists: (String) -> Boolean,
        verify: () -> Boolean = { true },
    ): Way {
        if (plain) {
            if (!verify()) return Way.KEEP
            if (deleteNow(path)) return Way.DELETED
        }
        if (!rPlus || !plain) return Way.WAIT
        if (folderDelete != null && folderDelete(path) && !exists(path)) return Way.DELETED
        return Way.ASK_SYSTEM
    }
}
