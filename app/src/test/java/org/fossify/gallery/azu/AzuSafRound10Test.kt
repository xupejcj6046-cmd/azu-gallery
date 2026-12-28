package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.fossify.gallery.azu.AzuDocSwap.Left
import org.fossify.gallery.azu.AzuDocSwap.Seen
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * azu27 第十輪（Codex 抽查第九輪）：記憶卡（系統文件介面）上「先寫好再換上」。
 *
 * A2：查詢回傳的 Cursor 是 null（提供者沒有回答）被當成「沒有這一筆」——資料夾那一問剛好答得出來，就判成「不在」。
 * 第九輪的假資料夾只有「回空的」「丟例外」兩種答法，沒有「沒有回答」這一種，所以抓不到。
 *
 * A4、(b)：換到一半被砍掉、下次開 App 救回之後只重新掃描——換上的新內容修改時間停在寫暫存檔的那一刻（不是原本的 + 1 秒），
 * 媒體庫的拍攝時間照掃描的結果（中間被系統重新掃描過的話，原本的值已經不在了）。
 * 現在交換的紀錄多記一行（修改時間、兩份內容各自的拍攝時間、新內容的雜湊），救回之後照「現在留著的是哪一份」收尾。
 * 存檔、救回兩段都抽成不碰 Android 的函式（[AzuSafeWrite.replaceInDocs]、[AzuSafeWrite.recoverSafIn]），這裡拿真的資料夾當記憶卡整段跑。
 *
 * 寫法：一項測試只看一件事（故意改壞驗證時，每一個判斷各有一項只有它會弄失敗的測試）。
 */
class AzuSafRound10Test {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L // 2023-05-14 10:20:30
    private lateinit var appFiles: File
    private lateinit var journalDir: File
    private lateinit var card: File

    private val old = "乙 原本的內容".toByteArray()
    private val new = "從甲另存過來的新內容，比較長一點".toByteArray()
    private val theirs = "someone else's".toByteArray()

    /** 被蓋掉那一張（乙）寫入前的拍攝時間、這次寫進去的內容（甲）該有的拍攝時間 */
    private val takenOfB = "v:1500000000000"
    private val takenOfA = "v:1684030830000"
    private val valueB = Taken.Value(1500000000000L)
    private val valueA = Taken.Value(1684030830000L)
    private val noTaken = AzuDirectJournal.NO_TAKEN

    @Before
    fun setUp() {
        appFiles = tmp.newFolder("app_files")
        AzuSafeWrite.init(appFiles)
        AzuSafeWrite.resetDirectForTest()
        journalDir = tmp.newFolder("direct_pending")
        AzuDirectJournal.resetForTest(journalDir)
        AzuTakenKeep.clearForTest()
        card = tmp.newFolder("card")
    }

    @After
    fun tearDown() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
    }

    // 模擬整個程式被砍掉：用 Error，程式裡的 try/catch(Exception) 接不到
    private class Killed : Error()

    // ================================================================ A2：查詢結果的三種樣子

    /** 假的查詢結果（Cursor）：一列一個檔名 */
    private class Cur(val rows: List<String?>)

    private fun nameOf(c: Cur?) = AzuDocSwap.nameFrom(c, first = { it.rows.isNotEmpty() }, name = { it.rows[0] })
    private fun rowOf(c: Cur?) = AzuDocSwap.rowFrom(c) { it.rows.isNotEmpty() }

    @Test
    fun nameFrom_noAnswerIsNotTheSameAsNoSuchRow() {
        // 查詢成功、一列都沒有：沒有這一筆
        assertNull(nameOf(Cur(emptyList())))
        // 有一列：那一列的檔名
        assertEquals("a.jpg", nameOf(Cur(listOf("a.jpg"))))
        // 提供者沒有回答（Cursor 是 null）：丟 NoAnswer，不回傳 null（原本這裡回傳 null，跟「一列都沒有」分不出來）
        try {
            nameOf(null)
            fail("沒有回答不能當成沒有這一筆")
        } catch (e: AzuDocSwap.NoAnswer) {
        }
    }

    @Test
    fun nameFrom_aRowWithoutAName_isStillARow() {
        // 有這一筆但沒有檔名是 ""，不是 null——不然會被當成「沒有這一筆」，資料夾查得到就變成「不在」
        assertEquals("", nameOf(Cur(listOf(null))))
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy("a.jpg", { nameOf(Cur(listOf(null))) }, { true }, AzuDocSwap::saysMissing))
    }

    @Test
    fun rowFrom_noAnswerIsNotTheSameAsAnEmptyResult() {
        assertTrue(rowOf(Cur(listOf("azu4"))))
        assertFalse(rowOf(Cur(emptyList())))
        try {
            rowOf(null)
            fail("沒有回答要丟例外")
        } catch (e: AzuDocSwap.NoAnswer) {
        }
    }

    @Test
    fun seenBy_aChildQueryWithoutAnAnswer_isCannotTell_evenWhenTheFolderAnswers() {
        val says = AzuDocSwap::saysMissing
        // Codex 的情況：查這個檔的那一問沒有回答，資料夾那一問答得出來。原本：null → 再問資料夾 → 在 → 判成「不在」
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy("a.jpg", { nameOf(null) }, { rowOf(Cur(listOf("azu4"))) }, says))
        // 查詢成功、一列都沒有，資料夾查得到：才是不在
        assertEquals(Seen.NO, AzuDocSwap.seenBy("a.jpg", { nameOf(Cur(emptyList())) }, { rowOf(Cur(listOf("azu4"))) }, says))
        // 資料夾那一問沒有回答、或查詢成功卻一列都沒有：查不出來
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy("a.jpg", { nameOf(Cur(emptyList())) }, { rowOf(null) }, says))
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy("a.jpg", { nameOf(Cur(emptyList())) }, { rowOf(Cur(emptyList())) }, says))
        assertEquals(Seen.YES, AzuDocSwap.seenBy("a.jpg", { nameOf(Cur(listOf("a.jpg"))) }, { throw AssertionError("不用問資料夾") }, says))
    }

    @Test
    fun seenBy_noAnswer_isNeverTakenAsTheProvidersNoSuchFile() {
        // 就算「哪一種例外算沒有這一筆」什麼都認：沒有回答還是查不出來
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy("a.jpg", { throw AzuDocSwap.NoAnswer() }, { true }, missing = { true }))
        // 對照：別的例外照 missing 說的算
        assertEquals(Seen.NO, AzuDocSwap.seenBy("a.jpg", { throw IllegalStateException("x") }, { true }, missing = { true }))
        assertFalse(AzuDocSwap.saysMissing(AzuDocSwap.NoAnswer()))
    }

    /**
     * 照查詢結果的樣子回答的假資料夾：跟正式的 SafDocs.look 一樣，查一個檔＝[AzuDocSwap.seenBy]＋[AzuDocSwap.nameFrom]／[AzuDocSwap.rowFrom]。
     * [silent]：這些名字的查詢沒有回答（Cursor 是 null）；其他的照實回答（在＝一列，不在＝查詢成功、一列都沒有）
     */
    private class CursorDocs : AzuDocSwap.Docs {
        val files = LinkedHashMap<String, ByteArray>()
        val silent = HashSet<String>()
        val deleted = ArrayList<String>()
        val renamed = ArrayList<Pair<String, String>>()
        val created = ArrayList<String>()

        private fun cursorFor(name: String): Cur? = if (name in silent) null else Cur(if (name in files) listOf(name) else emptyList())

        override fun exists(name: String) = seen(name) == Seen.YES

        override fun seen(name: String): Seen = AzuDocSwap.seenBy(
            name,
            child = { AzuDocSwap.nameFrom(cursorFor(name), first = { it.rows.isNotEmpty() }, name = { it.rows[0] }) },
            parentThere = { AzuDocSwap.rowFrom(Cur(listOf("dir"))) { it.rows.isNotEmpty() } },
            missing = AzuDocSwap::saysMissing,
        )

        override fun create(name: String): OutputStream? {
            if (seen(name) != Seen.NO) return null
            created.add(name)
            files[name] = ByteArray(0)
            return object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    files[name] = toByteArray()
                }
            }
        }

        override fun open(name: String): InputStream? = files[name]?.inputStream()

        override fun rename(from: String, to: String): Boolean {
            if (seen(from) != Seen.YES || seen(to) != Seen.NO) return false
            files[to] = files.remove(from)!!
            renamed.add(from to to)
            return true
        }

        override fun delete(name: String): Boolean {
            if (seen(name) != Seen.YES) return false
            files.remove(name)
            deleted.add(name)
            return true
        }
    }

    private val names = AzuDocSwap.Names(target = "a.jpg", tmp = ".a.jpg.1.azusave.tmp", old = ".a.jpg.1.azuold.tmp")
    private val notEmpty: (AzuDocSwap.Docs, String) -> Boolean = { d, n -> (d.open(n)?.use { it.readBytes() }?.size ?: 0) > 0 }

    private fun write(bytes: ByteArray): (OutputStream) -> Boolean = { it.write(bytes); true }

    private fun cursorDocs(vararg files: Pair<String, ByteArray>) = CursorDocs().apply { files.forEach { this.files[it.first] = it.second } }

    /**
     * azu27 第十一輪（Codex 抽查 A-1）：救回要先認內容才換上、才刪原檔，[AzuDocSwap.recover] 多了一個沒有預設值的參數。
     * 這裡那次存檔確認過的新內容是 [new]；資料夾裡的檔照實讀
     */
    private fun proofOf(d: AzuDocSwap.Docs) = AzuDocSwap.Proof(AzuDocSwap.Meta(1000L, 2000L, "-", "-", new.size.toLong(), AzuHash.sha256(new))) { name ->
        d.open(name)?.use { it.readBytes() }?.let { AzuHash.Copied(it.size.toLong(), AzuHash.sha256(it)) }
    }

    @Test
    fun recover_whenAQueryGetsNoAnswer_touchesNothing_andTheRecordStays() {
        // 換到一半被砍掉之後可能留下的樣子 × 三個名字裡哪一個的查詢沒有回答：都不刪、不改名，紀錄留著
        val leftovers: Map<String, () -> CursorDocs> = linkedMapOf(
            "原檔已經改成舊檔名、新內容還在暫存檔名" to { cursorDocs(names.tmp to new, names.old to old) },
            "已經換上、舊檔還沒刪" to { cursorDocs(names.target to new, names.old to old) },
            "還沒開始換、多了暫存檔" to { cursorDocs(names.target to old, names.tmp to new) },
            "只剩舊檔名的原檔" to { cursorDocs(names.old to old) },
            "只剩暫存檔" to { cursorDocs(names.tmp to new) },
        )
        for ((label, make) in leftovers) {
            for (quiet in listOf(names.target, names.tmp, names.old)) {
                val d = make().apply { silent.add(quiet) }
                val before = d.files.mapValues { it.value.toList() }
                val did = AzuDocSwap.recover(d, names, proofOf(d), kept = { _, _ -> throw AssertionError("$label：不該改名") }) { _, _ ->
                    throw AssertionError("$label：不該改名")
                }
                val what = "$label／$quiet 的查詢沒有回答"
                assertEquals(what, AzuDocSwap.UNSURE, did)
                assertEquals("$what：一個都沒刪、沒改名", before, d.files.mapValues { it.value.toList() })
                assertTrue(what, d.deleted.isEmpty() && d.renamed.isEmpty())
                assertFalse("$what：交換的紀錄要留著", AzuDocSwap.settled(d, names))
            }
        }
    }

    @Test
    fun theCaseFromTheReview_oldNameGetsNoAnswer_theNewContentIsNotDeletedAsALeftover() {
        // 原檔已經改成舊檔名、新內容還在暫存檔名時被砍掉；重開 App 時查舊檔名的那一問沒有回答。
        // 原本：舊檔名「不在」→ 看到的是「只有暫存檔」→ 當成沒存完的新檔刪掉，紀錄也收掉：原檔從此停在看不到的舊檔名上，那次編輯的結果也沒了
        val d = cursorDocs(names.tmp to new, names.old to old).apply { silent.add(names.old) }
        assertEquals(AzuDocSwap.UNSURE, AzuDocSwap.recover(d, names, proofOf(d)))
        assertArrayEquals("新內容沒被刪", new, d.files[names.tmp])
        assertArrayEquals(old, d.files[names.old])
        assertFalse(AzuDocSwap.settled(d, names))
        // 下次開 App 答得出來了：照原本的規則換上新內容，紀錄才收得掉
        d.silent.clear()
        assertEquals("換上新內容", AzuDocSwap.recover(d, names, proofOf(d)))
        assertArrayEquals(new, d.files["a.jpg"])
        assertEquals(setOf("a.jpg"), d.files.keys)
        assertTrue(AzuDocSwap.settled(d, names))
    }

    @Test
    fun replace_doesNotStart_whenTheTargetOrTheTempNameGetsNoAnswer() {
        for (quiet in listOf(names.target, names.tmp)) {
            val d = cursorDocs(names.target to old).apply { silent.add(quiet) }
            var recorded = 0
            val r = AzuDocSwap.replace(d, names, verify = notEmpty, prepare = { true }, write = write(new), record = { recorded++; true })
            assertEquals(quiet, AzuSafeWrite.Result.NO_DIRECT_ACCESS, r)
            assertEquals("$quiet：還沒記、還沒建任何檔", 0, recorded)
            assertTrue(quiet, d.created.isEmpty() && d.renamed.isEmpty() && d.deleted.isEmpty())
            assertArrayEquals(old, d.files[names.target])
        }
    }

    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    @Test
    fun realSafDocs_readsEveryQueryThroughTheTestedFunctions() {
        // 正式的 SafDocs 要 Android 才跑得起來：釘住它的兩個查詢都交給上面直接跑過的 nameFrom／rowFrom，
        // 而且不再用「?.use」（Cursor 是 null 時整段跳過、變成 null／false，就是原本分不出來的寫法）。有幾樣不對一次全部列出來
        val saf = code("azu/AzuSafeWrite.kt").substringAfter("private class SafDocs(").substringBefore("    /** 把 [source] 的內容整份複製到 [target]")
        val queryName = saf.substringAfter("private fun queryName(").substringBefore("\n\n")
        val dirThere = saf.substringAfter("private fun dirThere(").substringBefore("\n\n")
        val wrong = ArrayList<String>()
        if (!queryName.contains(".use { c -> AzuDocSwap.nameFrom(c, first = { it.moveToFirst() }, name = { it.getString(0) }) }")) wrong.add("queryName 沒交給 nameFrom")
        if (!dirThere.contains(".use { c -> AzuDocSwap.rowFrom(c) { it.moveToFirst() } }")) wrong.add("dirThere 沒交給 rowFrom")
        for ((fn, body) in listOf("queryName" to queryName, "dirThere" to dirThere)) {
            if (!body.contains("resolver.query(")) wrong.add("$fn 沒有查詢")
            if (body.contains("?.use")) wrong.add("$fn 的 Cursor 是 null 時整段跳過")
            if (body.contains("catch")) wrong.add("$fn 自己接住例外")
            if (body.contains("?: ") || body.contains("== true")) wrong.add("$fn 把 null 補成別的答案")
        }
        assertTrue("SafDocs 的查詢：" + wrong.joinToString("、"), wrong.isEmpty())
    }

    // ================================================================ A4、(b)：紀錄多記的一行

    private val sha = AzuHash.sha256(new)
    private val oldText = "/storage/1234-5678/DCIM/Camera\n" + names.encode()
    private val full = AzuDocSwap.Meta(t0, t0 + 1000L, takenOfB, takenOfA, new.size.toLong(), sha)

    @Test
    fun record_roundTrips_andOldRecordsStillRead() {
        val rec = AzuDocSwap.Record("/storage/1234-5678/DCIM/Camera", names, full)
        assertEquals(rec, AzuDocSwap.Record.decode(rec.encode()))
        // 還沒補記大小和雜湊的（交換還沒開始）
        val early = AzuDocSwap.Meta(t0, t0 + 1000L, "null", noTaken)
        assertEquals(early, AzuDocSwap.Record.decode(AzuDocSwap.Record("/p", names, early).encode())!!.meta)
        // 舊版的紀錄（四行）：照樣讀得進來，沒有多記的那一行。
        // azu27 第十五輪（Codex 抽查第十四輪 B2）改嚴：四行的紀錄（azu26 寫的、或截斷成剛好四行的）不可信（intact = false：
        // 救回時當成原本可能有檔、什麼日期都不寫），原文留著（寫回去時照留）
        assertEquals(
            AzuDocSwap.Record("/storage/1234-5678/DCIM/Camera", names, null, intact = false, raw = oldText),
            AzuDocSwap.Record.decode(oldText),
        )
        assertEquals("沒有多記的那一行，寫出來跟舊版一模一樣", oldText, AzuDocSwap.Record("/storage/1234-5678/DCIM/Camera", names).encode())
        // 新紀錄給舊版讀（降版）：前四行的意思沒變
        assertEquals(names, AzuDocSwap.Names.decode(rec.encode().substringAfter('\n')))
        assertEquals("/storage/1234-5678/DCIM/Camera", rec.encode().substringBefore('\n'))
    }

    @Test
    fun record_readsTheExtraLine_fromTheFifthLine() {
        // 手寫的五行（不靠 Record.encode）
        val line = "m1|$t0|${t0 + 1000L}|$takenOfB|$takenOfA|${new.size}|$sha"
        val got = AzuDocSwap.Record.decode(oldText + "\n" + line)!!
        // azu27 第十五輪（Codex 抽查第十四輪 B2）改嚴：m1（第十三輪以前，沒有檢查碼）照樣讀得懂，但整筆不可信——不拿它補時間、登記拍攝時間
        assertEquals(full, AzuDocSwap.Meta.decode(line))
        assertEquals(null, got.meta)
        assertFalse(got.intact)
        assertEquals(names, got.names)
        assertEquals("/storage/1234-5678/DCIM/Camera", got.parentPath)
        // azu27 第十四輪（Codex 抽查第十三輪 A1）：寫出來的換成 m2——最後多原檔的大小和雜湊兩欄（沒記是 -1 和空字串）；m1 照樣讀（上面）
        assertEquals("寫出來的是 m2", "m2" + line.removePrefix("m1") + "|-1|", full.encode())
        val before = full.copy(beforeSize = 12L, beforeSha = "b".repeat(64))
        val line2 = "m2" + line.removePrefix("m1") + "|12|" + "b".repeat(64)
        assertEquals(line2, before.encode())
        assertEquals(before, AzuDocSwap.Meta.decode(line2))
        assertTrue(before.hasBefore)
        assertFalse(full.hasBefore)
    }

    @Test
    fun meta_withoutAFullHash_hasNoContent() {
        assertTrue(full.hasContent)
        assertFalse(full.copy(newSha = "").hasContent)
        assertFalse("雜湊不完整不算記了", full.copy(newSha = "abc").hasContent)
        assertFalse(full.copy(newSha = sha + "0").hasContent)
    }

    @Test
    fun meta_withoutASize_hasNoContent() {
        assertFalse(full.copy(newSize = -1L).hasContent)
        assertTrue("空檔的大小是 0，也是記了", full.copy(newSize = 0L).hasContent)
    }

    @Test
    fun record_anExtraLineThatCannotBeRead_countsAsNotRecorded_theNamesStillRead() {
        val bad = listOf(
            "", "garbage", "m1", "m1|1|2|a|b|3", "m1|1|2|a|b|3|c|d", // 欄位數不對
            "m9|1|2|a|b|3|c", // 不認得的版本
            "m1|x|2|a|b|3|c", "m1|1|x|a|b|3|c", "m1|1|2|a|b|x|c", // 數字欄不是數字
            "m1|1|2||b|3|c", "m1|1|2|a||3|c", // 拍攝時間欄是空的
        )
        val wrong = bad.mapNotNull { line ->
            try {
                val got = AzuDocSwap.Record.decode(oldText + "\n" + line)
                when {
                    got == null -> "「$line」整筆讀不出來"
                    got.names != names -> "「$line」檔名讀錯"
                    got.meta != null -> "「$line」被當成有記"
                    else -> null
                }
            } catch (e: Exception) {
                "「$line」丟例外"
            }
        }
        // 當成沒記：救回時照舊只重新掃描，不補時間、不登記拍攝時間
        assertTrue("看不懂的那一行：" + wrong.joinToString("、"), wrong.isEmpty())
    }

    @Test
    fun record_withoutThreeNames_cannotBeRead() {
        assertNull(AzuDocSwap.Record.decode("/p\na.jpg\n.tmp"))
        assertNull(AzuDocSwap.Record.decode("/p"))
        assertNull(AzuDocSwap.Record.decode(""))
    }

    // ---------------------------------------------------------------- 新內容確認好、記好了才換

    /** 不會查詢失敗的假資料夾（跟 AzuDocSwapTest 的一樣），多記改名的次數 */
    private class MemDocs : AzuDocSwap.Docs {
        val files = LinkedHashMap<String, ByteArray>()
        var renames = 0
        override fun exists(name: String) = name in files
        override fun create(name: String): OutputStream? {
            if (name in files) return null
            files[name] = ByteArray(0)
            return object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    files[name] = toByteArray()
                }
            }
        }

        override fun open(name: String): InputStream? = files[name]?.inputStream()
        override fun rename(from: String, to: String): Boolean {
            if (from !in files || to in files) return false
            renames++
            files[to] = files.remove(from)!!
            return true
        }

        override fun delete(name: String) = files.remove(name) != null
    }

    @Test
    fun ready_isAskedOnce_afterTheNewContentIsVerified_andBeforeAnyRename() {
        for (existed in listOf(true, false)) {
            val d = MemDocs().apply { if (existed) files["a.jpg"] = old }
            val order = ArrayList<String>()
            var atReady: Triple<List<Byte>?, List<Byte>?, Int>? = null
            val r = AzuDocSwap.replace(
                d, names,
                verify = { docs, n -> order.add("verify"); notEmpty(docs, n) },
                prepare = { order.add("prepare"); true },
                write = { order.add("write"); it.write(new); true },
                record = { order.add("record"); true },
                ready = {
                    order.add("ready")
                    atReady = Triple(d.files[names.tmp]?.toList(), d.files["a.jpg"]?.toList(), d.renames)
                    true
                },
            )
            assertEquals(AzuSafeWrite.Result.OK, r)
            assertEquals("existed=$existed", listOf("record", "write", "prepare", "verify", "ready"), order)
            assertEquals("這時候暫存檔已經是整份新內容", new.toList(), atReady!!.first)
            assertEquals("目標還沒動", if (existed) old.toList() else null, atReady!!.second)
            assertEquals("還沒改過任何檔名", 0, atReady!!.third)
            assertArrayEquals(new, d.files["a.jpg"])
            assertEquals(setOf("a.jpg"), d.files.keys)
        }
    }

    private val refusals: List<Pair<String, () -> Boolean>> = listOf("回傳 false" to { false }, "丟例外" to { throw IllegalStateException("空間滿了") })

    /** 新內容寫好、確認過了，但記不下來（[ready] 不成）：回傳那時候的資料夾和結果 */
    private fun refused(existed: Boolean, ready: () -> Boolean): Pair<MemDocs, AzuSafeWrite.Result> {
        val d = MemDocs().apply { if (existed) files["a.jpg"] = old }
        return d to AzuDocSwap.replace(d, names, verify = notEmpty, prepare = { true }, write = write(new), ready = ready)
    }

    @Test
    fun ready_thatCannotRecord_returnsNoDirectAccess() {
        for ((label, ready) in refusals) {
            for (existed in listOf(true, false)) {
                // 跟一開始記不下來一樣，讓呼叫的人走原本的寫法
                assertEquals("$label／existed=$existed", AzuSafeWrite.Result.NO_DIRECT_ACCESS, refused(existed, ready).second)
            }
        }
    }

    @Test
    fun ready_thatCannotRecord_renamesNothing_andLeavesTheTargetAsItWas() {
        for ((label, ready) in refusals) {
            for (existed in listOf(true, false)) {
                val d = refused(existed, ready).first
                assertEquals("$label／existed=$existed：沒有改過任何檔名", 0, d.renames)
                assertEquals("$label／existed=$existed：目標沒動", if (existed) old.toList() else null, d.files["a.jpg"]?.toList())
            }
        }
    }

    @Test
    fun ready_thatCannotRecord_keepsTheVerifiedTempFile() {
        // azu27 第十六輪（Codex 抽查第十五輪 A2）換成更嚴的：原本釘「自己剛建的暫存檔要收掉」（測試名字也是 removesTheTempFile）。
        // 走到這裡暫存檔已經驗證過，是那次編輯唯一確認過的一份；別的寫法還沒寫成就刪掉，寫不成時編輯成果就沒了。
        // 現在要留著，而且內容跟寫進去的一個位元組都不差
        for ((label, ready) in refusals) {
            for (existed in listOf(true, false)) {
                val files = refused(existed, ready).first.files
                assertTrue("$label／existed=$existed：驗證過的暫存檔留著", names.tmp in files)
                assertEquals("$label／existed=$existed：內容沒變", new.toList(), files[names.tmp]?.toList())
            }
        }
    }

    @Test
    fun ready_isNotAsked_whenTheNewContentIsNotGood() {
        val d = MemDocs().apply { files["a.jpg"] = old }
        var asked = 0
        assertEquals(AzuSafeWrite.Result.FAILED, AzuDocSwap.replace(d, names, verify = notEmpty, prepare = { true }, write = { false }, ready = { asked++; true }))
        assertEquals(AzuSafeWrite.Result.FAILED, AzuDocSwap.replace(d, names, verify = { _, _ -> false }, prepare = { true }, write = write(new), ready = { asked++; true }))
        assertEquals(AzuSafeWrite.Result.FAILED, AzuDocSwap.replace(d, names, verify = notEmpty, prepare = { false }, write = write(new), ready = { asked++; true }))
        assertEquals(0, asked)
    }

    // ---------------------------------------------------------------- 救回之後留著的是哪一份

    private val copyOfNew = AzuHash.Copied(new.size.toLong(), sha)
    private val never = { throw AssertionError("用不到就不該問") }

    /** 剛換上的、已經換上只剩舊檔沒刪的、整個換完只差收尾的（什麼都不用做）：三種都只看內容 */
    private val dids = listOf("換上新內容", "刪掉換下來的舊檔", "")

    @Test
    fun leftAfter_putBack_isTheOriginal_withoutReadingAnything() {
        assertEquals(Left.ORIGINAL, AzuDocSwap.leftAfter(AzuDocSwap.DID_PUT_BACK, full, never, never))
        assertEquals("舊紀錄也一樣", Left.ORIGINAL, AzuDocSwap.leftAfter(AzuDocSwap.DID_PUT_BACK, null, never, never))
        assertEquals("放回原檔", AzuDocSwap.DID_PUT_BACK)
    }

    @Test
    fun leftAfter_contentThatMatchesTheRecord_isTheNewContent() {
        for (did in dids) assertEquals(did, Left.NEW, AzuDocSwap.leftAfter(did, full, { Seen.YES }, { copyOfNew }))
    }

    @Test
    fun leftAfter_sameSizeButDifferentContent_isNotTheNewContent() {
        // 後來別人放進同一個位置的檔、沒換成又改回去的原檔
        val other = AzuHash.Copied(new.size.toLong(), AzuHash.sha256(old))
        for (did in dids) assertEquals(did, Left.OTHER, AzuDocSwap.leftAfter(did, full, { Seen.YES }, { other }))
    }

    @Test
    fun leftAfter_sameHashButDifferentSize_isNotTheNewContent() {
        // 照理不會有；兩樣都要對
        for (did in dids) assertEquals(did, Left.OTHER, AzuDocSwap.leftAfter(did, full, { Seen.YES }, { AzuHash.Copied(new.size + 1L, sha) }))
    }

    @Test
    fun leftAfter_targetGone_isNotTheNewContent_andNotRetried() {
        for (did in dids) assertEquals(did, Left.OTHER, AzuDocSwap.leftAfter(did, full, { Seen.NO }, never))
    }

    @Test
    fun leftAfter_targetThatCannotBeSeen_isRetriedLater() {
        // 這次確認不了，下次再看（不能當成「不是新內容」把紀錄收掉）
        for (did in dids) assertEquals(did, Left.RETRY, AzuDocSwap.leftAfter(did, full, { Seen.UNKNOWN }, never))
    }

    @Test
    fun leftAfter_contentThatCannotBeRead_isRetriedLater() {
        for (did in dids) assertEquals(did, Left.RETRY, AzuDocSwap.leftAfter(did, full, { Seen.YES }, { null }))
    }

    @Test
    fun leftAfter_recordsWithoutTheContentHash_cannotTell() {
        // 舊紀錄（沒有多記的那一行）、交換還沒開始就被砍掉的（還沒補記雜湊）：沒有雜湊可比，不用問
        assertEquals(Left.OTHER, AzuDocSwap.leftAfter("換上新內容", null, never, never))
        assertEquals(Left.OTHER, AzuDocSwap.leftAfter("", full.copy(newSize = -1L, newSha = ""), never, never))
    }

    // ---------------------------------------------------------------- 媒體庫怎麼收尾

    private val everyCase = listOf(true to true, true to false, false to true, false to false) // fresh to mayWrite
    private val unknownCodes = listOf("absent", "zero", "failed")
    private val notRecorded = listOf(null, AzuDirectJournal.NO_TAKEN, "garbage")

    @Test
    fun planForSwap_aKnownDate_isRegisteredBeforeTheRescan() {
        for ((fresh, mayWrite) in everyCase) assertEquals("fresh=$fresh mayWrite=$mayWrite", valueA, AzuDirectRecover.planForSwap(takenOfA, fresh, mayWrite).keep)
    }

    @Test
    fun planForSwap_aKnownDate_isComparedAfterTheRescan() {
        for ((fresh, mayWrite) in everyCase) assertEquals("fresh=$fresh mayWrite=$mayWrite", valueA, AzuDirectRecover.planForSwap(takenOfA, fresh, mayWrite).check)
    }

    @Test
    fun planForSwap_aDateThatWasEmpty_isAKnownValueToo() {
        // 原本就沒有拍攝時間：掃描之後要放回「空的」
        for ((fresh, mayWrite) in everyCase) assertEquals("fresh=$fresh mayWrite=$mayWrite", Taken.Null, AzuDirectRecover.planForSwap("null", fresh, mayWrite).keep)
    }

    @Test
    fun planForSwap_aRecordedDate_alwaysRescans() {
        // 檔案是改名換上、換回去的，媒體庫那一筆不一定還對得上
        for (code in listOf(takenOfA, "null") + unknownCodes) {
            for ((fresh, mayWrite) in everyCase) assertTrue("$code fresh=$fresh mayWrite=$mayWrite", AzuDirectRecover.planForSwap(code, fresh, mayWrite).scan)
        }
    }

    @Test
    fun planForSwap_noRecordedDate_stillRescans() {
        for (code in notRecorded) {
            for ((fresh, mayWrite) in everyCase) assertTrue("$code fresh=$fresh mayWrite=$mayWrite", AzuDirectRecover.planForSwap(code, fresh, mayWrite).scan)
        }
    }

    @Test
    fun planForSwap_noRecordedDate_forcesNothing() {
        // 舊紀錄沒記（null）、紀錄裡寫的是沒有值可記、看不懂的字：不登記、不比
        for (code in notRecorded) {
            for ((fresh, mayWrite) in everyCase) {
                val plan = AzuDirectRecover.planForSwap(code, fresh, mayWrite)
                assertNull("$code fresh=$fresh mayWrite=$mayWrite", plan.keep)
                assertNull("$code fresh=$fresh mayWrite=$mayWrite", plan.check)
            }
        }
    }

    @Test
    fun planForSwap_anUnknownDate_newContentOnAndroid8to10_keepsTheOldRowFromBeingPutBack() {
        // 登記成「沒有這一筆」：掃描後不寫任何值；掃描前那一筆是被換掉那張的，不能被放回去
        for (code in unknownCodes) {
            val plan = AzuDirectRecover.planForSwap(code, fresh = true, mayWrite = true)
            assertEquals(code, Taken.Absent, plan.keep)
            assertNull(code, plan.check)
        }
    }

    @Test
    fun planForSwap_anUnknownDate_originalPutBack_registersNothing() {
        // 掃描前那一筆就是它自己的
        for (code in unknownCodes) assertNull(code, AzuDirectRecover.planForSwap(code, fresh = false, mayWrite = true).keep)
    }

    @Test
    fun planForSwap_anUnknownDate_onAndroid11_registersNothing() {
        // App 不能寫媒體庫的拍攝時間
        for (code in unknownCodes) assertNull(code, AzuDirectRecover.planForSwap(code, fresh = true, mayWrite = false).keep)
    }

    // ================================================================ 整段跑：真的資料夾當記憶卡

    /**
     * 拿真的資料夾當記憶卡（內容、修改時間都是真的檔案）。
     * [killAtRename]：第幾次改名的時候整個程式被砍掉（那一次還沒改）；[killOnDelete]：刪這種名字的時候被砍掉；
     * 被砍掉之後（[dead]）什麼都不能再做——存檔那一段最後收紀錄的地方也一樣做不了。
     * [unreadable]：這個名字打不開；[unseen]：這個名字查不出來在不在
     */
    private class DirDocs(val dir: File) : AzuDocSwap.Docs {
        var killAtRename = -1
        var killOnDelete: (String) -> Boolean = { false }
        var dead = false
        var renames = 0
        var unreadable: (String) -> Boolean = { false }
        var unseen: (String) -> Boolean = { false }
        var beforeRename: (Int) -> Unit = {}
        val deleted = ArrayList<String>()

        private fun alive() {
            if (dead) throw Killed()
        }

        private fun die(): Nothing {
            dead = true
            throw Killed()
        }

        override fun exists(name: String): Boolean = seen(name) == Seen.YES

        override fun seen(name: String): Seen {
            alive()
            return if (unseen(name)) Seen.UNKNOWN else if (File(dir, name).isFile) Seen.YES else Seen.NO
        }

        override fun create(name: String): OutputStream? {
            alive()
            return if (File(dir, name).exists()) null else FileOutputStream(File(dir, name))
        }

        override fun open(name: String): InputStream? {
            alive()
            return if (unreadable(name)) null else File(dir, name).takeIf { it.isFile }?.inputStream()
        }

        override fun rename(from: String, to: String): Boolean {
            alive()
            if (!File(dir, from).isFile || File(dir, to).exists()) return false
            renames++
            beforeRename(renames)
            if (renames == killAtRename) die()
            return File(dir, from).renameTo(File(dir, to))
        }

        override fun delete(name: String): Boolean {
            alive()
            if (killOnDelete(name)) die()
            return File(dir, name).delete().also { if (it) deleted.add(name) }
        }
    }

    private fun photo(name: String = "乙.jpg", bytes: ByteArray = old): File = File(card, name).apply {
        writeBytes(bytes)
        setLastModified(t0)
    }

    /** 存一次（測試的內容不是真的圖：「打得開」換成「不是空的」） */
    private fun save(docs: AzuDocSwap.Docs, target: File, bytes: ByteArray = new, stamp: AzuSafeWrite.Stamp? = null, newFileTime: Long = 0L) =
        AzuSafeWrite.replaceInDocs(docs, target, verify = notEmpty, newFileTime = newFileTime, stamp = stamp, write = write(bytes))

    /** 把甲另存、蓋過記憶卡上的乙：媒體庫裡乙的拍攝時間查得到，這次操作登記的是甲的 */
    private fun savingAOverB(f: File) {
        AzuSafeWrite.takenProbe = { takenOfB }
        AzuTakenKeep.keep(f.absolutePath, valueA, AzuTakenKeep.newOp())
    }

    private fun safDir() = File(appFiles, "azu_safe_write_saf")

    private fun records(): List<File> = safDir().listFiles()?.toList() ?: emptyList()

    private fun recordOf(): AzuDocSwap.Record = AzuDocSwap.Record.decode(records().single().readText())!!

    /** 紀錄裡多記的那一行哪幾欄跟該有的不一樣（一次全部列出來） */
    private fun assertMeta(what: String, want: AzuDocSwap.Meta, got: AzuDocSwap.Meta?) {
        val wrong = ArrayList<String>()
        if (got == null) {
            wrong.add("整行沒有")
        } else {
            if (want.beforeTime != got.beforeTime) wrong.add("原檔的修改時間 ${got.beforeTime}")
            if (want.newTime != got.newTime) wrong.add("換上之後該有的修改時間 ${got.newTime}")
            if (want.taken != got.taken) wrong.add("原檔的拍攝時間 ${got.taken}")
            if (want.editedTaken != got.editedTaken) wrong.add("新內容的拍攝時間 ${got.editedTaken}")
            if (want.newSize != got.newSize) wrong.add("新內容的大小 ${got.newSize}")
            if (want.newSha != got.newSha) wrong.add("新內容的雜湊")
        }
        assertTrue("$what，紀錄多記的那一行不對：" + wrong.joinToString("、"), wrong.isEmpty())
    }

    /** 下次開 App（紀錄已經放超過 60 秒；上一個行程登記的拍攝時間都不在了） */
    private fun relaunch(
        mayWrite: Boolean = true,
        docs: DirDocs = DirDocs(card),
        fileOf: (String) -> File = { File(it) },
        aside: (String, String, String, String?) -> Unit = { _, _, _, _ -> },
        edited: (String, String, String, Boolean) -> Unit = { _, _, _, _ -> },
    ): List<AzuDirectRecover.Item> {
        records().forEach { it.setLastModified(System.currentTimeMillis() - 120_000L) }
        AzuTakenKeep.clearForTest()
        AzuDirectJournal.resetForTest(journalDir)
        return AzuSafeWrite.recoverSafIn({ if (File(it) == card) docs else null }, mayWrite, fileOf = fileOf, editedAside = edited, setAside = aside)
    }

    /** 存到一半、第 [n] 次改名的時候被砍掉（那一次還沒改） */
    private fun killedAtRename(f: File, n: Int, newFileTime: Long = 0L) {
        try {
            save(DirDocs(card).apply { killAtRename = n }, f, newFileTime = newFileTime)
            fail("應該被砍掉")
        } catch (e: Killed) {
        }
    }

    /** 存到一半、兩次改名中間被砍掉：原檔已經改成舊檔名、新內容還在暫存檔名 */
    private fun killedBetweenTheRenames(f: File) {
        killedAtRename(f, 2)
        assertFalse("原本的位置現在沒有檔", f.exists())
        assertEquals("暫存檔、舊檔名各一個", 2, card.list()!!.size)
    }

    /** 整個換完（兩次改名、刪舊檔都做了），改修改時間的那一刻被砍掉 */
    private fun killedWhileSettingTheTime(f: File, newFileTime: Long = 0L) {
        val docs = DirDocs(card)
        val dying = object : File(f.path) {
            override fun setLastModified(time: Long): Boolean {
                docs.dead = true
                throw Killed()
            }
        }
        try {
            save(docs, dying, newFileTime = newFileTime)
            fail("應該被砍掉")
        } catch (e: Killed) {
        }
    }

    /** Codex A4、(b) 的情境：甲另存蓋過記憶卡上的乙，換到一半（兩次改名中間）被砍掉；下次開 App 救回 */
    private fun recoveredAfterBeingKilledBetweenTheRenames(mayWrite: Boolean = true): Pair<File, List<AzuDirectRecover.Item>> {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        return f to relaunch(mayWrite)
    }

    // ---------------------------------------------------------------- 存檔的時候記了什麼

    @Test
    fun theRecordCarriesTheTimesAndBothDates_fromTheStart_withoutAHashYet() {
        val f = photo()
        savingAOverB(f)
        var count = -1
        var atWrite: AzuDocSwap.Meta? = null
        val r = AzuSafeWrite.replaceInDocs(DirDocs(card), f, verify = notEmpty, write = { out ->
            count = records().size
            atWrite = records().singleOrNull()?.let { AzuDocSwap.Record.decode(it.readText()) }?.meta
            out.write(new)
            true
        })
        assertEquals(AzuSafeWrite.Result.OK, r)
        assertEquals("開始寫暫存檔的時候，紀錄已經在了", 1, count)
        assertMeta("開始寫暫存檔的時候", AzuDocSwap.Meta(t0, t0 + 1000L, takenOfB, takenOfA), atWrite)
    }

    @Test
    fun theContentHashIsOnDisk_beforeTheFirstRename_andTheRecordIsGoneAfterAnOrdinarySave() {
        val f = photo()
        savingAOverB(f)
        var atFirstRename: AzuDocSwap.Meta? = null
        var atSecondRename: AzuDocSwap.Meta? = null
        val docs = DirDocs(card).apply {
            beforeRename = { n ->
                if (n == 1) atFirstRename = recordOf().meta
                if (n == 2) atSecondRename = recordOf().meta
            }
        }
        val s = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.OK, save(docs, f, stamp = s))
        assertMeta("第一次改名之前", full, atFirstRename)
        assertMeta("第二次改名之前", full, atSecondRename)
        assertArrayEquals(new, f.readBytes())
        assertEquals(t0 + 1000L, f.lastModified())
        assertEquals(t0 + 1000L, s.time)
        assertTrue(s.applied)
        assertTrue("正常存完，紀錄收掉", records().isEmpty())
        assertEquals(setOf("乙.jpg"), card.list()!!.toSet())
        assertTrue("沒有東西要救", relaunch().isEmpty())
    }

    @Test
    fun whatIsWrittenIntoTheTempFileAfterwards_isPartOfTheRecordedContent() {
        // 暫存檔寫好之後還會把 EXIF 抄進去（prepare）：記的要是抄完之後的內容，不然救回時對不上、補不到時間
        val f = photo()
        savingAOverB(f)
        val exif = "+EXIF".toByteArray()
        try {
            AzuSafeWrite.replaceInDocs(
                DirDocs(card).apply { killAtRename = 2 }, f, verify = notEmpty,
                prepare = { p -> File(p).appendBytes(exif); true }, write = write(new),
            )
            fail("應該被砍掉")
        } catch (e: Killed) {
        }
        val whole = new + exif
        assertMeta("抄完 EXIF 之後", full.copy(newSize = whole.size.toLong(), newSha = AzuHash.sha256(whole)), recordOf().meta)
        val items = relaunch()
        assertArrayEquals(whole, f.readBytes())
        assertEquals(t0 + 1000L, f.lastModified())
        assertEquals(t0 + 1000L, items.single().time)
    }

    @Test
    fun probeThatThrows_orIsNotSet_recordsNoDate_andTheSaveStillWorks() {
        val throwing: (String) -> String = { throw IllegalStateException("媒體庫出錯") }
        val probes: List<Pair<String, ((String) -> String)?>> = listOf("查詢丟例外" to throwing, "沒有設定" to null)
        for ((label, probe) in probes) {
            val f = photo("$label.jpg")
            AzuSafeWrite.takenProbe = probe
            var seen: AzuDocSwap.Meta? = null
            val docs = DirDocs(card).apply { beforeRename = { n -> if (n == 1) seen = recordOf().meta } }
            assertEquals(label, AzuSafeWrite.Result.OK, save(docs, f))
            assertMeta(label, AzuDocSwap.Meta(t0, t0 + 1000L, noTaken, noTaken, new.size.toLong(), sha), seen)
            assertArrayEquals(new, f.readBytes())
            assertEquals(t0 + 1000L, f.lastModified())
        }
    }

    @Test
    fun newFileOnTheCard_recordsNoDateForAFileThatWasNotThere() {
        // 另存成記憶卡上的新檔名：被蓋掉的那一張不存在，沒有它的拍攝時間可記，也不用去查；修改時間沿用來源的
        val f = File(card, "新檔.jpg")
        AzuSafeWrite.takenProbe = { throw AssertionError("原本沒有這個檔，不用查") }
        AzuTakenKeep.keep(f.absolutePath, valueA, AzuTakenKeep.newOp())
        var seen: AzuDocSwap.Meta? = null
        val docs = DirDocs(card).apply { beforeRename = { n -> if (n == 1) seen = recordOf().meta } }
        assertEquals(AzuSafeWrite.Result.OK, save(docs, f, newFileTime = t0))
        assertMeta("另存成新檔", AzuDocSwap.Meta(0L, t0, noTaken, takenOfA, new.size.toLong(), sha), seen)
        assertEquals(t0, f.lastModified())
    }

    @Test
    fun tempThatCannotBeReadBack_isNotSwappedIn() {
        // 暫存檔寫好了卻讀不回來（算不出雜湊）：不換，目標沒動。
        // azu27 第十六輪（Codex 抽查第十五輪 A2）換成更嚴的：原本釘「暫存檔和紀錄都收掉」。它驗證過（打得開），只是這一刻讀不回來，
        // 不能當成沒用的刪掉：暫存檔留著、內容不變，紀錄也留著（下次開 App 靠它找到；紀錄沒記到雜湊，會改名成「-可能不完整」留著）
        val f = photo()
        savingAOverB(f)
        var verified = false
        val docs = DirDocs(card).apply { unreadable = { verified && it.endsWith(".azusave.tmp") } }
        val r = AzuSafeWrite.replaceInDocs(docs, f, verify = { d, n -> notEmpty(d, n).also { verified = true } }, write = write(new))
        assertEquals(AzuSafeWrite.Result.NO_DIRECT_ACCESS, r)
        assertEquals(0, docs.renames)
        assertArrayEquals(old, f.readBytes())
        assertEquals(t0, f.lastModified())
        val kept = card.list()!!.single { it.endsWith(".azusave.tmp") }
        assertEquals(setOf("乙.jpg", kept), card.list()!!.toSet())
        assertArrayEquals(new, File(card, kept).readBytes())
        assertEquals("紀錄留著、指著那個暫存檔", kept, recordOf().names.tmp)
    }

    @Test
    fun recordThatCannotBeUpdatedWithTheHash_stopsTheSwap() {
        // 開始前的那一筆寫進去了；之後紀錄檔寫不進去（那個檔名被一個不是空的資料夾佔住）：不換
        val f = photo()
        savingAOverB(f)
        val docs = DirDocs(card)
        var blocked = false
        val r = AzuSafeWrite.replaceInDocs(docs, f, verify = notEmpty, write = { out ->
            val record = records().single()
            blocked = record.delete() && record.mkdirs() && File(record, "inner").createNewFile()
            out.write(new)
            true
        })
        assertTrue("測試自己要先把紀錄的位置佔住", blocked)
        assertEquals(AzuSafeWrite.Result.NO_DIRECT_ACCESS, r)
        assertEquals("沒有改過任何檔名", 0, docs.renames)
        assertArrayEquals(old, f.readBytes())
        assertEquals(t0, f.lastModified())
        // azu27 第十六輪（Codex 抽查第十五輪 A2）換成更嚴的：原本釘「暫存檔收掉了」。驗證過的編輯成果留著、內容不變
        // （退回別的寫法寫成、內容對得上才收，見 AzuSafRound16CasesTest）
        val kept = card.list()!!.single { it.endsWith(".azusave.tmp") }
        assertEquals(setOf("乙.jpg", kept), card.list()!!.toSet())
        assertArrayEquals(new, File(card, kept).readBytes())
    }

    // ---------------------------------------------------------------- 救回：換上新內容

    @Test
    fun savedOverAnotherPhoto_killedBetweenTheRenames_theNewContentIsSwappedIn_withTheTimePlusOneSecond() {
        // 原本：救回只把暫存檔改成原本的檔名——修改時間是寫暫存檔的那一刻
        val (f, _) = recoveredAfterBeingKilledBetweenTheRenames()
        assertArrayEquals("換上新內容", new, f.readBytes())
        assertEquals(setOf("乙.jpg"), card.list()!!.toSet())
        assertEquals("修改時間＝原本的 + 1 秒", t0 + 1000L, f.lastModified())
        assertTrue("紀錄收掉了", records().isEmpty())
        assertTrue("修改時間改上去了，不用留補時間的紀錄", AzuDirectJournal.all().isEmpty())
        assertTrue("再開一次沒有東西要救", relaunch().isEmpty())
    }

    @Test
    fun savedOverAnotherPhoto_killedBetweenTheRenames_theMediaStoreTimeIsFixedAfterTheRescan() {
        val (f, items) = recoveredAfterBeingKilledBetweenTheRenames()
        val item = items.single()
        assertEquals(f, File(item.path))
        assertEquals("掃描完，媒體庫的修改時間也照原本的 + 1 秒", t0 + 1000L, item.time)
    }

    @Test
    fun savedOverAnotherPhoto_killedBetweenTheRenames_isSettledWithTheDateOfTheNewContent() {
        // 原本：拍攝時間照掃描的結果（Android 8～10 會被放回掃描前那一筆＝被換掉那張的）
        val (_, items) = recoveredAfterBeingKilledBetweenTheRenames()
        assertEquals("留著的是甲的內容：登記甲的拍攝時間，不是被換掉那張的", valueA, items.single().plan.keep)
    }

    @Test
    fun savedOverAnotherPhoto_killedBetweenTheRenames_theDateIsComparedAfterTheRescan_onAndroid11Too() {
        val (_, items) = recoveredAfterBeingKilledBetweenTheRenames(mayWrite = false)
        assertEquals(valueA, items.single().plan.check)
    }

    @Test
    fun contentThatWasConfirmed_isMarkedSo() {
        // 同一個路徑有兩筆收尾時，留確認過內容的那一筆（AzuDirectRecover.onePerPath）
        val (_, items) = recoveredAfterBeingKilledBetweenTheRenames()
        assertTrue(items.single().confirmed)
    }

    @Test
    fun recovery_changesTheThumbnailKey_ofTheNewContent() {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        val key = card.path + "/乙.jpg" // 救回用的寫法：資料夾＋「/」＋檔名
        val before = AzuThumbKeys.suffix(key)
        relaunch()
        assertNotEquals("內容換了，縮圖要重做", before, AzuThumbKeys.suffix(key))
    }

    @Test
    fun alreadySwappedIn_onlyTheOldFileLeft_getsTheSameFinish() {
        // 新內容已經換上、舊檔還沒刪的時候被砍掉
        val f = photo()
        savingAOverB(f)
        try {
            save(DirDocs(card).apply { killOnDelete = { it.endsWith(".azuold.tmp") } }, f)
            fail("應該被砍掉")
        } catch (e: Killed) {
        }
        assertArrayEquals(new, f.readBytes())
        assertNotEquals("換上了，但修改時間還沒改", t0 + 1000L, f.lastModified())
        assertEquals(2, card.list()!!.size)

        val docs = DirDocs(card)
        val items = relaunch(docs = docs)
        assertEquals("舊檔刪掉了", 1, docs.deleted.size)
        assertEquals(setOf("乙.jpg"), card.list()!!.toSet())
        assertArrayEquals(new, f.readBytes())
        assertEquals(t0 + 1000L, f.lastModified())
        assertEquals(t0 + 1000L, items.single().time)
        assertEquals(valueA, items.single().plan.keep)
        assertTrue(records().isEmpty())
    }

    @Test
    fun wholeSwapDone_killedBeforeTheTimeWasSet_isFinishedOnTheNextLaunch() {
        // 兩次改名、刪舊檔都做完了，改修改時間的那一刻被砍掉：重開時三個檔名都是該有的樣子，沒有檔要動。
        // 原本這種直接把紀錄收掉——修改時間永遠停在寫暫存檔的那一刻，連重新掃描都沒有（媒體庫還是被換掉那張的資料）
        val f = photo()
        savingAOverB(f)
        killedWhileSettingTheTime(f)
        assertEquals(setOf("乙.jpg"), card.list()!!.toSet())
        assertArrayEquals(new, f.readBytes())
        assertEquals("被砍掉的時候紀錄還在", 1, records().size)

        val again = DirDocs(card)
        val items = relaunch(docs = again)
        assertEquals("沒有檔要動", 0, again.renames + again.deleted.size)
        assertEquals(t0 + 1000L, f.lastModified())
        val item = items.single()
        assertEquals(f, File(item.path))
        assertEquals(t0 + 1000L, item.time)
        assertEquals(valueA, item.plan.keep)
        assertTrue(records().isEmpty())
    }

    @Test
    fun timeThatCannotBeSetOnTheCard_leavesTheUsualRecord_andTheNextSaveSettlesItFirst() {
        // 記憶卡上檔案的修改時間改不上去：跟正常存檔一樣留一筆「只差修改時間」的紀錄，媒體庫的照樣補（掃描完）
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        val items = relaunch(fileOf = { p ->
            object : File(p) {
                override fun setLastModified(time: Long): Boolean = false
            }
        })
        assertArrayEquals(new, f.readBytes())
        assertNotEquals(t0 + 1000L, f.lastModified())
        assertEquals("媒體庫的修改時間掃描完補成這個", t0 + 1000L, items.single().time)
        val left = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, left.phase)
        assertEquals(f, File(left.target))
        assertEquals(t0 + 1000L, left.newTime)
        assertEquals("寫入前的時間也記著（之後查得到這張原本是什麼時候的）", t0, left.beforeTime)
        assertEquals("連內容雜湊一起記，之後才對得出還是不是這一份", sha, left.newSha)
        assertTrue("交換的紀錄收掉了（剩下的交給補時間的紀錄）", records().isEmpty())
        // 下一次存這一張（這次改得上去）：先補上次的，這次是原本的 + 2 秒
        val s = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.OK, save(DirDocs(card), f, "第三份".toByteArray(), s))
        assertEquals(t0 + 2000L, s.time)
        assertEquals(t0 + 2000L, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun newFileOnTheCard_killedBeforeTheTimeWasSet_getsTheSourceTime() {
        val f = File(card, "新檔.jpg")
        AzuTakenKeep.keep(f.absolutePath, valueA, AzuTakenKeep.newOp())
        killedWhileSettingTheTime(f, newFileTime = t0)
        val item = relaunch().single()
        assertArrayEquals(new, f.readBytes())
        assertEquals(t0, f.lastModified())
        assertEquals(t0, item.time)
        assertEquals(valueA, item.plan.keep)
        assertTrue(records().isEmpty())
    }

    @Test
    fun unknownDates_areRecordedAsUnknown_andTheTimeIsStillFixed() {
        // 媒體庫查不到乙的拍攝時間（查詢失敗），這次操作也沒有登記：兩個都記成「不知道」
        val f = photo()
        AzuSafeWrite.takenProbe = { "failed" }
        killedBetweenTheRenames(f)
        assertMeta("查不到、沒登記", AzuDocSwap.Meta(t0, t0 + 1000L, "failed", "failed", new.size.toLong(), sha), recordOf().meta)
        relaunch()
        assertEquals("修改時間照樣補", t0 + 1000L, f.lastModified())
    }

    @Test
    fun unknownDates_nothingIsForcedAfterRecovery_andTheOldRowIsNotPutBack() {
        val f = photo()
        AzuSafeWrite.takenProbe = { "failed" }
        killedBetweenTheRenames(f)
        val item = relaunch(mayWrite = true).single()
        assertEquals("Android 8～10：登記成沒有這一筆，掃描後不寫任何值", Taken.Absent, item.plan.keep)
        assertNull(item.plan.check)
    }

    // ---------------------------------------------------------------- 救回：放回原檔、認不出來的

    /** 兩次改名中間被砍掉，之後暫存檔不見了（被清掉）：下次開 App 原檔放回去 */
    private fun putBackAfterTheNewContentWasLost(): Pair<File, List<AzuDirectRecover.Item>> {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        card.listFiles()!!.single { it.name.endsWith(".azusave.tmp") }.delete()
        return f to relaunch()
    }

    @Test
    fun newContentGone_theOriginalIsPutBack_withItsContentAndTimeUntouched() {
        val (f, items) = putBackAfterTheNewContentWasLost()
        assertArrayEquals("原檔放回去了", old, f.readBytes())
        assertEquals(setOf("乙.jpg"), card.list()!!.toSet())
        assertEquals("原檔的修改時間沒動", t0, f.lastModified())
        val item = items.single()
        assertEquals(f, File(item.path))
        assertEquals("媒體庫的修改時間也照原檔的", t0, item.time)
        assertTrue(records().isEmpty())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun newContentGone_theOriginalIsPutBack_isSettledWithItsOwnDate() {
        // 留著的是乙：登記乙的拍攝時間，不是那次要寫的內容（甲）的
        val (_, items) = putBackAfterTheNewContentWasLost()
        assertEquals(valueB, items.single().plan.keep)
        assertEquals(valueB, items.single().plan.check)
    }

    /** 舊版留下的紀錄（四行）：原檔已經改成舊檔名、新內容還在暫存檔名 */
    private fun recoveredFromAnOldRecord(
        t9: Long,
        docs: DirDocs = DirDocs(card),
        told: MutableList<List<Any>> = ArrayList(),
    ): Pair<File, List<AzuDirectRecover.Item>> {
        File(card, names.tmp).apply {
            writeBytes(new)
            setLastModified(t9)
        }
        File(card, names.old).apply {
            writeBytes(old)
            setLastModified(t0)
        }
        // azu27 第十五輪：紀錄檔名要對得上資料夾和暫存檔名（存檔時就是這樣算的；對不上的整筆不動）。原本手寫 1a.txt
        assertTrue(AzuSafeWrite.writeSafRecord(File(safDir(), AzuSafeWrite.safRecordName(card.path, names.tmp)), card.path + "\n" + names.encode()))
        return File(card, "a.jpg") to relaunch(docs = docs, edited = { dir, target, edited, gone -> told.add(listOf(dir, target, edited, gone)) })
    }

    @Test
    fun oldRecordWithoutTheExtraLine_cannotProveTheNewContent_theOriginalGoesBack_theEditIsKept_nothingIsForced() {
        // azu27 第十一輪（Codex 抽查 A-1）：換掉原本的 oldRecordWithoutTheExtraLine_isRecoveredAsBefore_nothingIsForced，換成更嚴的。
        // 原本釘的是「照舊換上新內容」——換上之後原檔跟著刪掉。舊紀錄沒記新內容的雜湊，證明不了暫存檔就是那次確認過的內容，
        // 現在一個都不刪：原檔放回原位（內容、修改時間都沒動），那次編輯的結果改成看得到的名字留著，並告訴使用者。
        // 原本的另一半「沒有記修改時間、拍攝時間，就不補、不登記」照樣釘著，而且兩個檔都要
        val t9 = t0 + 86_400_000L
        val docs = DirDocs(card)
        val told = ArrayList<List<Any>>()
        val (f, items) = recoveredFromAnOldRecord(t9, docs, told)
        assertArrayEquals("原檔放回原位", old, f.readBytes())
        assertEquals("原檔的修改時間沒有被改", t0, f.lastModified())
        val kept = File(card, "a-編輯後-可能不完整.jpg")
        assertArrayEquals("那次編輯的結果還在", new, kept.readBytes())
        assertEquals("它的修改時間也沒有被改", t9, kept.lastModified())
        assertEquals(setOf("a.jpg", kept.name), card.list()!!.toSet())
        assertTrue("一個都沒刪", docs.deleted.isEmpty())
        assertEquals("要告訴使用者", listOf(listOf<Any>(card.path, "a.jpg", kept.name, false)), told)
        // azu27 第十五輪（Codex 抽查第十四輪 A1，規則 (c)）改嚴：原本兩個檔都只重新掃描（不帶值）。舊紀錄證明不了任何一份，
        // 現在連重新掃描都不做（Android 8～10 的記憶卡上重掃會把沒有 EXIF 的拍攝時間洗成檔案時間）
        assertTrue(items.isEmpty())
        assertTrue(records().isEmpty())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun oldRecordWithoutTheExtraLine_nothingIsMarkedAsConfirmedContent() {
        // azu27 第十一輪：換掉原本的 oldRecordWithoutTheExtraLine_isNotMarkedAsConfirmedContent（原本救回的清單只有一筆）。
        // 現在有兩筆（放回去的原檔、改名留著的編輯結果），兩筆都不能標成確認過的內容。
        // azu27 第十五輪改嚴：舊紀錄證明不了任何一份，一筆都不發（不重新掃描、不登記）
        val (_, items) = recoveredFromAnOldRecord(t0 + 86_400_000L)
        assertTrue(items.isEmpty())
    }

    @Test
    fun killedBeforeTheFirstRename_theOriginalStays_theFinishedEditIsKept_andOnlyItIsSettled_withItsDates() {
        // azu27 第十二輪（Codex 抽查 A-1）：換掉原本的 killedBeforeTheFirstRename_theOriginalStays_andIsOnlyRescanned，換成更嚴的。
        // 原本釘的是「多出來的暫存檔收掉」。目標在、暫存檔也在的樣子，也可能是上一次開 App 把原檔放回原位、暫存檔沒改成名字留下來的
        // （那時它是那次編輯唯一的一份），從檔案分不出來——所以證明不了目標就是那次的新內容，就不刪暫存檔。
        // 新內容寫好、雜湊也記了，還沒改任何檔名就被砍掉：原檔沒動（內容、修改時間；原本釘的那一半還在）；寫好的那一份改成看得到的名字
        // 留著、告訴使用者一次；一個檔都沒刪；媒體庫只重新掃描改名留著的那一份、不寫任何值。
        // 第十二輪收尾（Claude，Android 8 模擬器記憶卡實測）：原本這裡還要求原檔也重新掃描（第十輪「照舊只重新掃描」那一條順下來的）。
        // 這一次救回沒碰原檔；Android 8～10 的記憶卡改不了檔案時間，重新掃描會照檔案重算，之前 App 對好的修改時間、沒有 EXIF 的
        // 拍攝時間就被洗掉（實測拍攝時間從 1798243200000 變成檔案時間 1798362099000）——沒動到的不叫系統重新掃描
        val f = photo()
        savingAOverB(f)
        killedAtRename(f, 1)
        assertTrue(recordOf().meta!!.hasContent)
        assertEquals(2, card.list()!!.size)
        val docs = DirDocs(card)
        val told = ArrayList<List<Any>>()
        val items = relaunch(docs = docs, edited = { dir, target, edited, gone -> told.add(listOf(dir, target, edited, gone)) })
        assertArrayEquals(old, f.readBytes())
        assertEquals(t0, f.lastModified())
        val kept = File(card, "乙-編輯後.jpg")
        assertArrayEquals("寫好的那一份還在", new, kept.readBytes())
        assertEquals(setOf("乙.jpg", kept.name), card.list()!!.toSet())
        assertTrue("一個都沒刪", docs.deleted.isEmpty())
        assertEquals("要告訴使用者", listOf(listOf<Any>(card.path, "乙.jpg", kept.name, false)), told)
        assertEquals("沒碰過的原檔不重新掃描", listOf(kept), items.map { File(it.path) })
        // azu27 第十三輪（Codex 抽查第十二輪 A1）：原本這裡要求改名留著的那一份「時間 0、不登記、不算確認過」——預期是錯的：
        // 它的內容對得上紀錄記的雜湊（所以檔名不標「-可能不完整」），就是那次確認過的完整新內容，照那次登記的收尾
        assertEquals("檔案的修改時間＝原本的＋1 秒", t0 + 1000L, kept.lastModified())
        for (item in items) {
            assertEquals(item.path, t0 + 1000L, item.time)
            assertEquals(item.path, valueA, item.plan.keep)
            assertEquals(item.path, valueA, item.plan.check)
            assertTrue(item.path, item.plan.scan)
            assertTrue(item.path, item.confirmed)
        }
        assertTrue(records().isEmpty())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun newFile_killedBeforeItsOnlyRename_theConfirmedSaveIsFinished_nothingIsDeleted() {
        // 原本（第十～十四輪）：暫存檔當成沒存完的新檔刪掉，什麼都不留。
        // azu27 第十五輪（Codex 抽查第十四輪 B2，規則 (b)）改嚴：只剩暫存檔一律不刪。這裡紀錄完好、記著原本沒有這個檔、
        // 暫存檔就是確認過的新內容（被砍在唯一那次改名之前）——把另存做完：換上目標，照那次登記的收尾（修改時間＝來源的時間）
        val f = File(card, "新檔.jpg")
        killedAtRename(f, 1, newFileTime = t0)
        assertEquals("只有暫存檔", 1, card.list()!!.size)
        val items = relaunch()
        assertEquals(listOf("新檔.jpg"), card.list()!!.toList())
        assertArrayEquals(new, f.readBytes())
        assertEquals(t0, f.lastModified())
        assertEquals(f, File(items.single().path))
        assertEquals(t0, items.single().time)
        assertTrue(items.single().confirmed)
        assertTrue("做完了：紀錄收掉", records().isEmpty())
    }

    @Test
    fun someoneElsesFileInThePlace_isNeverStamped() {
        // 整個換完才被砍掉，之後同一個位置被別的程式換成別的內容：內容對不上紀錄，不補時間、不登記、連掃描都不用
        val f = photo()
        savingAOverB(f)
        killedWhileSettingTheTime(f)
        val t9 = t0 + 86_400_000L
        f.writeBytes(theirs)
        f.setLastModified(t9)

        val items = relaunch()
        assertTrue(items.isEmpty())
        assertArrayEquals(theirs, f.readBytes())
        assertEquals(t9, f.lastModified())
        assertTrue(records().isEmpty())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun placeTakenByAnotherFile_whileTheSwapWasHalfDone_bothAreSetAside_andTheOtherFileIsNotTouched() {
        // 兩次改名中間被砍掉，之後原本的位置有了別的檔（三個都在）：照第八輪的規則原檔、新內容都改成看得到的名字。
        // 這裡確認新加的收尾不會去碰別人的檔：不補時間、不登記拍攝時間。
        // azu27 第十三輪（Codex 抽查第十二輪 A1、A3）換成更嚴的：別人的檔這次完全沒碰，連重新掃描都不要（原本要求只重新掃描）；
        // 改名留著的新內容對得上紀錄（完整的那一份），照那次登記的日期收尾（原本要求時間 0、不登記——預期是錯的）；
        // 改名留著的原檔照舊只重新掃描（改名不動它的修改時間）
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        val t9 = t0 + 86_400_000L
        f.writeBytes(theirs)
        f.setLastModified(t9)

        val told = ArrayList<List<String?>>()
        val items = relaunch(aside = { dir, target, original, edited -> told.add(listOf(dir, target, original, edited)) })
        assertArrayEquals(theirs, f.readBytes())
        assertEquals(t9, f.lastModified())
        assertEquals(setOf("乙.jpg", "乙-原圖.jpg", "乙-編輯後.jpg"), card.list()!!.toSet())
        assertEquals(listOf(listOf(card.path, "乙.jpg", "乙-原圖.jpg", "乙-編輯後.jpg")), told)
        assertEquals(setOf("乙-原圖.jpg", "乙-編輯後.jpg"), items.map { File(it.path).name }.toSet())
        assertEquals(2, items.size)
        // azu27 第十四輪（Codex 抽查第十三輪 A1）改嚴：原本要求改名留著的原檔只重新掃描（時間 0、不登記）——Android 8～10 的記憶卡上，
        // 沒有 EXIF 的原圖拍攝時間就變成照檔案算的。現在內容對得上紀錄記的原檔，照原檔的值收尾：修改時間維持原本的、拍攝時間照乙原本的
        val original = items.single { File(it.path).name == "乙-原圖.jpg" }
        assertEquals(t0, original.time)
        assertEquals(Taken.Value(1500000000000L), original.plan.keep)
        assertEquals(Taken.Value(1500000000000L), original.plan.check)
        assertTrue(original.plan.scan)
        assertEquals("原檔改名不動修改時間", t0, File(card, "乙-原圖.jpg").lastModified())
        val edited = items.single { File(it.path).name == "乙-編輯後.jpg" }
        assertEquals(t0 + 1000L, edited.time)
        assertEquals(valueA, edited.plan.keep)
        assertEquals(valueA, edited.plan.check)
        assertTrue(edited.plan.scan)
        assertEquals(t0 + 1000L, File(card, "乙-編輯後.jpg").lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun contentThatCannotBeReadNow_keepsTheRecord_andIsFinishedNextTime() {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        // 這次：新內容換上了，但讀不到（確認不了是不是那一份）
        val first = relaunch(docs = DirDocs(card).apply { unreadable = { it == "乙.jpg" } })
        assertArrayEquals(new, f.readBytes())
        assertNotEquals("確認不了就不補時間", t0 + 1000L, f.lastModified())
        // azu27 第十五輪（Codex 抽查第十四輪 A1，規則 (b)(c)）改嚴：原本這次先普通重掃（不帶值）、換下來的原檔照刪。
        // 現在讀不回目標就不刪原檔（換上的那一份沒核對過），也不重掃——延後，下次核對得上再刪、再照該有的值收尾
        assertTrue(first.isEmpty())
        assertEquals("換下來的原檔還在", 2, card.list()!!.size)
        assertEquals("紀錄留著：收掉的話就再也補不到時間了", 1, records().size)
        assertTrue(AzuDirectJournal.all().isEmpty())
        // 下次：讀得到了
        val second = relaunch()
        assertEquals(t0 + 1000L, f.lastModified())
        assertEquals(t0 + 1000L, second.single().time)
        assertEquals(valueA, second.single().plan.keep)
        assertEquals("核對得上才刪原檔", listOf("乙.jpg"), card.list()!!.toList())
        assertTrue(records().isEmpty())
    }

    @Test
    fun targetThatCannotBeSeenAfterTheSwap_keepsTheRecordToo() {
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        // 換上之後再查目標在不在，查不出來（第一次查——救回開頭那一次——查得到）
        var asked = 0
        relaunch(docs = DirDocs(card).apply { unseen = { it == "乙.jpg" && ++asked > 1 } })
        assertArrayEquals(new, f.readBytes())
        assertNotEquals(t0 + 1000L, f.lastModified())
        assertEquals(1, records().size)
        relaunch()
        assertEquals(t0 + 1000L, f.lastModified())
        assertTrue(records().isEmpty())
    }

    @Test
    fun freshRecords_andHalfWrittenRecords_areTreatedAsBefore() {
        // 剛寫的紀錄（60 秒內）可能是正在存的那張：不碰；寫到一半的紀錄（.part）不是紀錄：收掉，不照它動檔案
        val f = photo()
        savingAOverB(f)
        killedBetweenTheRenames(f)
        val before = card.list()!!.toSet()
        val part = File(safDir(), "9z.txt.part").apply {
            writeText(card.path + "\n" + names.encode())
            setLastModified(System.currentTimeMillis() - 120_000L)
        }
        AzuTakenKeep.clearForTest()
        val items = AzuSafeWrite.recoverSafIn({ DirDocs(card) }, mayWrite = true)
        assertTrue(items.isEmpty())
        assertEquals("60 秒內的紀錄沒有被拿來動檔案", before, card.list()!!.toSet())
        assertFalse(part.exists())
        assertEquals(1, records().size)
        // 拿不到資料夾權限：什麼都不做，紀錄留著
        records().forEach { it.setLastModified(System.currentTimeMillis() - 120_000L) }
        assertTrue(AzuSafeWrite.recoverSafIn({ null }, mayWrite = true).isEmpty())
        assertEquals(before, card.list()!!.toSet())
        assertEquals(1, records().size)
    }

    // ---------------------------------------------------------------- 接線（要 Android 才跑得到的那幾行）

    @Test
    fun app_wiresTheRecordAndTheRecoveryThroughTheTestedFunctions() {
        // 上面整段跑過的是 replaceInDocs／recoverSafIn／planForSwap；這裡釘住正式程式真的把它們接起來。少了哪幾樣一次全部列出來
        val safe = code("azu/AzuSafeWrite.kt")
        val wrong = ArrayList<String>()
        fun pin(text: String, what: String, wanted: String) {
            if (!text.contains(wanted)) wrong.add(what)
        }
        val viaSaf = safe.substringAfter("    fun replaceViaSaf(").substringBefore("    internal fun replaceInDocs(")
        pin(
            viaSaf, "存檔：拿到資料夾就交給 replaceInDocs",
            "replaceInDocs(docs, target, { d, n -> d.open(n)?.use { decodes(it) } == true }, prepare, newFileTime, stamp, expect, write)",
        )
        pin(viaSaf, "存檔：整段在目標檔的寫入鎖裡", "): Result = synchronized(lockFor(target.absolutePath)) {")
        val recover = safe.substringAfter("    internal fun recoverSaf(").substringBefore("    internal fun recoverSafIn(")
        // azu27 第十一輪（A-1）：多接一條「那次編輯的結果改名留著」的通知，這一行跟著換（原本只接 setAside）
        pin(
            recover, "救回：用正式的資料夾、照系統版本",
            "recoverSafIn(\n        { SafDocs.of(context, it) }, org.fossify.commons.helpers.AzuTakenKeep.mayWriteTaken(),\n" +
                "        settle = settle, editedAside = editedAside, setAside = setAside,\n    )",
        )
        val recoverIn = safe.substringAfter("    internal fun recoverSafIn(").substringBefore("    /** 資料夾裡這個檔現在的大小和雜湊")
        // azu27 第十一輪（A-1）：鎖裡第一件事是準備認內容（照紀錄記的雜湊、真的去讀），再交給 recover——這一行跟著換成更嚴的。
        // azu27 第十一輪（A-4）：鎖從「只有寫入鎖」換成「操作鎖在外、寫入鎖在裡」（locked），兩樣都釘
        pin(
            recoverIn, "救回：一筆紀錄在這張照片的操作鎖、寫入鎖裡做",
            // azu27 第十四輪（Codex 抽查第十三輪 B）：多一個收紀錄的 drop，收尾做完才收。
            // azu27 第十五輪：收尾、收紀錄、延後都寫在鎖裡那一段（見下面的順序），鎖本身只剩「操作鎖在外、寫入鎖在裡」
            "fun locked(path: String, block: () -> Unit) = AzuPhotoOp.run(path) {\n            synchronized(lockFor(path)) { block() }",
        )
        // azu27 第十三輪（Codex 抽查第十二輪 A1、A3）：認內容和交換救回中間多了兩段（改名留著的那一份怎麼收尾 keptEdit、
        // 這次有沒有動到目標 touched），拆成兩根釘子，再要求順序：鎖 → 認內容 → keptEdit → touched → 交換救回，都在同一把鎖裡
        // azu27 第十四輪：鎖多帶收紀錄的 drop、認內容多帶紀錄完不完整（見 AzuSafRound14Test 的 b1_*、b2_*）
        // azu27 第十五輪（見決策紀錄「第十五輪審查修正（一）」）換寫法、更嚴：改名留著的那一份不再在回呼裡收尾（keptEdit），
        // 「有沒有動到目標」也不再拿來普通重掃（touched）。改成：救回計畫寫回同一筆紀錄（save，先記再動檔）→ 交換救回 →
        // 只對證明過的收尾（settle）→ 沒延後才收紀錄，都在同一把鎖裡
        pin(recoverIn, "救回：一筆紀錄整段在鎖裡，先認內容", "                locked(path) one@{\n")
        pin(recoverIn, "救回：認內容是真的去讀", "val proof = AzuDocSwap.Proof(meta, unsure = !record.intact) { name -> hashOfDoc(docs, name) }\n")
        pin(recoverIn, "救回：救回計畫寫回同一筆紀錄", "fun save(next: AzuDocSwap.Plan): Boolean =\n                        writeSafRecord(entry, record.copy(plan = next).encode()).also { if (it) plan = next }\n")
        pin(recoverIn, "救回：接著交換救回", "val did = AzuDocSwap.recover(\n                        docs, names, proof,")
        run {
            val lock = recoverIn.indexOf("                locked(path) one@{\n")
            val proof = recoverIn.indexOf("val proof = AzuDocSwap.Proof(meta, unsure = !record.intact)")
            val save = recoverIn.indexOf("fun save(next: AzuDocSwap.Plan): Boolean =")
            val call = recoverIn.indexOf("val did = AzuDocSwap.recover(")
            val settle = recoverIn.indexOf("                        settle(mine)\n")
            val drop = recoverIn.indexOf("if (AzuDocSwap.settled(docs, names) && (!deferred || final)) {")
            if (!(lock in 0 until proof && proof < save && save < call && call < settle && settle < drop)) {
                wrong.add("救回：鎖、認內容、救回計畫、交換救回、收尾、收紀錄的順序不對")
            }
        }
        val temp = code("azu/AzuTempFiles.kt")
        // azu27 第十一輪（A-4）：原本釘的是「全部做完之後把清單交給收尾」，換成更嚴的——每一筆在鎖裡就交給同一段收尾，而且不能再有鎖外面那一次
        // azu27 第十五輪（Codex 抽查第十四輪 B1）換成更嚴的：收尾沒做完要讓救回知道（丟例外），紀錄才會留著、下次再做
        pin(temp, "開 App：每一筆在鎖裡交給收尾那一段", "settle = { items -> check(AzuDirectRecover.settleItems(app, items)) { \"收尾沒做完\" } },")
        if (temp.contains("AzuDirectRecover.settleItems(app, fixed)")) wrong.add("開 App：還在全部做完之後才收尾")
        if (temp.contains("if (fixed.isNotEmpty()) org.fossify.commons.helpers.AzuTakenKeep.scanFiles(")) wrong.add("開 App：還在只重新掃描")
        // 收尾那一段：每一筆照自己的 Plan 做（直接寫的救回、記憶卡交換的救回共用）
        // azu27 第十五輪：收尾回報有沒有做完（中途出錯是 false），開頭跟著換
        val settle = code("azu/AzuDirectRecover.kt").substringAfter("    internal fun settleItems(app: Context, all: List<Item>): Boolean {").substringBefore("    fun recover(")
        pin(settle, "收尾：中途出錯要說沒做完", "            return true\n        } catch (ignored: Exception) {\n            return false\n        }\n")
        pin(settle, "收尾：一個路徑一筆", "val items = onePerPath(\n            all,\n            pathOf = { it.path }, confirmed = { it.confirmed },\n        )")
        // azu27 第十一輪（A-4）：登記那一行換成更嚴的——身分用救回當下鎖裡看到的、外加之後每次要用都再認一次的條件
        pin(settle, "收尾：重掃前先登記", "registerForScan(scans) { item -> { still(item) } }")
        pin(
            code("azu/AzuDirectRecover.kt"), "收尾：登記綁鎖裡看到的身分、附條件",
            "scans.forEach { item -> item.plan.keep?.let { AzuTakenKeep.keepCommitted(item.path, it, id = item.id, still = stillOf(item)) } }",
        )
        pin(settle, "收尾：掃完補媒體庫的修改時間", "AzuKeepDates.afterRescan(app, path, item.time)")
        pin(settle, "收尾：掃完比對", "if (taken != null && !AzuTakenKeep.settled(app, path, taken)) late.incrementAndGet()")
        assertTrue("正式程式的接線少了：" + wrong.joinToString("、"), wrong.isEmpty())
    }
}
