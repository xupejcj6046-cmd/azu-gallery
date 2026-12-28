package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.After
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * azu27 第十六輪：記憶卡交換（存檔 [AzuSafeWrite.replaceInDocs]＋救回 [AzuSafeWrite.recoverSafIn]）的窮舉測試，補 Codex 抽查第十五輪
 * 指出的盲點（決策紀錄「第十六輪審查修正（一）」）。跟 [AzuSafRound15Test] 的差別：
 * - 每個檔帶「身分」（[Tag]：原圖、編輯成果、沒寫完的、別人的、換上之後壞掉的），跟著改名走。所有檢查照身分和份數做，
 *   不照雜湊、不轉成集合——原圖和編輯成果位元組相同（[Swap.same]）也查得出放錯日期、少一份。
 * - 假的記憶卡記下程式自己整份讀完了哪些檔（[Card.readBack]）。刪任何一份、收尾任何一份之前，程式一定自己讀回過，測試不代讀。
 * - 存檔這一半也查（[interruptedSave]）：已驗證的暫存檔不能刪；核對不了不能回成功、不能寫時間、不能通知「寫好了」；
 *   存檔階段寫下的修改時間也要對（不拿中斷現場的時間當成允許值）。
 * - 存檔的故障多了：改名真的被拒絕、改名實際改成別名、某一次查不出在不在、換上之後讀不到／內容壞掉、原圖讀不到、紀錄補記不進去。
 * - 救回的現場多了：暫存檔被別的程式清掉、第一次開 App 之後才有人把檔放進原本的位置、
 *   第一次開 App 之後的紀錄（已經有救回計畫那一行）逐行、逐欄破壞。
 * - 救回的故障多了：只有第一次改名被拒絕、改名改成別名、收尾途中被砍掉、紀錄寫不進去、一直改不了名、紀錄一直寫不進去。
 * - 假的媒體庫（[combo] 的 media）：收尾成功的值寫進去，別人的檔那一筆從頭到尾不能變。
 */
@RunWith(Parameterized::class)
class AzuSafRound16Test(private val swap: Swap) {

    enum class Tag(val text: String) { ORIG("原圖"), NEW("編輯成果"), PARTIAL("沒寫完的"), THEIRS("別人的"), BROKEN("換上之後壞掉的") }

    /** 一種「存檔怎麼出事」。[same]：原圖和編輯成果位元組相同（另存蓋過內容一樣、日期不同的另一張） */
    data class Swap(val existed: Boolean, val same: Boolean, val stop: Stop) {
        override fun toString() = (if (existed) "蓋過原檔" else "另存新檔") + (if (same) "（內容跟原圖相同）" else "") + "，" + stop
    }

    sealed class Stop {
        object None : Stop() {
            override fun toString() = "沒出事"
        }

        data class BeforeMutation(val n: Int) : Stop() {
            override fun toString() = "第 $n 個檔案動作之前被砍掉"
        }

        data class AfterMutation(val n: Int) : Stop() {
            override fun toString() = "第 $n 個檔案動作做完就被砍掉"
        }

        data class MidWrite(val bytes: Int) : Stop() {
            override fun toString() = "暫存檔寫了 $bytes 個位元組時被砍掉"
        }

        data class FalseRename(val n: Int) : Stop() {
            override fun toString() = "第 $n 次改名誤報失敗"
        }

        data class RefuseRename(val n: Int) : Stop() {
            override fun toString() = "第 $n 次改名被拒絕"
        }

        data class RefuseFrom(val n: Int) : Stop() {
            override fun toString() = "第 $n 次起改名都被拒絕"
        }

        data class AliasRename(val n: Int) : Stop() {
            override fun toString() = "第 $n 次改名實際改成別名"
        }

        object UnreadableAfterSwap : Stop() {
            override fun toString() = "換上之後讀不到目標"
        }

        object CorruptAfterSwap : Stop() {
            override fun toString() = "換上之後目標的內容壞掉"
        }

        data class UnseenAt(val k: Int) : Stop() {
            override fun toString() = "第 $k 次查在不在時查不出來"
        }

        object OrigUnreadable : Stop() {
            override fun toString() = "原圖讀不到"
        }

        object ReadyNotSaved : Stop() {
            override fun toString() = "新內容的雜湊補記不進紀錄"
        }
    }

    /** 救回之前的現場另外動了什麼 */
    enum class Tweak(val text: String) {
        NONE("現場沒變"),
        SAME("原本的位置別人放了一模一樣的"),
        OTHER("原本的位置別人放了不一樣的"),
        SAME_LATER("第一次開 App 之後，原本的位置別人放了一模一樣的"),
        OTHER_LATER("第一次開 App 之後，原本的位置別人放了不一樣的"),
        TMP_GONE("暫存檔被別的程式清掉"),
        TMP_GONE_SAME_LATER("暫存檔被別的程式清掉；第一次開 App 之後，原本的位置別人放了一模一樣的"),
    }

    /** [always]：每次開 App 都這樣；[stuck]：已知問題 B3（沒有上限，每次開 App 都再試），只查不掉檔、不寫錯日期、不重複通知 */
    enum class Fault(val text: String, val always: Boolean = false, val stuck: Boolean = false) {
        NONE("第一次開 App 正常"),
        UNREADABLE("第一次開 App 全部讀不到"),
        ASIDE_UNREADABLE("第一次開 App 改名留著的檔讀不到"),
        FALSE_RENAME("第一次開 App 改名都誤報失敗"),
        REFUSE_RENAME("第一次開 App 改名都被拒絕"),
        REFUSE_FIRST("第一次開 App 只有第一次改名被拒絕"),
        ALIAS_FIRST("第一次開 App 第一次改名實際改成別名"),
        SETTLE_THROWS("第一次開 App 收尾出錯"),
        KILL_IN_SETTLE("第一次開 App 收尾途中被砍掉"),
        KILL_BEFORE_FIRST("第一次開 App 動第一個檔之前被砍掉"),
        KILL_1("第一次開 App 動完第一個檔就被砍掉"),
        KILL_2("第一次開 App 動完第二個檔就被砍掉"),
        UNSEEN_LATER("第一次開 App 先查的三個檔之後，什麼都查不出在不在"),
        RECORD_FAILS("第一次開 App 紀錄寫不進去"),
        ALWAYS_UNREADABLE("每次開 App 都讀不到", always = true),
        ALWAYS_SETTLE_THROWS("每次開 App 收尾都出錯", always = true),
        ALWAYS_REFUSE_RENAME("每次開 App 改名都被拒絕", always = true, stuck = true),
        ALWAYS_RECORD_FAILS("每次開 App 紀錄都寫不進去", always = true, stuck = true),
    }

    companion object {
        const val NEW_SIZE = 5000
        const val PENDING = "PENDING"

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun swaps(): List<Array<Any>> {
            val out = ArrayList<Swap>()
            for ((existed, same) in listOf(true to false, true to true, false to false)) {
                // 蓋過原檔：建暫存檔、原檔改成舊檔名、暫存檔改成原檔名、刪舊檔；另存新檔：建暫存檔、暫存檔改成原檔名
                val m = if (existed) 4 else 2
                val renames = if (existed) 2 else 1
                out.add(Swap(existed, same, Stop.None))
                for (n in 1..m) out.add(Swap(existed, same, Stop.BeforeMutation(n)))
                out.add(Swap(existed, same, Stop.AfterMutation(m)))
                out.add(Swap(existed, same, Stop.MidWrite(0)))
                out.add(Swap(existed, same, Stop.MidWrite(NEW_SIZE / 2)))
                for (n in 1..renames) {
                    out.add(Swap(existed, same, Stop.FalseRename(n)))
                    out.add(Swap(existed, same, Stop.RefuseRename(n)))
                    out.add(Swap(existed, same, Stop.AliasRename(n)))
                }
                if (existed) out.add(Swap(existed, same, Stop.RefuseFrom(2)))
                out.add(Swap(existed, same, Stop.UnreadableAfterSwap))
                out.add(Swap(existed, same, Stop.CorruptAfterSwap))
                for (k in 1..6) out.add(Swap(existed, same, Stop.UnseenAt(k)))
                if (existed) out.add(Swap(existed, same, Stop.OrigUnreadable))
                out.add(Swap(existed, same, Stop.ReadyNotSaved))
            }
            return out.map { arrayOf<Any>(it) }
        }

        /** 提供者自己改的名字：主檔名後面加 (1) */
        fun alias(name: String): String {
            val dot = name.lastIndexOf('.')
            return if (dot > 0) name.substring(0, dot) + " (1)" + name.substring(dot) else "$name (1)"
        }
    }

    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L // 2023-05-14 10:20:30
    private val t9 = t0 + 86_400_000L
    private val name = "乙.jpg"
    private val new = ByteArray(NEW_SIZE) { (it * 11 + 3).toByte() }
    private val orig: ByteArray get() = if (swap.same) new else ByteArray(3000) { (it * 7 + 1).toByte() }
    private val other = ByteArray(2000) { (it * 5 + 9).toByte() }
    private val garbage = ByteArray(NEW_SIZE) { (it * 13 + 5).toByte() }
    private val copiedNew = AzuHash.Copied(NEW_SIZE.toLong(), AzuHash.sha256(new))

    /** 被蓋掉那一張（乙）寫入前的拍攝時間、這次寫進去的內容該有的拍攝時間 */
    private val takenOfB = "v:1500000000000"
    private val valueA = Taken.Value(t0)
    private val valueB = Taken.Value(1500000000000L)
    private val valueT = Taken.Value(1234567890000L)

    /** 換上之後新內容該有的修改時間：蓋過原檔是原本的＋1 秒；另存新檔來源時間是 0（不改） */
    private val newTime get() = if (swap.existed) t0 + 1000L else 0L

    @Before
    fun setUp() {
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
    }

    @After
    fun tearDown() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
    }

    private class Killed : Error()

    /**
     * 拿真的資料夾當記憶卡。[tags]：每個檔的身分，跟著改名走。[readBack]：程式自己整份讀完（讀到結尾）的檔，那個名字一被動到就不算。
     * 檔案動作＝建檔、改名、刪。
     */
    private class Card(val dir: File, val tags: HashMap<String, Tag>, val full: ByteArray) : AzuDocSwap.Docs {
        var dead = false
        var killNext = false
        var killBefore = -1
        var killAfter = -1
        var mutations = 0
        var renames = 0
        var falseAt = -1
        var falseAll = false
        var refuseAt = -1
        var refuseFrom = -1
        var refuseAll = false
        var aliasAt = -1
        var unreadable: (String) -> Boolean = { false }
        var unseenAt = -1
        var unseenAfter = -1
        var seenCalls = 0
        val readBack = HashSet<String>()
        var onDelete: (String, Tag?) -> Unit = { _, _ -> }
        var onRename: (String, String) -> Unit = { _, _ -> }
        var afterRename: (String, String) -> Unit = { _, _ -> }

        private fun call() {
            if (dead) throw Killed()
            if (killNext) {
                dead = true
                throw Killed()
            }
        }

        private fun mutation() {
            call()
            mutations++
            if (mutations == killBefore) {
                dead = true
                throw Killed()
            }
        }

        private fun mutated() {
            if (mutations == killAfter) killNext = true
        }

        override fun exists(name: String): Boolean = seen(name) == AzuDocSwap.Seen.YES

        override fun seen(name: String): AzuDocSwap.Seen {
            call()
            seenCalls++
            if (seenCalls == unseenAt || unseenAfter in 0 until seenCalls) return AzuDocSwap.Seen.UNKNOWN
            return if (File(dir, name).isFile) AzuDocSwap.Seen.YES else AzuDocSwap.Seen.NO
        }

        override fun create(name: String): OutputStream? {
            mutation()
            val f = File(dir, name)
            if (f.exists()) {
                mutated()
                return null
            }
            readBack.remove(name)
            tags[name] = Tag.PARTIAL
            val out = object : FilterOutputStream(FileOutputStream(f)) {
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
                override fun close() {
                    super.close()
                    if (f.isFile && f.readBytes().contentEquals(full)) tags[name] = Tag.NEW
                }
            }
            mutated()
            return out
        }

        override fun open(name: String): InputStream? {
            call()
            if (unreadable(name)) return null
            val f = File(dir, name).takeIf { it.isFile } ?: return null
            return object : FilterInputStream(f.inputStream()) {
                override fun read(): Int = super.read().also { if (it < 0) readBack.add(name) }
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it < 0) readBack.add(name) }
            }
        }

        override fun rename(from: String, to: String): Boolean {
            mutation()
            renames++
            val src = File(dir, from)
            val dst = File(dir, to)
            if (refuseAll || renames == refuseAt || (refuseFrom in 1..renames) || !src.isFile || dst.exists()) {
                mutated()
                return false
            }
            onRename(from, to)
            readBack.remove(from)
            readBack.remove(to)
            if (renames == aliasAt) {
                val a = alias(to)
                if (src.renameTo(File(dir, a))) tags.remove(from)?.let { tags[a] = it }
                mutated()
                return false
            }
            val ok = src.renameTo(dst)
            if (ok) {
                tags.remove(from)?.let { tags[to] = it }
                afterRename(from, to)
            }
            mutated()
            return ok && !falseAll && renames != falseAt
        }

        override fun delete(name: String): Boolean {
            mutation()
            onDelete(name, tags[name])
            readBack.remove(name)
            val ok = File(dir, name).delete()
            if (ok) tags.remove(name)
            mutated()
            return ok
        }
    }

    private class Piece(val bytes: ByteArray, val time: Long, val tag: Tag)

    /** 存檔出事之後的現場：記憶卡上的檔（內容、修改時間、身分）、交換紀錄（檔名、內容；收掉了是 null）、存檔階段就違反的規則 */
    private class Start(val files: Map<String, Piece>, val journalName: String?, val journal: String?, val problems: List<String>, val result: AzuSafeWrite.Result?)

    private fun fresh(): File = File(tmp.root, "w").apply {
        deleteRecursively()
        mkdirs()
    }

    private fun bytesOf(tag: Tag?): ByteArray? = when (tag) {
        Tag.ORIG -> orig
        Tag.NEW -> new
        else -> null
    }

    private fun interruptedSave(): Start {
        val root = fresh()
        val card = File(root, "card").apply { mkdirs() }
        val app = File(root, "app").apply { mkdirs() }
        AzuSafeWrite.init(app)
        AzuDirectJournal.resetForTest(File(root, "direct").apply { mkdirs() })
        val safDir = File(app, "azu_safe_write_saf")
        val f = File(card, name)
        val tags = HashMap<String, Tag>()
        if (swap.existed) {
            f.writeBytes(orig)
            f.setLastModified(t0)
            tags[name] = Tag.ORIG
        }
        AzuSafeWrite.takenProbe = { takenOfB }
        val wrote = ArrayList<AzuHash.Copied?>()
        AzuSafeWrite.onWritten = { _, _, w -> wrote.add(w) }
        AzuTakenKeep.keep(f.absolutePath, valueA, AzuTakenKeep.newOp())
        val docs = Card(card, tags, new)
        val stop = swap.stop
        when (stop) {
            is Stop.BeforeMutation -> docs.killBefore = stop.n
            is Stop.AfterMutation -> docs.killAfter = stop.n
            is Stop.FalseRename -> docs.falseAt = stop.n
            is Stop.RefuseRename -> docs.refuseAt = stop.n
            is Stop.RefuseFrom -> docs.refuseFrom = stop.n
            is Stop.AliasRename -> docs.aliasAt = stop.n
            is Stop.UnseenAt -> docs.unseenAt = stop.k
            Stop.OrigUnreadable -> docs.unreadable = { it == name && tags[it] == Tag.ORIG }
            Stop.UnreadableAfterSwap -> docs.afterRename = { _, to -> if (to == name) docs.unreadable = { it == name } }
            Stop.CorruptAfterSwap -> docs.afterRename = { _, to ->
                if (to == name) {
                    val t = f.lastModified()
                    f.writeBytes(garbage)
                    f.setLastModified(t)
                    tags[name] = Tag.BROKEN
                }
            }
            is Stop.MidWrite, Stop.None, Stop.ReadyNotSaved -> Unit
        }
        val problems = ArrayList<String>()
        // 存檔時刪檔：驗證過的編輯成果不能刪；原圖要程式自己讀回目標、目標就是編輯成果才能刪；別的身分只有沒寫完的可以收
        docs.onDelete = { n, tag ->
            when (tag) {
                Tag.NEW -> problems.add("存檔時刪了驗證過的編輯成果 $n")
                Tag.ORIG -> if (tags[name] != Tag.NEW || name !in docs.readBack) {
                    problems.add("存檔時刪了原圖 $n，當下目標是${tags[name]?.text ?: "不在"}" + if (name in docs.readBack) "" else "、程式沒有自己讀回核對")
                }
                Tag.PARTIAL, null -> Unit
                else -> problems.add("存檔時刪了${tag.text} $n")
            }
        }
        val began = System.currentTimeMillis() - 5000L
        val stamp = AzuSafeWrite.Stamp()
        var result: AzuSafeWrite.Result? = null
        try {
            result = AzuSafeWrite.replaceInDocs(
                docs, f, verify = { d, n -> (d.open(n)?.use { it.readBytes() }?.size ?: 0) == NEW_SIZE }, newFileTime = 0L, stamp = stamp,
            ) { out ->
                if (stop is Stop.MidWrite) {
                    out.write(new, 0, stop.bytes)
                    out.flush()
                    docs.dead = true
                    throw Killed()
                }
                // 紀錄已經記了第一次（還沒有新內容的雜湊）：之後補記不進去（.part 的位置被一個不是空的資料夾佔住）
                if (stop == Stop.ReadyNotSaved) safDir.listFiles()!!.single().let { File(File(safDir, it.name + ".part"), "x").apply { parentFile!!.mkdirs() }.writeText("x") }
                out.write(new)
                true
            }
        } catch (_: Killed) {
        }
        AzuSafeWrite.takenProbe = null
        AzuSafeWrite.onWritten = null
        val journal = safDir.listFiles()?.singleOrNull { it.isFile }
        val path = f.absolutePath
        fun fileOf(tag: Tag) = tags.entries.filter { it.value == tag }.map { it.key }
        // 原圖不管在哪個名字上，修改時間一定是原值、內容一定沒變；編輯成果的內容沒變
        tags.forEach { (n, tag) ->
            val file = File(card, n)
            val want = bytesOf(tag)
            if (want != null && !(file.isFile && file.readBytes().contentEquals(want))) problems.add("存檔之後 $n（${tag.text}）的內容變了")
            if (tag == Tag.ORIG && file.lastModified() != t0) problems.add("存檔之後原圖 $n 的修改時間變成 ${file.lastModified()}")
        }
        card.list()!!.filter { it !in tags }.forEach { problems.add("存檔之後多了一個來路不明的檔 $it") }
        if (result != null) {
            // 結果一律比名字（PENDING 是第十六輪才有的：這個測試要在第十五輪的程式上也編得過、跑得出失敗）
            val want: String? = when (stop) {
                Stop.None, is Stop.FalseRename -> "OK"
                Stop.UnreadableAfterSwap, Stop.CorruptAfterSwap, is Stop.AliasRename, is Stop.RefuseFrom -> PENDING
                is Stop.RefuseRename, Stop.OrigUnreadable, Stop.ReadyNotSaved -> "NO_DIRECT_ACCESS"
                else -> null
            }
            // 蓋過原檔、第 2 次改名實際改成別名：原檔改回原名＝沒動
            val wanted = if (swap.existed && stop == Stop.AliasRename(2)) "NO_DIRECT_ACCESS" else want
            if (wanted != null && result.name != wanted) problems.add("存檔回報 $result，應該是 $wanted")
            if (result == AzuSafeWrite.Result.OK) {
                // 核對不了就不能回報成功：目標是編輯成果、程式自己讀回過；時間、通知都照規則
                if (tags[name] != Tag.NEW) problems.add("存檔回報成功，目標卻是${tags[name]?.text ?: "不在"}")
                if (name !in docs.readBack) problems.add("存檔回報成功，程式卻沒有自己讀回核對目標")
                if (docs.unreadable(name)) problems.add("存檔回報成功，目標卻讀不到")
                if (fileOf(Tag.ORIG).isNotEmpty()) problems.add("存檔回報成功，換下來的原圖還在：" + fileOf(Tag.ORIG))
                if (stamp.time != newTime) problems.add("存檔成功記的修改時間是 ${stamp.time}，應該是 $newTime")
                if (swap.existed && f.lastModified() != newTime) problems.add("存檔成功後目標的修改時間是 ${f.lastModified()}，應該是 $newTime")
                if (wrote != listOf<AzuHash.Copied?>(copiedNew)) problems.add("存檔成功後通知「寫好了」的內容不對：$wrote")
                // 收紀錄前查不出暫存的名字在不在的（UnseenAt）：留著，下次開 App 收（第九輪的規則：確定不在才收）
                if (journal != null && stop !is Stop.UnseenAt) problems.add("存檔成功、兩個暫存的名字都空了，紀錄卻沒收")
            } else {
                // 不是成功：什麼日期都不能寫、不能算寫過
                if (stamp.time != 0L) problems.add("存檔回報 $result，卻記了修改時間 ${stamp.time}")
                if (wrote.isNotEmpty()) problems.add("存檔回報 $result，卻通知「寫好了」")
                if (AzuDirectJournal.timeOnly(path).isNotEmpty()) problems.add("存檔回報 $result，卻留了一筆「只差修改時間」的紀錄")
                if (AzuSafeWrite.writeGen(path) != 0L) problems.add("存檔回報 $result，卻算成寫過一次")
                if (result.name == PENDING && journal == null) problems.add("存檔回報待確認，紀錄卻收掉了")
                if (result.name != PENDING) {
                    // 失敗、退回別的寫法：目標一定沒被動過
                    val untouched = if (swap.existed) tags[name] == Tag.ORIG else !f.exists()
                    if (!untouched) problems.add("存檔回報 $result，目標卻變成${tags[name]?.text ?: "不在"}")
                }
                // 編輯成果留在暫存檔名上、不是「補記不進去」的情況：紀錄一定記了它的大小和雜湊（下次開 App 才證明得了它是確認過的那一份）
                val noted = (journal?.readText()?.split('\n')?.getOrNull(4)?.split('|')?.getOrNull(5)?.toLongOrNull() ?: -1L) >= 0L
                if (stop != Stop.ReadyNotSaved && fileOf(Tag.NEW).any { it.startsWith(".") } && journal != null && !noted) {
                    problems.add("存檔回報 $result，編輯成果留在暫存檔名上，紀錄卻沒記它的雜湊")
                }
                // 編輯成果還在（暫存檔名上）：一定要有紀錄指著它，下次開 App 才救得回來
                if (fileOf(Tag.NEW).any { it.startsWith(".") } && journal == null) problems.add("存檔回報 $result，編輯成果留在暫存檔名上卻沒有紀錄")
            }
        }
        // 編輯成果在目標以外的名字上（還沒換上、沒收尾過）：修改時間是寫檔當下的，不能已經被改成別的值
        tags.forEach { (n, tag) ->
            val stamped = n == name && swap.existed && (result == AzuSafeWrite.Result.OK || (result == null && name in docs.readBack && fileOf(Tag.ORIG).isEmpty()))
            if (tag == Tag.NEW && !stamped && File(card, n).lastModified() < began) {
                problems.add("存檔之後編輯成果 $n 的修改時間被改成 ${File(card, n).lastModified()}")
            }
        }
        val start = Start(
            tags.entries.associate { (n, tag) -> n to File(card, n).let { Piece(it.readBytes(), it.lastModified(), tag) } },
            journal?.name, journal?.readText(), problems, result,
        )
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
        root.deleteRecursively()
        return start
    }

    /** 紀錄怎麼壞。[names]：動到檔名那幾行（資料夾、三個檔名）——這種紀錄照它動檔會動到別的檔，只能整筆留著不動 */
    private class Damage(val text: String, val names: Boolean, val make: (List<String>) -> String) {
        val any get() = text != INTACT

        companion object {
            const val INTACT = "紀錄完好"
        }
    }

    private val intact = Damage(Damage.INTACT, false) { it.joinToString("\n") }

    private fun replaceLine(lines: List<String>, i: Int, v: String) = lines.mapIndexed { j, s -> if (j == i) v else s }.joinToString("\n")

    private fun bump(s: String): String {
        val i = s.lastIndexOf(".azu")
        val c = s[i - 1]
        return s.substring(0, i - 1) + (if (c == '0') '1' else '0') + s.substring(i)
    }

    /** 每一行截斷（行尾、行中間）、每一欄改成另一個看起來合法的值——第六行是救回計畫時，它的每一欄也改 */
    private fun damages(lines: List<String>): List<Damage> {
        val out = ArrayList<Damage>()
        out.add(intact)
        for (i in lines.indices) {
            out.add(Damage("只剩前 $i 行", i < 4) { it.take(i).joinToString("\n") })
            out.add(Damage("第 ${i + 1} 行斷在中間", i < 4) { (it.take(i) + it[i].take(it[i].length / 2)).joinToString("\n") })
        }
        out.add(Damage("資料夾那行壞掉", true) { replaceLine(it, 0, it[0] + "x") })
        out.add(Damage("目標檔名壞掉", true) { replaceLine(it, 1, "丙.jpg") })
        out.add(Damage("暫存檔名壞掉", true) { replaceLine(it, 2, bump(it[2])) })
        out.add(Damage("舊檔名壞掉", true) { replaceLine(it, 3, bump(it[3])) })
        for (row in 4 until lines.size) {
            val p = lines[row].split('|')
            if (p[0] != "m2" && p[0] != "m1" && p[0] != "p") continue
            for (j in 1 until p.size) {
                val v = p[j]
                val w = when {
                    v.toLongOrNull() != null -> (v.toLong() + (if (p[0] == "p") 1L else 1000L)).toString()
                    v.length == 64 -> AzuHash.sha256(v.toByteArray())
                    v.startsWith("v:") -> "v:1"
                    else -> v + "x"
                }
                out.add(Damage("第 ${row + 1} 行第 ${j + 1} 欄 $v 改成 $w", false) { l -> replaceLine(l, row, p.toMutableList().also { it[j] = w }.joinToString("|")) })
            }
            if (p[0] != "p") out.add(Damage("第 ${row + 1} 行的標記改掉", false) { l -> replaceLine(l, row, (if (p[0] == "m1") "m2" else "m1") + l[row].substring(2)) })
        }
        if (lines.size > 5) {
            out.add(Damage("最後一行壞掉", false) { l ->
                val s = l.last()
                replaceLine(l, l.size - 1, s.dropLast(1) + (if (s.last() == '0') '1' else '0'))
            })
        }
        return out
    }

    private class Shot(val sha: String, val time: Long, val tag: Tag?)

    private val skipped = listOf("不適用")

    /**
     * 跑一種組合，回傳違反了哪些規則（空的＝都沒違反；[skipped]＝這種組合不成立）。
     * [later]：第一次開 App 之後才破壞紀錄（拿到當時的紀錄內容，回傳要怎麼壞；null＝不破壞）
     */
    private fun combo(start: Start, tweak: Tweak, damage: Damage, fault: Fault, later: ((List<String>) -> Damage?)? = null): List<String> {
        // 分不出來的現場（不算違反，不跑）：目標的名字上是位元組一模一樣的檔、暫存檔不在、紀錄也沒記到「這次是把原圖放回去」——
        // 跟「換好了」在儲存裝置上沒有任何差別，程式照換好了處理（結果等於那次存檔成功）。
        // 記得到的（紀錄寫得進去）就分得出來，照樣跑
        val sameAtTarget = tweak == Tweak.SAME || tweak.name.endsWith("SAME_LATER")
        if (tweak == Tweak.TMP_GONE_SAME_LATER && fault in setOf(Fault.RECORD_FAILS, Fault.ALWAYS_RECORD_FAILS, Fault.UNSEEN_LATER)) return skipped
        if (sameAtTarget && start.files.keys.any { it.contains(" (1)") }) return skipped
        val problems = ArrayList<String>()
        val root = fresh()
        try {
            val card = File(root, "card").apply { mkdirs() }
            val app = File(root, "app").apply { mkdirs() }
            val direct = File(root, "direct").apply { mkdirs() }
            AzuSafeWrite.init(app)
            AzuDirectJournal.resetForTest(direct)
            val tags = HashMap<String, Tag>()
            start.files.forEach { (n, v) ->
                File(card, n).apply { writeBytes(v.bytes); setLastModified(v.time) }
                tags[n] = v.tag
            }
            val safDir = File(app, "azu_safe_write_saf").apply { mkdirs() }
            val journal = start.journalName?.let { File(safDir, it) }
            if (journal != null) journal.writeText(damage.make(start.journal!!.split('\n')))
            val target = File(card, name)
            /** 假的媒體庫：檔名 → （拍攝時間, 修改時間） */
            val media = HashMap<String, Pair<Taken?, Long>>()

            fun place(bytes: ByteArray): Boolean {
                if (target.exists()) return false
                target.writeBytes(bytes)
                target.setLastModified(t9)
                tags[name] = Tag.THEIRS
                media[name] = valueT to t9
                return true
            }
            when (tweak) {
                Tweak.SAME -> if (!place(new)) return skipped
                Tweak.OTHER -> if (!place(other)) return skipped
                Tweak.TMP_GONE, Tweak.TMP_GONE_SAME_LATER -> {
                    val gone = tags.keys.firstOrNull { it.endsWith(".azusave.tmp") } ?: return skipped
                    File(card, gone).delete()
                    tags.remove(gone)
                }
                else -> Unit
            }

            fun sha(f: File) = AzuHash.sha256(f.readBytes())
            fun snap(): Map<String, Shot> = card.listFiles()!!.associate { it.name to Shot(sha(it), it.lastModified(), tags[it.name]) }
            fun count(s: Map<String, Shot>, tag: Tag) = s.values.count { it.tag == tag }

            val first = snap()
            // 每個身分的檔一開始的修改時間（改名不改修改時間）
            val bornAt = HashMap<Tag, Long>()
            first.values.forEach { s -> s.tag?.let { bornAt[it] = s.time } }
            val lines = start.journal?.split('\n')
            val readyReached = !damage.any && (lines?.getOrNull(4)?.split('|')?.getOrNull(5)?.toLongOrNull() ?: -1L) >= 0L
            var damaged = damage.any
            var namesDamaged = damage.names
            var damagedLater = false
            // 存檔時改名變成別名、又改不回來的（實際的 Docs 會改回原名再回報失敗；改不回來是已知問題）：那個檔程式不認得，不要求收尾
            var aliased = start.files.keys.any { it.contains(" (1)") }
            val finished = HashSet<String>()
            val told = ArrayList<String>()
            var mutationsWhileNamesDamaged = 0

            val launches = (if (fault.always) 5 else 3) + (if (later != null || tweak.name.endsWith("_LATER")) 1 else 0)
            for (l in 1..launches) {
                if (l == 2) {
                    if ((tweak == Tweak.SAME_LATER || tweak == Tweak.TMP_GONE_SAME_LATER) && !place(new)) return skipped
                    if (tweak == Tweak.OTHER_LATER && !place(other)) return skipped
                    if (later != null) {
                        val text = journal?.takeIf { it.isFile }?.readText() ?: return skipped
                        val d = later(text.split('\n')) ?: return skipped
                        journal.writeText(d.make(text.split('\n')))
                        damaged = true
                        damagedLater = true
                        namesDamaged = d.names
                    }
                }
                val docs = Card(card, tags, new)
                val faulty = l == 1 || fault.always
                if (faulty) when (fault) {
                    Fault.UNREADABLE, Fault.ALWAYS_UNREADABLE -> docs.unreadable = { true }
                    Fault.ASIDE_UNREADABLE -> docs.unreadable = { it.contains("-原圖") || it.contains("-編輯後") }
                    Fault.FALSE_RENAME -> docs.falseAll = true
                    Fault.REFUSE_RENAME, Fault.ALWAYS_REFUSE_RENAME -> docs.refuseAll = true
                    Fault.REFUSE_FIRST -> docs.refuseAt = 1
                    Fault.ALIAS_FIRST -> docs.aliasAt = 1
                    Fault.KILL_BEFORE_FIRST -> docs.killBefore = 1
                    Fault.KILL_1 -> docs.killAfter = 1
                    Fault.KILL_2 -> docs.killAfter = 2
                    Fault.UNSEEN_LATER -> docs.unseenAfter = 3
                    else -> Unit
                }
                // 紀錄寫不進去：.part 的位置被一個不是空的資料夾佔住
                val block = journal?.let { File(safDir, it.name + ".part") }
                if (block != null && faulty && (fault == Fault.RECORD_FAILS || fault == Fault.ALWAYS_RECORD_FAILS)) {
                    File(block, "x").apply { parentFile!!.mkdirs() }.writeText("x")
                } else {
                    block?.deleteRecursively()
                }
                // 2. 刪任何一份：只有原圖可以刪，而且當下目標是自己換上的編輯成果、程式自己讀回過
                docs.onDelete = { n, tag ->
                    val fine = tag == Tag.ORIG && n != name && tags[name] == Tag.NEW && name in docs.readBack
                    if (!fine) {
                        problems.add(
                            "第 $l 次開 App 刪了 $n（${tag?.text ?: "來路不明"}），當下目標是${tags[name]?.text ?: "不在"}" +
                                if (name in docs.readBack) "" else "、程式沒有自己讀回核對",
                        )
                    }
                }
                docs.onRename = { from, _ -> if (tags[from] == Tag.THEIRS) problems.add("第 $l 次開 App 把別人放的檔改名") }
                val before = snap()
                val journalBefore = journal?.takeIf { it.isFile }?.readText()
                safDir.listFiles()?.forEach { it.setLastModified(System.currentTimeMillis() - 120_000L) }
                AzuTakenKeep.clearForTest()
                AzuDirectJournal.resetForTest(direct)
                var settledCount = 0
                try {
                    AzuSafeWrite.recoverSafIn(
                        // 不管紀錄的資料夾那行寫什麼都給這張卡：資料夾那行壞掉時照它動檔，就會動到真的檔（最壞的情況）
                        { docs }, true,
                        settle = { items ->
                            if (docs.dead) throw Killed()
                            // 3. 收尾只發給證明得了的那幾份：照身分核對值，而且程式自己整份讀回過
                            for (item in items) {
                                settledCount++
                                val n = File(item.path).name
                                val tag = tags[n]
                                val what = "第 $l 次開 App 收尾 $n（${tag?.text ?: "不在"}）"
                                val values = "keep=${item.plan.keep} check=${item.plan.check} time=${item.time}"
                                when {
                                    damaged -> problems.add("$what：紀錄壞了，不該收尾")
                                    tag == Tag.NEW -> if (item.plan.keep != valueA || item.plan.check != valueA || item.time != newTime) problems.add("$what：值不對 $values")
                                    tag == Tag.ORIG -> if (item.plan.keep != valueB || item.plan.check != valueB || item.time != t0) problems.add("$what：值不對 $values")
                                    else -> problems.add("$what：證明不了的檔不該收尾")
                                }
                                if (n !in docs.readBack) problems.add("$what：程式沒有自己讀回核對")
                                if (docs.unreadable(n)) problems.add("$what：這次讀不到")
                            }
                            if (faulty && fault == Fault.KILL_IN_SETTLE) {
                                docs.dead = true
                                throw Killed()
                            }
                            if (faulty && (fault == Fault.SETTLE_THROWS || fault == Fault.ALWAYS_SETTLE_THROWS)) throw IllegalStateException("收尾出錯")
                            // 收尾成功：寫進假的媒體庫
                            for (item in items) {
                                val n = File(item.path).name
                                media[n] = item.plan.keep to item.time
                                finished.add(n)
                            }
                        },
                        editedAside = { _, _, edited, _ -> told.add(edited) },
                        setAside = { _, _, original, edited ->
                            told.add(original)
                            if (edited != null) told.add(edited)
                        },
                    )
                } catch (_: Killed) {
                }
                if (docs.aliasAt > 0 && docs.renames >= docs.aliasAt) aliased = true
                if (namesDamaged) mutationsWhileNamesDamaged += docs.mutations
                val after = snap()

                // 1. 照身分算份數：原圖只有被程式照規則刪掉才會少（刪的當下已經查過）；編輯成果、沒寫完的、壞掉的一份都不能少；內容不能變
                for (tag in Tag.values()) {
                    val lost = count(before, tag) - count(after, tag)
                    if (lost > 0 && !(tag == Tag.ORIG && after[name]?.tag == Tag.NEW)) problems.add("第 $l 次開 App 之後少了 $lost 份${tag.text}")
                    if (lost < 0) problems.add("第 $l 次開 App 之後多了 ${-lost} 份${tag.text}")
                }
                after.forEach { (n, s) ->
                    if (s.tag == null) problems.add("第 $l 次開 App 之後多了一個來路不明的檔 $n")
                    val want = bytesOf(s.tag)
                    if (want != null && s.sha != AzuHash.sha256(want)) problems.add("第 $l 次開 App 之後 $n（${s.tag?.text}）的內容變了")
                }
                // 別人的檔：位置、內容、修改時間、媒體庫那一筆都不變
                if (tags[name] == Tag.THEIRS || before[name]?.tag == Tag.THEIRS) {
                    val b = before[name]
                    val a = after[name]
                    if (a == null || b == null || a.tag != Tag.THEIRS || a.sha != b.sha || a.time != t9) problems.add("第 $l 次開 App 之後別人放的檔變了")
                    if (media[name] != (valueT to t9)) problems.add("第 $l 次開 App 之後別人的檔在媒體庫的日期被改成 ${media[name]}")
                }

                // 4. 修改時間：原圖永遠是原值；編輯成果是寫檔當下的，或紀錄完好時原本的＋1 秒；其他身分不變
                after.forEach { (n, s) ->
                    val fine = when (s.tag) {
                        Tag.ORIG -> s.time == t0
                        // 沒變（改名不改時間），或紀錄完好時補成原本的＋1 秒
                        Tag.NEW -> before.values.any { it.tag == Tag.NEW && it.time == s.time } || (newTime > 0L && s.time == newTime && !damaged)
                        Tag.THEIRS -> s.time == t9
                        else -> s.time == bornAt[s.tag]
                    }
                    if (!fine) problems.add("第 $l 次開 App 之後 $n（${s.tag?.text}）的修改時間是 ${s.time}")
                }

                // 5. 最後一次開 App 什麼都不動（已知問題 B3 的兩種故障：只查檔沒變、沒有再收尾）
                if (l == launches) {
                    if (settledCount > 0) problems.add("第 $l 次開 App 還在收尾")
                    if (after.mapValues { Triple(it.value.sha, it.value.time, it.value.tag) } != before.mapValues { Triple(it.value.sha, it.value.time, it.value.tag) }) {
                        problems.add("第 $l 次開 App 還改了檔")
                    }
                    if (!fault.stuck) {
                        if (docs.mutations > 0) problems.add("第 $l 次開 App 還動了 ${docs.mutations} 個檔")
                        if (journal?.takeIf { it.isFile }?.readText() != journalBefore) problems.add("第 $l 次開 App 還改了紀錄")
                    }
                }
                if (l == launches - 1 && journal != null && !fault.stuck) {
                    if (namesDamaged) {
                        if (!journal.isFile) problems.add("檔名那幾行壞掉的紀錄被收掉了")
                    } else if (journal.isFile) {
                        problems.add("第 $l 次開 App 之後紀錄還沒收掉")
                    }
                }
            }
            if (mutationsWhileNamesDamaged > 0) problems.add("檔名那幾行壞掉的紀錄，照它動了 $mutationsWhileNamesDamaged 個檔")

            // 6. 紀錄完好、新內容的雜湊記好了的：看得到的編輯成果、救回時搬動過的原圖，都照該有的值收尾過（每次都出錯、紀錄後來壞掉的除外）
            if (readyReached && !fault.always && !damagedLater) {
                card.listFiles()!!.filter { !it.name.startsWith(".") && !(aliased && it.name.contains(" (1)")) }.forEach { f ->
                    val tag = tags[f.name]
                    val moved = first[f.name]?.tag != tag
                    val due = (tag == Tag.NEW) || (tag == Tag.ORIG && moved)
                    if (!due) return@forEach
                    if (f.name !in finished) problems.add("${f.name}（${tag?.text}）一直沒有照該有的值收尾")
                    val want = if (tag == Tag.NEW) valueA to newTime else valueB to t0
                    if (f.name in finished && media[f.name] != want) problems.add("${f.name}（${tag?.text}）在媒體庫的日期是 ${media[f.name]}，應該是 $want")
                    if (tag == Tag.NEW && newTime > 0L && f.lastModified() != newTime) problems.add("${f.name}（編輯成果）的修改時間一直沒有補成原本的＋1 秒")
                }
            }
            told.groupBy { it }.filter { it.value.size > 1 }.keys.forEach { problems.add("$it 通知了不只一次") }
            if (!damagedLater && !fault.stuck) {
                card.list()!!.filter { !it.startsWith(".") && it != name && it !in first && !(aliased && it.contains(" (1)")) }.forEach {
                    if (it !in told) problems.add("改名留著的 $it 一直沒有告訴使用者")
                }
            }
        } finally {
            root.deleteRecursively()
        }
        return problems
    }

    @Test
    fun everyCombination_byIdentityAndCount() {
        val start = interruptedSave()
        if (start.problems.isNotEmpty()) fail("$swap：存檔階段就違反規則：" + start.problems.joinToString("；"))
        if (start.journal == null) {
            // 沒有紀錄：開 App 什麼都不該動
            val problems = combo(start, Tweak.NONE, intact, Fault.NONE)
            if (problems.isNotEmpty()) fail("$swap：" + problems.joinToString("；"))
            println("組合數 $swap：1")
            return
        }
        val lines = start.journal.split('\n')
        var count = 0
        val failed = ArrayList<String>()
        fun run(label: String, problems: List<String>) {
            if (problems === skipped) return
            count++
            if (problems.isNotEmpty()) failed.add("［$label］" + problems.take(3).joinToString("；"))
        }
        // 一、現場的每種變化 × 每種故障（紀錄完好）
        for (t in Tweak.values()) for (f in Fault.values()) run("${t.text}／${f.text}", combo(start, t, intact, f))
        // 故意改壞時先用環境變數 AZU_R16_QUICK=1 只跑第一部分（幾十秒），沒抓到的再跑完整的
        val quick = System.getenv("AZU_R16_QUICK") == "1"
        // 二、存檔留下的紀錄逐行逐欄破壞 × 每種故障（原圖和編輯成果不同的才跑；相同的那一半紀錄長得一樣）
        if (!swap.same && !quick) for (d in damages(lines).filter { it.any }) for (f in Fault.values()) run("${d.text}／${f.text}", combo(start, Tweak.NONE, d, f))
        // 三、第一次開 App 之後的紀錄（有救回計畫那一行）逐行逐欄破壞：先看這種現場、這種故障之後紀錄還在不在、有幾種壞法
        if (!swap.same && !quick) for (t in listOf(Tweak.NONE, Tweak.SAME, Tweak.OTHER, Tweak.TMP_GONE)) for (f in Fault.values().filter { !it.always }) {
            var kinds = 0
            val probe = combo(start, t, intact, f) { now ->
                kinds = damages(now).size
                null
            }
            if (probe !== skipped || kinds == 0) continue
            for (i in 1 until kinds) {
                var text = ""
                val problems = combo(start, t, intact, f) { now -> damages(now)[i].also { text = it.text } }
                run("${t.text}／${f.text}／之後${text}", problems)
            }
        }
        println("組合數 $swap：$count")
        failed.forEach { println("違反 $it") }
        if (failed.isNotEmpty()) fail("$swap：$count 種組合有 ${failed.size} 種違反規則，例如：\n" + failed.take(15).joinToString("\n"))
    }
}
