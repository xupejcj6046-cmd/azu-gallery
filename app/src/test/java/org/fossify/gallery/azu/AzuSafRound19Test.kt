package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.FileId
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * azu27 第十九輪（Codex 抽查第十八輪 A1）：救回核對完目標的內容之後、補日期之前，同一個路徑被換成另一張同名的照片
 * （使用者用相簿把原本那張搬走、再搬一張同名的進來——救回現在會在 App 開著時跑，搬移、刪除、回收桶不跟它共用鎖）。
 * 救回照路徑補日期，就補到另一張上。核對內容之前先記檔案身分，核對完再看一次，不一樣就不補；收尾用的也是核對前記的那個身分。
 */
class AzuSafRound19Test {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L
    private val name = "乙.jpg"
    private val orig = ByteArray(3000) { (it * 7 + 1).toByte() }
    private val new = ByteArray(5000) { (it * 11 + 3).toByte() }
    private val other = ByteArray(4000) { (it * 5 + 9).toByte() }
    private val takenOfB = "v:1500000000000"
    private val valueA = Taken.Value(t0)

    private lateinit var card: File
    private lateinit var app: File
    private lateinit var safDir: File

    @Before
    fun setUp() {
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
        card = tmp.newFolder("card")
        app = tmp.newFolder("app")
        AzuSafeWrite.init(app)
        AzuDirectJournal.resetForTest(tmp.newFolder("direct"))
        safDir = File(app, "azu_safe_write_saf")
    }

    @After
    fun tearDown() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
    }

    private class Killed : Error()

    /**
     * 拿 [dir] 當記憶卡的資料夾。[killAfterRenames]：第幾次改名做完就被砍掉；[blindAfterSwap]：新內容換上目標的名字之後，
     * 目標就讀不回來（存檔的讀回核對會失敗＝待確認）；[blind]：現在讀不到的檔名
     */
    private class Folder(val dir: File) : AzuDocSwap.Docs {
        var refuse = false
        var killAfterRenames = -1
        var blindAfterSwap = false
        var blind: String? = null
        var renames = 0
        var mutations = 0
        var dead = false
        private fun alive() {
            if (dead) throw Killed()
        }

        override fun exists(name: String): Boolean {
            alive()
            return File(dir, name).isFile
        }

        override fun create(name: String): OutputStream? {
            alive()
            mutations++
            return File(dir, name).takeIf { !it.exists() }?.let { FileOutputStream(it) }
        }

        /** 第幾次讀完 [name] 之後要做的事（關掉串流之後才做） */
        var afterRead: ((String, Int) -> Unit)? = null
        private val reads = HashMap<String, Int>()

        override fun open(name: String): InputStream? {
            alive()
            if (name == blind) return null
            val real = File(dir, name).takeIf { it.isFile }?.inputStream() ?: return null
            return object : java.io.FilterInputStream(real) {
                private var closed = false
                override fun close() {
                    super.close()
                    if (closed) return
                    closed = true
                    val n = (reads[name] ?: 0) + 1
                    reads[name] = n
                    afterRead?.invoke(name, n)
                }
            }
        }

        fun forgetReads() = reads.clear()

        override fun rename(from: String, to: String): Boolean {
            alive()
            mutations++
            renames++
            if (refuse || File(dir, to).exists()) return false
            val ok = File(dir, from).renameTo(File(dir, to))
            if (ok && blindAfterSwap && from.endsWith(".azusave.tmp")) blind = to
            if (renames == killAfterRenames) dead = true
            return ok
        }

        override fun delete(name: String): Boolean {
            alive()
            mutations++
            return File(dir, name).delete()
        }
    }

    private fun journals() = safDir.listFiles()?.filter { it.isFile } ?: emptyList()
    private fun tmpFiles() = card.list()!!.filter { it.endsWith(".azusave.tmp") }
    private fun oldFiles() = card.list()!!.filter { it.endsWith(".azuold.tmp") }

    /** 資料夾現在的樣子：每個檔的名字、大小、修改時間、內容 */
    private fun snapshot() = card.listFiles()!!.sortedBy { it.name }.map { listOf(it.name, it.length(), it.lastModified(), it.readBytes().contentHashCode()) }

    private fun save(docs: AzuDocSwap.Docs, target: File, bytes: ByteArray = new, stamp: AzuSafeWrite.Stamp? = null, wrote: () -> Unit = {}): String? = try {
        AzuSafeWrite.replaceInDocs(docs, target, verify = { d, n -> (d.open(n)?.use { it.readBytes() }?.size ?: 0) == bytes.size }, newFileTime = 0L, stamp = stamp) { out ->
            wrote()
            out.write(bytes)
            true
        }.name
    } catch (_: Killed) {
        null
    }

    private class Recovered(val items: List<AzuDirectRecover.Item>, val told: List<String>)

    private fun launch(docs: AzuDocSwap.Docs): Recovered {
        safDir.listFiles()?.forEach { it.setLastModified(System.currentTimeMillis() - 120_000L) }
        val told = ArrayList<String>()
        val items = AzuSafeWrite.recoverSafIn(
            { docs }, true,
            editedAside = { _, _, edited, _ -> told.add(edited) },
            setAside = { _, _, original, edited ->
                told.add(original)
                if (edited != null) told.add(edited)
            },
        )
        return Recovered(items, told)
    }

    /** App 整個關掉再開（這次開著期間記在記憶體裡的都沒了） */
    private fun restart() {
        AzuSafeWrite.resetDirectForTest()
        AzuSafeWrite.init(app)
    }

    /** 原圖（拍攝時間 B）照它自己編輯（登記拍攝時間 A） */
    private fun original(): File {
        val f = File(card, name).apply { writeBytes(orig); setLastModified(t0) }
        AzuSafeWrite.takenProbe = { takenOfB }
        AzuTakenKeep.keep(f.absolutePath, valueA, AzuTakenKeep.newOp())
        return f
    }

    /** 存檔換上了新內容、卻讀不回來核對：待確認。目標是新圖，換下來的原圖還在，紀錄留著 */
    private fun pendingSave(bytes: ByteArray = new): Pair<Folder, File> {
        val f = original()
        val docs = Folder(card).apply { blindAfterSwap = true }
        assertEquals("PENDING", save(docs, f, bytes))
        assertArrayEquals(bytes, f.readBytes())
        assertArrayEquals("換下來的原圖還在", orig, File(card, oldFiles().single()).readBytes())
        assertEquals(1, journals().size)
        docs.blindAfterSwap = false
        docs.blind = null
        AzuSafeWrite.takenProbe = null
        AzuTakenKeep.clearForTest()
        return docs to f
    }

    private fun assertFinishedAsNewContent(r: Recovered, f: File, bytes: ByteArray = new) {
        val item = r.items.single()
        assertEquals(f, File(item.path))
        assertEquals("修改時間＝原本＋1 秒", t0 + 1000L, item.time)
        assertEquals("照那次編輯登記的拍攝時間", valueA, item.plan.keep)
        assertEquals(t0 + 1000L, f.lastModified())
        assertArrayEquals(bytes, f.readBytes())
        assertEquals("換下來的原圖核對過新內容才刪", listOf(name), card.list()!!.toList())
        assertTrue(journals().isEmpty())
    }

    private val tB = 1500000000000L
    private val photoB = ByteArray(7000) { (it * 17 + 4).toByte() }

    /** 假的檔案身分：路徑現在是哪一份（[swapIn] 之後就換了） */
    private val ids = HashMap<String, FileId>()

    private fun launchWithIds(docs: AzuDocSwap.Docs): List<AzuDirectRecover.Item> {
        safDir.listFiles()?.forEach { it.setLastModified(System.currentTimeMillis() - 120_000L) }
        return AzuSafeWrite.recoverSafIn({ docs }, true, idOf = { ids[File(it).name] })
    }

    /** 相簿把 [f] 搬走、再搬一張同名的別張進來（另一個檔、自己的修改時間） */
    private fun swapIn(f: File) {
        f.writeBytes(photoB)
        f.setLastModified(tB)
        ids[f.name] = FileId(1L, 99L, photoB.size.toLong())
    }

    @Test
    fun photoSwappedForAnotherRightAfterItsContentWasVerified_isNotStamped() {
        val (docs, f) = pendingSave()
        ids[name] = FileId(1L, 7L, new.size.toLong())
        docs.forgetReads()
        var swapped = false
        // 救回會讀兩次目標：第一次決定刪不刪換下來的原圖，第二次是補日期之前的核對。第二次讀完（內容對得上）的那一刻換成別張
        docs.afterRead = { n, count ->
            if (n == name && count == 2) {
                swapIn(f)
                swapped = true
            }
        }
        val items = launchWithIds(docs)
        assertTrue("測試的前提：真的在第二次核對之後換了", swapped)
        assertArrayEquals(photoB, f.readBytes())
        assertEquals("另一張的修改時間不可以被改成原本那張的原值＋1 秒", tB, f.lastModified())
        assertTrue("也不可以拿原本那張的拍攝日期去收尾這個路徑", items.none { File(it.path) == f })
    }

    @Test
    fun photoSwappedLater_theSettleItemCarriesTheIdentitySeenBeforeTheCheck() {
        // 身分沒變的正常情況：收尾項目帶的是核對內容之前看到的那個身分——之後才被換成別張的話，
        // 媒體庫那一半（AzuDirectRecover.stillRecovered）拿現在的身分一比就知道不是同一份
        val (docs, f) = pendingSave()
        val idA = FileId(1L, 7L, new.size.toLong())
        ids[name] = idA
        val items = launchWithIds(docs)
        val item = items.single()
        assertEquals(f, File(item.path))
        assertEquals(idA, item.id)
        assertEquals(t0 + 1000L, f.lastModified())
        swapIn(f)
        assertFalse(AzuDirectRecover.stillRecovered(item, AzuDirectRecover.seenOf(f), AzuSafeWrite.writeGen(f.absolutePath), ids[name]))
    }

    @Test
    fun photoSwappedRightAfterVerification_isLeftForNextTime_andThenFoundNotToBeOurs() {
        val (docs, f) = pendingSave()
        ids[name] = FileId(1L, 7L, new.size.toLong())
        docs.forgetReads()
        docs.afterRead = { n, count -> if (n == name && count == 2) swapIn(f) }
        launchWithIds(docs)
        docs.afterRead = null
        // 下一次救回：目標已經是別張（內容對不上），什麼日期都不補，紀錄收掉
        val again = launchWithIds(docs)
        assertTrue(again.none { File(it.path) == f })
        assertEquals(tB, f.lastModified())
        assertArrayEquals(photoB, f.readBytes())
        assertTrue(journals().isEmpty())
    }

    @Test
    fun editedCopyKeptAside_swappedRightAfterVerification_isNotStampedEither() {
        // 改名留著的「-編輯後」也是先核對內容再補日期，同一個洞
        val f = File(card, name)
        val docs = Folder(card)
        assertEquals("FAILED", save(docs, f) { f.writeBytes(other) })
        restart()
        val edited = AzuRescueCopy.editedName(name)
        ids[edited] = FileId(1L, 8L, new.size.toLong())
        val kept = File(card, edited)
        docs.afterRead = { n, _ ->
            if (n == edited && kept.lastModified() != tB) swapIn(kept)
        }
        val items = launchWithIds(docs)
        assertArrayEquals("測試的前提：留著的那一份核對完之後被換成別張", photoB, kept.readBytes())
        assertEquals(tB, kept.lastModified())
        assertTrue(items.none { File(it.path) == kept })
    }

    @Test
    fun originalPutBack_swappedRightAfterVerification_isNotSettledAsTheOriginal() {
        // 原圖改成舊檔名之後被砍掉、暫存檔又不見了：救回把原圖放回去，核對是原圖才照原圖的日期收尾（不改修改時間，只登記拍攝日期）
        val f = original()
        val docs = Folder(card).apply { killAfterRenames = 1 }
        assertNull(save(docs, f))
        docs.dead = false
        File(card, tmpFiles().single()).delete()
        restart()
        ids[name] = FileId(1L, 5L, orig.size.toLong())
        docs.forgetReads()
        var swapped = false
        docs.afterRead = { n, _ ->
            if (n == name && !swapped) {
                swapIn(f)
                swapped = true
            }
        }
        val items = launchWithIds(docs)
        assertTrue("測試的前提：放回去的原圖核對完之後被換成別張", swapped)
        assertTrue("原圖的拍攝日期不可以登記到另一張上", items.none { File(it.path) == f })
        assertEquals(tB, f.lastModified())
    }

    @Test
    fun originalKeptAside_swappedRightAfterVerification_isNotSettledEither() {
        // 原圖停在舊檔名、原本的位置後來有了別的檔：原圖改名成「-原圖」留著，核對是原圖才照原圖的日期收尾
        val f = original()
        val docs = Folder(card).apply { killAfterRenames = 1 }
        assertNull(save(docs, f))
        docs.dead = false
        f.writeBytes(other)
        restart()
        val aside = File(card, AzuRescueCopy.originalName(name))
        ids[aside.name] = FileId(1L, 5L, orig.size.toLong())
        var swapped = false
        docs.afterRead = { n, _ ->
            if (n == aside.name && !swapped) {
                swapIn(aside)
                swapped = true
            }
        }
        val items = launchWithIds(docs)
        assertTrue("測試的前提：「-原圖」核對完之後被換成別張", swapped)
        assertTrue(items.none { File(it.path) == aside })
        assertEquals(tB, aside.lastModified())
    }
}
