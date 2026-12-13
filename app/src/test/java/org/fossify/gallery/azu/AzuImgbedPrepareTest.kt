package org.fossify.gallery.azu

import org.apache.sanselan.Sanselan
import org.apache.sanselan.formats.jpeg.JpegImageMetadata
import org.apache.sanselan.formats.tiff.TiffField
import org.fossify.gallery.azu.AzuImgbedPrepare.Check
import org.fossify.gallery.azu.AzuImgbedPrepare.Format
import org.fossify.gallery.azu.AzuImgbedPrepare.Reject
import org.fossify.gallery.azu.AzuImgbedPrepare.Result
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import javax.imageio.ImageIO

/**
 * azu24：上傳前的準備。測試檔都在這裡用程式產生（照片內容是色塊，EXIF、位置、序號都是假的）。
 * 每個測試都比對原檔的 md5、大小、修改時間前後一樣（原檔只讀不寫）。
 */
class AzuImgbedPrepareTest {
    private lateinit var dir: File
    private lateinit var work: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("azu_imgbed_test").toFile()
        work = File(dir, "work")
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    // ---------------- 產生測試檔 ----------------

    private fun md5(f: File) = MessageDigest.getInstance("MD5").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    private class Snapshot(val md5: String, val size: Long, val mtime: Long)

    private fun snap(f: File) = Snapshot(md5(f), f.length(), f.lastModified())

    private fun assertUntouched(before: Snapshot, f: File) {
        assertEquals("原檔內容不能變", before.md5, md5(f))
        assertEquals("原檔大小不能變", before.size, f.length())
        assertEquals("原檔修改時間不能變", before.mtime, f.lastModified())
    }

    private fun image(w: Int = 64, h: Int = 48): BufferedImage = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).apply {
        val g = createGraphics()
        g.color = Color(200, 60, 40); g.fillRect(0, 0, w, h)
        g.color = Color(40, 90, 200); g.fillRect(w / 4, h / 4, w / 2, h / 2)
        g.dispose()
    }

    private fun encode(img: BufferedImage, format: String): ByteArray = ByteArrayOutputStream().also { ImageIO.write(img, format, it) }.toByteArray()

    private fun be16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
    private fun be32(v: Long) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun asc(s: String) = (s + "\u0000").toByteArray(Charsets.ISO_8859_1)

    private class E(val tag: Int, val type: Int, val count: Int, var data: ByteArray)

    private fun ifdSize(es: List<E>) = 2 + 12 * es.size + 4 + es.sumOf { if (it.data.size > 4) it.data.size + (it.data.size and 1) else 0 }

    private fun writeIfd(out: ByteArrayOutputStream, es: List<E>, base: Int, next: Long) {
        var dataAt = base + 2 + 12 * es.size + 4
        out.write(be16(es.size))
        val blobs = ArrayList<ByteArray>()
        for (e in es) {
            out.write(be16(e.tag)); out.write(be16(e.type)); out.write(be32(e.count.toLong()))
            if (e.data.size <= 4) {
                out.write(e.data); repeat(4 - e.data.size) { out.write(0) }
            } else {
                out.write(be32(dataAt.toLong())); blobs += e.data; dataAt += e.data.size + (e.data.size and 1)
            }
        }
        out.write(be32(next))
        blobs.forEach { out.write(it); if (it.size and 1 == 1) out.write(0) }
    }

    /**
     * 假的 EXIF（大端序 TIFF）：相機廠牌型號、轉向 6（直拍）、拍攝時間、作者；
     * Exif 子資料夾有擁有者名字、機身序號、鏡頭序號、廠商資料；GPS 資料夾有經緯度；IFD1 有一張小縮圖。
     */
    private fun fakeExifTiff(thumb: ByteArray): ByteArray {
        val ifd0 = listOf(
            E(0x010F, 2, 8, asc("TestCam")),
            E(0x0110, 2, 8, asc("Model X")),
            E(0x0112, 3, 1, be16(6)),
            E(0x0132, 2, 20, asc("2019:05:01 10:00:00")),
            E(0x013B, 2, 11, asc("Owner Name")),
            E(0x8769, 4, 1, ByteArray(4)),
            E(0x8825, 4, 1, ByteArray(4)),
        )
        val exif = listOf(
            E(0x927C, 7, 16, "MAKERSN-SECRET01".toByteArray()),
            E(0x9003, 2, 20, asc("2019:05:01 10:00:00")),
            E(0xA430, 2, 11, asc("Owner Name")),
            E(0xA431, 2, 12, asc("SN123456789")),
            E(0xA434, 2, 9, asc("Lens 50m")),
            E(0xA435, 2, 11, asc("LENS987654")),
        )
        val gps = listOf(
            E(0x0000, 1, 4, byteArrayOf(2, 3, 0, 0)),
            E(0x0001, 2, 2, asc("N")),
            E(0x0002, 5, 3, be32(25) + be32(1) + be32(2) + be32(1) + be32(0) + be32(1)),
            E(0x0003, 2, 2, asc("E")),
            E(0x0004, 5, 3, be32(121) + be32(1) + be32(30) + be32(1) + be32(0) + be32(1)),
        )
        val ifd1 = listOf(E(0x0201, 4, 1, ByteArray(4)), E(0x0202, 4, 1, be32(thumb.size.toLong())))
        val o0 = 8
        val oExif = o0 + ifdSize(ifd0)
        val oGps = oExif + ifdSize(exif)
        val o1 = oGps + ifdSize(gps)
        val oThumb = o1 + ifdSize(ifd1)
        ifd0[5].data = be32(oExif.toLong()); ifd0[6].data = be32(oGps.toLong()); ifd1[0].data = be32(oThumb.toLong())
        val out = ByteArrayOutputStream()
        out.write("MM".toByteArray()); out.write(be16(42)); out.write(be32(8))
        writeIfd(out, ifd0, o0, o1.toLong())
        writeIfd(out, exif, oExif, 0)
        writeIfd(out, gps, oGps, 0)
        writeIfd(out, ifd1, o1, 0)
        out.write(thumb)
        return out.toByteArray()
    }

    private fun seg(marker: Int, payload: ByteArray) = byteArrayOf(0xFF.toByte(), marker.toByte()) + be16(payload.size + 2) + payload

    private val xmpWithGps = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF><rdf:Description exif:GPSLatitude="25,2.0N" exif:GPSLongitude="121,30.0E" GCamera:MicroVideo="1" GCamera:MicroVideoOffset="1234"/></rdf:RDF></x:xmpmeta>"""

    /** 動態照片接在 JPG 後面的那段影片（MP4 開頭），內容有一段可以辨認的字 */
    private val motionTail: ByteArray = run {
        val ftyp = be32(24) + "ftypmp42".toByteArray() + be32(0) + "isommp42".toByteArray()
        val mdat = "AUDIO-SECRET-VOICE".toByteArray()
        ftyp + be32(8) + "moov".toByteArray() + be32(8L + mdat.size) + "mdat".toByteArray() + mdat
    }

    /** 有 EXIF（位置、序號、小縮圖）、XMP（位置）、MPF、註解，後面接動態照片影片的 JPG */
    private fun dirtyJpeg(name: String = "IMG_0001.jpg", motion: Boolean = true): File {
        val base = encode(image(), "jpg")
        val thumb = encode(image(16, 12), "jpg")
        val tiff = fakeExifTiff(thumb)
        val app1 = seg(0xE1, "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff)
        val xmp = seg(0xE1, "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1) + xmpWithGps.toByteArray())
        val mpf = seg(0xE2, "MPF\u0000".toByteArray(Charsets.ISO_8859_1) + ByteArray(40))
        val com = seg(0xFE, "owner home address".toByteArray())
        val body = base.copyOfRange(2, base.size) // 原本的 SOI 之後（JFIF、量化表、畫面資料、EOI）
        val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app1 + xmp + mpf + com + body + (if (motion) motionTail else ByteArray(0))
        return File(dir, name).apply { writeBytes(bytes); setLastModified(1556676000000L) }
    }

    private fun fields(file: File): List<TiffField> {
        val meta = Sanselan.getMetadata(file) as JpegImageMetadata
        @Suppress("UNCHECKED_CAST")
        return meta.exif.allFields as List<TiffField>
    }

    private fun prepareOk(source: File): AzuImgbedPrepare.Prepared {
        val r = AzuImgbedPrepare.prepare(source, work)
        assertTrue("應該可以傳：" + (r as? Result.Bad)?.reason, r is Result.Ok)
        return (r as Result.Ok).prepared
    }

    // ---------------- 格式判斷（看檔頭，副檔名騙不了） ----------------

    private fun ftyp(major: String, vararg brands: String): ByteArray {
        val body = major.toByteArray() + byteArrayOf(0, 0, 2, 0) + brands.joinToString("").toByteArray()
        return be32(8L + body.size) + "ftyp".toByteArray() + body
    }

    private fun write(name: String, bytes: ByteArray, padTo: Int = 2000) =
        File(dir, name).apply { writeBytes(bytes + ByteArray(maxOf(0, padTo - bytes.size)) { 7 }) }

    @Test
    fun 檔頭判斷_跟圖床同一套() {
        assertEquals(Format.JPG, AzuImgbedPrepare.sniff(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
        assertEquals(Format.PNG, AzuImgbedPrepare.sniff(encode(image(), "png").copyOf(64)))
        assertEquals(Format.GIF, AzuImgbedPrepare.sniff("GIF89a......".toByteArray()))
        assertEquals(Format.WEBP, AzuImgbedPrepare.sniff("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray()))
        assertEquals(Format.AVIF, AzuImgbedPrepare.sniff(ftyp("avif", "avif", "mif1", "miaf")))
        assertEquals(Format.AVIF, AzuImgbedPrepare.sniff(ftyp("mif1", "avif", "mif1")))
        assertEquals(Format.MP4, AzuImgbedPrepare.sniff(ftyp("isom", "isom", "iso2", "avc1", "mp41")))
        val webm = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte(), 0x42, 0x86.toByte(), 0x81.toByte(), 0x01, 0x42, 0x82.toByte(), 0x84.toByte()) + "webm".toByteArray()
        assertEquals(Format.WEBM, AzuImgbedPrepare.sniff(webm))
    }

    @Test
    fun 圖床不收的格式_加入時就擋下_說清楚是哪一種() {
        assertEquals(null to Reject.HEIC, AzuImgbedPrepare.sniffDetail(ftyp("heic", "mif1", "heic")))
        assertEquals(null to Reject.MOV, AzuImgbedPrepare.sniffDetail(ftyp("qt  ", "qt  ")))
        val mkv = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0xA3.toByte(), 0x42, 0x86.toByte(), 0x81.toByte(), 0x01, 0x42, 0x82.toByte(), 0x88.toByte()) + "matroska".toByteArray()
        assertEquals(null to Reject.MKV, AzuImgbedPrepare.sniffDetail(mkv))
        assertEquals(null to Reject.TYPE, AzuImgbedPrepare.sniffDetail("<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".toByteArray()))
        assertEquals(null to Reject.TYPE, AzuImgbedPrepare.sniffDetail("BM6\u0000\u0000\u0000".toByteArray())) // BMP
        assertEquals(null to Reject.TYPE, AzuImgbedPrepare.sniffDetail("II*\u0000\u0008\u0000\u0000\u0000".toByteArray())) // DNG／TIFF
    }

    @Test
    fun 副檔名騙不了() {
        // HEIC 改名成 .jpg、MOV 改名成 .mp4：照檔頭擋下
        assertEquals(Reject.HEIC, (AzuImgbedPrepare.check(write("fake.jpg", ftyp("heic", "mif1", "heic"))) as Check.Bad).reason)
        assertEquals(Reject.MOV, (AzuImgbedPrepare.check(write("fake.mp4", ftyp("qt  ", "qt  "))) as Check.Bad).reason)
        assertEquals(Reject.TYPE, (AzuImgbedPrepare.check(write("fake.png", "<html><script>alert(1)</script></html>".toByteArray())) as Check.Bad).reason)
        // 真的 PNG 取名 .jpg：照 PNG 處理
        val png = File(dir, "really_png.jpg").apply { writeBytes(encode(image(), "png")) }
        assertEquals(Format.PNG, (AzuImgbedPrepare.check(png) as Check.Ok).format)
        assertEquals(Format.PNG, prepareOk(png).format)
    }

    @Test
    fun 大小上限_圖片20MB_影片95MB() {
        fun sized(name: String, head: ByteArray, size: Long) = File(dir, name).apply {
            RandomAccessFile(this, "rw").use { it.write(head); it.setLength(size) }
        }
        val jpgHead = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        assertTrue(AzuImgbedPrepare.check(sized("ok.jpg", jpgHead, AzuImgbedPolicy.IMAGE_MAX)) is Check.Ok)
        assertEquals(Reject.IMAGE_SIZE, (AzuImgbedPrepare.check(sized("big.jpg", jpgHead, AzuImgbedPolicy.IMAGE_MAX + 1)) as Check.Bad).reason)
        val webm = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte(), 0x42, 0x86.toByte(), 0x81.toByte(), 0x01, 0x42, 0x82.toByte(), 0x84.toByte()) + "webm".toByteArray()
        assertTrue(AzuImgbedPrepare.check(sized("ok.webm", webm, AzuImgbedPolicy.VIDEO_MAX)) is Check.Ok)
        assertEquals(Reject.VIDEO_SIZE, (AzuImgbedPrepare.check(sized("big.webm", webm, AzuImgbedPolicy.VIDEO_MAX + 1)) as Check.Bad).reason)
        assertEquals(Reject.EMPTY, (AzuImgbedPrepare.check(File(dir, "empty.jpg").apply { writeBytes(ByteArray(0)) }) as Check.Bad).reason)
        assertEquals(Reject.UNREADABLE, (AzuImgbedPrepare.check(File(dir, "missing.jpg")) as Check.Bad).reason)
    }

    // ---------------- JPG ----------------

    @Test
    fun JPG_去位置複本沒有GPS_原檔md5不變() {
        val src = dirtyJpeg()
        val before = snap(src)
        assertNotNull("測試檔本身要有位置", (Sanselan.getMetadata(src) as JpegImageMetadata).exif.gps)
        val p = prepareOk(src)
        assertUntouched(before, src)
        assertTrue(p.temp)
        assertTrue(p.file.path.startsWith(work.path))
        assertNull("複本不能有 GPS", (Sanselan.getMetadata(p.file) as JpegImageMetadata).exif.gps)
        assertTrue(fields(p.file).none { it.tag == 0x8825 })
        assertFalse("XMP 裡的位置也要拿掉", AzuImgbedClean.containsAny(p.file, listOf("GPSLatitude", "GPSLongitude"), false))
        assertEquals(AzuImgbedPrepare.sha256(p.file), p.sha256)
        assertEquals(p.file.length(), p.length)
    }

    @Test
    fun JPG_相機序號鏡頭序號擁有者名字拿掉_轉向拍攝時間型號留著() {
        val p = prepareOk(dirtyJpeg())
        val f = fields(p.file).associateBy { it.tag }
        assertEquals(6, f.getValue(0x0112).intValue) // 轉向
        assertEquals("2019:05:01 10:00:00", f.getValue(0x9003).stringValue.trim('\u0000')) // 拍攝時間
        assertEquals("Model X", f.getValue(0x0110).stringValue.trim('\u0000')) // 型號
        assertEquals("Lens 50m", f.getValue(0xA434).stringValue.trim('\u0000')) // 鏡頭型號（不是序號）留著
        for (tag in listOf(0xA430, 0xA431, 0xA435, 0x927C, 0x013B, 0x8825)) assertFalse("欄位 0x%04X 要拿掉".format(tag), f.containsKey(tag))
        val text = String(p.file.readBytes(), Charsets.ISO_8859_1)
        for (secret in listOf("SN123456789", "LENS987654", "Owner Name", "MAKERSN", "owner home address")) assertFalse(secret, text.contains(secret))
    }

    @Test
    fun JPG_EXIF小縮圖拿掉() {
        val src = dirtyJpeg()
        val thumb = encode(image(16, 12), "jpg")
        fun hasThumb(f: File) = String(f.readBytes(), Charsets.ISO_8859_1).contains(String(thumb, Charsets.ISO_8859_1))
        // IFD1 的 JPEGInterchangeFormat（0x0201）指到小縮圖
        assertTrue("測試檔本身要有小縮圖", fields(src).any { it.tag == 0x0201 } && hasThumb(src))
        val p = prepareOk(src)
        assertTrue(fields(p.file).none { it.tag == 0x0201 || it.tag == 0x0202 })
        assertFalse("小縮圖的資料也不能留著", hasThumb(p.file))
        assertNull((Sanselan.getMetadata(p.file) as JpegImageMetadata).exifThumbnail)
    }

    @Test
    fun 動態照片_截掉後面的影片後仍是正常JPG() {
        val src = dirtyJpeg("MVIMG_20190501.jpg", motion = true)
        val before = snap(src)
        val p = prepareOk(src)
        assertUntouched(before, src)
        assertEquals(motionTail.size.toLong(), p.trimmed)
        val bytes = p.file.readBytes()
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("AUDIO-SECRET"))
        assertEquals(0xFF.toByte(), bytes[bytes.size - 2]); assertEquals(0xD9.toByte(), bytes[bytes.size - 1]) // 停在 EOI
        val img = ImageIO.read(p.file)
        assertNotNull("要還是看得了的 JPG", img)
        assertEquals(64, img.width); assertEquals(48, img.height)
        // 畫面資料一個像素都沒變（沒有重新壓縮）
        val orig = ImageIO.read(src)
        for (y in 0 until 48 step 7) for (x in 0 until 64 step 7) assertEquals(orig.getRGB(x, y), img.getRGB(x, y))
    }

    @Test
    fun 漸進式JPG也照抄畫面資料() {
        // ImageIO 寫漸進式 JPG（多段 SOS，中間夾著 DHT）
        val writer = ImageIO.getImageWritersByFormatName("jpg").next()
        val param = writer.defaultWriteParam.apply { progressiveMode = javax.imageio.ImageWriteParam.MODE_DEFAULT }
        val out = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(out).use { ios -> writer.output = ios; writer.write(null, javax.imageio.IIOImage(image(), null, null), param) }
        val src = File(dir, "progressive.jpg").apply { writeBytes(out.toByteArray()) }
        val p = prepareOk(src)
        assertNotNull(ImageIO.read(p.file))
        assertEquals(md5(src), md5(p.file)) // 本來就沒有 EXIF：清完應該一模一樣
    }

    @Test
    fun JPG結構壞掉_不傳() {
        val src = File(dir, "broken.jpg").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0x7F, 0x00) + ByteArray(30)) }
        val r = AzuImgbedPrepare.prepare(src, work)
        assertTrue(r is Result.Bad)
        assertTrue(work.listFiles().orEmpty().none { it.length() > 0 }) // 沒留下半個複本
    }

    // ---------------- PNG ----------------

    private fun pngChunk(type: String, data: ByteArray): ByteArray {
        val t = type.toByteArray(Charsets.ISO_8859_1)
        val crc = java.util.zip.CRC32().apply { update(t); update(data) }.value
        return be32(data.size.toLong()) + t + data + be32(crc)
    }

    @Test
    fun PNG_eXIf和XMP的位置拿掉_轉向留著_原檔不變() {
        val base = encode(image(), "png")
        val ihdrEnd = 8 + 8 + 13 + 4 // 簽名＋IHDR
        val tiff = fakeExifTiff(ByteArray(0))
        val extra = pngChunk("eXIf", tiff) +
            pngChunk("iTXt", "XML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + xmpWithGps.toByteArray()) +
            pngChunk("tEXt", "Comment\u0000owner home address".toByteArray(Charsets.ISO_8859_1))
        val bytes = base.copyOfRange(0, ihdrEnd) + extra + base.copyOfRange(ihdrEnd, base.size) + "TRAILING-SECRET".toByteArray()
        val src = File(dir, "shot.png").apply { writeBytes(bytes); setLastModified(1556676000000L) }
        val before = snap(src)
        val p = prepareOk(src)
        assertUntouched(before, src)
        assertNotNull(ImageIO.read(p.file))
        val text = String(p.file.readBytes(), Charsets.ISO_8859_1)
        for (s in listOf("GPSLatitude", "owner home address", "TRAILING-SECRET", "SN123456789", "iTXt", "tEXt")) assertFalse(s, text.contains(s))
        assertTrue("轉向要留著（eXIf 還在）", text.contains("eXIf"))
        assertTrue(AzuImgbedClean.pngIsClean(p.file))
    }

    // ---------------- WebP ----------------

    /** 1×1 的無損 WebP（常見的格式偵測用小圖） */
    private val tinyVp8l = Base64.getDecoder().decode("UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA==")

    private fun le32(v: Long) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    @Test
    fun WebP_XMP拿掉_EXIF只留白名單_畫面資料不變() {
        val vp8l = tinyVp8l.copyOfRange(12, tinyVp8l.size) // VP8L 區塊（含標頭）
        val vp8x = "VP8X".toByteArray() + le32(10) + byteArrayOf(0x0C, 0, 0, 0, 0, 0, 0, 0, 0, 0) // EXIF＋XMP 旗標，1×1
        val tiff = fakeExifTiff(ByteArray(0))
        val exif = "EXIF".toByteArray() + le32(tiff.size.toLong()) + tiff + (if (tiff.size % 2 == 1) byteArrayOf(0) else ByteArray(0))
        val xmpBytes = xmpWithGps.toByteArray()
        val xmp = "XMP ".toByteArray() + le32(xmpBytes.size.toLong()) + xmpBytes + (if (xmpBytes.size % 2 == 1) byteArrayOf(0) else ByteArray(0))
        val body = "WEBP".toByteArray() + vp8x + vp8l + exif + xmp
        val src = File(dir, "pic.webp").apply { writeBytes("RIFF".toByteArray() + le32(body.size.toLong()) + body) }
        val before = snap(src)
        val p = prepareOk(src)
        assertUntouched(before, src)
        val out = p.file.readBytes()
        val text = String(out, Charsets.ISO_8859_1)
        assertFalse(text.contains("GPSLatitude")); assertFalse(text.contains("XMP ")); assertFalse(text.contains("SN123456789"))
        assertTrue(text.contains(String(vp8l, Charsets.ISO_8859_1))) // 畫面資料原樣
        assertEquals(out.size - 8L, (out[4].toLong() and 0xFF) or ((out[5].toLong() and 0xFF) shl 8) or ((out[6].toLong() and 0xFF) shl 16))
        assertEquals(0x08, out[20].toInt() and 0x0C) // VP8X 旗標：只剩 EXIF，沒有 XMP
        assertTrue(AzuImgbedClean.webpIsClean(p.file))
    }

    // ---------------- GIF、WebM、MP4、AVIF ----------------

    @Test
    fun GIF沒有位置_直接送原檔不複製() {
        val src = File(dir, "anim.gif").apply { writeBytes(encode(image(), "gif")) }
        val before = snap(src)
        val p = prepareOk(src)
        assertFalse(p.temp)
        assertEquals(src, p.file)
        assertUntouched(before, src)
        assertEquals(md5(src).length, 32)
    }

    @Test
    fun GIF的XMP裡有位置_去不掉就不傳() {
        val gif = encode(image(), "gif")
        val src = File(dir, "loc.gif").apply { writeBytes(gif.copyOf(gif.size - 1) + "!ÿ\u000BXMP DataXMP".toByteArray(Charsets.ISO_8859_1) + xmpWithGps.toByteArray() + byteArrayOf(0, 0x3B)) }
        assertEquals(Reject.LOCATION, (AzuImgbedPrepare.check(src) as Check.Bad).reason)
    }

    @Test
    fun WebM標籤寫了位置_不傳() {
        val head = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte(), 0x42, 0x86.toByte(), 0x81.toByte(), 0x01, 0x42, 0x82.toByte(), 0x84.toByte()) + "webm".toByteArray()
        val clean = write("clip.webm", head + ByteArray(5000) { (it * 7).toByte() })
        assertTrue(AzuImgbedPrepare.check(clean) is Check.Ok)
        val located = write("loc.webm", head + ByteArray(3000) + "RECORDING_LOCATION+25.0330+121.5654/".toByteArray())
        assertEquals(Reject.LOCATION, (AzuImgbedPrepare.check(located) as Check.Bad).reason)
    }

    private fun box(type: String, vararg children: ByteArray): ByteArray {
        val body = children.fold(ByteArray(0)) { a, b -> a + b }
        return be32(8L + body.size) + type.toByteArray(Charsets.ISO_8859_1) + body
    }

    private fun mp4(vararg moovChildren: ByteArray) =
        ftyp("isom", "isom", "iso2", "avc1", "mp41") + box("moov", *moovChildren) + box("mdat", ByteArray(4000) { (it % 251).toByte() })

    @Test
    fun MP4的位置_複本上抹掉_原檔不變() {
        val xyz = box("©xyz", byteArrayOf(0, 18, 0x15, 0xC7.toByte()) + "+25.0330+121.5654/".toByteArray())
        val src = File(dir, "VID_0001.mp4").apply { writeBytes(mp4(box("udta", xyz))); setLastModified(1556676000000L) }
        val before = snap(src)
        assertEquals(1, AzuLocationStrip.scan(src, patch = false))
        val p = prepareOk(src)
        assertUntouched(before, src)
        assertTrue(p.temp)
        assertEquals(0, AzuLocationStrip.scan(p.file, patch = false))
        assertFalse(String(p.file.readBytes(), Charsets.ISO_8859_1).contains("+25.0330"))
        assertEquals(src.length(), p.file.length())
        assertEquals(AzuImgbedPrepare.sha256(p.file), p.sha256)
    }

    @Test
    fun MP4沒有位置_直接送原檔() {
        val src = File(dir, "plain.mp4").apply { writeBytes(mp4(box("mvhd", ByteArray(100)))) }
        val p = prepareOk(src)
        assertFalse(p.temp)
        assertEquals(src, p.file)
    }

    @Test
    fun MP4的XMP寫了位置_沒有xyz也不傳() {
        // 審查抓到：©xyz 是空的（AzuLocationStrip 找到 0 處）時原本直接送原檔，沒看 XMP 裡的 GPSLatitude
        val xmp = box("uuid", ByteArray(16) + "<x:xmpmeta><exif:GPSLatitude>25,1.98N</exif:GPSLatitude></x:xmpmeta>".toByteArray())
        val src = File(dir, "edited.mp4").apply { writeBytes(mp4(box("mvhd", ByteArray(100)), box("udta", xmp))) }
        val before = snap(src)
        assertEquals(Reject.LOCATION, (AzuImgbedPrepare.check(src) as Check.Bad).reason)
        assertEquals(Reject.LOCATION, (AzuImgbedPrepare.prepare(src, work) as Result.Bad).reason)
        assertUntouched(before, src)
    }

    @Test
    fun GoPro整條GPS軌跡_去不掉就不傳() {
        val stsd = box("stsd", ByteArray(8) + box("gpmd", ByteArray(16)))
        val trak = box("trak", box("mdia", box("minf", box("stbl", stsd))))
        val src = File(dir, "GOPR0001.mp4").apply { writeBytes(mp4(trak)) }
        assertEquals(Reject.LOCATION, (AzuImgbedPrepare.check(src) as Check.Bad).reason)
        assertEquals(Reject.LOCATION, (AzuImgbedPrepare.prepare(src, work) as Result.Bad).reason)
    }

    @Test
    fun JFIF裡的縮圖_複本上拿掉() {
        // JFIF 1.02 可以在 APP0 放 RGB 縮圖（可能是裁切前的畫面）；安全審查 12/13：原本整段照抄、也被當成乾淨
        val thumb = "THUMBNAILRGB".toByteArray() // 2×2 RGB＝12 個位元組
        val app0 = seg(0xE0, "JFIF\u0000".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(1, 2, 0, 0, 1, 0, 1, 2, 2) + thumb)
        val base = encode(image(), "jpg")
        val src = File(dir, "jfif_thumb.jpg").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app0 + base.copyOfRange(2, base.size)) }
        assertFalse(AzuImgbedClean.jpegIsClean(src))
        val p = prepareOk(src)
        assertTrue(p.temp)
        assertFalse(String(p.file.readBytes(), Charsets.ISO_8859_1).contains("THUMBNAILRGB"))
        assertTrue(AzuImgbedClean.jpegIsClean(p.file))
    }

    @Test
    fun 行車紀錄器的GPS段_去不掉就不傳() {
        // Novatek 方案：moov 裡有「gps 」索引，座標在以「GPS 」開頭的 free 區塊（安全審查 12/13：原本整段照送）
        val gpsIndex = File(dir, "DASH_A.mp4").apply { writeBytes(mp4(box("mvhd", ByteArray(100)), box("gps ", ByteArray(16)))) }
        assertEquals(Reject.LOCATION, (AzuImgbedPrepare.check(gpsIndex) as Check.Bad).reason)
        val gpsFree = File(dir, "DASH_B.mp4").apply {
            writeBytes(mp4(box("mvhd", ByteArray(100))) + box("free", ByteArray(4) + "GPS ".toByteArray() + "+25.0330+121.5654".toByteArray()))
        }
        assertEquals(Reject.LOCATION, (AzuImgbedPrepare.check(gpsFree) as Check.Bad).reason)
        assertEquals(Reject.LOCATION, (AzuImgbedPrepare.prepare(gpsFree, work) as Result.Bad).reason)
    }

    @Test
    fun Sony的即時資料軌_去不掉就不傳() {
        val stsd = box("stsd", ByteArray(8) + box("rtmd", ByteArray(16)))
        val src = File(dir, "C0001.mp4").apply { writeBytes(mp4(box("trak", box("mdia", box("minf", box("stbl", stsd)))))) }
        assertEquals(Reject.LOCATION, (AzuImgbedPrepare.check(src) as Check.Bad).reason)
    }

    @Test
    fun 一般影片的free補空區塊_照常直接送() {
        val src = File(dir, "phone.mp4").apply { writeBytes(mp4(box("mvhd", ByteArray(100)), box("free", ByteArray(64))) + box("free", ByteArray(32))) }
        val p = prepareOk(src)
        assertFalse(p.temp)
    }

    // ---------------- 其他 ----------------

    @Test
    fun 手機空間不夠做複本_先不傳() {
        val src = dirtyJpeg()
        val r = AzuImgbedPrepare.prepare(src, work) { 10L * 1024 * 1024 }
        assertEquals(Reject.SPACE, (r as Result.Bad).reason)
    }

    @Test
    fun 指紋是送出那個檔的SHA256() {
        val src = File(dir, "x.gif").apply { writeBytes(encode(image(), "gif")) }
        val expected = MessageDigest.getInstance("SHA-256").digest(src.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals(expected, AzuImgbedPrepare.sha256(src))
        assertEquals(64, expected.length)
    }

    @Test
    fun 白名單過濾_沒有要留的欄位就整段拿掉() {
        // 只有 GPS 指標的 EXIF：清完什麼都不剩
        val out = ByteArrayOutputStream()
        out.write("MM".toByteArray()); out.write(be16(42)); out.write(be32(8))
        writeIfd(out, listOf(E(0x8825, 4, 1, be32(26))), 8, 0)
        writeIfd(out, listOf(E(0x0001, 2, 2, asc("N"))), 26, 0)
        assertNull(AzuImgbedClean.filterTiff(out.toByteArray()))
        val kept = AzuImgbedClean.filterTiff(fakeExifTiff(ByteArray(10)))!!
        assertFalse(AzuImgbedClean.tiffHasPrivate(kept))
        assertTrue(AzuImgbedClean.tiffHasPrivate(fakeExifTiff(ByteArray(10))))
        assertArrayEquals("MM".toByteArray(), kept.copyOf(2))
    }

    @Test
    fun 上傳到一半被砍掉_留下的暫存檔在下次工作開始時清掉() {
        // 模擬器實測：當掉、重開機時那一筆去掉位置後的暫存檔會留在快取，原本要等一天才清
        val root = File(dir, "azu_upload")
        File(root, "49/clean").mkdirs()
        File(root, "49/clean/upload.jpg").writeBytes(ByteArray(100))
        File(root, "62").mkdirs()
        File(root, "62/x.part").writeBytes(ByteArray(10))
        AzuImgbedPrepare.clearLeftovers(root)
        assertTrue(root.isDirectory)
        assertEquals(0, root.listFiles()!!.size)
        // 資料夾不存在也不會出錯
        AzuImgbedPrepare.clearLeftovers(File(dir, "nothing"))
    }
}
