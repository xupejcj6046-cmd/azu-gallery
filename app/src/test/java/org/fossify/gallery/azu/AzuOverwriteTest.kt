package org.fossify.gallery.azu

import androidx.exifinterface.media.ExifInterface
import org.apache.sanselan.Sanselan
import org.apache.sanselan.formats.jpeg.JpegImageMetadata
import org.apache.sanselan.formats.tiff.TiffField
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO

/**
 * azu24 編輯器「覆蓋原檔」：照編輯器存檔的順序走一遍（先備份原圖 → 寫暫存檔並抄 EXIF → 換上 → 改修改時間），
 * 再從備份復原，證明三件事：
 * 1. 覆蓋後 EXIF 拍攝日期（DateTimeOriginal、時區）不變。
 * 2. 覆蓋後檔案修改時間只多 1 秒（12/22 使用者同意的例外：Google 相簿看修改時間判斷照片有沒有變）。
 * 3. 原圖真的有備份，而且可以復原成一模一樣的內容（md5 一樣；修改時間再往後 1 秒，見 AzuOriginals.writeBack）。
 * 測試圖在這裡用程式產生（色塊＋假的 EXIF）。
 */
class AzuOverwriteTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** 跟 App 一樣先指定紀錄資料夾（App 開啟時 AzuTempFiles 會呼叫）：沒有紀錄資料夾就不會寫進原檔，改用改名換上 */
    @org.junit.Before
    fun initJournal() {
        // azu27 第七輪（Codex 第 17 項）：寫進既有檔現在走直接寫的交易，處理中紀錄是整個程式共用的——別的測試留下的
        // （指著已經刪掉的暫存資料夾）要先清掉，不然這裡的寫入會被拒絕
        AzuSafeWrite.resetDirectForTest()
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.init(tmp.newFolder("app_files"))
    }

    @org.junit.After
    fun dropJournal() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
    }

    private val takenAt = "2019:05:01 10:00:00"
    private val offset = "+08:00"
    private val mtime = 1556676000000L // 2019-05-01 10:00:00 +08:00

    // ---------------- 產生測試檔 ----------------

    private fun md5(f: File) = MessageDigest.getInstance("MD5").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    private fun image(w: Int, h: Int, a: Color, b: Color): BufferedImage = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).apply {
        val g = createGraphics()
        g.color = a; g.fillRect(0, 0, w, h)
        g.color = b; g.fillRect(w / 4, h / 4, w / 2, h / 2)
        g.dispose()
    }

    private fun jpeg(img: BufferedImage): ByteArray = ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()

    private fun be16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
    private fun be32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun asc(s: String) = (s + "\u0000").toByteArray(Charsets.ISO_8859_1)

    /** 一個 IFD：(tag, type, count, data)，超過 4 bytes 的資料接在後面 */
    private fun ifd(entries: List<Triple<Int, Int, ByteArray>>, base: Int, next: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val blobs = ByteArrayOutputStream()
        var dataAt = base + 2 + 12 * entries.size + 4
        out.write(be16(entries.size))
        for ((tag, type, data) in entries) {
            val count = if (type == 2) data.size else data.size / 4
            out.write(be16(tag)); out.write(be16(type)); out.write(be32(count))
            if (data.size <= 4) {
                out.write(data); repeat(4 - data.size) { out.write(0) }
            } else {
                out.write(be32(dataAt)); blobs.write(data); dataAt += data.size
                if (data.size and 1 == 1) { blobs.write(0); dataAt++ }
            }
        }
        out.write(be32(next))
        out.write(blobs.toByteArray())
        return out.toByteArray()
    }

    /** 帶 EXIF 的 JPG：IFD0 有廠牌、拍攝時間（DateTime），Exif 子資料夾有 DateTimeOriginal、DateTimeDigitized、OffsetTimeOriginal */
    private fun photo(name: String = "IMG_0001.jpg"): File {
        val exifEntries = listOf(
            Triple(0x9003, 2, asc(takenAt)),
            Triple(0x9004, 2, asc(takenAt)),
            Triple(0x9011, 2, asc(offset)),
        )
        fun ifd0Entries(exifAt: Int) = listOf(
            Triple(0x010F, 2, asc("TestCam")),
            Triple(0x0132, 2, asc(takenAt)),
            Triple(0x8769, 4, be32(exifAt)),
        )
        // IFD0 的大小跟 Exif 子資料夾的位置無關，先算一次大小
        val exifAt = 8 + ifd(ifd0Entries(0), 8, 0).size
        val tiff = ByteArrayOutputStream().apply {
            write("MM".toByteArray()); write(be16(42)); write(be32(8))
            write(ifd(ifd0Entries(exifAt), 8, 0))
            write(ifd(exifEntries, exifAt, 0))
        }.toByteArray()
        val payload = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff
        val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte()) + be16(payload.size + 2) + payload
        val base = jpeg(image(64, 48, Color(200, 120, 60), Color(60, 120, 200)))
        val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app1 + base.copyOfRange(2, base.size)
        return tmp.newFile(name).apply { writeBytes(bytes); setLastModified(mtime) }
    }

    private fun fields(f: File): List<TiffField> {
        val meta = Sanselan.getMetadata(f) as JpegImageMetadata
        @Suppress("UNCHECKED_CAST")
        return meta.exif.allFields as List<TiffField>
    }

    /** 用另一套 EXIF 讀取器（Sanselan）讀，不靠 App 自己寫 EXIF 用的 androidx ExifInterface */
    private fun tag(f: File, tag: Int): String? = fields(f).firstOrNull { it.tag == tag }?.stringValue?.trim('\u0000')

    private fun decodes(f: File): Boolean = try {
        ImageIO.read(f) != null
    } catch (e: Exception) {
        false
    }

    /** 編輯器「覆蓋原檔」的順序（EditActivity.saveBitmap → saveBitmapToPath → azuRestoreSourceDate） */
    private fun overwrite(target: File, originals: File): File {
        val sourceTime = target.lastModified()            // azuSourceLastModified：打開編輯器時記下的
        val oldExif = ExifInterface(target.path)           // oldExif：打開編輯器時讀的
        val backup = AzuOriginals.copyOriginal(target, originals)
        assertNotNull("覆蓋前一定要先備份成功", backup)
        // 存檔用的時間（AzuSafeWrite 在寫入鎖裡算）：蓋掉原圖本身 → 寫入前目標檔的時間再加 1 秒（這裡目標就是原圖，= sourceTime + 1 秒）
        val savedTime = AzuMediaDates.afterSave(target.exists(), target.lastModified(), sourceTime)
        assertEquals(sourceTime + 1000L, savedTime)
        val edited = jpeg(image(64, 48, Color(20, 20, 20), Color(240, 240, 40)))
        val r = AzuSafeWrite.replace(target, verify = ::decodes, prepare = { t -> AzuKeepDates.copyExifDates(oldExif, t.path) }) {
            it.write(edited); true
        }
        assertEquals(AzuSafeWrite.Result.OK, r)
        assertEquals("換上之後 AzuSafeWrite 自己就把時間改成原本的 + 1 秒（中間閃退也不會停在今天）", savedTime, target.lastModified())
        // azuRestoreSourceDate：改成存檔前算好的時間
        assertTrue("修改時間要改得過去", AzuKeepDates.restoreFileTime(target, savedTime))
        return backup!!
    }

    // ---------------- 1. 拍攝日期 ----------------

    @Test
    fun overwrite_keepsExifDateTaken() {
        val f = photo()
        assertEquals(takenAt, tag(f, 0x9003))
        val before = md5(f)
        overwrite(f, tmp.newFolder("originals"))
        assertNotEquals("內容真的有換成編輯後的", before, md5(f))
        assertTrue("覆蓋後還是打得開的圖", decodes(f))
        assertEquals("DateTimeOriginal 不能變", takenAt, tag(f, 0x9003))
        assertEquals("DateTimeDigitized 不能變", takenAt, tag(f, 0x9004))
        assertEquals("OffsetTimeOriginal（時區）不能變", offset, tag(f, 0x9011))
        assertEquals("DateTime 不能變", takenAt, tag(f, 0x0132))
    }

    @Test
    fun copyExifDates_reportsFailureWhenDatesNotWritten() {
        val f = photo()
        val oldExif = ExifInterface(f.path)
        // 目標不是圖（寫不進 EXIF）：要回報失敗，不能當成功
        val notImage = tmp.newFile("x.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertFalse(AzuKeepDates.copyExifDates(oldExif, notImage.path))
        // 沒有舊 EXIF（例如從 content:// 讀不到）不算失敗
        assertTrue(AzuKeepDates.copyExifDates(null, notImage.path))
    }

    // ---------------- 2. 修改時間 ----------------

    @Test
    fun overwrite_movesFileModifiedTimeByExactlyOneSecond() {
        // 12/22 使用者同意的例外：只加 1 秒（Google 相簿看修改時間判斷照片有沒有變），拍攝日期照舊
        val f = photo()
        overwrite(f, tmp.newFolder("originals"))
        assertEquals("修改時間只能多 1 秒", mtime + 1000L, f.lastModified())
        assertEquals("拍攝日期不能變", takenAt, tag(f, 0x9003))
    }

    @Test
    fun overwriteTwice_timeKeepsMovingForward() {
        val f = photo()
        val originals = tmp.newFolder("originals")
        overwrite(f, originals)
        overwrite(f, originals)
        assertEquals("第二次覆蓋再往後 1 秒，不會跟第一次一樣", mtime + 2000L, f.lastModified())
        assertEquals(takenAt, tag(f, 0x9003))
    }

    @Test
    fun restoreFileTime_ignoresUnknownTime() {
        val f = photo()
        f.setLastModified(1600000000000L)
        assertTrue(AzuKeepDates.restoreFileTime(f, 0L))
        assertEquals("不知道原本的時間（0）就不動", 1600000000000L, f.lastModified())
        assertFalse("檔案不在就回報失敗", AzuKeepDates.restoreFileTime(File(tmp.root, "沒有.jpg"), mtime))
    }

    // ---------------- 3. 備份與復原 ----------------

    @Test
    fun overwrite_backsUpOriginalByteForByte() {
        val f = photo()
        val original = f.readBytes()
        val originals = tmp.newFolder("originals")
        val backup = overwrite(f, originals)
        assertEquals("備份放在 App 自己的資料夾", originals.canonicalPath, backup.parentFile!!.canonicalPath)
        assertArrayEquals("備份跟原圖一模一樣", original, backup.readBytes())
        assertEquals("備份的修改時間跟原圖一樣", mtime, backup.lastModified())
        assertEquals("副檔名跟原圖一樣", "jpg", backup.extension)
    }

    @Test
    fun restore_bringsBackOriginalContentDateAndTime() {
        val f = photo()
        val beforeMd5 = md5(f)
        val beforeSize = f.length()
        val backup = overwrite(f, tmp.newFolder("originals"))
        assertNotEquals(beforeMd5, md5(f))
        // 看圖頁選單「復原成原始照片」
        assertEquals(AzuSafeWrite.Result.OK, AzuOriginals.writeBack(backup, f))
        assertEquals("復原後內容跟原圖一模一樣", beforeMd5, md5(f))
        assertEquals(beforeSize, f.length())
        // 覆蓋時是原圖 + 1 秒，復原再往後 1 秒（不回到原圖的時間：之後再編輯才不會撞到第一次編輯的時間）
        assertEquals("復原後修改時間是原圖的 + 2 秒", mtime + 2000L, f.lastModified())
        assertEquals("復原後拍攝日期是原圖的", takenAt, tag(f, 0x9003))
        assertTrue(f.parentFile!!.listFiles()!!.none { it.name.endsWith(".azusave.tmp") })
    }

    @Test
    fun restore_brokenBackupLeavesPhotoUntouched() {
        val f = photo()
        val backup = overwrite(f, tmp.newFolder("originals"))
        val editedMd5 = md5(f)
        val editedTime = f.lastModified()
        // 備份讀到一半就沒了：寫出來的大小對不上，不能換上
        val broken = File(backup.parentFile, "broken.jpg").apply { writeBytes(backup.readBytes().copyOf(100)) }
        val lying = object : File(broken.path) {
            override fun length(): Long = backup.length()
        }
        assertEquals(AzuSafeWrite.Result.FAILED, AzuOriginals.writeBack(lying, f))
        assertEquals("復原失敗時照片保持原樣", editedMd5, md5(f))
        assertEquals(editedTime, f.lastModified())
    }

    // ---------------- 4. 覆蓋後看得到編輯後的圖（12/22 試用者回報「按覆蓋會變成沒有編輯過」） ----------------

    /** App 快取裡的那一筆：不照大小排序時 size 是 0（模擬器實測 gallery.db 四張都是 0），修改時間是原檔的 */
    private fun cached(f: File) = org.fossify.gallery.models.Medium(
        null, f.name, f.path, f.parent!!, mtime, mtime, 0L, 1, 0, false, 0L, 0L
    )

    private fun centerRgb(f: File): Color = ImageIO.read(f).let { Color(it.getRGB(it.width / 2, it.height / 2)) }

    private fun near(a: Color, b: Color) = Math.abs(a.red - b.red) < 24 && Math.abs(a.green - b.green) < 24 && Math.abs(a.blue - b.blue) < 24

    @Test
    fun overwrite_fileHoldsEditedPictureAndIsNotEmpty() {
        val f = photo()
        assertTrue("原圖中間是藍色塊", near(centerRgb(f), Color(60, 120, 200)))
        overwrite(f, tmp.newFolder("originals"))
        assertTrue("大小不能是 0", f.length() > 0L)
        assertTrue("同一個路徑上的檔就是編輯後的圖（中間變黃色塊）", near(centerRgb(f), Color(240, 240, 40)))
        assertTrue("沒有留下暫存檔", f.parentFile!!.listFiles()!!.none { it.name.endsWith(".azusave.tmp") })
        assertEquals("拍攝日期不變", takenAt, tag(f, 0x9003))
        assertEquals("修改時間只多 1 秒", mtime + 1000L, f.lastModified())
    }

    @Test
    fun overwrite_changesThumbnailKeyEvenThoughDateAndCachedSizeStayTheSame() {
        val f = photo("IMG_KEY.jpg")
        val medium = cached(f)
        val before = medium.getSignature()
        val gen = AzuThumbKeys.generation
        overwrite(f, tmp.newFolder("originals"))
        // 快取那一筆（還沒重新掃描前）照樣是同一個路徑、同一個修改時間、大小 0：只有縮圖鍵換了，格子和看圖頁才會重新讀檔
        assertEquals(mtime + 1000L, f.lastModified())
        assertNotEquals("覆蓋後縮圖鍵一定要換，不然顯示的是快取裡編輯前的圖", before, medium.getSignature())
        assertTrue("清單也要知道要重畫", AzuThumbKeys.generation > gen)
    }

    @Test
    fun restore_changesThumbnailKeyAgain() {
        val f = photo("IMG_BACK.jpg")
        val medium = cached(f)
        val backup = overwrite(f, tmp.newFolder("originals"))
        val edited = medium.getSignature()
        assertEquals(AzuSafeWrite.Result.OK, AzuOriginals.writeBack(backup, f))
        assertNotEquals("復原成原圖後也要換鍵，不然看到的是編輯後的快取", edited, medium.getSignature())
    }

    @Test
    fun failedOrNewWrite_keepsThumbnailKey() {
        val f = photo("IMG_FAIL.jpg")
        val medium = cached(f)
        val before = medium.getSignature()
        assertEquals(AzuSafeWrite.Result.FAILED, AzuSafeWrite.replace(f, verify = ::decodes) { false })
        assertEquals("沒換上就不用換鍵", before, medium.getSignature())
        // 另存新檔（原本沒有這個檔）不用換鍵，紀錄不會一直變多
        val fresh = File(tmp.root, "IMG_NEW.jpg")
        val freshKey = cached(fresh).getSignature()
        val bytes = jpeg(image(32, 24, Color.RED, Color.BLUE))
        assertEquals(AzuSafeWrite.Result.OK, AzuSafeWrite.replace(fresh, verify = ::decodes) { it.write(bytes); true })
        assertEquals(freshKey, cached(fresh).getSignature())
    }

    @Test
    fun copyOriginal_missingSourceLeavesNothing() {
        val originals = tmp.newFolder("originals")
        assertNull(AzuOriginals.copyOriginal(File(tmp.root, "沒有.jpg"), originals))
        assertTrue(originals.listFiles()!!.isEmpty())
    }
}
