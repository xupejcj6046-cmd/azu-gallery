package org.fossify.gallery.azu

import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import javax.imageio.ImageIO

/**
 * azu27 審查 Codex 第 4、5 項：只能直接打開目標檔寫的最後一招（記憶卡上暫存檔換不上時）。
 * 打開目標檔就會把它清空；原地旋轉時來源就是目標檔，以前先打開再讀來源，讀到 0 位元組、照片就毀了。
 * 這裡證明：內容一定先在 App 的暫存區寫好、改好、確認好，才打開目標檔；任何一步失敗目標檔一個位元都不變。
 */
class AzuDirectWriteTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val takenAt = "2019:05:01 10:00:00"

    /** azu27 第六輪：直接寫一定要先記處理中紀錄（記不下來就不寫），跟 App 一樣先指定紀錄資料夾 */
    @org.junit.Before
    fun initDirectJournal() {
        AzuSafeWrite.resetDirectForTest()
        AzuDirectJournal.resetForTest(tmp.newFolder("direct_pending"))
    }

    @org.junit.After
    fun dropDirectJournal() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
    }

    private fun stage() = File(tmp.root, "cache/" + AzuSafeWrite.DIRECT_STAGE_DIR)

    private fun rescue() = File(tmp.root, "files/" + AzuSafeWrite.RESCUE_DIR)

    /** 寫到一半就斷掉的輸出（記憶卡滿了、被拔掉）：只寫進前 [limit] 個位元組，後面的默默丟掉 */
    private fun truncating(target: File, limit: Int): OutputStream {
        val fos = FileOutputStream(target)
        return object : OutputStream() {
            var n = 0
            override fun write(b: Int) {
                if (n++ < limit) fos.write(b)
            }

            override fun close() = fos.close()
        }
    }

    /** 有拍攝日期（DateTimeOriginal、時區、次秒）的 JPEG */
    private fun jpegWithDates(name: String = "IMG_0001.jpg"): File {
        val f = tmp.newFile(name)
        ImageIO.write(BufferedImage(16, 12, BufferedImage.TYPE_INT_RGB), "jpg", f)
        ExifInterface(f.path).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, takenAt)
            setAttribute(ExifInterface.TAG_DATETIME, takenAt)
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+08:00")
            setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, "123")
            saveAttributes()
        }
        f.setLastModified(1556676000000L)
        return f
    }

    private fun decodes(f: File): Boolean = try {
        ImageIO.read(f) != null
    } catch (e: Exception) {
        false
    }

    private val root = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }

    private fun code(rel: String) = File(root, rel).readText().replace("\r\n", "\n").replace(Regex("""//.*"""), "")

    private fun strip(text: String) = text.replace("\r\n", "\n").replace(Regex("""//.*"""), "")

    /**
     * 旋轉、縮小、編輯器（存到路徑、存回網址）、復原原圖的「直接寫」最後一招都走同一個入口（AzuSafeWrite.direct／azuDirectWrite），
     * 不再各自拼 keepBefore／commitDirect（原本各拼各的：打開輸出、改時間在寫入鎖外面，也沒有處理中紀錄）。
     * 入口本身的行為在 AzuDirectJournalTest、AzuDirectRecoverTest 用假的目標測；這裡只確認呼叫端沒有繞過它（讀原始碼，免得之後改回去）
     */
    @Test
    fun everyDirectFallbackGoesThroughOneEntry() {
        // App 裡除了 AzuSafeWrite 自己，沒有人直接叫存寫入前版本／抄進目標／暫存區寫好這三步
        val offenders = root.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "AzuSafeWrite.kt" }
            .filter { f -> strip(f.readText()).let { c -> listOf("keepBefore(", "commitDirect(", "stageDirect(", "stampDirect(").any { c.contains("AzuSafeWrite.$it") } } }
            .map { it.name }.toList()
        assertEquals("只能經過 AzuSafeWrite.direct", emptyList<String>(), offenders)
        val act = code("extensions/Activity.kt")
        val rotate = act.substringAfter("fun BaseSimpleActivity.saveRotatedImageToFile(").substringBefore("\nfun ")
        assertTrue(rotate.contains("AzuSafeWrite.direct("))
        assertFalse("不能再打開目標檔之後才讀來源", rotate.contains("out.use { write(it) }"))
        assertTrue("EXIF 讀取失敗要停手", rotate.contains("AzuKeepDates.ExifRead.Failed ->"))
        val byExif = act.substringAfter("fun Activity.tryRotateByExif(").substringBefore("\nfun ")
        assertFalse("沒備份就不能直接在原檔上改方向", byExif.contains("saveImageRotation(path, degrees)"))
        assertTrue(byExif.contains("if (safe != AzuSafeWrite.Result.OK) return false"))
        val resize = act.substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ")
        assertTrue(resize.contains("azuDirectWrite("))
        assertFalse("縮小不能自己打開目標（寫入鎖外面）", resize.contains("getFileOutputStream("))
        assertTrue(resize.contains("AzuKeepDates.ExifRead.Failed ->"))
        assertFalse("縮小不能直接壓進目標檔", resize.contains("out.use { newBitmap.compress"))
        // 直接寫的入口：先問授權（拒絕也回來）、拿到了才到背景整段在鎖裡做
        val entry = act.substringAfter("fun BaseSimpleActivity.azuDirectWrite(").substringBefore("\nfun ")
        assertTrue(entry.indexOf("ensureWriteAccess(path, onDenied = {") in 0 until entry.indexOf("AzuSafeWrite.direct("))
        val edit = code("activities/EditActivity.kt")
        assertTrue(edit.substringAfter("private fun azuEncodeWithExif(").substringBefore("private fun ").contains("AzuSafeWrite.decodes(tmp)"))
        val editSave = edit.substringAfter("private fun saveBitmapToPath(").substringBefore("\n    private fun ")
        // azu27 第七輪（Codex 第 16 項）：直接寫的入口要帶等授權之前看到的版本和這次登記的拍攝時間，回來在操作鎖裡核對（更嚴）
        assertTrue(editSave.contains("azuDirectWrite(path, job.newFileTime, job.stamp, staged = encoded, seen = seen, takenOp = job.takenOp)"))
        assertFalse(editSave.contains("getFileOutputStream("))
        // 存回別的 App 給的網址（"wt" 一打開就清空，也沒有原圖備份）：一樣走入口（存寫入前版本、讀回比對、失敗放回）
        val toUri = edit.substringAfter("private fun saveBitmapToContentUri(").substringBefore("\n    private fun ")
        assertTrue(toUri.contains("AzuSafeWrite.direct(target,"))
        assertFalse("不能再直接抄進去不比對", toUri.contains("encoded.inputStream().use { it.copyTo(out) }"))
        assertFalse("讀不到的輸出位置不能再當成沒有內容（Codex 第 10 項）", edit.contains("azuUriHasContent"))
        val pager = code("activities/ViewPagerActivity.kt")
        val revert = pager.substringAfter("private fun azuRevertDirect(").substringBefore("override fun onActivityResult(")
        assertTrue("打開目前的照片之前先確認原圖備份解得開", revert.indexOf("AzuSafeWrite.decodes(backup)") in 0 until revert.indexOf("azuDirectWrite("))
        // 原圖備份是寫進去的內容本身，不能被刪（keepStage）；沒確認成功不准忘掉原圖備份
        assertTrue(revert.contains("staged = backup, keepStage = true"))
        assertTrue(revert.indexOf("if (!r.ok) {") in 0 until revert.indexOf("done()"))
        assertFalse(pager.contains("azuRevertBySafWrite"))
        assertFalse(revert.contains("got != expected"))
    }

    @Test
    fun inPlaceRotate_readsSourceBeforeTargetIsOpened() {
        val f = jpegWithDates()
        val before = f.readBytes()
        var opened = false
        // 原地旋轉：來源就是目標檔。write 讀來源的時候，目標檔還不能被打開（打開就清空）
        val r = AzuSafeWrite.writeDirect(
            stage(), rescue(), f.name, targetExists = true,
            open = { opened = true; FileOutputStream(f) },
            read = { f.inputStream() },
            verify = ::decodes,
            prepare = { t ->
                AzuKeepDates.rotateKeepingDates(t.path) { p ->
                    ExifInterface(p).apply { setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString()); saveAttributes() }
                    true
                }
            },
        ) { out ->
            assertFalse("讀來源時目標檔不能已經打開", opened)
            f.inputStream().use { it.copyTo(out) }
            true
        }
        assertEquals(AzuSafeWrite.Direct.OK, r)
        assertTrue("寫完不能是 0 位元組", f.length() > 0)
        assertTrue("寫完的照片要打得開", decodes(f))
        val exif = ExifInterface(f.path)
        assertEquals(ExifInterface.ORIENTATION_ROTATE_90, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        assertEquals("拍攝日期不能變", takenAt, exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals("+08:00", exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
        assertEquals("123", exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL))
        assertTrue("內容真的換過（方向標記）", !before.contentEquals(f.readBytes()))
        assertTrue("暫存檔用完要刪", stage().listFiles().isNullOrEmpty())
        assertTrue("寫入前的版本確認成功才刪", rescue().listFiles().isNullOrEmpty())
    }

    @Test
    fun writeFails_targetNeverOpened() {
        val f = jpegWithDates()
        val before = f.readBytes()
        var opened = false
        val r = AzuSafeWrite.writeDirect(stage(), rescue(), f.name, true, open = { opened = true; FileOutputStream(f) }, read = { f.inputStream() }, verify = ::decodes) { out ->
            out.write(byteArrayOf(1, 2, 3))
            throw IOException("模擬讀來源讀到一半出錯")
        }
        assertEquals(AzuSafeWrite.Direct.FAILED, r)
        assertFalse(opened)
        assertArrayEquals(before, f.readBytes())
        assertTrue(stage().listFiles().isNullOrEmpty())
    }

    @Test
    fun exifCopyFails_targetNeverOpened() {
        val f = jpegWithDates()
        val before = f.readBytes()
        var opened = false
        val r = AzuSafeWrite.writeDirect(
            stage(), rescue(), f.name, true, open = { opened = true; FileOutputStream(f) }, read = { f.inputStream() }, verify = ::decodes,
            prepare = { false }, // 抄不進 EXIF（拍攝日期）
        ) { out -> f.inputStream().use { it.copyTo(out) }; true }
        assertEquals(AzuSafeWrite.Direct.FAILED, r)
        assertFalse("EXIF 抄不進去就不能打開目標檔", opened)
        assertArrayEquals(before, f.readBytes())
    }

    @Test
    fun brokenOutput_targetNeverOpened() {
        val f = jpegWithDates()
        val before = f.readBytes()
        var opened = false
        val r = AzuSafeWrite.writeDirect(stage(), rescue(), f.name, true, open = { opened = true; FileOutputStream(f) }, read = { f.inputStream() }, verify = ::decodes) { out ->
            out.write(ByteArray(500) { 7 }) // 不是圖
            true
        }
        assertEquals(AzuSafeWrite.Direct.FAILED, r)
        assertFalse(opened)
        assertArrayEquals(before, f.readBytes())
    }

    @Test
    fun emptyOutput_targetNeverOpened() {
        val f = jpegWithDates()
        var opened = false
        val r = AzuSafeWrite.writeDirect(stage(), rescue(), f.name, true, open = { opened = true; FileOutputStream(f) }, read = { f.inputStream() }, verify = { true }) { true }
        assertEquals(AzuSafeWrite.Direct.FAILED, r)
        assertFalse(opened)
    }

    @Test
    fun cannotOpenTarget_reportsFailure_stageRemoved() {
        val f = jpegWithDates()
        val before = f.readBytes()
        val r = AzuSafeWrite.writeDirect(stage(), rescue(), f.name, true, open = { null }, read = { f.inputStream() }, verify = ::decodes) { out -> f.inputStream().use { it.copyTo(out) }; true }
        assertEquals(AzuSafeWrite.Direct.FAILED, r)
        assertArrayEquals(before, f.readBytes())
        assertTrue(stage().listFiles().isNullOrEmpty())
        assertTrue("目標沒動，寫入前的版本不用留", rescue().listFiles().isNullOrEmpty())
        val r2 = AzuSafeWrite.writeDirect(stage(), rescue(), f.name, true, open = { throw IOException("沒有權限") }, read = { f.inputStream() }, verify = ::decodes) { out ->
            f.inputStream().use { it.copyTo(out) }; true
        }
        assertEquals(AzuSafeWrite.Direct.FAILED, r2)
        assertArrayEquals(before, f.readBytes())
    }

    // ---------------- azu27 第五輪（Codex 第 2 項，Claude 第 7 項）：寫到一半失敗不能留下壞掉的照片 ----------------

    @Test
    fun keepBefore_savesAVerifiedCopyOrRefuses() {
        val f = jpegWithDates()
        val kept = AzuSafeWrite.keepBefore(rescue(), f.name, true) { f.inputStream() }
        assertTrue(kept is AzuSafeWrite.Before.Kept)
        assertArrayEquals(f.readBytes(), (kept as AzuSafeWrite.Before.Kept).file.readBytes())
        assertTrue("目標原本不存在：不用存", AzuSafeWrite.keepBefore(rescue(), "new.jpg", false) { null } === AzuSafeWrite.Before.None)
        assertNull("讀不到現在的內容：不准寫", AzuSafeWrite.keepBefore(rescue(), f.name, true) { null })
        assertNull(AzuSafeWrite.keepBefore(rescue(), f.name, true) { throw IOException("記憶卡被拔掉") })
        var n = 0
        assertNull("存下來的跟現在的對不上：不准寫", AzuSafeWrite.keepBefore(rescue(), f.name, true) {
            if (n++ == 0) f.inputStream() else ByteArrayInputStream(ByteArray(5))
        })
    }

    @Test
    fun truncatedWrite_putsTheOldVersionBack() {
        val f = jpegWithDates()
        val original = f.readBytes()
        val staged = AzuSafeWrite.stageDirect(stage(), f.name, verify = ::decodes) { out -> out.write(original); out.write(ByteArray(300) { 1 }); true }!!
        val before = AzuSafeWrite.keepBefore(rescue(), f.name, true) { f.inputStream() }!!
        // 打開目標（清空）、寫到 100 個位元組就斷了
        val r = AzuSafeWrite.commitDirect(staged, truncating(f, 100), before, rescue(), read = { f.inputStream() }, reopen = { FileOutputStream(f) })
        assertEquals(AzuSafeWrite.Direct.FAILED, r)
        assertArrayEquals("照片放回寫入前的樣子，一個位元都不差", original, f.readBytes())
        assertFalse(staged.exists())
        assertTrue("放回去比對過了，寫入前的版本才刪", rescue().listFiles().isNullOrEmpty())
    }

    @Test
    fun cannotPutBack_keepsBothVersions() {
        val f = jpegWithDates()
        val original = f.readBytes()
        val staged = AzuSafeWrite.stageDirect(stage(), f.name, verify = ::decodes) { out -> out.write(original); out.write(ByteArray(300) { 2 }); true }!!
        val result = staged.readBytes()
        val before = AzuSafeWrite.keepBefore(rescue(), f.name, true) { f.inputStream() }!!
        val r = AzuSafeWrite.commitDirect(staged, truncating(f, 100), before, rescue(), read = { f.inputStream() }, reopen = { null })
        assertEquals(AzuSafeWrite.Direct.RESCUED, r)
        val left = rescue().listFiles()!!.sortedBy { it.name }
        assertEquals(2, left.size)
        assertArrayEquals("這次的結果留著", result, left.first { it.name.startsWith("after-") }.readBytes())
        assertArrayEquals("寫入前的版本留著", original, left.first { it.name.startsWith("before-") }.readBytes())
        assertTrue("暫存區（會被清）裡不留", stage().listFiles().isNullOrEmpty())
    }

    @Test
    fun cannotReadBack_isNeverSuccess() {
        // 原本讀不到長度就當成功；現在讀不回來就不能算寫好了
        val f = jpegWithDates()
        val original = f.readBytes()
        var reads = 0
        val read = { if (reads++ < 2) f.inputStream() else null } // 寫之前讀得到（存寫入前版本），寫完讀不到
        val r = AzuSafeWrite.writeDirect(stage(), rescue(), f.name, true, open = { FileOutputStream(f) }, read = read, verify = ::decodes) { out ->
            out.write(original); out.write(ByteArray(10) { 3 }); true
        }
        assertTrue(r != AzuSafeWrite.Direct.OK)
        val keptBefore = rescue().listFiles()!!.first { it.name.startsWith("before-") }
        assertArrayEquals("確認不了，寫入前的版本一定留著", original, keptBefore.readBytes())
    }

    @Test
    fun cannotOpen_checksTheTargetFirst() {
        val f = jpegWithDates()
        val original = f.readBytes()
        val staged = AzuSafeWrite.stageDirect(stage(), f.name, verify = ::decodes) { out -> out.write(original); out.write(ByteArray(20) { 4 }); true }!!
        val before = AzuSafeWrite.keepBefore(rescue(), f.name, true) { f.inputStream() }!!
        var reopened = false
        // 打不開、照片也沒被動到：不用寫回，寫入前版本刪掉
        val r = AzuSafeWrite.commitDirect(staged, null, before, rescue(), read = { f.inputStream() }, reopen = { reopened = true; FileOutputStream(f) })
        assertEquals(AzuSafeWrite.Direct.FAILED, r)
        assertFalse("沒被動到就不用寫回", reopened)
        assertArrayEquals(original, f.readBytes())
        assertTrue(rescue().listFiles().isNullOrEmpty())
        // 打開時就被清空了（打開失敗但檔案已經變 0 位元組）：放回寫入前的版本
        val staged2 = AzuSafeWrite.stageDirect(stage(), f.name, verify = ::decodes) { out -> out.write(original); out.write(ByteArray(20) { 5 }); true }!!
        val before2 = AzuSafeWrite.keepBefore(rescue(), f.name, true) { f.inputStream() }!!
        f.writeBytes(ByteArray(0))
        val r2 = AzuSafeWrite.commitDirect(staged2, null, before2, rescue(), read = { f.inputStream() }, reopen = { FileOutputStream(f) })
        assertEquals(AzuSafeWrite.Direct.FAILED, r2)
        assertArrayEquals("清空的照片放回原樣", original, f.readBytes())
        assertTrue(rescue().listFiles().isNullOrEmpty())
        assertTrue(stage().listFiles().isNullOrEmpty())
    }

    @Test
    fun newTargetHalfWritten_isRemoved() {
        val src = jpegWithDates()
        val target = File(tmp.root, "copy.jpg")
        val staged = AzuSafeWrite.stageDirect(stage(), target.name, verify = ::decodes) { out -> src.inputStream().use { it.copyTo(out) }; true }!!
        val before = AzuSafeWrite.keepBefore(rescue(), target.name, target.exists()) { null }!!
        var discarded = false
        val r = AzuSafeWrite.commitDirect(staged, truncating(target, 50), before, rescue(), read = { target.inputStream() }, reopen = { FileOutputStream(target) }, discard = {
            discarded = true
            target.delete()
        })
        assertEquals(AzuSafeWrite.Direct.FAILED, r)
        assertTrue("原本沒有的檔，寫壞的半份要刪掉", discarded)
        assertFalse(target.exists())
    }

    @Test
    fun commitDirect_copiesWholeStageAndVerifies() {
        val f = jpegWithDates()
        val staged = AzuSafeWrite.stageDirect(stage(), f.name, verify = ::decodes) { out -> f.inputStream().use { it.copyTo(out) }; true }!!
        val expected = staged.readBytes()
        val target = tmp.newFile("target.jpg").apply { writeBytes(byteArrayOf(9, 9, 9)) }
        val before = AzuSafeWrite.keepBefore(rescue(), target.name, true) { target.inputStream() }!!
        assertEquals(
            AzuSafeWrite.Direct.OK,
            AzuSafeWrite.commitDirect(staged, FileOutputStream(target), before, rescue(), read = { target.inputStream() }, reopen = { FileOutputStream(target) })
        )
        assertArrayEquals(expected, target.readBytes())
        assertFalse(staged.exists())
        val other = AzuSafeWrite.stageDirect(stage(), f.name, verify = { true }) { it.write(1); true }!!
        assertEquals(
            "打不開目標：目標沒動",
            AzuSafeWrite.Direct.FAILED,
            AzuSafeWrite.commitDirect(other, null, AzuSafeWrite.Before.None, rescue(), read = { null }, reopen = { null })
        )
        assertTrue(stage().listFiles().isNullOrEmpty())
        assertTrue(rescue().listFiles().isNullOrEmpty())
    }

    @Test
    fun revertWritesTheBackupButNeverDeletesIt() {
        // 復原原圖：寫進去的內容就是原圖備份本身（keepStage），成功、失敗都不能把它刪掉
        val photo = jpegWithDates()
        val backup = jpegWithDates("backup.jpg")
        val before = AzuSafeWrite.keepBefore(rescue(), photo.name, true) { photo.inputStream() }!!
        val r = AzuSafeWrite.commitDirect(backup, truncating(photo, 10), before, rescue(), read = { photo.inputStream() }, reopen = { null }, keepStage = true)
        assertEquals(AzuSafeWrite.Direct.RESCUED, r)
        assertTrue("原圖備份還在", backup.isFile && decodes(backup))
        assertTrue(rescue().listFiles()!!.none { it.name.startsWith("after-") })
    }

    @Test
    fun cleanupDirectStage_onlyRemovesOldLeftovers() {
        val dir = stage().apply { mkdirs() }
        val now = 10_000_000_000L
        val old = File(dir, "direct-1.jpg").apply { writeBytes(byteArrayOf(1)); setLastModified(now - 2 * 60 * 60 * 1000L) }
        val fresh = File(dir, "direct-2.jpg").apply { writeBytes(byteArrayOf(1)); setLastModified(now - 60 * 1000L) }
        AzuSafeWrite.cleanupDirectStage(dir, now)
        assertFalse(old.exists())
        assertTrue("正在用的（剛寫的）不能刪", fresh.exists())
    }

    // ---------------- 讀 EXIF：分清楚「沒有」和「讀不到」（Codex 第 5 項） ----------------

    @Test
    fun readExif_failureIsNotNoExif() {
        val missing = File(tmp.root, "nope.jpg").path
        assertTrue("檔案讀不到、改開也開不了：是讀取失敗，不是沒有 EXIF", AzuKeepDates.readExif(missing) { null } is AzuKeepDates.ExifRead.Failed)
        assertTrue(AzuKeepDates.readExif(missing) { throw IOException("SAF 打不開") } is AzuKeepDates.ExifRead.Failed)
    }

    @Test
    fun readExif_fallsBackToStream() {
        val f = jpegWithDates()
        val bytes = f.readBytes()
        val r = AzuKeepDates.readExif(File(tmp.root, "only-via-saf.jpg").path) { ByteArrayInputStream(bytes) }
        assertTrue(r is AzuKeepDates.ExifRead.Ok)
        assertEquals(takenAt, (r as AzuKeepDates.ExifRead.Ok).exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
    }

    @Test
    fun readExif_noExifIsOk() {
        val f = tmp.newFile("plain.jpg")
        ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpg", f)
        val r = AzuKeepDates.readExif(f.path) { null }
        assertTrue("本來就沒有 EXIF 的照片可以照常轉", r is AzuKeepDates.ExifRead.Ok)
        assertNull((r as AzuKeepDates.ExifRead.Ok).exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
    }

    @Test
    fun rotateKeepingDates_detectsLostDates() {
        val f = jpegWithDates()
        // 改方向的時候把拍攝日期弄掉了：要回報失敗
        assertFalse(AzuKeepDates.rotateKeepingDates(f.path) { p ->
            ExifInterface(p).apply { setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, null); saveAttributes() }
            true
        })
        assertFalse("改方向本身失敗", AzuKeepDates.rotateKeepingDates(jpegWithDates("b.jpg").path) { false })
        assertFalse("讀不到檔案", AzuKeepDates.rotateKeepingDates(File(tmp.root, "none.jpg").path) { true })
        assertTrue(AzuKeepDates.rotateKeepingDates(jpegWithDates("c.jpg").path) { p ->
            ExifInterface(p).apply { setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_180.toString()); saveAttributes() }
            true
        })
    }
}
