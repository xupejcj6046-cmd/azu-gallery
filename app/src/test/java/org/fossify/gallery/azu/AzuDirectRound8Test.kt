package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * azu27 第八輪（A 類）：直接寫和開 App 救回這一段。
 *
 * 全部走正式的入口照情境跑（真的 AzuSafeWrite.direct 寫、中途丟 [Killed] 模擬行程被砍掉、真的 AzuDirectJournal 從資料夾重新讀、
 * 真的 AzuDirectRecover.recover 救回；只有打開、讀、匯出、時間換成假的），不比對原始碼——
 * 只有接到 Android 的那幾行（EditActivity、AzuTempFiles、AzuDirectRecover.run）單元測試跑不到，另外用原始碼釘住接線。
 * - Claude 小 1：寫完讀回確認那一次剛好讀失敗，不能把寫好的新內容放回舊版。
 * - Claude 小 2：救回的期間，每一張等著救回的照片都拿著操作鎖。
 * - Claude 小 5：讀不懂的紀錄改名留著、告訴使用者；列不出紀錄資料夾時，救援資料夾、暫存區裡的檔一個都不動。
 * - Codex 第 19 項：這次編輯的結果匯不出去，紀錄留著，下次只補那一份（檔名、修改時間、拍攝時間都還在）。
 * - Codex 第 14 項：存回網址的目標也記寫入前的拍攝時間。
 */
class AzuDirectRound8Test {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L

    private lateinit var journalDir: File

    /** 行程被砍掉（不是一般的錯誤：AzuSafeWrite 不會接住它、不會放回） */
    private class Killed : Error()

    private val original = ByteArray(64) { (it * 3).toByte() }
    private val edited = ByteArray(80) { (it * 7 + 1).toByte() }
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

    /** 寫進 [limit] 個位元組之後行程就被砍掉 */
    private fun killedAfter(f: File, limit: Long): OutputStream = object : OutputStream() {
        val o = FileOutputStream(f)
        var n = 0L

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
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
        open: () -> OutputStream? = { FileOutputStream(f) },
        read: () -> InputStream? = { if (f.isFile) f.inputStream() else null },
        timeOf: () -> Long = { f.lastModified() },
        takenOf: () -> String = { AzuDirectJournal.NO_TAKEN },
    ) = AzuSafeWrite.DirectTarget(
        file = f, uri = null, name = f.name,
        presence = { if (f.exists()) AzuSafeWrite.Presence.HAS else AzuSafeWrite.Presence.NONE },
        open = open, read = read,
        timeOf = timeOf, setTime = { AzuSafeWrite.setTimeChecked(f, it) }, discard = { f.delete() }, takenOf = takenOf,
    )

    private fun write(t: AzuSafeWrite.DirectTarget, bytes: ByteArray = edited) =
        AzuSafeWrite.direct(t, stage(), rescue(), verify = { true }) { it.write(bytes); true }

    private fun writeAndDie(t: AzuSafeWrite.DirectTarget, bytes: ByteArray = edited) {
        try {
            AzuSafeWrite.direct(t, stage(), rescue(), verify = { true }) { it.write(bytes); true }
        } catch (e: Killed) {
            return
        }
        throw AssertionError("應該在寫的中途被砍掉")
    }

    private var opens = 0
    private val requests = ArrayList<AzuRescueCopy.Request>()

    /** 重開 App：紀錄從資料夾重新讀進來，用新的行程代號救回 */
    private fun relaunch(
        exportWorks: (AzuRescueCopy.Request) -> Boolean = { true },
        now: Long = System.currentTimeMillis(),
        open: (File) -> OutputStream? = { FileOutputStream(it) },
        onRead: (AzuDirectJournal.Entry) -> Unit = {},
        journal: File = journalDir,
    ): AzuDirectRecover.Done {
        AzuDirectJournal.resetForTest(journal)
        opens = 0
        requests.clear()
        val io = AzuDirectRecover.Io(
            read = { e ->
                onRead(e)
                File(e.target).takeIf { it.isFile }?.inputStream()
            },
            open = { e ->
                opens++
                open(File(e.target))
            },
            discard = { e -> File(e.target).delete() },
            timeOf = { e -> File(e.target).lastModified() },
            setTime = { e, t -> AzuSafeWrite.setTimeChecked(File(e.target), t) },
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
        )
        return AzuDirectRecover.recover(AzuDirectJournal.all(), "next-launch", rescue(), io, now)
    }

    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    // ---------------------------------------------------------------- Claude 小 1：讀回確認剛好讀失敗

    /** 打開之後第一次讀失敗（[how]：回傳 null、或丟例外），之後都正常——就是「寫完讀回確認的那一次」 */
    private fun readFailsOnceAfterOpen(f: File, how: String): AzuSafeWrite.DirectTarget {
        val justOpened = AtomicBoolean(false)
        return target(
            f,
            open = {
                justOpened.set(true)
                FileOutputStream(f)
            },
            read = {
                if (justOpened.compareAndSet(true, false)) {
                    if (how == "throws") throw IOException("讀回的時候剛好斷線") else null
                } else if (f.isFile) {
                    f.inputStream()
                } else {
                    null
                }
            },
        )
    }

    @Test
    fun readBackFailsOnce_butTheWholeNewContentIsThere_isSaved_notPutBack() {
        // 原本：讀回確認失敗 → 再讀一次，讀到的是整份新內容 →「是這次要寫的內容的開頭一段（或整份）」成立 → 拿寫入前的版本蓋回去、回報沒存成。
        // 使用者的這次編輯就不見了
        for (how in listOf("null", "throws")) {
            val f = photo("IMG_$how.jpg")
            val r = write(readFailsOnceAfterOpen(f, how))
            assertTrue("$how：整份寫進去了，要算存好", r.ok)
            assertArrayEquals("$how：照片是新內容，沒被放回舊的", edited, f.readBytes())
            assertTrue(r.timeKept)
            assertEquals("修改時間照規則：寫入前 + 1 秒", t0 + 1000L, f.lastModified())
            assertTrue("處理中紀錄收掉了", AzuDirectJournal.all().isEmpty())
            assertTrue("寫入前的版本、暫存檔都收掉了", rescue().listFiles().isNullOrEmpty() && stage().listFiles().isNullOrEmpty())
        }
    }

    @Test
    fun readBackFailsOnce_andOnlyPartOfItIsThere_isStillPutBack() {
        // 沒有因此放寬：抄的時候沒出錯、可是實際只進去前面一段（提供者默默截斷），讀回又剛好失敗——第二次讀到的不是整份，照舊放回
        val f = photo()
        val justOpened = AtomicBoolean(false)
        var n = 0
        val t = target(
            f,
            open = {
                justOpened.set(true)
                if (n++ == 0) {
                    object : OutputStream() {
                        val o = FileOutputStream(f)
                        var wrote = 0

                        override fun write(b: Int) {
                            if (wrote++ < 30) o.write(b)
                        }

                        override fun close() = o.close()
                    }
                } else {
                    FileOutputStream(f)
                }
            },
            read = {
                if (justOpened.compareAndSet(true, false) && n == 1) null else if (f.isFile) f.inputStream() else null
            },
        )
        val r = write(t)
        assertFalse(r.ok)
        assertTrue("放回原樣了", r.putBack)
        assertArrayEquals(original, f.readBytes())
        assertEquals(t0, f.lastModified())
    }

    @Test
    fun readBackFailsOnce_andTheFileIsStillChanging_isNotCountedAsSaved_andNotTouched() {
        // 第二次讀到整份新內容，可是讀的前後修改時間不一樣（有人正在動它）：不能當成確認過；也證明不了還停在這次寫的樣子，不碰它，兩份都留著
        val f = photo()
        val justOpened = AtomicBoolean(false)
        var opened = false
        var ticks = 0L
        val t = target(
            f,
            open = {
                justOpened.set(true)
                opened = true
                FileOutputStream(f)
            },
            read = { if (justOpened.compareAndSet(true, false)) null else if (f.isFile) f.inputStream() else null },
            // 打開之後每問一次時間都不一樣
            timeOf = { if (opened) f.lastModified() + 1000L * (++ticks) else f.lastModified() },
        )
        val r = write(t)
        assertFalse(r.ok)
        assertEquals(AzuSafeWrite.Direct.RESCUED, r.direct)
        assertArrayEquals("沒有被放回舊的（不碰）", edited, f.readBytes())
        assertTrue("寫入前的版本留著", rescue().listFiles()!!.any { it.name.startsWith("before-") && it.readBytes().contentEquals(original) })
    }

    // ---------------------------------------------------------------- Claude 小 2：救回期間拿著操作鎖

    @Test
    fun recovery_holdsTheOperationLockOfEveryPhotoStillWaiting_untilAllAreDone() {
        // 兩張都寫到一半被砍掉。重開 App 救回：正在處理第一筆的時候，使用者去動「還沒輪到的那一張」（編輯、縮小都會先拿它的操作鎖）。
        // 原本救回只拿寫入鎖：這時候操作馬上就開始了，原圖備份會備到寫到一半的那一份。現在要等救回全部做完
        val a = photo("IMG_A.jpg")
        val b = photo("IMG_B.jpg")
        writeAndDie(target(a, open = { killedAfter(a, 20) }))
        writeAndDie(target(b, open = { killedAfter(b, 20) }))
        val started = CountDownLatch(1)
        val ran = AtomicBoolean(false)
        var sawHalfWritten: Boolean? = null
        var probe: Thread? = null
        var ranWhileRecovering: Boolean? = null
        val done = relaunch(onRead = { e ->
            if (probe == null) {
                // 第一筆正在處理：另一張（還沒輪到）是哪一張
                val waiting = if (File(e.target).name == a.name) b else a
                probe = Thread {
                    started.countDown()
                    AzuPhotoOp.run(waiting.path) {
                        // 使用者的操作真的開始的時候，這張是什麼樣子
                        sawHalfWritten = !waiting.readBytes().contentEquals(original)
                        ran.set(true)
                    }
                }.also { it.start() }
                assertTrue(started.await(5, TimeUnit.SECONDS))
                Thread.sleep(300L)
                ranWhileRecovering = ran.get()
            }
        })
        probe!!.join(5000L)
        assertEquals("救回還沒做完，還沒輪到的那一張不能被別的操作插隊", false, ranWhileRecovering)
        assertTrue("救回做完就輪到它", ran.get())
        assertEquals("輪到的時候看到的已經是放回去的原樣", false, sawHalfWritten)
        assertEquals(2, done.restored)
        assertArrayEquals(original, a.readBytes())
        assertArrayEquals(original, b.readBytes())
    }

    @Test
    fun recovery_takesTheLockUnderTheSameKeyTheEditorUses() {
        // 鍵是「對得回實際路徑就用路徑，對不回來用網址」——跟 EditActivity.saveBitmapToContentUri 一樣，才排得到同一隊
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        AzuDirectJournal.resetForTest(journalDir)
        val keyed = File(tmp.root, "實際路徑.jpg").path
        var heldKeyed: Boolean? = null
        var heldTarget: Boolean? = null
        val io = AzuDirectRecover.Io(
            read = { e ->
                heldKeyed = AzuPhotoOp.holds(listOf(keyed))
                heldTarget = AzuPhotoOp.holds(listOf(e.target))
                File(e.target).inputStream()
            },
            open = { e -> FileOutputStream(File(e.target)) },
            discard = {},
            timeOf = { e -> File(e.target).lastModified() },
            setTime = { e, t -> AzuSafeWrite.setTimeChecked(File(e.target), t) },
            export = { null },
        )
        AzuDirectRecover.recover(AzuDirectJournal.all(), "next-launch", rescue(), io, opKeyOf = { keyed })
        assertEquals(true, heldKeyed)
        assertEquals("沒指定的時候才用目標本身", false, heldTarget)
        assertFalse("做完就放掉", AzuPhotoOp.holds(listOf(keyed)))
        // 正式程式給的鍵
        val run = code("azu/AzuDirectRecover.kt").substringAfter("fun run(context: Context): Done {").substringBefore("\n    /**")
        assertTrue(run.contains("opKeyOf = { e -> pathOf(e) ?: e.target },"))
        assertTrue(run.contains("inLock = { e, block -> AzuSafeWrite.withDirectLock(AzuSafeWrite.directKey(pathOf(e), e.target), block) },"))
        val editor = code("activities/EditActivity.kt").substringAfter("private fun saveBitmapToContentUri(").substringBefore("private fun azuUriPresence(")
        assertTrue(editor.contains("val opKey = listOf(lockPath ?: uri.toString())"))
    }

    @Test
    fun recovery_doesNotLockWhatThisProcessIsWritingItself() {
        // 這個行程自己正在寫的那一筆不歸救回管，也不能去拿它的操作鎖（寫的人自己拿著，會互相等）
        val f = photo()
        var seen: List<AzuDirectJournal.Entry> = emptyList()
        var keysAsked = 0
        val r = write(target(f, open = {
            seen = AzuDirectJournal.all()
            val io = AzuDirectRecover.Io(
                read = { null }, open = { null }, discard = {}, timeOf = { 0L }, setTime = { _, _ -> false }, export = { null },
            )
            AzuDirectRecover.recover(seen, AzuSafeWrite.processToken, rescue(), io, opKeyOf = { keysAsked++; it.target })
            FileOutputStream(f)
        }))
        assertTrue(r.ok)
        assertEquals(1, seen.size)
        assertEquals(0, keysAsked)
    }

    // ---------------------------------------------------------------- Claude 小 5：讀不懂的紀錄、列不出紀錄資料夾

    @Test
    fun unreadableRecord_isKeptUnderAnotherName_andReportedOnce() {
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val good = journalDir.listFiles()!!.single { it.name.endsWith(".rec") }
        val bad = File(journalDir, "壞掉的那一筆.rec").apply { writeText("這不是紀錄") }
        // 重開 App
        AzuDirectJournal.resetForTest(journalDir)
        assertEquals("讀得懂的照常讀進來", 1, AzuDirectJournal.all().size)
        assertTrue(good.isFile)
        assertFalse("讀不懂的不再用原本的名字（下次不會再讀它）", bad.exists())
        val kept = File(journalDir, bad.name + AzuDirectJournal.BAD_SUFFIX)
        assertEquals("內容原封不動留著", "這不是紀錄", kept.readText())
        assertTrue("資料夾列得出來：其他檔照常判斷", AzuDirectJournal.listed())
        assertEquals("有 1 筆要告訴使用者", 1, AzuDirectJournal.takeUnreadable())
        assertEquals("說過就不再說", 0, AzuDirectJournal.takeUnreadable())
        // 再下一次開 App：留著的那份不再算一次
        AzuDirectJournal.resetForTest(journalDir)
        assertEquals(0, AzuDirectJournal.takeUnreadable())
        assertTrue(kept.isFile)
        assertEquals(1, AzuDirectJournal.all().size)
    }

    @Test
    fun recordFileThatCannotBeReadAtAll_isLeftAlone_andEverythingStaysProtected() {
        // 檔在、可是讀不出來（這裡用同名的資料夾模擬儲存裝置出錯）：不是「讀不懂」，不能改名丟一邊；這次當成不知道它指著哪些檔
        val unreadable = File(journalDir, "讀不出來.rec").apply { mkdirs() }
        AzuDirectJournal.resetForTest(journalDir)
        assertFalse(AzuDirectJournal.listed())
        assertTrue(unreadable.isDirectory)
        assertEquals(0, AzuDirectJournal.takeUnreadable())
        assertTrue(AzuDirectJournal.uses(File(rescue(), "before-隨便.jpg")))
    }

    /** 列不出檔案的紀錄資料夾 */
    private fun unlistable(dir: File): File = object : File(dir.path) {
        override fun listFiles(): Array<File>? = null
    }

    @Test
    fun journalFolderCannotBeListed_nothingInTheRescueOrStageFolderIsTreatedAsUnused() {
        // 寫到一半被砍掉：寫入前的版本在救援資料夾、這次要寫的在暫存區，都有紀錄指著
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }))
        val before = rescue().listFiles()!!.single { it.name.startsWith("before-") }
        val staged = stage().listFiles()!!.single()
        val long = System.currentTimeMillis() + 3 * 60 * 60 * 1000L
        // 重開 App，這次紀錄資料夾列不出檔案。原本：靜靜當成「一筆紀錄都沒有」→ 寫入前的版本被當成沒人要的救援檔，用時間當檔名匯出後刪掉；
        // 暫存區那份放超過 1 小時就清掉。下次資料夾讀得到了，紀錄還在，可是它要的兩份都沒了（照片還停在寫到一半）
        val done = relaunch(now = long, journal = unlistable(journalDir))
        assertFalse(AzuDirectJournal.listed())
        assertTrue("沒有東西被匯出", requests.isEmpty())
        assertEquals(0, done.exported)
        AzuSafeWrite.cleanupDirectStage(stage(), long)
        assertArrayEquals("寫入前的版本還在 App 裡", original, before.readBytes())
        assertArrayEquals("這次要寫的那份也還在", edited, staged.readBytes())
        assertArrayEquals("照片沒被動", edited.copyOf(20), f.readBytes())
        // 之後讀得到了：照紀錄把照片放回原樣
        val later = relaunch()
        assertTrue(AzuDirectJournal.listed())
        assertEquals(1, later.restored)
        assertArrayEquals(original, f.readBytes())
        assertEquals(t0, f.lastModified())
    }

    @Test
    fun withTheJournalReadable_leftoversWithoutARecordAreStillExported() {
        // 對照組：紀錄讀得到的時候，沒有紀錄指著的舊救援檔照常匯出後才刪（上面那個測試不是靠「什麼都不做」過的）
        rescue().mkdirs()
        val old = File(rescue(), "before-old.jpg").apply {
            writeBytes(original)
            setLastModified(t0)
        }
        val done = relaunch()
        assertTrue(AzuDirectJournal.listed())
        assertEquals(1, done.exported)
        assertFalse(old.exists())
    }

    @Test
    fun unreadableRecords_areTold_andTheTextExistsInBothLanguages() {
        val temp = code("azu/AzuTempFiles.kt")
        val tell = temp.substringAfter("val unreadable = AzuDirectJournal.takeUnreadable()").substringBefore("} catch")
        assertTrue(tell.contains("if (unreadable > 0) AzuNotice.postImportant(app.getString(R.string.azu_direct_record_unreadable, unreadable, AzuRescueExport.shownPath))"))
        assertTrue("通知的存檔位置設定好之後才說", temp.indexOf("AzuNotice.init(") in 0 until temp.indexOf("AzuDirectJournal.takeUnreadable()"))
        assertTrue("救回之前就說", temp.indexOf("AzuDirectJournal.takeUnreadable()") < temp.indexOf("AzuDirectRecover.run(app)"))
        for (lang in listOf("values", "values-zh-rTW")) {
            val xml = File(root, "res/$lang/azu_strings.xml").readText()
            for ((name, args) in listOf(
                "azu_direct_record_unreadable" to listOf("%1\$d", "%2\$s"),
                "azu_direct_recovered_edited_waiting" to listOf("%1\$d", "%2\$s"),
                "azu_direct_saf_set_aside" to listOf("%1\$s", "%2\$s", "%3\$s"),
                "azu_direct_saf_set_aside_edited" to listOf("%1\$s"),
            )) {
                val body = Regex("<string name=\"$name\">(.*?)</string>").find(xml)?.groupValues?.get(1) ?: throw AssertionError("$lang 沒有字串 $name")
                assertEquals("$lang $name", args, Regex("%\\d\\$[ds]").findAll(body).map { it.value }.toList().sorted())
            }
        }
    }

    // ---------------------------------------------------------------- Codex 第 19 項：編輯結果匯不出去，紀錄留著

    /** 寫入前媒體庫的拍攝時間（記進紀錄的寫法） */
    private val takenBefore = AzuDirectJournal.takenCode(AzuTakenKeep.Taken.Value(t0 - 5000L))

    @Test
    fun editedResultNotExported_theRecordStays_andTheNextLaunchFinishesOnlyThatCopy() {
        val f = photo()
        writeAndDie(target(f, open = { killedAfter(f, 20) }, takenOf = { takenBefore }))
        // 第一次重開：照片打不開（放不回去）→ 寫入前的版本匯出了；「-編輯後」那份這次匯不出去
        val first = relaunch(open = { null }, exportWorks = { !it.name.contains("編輯後") })
        assertEquals(1, first.exported)
        assertEquals(0, first.edited)
        assertEquals(1, first.editedWaiting)
        assertEquals(0, first.waiting)
        assertTrue(AzuDirectRecover.tell(first).any { it.tell == AzuDirectRecover.Tell.EDITED_WAITING && it.count == 1 })
        assertArrayEquals(original, File(exported, f.name).readBytes())
        // 原本：紀錄拿掉，這一份變成沒有紀錄的救援檔。現在紀錄留著，記成「只差這一份」
        val e = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.EDITED, e.phase)
        assertEquals("寫入前那份已經處理好，不再指著它", "", e.before)
        assertEquals(f.name, e.name)
        assertEquals(t0 + 1000L, e.newTime)
        assertEquals(takenBefore, e.taken)
        val kept = rescue().listFiles()!!.single()
        assertTrue("搬進救援資料夾等下次（暫存區會被系統清）", kept.name.startsWith("after-"))
        assertArrayEquals(edited, kept.readBytes())
        assertTrue(stage().listFiles().isNullOrEmpty())
        // 放了很久、還是匯不出去：不會被當成沒人要的救援檔（用時間當檔名）拿去匯出，也不會被清掉
        val long = System.currentTimeMillis() + 3 * 60 * 60 * 1000L
        val second = relaunch(now = long, exportWorks = { false })
        assertEquals(listOf("IMG_K-編輯後.jpg"), requests.map { it.name })
        assertEquals(1, second.editedWaiting)
        assertEquals(0, second.exported + second.edited + second.waiting)
        AzuSafeWrite.cleanupDirectStage(stage(), long)
        assertArrayEquals(edited, kept.readBytes())
        assertEquals(1, AzuDirectJournal.all().size)
        // 匯得出去了：只補這一份，檔名、修改時間、拍攝時間都照紀錄；照片完全不碰
        val third = relaunch(now = long)
        assertEquals(0, opens)
        assertEquals(1, requests.size)
        assertEquals("IMG_K-編輯後.jpg", requests[0].name)
        assertEquals("修改時間 = 寫入前 + 1 秒", t0 + 1000L, requests[0].time)
        assertEquals("帶著寫入前的拍攝時間", takenBefore, requests[0].taken)
        assertEquals(1, third.edited)
        assertEquals(0, third.exported + third.editedWaiting)
        assertTrue(third.touched.isEmpty())
        assertArrayEquals(edited, File(exported, "IMG_K-編輯後.jpg").readBytes())
        assertEquals(t0 + 1000L, File(exported, "IMG_K-編輯後.jpg").lastModified())
        assertTrue("確認匯出了才收掉 App 裡那份和紀錄", AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty())
        assertArrayEquals("照片從頭到尾沒被動", edited.copyOf(20), f.readBytes())
    }

    @Test
    fun cannotPutBack_editedCopyNotExportedOnTheSpot_theRecordStaysToo() {
        // 同一件事的另一條路：寫壞了、當下就放不回去（行程還活著）。寫入前的版本當場匯出了，「-編輯後」那份匯不出去
        val got = ArrayList<AzuRescueCopy.Request>()
        AzuSafeWrite.exporter = { request ->
            got.add(request)
            if (request.name.contains("編輯後")) {
                null
            } else {
                exported.mkdirs()
                request.file.copyTo(File(exported, request.name))
                AzuRescueCopy.Result("Pictures/阿梓相簿救回", request.name)
            }
        }
        val f = photo()
        var n = 0
        val r = write(target(f, open = { if (n++ == 0) breaksAfter(f, 2) else null }, takenOf = { takenBefore }))
        assertEquals(AzuSafeWrite.Direct.RESCUED, r.direct)
        assertEquals("Pictures/阿梓相簿救回", r.exportedTo)
        assertFalse(r.editedExported)
        assertEquals(listOf(f.name, "IMG_K-編輯後.jpg"), got.map { it.name })
        val e = AzuDirectJournal.all().single()
        assertEquals(AzuDirectJournal.EDITED, e.phase)
        assertEquals("", e.before)
        assertTrue("寫入前那份匯出了才刪", rescue().listFiles()!!.none { it.name.startsWith("before-") })
        assertArrayEquals(edited, rescue().listFiles()!!.single { it.name.startsWith("after-") }.readBytes())
        // 重開 App：只補「-編輯後」那一份
        val done = relaunch()
        assertEquals(0, opens)
        assertEquals(listOf("IMG_K-編輯後.jpg"), requests.map { it.name })
        assertEquals(t0 + 1000L, requests[0].time)
        assertEquals(takenBefore, requests[0].taken)
        assertEquals(1, done.edited)
        assertTrue(AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty())
    }

    // azu27 第九輪（Codex 抽查第 2 項）改掉這一項，換成更嚴的。原本的名字是
    // editedOnlyRecord_whoseCopyIsGoneOrNoLongerTheSame_isClosedWithoutExportingAnything：那一份「不見了」和「內容不同」
    // 都要求什麼都不匯出、檔和紀錄清空。「內容不同」那一半就是抽查指出的問題本身（唯一的一份被直接刪掉，而且一時讀不到的也被算成內容不同）。
    // 現在：不見了的照舊收掉；內容不同的照舊不能冒充成編輯的結果（「-編輯後」這個檔名不准出現），但也不准直接刪——
    // 要照現況另存成標明的檔名，確認匯出了才收掉。讀不到、匯不出去時要留著的部分在 AzuDirectRound9Test
    @Test
    fun editedOnlyRecord_whoseCopyIsGone_isClosed_andOneThatNoLongerMatches_isSetAsideNotDeleted() {
        for (how in listOf("gone", "changed")) {
            val f = photo("IMG_$how.jpg")
            writeAndDie(target(f, open = { killedAfter(f, 20) }))
            relaunch(open = { null }, exportWorks = { !it.name.contains("編輯後") })
            val kept = rescue().listFiles()!!.single { it.name.startsWith("after-") }
            if (how == "gone") kept.delete() else kept.writeBytes(other)
            val done = relaunch()
            assertTrue("$how：壞掉的、不見的不能當成編輯的結果交出去", requests.none { it.name == "IMG_$how-編輯後.jpg" })
            assertEquals(0, done.edited + done.exported + done.editedWaiting)
            if (how == "gone") {
                assertTrue(requests.isEmpty())
                assertEquals(0, done.editedDamaged)
            } else {
                assertEquals(listOf("IMG_$how-編輯後-可能不完整.jpg"), requests.map { it.name })
                assertEquals(1, done.editedDamaged)
                assertArrayEquals("內容不同的那一份原封不動另存出來，沒有被刪掉", other, File(exported, "IMG_$how-編輯後-可能不完整.jpg").readBytes())
            }
            assertTrue(AzuDirectJournal.all().isEmpty() && rescue().listFiles().isNullOrEmpty())
        }
    }

    @Test
    fun editedOnlyRecord_survivesBeingWrittenAndReadBack() {
        val e = AzuDirectJournal.Entry(
            "op-e", "/sdcard/DCIM/a.jpg", false, "a.jpg", "/files/azu_rescue/before-x", 64L, "aa", t0,
            "/cache/azu_direct/x.jpg", false, 80L, "bb", t0 + 1000L, "行程", 5L, taken = takenBefore,
        )
        val only = AzuDirectJournal.editedOnly(e)
        assertEquals(AzuDirectJournal.EDITED, only.phase)
        assertEquals(listOf("", 0L, ""), listOf(only.before, only.beforeSize, only.beforeSha))
        assertEquals(listOf(e.stage, e.name, e.newTime, e.newSize, e.newSha, e.taken, e.op), listOf(only.stage, only.name, only.newTime, only.newSize, only.newSha, only.taken, only.op))
        assertFalse("不是「只差修改時間」的那種", only.timeOnly)
        assertEquals(only, AzuDirectJournal.Entry.decode(only.encode()))
        assertNull("這種紀錄一定要有暫存檔路徑", AzuDirectJournal.Entry.decode(only.copy(stage = "").encode()))
        // 有這種紀錄指著的檔（暫存區原位、搬進救援資料夾之後的名字）都算還有人用
        assertTrue(AzuDirectJournal.put(only))
        assertTrue(AzuDirectJournal.uses(File("/cache/azu_direct/x.jpg")))
        assertTrue(AzuDirectJournal.uses(File(rescue(), "after-x.jpg")))
        assertFalse(AzuDirectJournal.uses(File("/files/azu_rescue/before-x")))
    }

    // ---------------------------------------------------------------- Codex 第 14 項：網址目標也記寫入前的拍攝時間

    @Test
    fun uriTarget_carriesTheTakenTimeToBothRescuedCopies() {
        val got = ArrayList<AzuRescueCopy.Request>()
        AzuSafeWrite.exporter = { request ->
            got.add(request)
            exported.mkdirs()
            request.file.copyTo(File(exported, request.name))
            AzuRescueCopy.Result("Pictures/阿梓相簿救回", request.name)
        }
        val f = photo()
        var n = 0
        val probed = ArrayList<String>()
        // 跟 EditActivity 存回網址時組的一樣：沒有檔案、只有網址；網址對得回實際路徑
        val t = AzuSafeWrite.DirectTarget(
            file = null, uri = "content://media/external/images/media/7", name = f.name,
            presence = { AzuSafeWrite.Presence.HAS },
            open = { if (n++ == 0) breaksAfter(f, 2) else null },
            read = { f.inputStream() },
            timeOf = { f.lastModified() },
            setTime = { AzuSafeWrite.setTimeChecked(f, it) },
            lockPath = f.path,
            takenOf = { AzuDirectJournal.takenCodeFor(f.path) { path -> probed.add(path); AzuTakenKeep.Taken.Value(t0 - 5000L) } },
        )
        val r = AzuSafeWrite.direct(t, stage(), rescue(), verify = { true }) { it.write(edited); true }
        assertEquals(AzuSafeWrite.Direct.RESCUED, r.direct)
        assertEquals(listOf(f.path), probed)
        assertEquals(listOf(f.name, "IMG_K-編輯後.jpg"), got.map { it.name })
        assertEquals("兩份都帶著寫入前的拍攝時間", listOf(takenBefore, takenBefore), got.map { it.taken })
        // 對不回實際路徑的（別家提供者的網址）：媒體庫沒有對得上的那一筆，不查、沒有值可記
        assertEquals(AzuDirectJournal.NO_TAKEN, AzuDirectJournal.takenCodeFor(null) { throw AssertionError("不該查") })
        // 正式程式（單元測試跑不到 EditActivity）：組網址目標的地方有接上
        val editor = code("activities/EditActivity.kt").substringAfter("private fun saveBitmapToContentUri(").substringBefore("private fun azuUriPresence(")
        val made = editor.substringAfter("val target = AzuSafeWrite.DirectTarget(").substringBefore("val staged: File = encoded")
        assertTrue(made.contains("file = null, uri = uri.toString(),"))
        assertTrue(made.contains("org.fossify.gallery.azu.AzuDirectJournal.takenCodeFor(lockPath) { path -> org.fossify.commons.helpers.AzuTakenKeep.before(this, path) }"))
        assertNotNull(Regex("""takenOf = \{\s+org\.fossify\.gallery\.azu\.AzuDirectJournal\.takenCodeFor\(lockPath\)""").find(made))
    }
}
