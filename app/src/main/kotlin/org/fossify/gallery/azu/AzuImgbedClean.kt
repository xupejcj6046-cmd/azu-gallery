package org.fossify.gallery.azu

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * Azu 相簿 azu24：上傳到圖床前，在「複本」上拿掉照片裡不該公開的資料（純 java.io，電腦上就能測）。
 * 使用者 12/13 選的做法（規格第三節第 1、3 題 A）：
 * - 拿掉：拍攝地點（EXIF 的 GPS、XMP 裡的位置）、相機序號、鏡頭序號、擁有者名字，
 *   另外連同廠商自訂資料（MakerNote，常常藏序號）、圖說、作者、唯一編號這些也一起拿掉；
 * - 留著：拍攝時間、相機型號、轉向（不然直的照片會變橫的）、曝光這類拍攝參數、色彩描述檔；
 * - JPG 裡另外附的 EXIF 小縮圖拿掉（用相簿裁切過的照片，那張小縮圖可能還是裁切前的畫面）；
 * - 動態照片：JPG 照片結束（EOI）之後接的影片、Samsung 的檔尾資料一律截掉，只傳照片那部分。
 * 做法是「只抄白名單」：EXIF 重新組一份只有允許欄位的，XMP 整段不抄（裡面可能有位置、動態照片的影片位置）。
 * 畫面的壓縮資料一個位元組都不動（不重新壓縮、畫質不變）。原檔只讀，寫的都是另一個檔案。
 */
object AzuImgbedClean {

    class Broken(message: String) : IOException(message)

    /** 清完的結果：trimmed＝截掉的檔尾（動態照片的影片等）有幾個位元組 */
    class Result(val trimmed: Long)

    // ---------------- EXIF（TIFF 結構）只抄白名單 ----------------

    /** 第一層（IFD0）留下的欄位：相機廠牌、型號、轉向、解析度、軟體、修改時間 */
    private val KEEP_IFD0 = setOf(0x010F, 0x0110, 0x0112, 0x011A, 0x011B, 0x0128, 0x0131, 0x0132, 0x0213)

    /** Exif 子資料夾留下的欄位：拍攝時間（含時區、毫秒）、曝光參數、色彩空間、尺寸、鏡頭型號（不含序號） */
    private val KEEP_EXIF = setOf(
        0x829A, 0x829D, 0x8822, 0x8827, 0x8830, 0x9000, 0x9003, 0x9004, 0x9010, 0x9011, 0x9012, 0x9101,
        0x9201, 0x9202, 0x9203, 0x9204, 0x9205, 0x9207, 0x9208, 0x9209, 0x920A, 0x9290, 0x9291, 0x9292,
        0xA000, 0xA001, 0xA002, 0xA003, 0xA402, 0xA403, 0xA404, 0xA405, 0xA406, 0xA433, 0xA434,
    )
    private const val TAG_EXIF_IFD = 0x8769
    private const val TAG_GPS_IFD = 0x8825
    private val TYPE_SIZE = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8, 4) // 13＝子資料夾的位置

    /** 丟掉不要的位元組（OutputStream.nullOutputStream 要 Android 13 才有） */
    private object NullOut : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }
    private const val MAX_ENTRIES = 1000

    private class Entry(val tag: Int, val type: Int, val count: Long, val value: ByteArray)

    private class Tiff(val b: ByteArray, val start: Int, val end: Int) {
        val le: Boolean = when {
            end - start < 8 -> throw Broken("short tiff")
            b[start] == 'I'.code.toByte() && b[start + 1] == 'I'.code.toByte() -> true
            b[start] == 'M'.code.toByte() && b[start + 1] == 'M'.code.toByte() -> false
            else -> throw Broken("tiff order")
        }

        fun u16(at: Int): Int {
            if (at < start || at + 2 > end) throw Broken("range")
            val a = b[at].toInt() and 0xFF
            val c = b[at + 1].toInt() and 0xFF
            return if (le) a or (c shl 8) else (a shl 8) or c
        }

        fun u32(at: Int): Long {
            if (at < start || at + 4 > end) throw Broken("range")
            val x = (0 until 4).map { b[at + it].toLong() and 0xFF }
            return if (le) x[0] or (x[1] shl 8) or (x[2] shl 16) or (x[3] shl 24) else (x[0] shl 24) or (x[1] shl 16) or (x[2] shl 8) or x[3]
        }

        /** all＝連看不懂的類型、太大的值也列出欄位編號（值是空的），檢查有沒有不該有的欄位用 */
        fun ifd(offset: Long, all: Boolean = false): List<Entry> {
            val at = start + offset
            if (offset < 8 || at + 2 > end) throw Broken("ifd offset")
            val n = u16(at.toInt())
            if (n > MAX_ENTRIES) throw Broken("ifd size")
            val list = ArrayList<Entry>(n)
            for (i in 0 until n) {
                val e = at.toInt() + 2 + 12 * i
                val tag = u16(e)
                val type = u16(e + 2)
                val count = u32(e + 4)
                val size = if (type in 1..13) TYPE_SIZE[type] * count else Long.MAX_VALUE
                if (size > 65536) {
                    if (all) list += Entry(tag, type, count, ByteArray(0)) // 看不懂的類型、太大的值不抄
                    continue
                }
                val value = if (size <= 4) {
                    if (e + 8 + 4 > end) throw Broken("range")
                    b.copyOfRange(e + 8, e + 8 + size.toInt())
                } else {
                    val vo = start + u32(e + 8)
                    if (vo < start || vo + size > end) throw Broken("value range")
                    b.copyOfRange(vo.toInt(), (vo + size).toInt())
                }
                list += Entry(tag, type, count, value)
            }
            return list
        }

        /** 欄位裡存的 4 個位元組當成位置 */
        fun pointer(value: ByteArray): Long {
            if (value.size != 4) throw Broken("pointer")
            val x = value.map { it.toLong() and 0xFF }
            return if (le) x[0] or (x[1] shl 8) or (x[2] shl 16) or (x[3] shl 24) else (x[0] shl 24) or (x[1] shl 16) or (x[2] shl 8) or x[3]
        }

        fun ifd0Offset(): Long {
            if (u16(start + 2) != 42) throw Broken("tiff magic")
            return u32(start + 4)
        }
    }

    private class Writer(val le: Boolean) {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) {
            if (le) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) } else { out.write((v shr 8) and 0xFF); out.write(v and 0xFF) }
        }

        fun u32(v: Long) {
            if (le) for (i in 0 until 4) out.write(((v shr (8 * i)) and 0xFF).toInt())
            else for (i in 3 downTo 0) out.write(((v shr (8 * i)) and 0xFF).toInt())
        }
    }

    /** 一層資料夾的大小（含放不下 4 個位元組的值），值都對齊偶數位置 */
    private fun ifdSize(entries: List<Entry>): Int {
        var size = 2 + 12 * entries.size + 4
        for (e in entries) if (e.value.size > 4) size += e.value.size + (e.value.size and 1)
        return size
    }

    private fun writeIfd(w: Writer, entries: List<Entry>, at: Int, exifPointer: (() -> Long)?) {
        var dataAt = at + 2 + 12 * entries.size + 4
        w.u16(entries.size)
        val blobs = ArrayList<ByteArray>()
        for (e in entries) {
            w.u16(e.tag)
            w.u16(e.type)
            w.u32(e.count)
            if (e.tag == TAG_EXIF_IFD && exifPointer != null) {
                w.u32(exifPointer())
            } else if (e.value.size <= 4) {
                w.out.write(e.value)
                repeat(4 - e.value.size) { w.out.write(0) }
            } else {
                w.u32(dataAt.toLong())
                blobs += e.value
                dataAt += e.value.size + (e.value.size and 1)
            }
        }
        w.u32(0) // 沒有下一層（IFD1 就是小縮圖，不抄）
        for (blob in blobs) {
            w.out.write(blob)
            if (blob.size and 1 == 1) w.out.write(0)
        }
    }

    /**
     * 把一段 TIFF（EXIF 的本體）重新組成只有白名單欄位的新 TIFF，位元組順序跟原本一樣。
     * 沒有任何要留的欄位就回傳 null（整段 EXIF 拿掉）。結構看不懂丟 [Broken]（呼叫的人整段不抄）。
     */
    fun filterTiff(b: ByteArray, start: Int = 0, end: Int = b.size): ByteArray? {
        val t = Tiff(b, start, end)
        val ifd0 = t.ifd(t.ifd0Offset())
        val keep0 = ifd0.filter { it.tag in KEEP_IFD0 }.sortedBy { it.tag }.toMutableList()
        val exifEntry = ifd0.firstOrNull { it.tag == TAG_EXIF_IFD && it.value.size == 4 }
        val exif = exifEntry?.let {
            try {
                val off = t.pointer(it.value)
                t.ifd(off).filter { e -> e.tag in KEEP_EXIF }.sortedBy { e -> e.tag }
            } catch (e: Broken) {
                emptyList()
            }
        } ?: emptyList()
        if (exif.isNotEmpty()) keep0 += Entry(TAG_EXIF_IFD, 4, 1, ByteArray(4))
        keep0.sortBy { it.tag }
        if (keep0.isEmpty()) return null

        val w = Writer(t.le)
        w.out.write(if (t.le) byteArrayOf(0x49, 0x49) else byteArrayOf(0x4D, 0x4D))
        w.u16(42)
        w.u32(8)
        val exifAt = 8 + ifdSize(keep0)
        writeIfd(w, keep0, 8) { exifAt.toLong() }
        if (exif.isNotEmpty()) writeIfd(w, exif, exifAt, null)
        return w.out.toByteArray()
    }

    /** 這段 TIFF 裡還有沒有位置資料夾、小縮圖（下一層）、序號這些不該有的欄位（檢查清完的結果用） */
    fun tiffHasPrivate(b: ByteArray, start: Int = 0, end: Int = b.size): Boolean {
        val t = Tiff(b, start, end)
        val off0 = t.ifd0Offset()
        val ifd0 = t.ifd(off0, all = true)
        val n0 = t.u16((start + off0).toInt())
        if (t.u32((start + off0 + 2 + 12 * n0).toInt()) != 0L) return true // 還有 IFD1（小縮圖）
        if (ifd0.any { it.tag != TAG_EXIF_IFD && it.tag !in KEEP_IFD0 }) return true // 含位置資料夾（0x8825）
        val exifEntry = ifd0.firstOrNull { it.tag == TAG_EXIF_IFD } ?: return false
        return t.ifd(t.pointer(exifEntry.value), all = true).any { it.tag !in KEEP_EXIF }
    }

    // ---------------- JPG ----------------

    private val EXIF_ID = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)
    private val ICC_ID = "ICC_PROFILE\u0000".toByteArray(Charsets.ISO_8859_1)
    private val ADOBE_ID = "Adobe".toByteArray(Charsets.ISO_8859_1)
    private val JFIF_ID = "JFIF\u0000".toByteArray(Charsets.ISO_8859_1)

    private fun startsWith(data: ByteArray, prefix: ByteArray) = data.size >= prefix.size && prefix.indices.all { data[it] == prefix[it] }

    private fun InputStream.u8(): Int {
        val v = read()
        if (v < 0) throw EOFException()
        return v
    }

    private fun InputStream.exactly(n: Int): ByteArray {
        val out = ByteArray(n)
        var got = 0
        while (got < n) {
            val r = read(out, got, n - got)
            if (r < 0) throw EOFException()
            got += r
        }
        return out
    }

    private fun OutputStream.segment(marker: Int, payload: ByteArray) {
        val len = payload.size + 2
        if (len > 0xFFFF) throw Broken("segment too big")
        write(0xFF); write(marker); write(len shr 8); write(len and 0xFF); write(payload)
    }

    /**
     * 讀一個 JPG（source 只讀），寫出清過的到 target。照片的壓縮資料原樣照抄，EOI 之後的東西（動態照片的影片、
     * Samsung 檔尾）不抄。看不懂的結構丟 [Broken]。
     */
    fun jpeg(source: File, target: File): Result {
        val total = source.length()
        var consumed = 0L
        val input = object : BufferedInputStream(source.inputStream(), 256 * 1024) {
            override fun read(): Int = super.read().also { if (it >= 0) consumed++ }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) consumed += it }
        }
        input.use { inp ->
            BufferedOutputStream(target.outputStream(), 256 * 1024).use { out ->
                if (inp.u8() != 0xFF || inp.u8() != 0xD8) throw Broken("not jpeg")
                out.write(0xFF); out.write(0xD8)
                var exifWritten = false
                var marker = nextMarker(inp)
                while (true) {
                    when (marker) {
                        0xD9 -> { out.write(0xFF); out.write(0xD9); break }
                        0x01, in 0xD0..0xD7 -> { out.write(0xFF); out.write(marker); marker = nextMarker(inp); continue }
                    }
                    val len = (inp.u8() shl 8) or inp.u8()
                    if (len < 2) throw Broken("segment length")
                    val payload = inp.exactly(len - 2)
                    when (marker) {
                        // JFIF 只抄前 14 個位元組（版本、解析度），縮圖寬高寫 0、後面的 RGB 縮圖不抄（可能是裁切前的畫面）；JFXX（小縮圖）不抄
                        0xE0 -> if (startsWith(payload, JFIF_ID) && payload.size >= 14) out.segment(marker, payload.copyOf(14).also { it[12] = 0; it[13] = 0 })
                        0xE1 -> if (!exifWritten && startsWith(payload, EXIF_ID)) {
                            exifWritten = true
                            val filtered = try {
                                filterTiff(payload, EXIF_ID.size, payload.size)
                            } catch (e: Broken) {
                                null // EXIF 壞掉看不懂：整段不抄（寧可多拿掉，也不要漏掉位置）
                            }
                            if (filtered != null) out.segment(marker, EXIF_ID + filtered)
                        } // XMP、第二段 EXIF 都不抄
                        0xE2 -> if (startsWith(payload, ICC_ID)) out.segment(marker, payload) // MPF（多張圖的索引）不抄
                        0xEE -> if (startsWith(payload, ADOBE_ID)) out.segment(marker, payload) // 色彩轉換要用到
                        in 0xE3..0xEF, 0xFE -> Unit // 其他 APPn、註解不抄
                        0xDA -> {
                            out.segment(marker, payload)
                            marker = copyScan(inp, out)
                            continue
                        }

                        else -> out.segment(marker, payload) // DQT、DHT、SOF、DRI…畫面要用的照抄
                    }
                    marker = nextMarker(inp)
                }
            }
        }
        return Result(total - consumed)
    }

    /** 下一個標記（跳過填充用的 FF） */
    private fun nextMarker(inp: InputStream): Int {
        if (inp.u8() != 0xFF) throw Broken("marker expected")
        var m = inp.u8()
        while (m == 0xFF) m = inp.u8()
        return m
    }

    /** 照抄壓縮資料直到遇到下一個不是 RST 的標記，回傳那個標記 */
    private fun copyScan(inp: InputStream, out: OutputStream): Int {
        while (true) {
            val v = inp.u8()
            if (v != 0xFF) { out.write(v); continue }
            var m = inp.u8()
            while (m == 0xFF) m = inp.u8()
            if (m == 0x00 || m in 0xD0..0xD7) { out.write(0xFF); out.write(m); continue }
            return m
        }
    }

    /** 檢查清過的 JPG：結構完整、到 EOI 剛好結束、沒有 XMP、EXIF 裡沒有位置／小縮圖／序號 */
    fun jpegIsClean(file: File): Boolean = try {
        var ok = true
        file.inputStream().buffered().use { inp ->
            if (inp.u8() != 0xFF || inp.u8() != 0xD8) return false
            var marker = nextMarker(inp)
            loop@ while (true) {
                when (marker) {
                    0xD9 -> break@loop
                    0x01, in 0xD0..0xD7 -> { marker = nextMarker(inp); continue@loop }
                }
                val len = (inp.u8() shl 8) or inp.u8()
                val payload = inp.exactly(len - 2)
                when (marker) {
                    0xE1 -> if (!startsWith(payload, EXIF_ID) || tiffHasPrivate(payload, EXIF_ID.size, payload.size)) ok = false
                    0xE0 -> if (!startsWith(payload, JFIF_ID) || payload.size != 14 || payload[12].toInt() != 0 || payload[13].toInt() != 0) ok = false // 帶縮圖的 JFIF、JFXX 要重做
                    0xE2 -> if (!startsWith(payload, ICC_ID)) ok = false
                    in 0xE3..0xED, 0xEF, 0xFE -> ok = false
                    0xDA -> { marker = copyScan(inp, NullOut); continue@loop }
                }
                marker = nextMarker(inp)
            }
            if (inp.read() >= 0) ok = false // EOI 後面還有東西
        }
        ok
    } catch (e: IOException) {
        false
    }

    // ---------------- PNG ----------------

    private val PNG_SIG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /** 畫面要用的、無害的輔助區塊；其他（文字 tEXt／zTXt／iTXt 裡可能有 XMP 位置、tIME、看不懂的）都不抄 */
    private val PNG_KEEP = setOf(
        "IHDR", "PLTE", "IDAT", "IEND", "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "sBIT", "bKGD", "pHYs",
        "hIST", "sPLT", "cICP", "mDCV", "cLLI", "acTL", "fcTL", "fdAT",
    )

    private fun pngChunk(out: OutputStream, type: String, data: ByteArray) {
        val t = type.toByteArray(Charsets.ISO_8859_1)
        val crc = java.util.zip.CRC32().apply { update(t); update(data) }.value
        out.write(intBytes(data.size.toLong())); out.write(t); out.write(data); out.write(intBytes(crc))
    }

    private fun intBytes(v: Long) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    private fun readU32(inp: InputStream): Long = (inp.u8().toLong() shl 24) or (inp.u8().toLong() shl 16) or (inp.u8().toLong() shl 8) or inp.u8().toLong()

    private fun copyN(inp: InputStream, out: OutputStream, n: Long) {
        val buf = ByteArray(64 * 1024)
        var left = n
        while (left > 0) {
            val r = inp.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (r < 0) throw EOFException()
            out.write(buf, 0, r)
            left -= r
        }
    }

    private fun skipN(inp: InputStream, n: Long) = copyN(inp, NullOut, n)

    /** 讀一個 PNG，寫出清過的：eXIf 只抄白名單欄位，文字區塊、時間、看不懂的輔助區塊不抄，IEND 之後的東西不抄 */
    fun png(source: File, target: File): Result {
        var consumed = 8L
        source.inputStream().buffered(256 * 1024).use { inp ->
            BufferedOutputStream(target.outputStream(), 256 * 1024).use { out ->
                if (!inp.exactly(8).contentEquals(PNG_SIG)) throw Broken("not png")
                out.write(PNG_SIG)
                var sawEnd = false
                while (!sawEnd) {
                    val len = readU32(inp)
                    if (len > Int.MAX_VALUE) throw Broken("chunk length")
                    val typeBytes = inp.exactly(4)
                    val type = String(typeBytes, Charsets.ISO_8859_1)
                    consumed += 12 + len
                    when {
                        type == "IEND" -> {
                            skipN(inp, len + 4)
                            pngChunk(out, "IEND", ByteArray(0))
                            sawEnd = true
                        }

                        type == "eXIf" -> {
                            if (len > 1024 * 1024) throw Broken("exif too big")
                            val data = inp.exactly(len.toInt())
                            skipN(inp, 4)
                            val from = if (startsWith(data, EXIF_ID)) EXIF_ID.size else 0
                            val filtered = try { filterTiff(data, from, data.size) } catch (e: Broken) { null }
                            if (filtered != null) pngChunk(out, "eXIf", filtered)
                        }

                        type in PNG_KEEP || (typeBytes[0].toInt() and 0x20) == 0 -> {
                            // 關鍵區塊（第一個字母大寫）一定要留，不然看不了；原樣照抄（含 CRC）
                            out.write(intBytes(len)); out.write(typeBytes)
                            copyN(inp, out, len + 4)
                        }

                        else -> skipN(inp, len + 4)
                    }
                }
            }
        }
        return Result(source.length() - consumed)
    }

    /** 檢查清過的 PNG：沒有文字區塊、eXIf 只有白名單、IEND 後面沒東西 */
    fun pngIsClean(file: File): Boolean = try {
        file.inputStream().buffered().use { inp ->
            if (!inp.exactly(8).contentEquals(PNG_SIG)) return false
            var type = ""
            while (type != "IEND") {
                val len = readU32(inp)
                type = String(inp.exactly(4), Charsets.ISO_8859_1)
                if (type == "eXIf") {
                    val data = inp.exactly(len.toInt())
                    if (tiffHasPrivate(data)) return false
                    skipN(inp, 4)
                } else {
                    if (type != "IEND" && type !in PNG_KEEP && (type[0].code and 0x20) != 0) return false
                    skipN(inp, len + 4)
                }
            }
            inp.read() < 0 // IEND 後面不能還有東西
        }
    } catch (e: IOException) {
        false
    }

    // ---------------- WebP ----------------

    private val WEBP_KEEP = setOf("VP8 ", "VP8L", "VP8X", "ALPH", "ANIM", "ANMF", "ICCP")

    private fun le32(b: ByteArray, at: Int): Long =
        (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)

    private fun le32Bytes(v: Long) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    /** 讀一個 WebP，寫出清過的：XMP 不抄、EXIF 只抄白名單，看不懂的區塊不抄，VP8X 的旗標和 RIFF 大小跟著改 */
    fun webp(source: File, target: File): Result {
        var consumed = 12L
        source.inputStream().buffered(256 * 1024).use { inp ->
            RandomAccessFile(target, "rw").use { raf ->
                raf.setLength(0)
                val head = inp.exactly(12)
                if (String(head, 0, 4, Charsets.ISO_8859_1) != "RIFF" || String(head, 8, 4, Charsets.ISO_8859_1) != "WEBP") throw Broken("not webp")
                val riffEnd = 8 + le32(head, 4)
                val out = object : OutputStream() {
                    override fun write(b: Int) = raf.write(b)
                    override fun write(b: ByteArray, off: Int, len: Int) = raf.write(b, off, len)
                }
                val buffered = BufferedOutputStream(out, 256 * 1024)
                buffered.write(head)
                var vp8xFlagsAt = -1L
                var written = 12L
                var hasExif = false
                while (consumed + 8 <= riffEnd) {
                    val ch = try { inp.exactly(8) } catch (e: EOFException) { break }
                    val type = String(ch, 0, 4, Charsets.ISO_8859_1)
                    val len = le32(ch, 4)
                    val padded = len + (len and 1)
                    consumed += 8 + padded
                    if (consumed > riffEnd) throw Broken("chunk beyond riff")
                    when (type) {
                        "EXIF" -> {
                            if (len > 1024 * 1024) throw Broken("exif too big")
                            val data = inp.exactly(len.toInt())
                            skipN(inp, padded - len)
                            val from = if (startsWith(data, EXIF_ID)) EXIF_ID.size else 0
                            val filtered = try { filterTiff(data, from, data.size) } catch (e: Broken) { null }
                            if (filtered != null) {
                                buffered.write("EXIF".toByteArray(Charsets.ISO_8859_1)); buffered.write(le32Bytes(filtered.size.toLong()))
                                buffered.write(filtered); if (filtered.size and 1 == 1) buffered.write(0)
                                written += 8 + filtered.size + (filtered.size and 1)
                                hasExif = true
                            }
                        }

                        in WEBP_KEEP -> {
                            if (type == "VP8X") vp8xFlagsAt = written + 8
                            buffered.write(ch)
                            copyN(inp, buffered, padded)
                            written += 8 + padded
                        }

                        else -> skipN(inp, padded) // XMP、看不懂的區塊
                    }
                }
                buffered.flush()
                // RIFF 大小、VP8X 旗標（拿掉 XMP；EXIF 有沒有照實際）
                raf.seek(4)
                raf.write(le32Bytes(written - 8))
                if (vp8xFlagsAt >= 0) {
                    raf.seek(vp8xFlagsAt)
                    var flags = raf.read()
                    flags = flags and 0x04.inv()
                    flags = if (hasExif) flags or 0x08 else flags and 0x08.inv()
                    raf.seek(vp8xFlagsAt)
                    raf.write(flags)
                }
            }
        }
        return Result(source.length() - consumed)
    }

    /** 檢查清過的 WebP：沒有 XMP、EXIF 只有白名單、RIFF 大小對得上 */
    fun webpIsClean(file: File): Boolean = try {
        file.inputStream().buffered().use { inp ->
            val head = inp.exactly(12)
            if (8 + le32(head, 4) != file.length()) return false
            var at = 12L
            while (at < file.length()) {
                val ch = inp.exactly(8)
                val type = String(ch, 0, 4, Charsets.ISO_8859_1)
                val len = le32(ch, 4)
                if (type == "EXIF") {
                    val data = inp.exactly(len.toInt())
                    if (tiffHasPrivate(data)) return false
                    skipN(inp, len and 1)
                } else {
                    if (type !in WEBP_KEEP) return false
                    skipN(inp, len + (len and 1))
                }
                at += 8 + len + (len and 1)
            }
            at == file.length()
        }
    } catch (e: IOException) {
        false
    }

    // ---------------- 通用：檔案裡有沒有出現某些字 ----------------

    /**
     * 邊讀邊找這幾個字（ASCII，ignoreCase＝不分大小寫），不整個讀進記憶體。
     * 用來找 XMP 的 GPSLatitude、WebM 標籤的 LOCATION 這類，結構看不懂時的最後一道檢查。
     */
    fun containsAny(file: File, words: List<String>, ignoreCase: Boolean): Boolean {
        val pats = words.map { w -> (if (ignoreCase) w.lowercase() else w).toByteArray(Charsets.ISO_8859_1) }
        val longest = pats.maxOf { it.size }
        val buf = ByteArray(256 * 1024 + longest)
        var keep = 0
        file.inputStream().use { inp ->
            while (true) {
                val r = inp.read(buf, keep, buf.size - keep)
                if (r <= 0) break
                val n = keep + r
                if (ignoreCase) for (i in keep until n) { val c = buf[i]; if (c in 'A'.code.toByte()..'Z'.code.toByte()) buf[i] = (c + 32).toByte() }
                for (p in pats) {
                    var i = 0
                    while (i + p.size <= n) {
                        var k = 0
                        while (k < p.size && buf[i + k] == p[k]) k++
                        if (k == p.size) return true
                        i++
                    }
                }
                keep = minOf(longest - 1, n)
                System.arraycopy(buf, n - keep, buf, 0, keep)
            }
        }
        return false
    }
}
