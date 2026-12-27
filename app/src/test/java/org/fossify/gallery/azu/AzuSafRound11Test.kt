package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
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
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * azu27 第十一輪（Codex 抽查第十輪）：記憶卡（系統文件介面）上「先寫好再換上」換到一半被砍掉之後的救回。
 *
 * A-2：救回那一步回答「看不出來」（有一個名字查不出在不在）之後，還是走到收紀錄那一行；它只看暫存檔和舊檔，
 * 兩個都不在就把紀錄刪了。新內容已經換上、只是目標那一問沒有回答的時候，修改時間（原本的 + 1 秒）和拍攝時間就再也沒有人補。
 *
 * 寫法照第十輪：拿真的資料夾當記憶卡整段跑（[AzuSafeWrite.replaceInDocs]、[AzuSafeWrite.recoverSafIn]），一項測試只看一件事。
 */
class AzuSafRound11Test {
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

    private val notEmpty: (AzuDocSwap.Docs, String) -> Boolean = { d, n -> (d.open(n)?.use { it.readBytes() }?.size ?: 0) > 0 }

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

    /**
     * 拿真的資料夾當記憶卡（內容、修改時間都是真的檔案）。
     * [killAtRename]：第幾次改名的時候整個程式被砍掉（那一次還沒改）；[killOnDelete]：刪這種名字的時候被砍掉；
     * [unreadable]：這個名字打不開；[unseen]：這個名字查不出來在不在
     */
    private class DirDocs(val dir: File) : AzuDocSwap.Docs {
        var killAtRename = -1
        var killOnDelete: (String) -> Boolean = { false }
        var dead = false
        var renames = 0
        var unreadable: (String) -> Boolean = { false }
        var unseen: (String) -> Boolean = { false }
        val deleted = ArrayList<String>()
        val renamed = ArrayList<Pair<String, String>>()
        val opened = ArrayList<String>()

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
            opened.add(name)
            return if (unreadable(name)) null else File(dir, name).takeIf { it.isFile }?.inputStream()
        }

        override fun rename(from: String, to: String): Boolean {
            alive()
            if (!File(dir, from).isFile || File(dir, to).exists()) return false
            renames++
            if (renames == killAtRename) die()
            return File(dir, from).renameTo(File(dir, to)).also { if (it) renamed.add(from to to) }
        }

        override fun delete(name: String): Boolean {
            alive()
            if (killOnDelete(name)) die()
            return File(dir, name).delete().also { if (it) deleted.add(name) }
        }
    }

    private fun write(bytes: ByteArray): (OutputStream) -> Boolean = { it.write(bytes); true }

    private fun photo(name: String = "乙.jpg", bytes: ByteArray = old): File = File(card, name).apply {
        writeBytes(bytes)
        setLastModified(t0)
    }

    /** 存一次（測試的內容不是真的圖：「打得開」換成「不是空的」） */
    private fun save(docs: AzuDocSwap.Docs, target: File, bytes: ByteArray = new, newFileTime: Long = 0L) =
        AzuSafeWrite.replaceInDocs(docs, target, verify = notEmpty, newFileTime = newFileTime, write = write(bytes))

    /** 把甲另存、蓋過記憶卡上的乙：媒體庫裡乙的拍攝時間查得到，這次操作登記的是甲的 */
    private fun savingAOverB(f: File) {
        AzuSafeWrite.takenProbe = { takenOfB }
        AzuTakenKeep.keep(f.absolutePath, valueA, AzuTakenKeep.newOp())
    }

    private fun safDir() = File(appFiles, "azu_safe_write_saf")

    private fun records(): List<File> = safDir().listFiles()?.toList() ?: emptyList()

    private fun tmpFile(): File = card.listFiles()!!.single { it.name.endsWith(".azusave.tmp") }

    private fun oldFile(): File = card.listFiles()!!.single { it.name.endsWith(".azuold.tmp") }

    /** 下次開 App（紀錄已經放超過 60 秒；上一個行程登記的拍攝時間都不在了） */
    private fun relaunch(docs: DirDocs = DirDocs(card), mayWrite: Boolean = true): List<AzuDirectRecover.Item> {
        records().forEach { it.setLastModified(System.currentTimeMillis() - 120_000L) }
        AzuTakenKeep.clearForTest()
        AzuDirectJournal.resetForTest(journalDir)
        return AzuSafeWrite.recoverSafIn({ if (File(it) == card) docs else null }, mayWrite)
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

    /** 新內容已經換上、舊檔還沒刪的時候被砍掉 */
    private fun killedBeforeDeletingTheOldFile(f: File) {
        try {
            save(DirDocs(card).apply { killOnDelete = { it.endsWith(".azuold.tmp") } }, f)
            fail("應該被砍掉")
        } catch (e: Killed) {
        }
        assertEquals("目標、舊檔名各一個", 2, card.list()!!.size)
    }

    /** 整個換完（兩次改名、刪舊檔都做了），改修改時間的那一刻被砍掉：只剩目標（新內容），紀錄還在 */
    private fun killedWhileSettingTheTime(f: File) {
        val docs = DirDocs(card)
        val dying = object : File(f.path) {
            override fun setLastModified(time: Long): Boolean {
                docs.dead = true
                throw Killed()
            }
        }
        try {
            save(docs, dying)
            fail("應該被砍掉")
        } catch (e: Killed) {
        }
        assertEquals(setOf(f.name), card.list()!!.toSet())
        assertEquals(1, records().size)
    }

    // ================================================================ A-2：看不出來的那一次，紀錄不能收

    /** Codex A-2 的情境：新內容已經換上、暫存檔和舊檔都不在了，重開 App 時目標那一問沒有回答 */
    private fun relaunchedWhileTheTargetCannotBeSeen(): File {
        val f = photo()
        savingAOverB(f)
        killedWhileSettingTheTime(f)
        val items = relaunch(DirDocs(card).apply { unseen = { it == "乙.jpg" } })
        assertTrue("看不出來的這一次什麼都不收尾", items.isEmpty())
        return f
    }

    @Test
    fun targetThatCannotBeSeen_withNothingElseLeft_keepsTheRecord() {
        relaunchedWhileTheTargetCannotBeSeen()
        assertEquals("紀錄要留著：收掉的話修改時間、拍攝時間就再也補不到", 1, records().size)
    }

    @Test
    fun targetThatCannotBeSeen_withNothingElseLeft_isFinishedOnTheNextLaunch() {
        val f = relaunchedWhileTheTargetCannotBeSeen()
        assertNotEquals("這一次沒有補時間", t0 + 1000L, f.lastModified())
        val items = relaunch()
        assertArrayEquals(new, f.readBytes())
        assertEquals("下次答得出來：修改時間補成原本的 + 1 秒", t0 + 1000L, f.lastModified())
        assertEquals(t0 + 1000L, items.single().time)
        assertEquals("拍攝時間照新內容該有的登記", valueA, items.single().plan.keep)
        assertTrue(records().isEmpty())
    }

    @Test
    fun cannotTell_isNeverFollowedByTheCleanupOfTheRecord_whicheverNameIsSilent() {
        // 三個名字裡不管哪一個查不出來，那一次都不收紀錄（暫存檔、舊檔那兩問第九輪就擋了；這裡連目標那一問一起釘住）
        for (quiet in listOf("目標", "暫存檔", "舊檔")) {
            val f = photo()
            savingAOverB(f)
            killedBetweenTheRenames(f)
            val silent = when (quiet) {
                "目標" -> "乙.jpg"
                "暫存檔" -> tmpFile().name
                else -> oldFile().name
            }
            val before = card.list()!!.toSet()
            relaunch(DirDocs(card).apply { unseen = { it == silent } })
            assertEquals("$quiet 查不出來：檔都不動", before, card.list()!!.toSet())
            assertEquals("$quiet 查不出來：紀錄留著", 1, records().size)
            card.listFiles()!!.forEach { it.delete() }
            records().forEach { it.delete() }
        }
    }
}
