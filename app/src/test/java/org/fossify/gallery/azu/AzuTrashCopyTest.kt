package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.gallery.azu.AzuTrashCopy.One
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * azu27 第七輪（原則 1、5、7；Codex 第 13、23 項）：丟進回收桶「抄一張」那一步的行為測試。
 * 真的建檔、真的抄；媒體庫、資料庫、處理中紀錄用假的，記下每一步有沒有做、照什麼順序做。
 *
 * 這裡取代了原本幾個「比對 movePathsInRecycleBin 程式碼字串」的檢查（不准用覆蓋模式、半份要刪掉、兩個分支都要記拍攝時間…）：
 * 那些只能證明某一行字還在，這裡是真的跑一次看結果。
 */
class AzuTrashCopyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val steps = ArrayList<String>()
    private var takenOk = true
    private var journalOk = true
    private var rowError: Exception? = null
    private var syncError: IOException? = null
    private var readBack: ((File) -> String?)? = null
    private var open: ((String) -> InputStream?)? = null
    private var stat: ((String) -> AzuTrashBatch.Stat?)? = null
    private var journaled: AzuTrashBatch.Copied? = null

    private fun realStat(path: String) = File(path).takeIf { it.isFile }?.let { AzuTrashBatch.Stat(it.length(), it.lastModified()) }

    private fun io() = AzuTrashCopy.Io(
        stat = { p -> stat?.invoke(p) ?: if (stat == null) realStat(p) else null },
        open = { p -> if (open == null) File(p).inputStream() else open!!.invoke(p) },
        putTaken = { _, trash, _ -> steps.add("taken"); assertTrue("記拍攝時間的時候回收桶那份已經抄好了", trash.isFile); takenOk },
        removeTaken = { _, _ -> steps.add("untaken") },
        journal = { c -> steps.add("journal"); journaled = c; journalOk },
        unjournal = { steps.add("unjournal") },
        moveRow = { _, _, _ -> steps.add("row"); rowError?.let { throw it } },
        restoreRow = { steps.add("unrow") },
        sync = { out -> steps.add("sync"); syncError?.let { throw it }; out.fd.sync() },
        readBack = { f -> steps.add("readback"); if (readBack == null) AzuHash.sha256({ f.inputStream() }) else readBack!!.invoke(f) },
    )

    private fun photo(bytes: ByteArray, modified: Long = 1_690_000_000_000L): File =
        File(tmp.root, "sd/DCIM/a.jpg").apply { parentFile!!.mkdirs(); writeBytes(bytes); setLastModified(modified) }

    private fun trashFile() = File(tmp.root, "files/storage/emulated/0/DCIM/a.jpg")

    private fun run(src: File, trash: File = trashFile()) = AzuTrashCopy.one(src.path, trash, "op-1", io())

    @Test
    fun copies_verifies_thenRecordsInOrder() {
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        val src = photo(bytes)
        val trash = trashFile()
        val one = run(src)
        assertTrue(one is One.Done)
        val c = (one as One.Done).copied
        assertArrayEquals("回收桶那份跟原檔一模一樣", bytes, trash.readBytes())
        assertEquals("修改時間跟原檔一樣（還原時才回得到原本的日期）", 1_690_000_000_000L, trash.lastModified())
        assertEquals(AzuTrashBatch.Copied(src.path, trash.path, 200_000L, 1_690_000_000_000L, "op-1", AzuHash.sha256(bytes)), c)
        assertEquals("處理中紀錄記的就是這一筆（帶雜湊）", c, journaled)
        // 先確定寫到儲存裝置上、讀回來驗過，才記拍攝時間 → 處理中紀錄 → 資料庫
        assertEquals(listOf("sync", "readback", "taken", "journal", "row"), steps)
        assertArrayEquals("原檔不動", bytes, src.readBytes())
        assertEquals(1_690_000_000_000L, src.lastModified())
    }

    @Test
    fun emptyFile_isCopiedToo() {
        val src = photo(ByteArray(0))
        val one = run(src)
        assertTrue(one is One.Done)
        assertEquals(0L, trashFile().length())
        assertEquals(AzuHash.sha256(ByteArray(0)), (one as One.Done).copied.sha)
    }

    @Test
    fun neverOverwritesWhatIsAlreadyThere() {
        val src = photo(ByteArray(100) { 1 })
        // 回收桶那個位置已經有別的東西（舊檔應該先被移開；沒移開就是出事了）
        val trash = trashFile().apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(9, 9, 9)) }
        val one = run(src)
        assertTrue("寧可失敗也不蓋掉", one is One.Broke)
        assertTrue((one as One.Broke).error is FileAlreadyExistsException)
        assertArrayEquals("原本在那裡的不動（也不能當成自己建的刪掉）", byteArrayOf(9, 9, 9), trash.readBytes())
        assertTrue("什麼紀錄都沒寫", steps.isEmpty())
        assertTrue(src.isFile)
    }

    @Test
    fun originalUnreadable_nothingIsCreated() {
        val src = File(tmp.root, "sd/DCIM/沒有這張.jpg")
        val one = run(src)
        assertTrue(one is One.Stopped)
        assertFalse(trashFile().exists())
        assertTrue(steps.isEmpty())
        // 查得到大小、可是打不開
        val real = photo(ByteArray(10) { 1 })
        open = { null }
        val two = run(real)
        assertTrue(two is One.Broke)
        assertFalse("剛建的空檔要拿掉", trashFile().exists())
        assertTrue(steps.isEmpty())
    }

    /** 讀到一半斷掉、讀不動（一直回 0）：半份不能留在回收桶，也不能當成抄好 */
    @Test
    fun readBreaksOrStallsHalfway_theHalfCopyIsRemoved() {
        val src = photo(ByteArray(300_000) { 3 })
        for (mode in listOf("斷掉", "讀不動")) {
            steps.clear()
            open = { p ->
                object : InputStream() {
                    private val inner = File(p).inputStream()
                    private var read = 0
                    override fun read(): Int = throw UnsupportedOperationException()
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (read >= 100_000) {
                            if (mode == "斷掉") throw IOException("讀到一半斷掉")
                            return 0
                        }
                        val n = inner.read(b, off, minOf(len, 50_000))
                        if (n > 0) read += n
                        return n
                    }

                    override fun close() = inner.close()
                }
            }
            val one = run(src)
            assertTrue(mode, one is One.Broke)
            assertFalse("$mode：半份要拿掉", trashFile().exists())
            assertTrue("$mode：什麼紀錄都沒寫", steps.none { it in listOf("taken", "journal", "row") })
            assertEquals(300_000L, src.length())
        }
    }

    @Test
    fun cannotBeForcedToDisk_notCounted() {
        val src = photo(ByteArray(1000) { 3 })
        syncError = IOException("寫不到儲存裝置上")
        val one = run(src)
        assertTrue(one is One.Broke)
        assertFalse(trashFile().exists())
        assertEquals(listOf("sync"), steps)
    }

    /** 抄的時候原檔被別的程式改了（大小或修改時間變了）：抄到的可能是新舊混在一起的內容，不算抄好 */
    @Test
    fun originalChangedWhileCopying_isRolledBack() {
        val src = photo(ByteArray(1000) { 3 })
        // 修改時間變了
        var calls = 0
        stat = { p -> realStat(p)?.let { if (++calls >= 2) it.copy(modified = it.modified + 1000L) else it } }
        assertTrue(run(src) is One.Stopped)
        assertFalse(trashFile().exists())
        assertTrue(steps.none { it in listOf("taken", "journal", "row") })
        // 抄的時候變長了（抄到的比一開始看到的多）
        steps.clear()
        stat = { AzuTrashBatch.Stat(999L, 1_690_000_000_000L) }
        assertTrue(run(src) is One.Stopped)
        assertFalse(trashFile().exists())
        assertTrue(steps.none { it in listOf("readback", "taken", "journal", "row") })
        // 抄完原檔不見了
        steps.clear()
        calls = 0
        stat = { p -> if (++calls >= 2) null else realStat(p) }
        assertTrue(run(src) is One.Stopped)
        assertFalse(trashFile().exists())
    }

    /** 寫進去的跟讀到的不一樣（儲存裝置出錯）：讀回來驗不過就不算抄好 */
    @Test
    fun readBackDoesNotMatch_isRolledBack() {
        val src = photo(ByteArray(1000) { 3 })
        readBack = { AzuHash.sha256(ByteArray(1000) { 4 }) }
        assertTrue(run(src) is One.Stopped)
        assertFalse(trashFile().exists())
        assertEquals(listOf("sync", "readback"), steps)
        steps.clear()
        readBack = { null }
        assertTrue("讀不回來也不算", run(src) is One.Stopped)
        assertFalse(trashFile().exists())
    }

    /** Codex 第 13 項：拍攝時間沒有確實記下來，就不能往下走（之後原檔會被刪，還原時日期就放不回去了） */
    @Test
    fun takenNotSaved_isRolledBack_beforeAnyOtherRecord() {
        val src = photo(ByteArray(1000) { 3 })
        takenOk = false
        val one = run(src)
        assertTrue(one is One.Stopped)
        assertFalse("回收桶那份拿掉", trashFile().exists())
        assertEquals("沒記處理中、沒動資料庫；記到一半的拍攝時間清掉", listOf("sync", "readback", "taken", "untaken"), steps)
        assertTrue(src.isFile)
    }

    @Test
    fun journalNotWritten_isRolledBack() {
        val src = photo(ByteArray(1000) { 3 })
        journalOk = false
        val one = run(src)
        assertTrue(one is One.Stopped)
        assertFalse(trashFile().exists())
        assertEquals(listOf("sync", "readback", "taken", "journal", "untaken", "unjournal"), steps)
    }

    /**
     * Codex 第 23 項：處理中紀錄寫好之後資料庫出錯——原本那筆紀錄沒有人結算（同一張之後一直被擋）。
     * 現在整張撤回：資料庫改回原處、拍攝時間和處理中紀錄拿掉、回收桶那份刪掉。
     */
    @Test
    fun databaseFailsAfterTheJournal_everythingIsRolledBack() {
        val src = photo(ByteArray(1000) { 3 })
        rowError = IllegalStateException("資料庫鎖住了")
        val one = run(src)
        assertTrue(one is One.Broke)
        assertEquals("錯誤要交給外面回報", "資料庫鎖住了", (one as One.Broke).error.message)
        assertFalse(trashFile().exists())
        assertEquals(listOf("sync", "readback", "taken", "journal", "row", "unrow", "untaken", "unjournal"), steps)
        assertArrayEquals(ByteArray(1000) { 3 }, src.readBytes())
    }

    /** 撤回的每一步自己出錯，也不能讓其他步驟不做 */
    @Test
    fun rollbackStepsThatFail_doNotStopTheOthers() {
        val src = photo(ByteArray(1000) { 3 })
        val done = ArrayList<String>()
        val io = AzuTrashCopy.Io(
            stat = ::realStat,
            open = { File(it).inputStream() },
            putTaken = { _, _, _ -> true },
            removeTaken = { _, _ -> done.add("untaken"); throw IllegalStateException() },
            journal = { true },
            unjournal = { done.add("unjournal"); throw IllegalStateException() },
            moveRow = { _, _, _ -> throw IOException("x") },
            restoreRow = { done.add("unrow"); throw IllegalStateException() },
        )
        val one = AzuTrashCopy.one(src.path, trashFile(), "op-1", io)
        assertTrue(one is One.Broke)
        assertEquals(listOf("unrow", "untaken", "unjournal"), done)
        assertFalse(trashFile().exists())
    }

    /** 兩張接連丟進不同位置：互不影響；第二張失敗不會動到第一張抄好的 */
    @Test
    fun aFailedItem_doesNotTouchAnEarlierGoodOne() {
        val first = photo(ByteArray(500) { 1 })
        val firstTrash = File(tmp.root, "files/storage/emulated/0/DCIM/first.jpg")
        assertTrue(run(first, firstTrash) is One.Done)
        val second = File(tmp.root, "sd/DCIM/b.jpg").apply { writeBytes(ByteArray(500) { 2 }) }
        journalOk = false
        val secondTrash = File(tmp.root, "files/storage/emulated/0/DCIM/b.jpg")
        assertTrue(AzuTrashCopy.one(second.path, secondTrash, "op-2", io()) is One.Stopped)
        assertFalse(secondTrash.exists())
        assertArrayEquals(ByteArray(500) { 1 }, firstTrash.readBytes())
    }

    // ---------------- 接線（這幾項只能看程式碼） ----------------

    private fun code(rel: String): String {
        val roots = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery"))
        return File(roots.first { it.isDirectory }, rel).readText().replace("\r\n", "\n")
    }

    @Test
    fun theAppUsesThisForEveryItem_insideTheBinLock_afterMakingRoom() {
        val act = code("extensions/Activity.kt")
        val move = act.substringAfter("private fun BaseSimpleActivity.movePathsInRecycleBin(").substringBefore("\n}\n")
        // 抄的動作只有這一個入口（不能再有自己抄的分支）
        assertEquals(1, Regex("""AzuTrashCopy\.one\(""").findAll(act).count())
        assertFalse(move.contains("copyRecursively("))
        assertFalse(move.contains("FileOutputStream("))
        assertFalse(move.contains("copyTo("))
        // 每一張：先查得到拍攝時間、進回收桶的鎖、把那個位置空出來（舊檔移不開或還在處理中就不放），才抄
        val loop = move.substringAfter("for (source in paths) {")
        val stop = loop.indexOf("AzuTakenKeep.mustStop(takenBefore.taken(source))")
        val lock = loop.indexOf("AzuTrashLock.withLock {")
        val room = loop.indexOf("if (!room(trashFile)) return@withLock null")
        val copy = loop.indexOf("AzuTrashCopy.one(source, trashFile, op, io)")
        assertTrue(stop in 0 until lock)
        assertTrue(lock in 0 until room)
        assertTrue(room in 0 until copy)
        assertEquals("鎖只有這一個、整張都在裡面", 1, Regex("""AzuTrashLock\.withLock""").findAll(move).count())
        // 抄好的才排進「要刪原檔」的清單
        val done = loop.substringAfter("is org.fossify.gallery.azu.AzuTrashCopy.One.Done -> {").substringBefore("}")
        assertTrue(done.contains("copiedList.add(one.copied)"))
        assertEquals(1, Regex("""copiedList\.add\(""").findAll(move).count())
        // 外面的動作接的是真的那幾個
        assertTrue(move.contains("org.fossify.gallery.azu.AzuTrashTaken.put(this, trash.path, s)"))
        assertTrue(move.contains("org.fossify.gallery.azu.AzuTrashTaken.storeToSave(takenBefore.taken(source))"))
        assertTrue(move.contains("org.fossify.gallery.azu.AzuTrashLock.markPending("))
        assertTrue(move.contains("unjournal = { op -> org.fossify.gallery.azu.AzuTrashLock.clearPending(op) }"))
        assertTrue(move.contains("""mediaDB.updateDeleted("${'$'}RECYCLE_BIN${'$'}source", deletedTs, source)"""))
        assertTrue(move.contains("""restoreRow = { source -> mediaDB.updateDeleted(source, 0, "${'$'}RECYCLE_BIN${'$'}source") }"""))
        // AzuTrashCopy 自己：一定新建、絕不用附加或覆蓋的方式打開別人的檔
        val copyCode = code("azu/AzuTrashCopy.kt")
        assertTrue(copyCode.indexOf("if (!trashFile.createNewFile()) throw FileAlreadyExistsException(trashFile)") in 0 until copyCode.indexOf("FileOutputStream(trashFile)"))
        assertEquals(1, Regex("""FileOutputStream\(trashFile""").findAll(copyCode).count())
    }
}
