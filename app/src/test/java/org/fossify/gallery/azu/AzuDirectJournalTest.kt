package org.fossify.gallery.azu

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * azu27 第六輪（原則 4、5；Codex 第 7、8、9、10、20 項，Claude 建議 1、3，小問題 4）：直接寫進目標（打開就清空）的單一入口
 * AzuSafeWrite.direct 和它的處理中紀錄 AzuDirectJournal。全部用假的目標（檔案或像網址那樣讀不到的）測行為，不比對原始碼。
 */
class AzuDirectJournalTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L

    private lateinit var journalDir: File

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

    private fun photo(name: String = "IMG_D.jpg", bytes: ByteArray = byteArrayOf(1, 2, 3, 4, 5, 6)): File = File(tmp.root, name).apply {
        writeBytes(bytes)
        setLastModified(t0)
    }

    private fun target(
        f: File,
        presence: () -> AzuSafeWrite.Presence = { if (f.exists()) AzuSafeWrite.Presence.HAS else AzuSafeWrite.Presence.NONE },
        open: () -> OutputStream? = { FileOutputStream(f) },
        setTime: (Long) -> Boolean = { AzuSafeWrite.setTimeChecked(f, it) },
        timeRule: Boolean = true,
    ) = AzuSafeWrite.DirectTarget(
        file = f, uri = null, name = f.name, presence = presence, open = open,
        read = { if (f.isFile) f.inputStream() else null },
        timeOf = { f.lastModified() }, setTime = setTime, discard = { f.delete() }, timeRule = timeRule,
    )

    private fun write(t: AzuSafeWrite.DirectTarget, bytes: ByteArray, stamp: AzuSafeWrite.Stamp? = null) =
        AzuSafeWrite.direct(t, stage(), rescue(), stamp = stamp, verify = { true }) { it.write(bytes); true }

    /** 寫進 [limit] 個位元組就斷掉的輸出 */
    private fun breaksAfter(f: File, limit: Int): OutputStream = object : OutputStream() {
        val o = FileOutputStream(f)
        var n = 0
        override fun write(b: Int) {
            if (n++ < limit) o.write(b) else throw IOException("記憶卡被拔掉")
        }

        override fun close() = o.close()
    }

    private fun entry(op: String, target: String = "/storage/emulated/0/DCIM/a.jpg") = AzuDirectJournal.Entry(
        op, target, false, "a.jpg", "/data/files/azu_rescue/before-x.jpg", 10L, "ab", t0,
        "/data/cache/azu_direct/direct-1.jpg", false, 12L, "cd", t0 + 1000L, "token", 5L,
    )

    // ---------------------------------------------------------------- 紀錄本身

    @Test
    fun journal_survivesAppRestart_andOddPathsRoundTrip() {
        val odd = entry("op-1", target = "/storage/emulated/0/DCIM/新 資料夾\\x\n第二行/照片%1.jpg")
        assertTrue(AzuDirectJournal.put(odd))
        assertTrue(AzuDirectJournal.put(entry("op-2")))
        // App 被砍掉、重開：從資料夾讀回來
        AzuDirectJournal.resetForTest(journalDir)
        val back = AzuDirectJournal.all().associateBy { it.op }
        assertEquals(2, back.size)
        assertEquals(odd, back["op-1"])
        assertTrue(AzuDirectJournal.uses(File("/data/files/azu_rescue/before-x.jpg")))
        assertTrue(AzuDirectJournal.uses(File("/data/cache/azu_direct/direct-1.jpg")))
        assertFalse(AzuDirectJournal.uses(File("/data/files/azu_rescue/before-y.jpg")))
        AzuDirectJournal.remove("op-1")
        AzuDirectJournal.resetForTest(journalDir)
        assertEquals(listOf("op-2"), AzuDirectJournal.all().map { it.op })
    }

    @Test
    fun journal_ignoresHalfWrittenAndBrokenRecords() {
        File(journalDir, "op-9.rec.part").writeText("寫到一半")
        File(journalDir, "op-8.rec").writeText("壞掉的紀錄")
        AzuDirectJournal.resetForTest(journalDir)
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertFalse("寫到一半的那筆還沒生效（那時還沒打開目標），刪掉", File(journalDir, "op-9.rec.part").exists())
    }

    @Test
    fun noPlaceToRecord_targetIsNeverOpened() {
        AzuDirectJournal.resetForTest(null)
        val f = photo()
        var opened = false
        val r = write(target(f, open = { opened = true; FileOutputStream(f) }), byteArrayOf(9, 9))
        assertEquals(AzuSafeWrite.Why.NO_JOURNAL, r.why)
        assertFalse("記不下來就不准打開（打開就清空）", opened)
        assertEquals(listOf<Byte>(1, 2, 3, 4, 5, 6), f.readBytes().toList())
        assertTrue("寫入前版本、暫存檔都清掉", rescue().listFiles().isNullOrEmpty() && stage().listFiles().isNullOrEmpty())
    }

    @Test
    fun recordIsOnDiskBeforeTheTargetIsOpened_andRemovedWhenDone() {
        val f = photo()
        var seen: AzuDirectJournal.Entry? = null
        val r = write(target(f, open = {
            // 打開的這一刻：紀錄已經在儲存裝置上（重開 App 讀得回來）
            AzuDirectJournal.resetForTest(journalDir)
            seen = AzuDirectJournal.all().single()
            FileOutputStream(f)
        }), byteArrayOf(9, 9, 9))
        assertTrue(r.ok)
        val e = seen!!
        assertEquals(f.absolutePath, e.target)
        assertEquals(6L, e.beforeSize)
        assertEquals(t0, e.beforeTime)
        assertEquals(3L, e.newSize)
        assertEquals(t0 + 1000L, e.newTime)
        assertEquals(AzuSafeWrite.processToken, e.token)
        assertTrue("寫完拿掉", AzuDirectJournal.all().isEmpty())
        AzuDirectJournal.resetForTest(journalDir)
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertTrue(rescue().listFiles().isNullOrEmpty())
    }

    // ---------------------------------------------------------------- 寫之前的檢查

    @Test
    fun targetThatCannotBeRead_isNotTreatedAsEmpty() {
        // Codex 第 10 項：別的 App 指定的輸出位置讀不到（權限不夠）＝看不出來有沒有內容：不寫（原本當成空的新檔直接蓋）
        val f = photo()
        var opened = false
        val unknown = write(target(f, presence = { AzuSafeWrite.Presence.UNKNOWN }, open = { opened = true; FileOutputStream(f) }), byteArrayOf(9))
        assertEquals(AzuSafeWrite.Direct.FAILED, unknown.direct)
        assertEquals(AzuSafeWrite.Why.TARGET_UNKNOWN, unknown.why)
        val throws = write(target(f, presence = { throw SecurityException("沒有讀取權限") }, open = { opened = true; FileOutputStream(f) }), byteArrayOf(9))
        assertEquals(AzuSafeWrite.Why.TARGET_UNKNOWN, throws.why)
        assertFalse(opened)
        assertEquals(6L, f.length())
        assertTrue(stage().listFiles().isNullOrEmpty())
    }

    @Test
    fun emptyOutputLocation_isWrittenWithoutABackup() {
        // 讀得到、是空的（別的 App 先建好的空檔）：照常寫，不用存寫入前版本、不改時間規則以外的東西
        val f = File(tmp.root, "crop-output.jpg").apply { writeBytes(ByteArray(0)) }
        val r = write(target(f, presence = { AzuSafeWrite.Presence.NONE }, timeRule = false), byteArrayOf(4, 4))
        assertTrue(r.ok)
        assertTrue("不照時間規則的目標不算時間沒改成", r.timeKept)
        assertEquals(listOf<Byte>(4, 4), f.readBytes().toList())
        assertTrue(rescue().listFiles().isNullOrEmpty())
    }

    @Test
    fun rescueFolderFull_refusesBeforeOpening() {
        // Codex 第 20 項：救援資料夾有上限，滿了就不再直接寫（不會越積越多把空間吃光）
        AzuSafeWrite.rescueCap = 10L
        rescue().mkdirs()
        File(rescue(), "before-old.jpg").writeBytes(ByteArray(10))
        val f = photo()
        var opened = false
        val r = write(target(f, open = { opened = true; FileOutputStream(f) }), byteArrayOf(9))
        assertEquals(AzuSafeWrite.Why.RESCUE_FULL, r.why)
        assertFalse(opened)
        assertEquals(6L, f.length())
        // 原本沒有的新檔不用存寫入前版本，不受上限影響
        assertTrue(write(target(File(tmp.root, "new.jpg")), byteArrayOf(1)).ok)
    }

    @Test
    fun keepBefore_namesNeverCollide() {
        val f = photo()
        val a = AzuSafeWrite.keepBefore(rescue(), f.name, true) { f.inputStream() } as AzuSafeWrite.Before.Kept
        val b = AzuSafeWrite.keepBefore(rescue(), f.name, true) { f.inputStream() } as AzuSafeWrite.Before.Kept
        assertTrue(a.file.path != b.file.path)
        assertTrue(a.file.readBytes().contentEquals(f.readBytes()) && b.file.readBytes().contentEquals(f.readBytes()))
    }

    // ---------------------------------------------------------------- 寫壞了

    @Test
    fun brokenWrite_contentAndTimeGoBack() {
        val f = photo()
        var opens = 0
        val r = write(target(f, open = {
            opens++
            if (opens == 1) breaksAfter(f, 2) else FileOutputStream(f)
        }), byteArrayOf(9, 9, 9, 9, 9, 9, 9, 9))
        assertEquals(AzuSafeWrite.Direct.FAILED, r.direct)
        assertEquals(listOf<Byte>(1, 2, 3, 4, 5, 6), f.readBytes().toList())
        assertEquals("修改時間也放回原值（Claude 建議 3）", t0, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertTrue(rescue().listFiles().isNullOrEmpty())
    }

    @Test
    fun cannotPutBack_exportsTheVersionBeforeSaving_andStopsWritingThatPhoto() {
        // Claude 建議 1、小問題 4：寫壞了又放不回去：寫入前的版本匯出到看得到的資料夾；這張這次 App 開著的期間不再直接寫
        val exported = File(tmp.root, "Pictures/阿梓相簿救回")
        val requests = ArrayList<AzuRescueCopy.Request>()
        AzuSafeWrite.exporter = { request ->
            requests.add(request)
            exported.mkdirs()
            val dst = File(exported, request.name)
            request.file.copyTo(dst)
            if (request.time > 0L) dst.setLastModified(request.time)
            AzuRescueCopy.Result("Pictures/阿梓相簿救回", dst.name)
        }
        val f = photo()
        var opens = 0
        val r = write(target(f, open = {
            opens++
            if (opens == 1) breaksAfter(f, 2) else null
        }), byteArrayOf(9, 9, 9, 9, 9, 9, 9, 9))
        assertEquals(AzuSafeWrite.Direct.RESCUED, r.direct)
        assertEquals("Pictures/阿梓相簿救回", r.exportedTo)
        assertEquals(listOf<Byte>(1, 2, 3, 4, 5, 6), File(exported, f.name).readBytes().toList())
        assertTrue("匯出成功才清掉 App 裡那份、拿掉紀錄", rescue().listFiles().isNullOrEmpty() && AzuDirectJournal.all().isEmpty())
        // azu27 第七輪（Codex 第 26 項、Claude 小問題 3）：寫入前那份帶原本的修改時間；這次編輯的結果也匯出一份（時間 = 寫入前 + 1 秒）
        assertEquals(listOf("IMG_D.jpg", "IMG_D-編輯後.jpg"), requests.map { it.name })
        assertEquals(listOf(t0, t0 + 1000L), requests.map { it.time })
        assertEquals(t0, File(exported, f.name).lastModified())
        assertTrue(r.editedExported)
        assertEquals(List(8) { 9.toByte() }, File(exported, "IMG_D-編輯後.jpg").readBytes().toList())
        assertTrue("暫存區也清掉", stage().listFiles().isNullOrEmpty())
        // 同一張再寫：直接擋下，目標不再被打開
        var openedAgain = false
        val again = write(target(f, open = { openedAgain = true; FileOutputStream(f) }), byteArrayOf(1))
        assertEquals(AzuSafeWrite.Why.BLOCKED, again.why)
        assertFalse(openedAgain)
        // 別張照常
        assertTrue(write(target(photo("OTHER.jpg")), byteArrayOf(2)).ok)
    }

    @Test
    fun cannotPutBack_exportFails_everythingStaysForTheNextLaunch() {
        AzuSafeWrite.exporter = { null }
        val f = photo()
        var opens = 0
        val r = write(target(f, open = {
            opens++
            if (opens == 1) breaksAfter(f, 2) else null
        }), byteArrayOf(9, 9, 9, 9, 9, 9, 9, 9))
        assertEquals(AzuSafeWrite.Direct.RESCUED, r.direct)
        assertNull(r.exportedTo)
        val kept = rescue().listFiles()!!.first { it.name.startsWith("before-") }
        assertEquals(listOf<Byte>(1, 2, 3, 4, 5, 6), kept.readBytes().toList())
        val e = AzuDirectJournal.all().single()
        assertEquals("紀錄留著，下次開 App 再匯出", kept.path, e.before)
        // azu27 第七輪：這次編輯的結果也留著（搬進救援資料夾），匯不出去就什麼都不刪
        assertEquals(List(8) { 9.toByte() }, rescue().listFiles()!!.single { it.name.startsWith("after-") }.readBytes().toList())
        assertFalse(r.editedExported)
    }

    // ---------------------------------------------------------------- 時間

    @Test
    fun timeNotApplied_isReported() {
        val f = photo()
        val s = AzuSafeWrite.Stamp()
        val r = write(target(f, setTime = { false }), byteArrayOf(7), s)
        assertTrue(r.ok)
        assertFalse(r.timeKept)
        assertEquals(t0 + 1000L, s.time)
        assertFalse(s.applied)
        // azu27 第七輪（Codex 第 9 項）：沒改成的留一筆「只差修改時間」的紀錄，重開 App 也在（下次再試）
        AzuDirectJournal.resetForTest(journalDir)
        val left = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, left.phase)
        assertEquals(f.absolutePath, left.target)
        assertEquals(t0 + 1000L, left.wantTime)
        assertEquals(1L, left.wantSize)
        assertEquals(f.lastModified(), left.wroteTime)
        // 新檔不知道來源時間（0）：本來就不用改，不算沒改成，也不留紀錄
        val g = File(tmp.root, "NEW.jpg")
        val r2 = write(target(g, setTime = { false }), byteArrayOf(7))
        assertTrue(r2.ok && r2.timeKept)
        assertEquals(1, AzuDirectJournal.all().size)
    }

    @Test
    fun timeSetThrows_isStillReportedAsNotKept() {
        val f = photo()
        val s = AzuSafeWrite.Stamp()
        val r = write(target(f, setTime = { throw IOException("記憶卡不讓改") }), byteArrayOf(7), s)
        assertTrue(r.ok)
        assertFalse(r.timeKept)
        assertNotNull(s.key)
        // azu27 第七輪（Codex 第 9 項）。原本斷言「紀錄清掉了」——修改時間沒改成卻不留任何紀錄，就是 Codex 指出的問題。
        // 換成更嚴的：寫入用的檔都清掉，但留一筆只管修改時間的紀錄（不帶寫入前版本、暫存檔的路徑），下次寫這張之前、下次開 App 再試
        val left = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, left.phase)
        assertEquals(t0 + 1000L, left.newTime)
        assertEquals("", left.before)
        assertEquals("", left.stage)
        assertTrue(left.timeOnly)
        assertTrue(rescue().listFiles().isNullOrEmpty() && stage().listFiles().isNullOrEmpty())
    }
}
