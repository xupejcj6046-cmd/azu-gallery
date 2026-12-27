package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.gallery.azu.AzuDirectRecover.Tell
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * azu27 第七輪（原則 4「救回絕不覆蓋別人的修改」；Codex 第 6、7、9、14、24、25、30 項，Claude 建議 2、小問題 1、3）。
 *
 * 跟 AzuDirectRecoverTest 一樣用真的 AzuSafeWrite.direct 寫、在中途丟 [Killed] 模擬行程被砍掉，再像重開 App 一樣救回；
 * 這裡專門測「證明不了就不放回」和救回之後的收尾，全部是照情境順序跑的行為測試（假的時間、假的打開、假的匯出），不比對原始碼：
 * - 目標檔在那次寫入之後又被別的 App 動過（清空、截短、正在寫、判斷完才改）：不蓋掉，只把寫入前的版本匯出。
 * - 寫入前的版本跟當初記下的對不上：不拿來放回、也不刪，照現況匯出。
 * - 內容放回了、修改時間放不回去：不算完整救回，留紀錄下次再試。
 * - 救援資料夾 1 GB 是硬上限：超過就拒絕，絕不刪還沒救回的。
 * - 大檔一塊一塊處理。
 */
class AzuDirectProofTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L

    private lateinit var journalDir: File

    /** 行程被砍掉（不是一般的錯誤：AzuSafeWrite 不會接住它、不會放回） */
    private class Killed : Error()

    private val original = ByteArray(64) { (it * 3).toByte() }
    private val edited = ByteArray(80) { (it * 7 + 1).toByte() }

    /** 別的 App 寫進去的內容 */
    private val other = ByteArray(30) { 42 }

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

    private fun photo(name: String = "IMG_K.jpg", bytes: ByteArray = original): File = File(tmp.root, name).apply {
        writeBytes(bytes)
        setLastModified(t0)
    }

    /** 寫進 [limit] 個位元組之後行程就被砍掉（[onWrite]：每次寫進來多大一塊） */
    private fun killedAfter(f: File, limit: Long, onWrite: (Int) -> Unit = {}): OutputStream = object : OutputStream() {
        val o = FileOutputStream(f)
        var n = 0L

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            onWrite(len)
            val room = (limit - n).coerceAtLeast(0L).coerceAtMost(len.toLong()).toInt()
            o.write(b, off, room)
            n += room
            if (room < len) {
                o.flush()
                throw Killed()
            }
        }

        override fun close() = o.close()
    }

    /** 寫進 [limit] 個位元組就斷掉（一般的錯誤：AzuSafeWrite 會接住、想辦法放回） */
    private fun breaksAfter(f: File, limit: Int): OutputStream = object : OutputStream() {
        val o = FileOutputStream(f)
        var n = 0

        override fun write(b: Int) {
            if (n++ < limit) o.write(b) else throw IOException("記憶卡被拔掉")
        }

        override fun close() = o.close()
    }

    private fun target(
        f: File,
        open: () -> OutputStream?,
        setTime: (Long) -> Boolean = { AzuSafeWrite.setTimeChecked(f, it) },
        takenOf: () -> String = { AzuDirectJournal.NO_TAKEN },
        editedTakenOf: () -> String? = { null },
    ) = AzuSafeWrite.DirectTarget(
        file = f, uri = null, name = f.name,
        presence = { if (f.exists()) AzuSafeWrite.Presence.HAS else AzuSafeWrite.Presence.NONE },
        open = open, read = { if (f.isFile) f.inputStream() else null },
        timeOf = { f.lastModified() }, setTime = setTime, discard = { f.delete() }, takenOf = takenOf,
        editedTakenOf = editedTakenOf,
    )

    private fun write(t: AzuSafeWrite.DirectTarget, bytes: ByteArray = edited, stamp: AzuSafeWrite.Stamp? = null) =
        AzuSafeWrite.direct(t, stage(), rescue(), stamp = stamp, verify = { true }) { it.write(bytes); true }

    /** 寫到一半被砍掉 */
    private fun writeAndDie(t: AzuSafeWrite.DirectTarget, bytes: ByteArray = edited, keepStage: Boolean = false, staged: File? = null) {
        try {
            AzuSafeWrite.direct(t, stage(), rescue(), staged = staged, keepStage = keepStage, verify = { true }) { it.write(bytes); true }
        } catch (e: Killed) {
            return
        }
        throw AssertionError("應該在寫的中途被砍掉")
    }

    /** 最近一次 [relaunch]：打開目標幾次、要求改成哪些修改時間、要求匯出哪些 */
    private var opens = 0
    private val asked = ArrayList<Long>()
    private val requests = ArrayList<AzuRescueCopy.Request>()

    /** 重開 App：紀錄從資料夾重新讀進來，用新的行程代號救回。每一樣讀寫都可以換成假的 */
    private fun relaunch(
        exportWorks: (AzuRescueCopy.Request) -> Boolean = { true },
        now: Long = System.currentTimeMillis(),
        open: (File) -> OutputStream? = { FileOutputStream(it) },
        timeOf: (File) -> Long = { it.lastModified() },
        setTime: (File, Long) -> Boolean = { f, t -> AzuSafeWrite.setTimeChecked(f, t) },
        sizeOf: (File) -> Long = { -1L },
        exists: (File) -> Boolean? = { null },
        beatOf: ((AzuDirectJournal.Entry) -> Long)? = null,
        onRead: (File) -> Unit = {},
        settle: (List<AzuDirectRecover.Settled>, Map<String, Long>) -> Unit = { _, _ -> },
    ): AzuDirectRecover.Done {
        AzuDirectJournal.resetForTest(journalDir)
        opens = 0
        asked.clear()
        requests.clear()
        val io = AzuDirectRecover.Io(
            read = { e ->
                val f = File(e.target)
                onRead(f)
                f.takeIf { it.isFile }?.inputStream()
            },
            open = { e ->
                opens++
                open(File(e.target))
            },
            discard = { e -> File(e.target).delete() },
            timeOf = { e -> timeOf(File(e.target)) },
            setTime = { e, t ->
                asked.add(t)
                setTime(File(e.target), t)
            },
            export = { request ->
                requests.add(request)
                if (!exportWorks(request)) {
                    null
                } else {
                    exported.mkdirs()
                    var dst = File(exported, request.name)
                    var i = 1
                    while (dst.exists()) dst = File(exported, "${i++}-${request.name}")
                    request.file.copyTo(dst)
                    if (request.time > 0L) dst.setLastModified(request.time)
                    AzuRescueCopy.Result("Pictures/阿梓相簿救回", dst.name)
                }
            },
            exists = { e -> exists(File(e.target)) },
            sizeOf = { e -> sizeOf(File(e.target)) },
            beatOf = beatOf ?: { e: AzuDirectJournal.Entry -> AzuDirectJournal.beatOf(e.op) },
        )
        return AzuDirectRecover.recover(AzuDirectJournal.all(), "next-launch", rescue(), io, now, settle = settle)
    }

    /** 照片沒被放回（沒打開過）、寫入前的版本匯出了 */
    private fun assertLeftAloneAndExported(done: AzuDirectRecover.Done, f: File, nowHolds: ByteArray) {
        assertEquals("絕不打開（打開就清空）", 0, opens)
        assertEquals(0, done.restored + done.restoredNoTime)
        assertArrayEquals("照片現在的內容不動", nowHolds, f.readBytes())
        assertEquals(1, done.exported)
        assertArrayEquals("寫入前的版本在看得到的資料夾", original, File(exported, f.name).readBytes())
        assertEquals("帶寫入前的修改時間", t0, File(exported, f.name).lastModified())
        assertTrue("目標沒動過", done.touched.isEmpty())
        assertTrue(AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty())
    }

    // ---------------------------------------------------------------- Codex 第 6 項：之後被別的 App 動過的不蓋掉

    @Test
    fun emptiedByAnotherAppAfterTheKill_isNotOverwritten() {
        // 原本只看內容：「空的」就當成那次寫到一半留下的，用舊內容蓋回去。別的 App 之後清空它（正要重寫）也會中
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        f.writeBytes(ByteArray(0))
        f.setLastModified(System.currentTimeMillis() + 60_000L) // 比那次寫入的最後心跳晚
        assertLeftAloneAndExported(relaunch(), f, ByteArray(0))
    }

    @Test
    fun cutShortByAnotherAppAfterTheKill_isNotOverwritten() {
        // 內容剛好是「這次要寫的內容的開頭一段」，但修改時間不在那次寫入的期間裡：證明不了是那次留下的
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        f.writeBytes(edited.copyOf(10))
        f.setLastModified(System.currentTimeMillis() + 3_600_000L)
        assertLeftAloneAndExported(relaunch(), f, edited.copyOf(10))
    }

    @Test
    fun fileWithATimeFromBeforeTheWrite_isNotOverwritten() {
        // 修改時間比那次寫入開始還早（別的 App 換了一個舊檔進來）：也不是那次留下的
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        f.writeBytes(ByteArray(0))
        f.setLastModified(t0 - 86_400_000L)
        assertLeftAloneAndExported(relaunch(), f, ByteArray(0))
    }

    @Test
    fun fileStillBeingWrittenBySomeoneElse_isNotOverwritten() {
        // 讀內容之前、之後修改時間不一樣 = 有人正在寫它
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        var calls = 0
        val done = relaunch(timeOf = { file -> file.lastModified() + if (++calls >= 2) 1L else 0L })
        assertLeftAloneAndExported(done, f, edited.copyOf(20))
    }

    @Test
    fun changedBetweenTheCheckAndTheOpen_isNotOverwritten() {
        // Codex 第八節 P0「救援判斷完成後，其他 App 修改目標 → 不覆寫新內容」：
        // 內容、時間都證明過了，真的要打開的那一刻別的 App 寫了新內容
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val seen = f.lastModified()
        var calls = 0
        val done = relaunch(timeOf = { file ->
            // 第 1、2 次：讀內容之前、之後。第 3 次：打開之前再看一次——就在這時候被改了
            if (++calls == 3) {
                file.writeBytes(other)
                file.setLastModified(seen + 5000L)
            }
            file.lastModified()
        })
        assertTrue(calls >= 3)
        assertLeftAloneAndExported(done, f, other)
    }

    @Test
    fun changedWhileTheRestoreWasBeingRecorded_isNotOverwritten() {
        // 「正在放回」記進儲存裝置要花一點時間：記好之後、打開之前還要再看一次
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val seen = f.lastModified()
        var calls = 0
        val done = relaunch(timeOf = { file ->
            if (++calls == 4) {
                file.writeBytes(other)
                file.setLastModified(seen + 5000L)
            }
            file.lastModified()
        })
        assertEquals(4, calls)
        assertLeftAloneAndExported(done, f, other)
    }

    @Test
    fun sizeChangedButTimeLooksTheSame_isNotOverwritten() {
        // 修改時間看起來一樣（檔案系統的時間精度不夠），但大小已經不是剛剛讀到的
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        assertLeftAloneAndExported(relaunch(sizeOf = { 999L }), f, edited.copyOf(20))
    }

    // ---------------------------------------------------------------- azu27 第八輪（Codex 第 10 項）：打開、刪掉之前內容也要一樣

    @Test
    fun swappedForALookalikeJustBeforeTheOpen_isNotOverwritten() {
        // 打開之前最後一眼（修改時間、大小）都跟剛剛一樣，可是內容已經被別的 App 換成另一份——大小一樣、修改時間也設回一樣。
        // 原本只看時間和大小：照樣打開（清空）、放回舊內容，別的 App 剛寫的那一份就沒了
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val lookalike = ByteArray(20) { 99 }
        var calls = 0
        val done = relaunch(
            sizeOf = { it.length() },
            timeOf = { file ->
                val seen = file.lastModified()
                // 第 4 次問時間：「正在放回」記好之後、打開之前的那一眼。看完才被換掉（修改時間設回原樣）
                if (++calls == 4) {
                    file.writeBytes(lookalike)
                    file.setLastModified(seen)
                }
                seen
            },
        )
        assertTrue("真的走到打開之前的那一眼", calls >= 4)
        assertLeftAloneAndExported(done, f, lookalike)
    }

    @Test
    fun stillBeingWrittenDuringTheLastReadBeforeTheOpen_isNotOverwritten() {
        // 打開之前整份再讀一次的那一下，別的 App 正在寫它：讀到的內容還一樣，讀完修改時間卻不一樣了——不打開
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val half = f.readBytes()
        var calls = 0
        val done = relaunch(
            sizeOf = { it.length() },
            timeOf = { file ->
                val seen = file.lastModified()
                // 第 5 次問時間：整份重讀之後的那一眼
                if (++calls == 5) seen + 5000L else seen
            },
        )
        assertTrue("真的走到重讀之後的那一眼", calls >= 5)
        assertLeftAloneAndExported(done, f, half)
    }

    @Test
    fun newFileSwappedForALookalikeJustBeforeTheDiscard_isNotDeleted() {
        // 原本沒有的檔，寫到一半被砍掉：證明得了是那次留下的半份才刪。要刪的前一刻被別的 App 換成大小、時間都一樣的另一份：不刪
        val f = File(tmp.root, "NEW_L.jpg")
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val lookalike = ByteArray(20) { 99 }
        var calls = 0
        val done = relaunch(
            sizeOf = { it.length() },
            timeOf = { file ->
                val seen = file.lastModified()
                // 第 3 次問時間：要刪之前的那一眼。看完才被換掉
                if (++calls == 3) {
                    file.writeBytes(lookalike)
                    file.setLastModified(seen)
                }
                seen
            },
        )
        assertTrue("真的走到要刪之前的那一眼", calls >= 3)
        assertArrayEquals("別的 App 的那一份還在", lookalike, f.readBytes())
        assertTrue("沒刪 = 沒動到", done.touched.isEmpty())
        // 這次要存的內容照樣存一份到看得到的資料夾
        assertEquals(1, done.edited)
        assertArrayEquals(edited, File(exported, "NEW_L-編輯後.jpg").readBytes())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun withoutAHeartbeatOrAReadableTime_nothingIsPutBackAutomatically() {
        // 紀錄檔的時間讀不到（不知道那次寫到什麼時候）：證明不了
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        assertLeftAloneAndExported(relaunch(beatOf = { 0L }), f, edited.copyOf(20))
        // 目標的修改時間讀不到（別的 App 給的網址常常這樣）：也只匯出、不自動放回
        val g = photo("IMG_U.jpg")
        writeAndDie(target(g, open = { killedAfter(g, 20) }))
        val done = relaunch(timeOf = { 0L })
        assertEquals(0, opens)
        assertEquals(1, done.exported)
        assertArrayEquals(edited.copyOf(20), g.readBytes())
        assertArrayEquals(original, File(exported, g.name).readBytes())
    }

    @Test
    fun writeWindow_boundaries() {
        val start = 1_000_000_000L
        val beat = start + 10_000L
        val slack = AzuDirectRecover.TIME_SLACK_MS
        assertTrue(AzuDirectRecover.inWriteWindow(start, start, beat))
        assertTrue(AzuDirectRecover.inWriteWindow(start - slack, start, beat))
        assertFalse(AzuDirectRecover.inWriteWindow(start - slack - 1, start, beat))
        assertTrue(AzuDirectRecover.inWriteWindow(beat + AzuDirectJournal.BEAT_MS + slack, start, beat))
        assertFalse(AzuDirectRecover.inWriteWindow(beat + AzuDirectJournal.BEAT_MS + slack + 1, start, beat))
        assertFalse("讀不到目標的時間", AzuDirectRecover.inWriteWindow(0L, start, beat))
        assertFalse("讀不到最後心跳", AzuDirectRecover.inWriteWindow(start, start, 0L))
        assertTrue(AzuDirectRecover.sameAsWritten(start + slack, start))
        assertTrue(AzuDirectRecover.sameAsWritten(start - slack, start))
        assertFalse(AzuDirectRecover.sameAsWritten(start + slack + 1, start))
        assertFalse(AzuDirectRecover.sameAsWritten(0L, start))
        assertFalse(AzuDirectRecover.sameAsWritten(start, 0L))
    }

    @Test
    fun heartbeat_touchesTheRecordWhileWriting_andNeverBringsBackARemovedOne() {
        val e = AzuDirectJournal.Entry(
            "op-beat", "/storage/emulated/0/DCIM/a.jpg", false, "a.jpg", "/data/files/azu_rescue/before-x.jpg", 10L, "ab", t0,
            "/data/cache/azu_direct/direct-1.jpg", false, 12L, "cd", t0 + 1000L, "token", 5L,
        )
        assertTrue(AzuDirectJournal.put(e))
        AzuDirectJournal.beat("op-beat", 5_000_000L)
        assertEquals(5_000_000L, AzuDirectJournal.beatOf("op-beat"))
        // 寫的期間（比一個間隔久）會自己碰：紀錄檔的時間 = 這個行程最後還活著在寫的時間
        val r = AzuDirectJournal.beating("op-beat") {
            Thread.sleep(AzuDirectJournal.BEAT_MS * 2 + 400L)
            "做完了"
        }
        assertEquals("做完了", r)
        val last = AzuDirectJournal.beatOf("op-beat")
        assertTrue(last > 5_000_000L)
        // 做完就停
        Thread.sleep(AzuDirectJournal.BEAT_MS + 300L)
        assertEquals(last, AzuDirectJournal.beatOf("op-beat"))
        // 丟例外：原樣丟出來，心跳也會停
        var thrown = false
        try {
            AzuDirectJournal.beating<Unit>("op-beat") { throw IOException("寫壞了") }
        } catch (expected: IOException) {
            thrown = true
        }
        assertTrue(thrown)
        // 紀錄拿掉之後不會被碰出一個空檔來
        AzuDirectJournal.remove("op-beat")
        AzuDirectJournal.beat("op-beat")
        assertEquals(0L, AzuDirectJournal.beatOf("op-beat"))
        assertTrue(journalDir.listFiles()!!.isEmpty())
    }

    // ---------------------------------------------------------------- Claude 小問題 1：放回到一半又被砍掉

    @Test
    fun restoreKilledHalfway_theNextLaunchRecognisesItAndFinishes() {
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        // 第一次重開：放回寫了 10 個位元組又被砍掉
        try {
            relaunch(open = { killedAfter(it, 10) })
            fail("應該在放回的中途被砍掉")
        } catch (e: Killed) {
        }
        assertArrayEquals("照片停在寫入前版本的開頭一段", original.copyOf(10), f.readBytes())
        AzuDirectJournal.resetForTest(journalDir)
        assertEquals("紀錄記著「正在放回」", AzuDirectJournal.RESTORING, AzuDirectJournal.all().single().phase)
        // 第二次重開：認得出那是放回到一半（原本只認「空的」或「新內容的開頭」，這種只會匯出、照片留著半張）
        val done = relaunch()
        assertEquals(1, done.restored)
        assertArrayEquals(original, f.readBytes())
        assertEquals(t0, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty() && stage().listFiles().isNullOrEmpty())
        assertFalse(exported.exists())
    }

    @Test
    fun startOfTheOldVersion_whileNothingWasBeingRestored_isNotTreatedAsOurs() {
        // 同樣是「寫入前版本的開頭一段」，但紀錄還在「正在寫」（沒有放回過）：那不是我們寫的
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        f.writeBytes(original.copyOf(10))
        assertLeftAloneAndExported(relaunch(), f, original.copyOf(10))
    }

    // ---------------------------------------------------------------- Codex 第 7 項：寫入前的版本對不上

    @Test
    fun beforeCopyThatNoLongerMatchesTheRecord_isNeverPutBackAndNeverDeleted() {
        // Codex 第八節 P0「救援版本長度或雜湊不符 → 保留救援檔及紀錄」（原本直接刪掉救援檔和紀錄，唯一的備份就沒了）
        for ((label, damaged) in listOf("長度不對" to original.copyOf(40), "長度一樣、內容不對" to original.copyOf().also { it[5] = 99 })) {
            val f = photo("IMG_$label.jpg")
            writeAndDie(target(f, open = { killedAfter(f, 20) }))
            val before = rescue().listFiles()!!.single { it.name.startsWith("before-") }
            before.writeBytes(damaged)
            // 匯不出去：照片不動（絕不拿對不上的版本放回）、救援檔和紀錄都留著
            val first = relaunch(exportWorks = { false })
            assertEquals(label, 0, opens)
            assertEquals(0, first.restored + first.exported + first.damaged)
            assertEquals(1, first.waiting)
            assertArrayEquals(edited.copyOf(20), f.readBytes())
            assertArrayEquals("救援檔還在、沒被動", damaged, before.readBytes())
            assertEquals(1, AzuDirectJournal.all().size)
            assertEquals(listOf(AzuDirectRecover.Tell.WAITING), AzuDirectRecover.tell(first).map { it.tell })
            // 匯得出去：照現況匯出、檔名標明；確認過才收掉 App 裡這份。照片還是不動
            val second = relaunch()
            assertEquals(0, opens)
            assertEquals(1, second.damaged)
            assertEquals(0, second.restored + second.exported)
            val name = f.name.removeSuffix(".jpg")
            assertArrayEquals(damaged, File(exported, "$name-可能不完整.jpg").readBytes())
            assertArrayEquals("這次編輯的結果也存了一份", edited, File(exported, "$name-編輯後.jpg").readBytes())
            assertArrayEquals(edited.copyOf(20), f.readBytes())
            assertFalse(before.exists())
            assertTrue(AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty())
            assertTrue(AzuDirectRecover.tell(second).map { it.tell }.containsAll(listOf(AzuDirectRecover.Tell.DAMAGED, AzuDirectRecover.Tell.EDITED)))
        }
    }

    @Test
    fun beforeCopyThatIsGone_isReportedByName_andTheEditIsStillSaved() {
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        rescue().listFiles()!!.single { it.name.startsWith("before-") }.delete()
        val done = relaunch()
        assertEquals(0, opens)
        assertEquals(listOf("IMG_K.jpg"), done.lost)
        assertEquals(0, done.restored + done.exported)
        assertEquals(1, done.edited)
        assertArrayEquals(edited, File(exported, "IMG_K-編輯後.jpg").readBytes())
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertTrue(AzuDirectRecover.tell(done).any { it.tell == AzuDirectRecover.Tell.LOST && it.count == 1 })
    }

    // ---------------------------------------------------------------- Codex 第 9 項：修改時間放不回去不算完整救回

    @Test
    fun contentPutBackButTheTimeCannotBe_isNotAFullRestore_andIsRetried() {
        // Codex 第八節 P0「寫入失敗放回內容，但修改時間設定失敗 → 不宣告完整救回」（開 App 救回的那一條）
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val done = relaunch(setTime = { _, _ -> false })
        assertArrayEquals(original, f.readBytes())
        assertEquals("不算完整救回", 0, done.restored)
        assertEquals(1, done.restoredNoTime)
        assertEquals(1, done.timePending)
        assertEquals(mapOf(AzuDirectRecover.Tell.RESTORED_NO_TIME to 1), AzuDirectRecover.tell(done).associate { it.tell to it.count })
        // 留一筆只管修改時間的紀錄（寫入前版本、暫存檔都收掉了）
        val left = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_BEFORE, left.phase)
        assertEquals(t0, left.wantTime)
        assertEquals(64L, left.wantSize)
        assertEquals("", left.before)
        assertEquals(1, left.tries)
        assertTrue(rescue().listFiles().isNullOrEmpty() && stage().listFiles().isNullOrEmpty())
        // 下次開 App：改得上去了，補上；動過的目標要回報（媒體庫要跟著對）
        val next = relaunch()
        assertEquals(1, next.timeFixed)
        assertEquals(t0, f.lastModified())
        assertEquals(listOf(t0), asked)
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertEquals(listOf(f.absolutePath), next.touched.map { it.target })
        assertEquals(t0, next.times[next.touched.single().op])
        assertTrue("補上了就不用再說", AzuDirectRecover.tell(next).isEmpty())
    }

    @Test
    fun inProcess_contentPutBackButTheTimeCannotBe_isReportedAndRecorded() {
        // 同一件事，App 還開著、寫壞了當場放回的那一條：內容放回了、修改時間放不回去，要照實回報並留紀錄
        val f = photo()
        var n = 0
        val r = write(target(f, open = { if (n++ == 0) breaksAfter(f, 2) else FileOutputStream(f) }, setTime = { false }))
        assertEquals(AzuSafeWrite.Direct.FAILED, r.direct)
        assertTrue(r.putBack)
        assertFalse("修改時間沒放回去要照實說（原本不看結果）", r.timeKept)
        assertArrayEquals(original, f.readBytes())
        val left = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_BEFORE, left.phase)
        assertEquals(t0, left.wantTime)
        assertEquals(64L, left.wantSize)
        assertTrue(rescue().listFiles().isNullOrEmpty() && stage().listFiles().isNullOrEmpty())
        // 下一次寫這張之前先補回寫入前的時間；補上了，這次就是「寫入前 + 1 秒」
        val s = AzuSafeWrite.Stamp()
        val r2 = write(target(f, open = { FileOutputStream(f) }), stamp = s)
        assertTrue(r2.ok && r2.timeKept)
        assertEquals(t0 + 1000L, s.time)
        assertEquals(t0 + 1000L, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun inProcess_repeatedFailures_keepWaitingForTheEarliestOriginalTime() {
        val f = photo()
        var clock = t0 // 檔案「現在」的修改時間（假的：每打開寫一次就往後跳）
        var n = 0
        fun failing() = write(
            AzuSafeWrite.DirectTarget(
                file = f, uri = null, name = f.name,
                presence = { AzuSafeWrite.Presence.HAS },
                open = {
                    clock += 100_000L
                    if (n++ % 2 == 0) breaksAfter(f, 2) else FileOutputStream(f)
                },
                read = { f.inputStream() }, timeOf = { clock }, setTime = { false },
            )
        )
        val r1 = failing()
        assertTrue(r1.putBack && !r1.timeKept)
        val first = AzuDirectJournal.all().single()
        assertEquals(t0, first.wantTime)
        assertEquals(t0 + 200_000L, first.wroteTime)
        // 再失敗一次：還是等最早那個原本的時間，不會變成「等上次失敗當下的時間」；紀錄只有一筆
        val r2 = failing()
        assertTrue(r2.putBack && !r2.timeKept)
        val second = AzuDirectJournal.all().single()
        assertEquals(first.op, second.op)
        assertEquals(t0, second.wantTime)
        assertEquals(t0 + 400_000L, second.wroteTime)
        assertArrayEquals(original, f.readBytes())
    }

    @Test
    fun finishedWriteWhoseTimeCannotBeSet_keepsARecord_andTellsOnce() {
        val f = photo()
        // 寫完、比對過，改修改時間的那一刻被砍掉；重開之後修改時間還是改不上去
        writeAndDie(target(f, open = { FileOutputStream(f) }, setTime = { throw Killed() }))
        val done = relaunch(setTime = { _, _ -> false })
        assertEquals(1, done.finished)
        assertEquals(1, done.timePending)
        assertEquals(mapOf(AzuDirectRecover.Tell.TIME to 1), AzuDirectRecover.tell(done).associate { it.tell to it.count })
        val left = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, left.phase)
        assertEquals(t0 + 1000L, left.wantTime)
        assertArrayEquals(edited, f.readBytes())
        // 再開一次還是不行：留著、次數加一，但不再每次開 App 都說
        val again = relaunch(setTime = { _, _ -> false })
        assertEquals(1, again.timePending)
        assertEquals(0, again.timeToTell)
        assertTrue(AzuDirectRecover.tell(again).isEmpty())
        assertEquals(2, AzuDirectJournal.all().single().tries)
        // 改得上去了
        val fixed = relaunch()
        assertEquals(1, fixed.timeFixed)
        assertEquals(t0 + 1000L, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    /** 一筆「只差修改時間」的紀錄（別的行程留下的） */
    private fun timeRecord(
        op: String,
        f: File,
        want: Long,
        wrote: Long,
        size: Long,
        phase: String = AzuDirectJournal.TIME_NEW,
        at: Long = System.currentTimeMillis(),
        // azu27 第八輪（Codex 第 15 項）：這種紀錄現在都記著內容雜湊。預設 = 檔案現在的內容（內容確認之後沒人動過）；
        // 原本這個輔助函式不記（空字串）——現在空的會被當成證明不了而作廢，所以既有案例要照正式程式的樣子帶著雜湊
        sha: String = if (f.isFile) AzuSafeWrite.sha256(f) else "",
        tries: Int = 0,
    ) {
        val e = if (phase == AzuDirectJournal.TIME_NEW) {
            AzuDirectJournal.Entry(op, f.absolutePath, false, f.name, "", 0L, "", 0L, "", false, size, sha, want, "old-process", at, phase = phase, wroteTime = wrote, tries = tries)
        } else {
            AzuDirectJournal.Entry(op, f.absolutePath, false, f.name, "", size, sha, want, "", false, 0L, "", 0L, "old-process", at, phase = phase, wroteTime = wrote, tries = tries)
        }
        assertTrue(AzuDirectJournal.put(e))
    }

    @Test
    fun timeOnlyRecord_isOnlyAppliedToTheSameUntouchedFile() {
        val wrote = t0 + 86_400_000L
        // a：內容確認之後沒人動過 → 補上
        val a = photo("A.jpg").apply { setLastModified(wrote) }
        timeRecord("op-a", a, t0 + 1000L, wrote, a.length())
        // b：之後被別人動過（修改時間不是我們寫完的那個）→ 作廢、不碰
        val b = photo("B.jpg").apply { setLastModified(wrote + 600_000L) }
        timeRecord("op-b", b, t0 + 1000L, wrote, b.length())
        // c：修改時間一樣、大小不一樣 → 也是被動過
        val c = photo("C.jpg").apply { setLastModified(wrote) }
        timeRecord("op-c", c, t0 + 1000L, wrote, c.length() + 5L)
        // d：檔案不在了 → 作廢
        timeRecord("op-d", File(tmp.root, "D.jpg"), t0 + 1000L, wrote, 64L)
        // e：已經是對的時間 → 不用改
        val e = photo("E.jpg").apply { setLastModified(t0 + 1000L) }
        timeRecord("op-e", e, t0 + 1000L, wrote, e.length())
        // g：放回寫入前版本留下的（要放回寫入前的時間）→ 補上
        val g = photo("G.jpg").apply { setLastModified(wrote) }
        timeRecord("op-g", g, t0, wrote, g.length(), phase = AzuDirectJournal.TIME_BEFORE)

        val done = relaunch(sizeOf = { if (it.isFile) it.length() else -1L }, exists = { it.isFile })
        assertEquals(2, done.timeFixed)
        assertEquals(0, done.timePending)
        assertEquals(t0 + 1000L, a.lastModified())
        assertEquals(t0, g.lastModified())
        assertEquals("被動過的不改", wrote + 600_000L, b.lastModified())
        assertEquals(wrote, c.lastModified())
        assertEquals("只有 a、g 被要求改時間", listOf(t0, t0 + 1000L), asked.sorted())
        assertEquals(setOf(a.absolutePath, g.absolutePath), done.touched.map { it.target }.toSet())
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertEquals(0, opens)
    }

    @Test
    fun timeOnlyRecord_waitsWhileTheFileCannotBeReached_butNotForever() {
        val wrote = t0 + 86_400_000L
        val now = System.currentTimeMillis()
        val f = photo("SD.jpg").apply { setLastModified(wrote) }
        timeRecord("op-sd", f, t0 + 1000L, wrote, f.length(), at = now)
        // 讀不到時間（記憶卡沒插）：留著，什麼都不碰
        var done = relaunch(now = now + 1000L, timeOf = { 0L })
        assertEquals(1, done.timePending)
        assertEquals(0, done.timeToTell)
        assertTrue(asked.isEmpty())
        assertEquals(1, AzuDirectJournal.all().size)
        // 讀得到、還是改不上去：留著
        done = relaunch(now = now + 2000L, setTime = { _, _ -> false })
        assertEquals(1, done.timePending)
        assertEquals(1, AzuDirectJournal.all().single().tries)
        // 超過期限還是不行：不再留
        done = relaunch(now = now + AzuDirectRecover.TIME_ONLY_KEEP_MS + 5000L, setTime = { _, _ -> false })
        assertEquals(0, done.timePending)
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertEquals("從頭到尾沒亂改", wrote, f.lastModified())
    }

    // ---------------------------------------------------------------- azu27 第八輪（Codex 第 15 項）：補修改時間之前內容也要是那一份

    @Test
    fun timeOnlyRecord_sameSizeAndTimeButOtherContent_isNotApplied() {
        // 修改時間、大小都跟記下的對得上，可是內容已經是別的 App 寫的另一份（修改時間本來就容許差 3 秒，同樣大小不難撞上）。
        // 原本只看時間和大小：把舊的修改時間補到這一份新的內容上
        val wrote = t0 + 86_400_000L
        val f = photo("X.jpg").apply { setLastModified(wrote) }
        timeRecord("op-x", f, t0 + 1000L, wrote, f.length())
        f.writeBytes(ByteArray(original.size) { 7 })
        f.setLastModified(wrote + 2000L)
        val done = relaunch(sizeOf = { it.length() }, exists = { it.isFile })
        assertEquals(0, done.timeFixed)
        assertTrue("不能拿舊的時間去改別人寫的內容", asked.isEmpty())
        assertEquals(wrote + 2000L, f.lastModified())
        assertTrue("作廢：以後也不會再補", AzuDirectJournal.all().isEmpty())
        assertTrue(done.touched.isEmpty())
    }

    // azu27 第十一輪（Codex 抽查 B (ii)）：資料夾回報的大小不準（有些 Android 8.0 的記憶卡回報舊的大小）不能讓紀錄提前作廢

    @Test
    fun timeOnlyRecord_isStillApplied_whenTheFolderReportsAStaleSize_butTheContentIsTheSame() {
        val wrote = t0 + 86_400_000L
        val f = photo("STALE.jpg").apply { setLastModified(wrote) }
        timeRecord("op-stale", f, t0 + 1000L, wrote, f.length())
        // 內容、修改時間都跟記下的一樣，只有資料夾回報的大小是舊的。原本先比這個大小：對不上就作廢
        val done = relaunch(sizeOf = { it.length() - 1L }, exists = { it.isFile })
        assertEquals(1, done.timeFixed)
        assertEquals(listOf(t0 + 1000L), asked)
        assertEquals(t0 + 1000L, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun timeOnlyRecord_theSizeReadWithTheContentMustMatch_evenWhenTheFolderAgreesWithTheRecord() {
        // 反過來：資料夾回報的大小剛好跟記的一樣，整份讀到的卻不是那個大小（紀錄的兩個值不是同一份的）：證明不了，作廢
        val wrote = t0 + 86_400_000L
        val f = photo("MIX.jpg").apply { setLastModified(wrote) }
        timeRecord("op-mix", f, t0 + 1000L, wrote, f.length() + 5L)
        val done = relaunch(sizeOf = { it.length() + 5L }, exists = { it.isFile })
        assertEquals(0, done.timeFixed + done.timePending)
        assertTrue(asked.isEmpty())
        assertEquals(wrote, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun timeOnlyRecord_withoutAContentHash_isDroppedUntouched() {
        // 沒記內容雜湊的紀錄（上一版留下的）：證明不了檔案還是那一份，作廢、不碰
        val wrote = t0 + 86_400_000L
        val f = photo("OLD.jpg").apply { setLastModified(wrote) }
        timeRecord("op-old", f, t0 + 1000L, wrote, f.length(), sha = "")
        val done = relaunch(sizeOf = { it.length() }, exists = { it.isFile })
        assertEquals(0, done.timeFixed + done.timePending)
        assertTrue(asked.isEmpty())
        assertEquals(wrote, f.lastModified())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun timeOnlyRecord_contentCannotBeReadNow_waits_andChangedWhileReading_isDropped() {
        val wrote = t0 + 86_400_000L
        val now = System.currentTimeMillis()
        val f = photo("R.jpg").apply { setLastModified(wrote) }
        timeRecord("op-r", f, t0 + 1000L, wrote, f.length(), at = now)
        // 時間讀得到、內容現在讀不到：留著下次再看，什麼都不碰
        var done = relaunch(now = now + 1000L, onRead = { throw IOException("現在讀不到") })
        assertEquals(1, done.timePending)
        assertTrue(asked.isEmpty())
        assertEquals(1, AzuDirectJournal.all().size)
        // 讀的時候有人正在動它（讀完修改時間不一樣了）：作廢
        done = relaunch(now = now + 2000L, onRead = { it.setLastModified(wrote + 1000L) })
        assertEquals(0, done.timeFixed + done.timePending)
        assertTrue(asked.isEmpty())
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun timeOnlyRecord_isReadOnlyAFewTimesAtStartup() {
        // 核對內容要整份讀一次；改不上去的位置（記憶卡）每次開 App 都整份讀會拖慢啟動：試滿次數就不再讀、不再試，紀錄留到過期
        val wrote = t0 + 86_400_000L
        val now = System.currentTimeMillis()
        val f = photo("SD2.jpg").apply { setLastModified(wrote) }
        timeRecord("op-sd2", f, t0 + 1000L, wrote, f.length(), at = now, tries = AzuDirectRecover.TIME_ONLY_START_TRIES - 1)
        var reads = 0
        // 還沒滿：讀一次、試一次（改不上去，次數加一）
        var done = relaunch(now = now + 1000L, setTime = { _, _ -> false }, onRead = { reads++ })
        assertEquals(1, reads)
        assertEquals(1, asked.size)
        assertEquals(1, done.timePending)
        assertEquals(AzuDirectRecover.TIME_ONLY_START_TRIES, AzuDirectJournal.all().single().tries)
        // 滿了：開 App 時不讀、不試，紀錄還在（下次寫這一張之前還會再試，見 AzuWriteTimeTest）
        reads = 0
        done = relaunch(now = now + 2000L, onRead = { reads++ })
        assertEquals(0, reads)
        assertTrue(asked.isEmpty())
        assertEquals(1, done.timePending)
        assertEquals(wrote, f.lastModified())
        assertEquals(1, AzuDirectJournal.all().size)
        // 過期就收掉
        relaunch(now = now + AzuDirectRecover.TIME_ONLY_KEEP_MS + 5000L, onRead = { reads++ })
        assertEquals(0, reads)
        assertTrue(AzuDirectJournal.all().isEmpty())
        assertTrue("試的次數有上限，而且不會一次都不試", AzuDirectRecover.TIME_ONLY_START_TRIES in 2..10)
    }

    // ---------------------------------------------------------------- Claude 小問題 3：這次編輯的結果

    @Test
    fun revertLeftAlone_theOriginalBackupIsNeitherExportedNorDeleted() {
        // 復原原圖寫到一半被砍掉、之後照片又被別的 App 改過：寫入前的版本匯出；「這次要寫的內容」是原圖備份本身，不匯出、不刪
        val f = photo()
        val backup = File(tmp.root, "originals/backup.jpg").apply {
            parentFile!!.mkdirs()
            writeBytes(edited)
        }
        writeAndDie(target(f, open = { killedAfter(f, 20) }), keepStage = true, staged = backup)
        f.writeBytes(other)
        val done = relaunch()
        assertEquals(1, done.exported)
        assertEquals(0, done.edited)
        assertArrayEquals(edited, backup.readBytes())
        assertEquals(listOf(f.name), requests.map { it.name })
        assertArrayEquals(other, f.readBytes())
    }

    @Test
    fun newFileKilledHalfway_whatWasBeingSavedIsNotLost() {
        // 另存成新檔寫到一半被砍掉：半份刪掉（原本就會），但那次要存的完整內容還在暫存區——存一份到看得到的資料夾（原本直接清掉）
        val f = File(tmp.root, "NEW_K.jpg")
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val done = relaunch()
        assertFalse(f.exists())
        assertEquals(1, done.edited)
        assertArrayEquals(edited, File(exported, "NEW_K-編輯後.jpg").readBytes())
        assertTrue(AzuDirectJournal.all().isEmpty() && stage().listFiles().isNullOrEmpty())
    }

    // ---------------------------------------------------------------- Codex 第 14 項：寫入前媒體庫的拍攝時間

    @Test
    fun editedResultSavedBesideTheRescue_carriesThePhotosTakenTime_andSaysSoWhenItIsNotKept() {
        // azu27 第七輪實機後補的：寫壞又放不回去的當下另存的「-編輯後」那一份，原本不帶寫入前的拍攝時間
        // （平板 Android 9：系統照 EXIF 重算，差 8 小時）。兩份都要帶；哪一份沒保住都要照實回報，而且算得出是幾張
        val code = AzuDirectJournal.takenCode(AzuTakenKeep.Taken.Value(t0 - 5000L))
        val got = ArrayList<AzuRescueCopy.Request>()
        var lost: (AzuRescueCopy.Request) -> Boolean = { false }
        var timeLost: (AzuRescueCopy.Request) -> Boolean = { false }
        AzuSafeWrite.exporter = { request ->
            got.add(request)
            exported.mkdirs()
            val dst = File(exported, request.name)
            request.file.copyTo(dst)
            AzuRescueCopy.Result("Pictures/阿梓相簿救回", dst.name, timeKept = !timeLost(request), takenKept = !lost(request))
        }
        // 每個情境用另一張照片（寫壞過的那一張，這次 App 開著的期間不會再直接寫）
        fun breakIt(name: String): AzuSafeWrite.DirectResult {
            got.clear()
            val f = photo(name)
            var n = 0
            val r = write(target(f, open = { if (n++ == 0) breaksAfter(f, 2) else null }, takenOf = { code }))
            assertEquals(AzuSafeWrite.Direct.RESCUED, r.direct)
            assertTrue(r.editedExported)
            assertEquals(listOf(name, AzuRescueCopy.editedName(name)), got.map { it.name })
            assertEquals("寫入前那份", code, got[0].taken)
            assertEquals("編輯後那份也帶著", code, got[1].taken)
            return r
        }
        // 兩份都保住
        var r = breakIt("IMG_T1.jpg")
        assertTrue(r.exportTakenKept)
        assertEquals(0, r.exportTakenDiffers)
        assertTrue(r.exportTimeKept)
        assertEquals(0, r.exportTimeLost)
        // 只有編輯後那份沒保住（Android 11 以上 App 不能寫，只能比對）：照實回報 1 張
        lost = { it.name.contains("編輯後") }
        r = breakIt("IMG_T2.jpg")
        assertFalse(r.exportTakenKept)
        assertEquals(1, r.exportTakenDiffers)
        // 兩份都沒保住：2 張
        lost = { true }
        r = breakIt("IMG_T3.jpg")
        assertFalse(r.exportTakenKept)
        assertEquals(2, r.exportTakenDiffers)
        assertTrue("拍攝時間的事不算到修改時間頭上", r.exportTimeKept)
        // 修改時間也一樣：編輯後那份的時間沒設上去（例如那一份是經系統文件介面建的），原本不會說
        lost = { false }
        timeLost = { it.name.contains("編輯後") }
        r = breakIt("IMG_T4.jpg")
        assertTrue(r.exportTakenKept)
        assertFalse(r.exportTimeKept)
        assertEquals(1, r.exportTimeLost)
        timeLost = { true }
        r = breakIt("IMG_T5.jpg")
        assertEquals(2, r.exportTimeLost)
        // 提示的張數照實際份數（原本寫死 1）
        val msg = listOf(
            File("src/main/kotlin/org/fossify/gallery/extensions/Activity.kt"),
            File("app/src/main/kotlin/org/fossify/gallery/extensions/Activity.kt"),
        ).first { it.isFile }.readText()
        assertTrue(msg.contains("getString(R.string.azu_direct_export_time_lost, r.exportTimeLost.coerceAtLeast(1))"))
        assertTrue(msg.contains("getString(R.string.azu_direct_export_taken_differs, r.exportTakenDiffers.coerceAtLeast(1))"))
    }

    @Test
    fun takenTimeBeforeTheWrite_isRecorded_andTravelsWithTheExport() {
        val f = photo()
        val code = AzuDirectJournal.takenCode(AzuTakenKeep.Taken.Value(t0 - 5000L))
        var seen: AzuDirectJournal.Entry? = null
        var n = 0
        val got = ArrayList<AzuRescueCopy.Request>()
        AzuSafeWrite.exporter = { request ->
            got.add(request)
            null
        }
        val r = write(
            target(
                f,
                open = {
                    if (n++ == 0) {
                        seen = AzuDirectJournal.all().single()
                        breaksAfter(f, 2)
                    } else {
                        null
                    }
                },
                takenOf = { code },
            )
        )
        assertEquals(AzuSafeWrite.Direct.RESCUED, r.direct)
        assertEquals("打開之前就記進紀錄", code, seen!!.taken)
        assertEquals(AzuTakenKeep.Taken.Value(t0 - 5000L), AzuDirectJournal.takenOf(seen!!.taken))
        // 匯出寫入前版本的時候帶著：原本的修改時間、寫入前的拍攝時間（匯出那一層拿來保住／核對）
        assertEquals(listOf(f.name), got.map { it.name })
        assertEquals(t0, got[0].time)
        assertEquals(code, got[0].taken)
        // 重開 App 再匯出也帶著。
        // azu27 第七輪實機後換成更嚴的：原本斷言「編輯結果是新內容，不帶」（NO_TAKEN）。平板 Android 9 實測，不帶的那一份
        // 由系統照 EXIF 重算，跟原本媒體庫的拍攝時間差了 8 小時（寫入前那份有保住）。編輯結果是同一張照片，也要帶著
        relaunch(open = { null })
        assertEquals(code, requests.single { it.name == f.name }.taken)
        assertEquals(code, requests.single { it.name.contains("編輯後") }.taken)
        assertEquals(t0 + 1000L, requests.single { it.name.contains("編輯後") }.time)
        // 原本沒有的新檔不查；查的時候出錯當成沒記，照樣寫
        val fresh = File(tmp.root, "NEW.jpg")
        var queried = false
        assertTrue(write(target(fresh, open = { FileOutputStream(fresh) }, takenOf = { queried = true; code })).ok)
        assertFalse(queried)
        val g = photo("G.jpg")
        var seenG: AzuDirectJournal.Entry? = null
        val rg = write(
            target(
                g,
                open = {
                    seenG = AzuDirectJournal.all().single { it.target == g.absolutePath }
                    FileOutputStream(g)
                },
                takenOf = { throw IllegalStateException("媒體庫查不到") },
            )
        )
        assertTrue(rg.ok)
        assertEquals(AzuDirectJournal.NO_TAKEN, seenG!!.taken)
    }

    @Test
    fun recordFormat_readsOldRecords_andRoundTripsTheNewFields() {
        // 第六輪（azu26 之前的測試版）留下的紀錄只有 15 行：照樣讀得進來，當成「正在寫」
        val old = listOf(
            "op-old", "/storage/emulated/0/DCIM/a.jpg", "false", "a.jpg", "/data/files/azu_rescue/before-x.jpg", "10", "ab", t0.toString(),
            "/data/cache/azu_direct/direct-1.jpg", "false", "12", "cd", (t0 + 1000L).toString(), "token", "5",
        ).joinToString("\n")
        File(journalDir, "op-old.rec").writeText(old)
        AzuDirectJournal.resetForTest(journalDir)
        val e = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.WRITING, e.phase)
        assertEquals(AzuDirectJournal.NO_TAKEN, e.taken)
        assertEquals(0, e.tries)
        assertEquals(0L, e.wroteTime)
        assertFalse(e.timeOnly)
        // 新欄位原樣讀回來
        val full = e.copy(op = "op-new", phase = AzuDirectJournal.RESTORING, wroteTime = 123L, taken = "v:1684030830000", tries = 3)
        assertEquals(full, AzuDirectJournal.Entry.decode(full.encode()))
        assertTrue(AzuDirectJournal.put(full))
        AzuDirectJournal.resetForTest(journalDir)
        assertEquals(full, AzuDirectJournal.get("op-new"))
        // 看不懂的階段、正在寫卻沒有暫存檔：不認（不會拿去放回）
        assertNull(AzuDirectJournal.Entry.decode(full.copy(phase = "X").encode()))
        assertNull(AzuDirectJournal.Entry.decode(full.copy(phase = AzuDirectJournal.WRITING, stage = "").encode()))
        // 只差修改時間的紀錄不用暫存檔、也不佔著救援檔
        val timeOnly = full.copy(op = "op-time", phase = AzuDirectJournal.TIME_NEW, before = "", stage = "")
        assertEquals(timeOnly, AzuDirectJournal.Entry.decode(timeOnly.encode()))
        assertTrue(AzuDirectJournal.uses(File("/data/files/azu_rescue/before-x.jpg")))
        AzuDirectJournal.remove("op-old")
        AzuDirectJournal.remove("op-new")
        assertTrue(AzuDirectJournal.put(full.copy(op = "op-t2", phase = AzuDirectJournal.TIME_BEFORE)))
        assertFalse("只差修改時間的紀錄不佔著檔", AzuDirectJournal.uses(File("/data/files/azu_rescue/before-x.jpg")))
        assertEquals(listOf("op-t2"), AzuDirectJournal.timeOnly("/storage/emulated/0/DCIM/a.jpg").map { it.op })
        // 拍攝時間的狀態
        for (t in listOf(AzuTakenKeep.Taken.Value(5L), AzuTakenKeep.Taken.Null, AzuTakenKeep.Taken.Zero, AzuTakenKeep.Taken.Absent, AzuTakenKeep.Taken.Failed)) {
            assertEquals(t, AzuDirectJournal.takenOf(AzuDirectJournal.takenCode(t)))
        }
        assertNull(AzuDirectJournal.takenOf(AzuDirectJournal.NO_TAKEN))
        assertNull(AzuDirectJournal.takenOf("v:0"))
        assertNull(AzuDirectJournal.takenOf("v:abc"))
    }

    // ---------------------------------------------------------------- Codex 第 30 項：要告訴使用者的事

    @Test
    fun tell_listsEverythingTheUserNeedsToKnow() {
        val done = AzuDirectRecover.Done(
            finished = 2, restored = 1, exported = 2, waiting = 3, damaged = 1, lost = listOf("a.jpg", "b.jpg"), edited = 2,
            restoredNoTime = 1, timeToTell = 3, exportTimeLost = 1, exportTakenDiffers = 2,
        )
        assertEquals(
            mapOf(
                Tell.RESTORED to 1, Tell.RESTORED_NO_TIME to 1, Tell.EXPORTED to 2, Tell.EDITED to 2, Tell.DAMAGED to 1, Tell.LOST to 2,
                Tell.WAITING to 3,
                // 修改時間沒補上的 3 張裡，1 張已經在「內容放回了、時間放不回去」說過
                Tell.TIME to 2, Tell.EXPORT_TIME to 1, Tell.EXPORT_TAKEN to 2,
            ),
            AzuDirectRecover.tell(done).associate { it.tell to it.count },
        )
        assertTrue("只補了收尾的不用吵使用者", AzuDirectRecover.tell(AzuDirectRecover.Done(finished = 5)).isEmpty())
        // 原本只說放回幾張、匯出幾張：還在等的、對不上的、找不到的都沒說
        val quiet = AzuDirectRecover.tell(AzuDirectRecover.Done(waiting = 1)).single()
        assertEquals(Tell.WAITING, quiet.tell)
    }

    @Test
    fun halfWrittenRescueFiles_areRemoved_neverExported() {
        // 存寫入前版本存到一半就被砍掉的（.part：那時候紀錄還沒寫、目標還沒被打開）不是救援檔
        rescue().mkdirs()
        val now = 10_000_000_000L
        val oldPart = File(rescue(), "before-aa.jpg.part").apply { writeBytes(original.copyOf(7)); setLastModified(now - 60 * 60 * 1000L) }
        val freshPart = File(rescue(), "before-bb.jpg.part").apply { writeBytes(original.copyOf(7)); setLastModified(now - 1000L) }
        val done = relaunch(now = now)
        assertFalse(oldPart.exists())
        assertTrue("剛建的（這個行程正在存的）不碰", freshPart.exists())
        assertEquals(0, done.exported + done.waiting)
        assertTrue(requests.isEmpty())
        assertFalse(exported.exists())
    }

    // ---------------------------------------------------------------- Codex 第 25 項：救援資料夾的上限是硬的

    @Test
    fun keepBefore_recordsSizeAndHash_andLeavesNoHalfFile() {
        val f = photo()
        val kept = AzuSafeWrite.keepBefore(rescue(), f.name, true) { f.inputStream() } as AzuSafeWrite.Before.Kept
        assertEquals(64L, kept.size)
        assertEquals(AzuHash.sha256(original), kept.sha)
        assertArrayEquals(original, kept.file.readBytes())
        assertEquals(listOf(kept.file.name), rescue().listFiles()!!.map { it.name })
        assertTrue(kept.file.name.startsWith("before-") && kept.file.name.endsWith(".jpg"))
    }

    @Test
    fun rescueFolderNearlyFull_refusesTheWholeCopy_andKeepsWhatIsThere() {
        // 原本只在開始前看「現在有沒有超過」：已經 990，再存一張 64 的照樣開始，存完就超過了
        AzuSafeWrite.rescueCap = 1000L
        rescue().mkdirs()
        val old = File(rescue(), "before-old.jpg").apply { writeBytes(ByteArray(990) { 7 }) }
        val f = photo()
        var full = 0
        assertNull(AzuSafeWrite.keepBefore(rescue(), f.name, true, full = { full++ }) { f.inputStream() })
        assertEquals("要說是因為放不下", 1, full)
        assertEquals("存到一半的不留", listOf("before-old.jpg"), rescue().listFiles()!!.map { it.name })
        assertArrayEquals("原本等著救回的絕不刪", ByteArray(990) { 7 }, old.readBytes())
        // 經過 direct()：照片完全沒被打開、原因是「放不下」
        var opened = false
        val r = write(target(f, open = { opened = true; FileOutputStream(f) }))
        assertEquals(AzuSafeWrite.Why.RESCUE_FULL, r.why)
        assertFalse(opened)
        assertArrayEquals(original, f.readBytes())
        assertEquals(t0, f.lastModified())
        assertTrue(stage().listFiles().isNullOrEmpty() && AzuDirectJournal.all().isEmpty())
        assertEquals(listOf("before-old.jpg"), rescue().listFiles()!!.map { it.name })
        // 放得下的照常
        val small = photo("S.jpg", ByteArray(10) { 1 })
        assertTrue(write(target(small, open = { FileOutputStream(small) })).ok)
    }

    @Test(timeout = 60_000L)
    fun twoPhotosKeptAtTheSameTime_neverExceedTheCap_andNothingIsDeleted() {
        // Codex 第八節 P1「兩個並行寫入合計超過上限 → 容量不超限，不刪既有救援」：兩張照片各有各的寫入鎖，原本會同時通過檢查
        AzuSafeWrite.rescueCap = 1000L
        rescue().mkdirs()
        val old = File(rescue(), "before-old.jpg").apply { writeBytes(ByteArray(100) { 9 }) }
        val barrier = CyclicBarrier(2)
        val lock = Any()
        var peak = 0L
        fun used() = rescue().listFiles()!!.sumOf { it.length() }

        /** 一次只給 100 個位元組；第一次打開（存的那一次）給完 300 個之後等另一張也到這裡：這時候兩張都存到一半 */
        fun slow(data: ByteArray): () -> InputStream? {
            val opened = AtomicInteger(0)
            return {
                val meet = opened.getAndIncrement() == 0
                object : InputStream() {
                    var pos = 0

                    override fun read(): Int = throw UnsupportedOperationException()

                    override fun read(buf: ByteArray, off: Int, len: Int): Int {
                        if (pos >= data.size) return -1
                        if (meet && pos == 300) barrier.await(20, TimeUnit.SECONDS)
                        synchronized(lock) { peak = maxOf(peak, used()) }
                        val n = minOf(100, len, data.size - pos)
                        System.arraycopy(data, pos, buf, off, n)
                        pos += n
                        return n
                    }
                }
            }
        }
        val fulls = AtomicInteger(0)
        val results = arrayOfNulls<AzuSafeWrite.Before>(2)
        val threads = (0..1).map { i ->
            val data = ByteArray(600) { (i + 1).toByte() }
            Thread {
                results[i] = AzuSafeWrite.keepBefore(rescue(), "P$i.jpg", true, full = { fulls.incrementAndGet() }, read = slow(data))
            }.apply { start() }
        }
        threads.forEach { it.join(30_000L) }
        assertTrue(threads.none { it.isAlive })
        val kept = results.filterIsInstance<AzuSafeWrite.Before.Kept>()
        assertTrue("100 + 600 + 600 放不下：最多只有一張存得進去", kept.size <= 1)
        assertEquals("存不進去的都是因為放不下", 2 - kept.size, fulls.get())
        assertTrue("任何時候都沒超過上限（最高 $peak）", peak <= 1000L)
        assertTrue(used() <= 1000L)
        assertArrayEquals("原本等著救回的沒被刪、沒被動", ByteArray(100) { 9 }, old.readBytes())
        assertTrue("存到一半的不留", rescue().listFiles()!!.none { it.name.endsWith(AzuSafeWrite.PART_SUFFIX) })
        kept.forEach { assertEquals(600L, it.file.length()) }
        assertEquals(1 + kept.size, rescue().listFiles()!!.size)
        // 佔的位置都還掉了：之後放得下的照常
        val small = photo("S.jpg", ByteArray(200) { 1 })
        assertNotNull(AzuSafeWrite.keepBefore(rescue(), small.name, true) { small.inputStream() })
    }

    @Test
    fun editedResultThatDoesNotFit_staysWhereItIs_protectedByTheRecord() {
        // 寫壞了放不回去：寫入前的版本（64）在救援資料夾裡；再搬這次的結果（80）就超過上限 → 留在暫存區，不硬塞、不刪別的
        AzuSafeWrite.rescueCap = 100L
        val f = photo()
        var n = 0
        val r = write(target(f, open = { if (n++ == 0) breaksAfter(f, 2) else null }))
        assertEquals(AzuSafeWrite.Direct.RESCUED, r.direct)
        assertNull(r.exportedTo)
        val inRescue = rescue().listFiles()!!.single()
        assertTrue(inRescue.name.startsWith("before-"))
        assertArrayEquals(original, inRescue.readBytes())
        val staged = stage().listFiles()!!.single()
        assertArrayEquals(edited, staged.readBytes())
        // 開 App 清暫存區（放超過 1 小時的）：有紀錄指著的不清
        AzuSafeWrite.cleanupDirectStage(stage(), System.currentTimeMillis() + 2 * 60 * 60 * 1000L)
        assertTrue(staged.isFile)
        // 下次開 App（照片還是打不開）：寫入前的版本匯出了；這次的結果這次匯不出去 → 寫入前那份收掉之後有位置了，搬進救援資料夾等下次
        val done = relaunch(open = { null }, exportWorks = { !it.name.contains("編輯後") })
        assertEquals(1, done.exported)
        assertEquals(0, done.edited)
        assertArrayEquals(original, File(exported, f.name).readBytes())
        val after = rescue().listFiles()!!.single()
        assertTrue(after.name.startsWith("after-"))
        assertArrayEquals(edited, after.readBytes())
        assertTrue(stage().listFiles().isNullOrEmpty())
        // azu27 第八輪（Codex 第 19 項）換成更嚴的。原本斷言「這時候紀錄已經拿掉」，再下一次把它當成沒有紀錄的救援檔匯出
        // （算在寫入前版本那一欄、檔名是存下來的時間，只檢查結尾是「-編輯後.jpg」）。沒有紀錄就沒有原檔名、該有的修改時間、
        // 寫入前的拍攝時間可以帶。現在紀錄要留著（記成「只差這一份」），下一次照紀錄補：檔名就是「原檔名-編輯後」、
        // 修改時間是寫入前 + 1 秒，而且算在「編輯的結果」那一欄
        val pending = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.EDITED, pending.phase)
        assertEquals("寫入前那份已經匯出，不再指著它", "", pending.before)
        assertEquals(1, done.editedWaiting)
        assertEquals(0, done.waiting)
        val later = relaunch(now = System.currentTimeMillis() + 60 * 60 * 1000L)
        assertEquals(1, later.edited)
        assertEquals("不是當成沒有紀錄的救援檔", 0, later.exported)
        assertEquals(listOf("IMG_K-編輯後.jpg"), requests.map { it.name })
        assertEquals("修改時間 = 寫入前 + 1 秒", t0 + 1000L, requests.single().time)
        assertTrue(rescue().listFiles().isNullOrEmpty() && AzuDirectJournal.all().isEmpty())
        assertArrayEquals(edited, File(exported, "IMG_K-編輯後.jpg").readBytes())
        assertEquals(t0 + 1000L, File(exported, "IMG_K-編輯後.jpg").lastModified())
    }

    @Test
    fun movingIntoTheRescueFolder_neverOverwritesWhatIsThere() {
        rescue().mkdirs()
        stage().mkdirs()
        val there = File(rescue(), "after-x.jpg").apply { writeBytes(original) }
        val st = File(stage(), "x.jpg").apply { writeBytes(edited) }
        assertFalse(AzuSafeWrite.moveIntoRescue(st, rescue()))
        assertArrayEquals("已經在那裡、還沒匯出的不蓋掉", original, there.readBytes())
        assertArrayEquals(edited, st.readBytes())
        val st2 = File(stage(), "y.jpg").apply { writeBytes(edited) }
        assertTrue(AzuSafeWrite.moveIntoRescue(st2, rescue()))
        assertArrayEquals(edited, File(rescue(), "after-y.jpg").readBytes())
        assertFalse(st2.exists())
        assertTrue(rescue().listFiles()!!.none { it.name.endsWith(AzuSafeWrite.PART_SUFFIX) })
        // 暫存檔名不會重複（失敗時要用它在救援資料夾取名）
        val names = (1..50).map {
            val made = AzuSafeWrite.stageDirect(stage(), "IMG.jpg", verify = { true }) { o -> o.write(1); true }
            made!!.name
        }
        assertEquals(50, names.toSet().size)
    }

    // ---------------------------------------------------------------- Codex 第 6 項：App 還開著、寫壞了當場放回的那一條

    @Test
    fun inProcess_writeFails_butTheFileNowHoldsSomeoneElsesContent_isLeftAlone() {
        val f = photo()
        stage().mkdirs()
        val st = File(stage(), "direct-x.jpg").apply { writeBytes(edited) }
        val before = AzuSafeWrite.keepBefore(rescue(), f.name, true) { f.inputStream() } as AzuSafeWrite.Before.Kept
        // 寫了 2 個位元組就斷掉；關檔的那一刻別的 App 寫了它自己的內容
        val out = object : OutputStream() {
            val o = FileOutputStream(f)
            var n = 0

            override fun write(b: Int) {
                if (n++ < 2) o.write(b) else throw IOException("斷線")
            }

            override fun close() {
                o.close()
                f.writeBytes(other)
            }
        }
        var reopened = false
        val r = AzuSafeWrite.commitDirect(
            st, out, before, rescue(), read = { f.inputStream() },
            reopen = {
                reopened = true
                FileOutputStream(f)
            },
            timeOf = { f.lastModified() },
        )
        assertEquals(AzuSafeWrite.Direct.RESCUED, r)
        assertFalse("不是這次寫到一半的樣子：不重新打開（打開就清空別人的內容）", reopened)
        assertArrayEquals(other, f.readBytes())
        val names = rescue().listFiles()!!.map { it.name }
        assertTrue("寫入前的版本、這次的結果都留著", names.any { it.startsWith("before-") } && names.any { it.startsWith("after-") })
    }

    @Test
    fun inProcess_fileChangesRightBeforeReopening_isLeftAlone() {
        val f = photo()
        stage().mkdirs()
        val st = File(stage(), "direct-y.jpg").apply { writeBytes(edited) }
        val before = AzuSafeWrite.keepBefore(rescue(), f.name, true) { f.inputStream() } as AzuSafeWrite.Before.Kept
        var reopened = false
        var calls = 0
        val r = AzuSafeWrite.commitDirect(
            st, breaksAfter(f, 2), before, rescue(), read = { f.inputStream() },
            reopen = {
                reopened = true
                FileOutputStream(f)
            },
            // 第 1、2 次：讀內容之前、之後。第 3 次：要重新打開之前——修改時間變了（有人在寫）
            timeOf = { f.lastModified() + if (++calls >= 3) 1L else 0L },
        )
        assertEquals(AzuSafeWrite.Direct.RESCUED, r)
        assertFalse(reopened)
        assertEquals(3, calls)
        assertArrayEquals(edited.copyOf(2), f.readBytes())
    }

    // ---------------------------------------------------------------- 讀不動的串流

    @Test(timeout = 20_000L)
    fun streamThatNeverDelivers_countsAsFailure_notAnEndlessLoop() {
        fun stalled(): InputStream = object : InputStream() {
            override fun read(): Int = -1

            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
        }
        // 比對：當成不一樣（原本會在這裡無限空轉，畫面就卡死）
        assertFalse(AzuSameBytes.same({ stalled() }, { ByteArrayInputStream(ByteArray(10)) }))
        assertFalse(AzuSameBytes.same({ ByteArrayInputStream(ByteArray(10)) }, { stalled() }))
        // 存寫入前版本：存不下來 = 不准寫，而且不留半份
        assertNull(AzuSafeWrite.keepBefore(rescue(), "a.jpg", true) { stalled() })
        assertTrue(rescue().listFiles().isNullOrEmpty())
    }

    // ---------------------------------------------------------------- Codex 第 24 項 / 第八節 P1：大檔

    @Test
    fun largePhoto_isKeptWrittenAndRecoveredInChunks() {
        val big = ByteArray(6 * 1024 * 1024 + 77) { (it * 131 + it / 4096).toByte() }
        val newer = ByteArray(5 * 1024 * 1024 + 123) { (it * 17 + 3).toByte() }
        val f = File(tmp.root, "BIG.jpg").apply {
            writeBytes(big)
            setLastModified(t0)
        }
        var maxWrite = 0
        // 寫到 3 MB 被砍掉
        writeAndDie(target(f, open = { killedAfter(f, 3L * 1024 * 1024) { if (it > maxWrite) maxWrite = it } }), bytes = newer)
        assertEquals(3L * 1024 * 1024, f.length())
        val kept = rescue().listFiles()!!.single { it.name.startsWith("before-") }
        assertEquals(big.size.toLong(), kept.length())
        // 重開：認得出是新內容的前 3 MB（跨很多塊比對），放回
        val done = relaunch(open = { file ->
            object : FileOutputStream(file) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (len > maxWrite) maxWrite = len
                    super.write(b, off, len)
                }
            }
        })
        assertEquals(1, done.restored)
        assertTrue(big.contentEquals(f.readBytes()))
        assertEquals(t0, f.lastModified())
        assertTrue("一塊一塊寫（整張進記憶體再寫會是一次好幾 MB）：最大一塊 $maxWrite", maxWrite in 1..(1024 * 1024))
    }

    // ---------------------------------------------------------------- azu27 第八輪（Codex 第 16 項）：救回之後對媒體庫的收尾

    @Test
    fun settle_runsWhileTheOperationLocksAreStillHeld_withOnlyWhatWasReallyChanged() {
        // 兩張都寫到一半被砍掉：A 放回去了；B 打不開（放不回去，改成匯出）。
        // 媒體庫的收尾要在操作鎖還拿著的時候做，而且只收到真的動過的那一張
        // （原本救回全部做完、鎖放掉之後才做——那時候使用者可能已經又編輯過；打不開的那一張也算進去）
        //
        // azu27 第十輪（Codex 抽查 A1）把這一項換成更嚴的：收尾現在拿到的是 [AzuDirectRecover.Settled]（每一筆帶著該用的拍攝時間），
        // 原本只比「收到哪幾張」。多比三樣：A 放回去的是寫入前的版本，帶的要是它寫入前的拍攝時間（不是這次要寫的內容的）、
        // 不算新內容；B 沒動到、也沒確認內容，照舊不在裡面
        val a = photo("IMG_A.jpg")
        val b = photo("IMG_B.jpg")
        writeAndDie(target(a, open = { killedAfter(a, 20) }, takenOf = { takenOfB }, editedTakenOf = { takenOfA }))
        writeAndDie(target(b, open = { killedAfter(b, 20) }, takenOf = { takenOfB }, editedTakenOf = { takenOfA }))
        var settled = 0
        var held: Boolean? = null
        var got: List<AzuDirectRecover.Settled> = emptyList()
        var times: Map<String, Long> = emptyMap()
        val done = relaunch(
            open = { if (it.name == b.name) null else FileOutputStream(it) },
            settle = { list, wanted ->
                settled++
                held = AzuPhotoOp.holds(listOf(a.absolutePath, b.absolutePath))
                got = list
                times = list.associate { it.entry.target to (wanted[it.entry.op] ?: -1L) }
            },
        )
        assertEquals("整批只叫一次", 1, settled)
        assertEquals("這時候兩張的操作鎖都還拿著", true, held)
        assertFalse("做完就放掉", AzuPhotoOp.holds(listOf(a.absolutePath)))
        assertEquals("只有真的放回去的那一張", listOf(a.absolutePath), got.map { it.entry.target })
        assertEquals("放回去的是寫入前的版本：帶它寫入前的拍攝時間", takenOfB, got.single().taken)
        assertFalse("不是新內容", got.single().fresh)
        assertEquals("帶著它現在該有的修改時間", mapOf(a.absolutePath to t0), times)
        assertEquals(got.map { it.entry.target }, done.touched.map { it.target })
        assertEquals(1, done.restored)
        assertEquals(1, done.exported)
        // 收尾自己出錯不能讓救回的結果不見
        val c = photo("IMG_C.jpg")
        writeAndDie(target(c, open = { killedAfter(c, 20) }))
        val again = relaunch(settle = { _, _ -> throw IllegalStateException("媒體庫出錯") })
        assertEquals(1, again.restored)
        assertArrayEquals(original, c.readBytes())
    }

    // ---------------------------------------------------------------- azu27 第十輪（Codex 抽查 A1）：收尾用的拍攝時間照「現在留著的是哪一份」選

    /** 釘原文：[wanted] 每一段（名稱 to 原文）都要在 [text] 裡；少了哪幾段一次全部列出來（故意改壞驗證時看得出每一段各自有沒有被抓到） */
    private fun pins(text: String, vararg wanted: Pair<String, String>) {
        val missing = wanted.filter { !text.contains(it.second) }.map { it.first }
        assertTrue("原始碼裡少了：" + missing.joinToString("、"), missing.isEmpty())
    }

    /** 被蓋掉那一張（乙）寫入前的拍攝時間、這次寫進去的內容（甲）該有的拍攝時間 */
    private val takenOfB = "v:1500000000000"
    private val takenOfA = "v:1684030830000"

    /** 重開 App，回傳（救回的結果, 拿去對媒體庫的清單, 每一筆該有的修改時間） */
    private fun relaunchSettling(
        setTime: (File, Long) -> Boolean = { f, t -> AzuSafeWrite.setTimeChecked(f, t) },
        open: (File) -> OutputStream? = { FileOutputStream(it) },
    ): Triple<AzuDirectRecover.Done, List<AzuDirectRecover.Settled>, Map<String, Long>> {
        var got: List<AzuDirectRecover.Settled> = emptyList()
        var times: Map<String, Long> = emptyMap()
        val done = relaunch(setTime = setTime, open = open, settle = { list, wanted ->
            got = list
            times = list.associate { it.entry.target to (wanted[it.entry.op] ?: -1L) }
        })
        return Triple(done, got, times)
    }

    /** 把甲另存、蓋過乙：內容整份寫完、讀回確認過，設修改時間的那一步行程被關掉 */
    private fun savedOverAndKilledBeforeTheTime(f: File) {
        try {
            write(target(f, open = { FileOutputStream(f) }, setTime = { throw Killed() }, takenOf = { takenOfB }, editedTakenOf = { takenOfA }))
            fail("應該在設修改時間的時候被砍掉")
        } catch (e: Killed) {
        }
        assertArrayEquals("內容已經是這次寫進去的", edited, f.readBytes())
        val e = AzuDirectJournal.all().single()
        assertEquals("紀錄還停在「正在寫」", AzuDirectJournal.WRITING, e.phase)
        assertEquals(takenOfB, e.taken)
        assertEquals(takenOfA, e.editedTaken)
    }

    @Test
    fun savedOverAnotherPhoto_killedBeforeTheTimeWasSet_isSettledWithTheDateOfTheNewContent() {
        // Codex 的情境：另存甲覆蓋乙，內容寫完後、設修改時間前 App 被終止。重開確認內容是甲、補了修改時間——
        // 拿去對媒體庫的要是甲的拍攝時間。原本一律用紀錄裡乙的（寫入前的）
        val f = photo("乙.jpg")
        savedOverAndKilledBeforeTheTime(f)
        val (done, got, times) = relaunchSettling()
        assertEquals(1, done.finished)
        assertEquals("修改時間補上了", t0 + 1000L, f.lastModified())
        val s = got.single()
        assertEquals(f.absolutePath, s.entry.target)
        assertEquals("留著的是甲的內容：拿甲的拍攝時間，不是被蓋掉那張的", takenOfA, s.taken)
        assertTrue("留著的是這次寫進去的新內容", s.fresh)
        assertEquals(mapOf(f.absolutePath to t0 + 1000L), times)
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    // ---------------------------------------------------------------- azu27 第十一輪（Codex 抽查 A-3）：存回網址的那條

    /**
     * 別的 App 叫相簿裁切甲、輸出指定到已經有內容的乙：內容整份寫完、讀回確認過，設修改時間的那一步行程被關掉。
     * 兩個拍攝時間照編輯頁存回網址的寫法記：被蓋掉那一張的照輸出位置對回來的路徑查，這次寫進去的內容的照來源那張查
     * （來源是媒體庫的網址，對回來的實際路徑是 [sourcePath]；對不回來是 null）
     */
    private fun croppedOverAndKilledBeforeTheTime(out: File, sourcePath: String?, library: Map<String, AzuTakenKeep.Taken>) {
        val probe: (String) -> AzuTakenKeep.Taken = { library[it] ?: AzuTakenKeep.Taken.Absent }
        try {
            write(
                target(
                    out, open = { FileOutputStream(out) }, setTime = { throw Killed() },
                    takenOf = { AzuDirectJournal.takenCodeFor(out.absolutePath, probe) },
                    editedTakenOf = {
                        AzuIntentGuard.editedTakenCode(AzuIntentGuard.sourcePathFor("content", "/external/images/media/7", sourcePath, false, out.absolutePath), probe)
                    },
                ),
            )
            fail("應該在設修改時間的時候被砍掉")
        } catch (e: Killed) {
        }
        assertArrayEquals("內容已經是這次寫進去的", edited, out.readBytes())
    }

    @Test
    fun cropOfAnotherPhoto_overAnOutputThatHasContent_killedAfterWriting_isSettledWithTheDateOfTheSource() {
        val b = photo("乙.jpg")
        val a = File(tmp.root, "甲.jpg")
        val library = mapOf(a.absolutePath to AzuTakenKeep.Taken.Value(1684030830000L), b.absolutePath to AzuTakenKeep.Taken.Value(1500000000000L))
        croppedOverAndKilledBeforeTheTime(b, a.absolutePath, library)
        val (done, got, _) = relaunchSettling()
        assertEquals(1, done.finished)
        val s = got.single()
        assertEquals("留著的是甲的內容：拿甲的拍攝時間，不是被蓋掉那張的", takenOfA, s.taken)
        assertTrue(s.fresh)
    }

    @Test
    fun cropOfASourceThatCannotBeTraced_overAnOutputThatHasContent_isSettledAsUnknown_neverWithTheOverwrittenPhotosDate() {
        val b = photo("乙.jpg")
        val library = mapOf(b.absolutePath to AzuTakenKeep.Taken.Value(1500000000000L))
        croppedOverAndKilledBeforeTheTime(b, null, library)
        val (done, got, _) = relaunchSettling()
        assertEquals(1, done.finished)
        val s = got.single()
        assertEquals("來源不知道：記成不知道，不是乙的拍攝時間", "failed", s.taken)
        assertTrue(s.fresh)
        // Android 8～10：重新掃描，不寫任何值、也不把掃描前那一筆（乙的）放回去；Android 11 以上：只重新掃描
        val old = AzuDirectRecover.planFor(s, mayWrite = true)
        assertEquals(listOf(AzuTakenKeep.Taken.Absent, true, null), listOf(old.keep, old.scan, old.check))
        val new = AzuDirectRecover.planFor(s, mayWrite = false)
        assertEquals(listOf(null, true, null), listOf(new.keep, new.scan, new.check))
    }

    @Test
    fun contentComplete_butTheTimeNeedsNoFixOrCannotBeFixed_isStillSettled() {
        // 修改時間改不上去（Android 8 模擬器上每個位置都這樣）：目標沒被這次救回動到，原本就完全不對媒體庫——
        // 媒體庫留著乙的拍攝時間、大小、修改時間。現在照樣拿去對，帶甲的拍攝時間和該有的修改時間
        val stuck = photo("改不上去.jpg")
        savedOverAndKilledBeforeTheTime(stuck)
        val (done, got, times) = relaunchSettling(setTime = { _, _ -> false })
        assertEquals(1, done.finished)
        assertEquals(1, done.timePending)
        assertTrue("這次救回沒有動到目標", done.touched.isEmpty())
        assertEquals(listOf(stuck.absolutePath), got.map { it.entry.target })
        assertEquals(takenOfA, got.single().taken)
        assertTrue(got.single().fresh)
        assertEquals("媒體庫的修改時間要補成這個", mapOf(stuck.absolutePath to t0 + 1000L), times)
        // 留下的「只差修改時間」紀錄不再帶拍攝時間（這次就對過了；之後使用者可能自己改過）
        val left = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.TIME_NEW, left.phase)
        assertEquals(AzuDirectJournal.NO_TAKEN, left.taken)
        assertNull(left.editedTaken)
        left.let { AzuDirectJournal.remove(it.op) }

        // 修改時間本來就對（被關掉之前其實已經改上去了）：不用補，一樣要對拍攝時間
        val right = photo("本來就對.jpg")
        savedOverAndKilledBeforeTheTime(right)
        assertTrue(right.setLastModified(t0 + 1000L))
        val (done2, got2, times2) = relaunchSettling()
        assertEquals(1, done2.finished)
        assertTrue("不用改修改時間", asked.isEmpty())
        assertTrue(done2.touched.isEmpty())
        assertEquals(listOf(right.absolutePath), got2.map { it.entry.target })
        assertEquals(takenOfA, got2.single().taken)
        assertTrue(got2.single().fresh)
        assertEquals(mapOf(right.absolutePath to t0 + 1000L), times2)
    }

    @Test
    fun targetNeverOpened_isSettledWithTheDateFromBeforeTheWrite() {
        // 紀錄寫好、還沒打開目標就被關掉：目標根本沒動到（還是乙）。用乙寫入前的拍攝時間，不是這次要寫的內容的
        val f = photo("沒動到.jpg")
        writeAndDie(target(f, open = { throw Killed() }, takenOf = { takenOfB }, editedTakenOf = { takenOfA }))
        assertArrayEquals(original, f.readBytes())
        val (done, got, times) = relaunchSettling()
        assertEquals(0, done.finished + done.restored + done.exported)
        assertTrue(done.touched.isEmpty())
        assertTrue(asked.isEmpty())
        val s = got.single()
        assertEquals(f.absolutePath, s.entry.target)
        assertEquals("留著的是寫入前的版本", takenOfB, s.taken)
        assertFalse(s.fresh)
        assertEquals(mapOf(f.absolutePath to t0), times)
        assertTrue(AzuDirectJournal.all().isEmpty())
    }

    @Test
    fun onlyTouched_withoutKnowingWhichContentIsThere_carriesNoDate() {
        // 另存成新檔寫到一半：救回只是把那半份刪掉——動過，但沒有「確認過的內容」留在那裡，不拿任何拍攝時間去對
        val fresh = File(tmp.root, "NEW_S.jpg")
        writeAndDie(target(fresh, open = { killedAfter(fresh, 20) }, editedTakenOf = { takenOfA }))
        val (done, got, _) = relaunchSettling()
        assertFalse("半份刪掉了", fresh.exists())
        assertEquals(listOf(fresh.absolutePath), done.touched.map { it.target })
        assertEquals(listOf(fresh.absolutePath), got.map { it.entry.target })
        assertEquals(AzuDirectJournal.NO_TAKEN, got.single().taken)
        assertFalse(got.single().fresh)

        // 打開了、卻沒放回成（寫回去的內容對不上）：一樣動過、沒確認內容
        val f = photo("放不回.jpg")
        writeAndDie(target(f, open = { killedAfter(f, 20) }, takenOf = { takenOfB }, editedTakenOf = { takenOfA }))
        val (done2, got2, _) = relaunchSettling(open = { file ->
            object : OutputStream() {
                val o = FileOutputStream(file)
                override fun write(b: Int) = o.write(b xor 1)
                override fun close() = o.close()
            }
        })
        assertEquals("沒放回成，改成匯出", 0, done2.restored + done2.restoredNoTime)
        assertEquals(1, done2.exported)
        assertEquals(listOf(f.absolutePath), got2.map { it.entry.target })
        assertEquals("內容不是確認過的哪一份：不帶拍攝時間", AzuDirectJournal.NO_TAKEN, got2.single().taken)
        assertFalse(got2.single().fresh)
    }

    private val planA = AzuTakenKeep.Taken.Value(1684030830000L)
    private val planB = AzuTakenKeep.Taken.Value(1500000000000L)

    private fun plan(taken: String, fresh: Boolean, mayWrite: Boolean): AzuDirectRecover.Plan {
        val e = AzuDirectJournal.Entry("op", "/p/乙.jpg", false, "乙.jpg", "", 0L, "", 0L, "", false, 0L, "", 0L, "old", 0L, taken = takenOfB, editedTaken = takenOfA)
        return AzuDirectRecover.planFor(AzuDirectRecover.Settled(e, taken, fresh), mayWrite)
    }

    /** 記的是「不知道」的三種寫法（查詢失敗、沒有那一筆、0） */
    private val unknownCodes = listOf("absent", "zero", "failed")

    @Test
    fun planFor_android8to10_newContentWithAKnownDate_registersIt_rescans_andCompares() {
        // 留著的是新內容：比照正常存檔——登記這份內容該有的值、重掃（媒體庫還是被蓋掉那張的資料）、掃完比對
        plan(takenOfA, fresh = true, mayWrite = true).let {
            assertEquals(planA, it.keep)
            assertTrue("媒體庫還是被蓋掉那張的資料，要重掃", it.scan)
            assertEquals(planA, it.check)
        }
    }

    @Test
    fun planFor_anEmptyDateIsAKnownValueToo() {
        // 原本就沒有拍攝時間（NULL）也是知道的值：照樣登記、照樣比
        plan("null", fresh = true, mayWrite = true).let {
            assertEquals(AzuTakenKeep.Taken.Null, it.keep)
            assertEquals(AzuTakenKeep.Taken.Null, it.check)
        }
        assertEquals(AzuTakenKeep.Taken.Null, plan("null", fresh = false, mayWrite = true).check)
        plan("null", fresh = false, mayWrite = false).let {
            assertEquals(AzuTakenKeep.Taken.Null, it.keep)
            assertEquals(AzuTakenKeep.Taken.Null, it.check)
        }
    }

    @Test
    fun planFor_android8to10_newContentWithAnUnknownDate_rescansWithoutPuttingAnythingBack() {
        // 記的是「不知道」：照樣重掃，登記成「沒有這一筆」——掃描後不寫任何值，
        // 掃描前那一筆（被蓋掉那張的）也不會被當成原本的值放回去（沒登記的話 AzuTakenKeep 會拿掃描前的那一筆）
        for (code in unknownCodes) {
            plan(code, fresh = true, mayWrite = true).let {
                assertEquals(code, AzuTakenKeep.Taken.Absent, it.keep)
                assertTrue(code, it.scan)
                assertNull(code, it.check)
            }
        }
        assertEquals(AzuTakenKeep.Action.None, AzuTakenKeep.decide(AzuTakenKeep.Taken.Absent, planB))
        assertEquals(AzuTakenKeep.Action.None, AzuTakenKeep.decide(AzuTakenKeep.Taken.Absent, AzuTakenKeep.Taken.Null))
    }

    @Test
    fun planFor_android8to10_newContentFromARecordWithoutAnyDate_isLeftAlone() {
        // 紀錄裡根本沒記（第六輪以前的舊紀錄）：照舊不重掃、不登記、不比
        plan(AzuDirectJournal.NO_TAKEN, fresh = true, mayWrite = true).let {
            assertNull(it.keep)
            assertFalse(it.scan)
            assertNull(it.check)
        }
    }

    @Test
    fun planFor_android8to10_theVersionFromBeforeTheWrite_isNotRescanned_onlyComparedOnce() {
        // 留著的是寫入前的版本：不重掃（重掃可能蓋掉使用者手動修過的日期），只拿寫入前的值對一次
        plan(takenOfB, fresh = false, mayWrite = true).let {
            assertNull(it.keep)
            assertFalse(it.scan)
            assertEquals(planB, it.check)
        }
        for (code in unknownCodes + AzuDirectJournal.NO_TAKEN) {
            plan(code, fresh = false, mayWrite = true).let {
                assertNull(code, it.keep)
                assertFalse(code, it.scan)
                assertNull(code, it.check)
            }
        }
    }

    @Test
    fun planFor_android11AndUp_alwaysRescans_andOnlyCompares() {
        // Android 11 以上：一律重掃；知道的值登記、掃完只比對（App 不能寫）
        for (fresh in listOf(true, false)) {
            plan(takenOfA, fresh, mayWrite = false).let {
                assertEquals(planA, it.keep)
                assertTrue(it.scan)
                assertEquals(planA, it.check)
            }
            for (code in unknownCodes + AzuDirectJournal.NO_TAKEN) {
                plan(code, fresh, mayWrite = false).let {
                    assertNull(code, it.keep)
                    assertTrue(code, it.scan)
                    assertNull(code, it.check)
                }
            }
        }
    }

    @Test
    fun toSettle_confirmedContentWins_touchedOnlyCarriesNoDate_restAreLeftOut() {
        fun entry(op: String) = AzuDirectJournal.Entry(op, "/p/$op.jpg", false, "$op.jpg", "", 0L, "", 0L, "", false, 0L, "", 0L, "old", 0L, taken = takenOfB, editedTaken = takenOfA)
        val e1 = entry("1")
        val e2 = entry("2")
        val e3 = entry("3")
        val e4 = entry("4")
        val confirmed = mapOf(
            "1" to AzuDirectRecover.Settled(e1, takenOfA, fresh = true),
            "3" to AzuDirectRecover.Settled(e3, takenOfB, fresh = false),
        )
        // 1：確認過、沒動到；2：只動過；3：確認過也動過；4：兩樣都沒有
        val list = AzuDirectRecover.toSettle(listOf(e1, e2, e3, e4), confirmed, mapOf("2" to e2, "3" to e3))
        assertEquals("照紀錄的順序，一筆紀錄最多一筆", listOf("1", "2", "3"), list.map { it.entry.op })
        assertEquals(listOf(takenOfA, AzuDirectJournal.NO_TAKEN, takenOfB), list.map { it.taken })
        assertEquals(listOf(true, false, false), list.map { it.fresh })
        assertTrue(AzuDirectRecover.toSettle(listOf(e4), emptyMap(), emptyMap()).isEmpty())
    }

    @Test
    fun onePerPath_keepsTheOneWhoseContentWasConfirmed() {
        // 同一個路徑有兩筆時留確認過內容的那一筆（不管紀錄列出來的順序）
        data class It(val path: String, val confirmed: Boolean, val tag: String)
        val picked = AzuDirectRecover.onePerPath(
            listOf(It("/p/a", false, "只動過"), It("/p/b", true, "b"), It("/p/a", true, "確認過"), It("/p/c", false, "c")),
            pathOf = { it.path }, confirmed = { it.confirmed },
        )
        assertEquals(setOf("確認過", "b", "c"), picked.map { it.tag }.toSet())
        assertEquals(3, picked.size)
    }

    @Test
    fun triedButNothingChanged_isNotReportedAsTouched() {
        // 試了、沒動到的不算（原本一試就算：打不開、時間改不上去的那幾張也會被拿去對媒體庫）
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val unopened = relaunch(open = { null })
        assertEquals("真的試過打開", 1, opens)
        assertTrue(unopened.touched.isEmpty())
        // 「只差修改時間」的紀錄：改不上去的不算，改上去了才算
        val wrote = t0 + 86_400_000L
        val g = photo("G2.jpg").apply { setLastModified(wrote) }
        timeRecord("op-g2", g, t0 + 1000L, wrote, g.length())
        val stuck = relaunch(setTime = { _, _ -> false })
        assertEquals(1, asked.size)
        assertTrue(stuck.touched.isEmpty())
        val fixed = relaunch()
        assertEquals(listOf(g.absolutePath), fixed.touched.map { it.target })
    }

    private val root = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }

    private fun code(rel: String) = File(root, rel).readText().replace("\r\n", "\n").replace(Regex("""//.*"""), "")

    @Test
    fun directWriteAndRecovery_neverLoadAWholePhotoIntoMemory() {
        // 上面是行為（大檔跑得過、一塊一塊寫）；讀的那一邊看不出是不是整張讀進來，所以再確認程式裡沒有那種寫法
        val safe = code("azu/AzuSafeWrite.kt")
        val direct = safe.substringAfter("    const val DIRECT_STAGE_DIR").substringBefore("    private fun safJournalDir()")
        assertTrue(direct.contains("fun keepBefore(") && direct.contains("fun commitDirect(") && direct.contains("private fun directLocked("))
        for ((name, c) in listOf("直接寫" to direct, "救回" to code("azu/AzuDirectRecover.kt"))) {
            assertFalse(name, c.contains("readBytes()"))
            assertFalse(name, c.contains("readAllBytes"))
            // 第六輪把目標、寫入前版本整份讀出來逐位元組比的寫法
            assertFalse(name, c.contains("isPrefixOf("))
            assertFalse(name, c.contains("AzuSameBytes.same("))
        }
    }

    @Test
    fun scanCallback_onlyActsOnTheFileThatWasRecovered() {
        // azu27 第八輪（Codex 第 16 項）：Android 11 以上，系統掃描完才回來，那時候操作鎖已經放掉了。
        // 檔案不是救回當下那一份（又被編輯、換過、刪掉）就不能再拿救回的值去改媒體庫
        val f = photo()
        val seen = AzuDirectRecover.seenOf(f)
        assertTrue(AzuDirectRecover.unchanged(seen, f))
        f.setLastModified(t0 + 1000L)
        assertFalse("修改時間變了（使用者又存了一次）", AzuDirectRecover.unchanged(seen, f))
        f.setLastModified(t0)
        assertTrue(AzuDirectRecover.unchanged(seen, f))
        f.writeBytes(other)
        f.setLastModified(t0)
        assertFalse("大小變了", AzuDirectRecover.unchanged(seen, f))
        f.delete()
        assertFalse("不在了", AzuDirectRecover.unchanged(seen, f))
        assertFalse("救回當下就不在的：沒有東西可以對", AzuDirectRecover.unchanged(AzuDirectRecover.seenOf(f), f))
        // 正式程式的接線（單元測試跑不到媒體庫）
        val recover = code("azu/AzuDirectRecover.kt")
        val run = recover.substringAfter("fun run(context: Context): Done {").substringBefore("private fun settleMediaStore(")
        // azu27 第十輪（Codex 抽查 A1）：下面釘的原文跟著收尾的新寫法換過，而且比原本多釘四樣——
        // 拿去對的清單是「確認過內容或真的動過的」（toSettle）、每一筆要做什麼交給 planFor、
        // 一個路徑只留一筆（確認過內容的優先）、one() 三個確認內容的出口各自記的值
        assertTrue(run.contains("settle = { settled, times -> settleMediaStore(app, settled, times, ::pathOf) },"))
        assertFalse("不能再在鎖外面收尾", run.contains("settleMediaStore(app, done"))
        val settle = recover.substringAfter("private fun settleMediaStore(").substringBefore("fun recover(")
        assertFalse("不能再直接拿紀錄裡寫入前的值", settle.contains("takenOf(e.taken)") || settle.contains(".entry.taken"))
        pins(
            settle,
            "看系統版本" to "val mayWrite = AzuTakenKeep.mayWriteTaken()",
            // azu27 第十一輪（Codex 抽查 A-4）：每一筆多記鎖裡看到的寫入次數和檔案身分，這一行跟著換成更嚴的
            "每一筆交給 planFor" to
                "it, times[s.entry.op] ?: 0L, planFor(s, mayWrite), seenOf(File(it)), s.taken != AzuDirectJournal.NO_TAKEN,\n" +
                "                        AzuSafeWrite.writeGen(it), AzuTakenKeep.fileId(it),",
            "一個路徑一筆" to "val items = onePerPath(",
            "確認過內容的優先" to "pathOf = { it.path }, confirmed = { it.confirmed },",
            // 不重掃的：只對一次；要重掃的：先登記、掃完補媒體庫的修改時間、再比
            "不重掃的只對一次" to "if (item.plan.scan) continue\n                val taken = item.plan.check ?: continue",
            "對一次的寫法" to "val action = AzuTakenKeep.decide(taken, AzuTakenKeep.stored(app, item.path))",
            "要重掃的清單" to "val scans = items.filter { it.plan.scan }",
            // azu27 第十一輪（A-4）：登記綁救回當下的身分、附「還是不是那一份」的條件；掃完認的也從「修改時間、大小」
            // 換成更嚴的（多看 App 有沒有再寫過、檔案身分），下面三行跟著換、多釘兩行
            "重掃前先登記" to "registerForScan(scans) { item -> { still(item) } }",
            "登記綁鎖裡看到的身分、附條件" to
                "scans.forEach { item -> item.plan.keep?.let { AzuTakenKeep.keepCommitted(item.path, it, id = item.id, still = stillOf(item)) } }",
            "只掃要重掃的" to "AzuTakenKeep.scanFiles(app, scans.map { it.path }) { path ->",
            "掃完先看還是不是那一份" to "val item = byPath[path]?.takeIf(still)",
            "認的內容" to "stillRecovered(it, seenOf(File(it.path)), AzuSafeWrite.writeGen(it.path), AzuTakenKeep.fileId(it.path))",
            "檔案的樣子那一項還在" to "if (!sameSeen(item.seen, seenNow)) return false",
            "掃完補媒體庫的修改時間" to "AzuKeepDates.afterRescan(app, path, item.time)",
            "掃完比對" to "if (taken != null && !AzuTakenKeep.settled(app, path, taken)) late.incrementAndGet()",
        )
        // 在操作鎖裡、每一筆都處理完之後叫
        val body = recover.substringAfter("fun recover(").substringBefore("rescueDir.listFiles()?.forEach")
        val lock = body.indexOf("AzuPhotoOp.run(opKeys) {")
        val loop = body.indexOf("for (e in theirs) {")
        val call = body.indexOf("settle(toSettle(theirs, tally.settled, touched), HashMap(tally.times))")
        assertTrue(lock in 0 until loop && loop < call)
        // one() 的三個出口：新內容完整用這份內容該有的；沒動到、放回去了用寫入前的
        val one = recover.substringAfter("private fun one(").substringBefore("private fun editedOnly(")
        assertEquals(1, one.split("tally.settled[e.op] = Settled(e, e.takenForEdited, fresh = true)").size - 1)
        assertEquals(2, one.split("tally.settled[e.op] = Settled(e, e.taken, fresh = false)").size - 1)
        assertEquals(3, one.split("tally.settled[e.op] = ").size - 1)
        val finishedAt = one.indexOf("if (sha != null && size == e.newSize && sha == e.newSha) {")
        val untouchedAt = one.indexOf("if (sha != null && before != null && size == e.beforeSize && sha == e.beforeSha) {")
        val freshAt = one.indexOf("tally.settled[e.op] = Settled(e, e.takenForEdited, fresh = true)")
        assertTrue("新內容那一筆記在「寫完了」的出口裡", freshAt in (finishedAt + 1) until untouchedAt)
    }
}
