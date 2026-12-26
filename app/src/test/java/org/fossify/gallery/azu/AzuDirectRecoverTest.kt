package org.fossify.gallery.azu

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * azu27 第六輪（原則 4；Codex 第 7 項，Claude 建議 1）：「直接寫到一半 App 被砍掉，再開 App」。
 * 用真的 AzuSafeWrite.direct 寫，在寫的中途丟出 [Killed]（模擬行程被系統砍掉：之後的程式碼一行都不會跑，
 * 紀錄、寫入前版本、暫存檔、寫了一半的照片都留在原地），再像重開 App 一樣從資料夾重新讀紀錄、用另一個行程代號救回。
 *
 * azu27 第七輪：匯出改成收 [AzuRescueCopy.Request]（帶原本的修改時間）、回 [AzuRescueCopy.Result]；這次編輯的結果也匯出一份；
 * 沒有紀錄指著的救援檔改用日期時間取名。「證明不了就不放回」的情境在 AzuDirectProofTest。
 */
class AzuDirectRecoverTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L

    private lateinit var journalDir: File

    /** 行程被砍掉（不是一般的錯誤：AzuSafeWrite 不會接住它、不會放回） */
    private class Killed : Error()

    private val original = ByteArray(64) { (it * 3).toByte() }
    private val edited = ByteArray(80) { (it * 7 + 1).toByte() }

    @Before
    fun setUp() {
        AzuSafeWrite.resetDirectForTest()
        journalDir = tmp.newFolder("direct_pending")
        AzuDirectJournal.resetForTest(journalDir)
    }

    @After
    fun tearDown() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
    }

    private fun stage() = File(tmp.root, "cache/azu_direct")

    private fun rescue() = File(tmp.root, "files/azu_rescue")

    private val exported by lazy { File(tmp.root, "Pictures/阿梓相簿救回") }

    private fun photo(name: String = "IMG_K.jpg"): File = File(tmp.root, name).apply {
        writeBytes(original)
        setLastModified(t0)
    }

    /** 寫進 [limit] 個位元組之後行程就被砍掉 */
    private fun killedAfter(f: File, limit: Int): OutputStream = object : OutputStream() {
        val o = FileOutputStream(f)
        var n = 0
        override fun write(b: Int) {
            if (n++ >= limit) {
                o.flush()
                throw Killed()
            }
            o.write(b)
        }

        override fun close() = o.close()
    }

    private fun target(f: File, open: () -> OutputStream?, setTime: (Long) -> Boolean = { AzuSafeWrite.setTimeChecked(f, it) }) =
        AzuSafeWrite.DirectTarget(
            file = f, uri = null, name = f.name,
            presence = { if (f.exists()) AzuSafeWrite.Presence.HAS else AzuSafeWrite.Presence.NONE },
            open = open, read = { if (f.isFile) f.inputStream() else null },
            timeOf = { f.lastModified() }, setTime = setTime, discard = { f.delete() },
        )

    /** 寫到一半被砍掉 */
    private fun writeAndDie(t: AzuSafeWrite.DirectTarget, bytes: ByteArray = edited, keepStage: Boolean = false, staged: File? = null) {
        try {
            AzuSafeWrite.direct(t, stage(), rescue(), staged = staged, keepStage = keepStage, verify = { true }) { it.write(bytes); true }
        } catch (e: Killed) {
            return
        }
        throw AssertionError("應該在寫的中途被砍掉")
    }

    /** 重開 App：紀錄從資料夾重新讀進來，用新的行程代號救回 */
    private fun relaunch(exportWorks: Boolean = true, now: Long = System.currentTimeMillis()): AzuDirectRecover.Done {
        AzuDirectJournal.resetForTest(journalDir)
        val io = AzuDirectRecover.Io(
            read = { e -> File(e.target).takeIf { it.isFile }?.inputStream() },
            open = { e -> FileOutputStream(File(e.target)) },
            discard = { e -> File(e.target).delete() },
            timeOf = { e -> File(e.target).lastModified() },
            setTime = { e, t -> AzuSafeWrite.setTimeChecked(File(e.target), t) },
            export = { request ->
                if (!exportWorks) {
                    null
                } else {
                    exported.mkdirs()
                    var dst = File(exported, request.name)
                    var i = 1
                    while (dst.exists()) dst = File(exported, "${i++}-${request.name}")
                    request.file.copyTo(dst)
                    // 真的匯出會在公開前把修改時間設成原本的（AzuRescueCopy.run，行為見 AzuRescueCopyTest）
                    if (request.time > 0L) dst.setLastModified(request.time)
                    AzuRescueCopy.Result("Pictures/阿梓相簿救回", dst.name)
                }
            },
        )
        return AzuDirectRecover.recover(AzuDirectJournal.all(), "next-launch", rescue(), io, now)
    }

    @Test
    fun killedHalfwayThroughTheWrite_nextLaunchPutsThePhotoBack() {
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        // 砍掉的當下：照片只剩新內容的前 20 個位元組，紀錄、寫入前版本都在
        assertEquals(20L, f.length())
        assertEquals(1, AzuDirectJournal.all().size)
        val done = relaunch()
        assertEquals(1, done.restored)
        assertArrayEquals("照片放回寫入前的樣子，一個位元都不差", original, f.readBytes())
        assertEquals("修改時間也放回寫入前的", t0, f.lastModified())
        assertTrue("紀錄、寫入前版本、暫存檔都清掉", AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty() && stage().listFiles().isNullOrEmpty())
        assertFalse("放得回去就不用匯出", exported.exists())
        assertEquals("動過的目標要回報（Android 11 以上重新掃描）", listOf(f.absolutePath), done.touched.map { File(it.target).absolutePath })
    }

    @Test
    fun killedRightAfterOpening_emptyPhoto_isPutBack() {
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 0) }))
        assertEquals(0L, f.length())
        assertEquals(1, relaunch().restored)
        assertArrayEquals(original, f.readBytes())
    }

    @Test
    fun killedAfterTheWriteFinished_nextLaunchOnlyFinishesTheTime() {
        val f = photo()
        // 寫完、比對過，改修改時間的那一刻被砍掉
        writeAndDie(target(f, open = { FileOutputStream(f) }, setTime = { throw Killed() }))
        assertArrayEquals(edited, f.readBytes())
        val done = relaunch()
        assertEquals(1, done.finished)
        assertArrayEquals("寫好的新內容不動", edited, f.readBytes())
        assertEquals("補上寫入前的時間 + 1 秒", t0 + 1000L, f.lastModified())
        assertEquals(listOf(f.absolutePath), done.touched.map { File(it.target).absolutePath })
        assertTrue(AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty())
    }

    @Test
    fun photoChangedByAnotherAppAfterTheKill_isLeftAlone_andTheOldVersionIsExported() {
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        // 重開之前，別的 App 把這張改成別的內容：看不出來誰對，照片不動，寫入前的版本匯出
        val other = ByteArray(30) { 42 }
        f.writeBytes(other)
        val done = relaunch()
        assertEquals(1, done.exported)
        assertEquals("Pictures/阿梓相簿救回", done.exportedTo)
        assertArrayEquals("別人寫的內容不蓋掉", other, f.readBytes())
        assertArrayEquals("寫入前的版本在看得到的資料夾", original, File(exported, f.name).readBytes())
        assertTrue(AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty())
        assertTrue("目標沒動過，不用重新掃描", done.touched.isEmpty())
        // azu27 第七輪（Codex 第 26 項、Claude 小問題 3）：匯出那份帶寫入前的修改時間；這次編輯的結果也存一份（原本直接刪掉）
        assertEquals("匯出那份的修改時間 = 寫入前的", t0, File(exported, f.name).lastModified())
        assertEquals(1, done.edited)
        assertArrayEquals("這次編輯的結果", edited, File(exported, "IMG_K-編輯後.jpg").readBytes())
        assertTrue("暫存區那份匯出後才清掉", stage().listFiles().isNullOrEmpty())
    }

    @Test
    fun exportFails_recordStays_andTheNextLaunchTriesAgain() {
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        f.writeBytes(ByteArray(30) { 42 })
        val first = relaunch(exportWorks = false)
        assertEquals(1, first.waiting)
        assertEquals("匯不出去：紀錄、寫入前版本都留著（寧可多一份）", 1, AzuDirectJournal.all().size)
        assertTrue(rescue().listFiles()!!.any { it.name.startsWith("before-") })
        val second = relaunch()
        assertEquals(1, second.exported)
        assertArrayEquals(original, File(exported, f.name).readBytes())
        assertTrue(AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty())
    }

    @Test
    fun newFileKilledHalfway_theHalfFileIsRemoved() {
        val f = File(tmp.root, "NEW_K.jpg")
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        assertTrue(f.exists())
        relaunch()
        assertFalse("原本沒有的檔、證明是這次寫的半份：刪掉", f.exists())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun newFileReplacedByAnotherApp_isNotDeleted() {
        val f = File(tmp.root, "NEW_K2.jpg")
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val other = ByteArray(10) { 5 }
        f.writeBytes(other)
        relaunch()
        assertArrayEquals("不是我們寫的半份就不動", other, f.readBytes())
    }

    @Test
    fun revertKilledHalfway_theOriginalBackupIsNeverDeleted() {
        // 復原原圖：寫進去的就是原圖備份本身（keepStage）。寫到一半被砍掉，重開後照片放回編輯後的版本，原圖備份還在（可以再按一次復原）
        val f = photo()
        val backup = File(tmp.root, "originals/backup.jpg").apply {
            parentFile!!.mkdirs()
            writeBytes(edited)
        }
        writeAndDie(target(f, open = { killedAfter(f, 20) }), keepStage = true, staged = backup)
        assertEquals(1, relaunch().restored)
        assertArrayEquals(original, f.readBytes())
        assertArrayEquals("原圖備份不能被刪", edited, backup.readBytes())
    }

    @Test
    fun recordsOfTheRunningApp_areNotTouched() {
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        AzuDirectJournal.resetForTest(journalDir)
        // 同一個行程（還在寫的那個）的紀錄：不碰
        val io = AzuDirectRecover.Io({ null }, { null }, {}, { 0L }, { _, _ -> false }, { null })
        val done = AzuDirectRecover.recover(AzuDirectJournal.all(), AzuSafeWrite.processToken, rescue(), io)
        assertEquals(0, done.restored + done.exported + done.finished + done.waiting)
        assertEquals(20L, f.length())
        assertEquals(1, AzuDirectJournal.all().size)
    }

    @Test
    fun leftoverRescueFiles_areExportedBeforeBeingDeleted_freshOnesAreLeftAlone() {
        rescue().mkdirs()
        val now = 10_000_000_000L
        val oldTime = now - 60 * 60 * 1000L
        val old = File(rescue(), "before-1a.jpg").apply { writeBytes(original); setLastModified(oldTime) }
        val fresh = File(rescue(), "before-2b.jpg").apply { writeBytes(edited); setLastModified(now - 1000L) }
        val done = relaunch(now = now)
        assertEquals(1, done.exported)
        assertFalse(old.exists())
        // azu27 第七輪（Claude 小問題 4、Codex 第 26 項）。原本斷言匯出成「1a.jpg」（App 裡的亂碼檔名去掉開頭），換成更嚴的：
        // 檔名用它存下來的日期時間（看得出是什麼、什麼時候的），而且匯出那份的修改時間要等於原本的
        val out = File(exported, AzuRescueCopy.orphanName(old.name, oldTime))
        assertTrue(Regex("阿梓相簿救回-\\d{8}-\\d{6}\\.jpg").matches(out.name))
        assertArrayEquals(original, out.readBytes())
        assertEquals(oldTime, out.lastModified())
        assertEquals("只匯出那一份", 1, exported.listFiles()!!.size)
        assertTrue("剛建的（可能是這個行程正在用的）不碰", fresh.exists())
        // 匯不出去的舊檔留著
        val old2 = File(rescue(), "after-3c.jpg").apply { writeBytes(edited); setLastModified(oldTime) }
        assertEquals(1, relaunch(exportWorks = false, now = now).waiting)
        assertTrue(old2.exists())
        // 之後匯得出去了：編輯結果的檔名標「編輯後」
        assertEquals(1, relaunch(now = now).exported)
        assertFalse(old2.exists())
        assertArrayEquals(edited, File(exported, AzuRescueCopy.orphanName(old2.name, oldTime)).readBytes())
        assertTrue(AzuRescueCopy.orphanName(old2.name, oldTime).endsWith("-編輯後.jpg"))
    }
}
