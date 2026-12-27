package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * azu27 第五輪（Codex 第 10 項）：內容換過的寫入，修改時間 = 寫入前這個目標檔的時間 + 1 秒（新檔沿用來源的時間）。
 * 由 AzuSafeWrite 在同一個目標檔的寫入鎖裡讀寫入前的時間、算、改、讀回確認；上層之後補時間（掃描完、記憶卡改媒體庫的）
 * 只在那之後這個檔沒再被寫過時才補（AzuSafeWrite.restamp）。
 * 原本上層在拿到鎖之前先算好、寫完再改一次：連按兩次旋轉，兩次都讀到同一個舊時間，第二次又把第一次的時間寫回去。
 */
class AzuWriteTimeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L // 2023-05-14 10:20:30

    /** 跟 App 一樣先指定紀錄資料夾（見 AzuSafeWriteTest）：沒有紀錄資料夾就不會寫進原檔，改用改名換上（Windows 不能改名蓋過現有檔） */
    private lateinit var journalDir: File

    @org.junit.Before
    fun initJournal() {
        AzuSafeWrite.init(tmp.newFolder("app_files"))
        // azu27 第六輪：直接寫一定要先記處理中紀錄（記不下來就不寫）
        AzuSafeWrite.resetDirectForTest()
        journalDir = tmp.newFolder("direct_pending")
        AzuDirectJournal.resetForTest(journalDir)
    }

    @org.junit.After
    fun dropDirectJournal() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
    }

    private fun photo(name: String = "IMG_T.jpg"): File = File(tmp.root, name).apply {
        writeBytes(byteArrayOf(1, 2, 3))
        setLastModified(t0)
    }

    /** 測試的內容不是真的圖：verify 換掉 */
    private fun save(target: File, bytes: ByteArray, stamp: AzuSafeWrite.Stamp?, newFileTime: Long = 0L, copy: Boolean = true, pause: Long = 0L) =
        AzuSafeWrite.replace(target, verify = { true }, allowCopyFallback = copy, newFileTime = newFileTime, stamp = stamp) {
            if (pause > 0L) Thread.sleep(pause)
            it.write(bytes)
            true
        }

    @Test
    fun twoSavesInARow_eachAddsOneSecond() {
        val f = photo()
        val s1 = AzuSafeWrite.Stamp()
        val s2 = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.OK, save(f, byteArrayOf(9), s1))
        assertEquals(t0 + 1000L, s1.time)
        assertTrue(s1.applied)
        assertEquals(t0 + 1000L, f.lastModified())
        assertEquals(AzuSafeWrite.Result.OK, save(f, byteArrayOf(8), s2))
        assertEquals("第二次是第一次寫好的時間 + 1 秒", t0 + 2000L, s2.time)
        assertEquals(t0 + 2000L, f.lastModified())
    }

    @Test
    fun lateFixUpOfAnOlderSave_isSkipped() {
        val f = photo()
        val s1 = AzuSafeWrite.Stamp()
        val s2 = AzuSafeWrite.Stamp()
        save(f, byteArrayOf(9), s1)
        save(f, byteArrayOf(8), s2)
        var used = -1L
        assertFalse("第一次存檔的掃描晚到：不能把 +1 秒寫回去", AzuSafeWrite.restamp(f.path, s1) { used = it })
        assertEquals(-1L, used)
        assertTrue(AzuSafeWrite.restamp(f.path, s2) { used = it })
        assertEquals(t0 + 2000L, used)
        // 同一張的另一種寫法（像 /sdcard 跟 /storage/emulated/0）也認得
        assertTrue(AzuSafeWrite.restamp(File(f.parentFile, "./" + f.name).path, s2) { })
        // 別張的路徑不能用這張的紀錄
        assertFalse(AzuSafeWrite.restamp(photo("OTHER.jpg").path, s2) { })
        assertFalse("沒有改過時間的不補", AzuSafeWrite.restamp(f.path, AzuSafeWrite.Stamp()) { })
        assertFalse(AzuSafeWrite.restamp(f.path, null) { })
    }

    @Test
    fun overlappingSaves_endTwoSecondsLater() {
        // 兩個存檔幾乎同時開始：寫入前的時間在鎖裡讀，後拿到鎖的讀到先寫好的
        val f = photo()
        val start = CountDownLatch(1)
        val stamps = List(2) { AzuSafeWrite.Stamp() }
        val results = arrayOfNulls<AzuSafeWrite.Result>(2)
        val threads = stamps.mapIndexed { i, s ->
            Thread {
                start.await()
                results[i] = save(f, byteArrayOf(i.toByte(), 7), s, pause = 80L)
            }.apply { start() }
        }
        start.countDown()
        threads.forEach { it.join(TimeUnit.SECONDS.toMillis(10)) }
        assertEquals(listOf(AzuSafeWrite.Result.OK, AzuSafeWrite.Result.OK), results.toList())
        assertEquals(setOf(t0 + 1000L, t0 + 2000L), stamps.map { it.time }.toSet())
        assertEquals(t0 + 2000L, f.lastModified())
        // 只有後寫的那個可以補時間
        assertEquals(1, stamps.count { s -> AzuSafeWrite.restamp(f.path, s) { } })
    }

    @Test
    fun newFile_takesTheSourceTime() {
        val f = File(tmp.root, "NEW.jpg")
        val s = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.OK, save(f, byteArrayOf(7), s, newFileTime = t0 - 5000L))
        assertEquals("另存成新檔沿用原圖的時間（不加 1 秒）", t0 - 5000L, f.lastModified())
        assertEquals(t0 - 5000L, s.time)
        // 不知道來源的時間（0）：不動，也沒有要補的
        val g = File(tmp.root, "NEW2.jpg")
        val s2 = AzuSafeWrite.Stamp()
        save(g, byteArrayOf(7), s2)
        assertEquals(0L, s2.time)
        assertFalse(s2.applied)
        assertFalse(AzuSafeWrite.restamp(g.path, s2) { })
    }

    @Test
    fun failedSave_leavesTimeAndStampAlone() {
        val f = photo()
        val ok = AzuSafeWrite.Stamp()
        save(f, byteArrayOf(9), ok)
        val s = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.FAILED, AzuSafeWrite.replace(f, verify = { true }, stamp = s) { false })
        assertEquals(t0 + 1000L, f.lastModified())
        assertEquals(0L, s.time)
        // 失敗的不算一次寫入：前一次的補時間照樣可以做
        assertTrue(AzuSafeWrite.restamp(f.path, ok) { })
    }

    @Test
    fun timeThatDidNotStick_isNotApplied() {
        // 檔案系統沒接受（setLastModified 回 true，讀回來還是舊的）：不能當成改好了
        val f = photo()
        val stuck = object : File(f.path) {
            override fun setLastModified(time: Long): Boolean = true
            override fun lastModified(): Long = t0
        }
        assertFalse(AzuSafeWrite.setTimeChecked(stuck, t0 + 1000L))
        assertFalse("還原檔案時間也一樣", AzuKeepDates.restoreFileTime(stuck, t0 + 1000L))
        assertTrue(AzuSafeWrite.setTimeChecked(f, t0 + 1000L))
        assertFalse(AzuSafeWrite.setTimeChecked(f, 0L))
        // 讀回差不到 1 秒才算一樣（原本差不到 2 秒就算，連完全沒加上 1 秒也會過）
        assertTrue(AzuMediaDates.sameTime(t0 + 999L, t0))
        assertFalse(AzuMediaDates.sameTime(t0 + 1000L, t0))
        assertFalse(AzuMediaDates.sameTime(t0 - 1000L, t0))
    }

    /** 直接寫的目標（真的檔）：打開就清空，寫完關掉時修改時間變成「現在」（[now]，像真的系統一樣） */
    private fun fileTarget(f: File, now: Long = t0 + 86_400_000L, setTime: (Long) -> Boolean = { AzuSafeWrite.setTimeChecked(f, it) }) =
        AzuSafeWrite.DirectTarget(
            file = f, uri = null, name = f.name,
            presence = { if (f.exists()) AzuSafeWrite.Presence.HAS else AzuSafeWrite.Presence.NONE },
            open = {
                val o = FileOutputStream(f)
                object : java.io.FilterOutputStream(o) {
                    override fun write(b: ByteArray, off: Int, len: Int) = o.write(b, off, len)

                    override fun close() {
                        super.close()
                        f.setLastModified(now)
                    }
                }
            },
            read = { if (f.isFile) f.inputStream() else null },
            timeOf = { f.lastModified() },
            setTime = setTime,
            discard = { f.delete() },
        )

    private fun direct(t: AzuSafeWrite.DirectTarget, bytes: ByteArray, stamp: AzuSafeWrite.Stamp?, newFileTime: Long = 0L) = AzuSafeWrite.direct(
        t, File(tmp.root, "stage"), File(tmp.root, "rescue"), newFileTime = newFileTime, stamp = stamp, verify = { true },
    ) { it.write(bytes); true }

    @Test
    fun directWrite_usesTheTimeReadBeforeOpening() {
        // azu27 第六輪（原則 5）：寫入前的時間在寫入鎖裡、打開（清空、時間變成現在）之前讀；寫完改成那個時間 + 1 秒
        val f = photo()
        val s = AzuSafeWrite.Stamp()
        val r = direct(fileTarget(f), byteArrayOf(5), s)
        assertTrue(r.ok)
        assertTrue(r.timeKept)
        assertEquals(t0 + 1000L, f.lastModified())
        assertEquals(t0 + 1000L, s.time)
        assertTrue(s.applied)
        // 原本沒有的檔：照來源的時間
        val g = File(tmp.root, "D.jpg")
        val s2 = AzuSafeWrite.Stamp()
        assertTrue(direct(fileTarget(g), byteArrayOf(1), s2, newFileTime = t0 - 1000L).ok)
        assertEquals(t0 - 1000L, g.lastModified())
        // 之後又被一般存檔寫過：直接寫那次的補時間不做
        save(f, byteArrayOf(4), AzuSafeWrite.Stamp())
        assertFalse(AzuSafeWrite.restamp(f.path, s) { })
    }

    @Test
    fun directWritesInARow_eachAddsOneSecond() {
        val f = photo()
        val s1 = AzuSafeWrite.Stamp()
        val s2 = AzuSafeWrite.Stamp()
        assertTrue(direct(fileTarget(f), byteArrayOf(9), s1).ok)
        assertTrue(direct(fileTarget(f), byteArrayOf(8), s2).ok)
        assertEquals(t0 + 1000L, s1.time)
        assertEquals("第二次是第一次寫好的時間 + 1 秒", t0 + 2000L, s2.time)
        assertEquals(t0 + 2000L, f.lastModified())
        // 一般存檔和直接寫混著來也一樣（同一把寫入鎖、同一套時間）
        val s3 = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.OK, save(f, byteArrayOf(7), s3))
        assertEquals(t0 + 3000L, s3.time)
        assertFalse("舊的那次不能補", AzuSafeWrite.restamp(f.path, s2) { })
    }

    @Test
    fun overlappingDirectWrites_endTwoSecondsLater() {
        // 兩個直接寫幾乎同時開始（例如連按兩次縮小、旋轉）：整段在同一把寫入鎖裡，後拿到鎖的讀到先寫好的時間
        val f = photo()
        val start = CountDownLatch(1)
        val stamps = List(2) { AzuSafeWrite.Stamp() }
        val results = arrayOfNulls<AzuSafeWrite.DirectResult>(2)
        val threads = stamps.mapIndexed { i, s ->
            Thread {
                start.await()
                results[i] = AzuSafeWrite.direct(fileTarget(f), File(tmp.root, "stage"), File(tmp.root, "rescue"), stamp = s, verify = { true }) {
                    Thread.sleep(80L)
                    it.write(byteArrayOf(i.toByte(), 7))
                    true
                }
            }.apply { start() }
        }
        start.countDown()
        threads.forEach { it.join(TimeUnit.SECONDS.toMillis(10)) }
        assertTrue(results.all { it?.ok == true })
        assertEquals(setOf(t0 + 1000L, t0 + 2000L), stamps.map { it.time }.toSet())
        assertEquals(t0 + 2000L, f.lastModified())
        assertEquals(1, stamps.count { s -> AzuSafeWrite.restamp(f.path, s) { } })
    }

    @Test
    fun failedDirectWrite_putsTheTimeBackToo() {
        // Claude 建議 3：寫壞了用寫入前的版本放回去，內容放回原樣，修改時間也要放回原值（不然下一次變成「現在 + 1 秒」）
        val f = photo()
        val original = f.readBytes()
        var opens = 0
        val t = AzuSafeWrite.DirectTarget(
            file = f, uri = null, name = f.name,
            presence = { AzuSafeWrite.Presence.HAS },
            open = {
                opens++
                f.setLastModified(t0 + 86_400_000L)
                if (opens == 1) object : java.io.OutputStream() {
                    val o = FileOutputStream(f)
                    var n = 0
                    override fun write(b: Int) {
                        if (n++ < 1) o.write(b) else throw java.io.IOException("記憶卡被拔掉")
                    }

                    override fun close() = o.close()
                } else FileOutputStream(f)
            },
            read = { f.inputStream() },
            timeOf = { f.lastModified() },
            setTime = { AzuSafeWrite.setTimeChecked(f, it) },
        )
        val s = AzuSafeWrite.Stamp()
        val r = direct(t, byteArrayOf(9, 9, 9, 9), s)
        assertEquals(AzuSafeWrite.Direct.FAILED, r.direct)
        assertEquals(listOf<Byte>(1, 2, 3), f.readBytes().toList())
        assertTrue(original.contentEquals(f.readBytes()))
        assertEquals("修改時間放回寫入前的", t0, f.lastModified())
        assertEquals(0L, s.time)
        // 下一次存檔照原本的時間 + 1 秒
        val s2 = AzuSafeWrite.Stamp()
        assertTrue(direct(fileTarget(f), byteArrayOf(5), s2).ok)
        assertEquals(t0 + 1000L, f.lastModified())
    }

    @Test
    fun timeThatCannotBeSet_isReportedNotHidden() {
        // Codex 第 9 項：內容寫好了、修改時間改不上去（記憶卡這類不讓改）：照實回報，不說存好了了事
        val f = photo()
        val s = AzuSafeWrite.Stamp()
        val r = direct(fileTarget(f, setTime = { false }), byteArrayOf(5), s)
        assertTrue("內容寫好了", r.ok)
        assertFalse("時間沒改成要照實說", r.timeKept)
        assertFalse(s.applied)
        assertEquals("該有的時間記著（掃完改媒體庫用）", t0 + 1000L, s.time)
        // 一般存檔也一樣：讀不到現在的修改時間（0）就不寫（算不出原本 + 1 秒）
        val noTime = object : File(f.path) {
            override fun lastModified(): Long = 0L
        }
        val before = f.readBytes()
        assertEquals(AzuSafeWrite.Result.FAILED, save(noTime, byteArrayOf(1), AzuSafeWrite.Stamp()))
        assertTrue("原檔沒動", before.contentEquals(f.readBytes()))
        assertEquals(AzuSafeWrite.Why.TIME_UNKNOWN, direct(fileTarget(noTime), byteArrayOf(1), AzuSafeWrite.Stamp()).why)
        assertTrue(before.contentEquals(f.readBytes()))
    }

    // azu27 第七輪（Codex 第 9、10 項）。換掉原本的 sdCardTimeCannotBeSet_nextSaveStillUsesTheIntendedBase：
    // 那個測試要求「修改時間改不上去時，下一次拿記憶體裡記的『該有的時間』當寫入前的時間」。那跟使用者的規則
    // （寫入前目標檔實際的修改時間 + 1 秒）不一樣，而且只記在記憶體，重開 App 之後算出來又不同。
    // 換成下面三個更嚴的：改不上去要留一筆重開 App 也在的紀錄；下次寫之前先把上次的補上；
    // 補不上就照實際讀到的時間算；之後被別人動過的檔，那筆紀錄作廢、絕不拿舊值去改。

    @Test
    fun timeThatCannotBeSet_leavesARecord_andTheNextSaveSettlesItFirst() {
        val f = photo()
        val now = t0 + 86_400_000L
        var canSet = false
        val asked = ArrayList<Long>()
        val setTime: (Long) -> Boolean = { asked.add(it); canSet && AzuSafeWrite.setTimeChecked(f, it) }
        val s1 = AzuSafeWrite.Stamp()
        val r1 = direct(fileTarget(f, now = now, setTime = setTime), byteArrayOf(5), s1)
        assertTrue(r1.ok)
        assertFalse(r1.timeKept)
        assertEquals("檔案時間改不上去：停在寫完的當下", now, f.lastModified())
        assertEquals(t0 + 1000L, s1.time)
        // 留了一筆「只差修改時間」的紀錄：重開 App（從資料夾重新讀）也在
        AzuDirectJournal.resetForTest(journalDir)
        val left = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, left.phase)
        assertEquals(t0 + 1000L, left.newTime)
        assertEquals(now, left.wroteTime)
        assertEquals("", left.before)
        // 第二次寫：這次改得上去。先把上次的補上（t0 + 1 秒），這次讀到的寫入前時間就是它，所以是 t0 + 2 秒
        canSet = true
        asked.clear()
        val s2 = AzuSafeWrite.Stamp()
        val r2 = direct(fileTarget(f, now = now, setTime = setTime), byteArrayOf(6), s2)
        assertTrue(r2.ok && r2.timeKept)
        assertEquals("先補上次的，再改這次的", listOf(t0 + 1000L, t0 + 2000L), asked)
        assertEquals(t0 + 2000L, s2.time)
        assertEquals(t0 + 2000L, f.lastModified())
        assertTrue("都補上了，不留紀錄", AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun timeThatStillCannotBeSet_theRuleUsesTheTimeActuallyRead() {
        val f = photo()
        val now = t0 + 86_400_000L
        assertTrue(direct(fileTarget(f, now = now, setTime = { false }), byteArrayOf(5), AzuSafeWrite.Stamp()).ok)
        // 還是改不上去：照規則「寫入前目標檔實際的修改時間 + 1 秒」（實際是上次寫完的當下），不拿記的值
        val s2 = AzuSafeWrite.Stamp()
        val r2 = direct(fileTarget(f, now = now + 60_000L, setTime = { false }), byteArrayOf(6, 6), s2)
        assertTrue(r2.ok)
        assertFalse(r2.timeKept)
        assertEquals(now + 1000L, s2.time)
        // 紀錄只留最新的一筆（上一筆講的那份內容已經被這次換掉）
        val left = AzuDirectJournal.all().single()
        assertEquals(now + 1000L, left.newTime)
        assertEquals(now + 60_000L, left.wroteTime)
        assertEquals(2L, left.newSize)
    }

    @Test
    fun timeRecord_isDroppedWhenSomeoneElseTouchedTheFile() {
        val f = photo()
        val now = t0 + 86_400_000L
        assertTrue(direct(fileTarget(f, now = now, setTime = { false }), byteArrayOf(5), AzuSafeWrite.Stamp()).ok)
        assertEquals(1, AzuDirectJournal.all().size)
        // 之後檔案被別人動過（修改時間不是我們寫完的那個）：那筆紀錄作廢，不拿「t0 + 1 秒」去改；照檔案現在的時間 + 1 秒
        f.setLastModified(now + 500_000L)
        val asked = ArrayList<Long>()
        val s3 = AzuSafeWrite.Stamp()
        val r3 = direct(
            fileTarget(f, now = now + 900_000L, setTime = { asked.add(it); AzuSafeWrite.setTimeChecked(f, it) }), byteArrayOf(7), s3,
        )
        assertTrue(r3.ok && r3.timeKept)
        assertEquals(listOf(now + 501_000L), asked)
        assertEquals(now + 501_000L, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
        // 大小不一樣也算被動過（時間剛好一樣的情況）
        val g = photo("IMG_T2.jpg")
        assertTrue(direct(fileTarget(g, now = now, setTime = { false }), byteArrayOf(5), AzuSafeWrite.Stamp()).ok)
        g.writeBytes(byteArrayOf(1, 2, 3, 4))
        g.setLastModified(now)
        asked.clear()
        assertTrue(direct(fileTarget(g, now = now + 900_000L, setTime = { asked.add(it); AzuSafeWrite.setTimeChecked(g, it) }), byteArrayOf(7), null).ok)
        assertEquals(listOf(now + 1000L), asked)
    }

    @Test
    fun ordinarySave_timeThatCannotBeSet_isRecordedAndSettledToo() {
        // 一般存檔（先寫暫存檔再換上）也一樣（Codex 第 9 項：原本改不上去就算了，沒有任何紀錄）
        val f = photo()
        val stuck = object : File(f.path) {
            override fun setLastModified(time: Long): Boolean = false
        }
        val s1 = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.OK, save(stuck, byteArrayOf(9), s1))
        assertFalse(s1.applied)
        assertEquals(t0 + 1000L, s1.time)
        AzuDirectJournal.resetForTest(journalDir)
        val left = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, left.phase)
        assertEquals(f.absolutePath, left.target)
        assertEquals(t0 + 1000L, left.newTime)
        // 下一次存（改得上去了）：先補上次的，這次是 t0 + 2 秒；直接寫和一般存檔用同一套紀錄
        val s2 = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.OK, save(f, byteArrayOf(8), s2))
        assertEquals(t0 + 2000L, s2.time)
        assertEquals(t0 + 2000L, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    // azu27 第八輪（Codex 第 15 項）：下次寫這一張之前補上一次的修改時間——內容也要是那一份才補

    @Test
    fun pendingTime_isNotAppliedToOtherContentOfTheSameSizeAndTime() {
        val now = t0 + 86_400_000L
        val asked = ArrayList<Long>()
        // 直接寫那條：第一次改不上去，留了紀錄
        val g = photo("IMG_T3.jpg")
        assertTrue(direct(fileTarget(g, now = now, setTime = { false }), byteArrayOf(5), AzuSafeWrite.Stamp()).ok)
        assertTrue("紀錄記著內容雜湊", AzuDirectJournal.all().single().wantSha.isNotEmpty())
        // 別的 App 換成一樣大的另一份內容，修改時間也剛好一樣
        g.writeBytes(byteArrayOf(6))
        g.setLastModified(now)
        assertTrue(direct(fileTarget(g, now = now + 900_000L, setTime = { asked.add(it); AzuSafeWrite.setTimeChecked(g, it) }), byteArrayOf(7), null).ok)
        assertEquals("沒有先拿舊的時間（t0 + 1 秒）去改別人寫的內容；這次照實際讀到的時間 + 1 秒", listOf(now + 1000L), asked)
        assertTrue(AzuDirectJournal.all().isEmpty())
        // 一般存檔（寫進既有檔）那條也一樣
        val f = photo("IMG_T4.jpg")
        val stuck = object : File(f.path) {
            override fun setLastModified(time: Long): Boolean = false
        }
        assertEquals(AzuSafeWrite.Result.OK, save(stuck, byteArrayOf(9), AzuSafeWrite.Stamp()))
        val left = AzuDirectJournal.all().single()
        val wrote = f.lastModified()
        assertEquals(wrote, left.wroteTime)
        f.writeBytes(byteArrayOf(4))
        f.setLastModified(wrote)
        val s2 = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.OK, save(f, byteArrayOf(8), s2))
        assertEquals("照實際讀到的時間算，不是 t0 + 2 秒", wrote + 1000L, s2.time)
        assertEquals(wrote + 1000L, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun pendingTime_ofASaveByRename_remembersTheContent_andIsStillSettledWhenNothingChanged() {
        // 改名換上那條（存成新檔）：修改時間改不上去留的紀錄，原本不記內容雜湊。現在記；內容沒變的，下次寫之前照樣先補
        val n = object : File(tmp.root, "NEW_T.jpg") {
            override fun setLastModified(time: Long): Boolean = false
        }
        assertEquals(AzuSafeWrite.Result.OK, save(n, byteArrayOf(9), AzuSafeWrite.Stamp(), newFileTime = t0))
        val rec = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, rec.phase)
        assertEquals(t0, rec.wantTime)
        assertEquals("記著寫好的那份內容的雜湊", org.fossify.commons.helpers.AzuHash.sha256(byteArrayOf(9)), rec.wantSha)
        val plain = File(n.path)
        val s = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.OK, save(plain, byteArrayOf(8), s))
        assertEquals("內容沒變：先補上次的（t0），這次是 t0 + 1 秒", t0 + 1000L, s.time)
        assertEquals(t0 + 1000L, plain.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    // azu27 第十一輪（Codex 抽查 B (ii)）：大小和雜湊要是同一次內容讀取的；資料夾回報的大小不準的時候不能因此作廢

    @Test
    fun pendingTime_ofASaveByRename_recordsTheSizeOfTheContentItRead_notWhatTheFolderReports() {
        // 有些 Android 8.0 的記憶卡：剛換上的檔，資料夾回報的大小還是舊的。原本大小問資料夾、雜湊另外讀內容：兩個講的不是同一份
        val n = object : File(tmp.root, "NEW_S.jpg") {
            override fun setLastModified(time: Long): Boolean = false
            override fun length(): Long = 3L
        }
        val fresh = byteArrayOf(9, 9, 9, 9, 9)
        assertEquals(AzuSafeWrite.Result.OK, save(n, fresh, AzuSafeWrite.Stamp(), newFileTime = t0))
        val rec = AzuDirectJournal.all().single()
        assertEquals("大小是讀內容那一次讀到的，不是資料夾回報的", 5L, rec.wantSize)
        assertEquals(org.fossify.commons.helpers.AzuHash.sha256(fresh), rec.wantSha)
        // 所以內容沒變的，下次寫之前照樣補得上（核對時讀到的大小要跟記的一樣）
        val plain = File(n.path)
        val s = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.OK, save(plain, byteArrayOf(8), s))
        assertEquals("先補上次的（t0），這次是 t0 + 1 秒", t0 + 1000L, s.time)
        assertEquals(t0 + 1000L, plain.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun pendingTime_isStillSettled_whenTheFolderReportsAStaleSize_butTheContentIsTheSame() {
        // 留紀錄的時候記的是對的；下次寫之前核對，資料夾回報的大小是舊的。原本先比這個大小：對不上就作廢，修改時間補不上
        val now = t0 + 86_400_000L
        val h = photo("IMG_T8.jpg")
        assertTrue(direct(fileTarget(h, now = now, setTime = { false }), byteArrayOf(5, 5), AzuSafeWrite.Stamp()).ok)
        assertEquals(2L, AzuDirectJournal.all().single().wantSize)
        val stale = object : File(h.path) {
            override fun length(): Long = 3L
        }
        // 一般存檔那條
        val s = AzuSafeWrite.Stamp()
        assertEquals(AzuSafeWrite.Result.OK, save(stale, byteArrayOf(8), s))
        assertEquals("內容還是那一份：先補上次的（t0 + 1 秒），這次是 t0 + 2 秒", t0 + 2000L, s.time)
        assertEquals(t0 + 2000L, h.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun pendingTime_directWrite_isStillSettled_whenTheFolderReportsAStaleSize() {
        // 直接寫那條也一樣（原本用目標檔回報的大小先比）
        val now = t0 + 86_400_000L
        val h = photo("IMG_T9.jpg")
        assertTrue(direct(fileTarget(h, now = now, setTime = { false }), byteArrayOf(5, 5), AzuSafeWrite.Stamp()).ok)
        val stale = object : File(h.path) {
            override fun length(): Long = 3L
        }
        val asked = ArrayList<Long>()
        val s = AzuSafeWrite.Stamp()
        assertTrue(direct(fileTarget(stale, now = now + 900_000L, setTime = { asked.add(it); AzuSafeWrite.setTimeChecked(h, it) }), byteArrayOf(7), s).ok)
        assertEquals("先補上次的，再改這次的", listOf(t0 + 1000L, t0 + 2000L), asked)
        assertEquals(t0 + 2000L, s.time)
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun pendingTime_theSizeReadWithTheContentMustMatchTheRecord() {
        // 雜湊一樣、讀到的大小跟記的不一樣（紀錄兩個值不是同一份的）：證明不了，作廢、不補
        val now = t0 + 86_400_000L
        val h = photo("IMG_T10.jpg")
        assertTrue(direct(fileTarget(h, now = now, setTime = { false }), byteArrayOf(5, 5), AzuSafeWrite.Stamp()).ok)
        val rec = AzuDirectJournal.all().single()
        assertTrue(AzuDirectJournal.put(rec.copy(newSize = rec.newSize + 4L)))
        val asked = ArrayList<Long>()
        assertTrue(direct(fileTarget(h, now = now + 900_000L, setTime = { asked.add(it); AzuSafeWrite.setTimeChecked(h, it) }), byteArrayOf(7), null).ok)
        assertEquals("沒有先補上次的；這次照實際讀到的時間 + 1 秒", listOf(now + 1000L), asked)
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun pendingTime_theCheck_takesOnlyOneReadOfTheContent_andNoFolderSize() {
        // 核對的函式沒有另外問資料夾大小的參數，交進來的只有「整份讀一次」的結果；呼叫它的就三個地方
        // （改名換上、記憶卡存檔、直接寫——各有會跑的測試）。
        // azu27 第十二輪：多了回傳值（這次補成的修改時間）和第四個呼叫的地方（settleOwedTime：存檔流程記版本之前先補，
        // 會跑的測試在 AzuRound12Test）。釘的東西跟著換、沒有放鬆：參數還是那四個；第四個地方的讀法要跟改名換上、
        // 記憶卡存檔逐字一樣（多釘這一條）
        val safe = code("azu/AzuSafeWrite.kt")
        val wrong = ArrayList<String>()
        fun count(s: String) = safe.split(s).size - 1
        if (count("    private fun settlePendingTime(target: String, timeOf: () -> Long, contentOf: () -> AzuHash.Copied?, setTime: (Long) -> Boolean): Long {\n") != 1) {
            wrong.add("核對的函式只收：路徑、現在的時間、整份讀一次的結果、改時間")
        }
        if (count("settlePendingTime(") != 5) wrong.add("除了那四個地方沒有別人呼叫")
        if (count("settlePendingTime(target.absolutePath, { target.lastModified() }, { hashOf(target) }) { setTimeChecked(target, it) }\n") != 3) {
            wrong.add("settleOwedTime 的讀法跟改名換上、記憶卡存檔一樣")
        }
        // 整份讀一次：大小是讀的時候數出來的，不是問檔案系統的
        if (count("        AzuHash.sha256(open) { size = it }?.let { AzuHash.Copied(size, it) }\n") != 1) wrong.add("readOnce 的大小是讀的時候數的")
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun pendingTime_whenTheContentCannotBeReadNow_isKeptForLater() {
        val now = t0 + 86_400_000L
        val h = photo("IMG_T5.jpg")
        assertTrue(direct(fileTarget(h, now = now, setTime = { false }), byteArrayOf(5), AzuSafeWrite.Stamp()).ok)
        val asked = ArrayList<Long>()
        val unreadable = AzuSafeWrite.DirectTarget(
            file = h, uri = null, name = h.name,
            presence = { AzuSafeWrite.Presence.HAS },
            open = { throw AssertionError("讀不到寫入前的內容就不該打開") },
            read = { null },
            timeOf = { h.lastModified() },
            setTime = { asked.add(it); true },
        )
        assertFalse(direct(unreadable, byteArrayOf(7), null).ok)
        assertTrue("讀不到內容：不補", asked.isEmpty())
        assertEquals("紀錄留著，讀得到的時候再補", 1, AzuDirectJournal.all().size)
        assertEquals(now, h.lastModified())
    }

    @Test
    fun pendingTime_whenTheFileIsBeingWrittenWhileItIsChecked_isDropped() {
        val now = t0 + 86_400_000L
        val h = photo("IMG_T6.jpg")
        assertTrue(direct(fileTarget(h, now = now, setTime = { false }), byteArrayOf(5), AzuSafeWrite.Stamp()).ok)
        val asked = ArrayList<Long>()
        var reads = 0
        val busy = AzuSafeWrite.DirectTarget(
            file = h, uri = null, name = h.name,
            presence = { AzuSafeWrite.Presence.HAS },
            open = { FileOutputStream(h) },
            read = {
                // 第一次讀（核對上次留的紀錄）的當下，別的 App 正在動它：內容還一樣，修改時間變了
                if (++reads == 1) h.setLastModified(now + 2000L)
                h.inputStream()
            },
            timeOf = { h.lastModified() },
            setTime = { asked.add(it); AzuSafeWrite.setTimeChecked(h, it) },
        )
        assertTrue(direct(busy, byteArrayOf(7), null).ok)
        assertEquals("沒有先補上次的（t0 + 1 秒）；這次照實際讀到的時間 + 1 秒", listOf(now + 3000L), asked)
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    // azu27 第八輪（Codex 第 12 項）：原本沒有檔的位置，準備好要換上的時候卻有了

    @Test
    fun nameThatWasFreeAtTheStart_butTakenByTheTimeTheNewContentIsReady_isNotOverwritten() {
        // 另存成新檔名：一開始那個位置沒有檔。寫暫存檔、抄 EXIF 的這段時間，別的 App 剛好存了一個同名的檔進來。
        // 原本：改名直接蓋掉它，或把它當成要蓋掉的原檔寫進去
        for (copy in listOf(true, false)) {
            val f = File(tmp.root, "NEW_$copy.jpg")
            val listed = tmp.root.list()!!.toSet()
            val s = AzuSafeWrite.Stamp()
            val r = AzuSafeWrite.replace(f, verify = { true }, allowCopyFallback = copy, newFileTime = t0, stamp = s) { out ->
                // 別的 App 在這個時候存了同名的檔
                f.writeBytes(byteArrayOf(4, 4, 4, 4))
                f.setLastModified(t0 + 5000L)
                out.write(byteArrayOf(9))
                true
            }
            assertEquals("copy=$copy", AzuSafeWrite.Result.FAILED, r)
            assertEquals("原因照實說：準備的期間有變動", AzuSafeWrite.Why.CHANGED, s.direct?.why)
            assertTrue("別人的檔原封不動", byteArrayOf(4, 4, 4, 4).contentEquals(f.readBytes()))
            assertEquals(t0 + 5000L, f.lastModified())
            assertEquals("資料夾裡只多了別人的那個檔：暫存檔收掉了", listed + f.name, tmp.root.list()!!.toSet())
            assertTrue(AzuDirectJournal.all().isEmpty())
        }
        // 對照：位置一直是空的，照常存成新檔
        val free = File(tmp.root, "NEW_free.jpg")
        assertEquals(AzuSafeWrite.Result.OK, save(free, byteArrayOf(9), AzuSafeWrite.Stamp(), newFileTime = t0))
        assertTrue(byteArrayOf(9).contentEquals(free.readBytes()))
        // 對照：一開始就有的檔照常蓋掉
        val there = photo("THERE.jpg")
        assertEquals(AzuSafeWrite.Result.OK, save(there, byteArrayOf(8), AzuSafeWrite.Stamp()))
        assertTrue(byteArrayOf(8).contentEquals(there.readBytes()))
    }

    @Test
    fun directWrite_toANameThatWasFree_isNotOpenedWhenAFileAppearsMeanwhile() {
        // 直接寫（打開就清空）：一開始沒有檔，所以沒有寫入前的版本可以留。準備新內容的這段時間別的 App 存了同名的檔——
        // 原本照樣打開（清空它）寫進去，那個檔就沒了，而且沒有任何備份
        val f = File(tmp.root, "NEW_D.jpg")
        var opened = 0
        val t = AzuSafeWrite.DirectTarget(
            file = f, uri = null, name = f.name,
            presence = { if (f.exists()) AzuSafeWrite.Presence.HAS else AzuSafeWrite.Presence.NONE },
            open = {
                opened++
                FileOutputStream(f)
            },
            read = { if (f.isFile) f.inputStream() else null },
            timeOf = { f.lastModified() },
            setTime = { AzuSafeWrite.setTimeChecked(f, it) },
            discard = { f.delete() },
        )
        val r = AzuSafeWrite.direct(t, File(tmp.root, "stage"), File(tmp.root, "rescue"), newFileTime = t0, verify = { true }) { out ->
            f.writeBytes(byteArrayOf(4, 4, 4, 4))
            f.setLastModified(t0 + 5000L)
            out.write(byteArrayOf(9))
            true
        }
        assertFalse(r.ok)
        assertEquals(AzuSafeWrite.Direct.FAILED, r.direct)
        assertEquals(AzuSafeWrite.Why.CHANGED, r.why)
        assertEquals("絕不打開", 0, opened)
        assertTrue(byteArrayOf(4, 4, 4, 4).contentEquals(f.readBytes()))
        assertEquals(t0 + 5000L, f.lastModified())
        assertTrue("處理中紀錄、暫存檔都收掉", AzuDirectJournal.all().isEmpty() && File(tmp.root, "stage").listFiles().isNullOrEmpty())
        assertTrue(File(tmp.root, "rescue").listFiles().isNullOrEmpty())
        // 第二次看的時候看不出來在不在：也不打開
        val g = File(tmp.root, "NEW_E.jpg")
        var looks = 0
        val unsure = AzuSafeWrite.DirectTarget(
            file = g, uri = null, name = g.name,
            presence = { if (++looks == 1) AzuSafeWrite.Presence.NONE else AzuSafeWrite.Presence.UNKNOWN },
            open = {
                opened++
                FileOutputStream(g)
            },
            read = { null }, timeOf = { 0L }, setTime = { false },
        )
        val r2 = direct(unsure, byteArrayOf(9), null, newFileTime = t0)
        assertFalse(r2.ok)
        assertEquals(AzuSafeWrite.Why.CHANGED, r2.why)
        assertEquals(0, opened)
        assertFalse(g.exists())
        assertEquals(2, looks)
        // 對照：一直沒有檔的照常寫（前後各看一次）
        val h = File(tmp.root, "NEW_F.jpg")
        looks = 0
        val fine = AzuSafeWrite.DirectTarget(
            file = h, uri = null, name = h.name,
            presence = {
                looks++
                if (h.exists()) AzuSafeWrite.Presence.HAS else AzuSafeWrite.Presence.NONE
            },
            open = { FileOutputStream(h) },
            read = { if (h.isFile) h.inputStream() else null },
            timeOf = { h.lastModified() },
            setTime = { AzuSafeWrite.setTimeChecked(h, it) },
        )
        assertTrue(direct(fine, byteArrayOf(9), null, newFileTime = t0).ok)
        assertEquals(2, looks)
        assertTrue(byteArrayOf(9).contentEquals(h.readBytes()))
    }

    @Test
    fun writeDirectWithTarget_stampsInsideTheLock() {
        val f = photo()
        val s = AzuSafeWrite.Stamp()
        val stage = File(tmp.root, "stage").apply { mkdirs() }
        val rescue = File(tmp.root, "rescue").apply { mkdirs() }
        val r = AzuSafeWrite.writeDirect(
            stage, rescue, f.name, targetExists = true,
            open = { FileOutputStream(f) },
            read = { f.inputStream() },
            verify = { true },
            target = f, stamp = s,
        ) { it.write(byteArrayOf(4, 4, 4)); true }
        assertEquals(AzuSafeWrite.Direct.OK, r)
        assertEquals(listOf<Byte>(4, 4, 4), f.readBytes().toList())
        assertEquals(t0 + 1000L, f.lastModified())
        assertEquals(t0 + 1000L, s.time)
        // 沒寫成的不改時間
        val s2 = AzuSafeWrite.Stamp()
        val before = f.lastModified()
        val r2 = AzuSafeWrite.writeDirect(
            stage, rescue, f.name, targetExists = true,
            open = { null }, read = { f.inputStream() }, verify = { true }, target = f, stamp = s2,
        ) { it.write(byteArrayOf(1)); true }
        assertEquals(AzuSafeWrite.Direct.FAILED, r2)
        assertEquals(before, f.lastModified())
        assertEquals(0L, s2.time)
    }

    private val root = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }

    private fun code(rel: String) = File(root, rel).readText().replace("\r\n", "\n").replace(Regex("""//.*"""), "")

    @Test
    fun upperLayersUseTheStampNotTheirOwnTime() {
        // 旋轉、縮小、編輯器、復原：不再自己先算時間、寫完再改一次；直接寫的時間由 AzuSafeWrite.direct 在鎖裡讀、算、改
        // （行為見上面 directWrite_* 幾個測試），這裡確認上層把時間交給它、補時間一律經過 restamp
        val act = code("extensions/Activity.kt")
        val rotate = act.substringAfter("fun BaseSimpleActivity.saveRotatedImageToFile(").substringBefore("\nfun ")
        assertFalse(rotate.contains("savedTime"))
        assertEquals(2, Regex("newFileTime = oldLastModified, stamp = stamp\\) \\{ write\\(it\\) \\}").findAll(rotate).count())
        assertTrue(rotate.contains("newFileTime = oldLastModified, stamp = stamp,\n"))
        assertTrue(rotate.contains("AzuSafeWrite.restamp(newPath, stamp) { t -> AzuKeepDates.afterRescan(this, newPath, t) }"))
        val byExif = act.substringAfter("fun Activity.tryRotateByExif(").substringBefore("\nfun ")
        assertFalse(byExif.contains("savedTime"))
        assertTrue(byExif.contains("allowCopyFallback = false, stamp = stamp)"))
        assertTrue(byExif.contains("AzuSafeWrite.restamp(path, stamp) { t -> AzuKeepDates.afterRescan(this, path, t) }"))
        val turned = act.substringAfter("fun Activity.fileRotatedSuccessfully(").substringBefore("\nfun ")
        assertFalse(turned.contains("setLastModified("))
        assertTrue(turned.contains("AzuSafeWrite.restamp(path, stamp) { t -> updateLastModified(path, t) }"))
        val resize = act.substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ")
        assertEquals(2, Regex("newFileTime = sourceTime, stamp = stamp\\)").findAll(resize).count())
        assertTrue(resize.contains("azuDirectWrite(\n                    newPath, sourceTime, stamp,"))
        assertFalse("不再自己在打開之前讀目標的時間", resize.contains("newFile.lastModified()"))
        val rescan = act.substringAfter("fun BaseSimpleActivity.rescanPathsAndUpdateLastModified(").substringBefore("\nfun ")
        assertFalse(rescan.contains("setLastModified("))
        assertTrue(rescan.contains("AzuSafeWrite.restamp(path, stamps[path]) { t -> AzuKeepDates.afterRescan(this, path, t) }"))
        assertFalse(code("dialogs/ResizeMultipleImagesDialog.kt").contains("afterContentChange("))
        // 編輯器：每次存檔自己一份狀態（原本是共用欄位）
        val edit = code("activities/EditActivity.kt")
        assertFalse(edit.contains("azuSavedTime"))
        assertFalse(edit.contains("private var azuTakenOp"))
        assertFalse(edit.contains("private var azuTakenBefore"))
        assertEquals(2, Regex("newFileTime = job\\.newFileTime, stamp = job\\.stamp\\)").findAll(edit).count())
        // azu27 第七輪（Codex 第 16 項）：多帶等授權之前看到的版本和這次登記的拍攝時間（更嚴）
        assertTrue(edit.contains("azuDirectWrite(path, job.newFileTime, job.stamp, staged = encoded, seen = seen, takenOp = job.takenOp)"))
        assertFalse("存回網址不再自己算時間", edit.contains("afterContentChange(azuTargetBefore)"))
        assertTrue(edit.contains("AzuSafeWrite.restamp(path, job.stamp) { t -> AzuKeepDates.afterRescan(this, path, t) }"))
        // 復原成原始照片
        assertFalse(code("azu/AzuOriginals.kt").substringAfter("fun writeBack(").substringBefore("\n    fun ").contains("setLastModified("))
        val pager = code("activities/ViewPagerActivity.kt")
        assertFalse(pager.contains("revertTime"))
        assertFalse(pager.contains("setLastModified("))
        // azu27 第七輪（Codex 第 11、16 項）：復原的流程搬進 AzuOriginals.revert；寫回、直接寫都多帶「要蓋掉的應該是哪一份」（expect），
        // 直接寫那條還要帶等授權之前看到的版本和登記的拍攝時間（更嚴）。時間照舊由 AzuSafeWrite 在寫入鎖裡算（stamp）
        val revertCode = code("azu/AzuOriginals.kt")
        assertTrue(revertCode.contains("io.write(backup, File(path), stamp, expect)"))
        assertTrue(revertCode.contains("{ b, target, stamp, expect -> writeBack(b, target, stamp, expect) }"))
        assertTrue(revertCode.contains("AzuSafeWrite.replace(target, verify = { it.length() == backup.length() }, stamp = stamp, expect = expect)"))
        assertTrue(pager.contains("azuDirectWrite(path, 0L, stamp, staged = backup, keepStage = true, seen = seen, takenOp = takenOp, expect = expect)"))
    }

    @Test
    fun savedMessagesTellTheTruthAboutTheTime() {
        // Codex 第 9 項：存好的提示看 stamp（時間沒改成就說，不說「已儲存」了事）——編輯器、旋轉、縮小、復原都一樣
        val act = code("extensions/Activity.kt")
        assertTrue(act.substringAfter("fun android.content.Context.azuSavedMessage(").substringBefore("\n\n").contains("stamp.time > 0L && !stamp.applied"))
        assertTrue(code("activities/EditActivity.kt").contains("azuSavedMessage(job.stamp)"))
        assertTrue(code("activities/ViewPagerActivity.kt").contains("azuSavedMessage(stamp, R.string.azu_reverted)"))
        assertTrue(act.contains("toast(azuSavedMessage(stamp))"))
        assertFalse("旋轉存好的提示不再寫死「已儲存」", code("activities/ViewPagerActivity.kt").contains("toast(org.fossify.commons.R.string.file_saved)\n                        getCurrentPhotoFragment()"))
    }

    @Test
    fun editorKeepsItsStateWhenASaveIsStopped() {
        // azu27 第五輪（Codex 第 13 項）：存濾鏡的圖之前不再清掉預覽和濾鏡清單（存檔被擋下回到編輯畫面時改動還在、按返回會問）
        val edit = code("activities/EditActivity.kt")
        val filtered = edit.substringAfter("private fun withFilteredImage(").substringBefore("\n    private fun ")
        assertFalse(filtered.contains("freeMemory()"))
        assertFalse(edit.contains("bottomActionsFilterList.adapter = null\n        binding.bottomEditorFilterActions.bottomActionsFilterList.beGone()"))
        assertFalse(edit.contains("binding.defaultImageView.setImageResource(0)"))
        assertTrue(filtered.contains("azuFreeHiddenCrop()"))
        assertTrue(edit.substringAfter("private fun azuFreeHiddenCrop()").substringBefore("\n    }").contains("if (binding.cropImageView.isGone())"))
        // 副本存好才標成「編輯過」（原本按下去就標，被擋下的也標）
        val saveAs = edit.substringAfter("private fun saveFilteredImage(").substringBefore("\n    private fun ")
        assertFalse(saveAs.contains("markEdited"))
        assertFalse(edit.substringAfter("private fun saveBitmap(overwrite: Boolean").substringBefore("\n    private fun ").contains("markEdited"))
        assertTrue(edit.substringAfter("private fun azuAfterBitmapSaved(").substringBefore("\n    private fun ").contains("if (job.markCopy) AzuOriginals.markEdited(this, file.absolutePath)"))
    }
}
