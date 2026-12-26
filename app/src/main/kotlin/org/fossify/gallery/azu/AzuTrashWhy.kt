package org.fossify.gallery.azu

import android.content.Context
import org.fossify.gallery.R
import org.fossify.gallery.azu.AzuTrashBatch.Presence

/**
 * azu27 第八輪（Codex 第 28 項、Claude 建議修 1）：回收桶裡某一份「現在為什麼動不了」，照實際原因講。
 *
 * 原本不管什麼原因都說「還在處理中，請稍後再試」——可是有的要重新開機才會好（從別的 App 開進來的畫面送出的刪除確認，
 * 結果沒收到，相簿看不到那個畫面還在不在）、有的要給完整的相片權限（看不出原檔還在不在）、有的是整個回收桶暫停。
 * 使用者照提示等多久都沒用。整個回收桶暫停的提示也一樣：不是每一種都「重新開機後會恢復」。
 */
object AzuTrashWhy {
    enum class Why {
        /** 整個回收桶暫停：紀錄資料夾讀不到（會自動再試） */
        PAUSED_DIR,

        /** 整個回收桶暫停：有讀不懂的紀錄，重新開機後會恢復 */
        PAUSED_RECORD,

        /** 整個回收桶暫停：有讀不懂的紀錄，證明不了是舊的、或移不開（重新開機不一定會恢復） */
        PAUSED_STUCK,

        /** 這次丟的流程還在跑（正在抄、在等系統刪除確認的結果） */
        IN_FLIGHT,

        /** 系統刪除確認的結果沒收到；送出的畫面在這個 App 自己的工作裡：那個畫面關了之後約 10 分鐘會整理好，重新開機也可以 */
        WAIT_SCREEN,

        /** 同上，但送出的畫面是從別的 App 開進來的（看不到那個工作）：要重新開機 */
        WAIT_REBOOT,

        /** 舊版留下的紀錄：重新開機後整理 */
        LEGACY,

        /** 看不出原檔還在不在（沒有完整的相片存取權、記憶卡沒插著） */
        UNSEEN,

        /** 原檔不在了、回收桶那份跟丟進去時不一樣：只能還原 */
        DAMAGED,

        /** 可以結算了，馬上會整理好 */
        SOON,
    }

    fun ofPause(pause: AzuTrashJournal.Pause): Why = when (pause) {
        AzuTrashJournal.Pause.DIR -> Why.PAUSED_DIR
        AzuTrashJournal.Pause.RECORD -> Why.PAUSED_RECORD
        AzuTrashJournal.Pause.STUCK -> Why.PAUSED_STUCK
    }

    /**
     * 純判斷（單元測試直接測）。[pause] 整個回收桶有沒有暫停；[e] 指著這一份的處理中紀錄（沒有＝沒有東西擋著）；
     * [flying] 這個行程裡它的流程還在跑；[request] 還掛著、管它的系統請求；
     * [earlierBoot] 這一筆確定是上一次開機（或更早）寫的；[source] 原檔現在在不在（用得到才問）。
     * 回傳 null＝沒有東西擋著。
     */
    fun of(
        pause: AzuTrashJournal.Pause?,
        e: AzuTrashJournal.Entry?,
        flying: Boolean,
        request: AzuTrashJournal.Request?,
        earlierBoot: Boolean,
        source: () -> Presence,
    ): Why? = when {
        pause != null -> ofPause(pause)
        e == null -> null
        flying -> Why.IN_FLIGHT
        e.state == AzuTrashJournal.State.DAMAGED -> Why.DAMAGED
        // 還掛著的請求一定是這次開機送的（上一次開機留下的，讀紀錄時就收掉了）
        request != null -> if (request.task < 0) Why.WAIT_REBOOT else Why.WAIT_SCREEN
        // 沒有雜湊的舊紀錄（第六輪測試版）：看不出送過系統確認沒有，要證明重新開過機才結算（同 AzuTrashReconcile.requestOver）
        e.sha.isEmpty() && !earlierBoot -> Why.LEGACY
        source() == Presence.UNKNOWN && !e.gone -> Why.UNSEEN
        else -> Why.SOON
    }

    /** 回收桶裡 [trashPath] 這一份現在為什麼動不了（動得了回傳 null）。會看原檔在不在：背景執行緒呼叫 */
    fun of(context: Context, trashPath: String): Why? {
        val app = context.applicationContext
        return of(trashPath, { AzuTrashWorld.bootCount(app) }) { AzuTrashWorld.presence(app, it) }
    }

    /**
     * 上面那個的本體（單元測試拿真的處理中紀錄跑同一個）：照現在的處理中紀錄、請求檔、這個行程的流程看。
     * [bootNow] 這次開機的次數、[presence] 原檔（給原檔路徑）現在在不在——都是用得到才問。
     */
    internal fun of(trashPath: String, bootNow: () -> Int, presence: (String) -> Presence): Why? {
        // 整個回收桶暫停：每一份都是同一個原因，不用一份一份去查紀錄
        AzuTrashJournal.pause()?.let { return ofPause(it) }
        val e = AzuTrashJournal.entryOf(trashPath) ?: return null
        val written = AzuTrashJournal.bootOf(e.op)
        val now = if (written < 0) -1 else bootNow()
        return of(
            null,
            e,
            AzuTrashLock.isFlying(e.op),
            AzuTrashJournal.requestOf(e.op),
            earlierBoot = written >= 0 && now >= 0 && written != now,
        ) { presence(e.source) }
    }

    private val PAUSES = setOf(Why.PAUSED_DIR, Why.PAUSED_RECORD, Why.PAUSED_STUCK)

    /**
     * 一批裡每個原因各幾張，照 [Why] 的順序（純函式）。整個回收桶暫停的時候只留暫停那一項
     * （每一份都是同一個原因，講一次就好）。
     */
    fun tally(whys: Collection<Why>): List<Pair<Why, Int>> {
        val paused = whys.firstOrNull { it in PAUSES }
        if (paused != null) return listOf(paused to whys.size)
        return Why.values().mapNotNull { w -> whys.count { it == w }.takeIf { it > 0 }?.let { w to it } }
    }

    /** 每個原因講哪一句（張數用 %1$d；整個回收桶暫停的那三句沒有張數） */
    fun textOf(why: Why): Int = when (why) {
        Why.PAUSED_DIR -> R.string.azu_bin_why_paused_dir
        Why.PAUSED_RECORD -> R.string.azu_bin_paused_broken
        Why.PAUSED_STUCK -> R.string.azu_bin_why_paused_stuck
        Why.IN_FLIGHT -> R.string.azu_bin_why_in_flight
        Why.WAIT_SCREEN -> R.string.azu_bin_why_wait_screen
        Why.WAIT_REBOOT -> R.string.azu_bin_why_wait_reboot
        Why.LEGACY -> R.string.azu_bin_why_legacy
        Why.UNSEEN -> R.string.azu_bin_why_unseen
        Why.DAMAGED -> R.string.azu_bin_why_damaged
        Why.SOON -> R.string.azu_bin_why_soon
    }

    /** 寫成給使用者看的話：一個原因一行 */
    fun text(context: Context, whys: Collection<Why>): String =
        tally(whys).joinToString("\n") { (why, n) -> if (why in PAUSES) context.getString(textOf(why)) else context.getString(textOf(why), n) }

    /**
     * 整個回收桶現在暫停的原因（照處理中紀錄現在的狀態；沒在暫停的時候不該叫，當成最常見的那一種）。
     * 丟進回收桶、清空回收桶被擋下來的時候講的就是這個——三種暫停要怎麼辦不一樣，不能一律說「重新開機後會恢復」
     */
    fun pausedWhy(): Why = ofPause(AzuTrashJournal.pause() ?: AzuTrashJournal.Pause.RECORD)

    /** [pausedWhy] 寫成給使用者看的話 */
    fun pausedText(context: Context): String = context.getString(textOf(pausedWhy()))

    /**
     * 這幾個回收桶路徑裡動不了的，用對話框照原因講（都動得了就不講），順便叫一次結算（「馬上會整理好」的那種才真的會動）。
     * 會看原檔在不在：背景執行緒呼叫。
     */
    fun tell(context: Context, trashPaths: Collection<String>) {
        val app = context.applicationContext
        val whys = trashPaths.mapNotNull { of(app, it) }
        if (whys.isEmpty()) return
        AzuNotice.postDialog(text(app, whys))
        AzuTrashReconcile.kick(app)
    }
}
