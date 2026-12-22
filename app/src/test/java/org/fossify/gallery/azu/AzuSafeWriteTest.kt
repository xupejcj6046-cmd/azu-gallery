package org.fossify.gallery.azu

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** 硬規則「絕對不能弄壞別人的圖片」：覆蓋寫入失敗時原檔一個位元都不能變 */
class AzuSafeWriteTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val original = ByteArray(5000) { (it * 31).toByte() }

    private fun photo(name: String = "photo.jpg"): File = tmp.newFile(name).apply {
        writeBytes(original)
        setLastModified(1556676000000L)
    }

    private fun leftovers(dir: File) = dir.listFiles()!!.filter { it.name.endsWith(".azusave.tmp") }

    /** 跟 App 一樣先指定紀錄資料夾（App 開啟時 AzuTempFiles 會呼叫）：沒有紀錄資料夾就不會寫進原檔，改用改名換上 */
    @org.junit.Before
    fun initJournal() {
        AzuSafeWrite.init(tmp.newFolder("app_files"))
    }

    @Test
    fun success_replacesContent_noTempLeft() {
        val f = photo()
        val r = AzuSafeWrite.replace(f, verify = { true }) { it.write(byteArrayOf(1, 2, 3)); true }
        assertEquals(AzuSafeWrite.Result.OK, r)
        assertArrayEquals(byteArrayOf(1, 2, 3), f.readBytes())
        assertTrue(leftovers(f.parentFile!!).isEmpty())
    }

    @Test
    fun crashWhileWriting_originalUntouched() {
        val f = photo()
        val r = AzuSafeWrite.replace(f, verify = { true }) {
            it.write(byteArrayOf(9, 9, 9))
            throw IOException("模擬寫到一半沒電")
        }
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertArrayEquals(original, f.readBytes())
        assertEquals(1556676000000L, f.lastModified())
        assertTrue(leftovers(f.parentFile!!).isEmpty())
    }

    @Test
    fun compressReturnsFalse_originalUntouched() {
        val f = photo()
        val r = AzuSafeWrite.replace(f, verify = { true }) { it.write(byteArrayOf(1)); false }
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertArrayEquals(original, f.readBytes())
    }

    @Test
    fun emptyOutput_originalUntouched() {
        val f = photo()
        val r = AzuSafeWrite.replace(f, verify = { true }) { true }
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertArrayEquals(original, f.readBytes())
    }

    @Test
    fun brokenImage_failsVerify_originalUntouched() {
        val f = photo()
        val r = AzuSafeWrite.replace(f, verify = { false }) { it.write(byteArrayOf(1, 2)); true }
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertArrayEquals(original, f.readBytes())
    }

    @Test
    fun prepareFails_originalUntouched() {
        val f = photo()
        val r = AzuSafeWrite.replace(f, verify = { true }, prepare = { false }) { it.write(byteArrayOf(1, 2)); true }
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertArrayEquals(original, f.readBytes())
    }

    @Test
    fun prepareRunsOnTempBeforeSwap() {
        val f = photo()
        var seen: String? = null
        val r = AzuSafeWrite.replace(f, verify = { true }, prepare = { t -> seen = t.name; t.appendBytes(byteArrayOf(7)); true }) {
            it.write(byteArrayOf(1)); true
        }
        assertEquals(AzuSafeWrite.Result.OK, r)
        assertTrue(seen!!, seen!!.startsWith(".photo.jpg.") && seen!!.endsWith(".azusave.tmp"))
        assertArrayEquals(byteArrayOf(1, 7), f.readBytes())
    }

    @Test
    fun chineseAndSymbolFilename_works() {
        val f = photo("貓咪 #1 (測試)&'.jpg")
        val r = AzuSafeWrite.replace(f, verify = { true }) { it.write(byteArrayOf(4)); true }
        assertEquals(AzuSafeWrite.Result.OK, r)
        assertArrayEquals(byteArrayOf(4), f.readBytes())
    }

    @Test
    fun missingFolder_reportsNoDirectAccess() {
        val f = File(tmp.root, "沒有這個資料夾/a.jpg")
        val r = AzuSafeWrite.replace(f, verify = { true }) { it.write(byteArrayOf(1)); true }
        assertEquals(AzuSafeWrite.Result.NO_DIRECT_ACCESS, r)
        assertFalse(f.exists())
    }

    // ---- 寫到一半被砍掉留下的暫存檔 ----

    @Test
    fun journal_cleanedAfterSuccessAndFailure() {
        val journal = tmp.newFolder("journal")
        AzuSafeWrite.init(journal.parentFile!!.let { File(it, "jfiles").apply { mkdirs() } })
        val f = photo()
        AzuSafeWrite.replace(f, verify = { true }) { it.write(byteArrayOf(1)); true }
        AzuSafeWrite.replace(f, verify = { true }) { throw IOException("x") }
        val dir = File(tmp.root, "jfiles/azu_safe_write")
        assertTrue((dir.listFiles() ?: emptyArray()).isEmpty())
    }

    @Test
    fun leftoverTempFromKilledApp_removedOnNextStart() {
        val files = tmp.newFolder("appfiles")
        AzuSafeWrite.init(files)
        val f = photo()
        // 模擬：寫到一半 App 被砍掉，留下暫存檔和紀錄（紀錄是 2 分鐘前的）
        val left = File(f.parentFile, ".photo.jpg.azusave.tmp").apply { writeBytes(byteArrayOf(1, 2)) }
        val entry = File(files, "azu_safe_write/x.txt").apply { parentFile!!.mkdirs(); writeText(left.absolutePath) }
        entry.setLastModified(System.currentTimeMillis() - 120_000L)
        // 不是暫存檔的路徑寫進紀錄也不能被刪
        val other = File(files, "azu_safe_write/y.txt").apply { writeText(f.absolutePath) }
        other.setLastModified(System.currentTimeMillis() - 120_000L)
        AzuSafeWrite.cleanupLeftovers()
        assertFalse(left.exists())
        assertFalse(entry.exists())
        assertArrayEquals(original, f.readBytes())
    }

    @Test
    fun recentJournalEntry_notTouched() {
        val files = tmp.newFolder("appfiles2")
        AzuSafeWrite.init(files)
        val left = File(tmp.root, ".a.jpg.azusave.tmp").apply { writeBytes(byteArrayOf(1)) }
        File(files, "azu_safe_write/z.txt").apply { parentFile!!.mkdirs(); writeText(left.absolutePath) }
        AzuSafeWrite.cleanupLeftovers()
        assertTrue(left.exists())
    }

    // ---- 格式判斷 ----

    private fun png(vararg chunks: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        for (c in chunks) {
            val data = ByteArray(if (c == "IHDR") 13 else 4)
            out.write(byteArrayOf(0, 0, 0, data.size.toByte()))
            out.write(c.toByteArray(Charsets.ISO_8859_1))
            out.write(data)
            out.write(byteArrayOf(0, 0, 0, 0))
        }
        return out.toByteArray()
    }

    private fun webp(first: String, flags: Int = 0): ByteArray {
        val b = ByteArray(40)
        "RIFF".toByteArray().copyInto(b, 0)
        b[4] = 32
        "WEBP".toByteArray().copyInto(b, 8)
        first.toByteArray().copyInto(b, 12)
        b[16] = 10
        b[20] = flags.toByte()
        return b
    }

    @Test
    fun detectsAnimatedPng() {
        assertTrue(AzuSafeWrite.isAnimatedHeader(png("IHDR", "acTL", "IDAT")))
        assertFalse(AzuSafeWrite.isAnimatedHeader(png("IHDR", "IDAT", "acTL")))
        assertFalse(AzuSafeWrite.isAnimatedHeader(png("IHDR", "IDAT")))
    }

    @Test
    fun detectsAnimatedWebpAndGif() {
        assertTrue(AzuSafeWrite.isAnimatedHeader(webp("VP8X", 0x02)))
        assertFalse(AzuSafeWrite.isAnimatedHeader(webp("VP8X", 0x10)))
        assertFalse(AzuSafeWrite.isAnimatedHeader(webp("VP8 ")))
        assertTrue(AzuSafeWrite.isAnimatedHeader("GIF89a......".toByteArray()))
    }

    @Test
    fun detectsLosslessWebp() {
        assertTrue(AzuSafeWrite.isLosslessWebpHeader(webp("VP8L")))
        assertFalse(AzuSafeWrite.isLosslessWebpHeader(webp("VP8 ")))
    }

    @Test
    fun onlySafeFormatsCanBeRewritten() {
        val dir = tmp.newFolder("fmt")
        fun f(name: String, bytes: ByteArray = byteArrayOf(1)) = File(dir, name).apply { writeBytes(bytes) }.path
        assertTrue(AzuSafeWrite.canRewriteInPlace(f("a.jpg")))
        assertTrue(AzuSafeWrite.canRewriteInPlace(f("a.JPEG")))
        assertTrue(AzuSafeWrite.canRewriteInPlace(f("a.png", png("IHDR", "IDAT"))))
        assertFalse(AzuSafeWrite.canRewriteInPlace(f("b.png", png("IHDR", "acTL", "IDAT"))))
        assertFalse(AzuSafeWrite.canRewriteInPlace(f("a.webp", webp("VP8X", 0x02))))
        assertTrue(AzuSafeWrite.canRewriteInPlace(f("b.webp", webp("VP8 "))))
        for (ext in listOf("heic", "heif", "avif", "gif", "bmp", "apng", "jxl", "dng")) {
            assertFalse(ext, AzuSafeWrite.canRewriteInPlace(f("x.$ext")))
        }
    }
    /** 會動的 PNG 前面有超過 64KB 的大區塊（例如色彩描述檔）也要認得出來 */
    @Test
    fun detectsAnimatedPngBehindBigChunk() {
        val dir = tmp.newFolder("bigpng")
        fun pngWithBigChunk(animated: Boolean): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val head = png("IHDR")
            out.write(head)
            val big = 200 * 1024
            out.write(byteArrayOf((big ushr 24).toByte(), (big ushr 16).toByte(), (big ushr 8).toByte(), big.toByte()))
            out.write("iCCP".toByteArray(Charsets.ISO_8859_1))
            out.write(ByteArray(big))
            out.write(byteArrayOf(0, 0, 0, 0))
            val rest = if (animated) png("acTL", "IDAT", "IEND") else png("IDAT", "IEND")
            out.write(rest, 8, rest.size - 8)
            return out.toByteArray()
        }
        val anim = File(dir, "a.png").apply { writeBytes(pngWithBigChunk(true)) }
        val still = File(dir, "s.png").apply { writeBytes(pngWithBigChunk(false)) }
        assertTrue(AzuSafeWrite.isAnimated(anim))
        assertFalse(AzuSafeWrite.isAnimated(still))
        assertFalse(AzuSafeWrite.canRewriteInPlace(anim.path))
        assertTrue(AzuSafeWrite.canRewriteInPlace(still.path))
    }

    // ---- 覆蓋已經存在的照片：寫進同一個檔，不改名蓋過去（Android 11 改名蓋過去後，別的 App 和相簿自己會一直讀到舊圖） ----

    @Test
    fun overwriteExisting_writesIntoSameFile() {
        val f = photo()
        // 同一個檔案的第二個名字（硬連結）：寫進原檔，兩個名字都看到新內容；改名換上一個新檔，硬連結還是舊內容
        // （注意：Windows 的 File.renameTo 不能蓋過已存在的檔，舊做法在 Windows 上也會走複製；這項在 Linux／手機上才分得出新舊做法，
        // 實機的對照靠 tools/safety-test/overwrite_check.py）
        val link = File(tmp.newFolder("links"), "same.jpg")
        java.nio.file.Files.createLink(link.toPath(), f.toPath())
        val r = AzuSafeWrite.replace(f, verify = { true }) { it.write(byteArrayOf(9, 8, 7, 6)); true }
        assertEquals(AzuSafeWrite.Result.OK, r)
        assertArrayEquals(byteArrayOf(9, 8, 7, 6), f.readBytes())
        assertArrayEquals("要寫進原本那個檔，不是換一個新檔上去", byteArrayOf(9, 8, 7, 6), link.readBytes())
        assertTrue(leftovers(f.parentFile!!).isEmpty())
    }


    @Test
    fun overwriteExisting_whileSomeoneIsReadingTheOldFile() {
        // 看圖頁的區塊解碼器會一直開著原檔；Windows 上開著的檔不能被改名蓋過，正好也驗證寫進去的做法不怕
        val f = photo()
        f.inputStream().use { reader ->
            reader.read()
            val r = AzuSafeWrite.replace(f, verify = { true }) { it.write(byteArrayOf(5, 5, 5)); true }
            assertEquals(AzuSafeWrite.Result.OK, r)
        }
        assertArrayEquals(byteArrayOf(5, 5, 5), f.readBytes())
        assertTrue(leftovers(f.parentFile!!).isEmpty())
    }

    @Test
    fun newFile_stillCreatedByRename() {
        val dir = tmp.newFolder("newfile")
        val f = File(dir, "new.jpg")
        val r = AzuSafeWrite.replace(f, verify = { true }) { it.write(byteArrayOf(1, 2)); true }
        assertEquals(AzuSafeWrite.Result.OK, r)
        assertArrayEquals(byteArrayOf(1, 2), f.readBytes())
        assertTrue(leftovers(dir).isEmpty())
    }

    @Test
    fun copyJournalCleanedAfterSuccess() {
        val files = tmp.newFolder("copyok")
        AzuSafeWrite.init(files)
        val f = photo()
        AzuSafeWrite.replace(f, verify = { true }) { it.write(byteArrayOf(4)); true }
        assertTrue((File(files, "azu_safe_write_copy").listFiles() ?: emptyArray()).isEmpty())
        assertTrue((File(files, "azu_safe_write").listFiles() ?: emptyArray()).isEmpty())
    }

    private val dateMs = 1556676000000L
    private val newContent = ByteArray(8000) { (it * 7).toByte() }

    /** 上次開 App（另一個代號）留下的「抄進原檔」紀錄 */
    private fun copyRecord(files: File, left: File, target: File, token: String = "previous-run", sha: String = AzuSafeWrite.sha256(left)): File =
        File(files, "azu_safe_write_copy/c.txt").apply {
            parentFile!!.mkdirs()
            writeText(AzuSafeWrite.CopyRecord(left, target, token, left.length(), sha, dateMs).encode())
        }

    @Test
    fun overwriteExisting_movesModifiedTimeByOneSecond() {
        AzuSafeWrite.init(tmp.newFolder("keeptime"))
        val f = photo()
        assertEquals(AzuSafeWrite.Result.OK, AzuSafeWrite.replace(f, verify = { true }) { it.write(newContent); true })
        assertArrayEquals(newContent, f.readBytes())
        assertEquals("寫進原檔後修改時間要改成原本的 + 1 秒（不能等呼叫的人，中間閃退就改不過去了）", dateMs + 1000L, f.lastModified())
    }

    @Test
    fun killedWhileWritingIntoOriginal_finishedOnNextStart() {
        val files = tmp.newFolder("copykilled")
        AzuSafeWrite.init(files)
        val f = photo()
        // 模擬：暫存檔已經確認好，抄進原檔抄到一半被砍掉（原檔只剩前 100 個位元組，修改時間變成閃退那時）
        val left = File(f.parentFile, ".photo.jpg.abc.azusave.tmp").apply { writeBytes(newContent) }
        f.writeBytes(newContent.copyOf(100))
        // 紀錄是剛剛寫的（閃退後 5 秒就重開 App）：上次開 App 留下的就馬上補，不用等 1 分鐘
        val copyEntry = copyRecord(files, left, f)
        val entry = File(files, "azu_safe_write/j.txt").apply { parentFile!!.mkdirs(); writeText(left.absolutePath) }
        entry.setLastModified(System.currentTimeMillis() - 120_000L)
        val fixed = AzuSafeWrite.cleanupLeftovers(verify = { true })
        assertArrayEquals("下次開 App 要把確認過的新內容抄完", newContent, f.readBytes())
        assertEquals("補抄完修改時間是原本的 + 1 秒", dateMs + 1000L, f.lastModified())
        assertEquals("回傳補抄過的路徑（要換縮圖鍵、重新掃描）", listOf(f.absolutePath), fixed.map { it.path })
        assertEquals("也回傳檔案該有的修改時間（檔案時間改不過去時改媒體庫用）", listOf(dateMs + 1000L), fixed.map { it.mtime })
        assertFalse(left.exists())
        assertFalse(copyEntry.exists())
        assertFalse(entry.exists())
    }

    @Test
    fun killedRightAfterCopy_onlyTimeRestored() {
        // 抄完了、還沒來得及改回修改時間就被砍：內容不用再抄，修改時間要改回去
        val files = tmp.newFolder("copydone")
        AzuSafeWrite.init(files)
        val f = photo()
        val left = File(f.parentFile, ".photo.jpg.d1.azusave.tmp").apply { writeBytes(newContent) }
        f.writeBytes(newContent)
        copyRecord(files, left, f)
        assertEquals(listOf(f.absolutePath), AzuSafeWrite.cleanupLeftovers(verify = { true }).map { it.path })
        assertEquals(dateMs + 1000L, f.lastModified())
        assertFalse(left.exists())
    }

    @Test
    fun recordStillBeingWritten_notReadAsGarbage() {
        // 紀錄先寫成 .part 再改名：開 App 的清理剛好碰到寫一半的 .part，不能當成看不懂的紀錄刪掉、也不能照做
        val files = tmp.newFolder("copypart")
        AzuSafeWrite.init(files)
        val f = photo()
        val left = File(f.parentFile, ".photo.jpg.p1.azusave.tmp").apply { writeBytes(newContent) }
        val part = File(files, "azu_safe_write_copy/c.txt.part").apply { parentFile!!.mkdirs(); writeText(left.absolutePath + "\n" + f.absolutePath) }
        assertTrue(AzuSafeWrite.cleanupLeftovers(verify = { true }).isEmpty())
        assertTrue("剛寫的 .part 留著", part.exists())
        assertArrayEquals(original, f.readBytes())
        part.setLastModified(System.currentTimeMillis() - 120_000L)
        AzuSafeWrite.cleanupLeftovers(verify = { true })
        assertFalse("放很久的 .part（寫到一半被砍）清掉", part.exists())
        assertArrayEquals(original, f.readBytes())
    }

    @Test
    fun overwriteExisting_leavesNoRecordBehind() {
        val files = tmp.newFolder("copynopart")
        AzuSafeWrite.init(files)
        val f = photo()
        assertEquals(AzuSafeWrite.Result.OK, AzuSafeWrite.replace(f, verify = { true }) { it.write(newContent); true })
        assertTrue("正式紀錄和 .part 都不能留", (File(files, "azu_safe_write_copy").listFiles() ?: emptyArray()).isEmpty())
    }

    @Test
    fun copyRecordOfThisRun_notTouched() {
        // 這次開 App 自己正在抄的（同一個代號）：不管多久以前寫的都不碰
        val files = tmp.newFolder("copymine")
        AzuSafeWrite.init(files)
        val f = photo()
        val left = File(f.parentFile, ".photo.jpg.m1.azusave.tmp").apply { writeBytes(newContent) }
        val copyEntry = copyRecord(files, left, f, token = AzuSafeWrite.processToken)
        copyEntry.setLastModified(System.currentTimeMillis() - 600_000L)
        assertTrue(AzuSafeWrite.cleanupLeftovers(verify = { true }).isEmpty())
        assertArrayEquals(original, f.readBytes())
        assertTrue(left.exists())
        assertTrue(copyEntry.exists())
    }

    @Test
    fun photoReplacedAfterCrash_newPhotoKept() {
        // 閃退之後，使用者「復原原圖」、重新編輯、或別的 App 存了另一張完整的圖進來：舊紀錄不能蓋掉它
        val files = tmp.newFolder("copyreplaced")
        AzuSafeWrite.init(files)
        val f = photo()
        val left = File(f.parentFile, ".photo.jpg.r1.azusave.tmp").apply { writeBytes(newContent) }
        val copyEntry = copyRecord(files, left, f)
        val other = ByteArray(6000) { 42 }
        f.writeBytes(other)
        assertTrue(AzuSafeWrite.cleanupLeftovers(verify = { true }).isEmpty())
        assertArrayEquals("後來換上的完整照片要留著", other, f.readBytes())
        assertFalse(left.exists())
        assertFalse(copyEntry.exists())
    }

    @Test
    fun photoDeletedAfterCrash_notRecreated() {
        val files = tmp.newFolder("copydeleted")
        AzuSafeWrite.init(files)
        val f = photo()
        val left = File(f.parentFile, ".photo.jpg.x1.azusave.tmp").apply { writeBytes(newContent) }
        val copyEntry = copyRecord(files, left, f)
        assertTrue(f.delete())
        assertTrue(AzuSafeWrite.cleanupLeftovers(verify = { true }).isEmpty())
        assertFalse("使用者刪掉（或改名）的照片不能在舊位置又變出來", f.exists())
        assertFalse(left.exists())
        assertFalse(copyEntry.exists())
    }

    @Test
    fun brokenTempFile_notCopied() {
        // 暫存檔被截短：大小、SHA-256 對不上，不拿它蓋原檔
        val files = tmp.newFolder("copybroken")
        AzuSafeWrite.init(files)
        val f = photo()
        val left = File(f.parentFile, ".photo.jpg.b1.azusave.tmp").apply { writeBytes(newContent) }
        val copyEntry = copyRecord(files, left, f)
        left.writeBytes(newContent.copyOf(300))
        f.writeBytes(ByteArray(0))
        assertTrue(AzuSafeWrite.cleanupLeftovers(verify = { true }).isEmpty())
        assertEquals("壞掉的暫存檔不能抄進去", 0L, f.length())
        assertFalse(copyEntry.exists())
        // 一樣大但內容被改過
        val left2 = File(f.parentFile, ".photo.jpg.b2.azusave.tmp").apply { writeBytes(newContent) }
        copyRecord(files, left2, f, sha = "0".repeat(64))
        assertTrue(AzuSafeWrite.cleanupLeftovers(verify = { true }).isEmpty())
        assertEquals(0L, f.length())
    }

    @Test
    fun originalGarbledNotPrefix_stillRecovered() {
        // 沒電時原檔可能留下亂碼（不是暫存檔的開頭一段）：不是一張完整的圖就照樣補抄
        val files = tmp.newFolder("copygarbled")
        AzuSafeWrite.init(files)
        val f = photo()
        val left = File(f.parentFile, ".photo.jpg.g1.azusave.tmp").apply { writeBytes(newContent) }
        copyRecord(files, left, f)
        f.writeBytes(ByteArray(8000))
        assertEquals(listOf(f.absolutePath), AzuSafeWrite.cleanupLeftovers(verify = { false }).map { it.path })
        assertArrayEquals(newContent, f.readBytes())
    }

    @Test
    fun oldFormatCopyRecord_ignored() {
        // 12/22 開發版只有兩行的紀錄：看不懂，不照做
        val files = tmp.newFolder("copyold")
        AzuSafeWrite.init(files)
        val f = photo()
        val left = File(f.parentFile, ".photo.jpg.o1.azusave.tmp").apply { writeBytes(newContent) }
        val copyEntry = File(files, "azu_safe_write_copy/c.txt").apply { parentFile!!.mkdirs(); writeText(left.absolutePath + "\n" + f.absolutePath) }
        AzuSafeWrite.cleanupLeftovers(verify = { true })
        assertArrayEquals(original, f.readBytes())
        assertFalse(copyEntry.exists())
    }

    @Test
    fun copyRecordCannotBeWritten_originalNeverHalf() {
        // App 的空間滿了之類、「抄」的紀錄寫不進去：不能冒險寫進原檔（抄到一半閃退就救不回來），改用改名一次換上
        val blocker = tmp.newFile("not_a_dir")
        try {
            AzuSafeWrite.initCopyDirForTest(File(blocker, "azu_safe_write_copy"))
            val f = photo()
            val r = AzuSafeWrite.replace(f, verify = { true }) { it.write(newContent); true }
            val now = f.readBytes()
            assertTrue("原檔只能是完整的舊檔或完整的新檔", now.contentEquals(original) || now.contentEquals(newContent))
            // Windows 的 renameTo 不能蓋過現有檔 → FAILED、原檔不動；手機上改名換上 → OK、新內容
            if (r == AzuSafeWrite.Result.FAILED) assertArrayEquals(original, now) else assertArrayEquals(newContent, now)
            // 改名換上的修改時間一樣是原本的 + 1 秒（不是今天）；沒換上就不動
            assertEquals(if (r == AzuSafeWrite.Result.OK) dateMs + 1000L else dateMs, f.lastModified())
            assertTrue(leftovers(f.parentFile!!).isEmpty())
        } finally {
            AzuSafeWrite.init(tmp.newFolder("restore"))
        }
    }

    @Test
    fun copyJournalWithoutTemp_leavesPhotoAlone() {
        val files = tmp.newFolder("copygone")
        AzuSafeWrite.init(files)
        val f = photo()
        val ghost = File(f.parentFile, ".photo.jpg.zz.azusave.tmp")
        val copyEntry = File(files, "azu_safe_write_copy/c.txt").apply {
            parentFile!!.mkdirs()
            writeText(AzuSafeWrite.CopyRecord(ghost, f, "previous-run", 3, "0".repeat(64), dateMs).encode())
        }
        AzuSafeWrite.cleanupLeftovers(verify = { true })
        assertArrayEquals(original, f.readBytes())
        assertFalse(copyEntry.exists())
    }

    @Test
    fun copyJournalPointingElsewhere_notCopied() {
        // 紀錄被改成「把暫存檔抄到別的資料夾的檔」：不照做（只抄回同一個資料夾的原檔）
        val files = tmp.newFolder("copyelsewhere")
        AzuSafeWrite.init(files)
        val other = tmp.newFolder("other")
        val victim = File(other, "v.jpg").apply { writeBytes(original) }
        val left = File(tmp.root, ".x.jpg.q.azusave.tmp").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val copyEntry = copyRecord(files, left, victim)
        AzuSafeWrite.cleanupLeftovers(verify = { true })
        assertArrayEquals(original, victim.readBytes())
        assertFalse("看不懂的紀錄刪掉，不要一直留著", copyEntry.exists())
    }

    /** 沒先備份的呼叫端關掉「複製蓋過去」：改名換不上就失敗，原本的東西不動、暫存檔不留 */
    @Test
    fun noCopyFallbackWhenNotAllowed() {
        val dir = tmp.newFolder("nocopy")
        // 目標是一個有東西的資料夾：改名一定換不上
        val target = File(dir, "x.jpg").apply { mkdirs() }
        File(target, "keep.txt").writeText("keep")
        val r = AzuSafeWrite.replace(target, verify = { true }, allowCopyFallback = false) { it.write(byteArrayOf(1, 2, 3)); true }
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertEquals("keep", File(target, "keep.txt").readText())
        assertTrue(leftovers(dir).isEmpty())
    }
}
