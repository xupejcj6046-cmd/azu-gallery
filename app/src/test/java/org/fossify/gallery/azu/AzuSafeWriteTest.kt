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
