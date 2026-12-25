package org.fossify.commons.helpers

/**
 * azu27 第六輪（原則 1；Codex 第 1、3、14 項，Claude 必修 1）：要等系統確認的動作（刪除確認框、資料夾授權、建立文件、
 * 丟系統垃圾桶、寫入請求）整個 App 同一時間只送一個：排隊，前一個有結果了才送下一個。
 *
 * 原本這些共用一兩格回呼，新的要求進來就把舊的換掉、並通知舊的「沒成」。可是舊的系統確認框其實還開著，
 * 使用者之後按「允許」系統照樣刪原檔；App 卻已經當成沒刪，把回收桶那份刪了——兩份都沒了。
 * 現在不再有「換掉舊的」這件事：第二個要求排在後面，第一個的結果回來（或它的畫面被關掉）才輪到它。
 *
 * 結果三種：
 * - [Answer.YES]：系統／使用者同意了。
 * - [Answer.NO]：確定沒做（按取消、選錯資料夾、確認框跳不出來、還沒送出就因為畫面關掉而取消）。
 * - [Answer.UNKNOWN]：已經送給系統，但結果收不到了（送出要求的畫面被關掉）。刪除類的動作遇到它要當成
 *   「可能刪了、也可能沒刪」：兩份都留，之後照實際檔案狀態結算，絕不能當成「沒刪」去撤回。
 *
 * 執行緒：[submit]、[answer]、[finish]、[ownerGone] 哪個執行緒叫都可以；開始動作和結果回呼一律交給 [post]
 * （App 裡是主執行緒的 Handler，單元測試是直接執行），而且不在鎖裡叫，回呼裡可以再送新的要求。
 */
object AzuSystemAsk {
    enum class Kind { SAF, SAF_SDK30, CREATE_DOCUMENT, DELETE, TRASH, WRITE, RECOVERABLE }

    enum class Answer { YES, NO, UNKNOWN }

    /** 一個排隊中的要求。[owner] 是送出它的畫面（Activity）；結果只會回報一次 */
    class Ask internal constructor(
        val owner: Any,
        val kind: Kind,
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
    }

    private val lock = Any()
    private val queue = ArrayDeque<Ask>()
    private var active: Ask? = null

    /** 開始動作、送結果用的執行方式（App 啟動時換成「丟給主執行緒」，見 BaseSimpleActivity） */
    @Volatile
    var post: (() -> Unit) -> Unit = { it() }

    /** 排一個要求；輪到它時在 [post] 上叫 [start]（[start] 要負責讓它結束：送出系統畫面等結果，或自己叫 [finish]） */
    fun submit(owner: Any, kind: Kind, start: (Ask) -> Unit, done: (Answer) -> Unit): Ask {
        val ask = Ask(owner, kind, start, done)
        synchronized(lock) { queue.addLast(ask) }
        pump()
        return ask
    }

    /**
     * 系統畫面的結果回來了（onActivityResult）：[owner] 現在進行中的那個、種類是 [kinds] 之一，才算它的結果。
     * 對不上（例如畫面重建後才收到、早就當成 UNKNOWN 結算過）回傳 false，什麼都不做。
     */
    fun answer(owner: Any, kinds: Set<Kind>, answer: Answer): Boolean {
        val ask = synchronized(lock) {
            val a = active
            if (a == null || a.finished || a.owner !== owner || a.kind !in kinds || !a.started) return false
            a.finished = true
            active = null
            a
        }
        deliver(ask, answer)
        pump()
        return true
    }

    /**
     * 馬上要打開系統畫面了（startActivityForResult 之前叫）；送出前要先確認 [Ask.finished] 還是 false。
     * 系統畫面只在送出的畫面在前面時才打開（見 BaseSimpleActivity：不在前面就等 onResume 再開），
     * 所以送出後一定會先被蓋住（onPause），結果回來（onActivityResult）一定在畫面回來（onResume）之前。
     */
    fun markSent(ask: Ask) {
        ask.sent = true
        ask.pausedSinceSent = false
    }

    /**
     * [owner] 進行中、種類是 [kinds] 之一的那個要送出系統畫面了（說明框按「確定」之後打開選擇畫面、選錯資料夾重開一次）。
     * 對不上（已經結束了，例如畫面關掉）回傳 false，這時不要再打開系統畫面。
     */
    fun sending(owner: Any, kinds: Set<Kind>): Boolean = synchronized(lock) {
        val a = active
        if (a == null || a.finished || a.owner !== owner || a.kind !in kinds) return false
        a.sent = true
        a.pausedSinceSent = false
        true
    }

    /** 送出的畫面被蓋住（onPause）：系統畫面跳出來了 */
    fun ownerPaused(owner: Any) {
        synchronized(lock) { active?.takeIf { it.owner === owner && it.sent }?.pausedSinceSent = true }
    }

    /**
     * 送出的畫面回到前面（onResume）。系統畫面的結果一定在 onResume 之前送到（onActivityResult），
     * 所以送出去、被蓋住過、現在回來了卻還沒結果，就是結果丟了（例如系統畫面沒有回傳就結束）：當成 UNKNOWN 結束，
     * 隊伍才不會一直卡著。刪除類的動作照 UNKNOWN 處理（兩份都留）。
     */
    fun ownerResumed(owner: Any) {
        val lost = synchronized(lock) {
            val a = active
            if (a == null || a.finished || a.owner !== owner || !a.sent || !a.pausedSinceSent) return
            a.finished = true
            active = null
            a
        }
        deliver(lost, Answer.UNKNOWN)
        pump()
    }

    /** 要求自己結束（開始時發現不用問了 → YES；跳不出來、說明框按取消 → NO）。同一個要求第二次叫不算 */
    fun finish(ask: Ask, answer: Answer) {
        synchronized(lock) {
            if (ask.finished) return
            ask.finished = true
            if (active === ask) active = null else queue.remove(ask)
        }
        deliver(ask, answer)
        pump()
    }

    /**
     * 送出要求的畫面被關掉了（onDestroy）：它進行中的那個結果收不到了 → [Answer.UNKNOWN]（系統畫面可能還開著）；
     * 它還在排隊、沒送出的 → [Answer.NO]（系統根本沒看到，取消是安全的）。
     */
    fun ownerGone(owner: Any) {
        val lost = ArrayList<Pair<Ask, Answer>>()
        synchronized(lock) {
            active?.takeIf { it.owner === owner }?.let {
                it.finished = true
                active = null
                lost.add(it to if (it.sent) Answer.UNKNOWN else Answer.NO)
            }
            val iterator = queue.iterator()
            while (iterator.hasNext()) {
                val a = iterator.next()
                if (a.owner === owner) {
                    iterator.remove()
                    a.finished = true
                    lost.add(a to Answer.NO)
                }
            }
        }
        lost.forEach { (a, ans) -> deliver(a, ans) }
        pump()
    }

    /** 沒有進行中、也沒有排隊的要求（這時候沒有任何系統確認框是這個 App 開的） */
    fun isIdle(): Boolean = synchronized(lock) { active == null && queue.isEmpty() }

    /** 單元測試用：現在進行中的要求 */
    fun activeForTest(): Ask? = synchronized(lock) { active }

    /** 單元測試用：清空（App 模組的測試也會用） */
    fun resetForTest() {
        synchronized(lock) {
            queue.clear()
            active = null
        }
        post = { it() }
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
            if (active != null || queue.isEmpty()) return
            queue.removeFirst().also { active = it }
        }
        post {
            // 排隊期間就被取消（畫面關掉）的不開始
            if (next.finished) return@post
            next.started = true
            try {
                next.start(next)
            } catch (e: Exception) {
                // 系統畫面已經送出去之後才出錯：結果不明（確認框可能還開著），不能當成「沒做」
                finish(next, if (next.sent) Answer.UNKNOWN else Answer.NO)
            }
        }
    }
}
