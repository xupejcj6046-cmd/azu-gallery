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
import java.io.InputStream
import java.io.OutputStream

/**
 * azu27 第十五輪：記憶卡交換（[AzuDocSwap]、[AzuSafeWrite.replaceInDocs]、[AzuSafeWrite.recoverSafIn]）的窮舉測試。
 * 見決策紀錄「第十五輪審查修正（一）」：第 12～14 輪每輪只補被點名的那個情況，這輪改成把組合全部產生出來、每一種都檢查同一組規則。
 *
 * 每一個參數是一種「存檔怎麼被打斷」（蓋過原檔／另存新檔；在每一個檔案動作之前、之後被砍掉；寫到一半被砍掉；改名誤報失敗；
 * 原檔讀不到）。每一種再交叉：
 * - 被砍掉之後原本位置空著的，分別放進「沒有」「跟新內容一樣」「不一樣」的別人的檔（修改時間 [t9]）；
 * - 紀錄：完好、截斷在每一行（行尾、行中間）、每一欄改成另一個看起來合法的值；
 * - 第一次開 App 的故障：正常、全部讀不到、改名留著的檔讀不到、改名誤報失敗、改名一直失敗、收尾出錯、救回途中被砍掉；
 *   還有每次開 App 都讀不到、每次收尾都出錯（連開 5 次：延後有上限，不會每次開 App 都重做）。
 * 每種組合連開 3 次 App（第二、三次沒有故障），每次開完都檢查：
 * 1. 原有的內容一份都不少（原檔只有在目標證明是自己換上的新內容時才可以不見）；別人的檔位元組、修改時間都不變。
 * 2. 刪掉的每一份，當下一定有另一份相同內容在自己的位置上（目標是自己換上的新內容）。
 * 3. 收尾只發給證明得了的那幾份，拍攝時間、修改時間照那一份該有的；紀錄有任何損壞就完全不收尾；別人的檔不收尾。
 * 4. 修改時間只會是原值或原值＋1 秒（證明不了的檔不改）。
 * 5. 最後一次開 App 什麼都不動；紀錄在倒數第二次開 App 後收掉（檔名那幾行壞掉的：紀錄留著、從頭到尾一個檔都不動）。
 * 6. 紀錄完好而且新內容的雜湊記好了的：救回時搬動過的原檔、編輯結果，和換上的新內容，第二次開 App 之前都照該有的值收尾過；同一個檔不會通知兩次。
 */
@RunWith(Parameterized::class)
class AzuSafRound15Test(private val swap: Swap) {

    /** 一種「存檔怎麼被打斷」 */
    data class Swap(val existed: Boolean, val stop: Stop, val origUnreadable: Boolean = false) {
        override fun toString() = (if (existed) "蓋過原檔" else "另存新檔") + "，" + stop + if (origUnreadable) "，原檔讀不到" else ""
    }

    sealed class Stop {
        /** 第 [n] 個檔案動作（建檔、改名、刪）做之前被砍掉 */
        data class BeforeMutation(val n: Int) : Stop() {
            override fun toString() = "第 $n 個檔案動作之前被砍掉"
        }

        /** 第 [n] 個檔案動作做完、下一次碰資料夾的時候被砍掉 */
        data class AfterMutation(val n: Int) : Stop() {
            override fun toString() = "第 $n 個檔案動作做完就被砍掉"
        }

        /** 暫存檔寫了 [bytes] 個位元組的時候被砍掉 */
        data class MidWrite(val bytes: Int) : Stop() {
            override fun toString() = "暫存檔寫了 $bytes 個位元組時被砍掉"
        }

        /** 第 [n] 次改名其實改了，卻回報失敗（沒被砍掉，存檔照它的流程走完） */
        data class FalseRename(val n: Int) : Stop() {
            override fun toString() = "第 $n 次改名誤報失敗"
        }

        /** 新內容換上目標的名字之後，目標就讀不到了（沒被砍掉，存檔照它的流程走完） */
        object UnreadableAfterSwap : Stop() {
            override fun toString() = "換上之後讀不到目標"
        }
    }

    enum class Placed(val text: String) { NONE("沒放別的檔"), SAME("別人放了一模一樣的"), OTHER("別人放了不一樣的") }

    /** [always]：每次開 App 都這樣（連開 5 次） */
    enum class Fault(val text: String, val always: Boolean = false) {
        NONE("第一次開 App 正常"),
        UNREADABLE("第一次開 App 全部讀不到"),
        ASIDE_UNREADABLE("第一次開 App 改名留著的檔讀不到"),
        FALSE_RENAME("第一次開 App 改名都誤報失敗"),
        REFUSE_RENAME("第一次開 App 改名都失敗"),
        SETTLE_THROWS("第一次開 App 收尾出錯"),
        KILL_BEFORE_FIRST("第一次開 App 動第一個檔之前被砍掉"),
        KILL_1("第一次開 App 動完第一個檔就被砍掉"),
        KILL_2("第一次開 App 動完第二個檔就被砍掉"),
        UNSEEN_LATER("第一次開 App 先查的三個檔之後，什麼都查不出在不在"),
        ALWAYS_UNREADABLE("每次開 App 都讀不到", always = true),
        ALWAYS_SETTLE_THROWS("每次開 App 收尾都出錯", always = true),
    }

    companion object {
        const val NEW_SIZE = 5000

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun swaps(): List<Array<Any>> {
            val out = ArrayList<Swap>()
            for (existed in listOf(true, false)) {
                // 蓋過原檔：建暫存檔、原檔改成舊檔名、暫存檔改成原檔名、刪舊檔；另存新檔：建暫存檔、暫存檔改成原檔名
                val m = if (existed) 4 else 2
                for (n in 1..m) out.add(Swap(existed, Stop.BeforeMutation(n)))
                out.add(Swap(existed, Stop.AfterMutation(1)))
                out.add(Swap(existed, Stop.AfterMutation(m)))
                out.add(Swap(existed, Stop.MidWrite(0)))
                out.add(Swap(existed, Stop.MidWrite(NEW_SIZE / 2)))
                for (n in 1..(m / 2)) out.add(Swap(existed, Stop.FalseRename(n)))
            }
            out.add(Swap(true, Stop.UnreadableAfterSwap))
            for (n in 1..4) out.add(Swap(true, Stop.BeforeMutation(n), origUnreadable = true))
            out.add(Swap(true, Stop.AfterMutation(1), origUnreadable = true))
            return out.map { arrayOf<Any>(it) }
        }
    }

    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L // 2023-05-14 10:20:30
    private val t9 = t0 + 86_400_000L
    private val name = "乙.jpg"
    private val orig = ByteArray(3000) { (it * 7 + 1).toByte() }
    private val new = ByteArray(NEW_SIZE) { (it * 11 + 3).toByte() }
    private val other = ByteArray(2000) { (it * 5 + 9).toByte() }
    private val shaOrig = AzuHash.sha256(orig)
    private val shaNew = AzuHash.sha256(new)

    /** 被蓋掉那一張（乙）寫入前的拍攝時間、這次寫進去的內容該有的拍攝時間 */
    private val takenOfB = "v:1500000000000"
    private val valueA = Taken.Value(t0)
    private val valueB = Taken.Value(1500000000000L)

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
     * 拿真的資料夾當記憶卡。檔案動作＝建檔、改名、刪；[killBefore]／[killAfter]：第幾個檔案動作之前／之後被砍掉。
     * [falseAt]：第幾次改名其實改了卻回報失敗；[falseAll]、[refuseAll]：每一次改名都誤報失敗、都失敗；[unreadable]：這個名字讀不到
     */
    private class Card(val dir: File) : AzuDocSwap.Docs {
        var dead = false
        var killNext = false
        var killBefore = -1
        var killAfter = -1
        var mutations = 0
        var renames = 0
        var falseAt = -1
        var falseAll = false
        var refuseAll = false
        var unreadable: (String) -> Boolean = { false }

        /** 查了這麼多次「在不在」之後，都查不出來（-1＝不會） */
        var unseenAfter = -1
        var seenCalls = 0
        var onDelete: (String) -> Unit = {}
        var onRename: (String, String) -> Unit = { _, _ -> }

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
            if (unseenAfter in 0 until seenCalls) return AzuDocSwap.Seen.UNKNOWN
            return if (File(dir, name).isFile) AzuDocSwap.Seen.YES else AzuDocSwap.Seen.NO
        }

        override fun create(name: String): OutputStream? {
            mutation()
            val f = File(dir, name)
            val out = if (f.exists()) null else FileOutputStream(f)
            mutated()
            return out
        }

        override fun open(name: String): InputStream? {
            call()
            return if (unreadable(name)) null else File(dir, name).takeIf { it.isFile }?.inputStream()
        }

        override fun rename(from: String, to: String): Boolean {
            mutation()
            renames++
            val src = File(dir, from)
            val dst = File(dir, to)
            if (refuseAll || !src.isFile || dst.exists()) {
                mutated()
                return false
            }
            onRename(from, to)
            val ok = src.renameTo(dst)
            mutated()
            return ok && !falseAll && renames != falseAt
        }

        override fun delete(name: String): Boolean {
            mutation()
            onDelete(name)
            val ok = File(dir, name).delete()
            mutated()
            return ok
        }
    }

    /** 存檔被打斷之後的現場：記憶卡上的檔（內容、修改時間）、交換紀錄（檔名、內容；存完收掉了是 null） */
    private class Start(val files: Map<String, Pair<ByteArray, Long>>, val journalName: String?, val journal: String?, val problems: List<String>)

    /**
     * 存檔、每一種組合都用同一個路徑（紀錄裡記的是記憶卡資料夾的完整路徑，紀錄檔名也是拿它算的），每次清空重建
     */
    private fun fresh(): File = File(tmp.root, "w").apply {
        deleteRecursively()
        mkdirs()
    }

    private fun interruptedSave(): Start {
        val root = fresh()
        val card = File(root, "card").apply { mkdirs() }
        val app = File(root, "app").apply { mkdirs() }
        AzuSafeWrite.init(app)
        AzuDirectJournal.resetForTest(File(root, "direct").apply { mkdirs() })
        val f = File(card, name)
        if (swap.existed) {
            f.writeBytes(orig)
            f.setLastModified(t0)
        }
        AzuSafeWrite.takenProbe = { takenOfB }
        AzuTakenKeep.keep(f.absolutePath, valueA, AzuTakenKeep.newOp())
        val docs = Card(card)
        when (val s = swap.stop) {
            is Stop.BeforeMutation -> docs.killBefore = s.n
            is Stop.AfterMutation -> docs.killAfter = s.n
            is Stop.FalseRename -> docs.falseAt = s.n
            is Stop.MidWrite -> Unit
            Stop.UnreadableAfterSwap -> Unit
        }
        if (swap.origUnreadable) docs.unreadable = { it == name }
        if (swap.stop == Stop.UnreadableAfterSwap) docs.onRename = { _, to -> if (to == name) docs.unreadable = { it == name } }
        // 存檔時刪原檔：當下目標一定要讀得到、而且就是新內容（讀回核對過才刪）
        val problems = ArrayList<String>()
        docs.onDelete = { n ->
            val gone = File(card, n)
            if (gone.isFile && gone.readBytes().contentEquals(orig) &&
                (docs.unreadable(name) || !f.isFile || !f.readBytes().contentEquals(new))
            ) problems.add("存檔時沒讀回核對目標就刪了原檔")
        }
        var result: AzuSafeWrite.Result? = null
        try {
            result = AzuSafeWrite.replaceInDocs(docs, f, verify = { d, n -> (d.open(n)?.use { it.readBytes() }?.size ?: 0) > 0 }, newFileTime = 0L) { out ->
                val s = swap.stop
                if (s is Stop.MidWrite) {
                    out.write(new, 0, s.bytes)
                    out.flush()
                    docs.dead = true
                    throw Killed()
                }
                out.write(new)
                true
            }
        } catch (_: Killed) {
        }
        // 改名其實改成了、只是回報失敗：存檔照樣做完
        if (swap.stop is Stop.FalseRename && result != AzuSafeWrite.Result.OK) problems.add("改名誤報失敗，存檔沒做完：$result")
        AzuSafeWrite.takenProbe = null
        val journal = File(app, "azu_safe_write_saf").listFiles()?.singleOrNull()
        val start = Start(card.listFiles()!!.associate { it.name to (it.readBytes() to it.lastModified()) }, journal?.name, journal?.readText(), problems)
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

    private fun replaceLine(lines: List<String>, i: Int, v: String) = lines.mapIndexed { j, s -> if (j == i) v else s }.joinToString("\n")

    /** 改掉暫存檔名、舊檔名裡的序號（還是看起來合法的檔名） */
    private fun bump(s: String): String {
        val i = s.lastIndexOf(".azu")
        val c = s[i - 1]
        return s.substring(0, i - 1) + (if (c == '0') '1' else '0') + s.substring(i)
    }

    private fun damages(lines: List<String>): List<Damage> {
        val out = ArrayList<Damage>()
        out.add(Damage(Damage.INTACT, false) { it.joinToString("\n") })
        for (i in lines.indices) {
            out.add(Damage("只剩前 $i 行", i < 4) { it.take(i).joinToString("\n") })
            out.add(Damage("第 ${i + 1} 行斷在中間", i < 4) { (it.take(i) + it[i].take(it[i].length / 2)).joinToString("\n") })
        }
        out.add(Damage("資料夾那行壞掉", true) { replaceLine(it, 0, it[0] + "x") })
        out.add(Damage("目標檔名壞掉", true) { replaceLine(it, 1, "丙.jpg") })
        out.add(Damage("暫存檔名壞掉", true) { replaceLine(it, 2, bump(it[2])) })
        out.add(Damage("舊檔名壞掉", true) { replaceLine(it, 3, bump(it[3])) })
        if (lines.size > 4) {
            val p = lines[4].split('|')
            for (j in 1 until p.size) {
                val v = p[j]
                val w = when {
                    v.toLongOrNull() != null -> (v.toLong() + 1000L).toString()
                    v.length == 64 -> AzuHash.sha256(v.toByteArray())
                    v.startsWith("v:") -> "v:1"
                    else -> v + "x"
                }
                out.add(Damage("第五行第 ${j + 1} 欄 $v 改成 $w", false) { l -> replaceLine(l, 4, p.toMutableList().also { it[j] = w }.joinToString("|")) })
            }
            out.add(Damage("第五行的標記改掉", false) { l -> replaceLine(l, 4, (if (p[0] == "m1") "m2" else "m1") + l[4].substring(2)) })
        }
        if (lines.size > 5) {
            out.add(Damage("最後一行壞掉", false) { l ->
                val s = l.last()
                replaceLine(l, l.size - 1, s.dropLast(1) + (if (s.last() == '0') '1' else '0'))
            })
        }
        return out
    }

    private fun label(sha: String?): String = when (sha) {
        null -> "不在"
        shaOrig -> "原檔"
        shaNew -> "新內容"
        else -> "其他內容"
    }

    /** 跑一種組合，回傳違反了哪些規則（空的＝都沒違反） */
    private fun combo(start: Start, placed: Placed, damage: Damage, fault: Fault): List<String> {
        val problems = ArrayList<String>()
        val root = fresh()
        try {
            val card = File(root, "card").apply { mkdirs() }
            val app = File(root, "app").apply { mkdirs() }
            val direct = File(root, "direct").apply { mkdirs() }
            AzuSafeWrite.init(app)
            AzuDirectJournal.resetForTest(direct)
            start.files.forEach { (n, v) -> File(card, n).apply { writeBytes(v.first); setLastModified(v.second) } }
            val safDir = File(app, "azu_safe_write_saf").apply { mkdirs() }
            val journal = start.journalName?.let { File(safDir, it) }
            if (journal != null) journal.writeText(damage.make(start.journal!!.split('\n')))
            val target = File(card, name)
            val theirs: ByteArray? = when (placed) {
                Placed.NONE -> null
                Placed.SAME -> new
                Placed.OTHER -> other
            }
            if (theirs != null) {
                target.writeBytes(theirs)
                target.setLastModified(t9)
            }
            val shaTheirs = theirs?.let { AzuHash.sha256(it) }

            fun sha(f: File) = AzuHash.sha256(f.readBytes())
            fun snap(): Map<String, Pair<String, Long>> = card.listFiles()!!.associate { it.name to (sha(it) to it.lastModified()) }

            val first = snap()
            // 每一種內容一開始的修改時間（改名不改修改時間；證明不了的檔不能改）
            val timesOf = HashMap<String, MutableSet<Long>>()
            first.forEach { (n, v) -> if (theirs == null || n != name) timesOf.getOrPut(v.first) { HashSet() }.add(v.second) }
            val lines = start.journal?.split('\n')
            val readyReached = !damage.any && (lines?.getOrNull(4)?.split('|')?.getOrNull(5)?.toLongOrNull() ?: -1L) >= 0L
            val applied = ArrayList<AzuDirectRecover.Item>()
            val told = ArrayList<String>()
            var mutationsInAll = 0

            val launches = if (fault.always) 5 else 3
            for (l in 1..launches) {
                val docs = Card(card)
                if (l == 1 || fault.always) when (fault) {
                    Fault.UNREADABLE, Fault.ALWAYS_UNREADABLE -> docs.unreadable = { true }
                    Fault.ASIDE_UNREADABLE -> docs.unreadable = { it.contains("-原圖") || it.contains("-編輯後") }
                    Fault.FALSE_RENAME -> docs.falseAll = true
                    Fault.REFUSE_RENAME -> docs.refuseAll = true
                    Fault.KILL_BEFORE_FIRST -> docs.killBefore = 1
                    Fault.KILL_1 -> docs.killAfter = 1
                    Fault.KILL_2 -> docs.killAfter = 2
                    Fault.UNSEEN_LATER -> docs.unseenAfter = 3
                    Fault.NONE, Fault.SETTLE_THROWS, Fault.ALWAYS_SETTLE_THROWS -> Unit
                }
                docs.onDelete = { n ->
                    val f = File(card, n)
                    if (f.isFile) {
                        val s = sha(f)
                        val t = target.takeIf { it.isFile }?.let { sha(it) }
                        val fine = (s == shaOrig || s == shaNew) && n != name && t == shaNew && theirs == null
                        if (!fine) problems.add("第 $l 次開 App 刪了 $n（${label(s)}），當下目標是${label(t)}" + if (theirs != null) "（別人放的）" else "")
                    }
                }
                docs.onRename = { from, _ -> if (theirs != null && from == name) problems.add("第 $l 次開 App 把別人放的檔改名") }
                val before = snap()
                val journalBefore = journal?.takeIf { it.isFile }?.readText()
                safDir.listFiles()?.forEach { it.setLastModified(System.currentTimeMillis() - 120_000L) }
                AzuTakenKeep.clearForTest()
                AzuDirectJournal.resetForTest(direct)
                val settled = ArrayList<AzuDirectRecover.Item>()
                val out: List<AzuDirectRecover.Item> = try {
                    AzuSafeWrite.recoverSafIn(
                        // 不管紀錄的資料夾那行寫什麼都給這張卡：資料夾那行壞掉時照它動檔，就會動到真的檔（最壞的情況）
                        { docs }, true,
                        settle = { items ->
                            if (docs.dead) throw Killed()
                            if ((l == 1 && fault == Fault.SETTLE_THROWS) || fault == Fault.ALWAYS_SETTLE_THROWS) throw IllegalStateException("收尾出錯")
                            settled.addAll(items)
                        },
                        editedAside = { _, _, edited, _ -> told.add(edited) },
                        setAside = { _, _, original, edited ->
                            told.add(original)
                            if (edited != null) told.add(edited)
                        },
                    )
                } catch (_: Killed) {
                    settled
                }
                applied.addAll(settled)
                mutationsInAll += docs.mutations
                val after = snap()

                // 1. 原有的內容一份都不少；別人的檔不變
                fun ours(s: Map<String, Pair<String, Long>>) = s.filterKeys { theirs == null || it != name }.values.map { it.first }.toSet()
                val mayGo = if (after[name]?.first == shaNew && theirs == null) setOf(shaOrig) else emptySet()
                (ours(before) - ours(after) - mayGo).forEach { problems.add("第 $l 次開 App 之後少了一份${label(it)}") }
                if (theirs != null && after[name] != (shaTheirs!! to t9)) problems.add("第 $l 次開 App 之後別人放的檔變了：${after[name]}")

                // 3. 收尾只發給證明得了的那幾份（這次讀不到的就是證明不了）
                for (item in out) {
                    val f = File(item.path)
                    if (docs.unreadable(f.name)) problems.add("第 $l 次開 App 收尾了這次讀不到的 ${f.name}")
                    val s = f.takeIf { it.isFile }?.let { sha(it) }
                    val what = "第 $l 次開 App 收尾 ${f.name}（${label(s)}）"
                    when {
                        damage.any -> problems.add("$what：紀錄壞了，不該收尾")
                        theirs != null && f.name == name -> problems.add("$what：是別人放的檔")
                        s == shaNew -> if (item.plan.keep != valueA || item.plan.check != valueA || item.time != newTime) {
                            problems.add("$what：值不對 keep=${item.plan.keep} check=${item.plan.check} time=${item.time}")
                        }
                        s == shaOrig -> if (item.plan.keep != valueB || item.plan.check != valueB || item.time != t0) {
                            problems.add("$what：值不對 keep=${item.plan.keep} check=${item.plan.check} time=${item.time}")
                        }
                        else -> problems.add("$what：證明不了的檔不該收尾")
                    }
                }

                // 4. 修改時間只會是原值、或證明得了的新內容的＋1 秒
                after.forEach { (n, v) ->
                    if (theirs != null && n == name) return@forEach
                    val allowed = (timesOf[v.first] ?: emptySet<Long>()) + if (v.first == shaNew && !damage.any && newTime > 0L) setOf(newTime) else emptySet()
                    if (v.second !in allowed) problems.add("第 $l 次開 App 之後 $n（${label(v.first)}）的修改時間是 ${v.second}")
                }

                // 5. 最後一次開 App 什麼都不動
                if (l == launches) {
                    if (docs.mutations > 0) problems.add("第 $l 次開 App 還動了 ${docs.mutations} 個檔")
                    if (out.isNotEmpty()) problems.add("第 $l 次開 App 還在收尾：" + out.joinToString { File(it.path).name })
                    if (after != before) problems.add("第 $l 次開 App 還改了檔")
                    if (journal?.takeIf { it.isFile }?.readText() != journalBefore) problems.add("第 $l 次開 App 還改了紀錄")
                }
                if (l == launches - 1 && journal != null) {
                    if (damage.names) {
                        if (!journal.isFile) problems.add("檔名那幾行壞掉的紀錄被收掉了")
                    } else if (journal.isFile) {
                        problems.add("第 $l 次開 App 之後紀錄還沒收掉")
                    }
                }
            }
            if (damage.names && mutationsInAll > 0) problems.add("檔名那幾行壞掉的紀錄，照它動了 $mutationsInAll 個檔")

            // 6. 紀錄完好、新內容的雜湊記好了的：搬動過的原檔、編輯結果和換上的新內容，都照該有的值收尾過（每次都出錯的除外）
            if (readyReached && !fault.always) {
                card.listFiles()!!.filter { !it.name.startsWith(".") && (theirs == null || it.name != name) }.forEach { f ->
                    val s = sha(f)
                    if (s != shaNew && s != shaOrig) return@forEach
                    val moved = first[f.name]?.first != s
                    if (!moved && !(s == shaNew && f.name == name)) return@forEach
                    if (applied.none { File(it.path).name == f.name }) problems.add("${f.name}（${label(s)}）一直沒有照該有的值收尾")
                    if (s == shaNew && newTime > 0L && f.lastModified() != newTime) problems.add("${f.name}（新內容）的修改時間一直沒有補成原本的＋1 秒")
                }
            }
            told.groupBy { it }.filter { it.value.size > 1 }.keys.forEach { problems.add("$it 通知了不只一次") }
            card.list()!!.filter { !it.startsWith(".") && it != name && it !in first }.forEach {
                if (it !in told) problems.add("改名留著的 $it 一直沒有告訴使用者")
            }
        } finally {
            root.deleteRecursively()
        }
        return problems
    }

    @Test
    fun everyCombination_keepsEveryCopy_writesOnlyProvenDates_andSettlesOnce() {
        val start = interruptedSave()
        if (start.problems.isNotEmpty()) fail("$swap：" + start.problems.joinToString("；"))
        val placings = if (start.files.containsKey(name)) listOf(Placed.NONE) else Placed.values().toList()
        val damages = start.journal?.let { damages(it.split('\n')) } ?: listOf(Damage(Damage.INTACT, false) { it.joinToString("\n") })
        var count = 0
        val failed = ArrayList<String>()
        for (p in placings) for (d in damages) for (f in Fault.values()) {
            count++
            val problems = combo(start, p, d, f)
            if (problems.isNotEmpty()) failed.add("［${p.text}／${d.text}／${f.text}］" + problems.take(3).joinToString("；"))
        }
        println("組合數 $swap：$count")
        failed.forEach { println("違反 $it") }
        if (failed.isNotEmpty()) fail("$swap：$count 種組合有 ${failed.size} 種違反規則，例如：\n" + failed.take(15).joinToString("\n"))
    }
}
