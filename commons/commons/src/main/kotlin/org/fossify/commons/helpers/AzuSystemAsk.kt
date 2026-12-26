package org.fossify.commons.helpers

import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 要等系統確認的動作（刪除確認框、資料夾授權、建立文件、丟系統垃圾桶、寫入請求、媒體管理權限）排隊送出。
 *
 * azu27 第六輪（原則 1）：這些動作原本共用一兩格回呼，新的要求進來就把舊的換掉、並通知舊的「沒成」，
 * 可是舊的系統確認框其實還開著，使用者之後按「允許」系統照樣刪原檔。改成排隊，前一個有結果才送下一個。
 *
 * azu27 第七輪（原則 2；Codex 第 2、18、19、20 項，Claude 建議 3）：
 * - **每個要求有自己的編號**（[Ask.id]）。系統畫面用這個編號當請求碼送出，結果回來只認編號（[answer]）：
 *   編號對不上進行中的要求（那個要求早就當成結果不明結束了）就不叫任何回呼，改走 [late]
 *   （只給「照編號記著這個請求」的人看，例如回收桶的處理中紀錄）。原本只比「哪個畫面、哪一種」，
 *   上一個要求晚到的結果會被當成下一個同種要求的結果。
 * - **不在前面的畫面不卡別人**：輪到的要求如果畫面不在前面，先讓位（[giveWay]），讓畫面在前面的要求先走；
 *   它的畫面回到前面時從頭再輪一次（送出前的核對也重做）。已經送出、系統畫面還開著的要求，只卡它自己的畫面。
 * - **等太久就當結果不明**（[tick]）。畫面在前面卻一直輪不到的、開始了卻一直沒送出也沒結束的、
 *   送出後系統畫面根本沒跳出來的，都當成 [Answer.UNKNOWN] 結束（刪除類兩份都留），隊伍繼續往下走。
 *   畫面不在前面的要求不算逾時（使用者回來時重新核對再送）；系統畫面開著、使用者還在看的也不算。
 *
 * azu27 第八輪（Codex 第 20、21、23、24 項，Claude 小 3）：
 * - **結果回來時連種類也要對**（[onSystemResult]、[waiting]）：編號、送出的畫面、哪一種系統畫面三樣都對，才算那個要求的結果；
 *   對不上的一律是晚到的結果，而且**什麼都不動**（不收資料夾授權、不改設定）。
 * - **晚到的結果分種類通知**：刪除確認的給 [onLate]（回收桶的處理中紀錄），其他的給 [onLateOther]（跟使用者說剛剛的操作中斷了）。
 * - **App 自己的說明框開著的時候，排在後面的不算等太久**（[askingUser]）。
 * - **不會有結果回來的畫面（系統的檔案管理）先記成已送出才打開**（[sendThenOpen]）：要求已經結束了就不打開。
 *
 * 結果三種：
 * - [Answer.YES]：系統／使用者同意了。
 * - [Answer.NO]：確定沒做（按取消、選錯資料夾、確認框跳不出來、還沒送出就因為畫面關掉而取消）。
 * - [Answer.UNKNOWN]：結果收不到了（送出後畫面被關掉、結果丟了、等太久）。刪除類的動作遇到它要當成
 *   「可能刪了、也可能沒刪」：兩份都留，之後照實際檔案狀態結算，絕不能當成「沒刪」去撤回。
 *
 * 執行緒：哪個執行緒叫都可以；開始動作和結果回呼一律交給 [post]（App 裡是主執行緒的 Handler，單元測試是直接執行），
 * 而且不在鎖裡叫，回呼裡可以再送新的要求。
 */
object AzuSystemAsk {
    enum class Kind { SAF, SAF_SDK30, CREATE_DOCUMENT, DELETE, TRASH, WRITE, RECOVERABLE, MANAGE_MEDIA }

    enum class Answer { YES, NO, UNKNOWN }

    /** 畫面在前面、卻等了這麼久都輪不到（這段時間隊伍完全沒有進展）：當成結果不明結束，不讓它一直等 */
    const val QUEUE_TIMEOUT_MS = 120_000L

    /** 送出後過了這麼久，送出的畫面一直在前面、沒被蓋住過：系統畫面根本沒跳出來，當成結果不明結束 */
    const val SENT_UNCOVERED_TIMEOUT_MS = 20_000L

    /** 開始了卻這麼久都沒送出、沒結束、也沒有任何動靜（[beat]）：卡住了，當成結果不明結束，後面的才輪得到 */
    const val STUCK_TIMEOUT_MS = 600_000L

    /** 一個排隊中的要求。[owner] 是送出它的畫面（Activity）；[id] 是它自己的編號；結果只會回報一次 */
    class Ask internal constructor(
        val owner: Any,
        val kind: Kind,
        val id: Int,
        internal val start: (Ask) -> Unit,
        internal val done: (Answer) -> Unit,
    ) {
        @Volatile
        internal var finished = false

        @Volatile
        internal var started = false

        /** 系統畫面已經送出去了（之後收不到結果就是 UNKNOWN，不能當成「沒做」） */
        @Volatile
        internal var sent = false

        /** 送出之後，送出的畫面被蓋住過（系統畫面跳出來了）；之後畫面回來卻沒有結果，就是結果丟了 */
        @Volatile
        internal var pausedSinceSent = false

        /** 開始等的時間：排進來、讓位後畫面回到前面、開始執行的時候都重新算 */
        @Volatile
        internal var since = 0L

        @Volatile
        internal var sentAt = 0L

        /** App 自己的說明框開著、在等使用者按，還沒送出系統畫面（見 [askingUser]） */
        @Volatile
        internal var asking = false

        /** 這一輪開始之後、送出之前，送出它的畫面離開過前面（見 [checkStillGood]）；每一輪開始時歸零 */
        @Volatile
        internal var left = false

        val isFinished: Boolean get() = finished
        val wasSent: Boolean get() = sent
    }

    private val lock = Any()

    /** 還沒開始的（含讓位後放回來的），照送進來的順序 */
    private val queue = ArrayList<Ask>()

    /** 開始了、還沒結束的。畫面在前面的最多一個；畫面不在前面的（系統畫面還開著、說明框還開著）不擋別的畫面 */
    private val running = ArrayList<Ask>()

    /** 不在前面的畫面（onPause 之後、onResume 之前；輪到時發現不在前面的也算） */
    private val away: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())

    /** 隊伍上一次有進展的時間（有要求開始、送出、結束，或進行中的要求回報還在做事）；逾時結束的不算進展 */
    private var lastProgress = 0L

    /** 進行中的要求上一次回報「還在做事」的時間（[beat]） */
    private var lastBeat = 0L

    /** 已經排好的下一次逾時檢查的時間（0 = 沒排） */
    private var nextTickAt = 0L

    /** 開始動作、送結果用的執行方式（App 啟動時換成「丟給主執行緒」，見 BaseSimpleActivity） */
    @Volatile
    var post: (() -> Unit) -> Unit = { it() }

    /** 現在的時間（毫秒，只拿來算等了多久）；單元測試換成假的 */
    @Volatile
    var clock: () -> Long = { System.nanoTime() / 1_000_000L }

    /** 過 [delayMs] 毫秒之後做一件事（App 裡是主執行緒的 postDelayed；單元測試不排，自己叫 [tick]） */
    @Volatile
    var later: (delayMs: Long, run: () -> Unit) -> Unit = { _, _ -> }

    /** 下一個編號的來源（1～[AzuAskCode.MAX_ID]）。App 換成存進設定檔的流水號，重開 App 也不會馬上重複（見 [AzuAskNumbers]） */
    @Volatile
    var numbers: () -> Int = memoryNumbers()

    /** 這個編號還有人照著它記事（例如回收桶的處理中紀錄還掛著這個編號的系統請求）：新的要求不能拿來用 */
    @Volatile
    var reserved: (Int) -> Boolean = { false }

    /**
     * 晚到的結果：編號 [id] 的系統畫面有結果了，可是那個要求已經不在進行中（早就當成結果不明結束）。
     * 不會再叫那個要求的回呼；只通知照編號記著它的人（回收桶的處理中紀錄：知道那個請求真的結束了）。
     */
    @Volatile
    var onLate: ((id: Int, answer: Answer) -> Unit)? = null

    /**
     * azu27 第八輪（Codex 第 20、21 項）：刪除確認以外的晚到結果（資料夾授權、寫入授權…）。那個要求早就結束了，
     * 它原本要接著做的事不會再做，授權也沒有收下；這裡只讓 App 知道是哪一種畫面、使用者按了什麼
     * （按了允許的話，App 跟使用者說剛剛的操作中斷了、請再做一次）。這類結果不通知 [onLate]。
     */
    @Volatile
    var onLateOther: ((screen: AzuAskCode.Screen, answer: Answer) -> Unit)? = null

    private fun memoryNumbers(): () -> Int {
        val n = AtomicInteger(0)
        return { n.incrementAndGet().let { ((it - 1) % AzuAskCode.MAX_ID) + 1 } }
    }

    /** 拿一個現在沒有人在用的編號 */
    private fun nextId(): Int {
        repeat(AzuAskCode.MAX_ID * 2) {
            val candidate = Math.floorMod(numbers() - 1, AzuAskCode.MAX_ID) + 1
            val used = synchronized(lock) { running.any { it.id == candidate } || queue.any { it.id == candidate } }
            val kept = try {
                reserved(candidate)
            } catch (e: Exception) {
                true
            }
            if (!used && !kept) return candidate
        }
        throw IllegalStateException("沒有可用的系統確認編號")
    }

    /** 排一個要求；輪到它時在 [post] 上叫 [start]（[start] 要負責讓它結束：送出系統畫面等結果，或自己叫 [finish]） */
    fun submit(owner: Any, kind: Kind, start: (Ask) -> Unit, done: (Answer) -> Unit): Ask {
        val ask = Ask(owner, kind, nextId(), start, done)
        ask.since = clock()
        synchronized(lock) { queue.add(ask) }
        pump()
        schedule()
        return ask
    }

    /** 現在進行中、編號是 [id] 的要求（沒有回傳 null） */
    fun running(id: Int): Ask? = synchronized(lock) { running.firstOrNull { it.id == id && !it.finished } }

    /**
     * 系統畫面的結果回來了（onActivityResult）：只認編號。編號 [id] 的要求正在進行、已經送出，才算它的結果。
     * 對不上（那個要求早就結束了、還沒送出）回傳 false，什麼回呼都不叫——晚到的結果請改叫 [late]。
     */
    fun answer(id: Int, answer: Answer): Boolean {
        val ask = synchronized(lock) {
            val a = running.firstOrNull { it.id == id } ?: return false
            if (a.finished || !a.started || !a.sent) return false
            a.finished = true
            running.remove(a)
            lastProgress = clock()
            a
        }
        deliver(ask, answer)
        pump()
        return true
    }

    /**
     * 畫面 [owner] 收到編號 [id] 的系統結果（onActivityResult）：是它自己送出、還在等結果的要求，才算那個要求的結果（回傳 true）。
     * 其他情況——那個要求早就結束了、是別的畫面（重建前的舊畫面）送的、還沒送出——一律當成晚到的結果（[late]），
     * 不叫任何要求的回呼，尤其不會交給現在正在進行的另一個要求。
     */
    fun result(owner: Any, id: Int, answer: Answer, screen: AzuAskCode.Screen? = null): Boolean {
        val mine = synchronized(lock) {
            val a = running.firstOrNull { it.id == id }
            // azu27 第八輪（Codex 第 20 項）：知道是哪一種系統畫面的話，種類也要對
            a != null && a.owner === owner && (screen == null || a.kind == AzuAskCode.kindOf(screen))
        }
        if (mine && answer(id, answer)) return true
        late(id, answer, screen)
        return false
    }

    /**
     * 畫面 [owner] 自己送出、還在等結果的要求：編號是 [id]、種類也對得上 [screen]（azu27 第八輪；Codex 第 20、24 項）。
     * 早就結束了、是別的畫面（重建前的舊畫面）送的、還沒送出、種類對不上，都回傳 null。
     */
    fun waiting(owner: Any, id: Int, screen: AzuAskCode.Screen): Ask? = synchronized(lock) {
        running.firstOrNull { it.id == id }?.takeIf {
            it.owner === owner && !it.finished && it.started && it.sent && it.kind == AzuAskCode.kindOf(screen)
        }
    }

    /**
     * azu27 第八輪（Codex 第 20、21、24 項）：系統畫面的結果回來了（onActivityResult）。請求碼 [requestCode] 拆回編號和哪一種畫面：
     * - 是畫面 [owner] 自己送出、還在等結果、種類也對的要求（[waiting]）→ 叫 [handle]，回傳 true。
     *   收授權、改設定、回覆結果都在 [handle] 裡做；
     * - 其他一律是晚到的結果：**不叫 [handle]**，所以不收授權、不改任何設定，只通知 [late]，回傳 false。
     *   原本找不到要求時照樣收下資料夾授權、寫進設定，核對用的路徑那時可能已經是下一個要求的。
     * [ok] = 結果碼是 RESULT_OK；[picked] = 有帶回選到的東西（資料夾、文件）。
     */
    fun onSystemResult(owner: Any, requestCode: Int, ok: Boolean, picked: Boolean, handle: (ask: Ask, screen: AzuAskCode.Screen) -> Unit): Boolean {
        if (!AzuAskCode.isOurs(requestCode)) return false
        val id = AzuAskCode.idOf(requestCode)
        val screen = AzuAskCode.screenOf(requestCode) ?: return false
        val ask = waiting(owner, id, screen)
        if (ask == null) {
            late(id, AzuAskCode.lateAnswer(screen, ok, picked), screen)
            return false
        }
        handle(ask, screen)
        return true
    }

    /**
     * 晚到的結果（編號對不上進行中的要求）：不叫任何要求的回呼。
     * azu27 第八輪（Codex 第 20 項）：只有刪除確認的結果通知 [onLate]（照編號記著它的回收桶紀錄）；
     * 其他種類的通知 [onLateOther]，不會碰到編號剛好一樣的刪除紀錄。
     * [screen] 是 null（不知道是哪一種畫面；正式程式一定會給，只有單元測試這樣叫）照刪除確認處理。
     */
    fun late(id: Int, answer: Answer, screen: AzuAskCode.Screen? = null) {
        try {
            if (screen == null || screen == AzuAskCode.Screen.DELETE) onLate?.invoke(id, answer) else onLateOther?.invoke(screen, answer)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * 馬上要打開系統畫面了（startActivityForResult 之前叫）。這個要求還在進行中才回傳 true、記成已送出；
     * 已經結束了（畫面關掉、等太久…）回傳 false，這時不要再打開系統畫面。
     * 系統畫面只在送出的畫面在前面時才打開（見 BaseSimpleActivity），所以送出後一定會先被蓋住（onPause），
     * 結果回來（onActivityResult）一定在畫面回來（onResume）之前。
     */
    fun sending(ask: Ask): Boolean {
        val ok = synchronized(lock) {
            if (ask.finished || ask !in running) {
                false
            } else {
                ask.sent = true
                ask.asking = false
                ask.pausedSinceSent = false
                ask.sentAt = clock()
                lastProgress = ask.sentAt
                true
            }
        }
        if (ok) schedule()
        return ok
    }

    /** 同 [sending]（不看回傳值的寫法） */
    fun markSent(ask: Ask) {
        sending(ask)
    }

    /**
     * azu27 第八輪（Codex 第 23 項）：要打開的畫面不會有結果回來（系統的檔案管理）時用。
     * 先確認這個要求還在進行中、記成已送出（[sending]），才叫 [open] 去打開；要求已經結束了（說明框放太久、畫面關掉）
     * 就不打開、回傳 false。原本先打開才問要求還算不算數：逾時之後按下去照樣開，跟下一個要求的系統畫面疊在一起。
     * [open] 回 false 或丟例外（沒有可以開的檔案管理）：沒有任何畫面蓋上來，把「已送出」拿掉、回傳 false，
     * 由呼叫端照說明框關掉處理（不然要等到逾時才輪下一個）。
     */
    fun sendThenOpen(ask: Ask, open: () -> Boolean): Boolean {
        if (!sending(ask)) return false
        val opened = try {
            open()
        } catch (e: Exception) {
            false
        }
        if (!opened) {
            synchronized(lock) {
                if (!ask.finished) {
                    ask.sent = false
                    ask.sentAt = 0L
                }
            }
        }
        return opened
    }

    /**
     * azu27 第八輪（Claude 小 3）：輪到的要求先顯示 App 自己的說明框（資料夾授權的說明、Android/data 的說明），在等使用者按。
     * 這段時間排在後面的要求不算等太久：使用者正在看說明，不是隊伍卡住。原本 [QUEUE_TIMEOUT_MS] 一到，
     * 後面排著的刪除、存檔就被當成結果不明，使用者會看到一次莫名其妙的「沒刪成／沒存成」。
     * 說明框自己最久還是 [STUCK_TIMEOUT_MS]；它到期時，那時排在後面的也一起結束（不會在說明框還開著時把系統畫面疊上去）。
     * 送出系統畫面、結束、讓位之後就不算在等了。
     */
    fun askingUser(ask: Ask) {
        val ok = synchronized(lock) {
            if (ask.finished || ask.sent || ask !in running) {
                false
            } else {
                ask.asking = true
                true
            }
        }
        if (ok) schedule()
    }

    /** 進行中的要求還在做事（送出前的核對要算很久的雜湊…）：不算卡住，排在後面的也先不算逾時 */
    fun beat() {
        synchronized(lock) {
            lastBeat = clock()
            lastProgress = lastBeat
        }
    }

    /**
     * 畫面在前面、排隊中的要求最晚等到什麼時候（鎖裡叫）。
     * 前面是 App 自己的說明框在等使用者按（[askingUser]）：不是隊伍卡住，照說明框自己的期限算（azu27 第八輪，Claude 小 3）
     */
    private fun queueDeadline(ask: Ask): Long {
        val notice = running.firstOrNull { it.asking && !it.sent && !it.finished && it.owner !in away }
        return if (notice != null) runDeadline(notice) else maxOf(ask.since, lastProgress) + QUEUE_TIMEOUT_MS
    }

    /** 畫面在前面、進行中的要求最晚等到什麼時候（鎖裡叫）；系統畫面開著的沒有期限 */
    private fun runDeadline(ask: Ask): Long = when {
        !ask.sent -> maxOf(ask.since, lastBeat) + STUCK_TIMEOUT_MS
        !ask.pausedSinceSent -> ask.sentAt + SENT_UNCOVERED_TIMEOUT_MS
        else -> Long.MAX_VALUE
    }

    /**
     * 輪到這個要求了，可是它的畫面不在前面（或還沒送出前畫面被切走）：讓位。放回隊伍最前面、不算結束，
     * 它的畫面回到前面（[ownerResumed]）才會再輪到，而且從頭開始（[Ask.start] 再叫一次：送出前的核對也重做）。
     * 已經送出的不能讓位（系統畫面已經開了）。
     */
    fun giveWay(ask: Ask) {
        synchronized(lock) {
            if (ask.finished || ask.sent || !running.remove(ask)) return
            ask.started = false
            ask.asking = false
            queue.add(0, ask)
            away.add(ask.owner)
        }
        pump()
    }

    /** 送出的畫面不在前面了（onPause）：系統畫面跳出來了，或使用者切走了。別的畫面排隊中的要求可以先走 */
    fun ownerPaused(owner: Any) {
        synchronized(lock) {
            away.add(owner)
            running.forEach {
                if (it.owner === owner) {
                    // 還沒送出的：記下這一輪離開過（它正在背景做的核對之後不能直接拿來送，見 checkStillGood）
                    if (it.sent) it.pausedSinceSent = true else it.left = true
                }
            }
        }
        pump()
    }

    /**
     * azu27 第八輪（Codex 第 1 項）：送出前在背景做的核對做完了（主執行緒叫）——核對的結果還能不能拿來送。
     * 這一輪開始之後，送出它的畫面離開過前面（使用者切到別的 App 又切回來）就不能：切走的那段時間，前面已經核對過的照片
     * 可能被別的 App 改過，而核對完的這一刻畫面「現在」在前面，只看現在在不在前面（[giveWay]）看不出來。
     * 不能用的話整個要求排回最前面、從頭再來（[Ask.start] 再叫一次：核對整個重做），回傳 false；呼叫的地方這一輪什麼都不要送。
     * 已經送出、已經結束的照舊回傳 true（之後的 [sending] 自己會擋）。
     */
    fun checkStillGood(ask: Ask): Boolean {
        val redo = synchronized(lock) {
            if (!ask.left || ask.finished || ask.sent || !running.remove(ask)) {
                false
            } else {
                ask.started = false
                ask.asking = false
                queue.add(0, ask)
                true
            }
        }
        if (redo) pump()
        return !redo
    }

    /**
     * 送出的畫面回到前面（onResume）。系統畫面的結果一定在 onResume 之前送到（onActivityResult），
     * 所以送出去、被蓋住過、現在回來了卻還沒結果，就是結果丟了（例如系統畫面沒有回傳就結束）：當成 UNKNOWN 結束，
     * 隊伍才不會一直卡著。刪除類的動作照 UNKNOWN 處理（兩份都留）。
     * 這個畫面還沒送出的要求，等待時間從現在重新算（不在前面的那段時間不算等太久）。
     */
    fun ownerResumed(owner: Any) {
        val lost = synchronized(lock) {
            away.remove(owner)
            val now = clock()
            queue.forEach { if (it.owner === owner) it.since = now }
            running.forEach { if (it.owner === owner && !it.sent) it.since = now }
            val l = running.filter { it.owner === owner && !it.finished && it.sent && it.pausedSinceSent }
            l.forEach { it.finished = true }
            running.removeAll(l)
            if (l.isNotEmpty()) lastProgress = now
            l
        }
        lost.forEach { deliver(it, Answer.UNKNOWN) }
        pump()
        schedule()
    }

    /** 要求自己結束（開始時發現不用問了 → YES；跳不出來、說明框按取消 → NO）。同一個要求第二次叫不算 */
    fun finish(ask: Ask, answer: Answer) {
        synchronized(lock) {
            if (ask.finished) return
            ask.finished = true
            ask.asking = false
            if (!running.remove(ask)) queue.remove(ask)
            lastProgress = clock()
        }
        deliver(ask, answer)
        pump()
    }

    /**
     * 送出要求的畫面被關掉了（onDestroy）：它已經送出的結果收不到了 → [Answer.UNKNOWN]（系統畫面可能還開著）；
     * 它還沒送出的（排隊中、說明框階段）→ [Answer.NO]（系統根本沒看到，取消是安全的）。
     */
    fun ownerGone(owner: Any) {
        val lost = ArrayList<Pair<Ask, Answer>>()
        synchronized(lock) {
            away.remove(owner)
            running.filter { it.owner === owner }.forEach {
                it.finished = true
                lost.add(it to if (it.sent) Answer.UNKNOWN else Answer.NO)
            }
            running.removeAll { it.owner === owner }
            queue.filter { it.owner === owner }.forEach {
                it.finished = true
                lost.add(it to Answer.NO)
            }
            queue.removeAll { it.owner === owner }
            if (lost.isNotEmpty()) lastProgress = clock()
        }
        lost.forEach { (a, ans) -> deliver(a, ans) }
        pump()
    }

    /**
     * 逾時檢查（App 裡由 [later] 排的定時叫；單元測試自己叫）。只看畫面在前面的要求：
     * - 在隊伍裡等了 [QUEUE_TIMEOUT_MS] 都輪不到、這段時間隊伍也完全沒有進展的 → UNKNOWN；
     * - 開始了 [STUCK_TIMEOUT_MS] 都沒送出、沒結束、也沒有動靜（[beat]）的 → UNKNOWN（之後它再想送出也送不出去，見 [sending]）；
     * - 送出後過了 [SENT_UNCOVERED_TIMEOUT_MS]、送出的畫面一直在前面沒被蓋住過（系統畫面根本沒跳出來）的 → UNKNOWN。
     * 畫面不在前面的不算逾時：排隊中的等畫面回來重新核對再送；系統畫面開著的，使用者還在看，結果回來或畫面回來時才結束。
     */
    fun tick() {
        val now = clock()
        val expired = ArrayList<Ask>()
        synchronized(lock) {
            nextTickAt = 0L
            val waited = queue.filter { it.owner !in away && now >= queueDeadline(it) }
            val stopped = running.filter { it.owner !in away && now >= runDeadline(it) }
            expired.addAll(waited)
            expired.addAll(stopped)
            expired.forEach { it.finished = true }
            queue.removeAll(waited)
            running.removeAll(stopped)
        }
        expired.forEach { deliver(it, Answer.UNKNOWN) }
        if (expired.isNotEmpty()) pump()
        schedule()
    }

    /** 排下一次逾時檢查：照最近的一個期限；已經排了更早的就不重複排 */
    private fun schedule() {
        val delay = synchronized(lock) {
            val now = clock()
            var nearest = Long.MAX_VALUE
            queue.forEach { if (it.owner !in away) nearest = minOf(nearest, queueDeadline(it)) }
            running.forEach { if (it.owner !in away) nearest = minOf(nearest, runDeadline(it)) }
            if (nearest == Long.MAX_VALUE) return
            val at = maxOf(nearest, now) + 50L
            if (nextTickAt > now && nextTickAt <= at) return
            nextTickAt = at
            at - now
        }
        later(delay) { tick() }
    }

    /** 沒有進行中、也沒有排隊的要求 */
    fun isIdle(): Boolean = synchronized(lock) { running.isEmpty() && queue.isEmpty() }

    /** 單元測試用：現在進行中的要求（畫面在前面的那個優先） */
    fun activeForTest(): Ask? = synchronized(lock) { running.firstOrNull { it.owner !in away } ?: running.firstOrNull() }

    /** 單元測試用：清空（App 模組的測試也會用） */
    fun resetForTest() {
        synchronized(lock) {
            queue.clear()
            running.clear()
            away.clear()
            lastProgress = 0L
            lastBeat = 0L
            nextTickAt = 0L
        }
        post = { it() }
        clock = { System.nanoTime() / 1_000_000L }
        later = { _, _ -> }
        numbers = memoryNumbers()
        reserved = { false }
        onLate = null
        onLateOther = null
    }

    private fun deliver(ask: Ask, answer: Answer) {
        post {
            try {
                ask.done(answer)
            } catch (e: Exception) {
                // 回呼自己的錯不能卡住整條隊伍（單元測試沒有 android.util.Log，這裡只印出來）
                e.printStackTrace()
            }
        }
    }

    private fun pump() {
        val next = synchronized(lock) {
            // 畫面在前面的要求還在進行：等它（同一時間只開一個系統畫面）
            if (running.any { it.owner !in away }) return
            // 照順序找第一個「畫面在前面」的；畫面不在前面的留在原位，不擋後面的
            val i = queue.indexOfFirst { it.owner !in away }
            if (i < 0) return
            queue.removeAt(i).also {
                running.add(it)
                it.since = clock()
                lastProgress = it.since
                // 新的一輪：之前離開過不算
                it.left = false
            }
        }
        post {
            // 排隊期間就被取消（畫面關掉、等太久）的不開始
            if (next.finished) return@post
            next.started = true
            try {
                next.start(next)
            } catch (e: Exception) {
                // 系統畫面已經送出去之後才出錯：結果不明（確認框可能還開著），不能當成「沒做」
                finish(next, if (next.sent) Answer.UNKNOWN else Answer.NO)
            }
        }
        schedule()
    }
}

/**
 * azu27 第七輪（原則 2）：系統畫面的請求碼＝要求的編號＋哪一種畫面。結果回來時從請求碼拆回編號，只認編號。
 * 範圍 0x1000～0xFFFF（startActivityForResult 只能用低 16 位元；App 其他固定的請求碼都在 0x1000 以下）。
 */
object AzuAskCode {
    enum class Screen { SD, OTG, ANDROID_DIR, TREE_SDK30, CREATE_SDK30, DELETE, TRASH, WRITE, RECOVERABLE, MANAGE_MEDIA }

    const val BASE = 0x1000
    private const val SLOTS = 16

    /** 編號的範圍 1～MAX_ID */
    const val MAX_ID = (0xFFFF - BASE) / SLOTS - 1

    fun make(id: Int, screen: Screen): Int = BASE + id * SLOTS + screen.ordinal

    fun isOurs(code: Int): Boolean = code >= BASE + SLOTS && code <= 0xFFFF && idOf(code) in 1..MAX_ID && screenOf(code) != null

    fun idOf(code: Int): Int = (code - BASE) / SLOTS

    fun screenOf(code: Int): Screen? = Screen.values().getOrNull((code - BASE) % SLOTS)

    /** azu27 第八輪（Codex 第 20 項）：這種系統畫面是哪一種要求送出的（結果回來時連種類也要對） */
    fun kindOf(screen: Screen): AzuSystemAsk.Kind = when (screen) {
        Screen.SD, Screen.OTG, Screen.ANDROID_DIR -> AzuSystemAsk.Kind.SAF
        Screen.TREE_SDK30 -> AzuSystemAsk.Kind.SAF_SDK30
        Screen.CREATE_SDK30 -> AzuSystemAsk.Kind.CREATE_DOCUMENT
        Screen.DELETE -> AzuSystemAsk.Kind.DELETE
        Screen.TRASH -> AzuSystemAsk.Kind.TRASH
        Screen.WRITE -> AzuSystemAsk.Kind.WRITE
        Screen.RECOVERABLE -> AzuSystemAsk.Kind.RECOVERABLE
        Screen.MANAGE_MEDIA -> AzuSystemAsk.Kind.MANAGE_MEDIA
    }

    /**
     * 晚到的結果算使用者按了什麼（azu27 第八輪）：選資料夾、建立文件的畫面要結果碼是 OK 而且真的帶回選到的東西才算允許；
     * 媒體管理權限的設定頁不回傳結果碼，一律不算允許（沒有要接著做的事）；其他照結果碼。
     */
    fun lateAnswer(screen: Screen, ok: Boolean, picked: Boolean): AzuSystemAsk.Answer = when (screen) {
        Screen.SD, Screen.OTG, Screen.ANDROID_DIR, Screen.TREE_SDK30, Screen.CREATE_SDK30 ->
            if (ok && picked) AzuSystemAsk.Answer.YES else AzuSystemAsk.Answer.NO
        Screen.MANAGE_MEDIA -> AzuSystemAsk.Answer.NO
        Screen.DELETE, Screen.TRASH, Screen.WRITE, Screen.RECOVERABLE -> if (ok) AzuSystemAsk.Answer.YES else AzuSystemAsk.Answer.NO
    }
}
