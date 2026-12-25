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

    private fun stage() = File(tmp.root, "cache/" + AzuSafeWrite.DIRECT_STAGE_DIR)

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

    /** 旋轉、縮小、編輯器、復原原圖的「直接寫」最後一招都接上先寫好再打開的做法（讀原始碼確認，免得之後改回去） */
    @Test
    fun everyDirectFallbackStagesFirst() {
        val act = code("extensions/Activity.kt")
        val rotate = act.substringAfter("fun BaseSimpleActivity.saveRotatedImageToFile(").substringBefore("\nfun ")
        assertTrue(rotate.contains("AzuSafeWrite.writeDirect("))
        assertFalse("不能再打開目標檔之後才讀來源", rotate.contains("out.use { write(it) }"))
        assertTrue("EXIF 讀取失敗要停手", rotate.contains("AzuKeepDates.ExifRead.Failed ->"))
        val byExif = act.substringAfter("fun Activity.tryRotateByExif(").substringBefore("\nfun ")
        assertFalse("沒備份就不能直接在原檔上改方向", byExif.contains("saveImageRotation(path, degrees)"))
        assertTrue(byExif.contains("if (safe != AzuSafeWrite.Result.OK) return false"))
        val resize = act.substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ")
        assertTrue(resize.contains("AzuSafeWrite.stageDirect("))
        assertTrue(resize.contains("AzuSafeWrite.commitDirect("))
        assertTrue(resize.contains("AzuKeepDates.ExifRead.Failed ->"))
        assertFalse("縮小不能直接壓進目標檔", resize.contains("out.use { newBitmap.compress"))
        val edit = code("activities/EditActivity.kt")
        assertTrue(edit.substringAfter("private fun azuEncodeWithExif(").substringBefore("private fun ").contains("AzuSafeWrite.decodes(tmp)"))
        assertTrue(edit.substringAfter("private fun saveEncodedToFile(").substringBefore("private fun ").contains("AzuSafeWrite.commitDirect("))
        val pager = code("activities/ViewPagerActivity.kt")
        val revert = pager.substringAfter("private fun azuRevertBySaf(").substringBefore("override fun onActivityResult(")
        assertTrue("打開目前的照片之前先確認原圖備份解得開", revert.indexOf("AzuSafeWrite.decodes(backup)") in 0 until revert.indexOf("getFileOutputStream("))
        assertTrue(revert.contains("got != expected"))
    }

    @Test
    fun inPlaceRotate_readsSourceBeforeTargetIsOpened() {
        val f = jpegWithDates()
        val before = f.readBytes()
        var opened = false
        // 原地旋轉：來源就是目標檔。write 讀來源的時候，目標檔還不能被打開（打開就清空）
        val r = AzuSafeWrite.writeDirect(
            stage(), f.name,
            open = { opened = true; FileOutputStream(f) },
            readBack = { f.length() },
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
        assertEquals(AzuSafeWrite.Result.OK, r)
        assertTrue("寫完不能是 0 位元組", f.length() > 0)
        assertTrue("寫完的照片要打得開", decodes(f))
        val exif = ExifInterface(f.path)
        assertEquals(ExifInterface.ORIENTATION_ROTATE_90, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        assertEquals("拍攝日期不能變", takenAt, exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals("+08:00", exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
        assertEquals("123", exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL))
        assertTrue("內容真的換過（方向標記）", !before.contentEquals(f.readBytes()))
        assertTrue("暫存檔用完要刪", stage().listFiles().isNullOrEmpty())
    }

    @Test
    fun writeFails_targetNeverOpened() {
        val f = jpegWithDates()
        val before = f.readBytes()
        var opened = false
        val r = AzuSafeWrite.writeDirect(stage(), f.name, open = { opened = true; FileOutputStream(f) }, verify = ::decodes) { out ->
            out.write(byteArrayOf(1, 2, 3))
            throw IOException("模擬讀來源讀到一半出錯")
        }
        assertEquals(AzuSafeWrite.Result.FAILED, r)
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
            stage(), f.name, open = { opened = true; FileOutputStream(f) }, verify = ::decodes,
            prepare = { false }, // 抄不進 EXIF（拍攝日期）
        ) { out -> f.inputStream().use { it.copyTo(out) }; true }
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertFalse("EXIF 抄不進去就不能打開目標檔", opened)
        assertArrayEquals(before, f.readBytes())
    }

    @Test
    fun brokenOutput_targetNeverOpened() {
        val f = jpegWithDates()
        val before = f.readBytes()
        var opened = false
        val r = AzuSafeWrite.writeDirect(stage(), f.name, open = { opened = true; FileOutputStream(f) }, verify = ::decodes) { out ->
            out.write(ByteArray(500) { 7 }) // 不是圖
            true
        }
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertFalse(opened)
        assertArrayEquals(before, f.readBytes())
    }

    @Test
    fun emptyOutput_targetNeverOpened() {
        val f = jpegWithDates()
        var opened = false
        val r = AzuSafeWrite.writeDirect(stage(), f.name, open = { opened = true; FileOutputStream(f) }, verify = { true }) { true }
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertFalse(opened)
    }

    @Test
    fun cannotOpenTarget_reportsFailure_stageRemoved() {
        val f = jpegWithDates()
        val before = f.readBytes()
        val r = AzuSafeWrite.writeDirect(stage(), f.name, open = { null }, verify = ::decodes) { out -> f.inputStream().use { it.copyTo(out) }; true }
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertArrayEquals(before, f.readBytes())
        assertTrue(stage().listFiles().isNullOrEmpty())
        val r2 = AzuSafeWrite.writeDirect(stage(), f.name, open = { throw IOException("沒有權限") }, verify = ::decodes) { out ->
            f.inputStream().use { it.copyTo(out) }; true
        }
        assertEquals(AzuSafeWrite.Result.FAILED, r2)
        assertArrayEquals(before, f.readBytes())
    }

    @Test
    fun lengthMismatchAfterCopy_reportsFailure() {
        val f = jpegWithDates()
        val staged = AzuSafeWrite.stageDirect(stage(), f.name, verify = ::decodes) { out -> f.inputStream().use { it.copyTo(out) }; true }
        assertNotNull(staged)
        val target = tmp.newFile("target.jpg")
        assertFalse("讀回的大小對不上要回報失敗", AzuSafeWrite.commitDirect(staged!!, FileOutputStream(target)) { 1L })
        assertFalse("不管成功與否暫存檔都要刪", staged.exists())
    }

    @Test
    fun commitDirect_copiesWholeStage() {
        val f = jpegWithDates()
        val staged = AzuSafeWrite.stageDirect(stage(), f.name, verify = ::decodes) { out -> f.inputStream().use { it.copyTo(out) }; true }!!
        val expected = staged.readBytes()
        val target = tmp.newFile("target.jpg")
        assertTrue(AzuSafeWrite.commitDirect(staged, FileOutputStream(target)) { target.length() })
        assertArrayEquals(expected, target.readBytes())
        assertFalse(AzuSafeWrite.commitDirect(AzuSafeWrite.stageDirect(stage(), f.name, verify = { true }) { it.write(1); true }!!, null))
        assertTrue(stage().listFiles().isNullOrEmpty())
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
