package org.fossify.gallery.azu

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.fossify.gallery.R
import java.io.File

/**
 * azu27 第六輪（原則 2；Codex 第 1、3 項，Claude 必修 1）：結算「丟回收桶還沒結算完」的那幾份（絕不刪任何一份）。
 *
 * azu27 第七輪（原則 1；Codex 第 1、21、22、23 項，Claude 建議 1）重寫了「什麼時候可以結算」：
 * 第六輪是「回到畫面、而且 App 的隊伍是空的」就結算——可是畫面被關掉時隊伍馬上就空了，系統確認框其實還開著；
 * 畫面重建、App 被砍掉再開，都會把還沒按的那張判成「重複」、解除保護，還提示使用者去刪回收桶那份。
 *
 * 現在每一筆照這個順序看（[verdict]）：
 * 1. **它的系統刪除請求可能還沒結束 → 等**（繼續保護、不結算、不提示）。請求確定結束只有這幾種證據（[requestOver]）：
 *    收到那個編號的結果（準時或晚到，請求檔已經刪掉）、根本沒送出過、重新開過機、
 *    或確認了「送出時的那個工作裡已經沒有系統畫面」（工作整個不在了、或裡面只剩這個 App 自己的畫面）而且之後又過了 10 分鐘。
 * 2. 回收桶那份不在了 → 沒有要保護的東西，拿掉紀錄。
 * 3. 原檔看不出在不在（記憶卡拔了、沒有完整的讀取權）→ 等。
 * 4. **原檔確定不在，而且回收桶那份的雜湊等於抄進去時記下的 → 結算成正常的回收桶項目**；雜湊不一樣 → 標成
 *    [AzuTrashJournal.State.DAMAGED]（繼續保護，只開放還原）並告訴使用者。
 * 5. 原檔確定在：原檔和回收桶那份的雜湊都等於記下的 → 才提示「多出一份可以刪」並拿掉紀錄；
 *    不一樣 → 拿掉紀錄，只說兩份都留著（不叫使用者刪任何一份）。
 *
 * 結算哪些：別的行程留下來的（App 被砍掉、手機重開），和這個行程裡流程已經結束的。這個行程裡流程還在跑的
 * （正在抄、在排隊等系統確認、等結果回來）不碰（[AzuTrashLock.isFlying]）。
 * 雜湊只在「可以結算」的那一刻才算，全部在背景執行緒。
 *
 * azu27 第八輪（Codex 第 5、7、8、28 項，Claude 建議修 1、小 6、小 7）：
 * - 「重新開過機」只認開機次數（兩邊都讀得到、而且不一樣）；不再拿手機時間推算。
 * - 第六輪測試版留下、沒有雜湊的舊紀錄（那一版沒有請求檔，看不出送過沒有），不管是「等刪原檔」還是「結果不明」，
 *   一律保護到重新開機（原本「等刪原檔」的直接結算：系統確認框還開著時被砍掉的就是這個狀態）。
 * - 確認系統畫面不在要**連續**兩次：中間有一次看不出來，先前記的時間就作廢（[Over.Forget]）。
 * - 要算的雜湊先在回收桶的鎖外面算好（[warm]）；鎖裡只確認檔案的大小、修改時間跟算的時候一樣才拿來用。
 *   原本整個在鎖裡算：幾 GB 的影片要讀很久，這段時間還原、清空、自動清理、別的丟入全部在等。
 * - 整個回收桶暫停時照實際原因講（[AzuTrashWhy]），用對話框；紀錄資料夾讀不到的隔一陣子自動再試。
 */
object AzuTrashReconcile {
    /** 送出時的那個工作現在的樣子：整個不在了／裡面只剩這個 App 自己的畫面／看不出來（可能還有系統畫面） */
    enum class TaskProbe { GONE, ONLY_OURS, UNKNOWN }

    enum class Verdict {
        /** 還不能結算：紀錄留著、繼續保護 */
        WAIT,

        /** 回收桶那份不在了：拿掉紀錄 */
        DROPPED,

        /** 原檔不在、回收桶那份完整：正常的回收桶項目 */
        NORMAL,

        /** 原檔不在、回收桶那份跟記下的不一樣 */
        DAMAGED,

        /** 兩份都在、內容一樣：回收桶那份是多出來的 */
        DUPLICATE,

        /** 兩份都在、內容不一樣（或比不出來）：兩份都留 */
        DIFFERENT,
    }

    /** 結算時看得到的東西（單元測試換成假的） */
    class World(
        /** 這次開機的次數（讀不到 −1）、開機後經過的毫秒 */
        val bootNow: Int,
        val elapsedNow: Long,
        val probe: (taskId: Int) -> TaskProbe,
        val source: (AzuTrashJournal.Entry) -> AzuTrashBatch.Presence,
        val sourceStat: (String) -> AzuTrashBatch.Stat?,
        val trashExists: (String) -> Boolean,
        val sourceSha: (AzuTrashJournal.Entry) -> String?,
        val trashSha: (AzuTrashJournal.Entry) -> String?,
        /** 第六輪測試版留下的舊紀錄沒有雜湊：只能把兩份逐位元組比一次 */
        val sameBytes: (AzuTrashJournal.Entry) -> Boolean = { false },
        /** 回收桶那份現在的大小、修改時間（不在是 null） */
        val trashStat: (String) -> AzuTrashBatch.Stat? = { p -> File(p).takeIf { it.isFile }?.let { AzuTrashBatch.Stat(it.length(), it.lastModified()) } },
    ) {
        /** 同一個世界，換掉幾個看法（[settle] 用：同一輪裡每個工作只探一次、算好的雜湊拿來用） */
        internal fun with(
            probe: (Int) -> TaskProbe = this.probe,
            sourceSha: (AzuTrashJournal.Entry) -> String? = this.sourceSha,
            trashSha: (AzuTrashJournal.Entry) -> String? = this.trashSha,
        ) = World(bootNow, elapsedNow, probe, source, sourceStat, trashExists, sourceSha, trashSha, sameBytes, trashStat)
    }

    class Done(
        val duplicates: List<AzuTrashJournal.Entry>,
        val different: List<AzuTrashJournal.Entry>,
        val damaged: List<AzuTrashJournal.Entry>,
        val normal: List<AzuTrashJournal.Entry>,
        val dropped: List<AzuTrashJournal.Entry>,
        val waiting: List<AzuTrashJournal.Entry>,
        /** 有紀錄在等「確認系統畫面不在之後再過 10 分鐘」：到時候要再結算一次 */
        val recheckInMs: Long?,
    ) {
        val settled: List<AzuTrashJournal.Entry> get() = duplicates + different + normal + dropped
    }

    /** 這次可以結算的紀錄：別的行程的，或這個行程裡流程已經結束的 */
    fun pick(entries: List<AzuTrashJournal.Entry>, token: String, flying: (String) -> Boolean): List<AzuTrashJournal.Entry> =
        entries.filter { it.token != token || !flying(it.op) }

    /** [requestOver] 的結果：確定結束了／還不能確定／剛確認系統畫面不在（要記下時間，之後再過 [AzuTrashJournal.MARGIN_MS] 才算） */
    sealed class Over {
        object Yes : Over()
        object No : Over()
        class NoteGone(val requestId: Int, val at: Long) : Over()

        /** 已經確認系統畫面不在，再等這麼久 */
        class Soon(val inMs: Long) : Over()

        /** 先前記過「確認系統畫面不在」，這次卻看不出來了：記的時間作廢，之後要重新連續確認（azu27 第八輪 Codex 第 7 項） */
        class Forget(val requestId: Int) : Over()
    }

    /**
     * 這一筆的系統刪除請求確定結束了嗎。[request] 是還掛著、管這一張的請求（沒有＝沒送過，或已經確定結束、請求檔刪掉了）。
     * [recordBoot] 這一筆紀錄是第幾次開機寫的（[AzuTrashJournal.bootOf]；不知道 −1）——只有沒有雜湊的舊紀錄會用到。
     */
    fun requestOver(e: AzuTrashJournal.Entry, request: AzuTrashJournal.Request?, w: World, recordBoot: Int = -1): Over {
        val margin = AzuTrashJournal.MARGIN_MS
        if (request == null) {
            // 有雜湊的（第七輪以後寫的）：請求檔是送出之前寫的，沒有請求檔＝沒送過，或那個請求已經確定結束
            if (e.sha.isNotEmpty()) return Over.Yes
            // 第六輪測試版留下的舊紀錄（沒有雜湊）：那一版沒有請求檔，「等刪原檔」和「結果不明」都看不出送過沒有
            // （系統確認框開著時 App 被砍掉，留下的就是「等刪原檔」）。一律當成送過：證明重新開過機才算結束
            return if (recordBoot >= 0 && w.bootNow >= 0 && recordBoot != w.bootNow) Over.Yes else Over.No
        }
        // 重新開過機：那時候的系統確認框不可能還開著。只認開機次數（兩邊都讀得到、而且不一樣）；
        // 讀不到就是證明不了——不拿手機時間推算（時間被調快、自動校時都會被當成重新開過機）
        if (request.boot >= 0 && w.bootNow >= 0 && request.boot != w.bootNow) return Over.Yes
        // 送出時不在這個 App 自己的工作裡（從別的 App 開進來的畫面）：看不到那個工作，只能等結果或重新開機
        if (request.task < 0) return Over.No
        return when (w.probe(request.task)) {
            // 看不出來：先前記的「確認不在」作廢（要連續兩次都確認不在才算）
            TaskProbe.UNKNOWN -> if (request.goneAt > 0L) Over.Forget(request.id) else Over.No
            TaskProbe.GONE, TaskProbe.ONLY_OURS -> when {
                // 第一次確認系統畫面不在：先記下時間。使用者可能剛按了允許、系統還在背景刪，所以再等一段時間、再確認一次才算
                request.goneAt <= 0L || request.goneAt > w.elapsedNow -> Over.NoteGone(request.id, w.elapsedNow)
                w.elapsedNow - request.goneAt >= margin -> Over.Yes
                else -> Over.Soon(margin - (w.elapsedNow - request.goneAt))
            }
        }
    }

    /** 一筆紀錄現在怎麼結算（不改任何東西；[over] 是 [requestOver] 的結果） */
    fun verdict(e: AzuTrashJournal.Entry, over: Over, w: World): Verdict {
        if (over !is Over.Yes) return Verdict.WAIT
        val trash = try {
            w.trashExists(e.trash)
        } catch (ex: Exception) {
            return Verdict.WAIT // 看不出來：紀錄留著，下次再看
        }
        if (!trash) return Verdict.DROPPED
        val seen = try {
            w.source(e)
        } catch (ex: Exception) {
            AzuTrashBatch.Presence.UNKNOWN
        }
        // 看不出原檔在不在（只允許存取部分相片…），但系統自己說這一張刪了（晚到的結果是「允許」）：照不在了算。
        // 看得到原檔的時候照看到的算（系統說允許、那一張卻沒刪掉的情況）
        val source = if (seen == AzuTrashBatch.Presence.UNKNOWN && e.gone) AzuTrashBatch.Presence.ABSENT else seen
        return when (source) {
            AzuTrashBatch.Presence.UNKNOWN -> Verdict.WAIT
            AzuTrashBatch.Presence.ABSENT -> when {
                // 第六輪測試版留下、沒有雜湊的舊紀錄：沒有東西可以比
                e.sha.isEmpty() -> Verdict.NORMAL
                // 已經標成「對不上」的也重算：上次如果只是一時讀不出來，這次對得上就恢復成正常項目
                safe { w.trashSha(e) } == e.sha -> Verdict.NORMAL
                else -> Verdict.DAMAGED
            }

            AzuTrashBatch.Presence.PRESENT -> {
                val same = if (e.sha.isEmpty()) {
                    safe { w.sameBytes(e) } == true
                } else {
                    val before = safe { w.sourceStat(e.source) }
                    before != null && safe { w.sourceSha(e) } == e.sha && safe { w.trashSha(e) } == e.sha && safe { w.sourceStat(e.source) } == before
                }
                if (same) Verdict.DUPLICATE else Verdict.DIFFERENT
            }
        }
    }

    private fun <T> safe(block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        null
    }

    /**
     * 照實際狀態結算 [pick] 出來的紀錄。每一筆在 [inLock]（回收桶的鎖）裡看、改紀錄：
     * [requestOf] 還掛著、管這一張的系統請求；[noteGone] 記下「確認系統畫面不在」的時間；[closeRequest] 請求確定結束了；
     * [remove] 拿掉紀錄；[markDamaged] 標成回收桶那份對不上；[forget] 原檔確定不在了（清 App 日期表原路徑那筆）。
     */
    fun settle(
        entries: List<AzuTrashJournal.Entry>,
        w: World,
        inLock: (() -> Unit) -> Unit,
        requestOf: (String) -> AzuTrashJournal.Request?,
        noteGone: (Int, Long) -> Unit,
        closeRequest: (Int) -> Unit,
        remove: (AzuTrashJournal.Entry) -> Unit,
        markDamaged: (AzuTrashJournal.Entry) -> Unit,
        forget: (AzuTrashJournal.Entry) -> Unit = {},
        current: (String) -> AzuTrashJournal.Entry? = { op -> entries.firstOrNull { it.op == op } },
        bootOf: (String) -> Int = { -1 },
    ): Done {
        // 同一輪裡每個工作只探一次（鎖外面先看一次、鎖裡再看一次，要是同一個答案）
        val probes = HashMap<Int, TaskProbe>()
        val world = w.with(probe = { id -> probes.getOrPut(id) { w.probe(id) } })
        val duplicates = ArrayList<AzuTrashJournal.Entry>()
        val different = ArrayList<AzuTrashJournal.Entry>()
        val damaged = ArrayList<AzuTrashJournal.Entry>()
        val normal = ArrayList<AzuTrashJournal.Entry>()
        val dropped = ArrayList<AzuTrashJournal.Entry>()
        val waiting = ArrayList<AzuTrashJournal.Entry>()
        var recheck: Long? = null
        fun soon(ms: Long) {
            recheck = minOf(recheck ?: Long.MAX_VALUE, ms)
        }
        entries.forEach { listed ->
            // 要算雜湊的先在鎖外面算好（大檔要讀很久）；鎖裡照樣重新看一次，算好的值對得上才用
            val ready = warm(listed, world, requestOf, bootOf, current)
            inLock {
                // 進鎖之後照現在的紀錄看（排隊等鎖的時候可能已經被別的流程結算掉、或狀態改了）
                val e = current(listed.op) ?: return@inLock
                val request = requestOf(e.op)
                val over = requestOver(e, request, ready, bootOf(e.op))
                when (over) {
                    is Over.NoteGone -> {
                        noteGone(over.requestId, over.at)
                        soon(AzuTrashJournal.MARGIN_MS)
                    }

                    // 這次看不出來：先前記的時間清掉（0＝沒確認過）
                    is Over.Forget -> noteGone(over.requestId, 0L)
                    is Over.Soon -> soon(over.inMs)
                    // 這個請求確定結束了：請求檔收掉（它管的其他幾張之後就不用再查一次）。
                    // 這一筆自己能不能結算是另一回事（原檔看不出在不在的，紀錄照樣留著等）
                    is Over.Yes -> if (request != null) closeRequest(request.id)
                    else -> {}
                }
                when (verdict(e, over, ready)) {
                    Verdict.WAIT -> waiting.add(e)
                    Verdict.DROPPED -> {
                        remove(e)
                        dropped.add(e)
                    }

                    Verdict.NORMAL -> {
                        forget(e)
                        remove(e)
                        normal.add(e)
                    }

                    Verdict.DAMAGED -> {
                        // 第一次發現才通知（已經標過的不重複提示）
                        if (e.state != AzuTrashJournal.State.DAMAGED) {
                            markDamaged(e)
                            damaged.add(e)
                        }
                    }

                    Verdict.DUPLICATE -> {
                        remove(e)
                        duplicates.add(e)
                    }

                    Verdict.DIFFERENT -> {
                        remove(e)
                        different.add(e)
                    }
                }
            }
        }
        return Done(duplicates, different, damaged, normal, dropped, waiting, recheck)
    }

    /**
     * azu27 第八輪（Claude 小 7）：[listed] 這一筆現在如果輪得到結算，先把要用的雜湊算好（在回收桶的鎖外面叫；不改任何東西），
     * 回傳「算好的值還對得上就拿來用」的 [World]：算的時候記下檔案的大小、修改時間，之後（鎖裡）問雜湊的那一刻檔案還是
     * 那個大小、修改時間才給算好的值，不然當場重算。這一筆還不能結算、是沒有雜湊的舊紀錄、看的時候出錯：回傳原本的 [w]。
     */
    internal fun warm(
        listed: AzuTrashJournal.Entry,
        w: World,
        requestOf: (String) -> AzuTrashJournal.Request?,
        bootOf: (String) -> Int,
        current: (String) -> AzuTrashJournal.Entry?,
    ): World {
        val e = safe { current(listed.op) } ?: return w
        if (e.sha.isEmpty()) return w
        if (safe { requestOver(e, requestOf(e.op), w, bootOf(e.op)) } !is Over.Yes) return w
        if (safe { w.trashExists(e.trash) } != true) return w
        val seen = safe { w.source(e) } ?: return w
        val source = if (seen == AzuTrashBatch.Presence.UNKNOWN && e.gone) AzuTrashBatch.Presence.ABSENT else seen
        if (source == AzuTrashBatch.Presence.UNKNOWN) return w
        val trashAt = safe { w.trashStat(e.trash) }
        val trashSha = if (trashAt == null) null else safe { w.trashSha(e) }
        val sourceAt = if (source == AzuTrashBatch.Presence.PRESENT) safe { w.sourceStat(e.source) } else null
        val sourceSha = if (sourceAt == null) null else safe { w.sourceSha(e) }
        return w.with(
            sourceSha = { x -> if (x.op == e.op && sourceAt != null && w.sourceStat(x.source) == sourceAt) sourceSha else w.sourceSha(x) },
            trashSha = { x -> if (x.op == e.op && trashAt != null && w.trashStat(x.trash) == trashAt) trashSha else w.trashSha(x) },
        )
    }

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** 這個行程已經講過的暫停原因（原因變了會再講一次） */
    private val pauseTold = java.util.concurrent.atomic.AtomicReference<AzuTrashJournal.Pause?>(null)

    /** 上次重試讀紀錄資料夾的時間（開機後經過的毫秒） */
    @Volatile
    private var retriedAt = 0L

    /** 紀錄資料夾讀不到的時候，隔多久再試一次 */
    const val RETRY_EVERY_MS = 30_000L

    /** 現在該不該再試一次（純判斷）：沒試過、或離上次試已經超過 [every]；時間倒退（不可能）也試 */
    fun shouldRetry(now: Long, last: Long, every: Long = RETRY_EVERY_MS): Boolean = last <= 0L || now < last || now - last >= every

    /** 這個行程裡已經重算過、還是「對不上」的那幾筆：不用每次回到畫面都整份重讀（下次開 App 會再看一次） */
    private val damagedChecked: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    /** 現在輪得到結算的紀錄 */
    private fun candidates(): List<AzuTrashJournal.Entry> =
        pick(AzuTrashJournal.all(), AzuSafeWrite.processToken) { AzuTrashLock.isFlying(it) }
            .filter { !(it.state == AzuTrashJournal.State.DAMAGED && it.op in damagedChecked) }

    /**
     * 編號 [id] 的系統刪除確認晚到的結果（那個要求早就當成結果不明結束了；主執行緒叫）：
     * 那個請求確定結束了，請求檔收掉，它管的那幾張可以照實際狀態結算了。
     */
    fun lateResult(context: Context, id: Int, answer: org.fossify.commons.helpers.AzuSystemAsk.Answer) {
        val app = context.applicationContext
        Thread {
            try {
                noteLate(id, answer)
            } catch (ignored: Exception) {
            }
            kick(app)
        }.start()
    }

    /**
     * [lateResult] 記帳的那一步（背景執行緒；單元測試直接叫）：回傳那個請求原本是不是還掛著、這次收掉了。
     * - 「允許」：先在它管的每一筆紀錄上記下「系統說這一張刪了」（[AzuTrashJournal.Entry.gone]），再收掉請求檔。
     * - 「取消」：收掉請求檔。
     * - 「結果不明」不是結果：請求檔留著。
     */
    fun noteLate(id: Int, answer: org.fossify.commons.helpers.AzuSystemAsk.Answer): Boolean = AzuTrashLock.withLock {
        if (answer == org.fossify.commons.helpers.AzuSystemAsk.Answer.YES) AzuTrashJournal.requestOps(id).forEach { AzuTrashJournal.setGone(it) }
        if (answer != org.fossify.commons.helpers.AzuSystemAsk.Answer.UNKNOWN) AzuTrashJournal.closeRequest(id) else false
    }

    @Volatile
    private var running = false

    @Volatile
    private var again = false

    @Volatile
    private var recheckPosted = false

    /** 單元測試用：像 App 重開（這個行程記在記憶體裡的東西都清掉） */
    fun resetForTest() {
        damagedChecked.clear()
        pauseTold.set(null)
        retriedAt = 0L
    }

    /**
     * 有事才做：畫面回到前面、晚到的系統結果進來、一次丟回收桶的流程結束、等 10 分鐘到了，都叫這個（哪個執行緒都可以）。
     * 沒有可以結算的紀錄什麼都不做（不開執行緒）；已經在跑的話，跑完再跑一次。
     */
    fun kick(context: Context) {
        val app = context.applicationContext
        synchronized(this) {
            if (running) {
                again = true
                return
            }
            // 有讀不懂的紀錄、紀錄資料夾讀不到：不知道哪一個系統請求還掛著、管哪幾張，一筆都不結算（整個回收桶暫停）
            if (AzuTrashJournal.brokenCount() > 0) return
            if (candidates().isEmpty()) return
            running = true
        }
        Thread {
            while (true) {
                try {
                    runOnce(app)
                } catch (ignored: Exception) {
                }
                synchronized(this) {
                    if (!again) {
                        running = false
                        return@Thread
                    }
                    again = false
                }
            }
        }.start()
    }

    private val nothing = Done(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), null)

    /**
     * 照 [w] 看到的狀態，把現在輪得到的紀錄結算一次（背景執行緒；App 和單元測試跑同一個）。
     * 有讀不懂的紀錄、紀錄資料夾讀不到時一筆都不結算：不知道哪一個系統請求還掛著、管哪幾張（整個回收桶暫停）。
     * [forget]：原檔確定不在了（清 App 日期表原路徑那筆）。
     */
    fun settleNow(w: World, forget: (AzuTrashJournal.Entry) -> Unit): Done {
        if (AzuTrashJournal.brokenCount() > 0) return nothing
        val candidates = candidates()
        if (candidates.isEmpty()) return nothing
        val done = settle(
            candidates,
            w,
            inLock = { block -> AzuTrashLock.withLock(block) },
            requestOf = { AzuTrashJournal.requestOf(it) },
            noteGone = { id, at -> AzuTrashJournal.noteGone(id, at) },
            closeRequest = { AzuTrashJournal.closeRequest(it) },
            remove = { AzuTrashLock.clearPending(it.op) },
            markDamaged = { AzuTrashLock.markDamaged(it.op) },
            forget = forget,
            current = { AzuTrashJournal.get(it) },
            bootOf = { AzuTrashJournal.bootOf(it) },
        )
        AzuTrashJournal.all().forEach { if (it.state == AzuTrashJournal.State.DAMAGED) damagedChecked.add(it.op) }
        return done
    }

    private fun runOnce(app: Context) {
        val before = AzuTrashJournal.count()
        val done = settleNow(AzuTrashWorld.of(app)) { AzuTrashWorld.forgetAppDate(app, it.source) }
        if (done === nothing) return
        android.util.Log.i(
            "AzuTrash",
            "結算：原本 $before 筆，多一份 ${done.duplicates.size}、內容不同 ${done.different.size}、對不上 ${done.damaged.size}、" +
                "正常 ${done.normal.size}、回收桶那份不在 ${done.dropped.size}、還要等 ${done.waiting.size}"
        )
        val lines = ArrayList<String>()
        if (done.duplicates.isNotEmpty()) lines.add(app.getString(R.string.azu_bin_unsure_settled, done.duplicates.size))
        if (done.different.isNotEmpty()) lines.add(app.getString(R.string.azu_bin_settled_different, done.different.size))
        if (done.damaged.isNotEmpty()) lines.add(app.getString(R.string.azu_bin_copy_damaged, done.damaged.size))
        // azu27 第八輪（Codex 第 28 項）：結算的結果字多、要使用者自己決定怎麼處理，改用對話框
        // （一閃而過的提示在 Android 12 以上會被截短，後半句「請自己確認後再決定」看不到）
        if (lines.isNotEmpty()) AzuNotice.postDialog(lines.joinToString("\n\n"))
        val wait = done.recheckInMs
        if (wait != null && !recheckPosted) {
            recheckPosted = true
            main.postDelayed({
                recheckPosted = false
                kick(app)
            }, wait + 5_000L)
        }
    }

    /** 畫面 onResume 叫（主執行緒）：只看記憶體裡的數字，有事才開背景執行緒 */
    fun onResume(context: Context) {
        val pause = AzuTrashJournal.pause()
        if (pause != null) {
            val app = context.applicationContext
            // 整個回收桶暫停中：這個行程講一次（原因變了再講一次），照實際原因講。
            // azu27 第八輪（Codex 第 28 項）：改用對話框（原本是一閃而過的提示，Android 12 以上還會被截短，最重要的「怎麼恢復」看不到）
            if (pauseTold.getAndSet(pause) != pause) AzuNotice.postDialog(app.getString(AzuTrashWhy.textOf(AzuTrashWhy.ofPause(pause))))
            // 紀錄資料夾讀不到的：隔一陣子再試一次（儲存空間一時出錯，之後好了就恢復）
            if (pause == AzuTrashJournal.Pause.DIR) retryLater(app)
            return
        }
        pauseTold.set(null)
        if (AzuTrashJournal.count() == 0) return
        kick(context)
    }

    private fun retryLater(app: Context) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!shouldRetry(now, retriedAt)) return
        retriedAt = now
        Thread {
            try {
                if (AzuTrashJournal.retry()) kick(app)
            } catch (ignored: Exception) {
            }
        }.start()
    }
}
