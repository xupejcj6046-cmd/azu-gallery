package org.fossify.gallery.azu

import java.io.File
import java.io.RandomAccessFile

/**
 * Azu 相簿：找出、抹掉 HEIC／AVIF／DNG 照片和 MP4／MOV 影片裡的位置資訊（AzuShareClean 用）。
 * 系統內建的 ExifInterface 只改得了 JPG、PNG、WebP，這裡自己讀檔案結構，「原地」把位置那幾個位元組抹掉：
 * 檔案大小不變、畫面和聲音的資料一個位元組都不動，所以不會重新壓縮、畫質不變。
 * - HEIC／AVIF：找到 Exif 那一段，把 GPS 那一組欄位清空；XMP 裡有位置的話整段 XMP 換成空白。
 * - DNG：本身就是 TIFF 格式，一樣清 GPS 那一組欄位。
 * - MP4／MOV：手機錄影把位置放在「©xyz」或「loci」這種小區塊（也可能在 ilst 底下），把區塊的種類改成「free」
 *   （播放器會跳過）、內容清成 0；iPhone 那種放在「keys／ilst」裡的，把名字和內容都抹掉；XMP 裡有位置的整段換成空白。
 *   GoPro、Google、DJI 那種「整條 GPS 軌跡」的資料軌（gpmd、camm、djmd）、iPhone 會隨時間記位置的資料軌，
 *   和把座標寫在字幕裡的影片（部分 DJI 空拍機），位置跟其他資料混在一起存、沒辦法只抹位置，
 *   當成「看不懂」（AzuShareClean 會提醒去不掉）。
 * 一律在複本上做（AzuShareClean 先複製），做完再讀一次確認找不到位置才拿去分享。
 */
object AzuLocationStrip {
    private val HEIF = setOf("heic", "heif", "hif", "avif")
    private val TIFF = setOf("dng")
    val VIDEO = setOf("mp4", "m4v", "mov", "3gp", "3g2")
    val EXTENSIONS = HEIF + TIFF + VIDEO

    private val GPS_WORDS = listOf("GPSLatitude", "GPSLongitude")

    /** 影片的 XMP 放在 uuid 區塊時，前 16 個位元組是這個識別碼 */
    private val XMP_UUID = intArrayOf(
        0xBE, 0x7A, 0xCF, 0xCB, 0x97, 0xA9, 0x42, 0xE8, 0x9C, 0x71, 0x99, 0x94, 0x91, 0xE3, 0xAF, 0xAC,
    ).map { it.toByte() }.toByteArray()

    /** 整條 GPS 軌跡的資料軌：GoPro（gpmd）、Google 的相機動態資料（camm）、DJI 新機種的飛行資料（djmd）、Sony 相機的即時資料（rtmd） */
    private val TELEMETRY = setOf("gpmd", "camm", "djmd", "rtmd")

    /** 文字字幕軌的種類。部分空拍機（DJI）把每一秒的座標寫在字幕裡 */
    private val TEXT_TRACK = setOf("tx3g", "text", "wvtt", "sbtt", "stxt")
    private val TEXT_GPS_WORDS = listOf("gps", "latitude", "longitude")

    /** 字幕軌只看前面這麼多句（空拍機每一句都有座標） */
    private const val SUBTITLE_SAMPLES = 32

    class Unsupported : Exception()

    /**
     * 找位置資訊；patch = true 時順便抹掉。回傳找到幾處（0 = 沒有）。
     * 看不懂的檔案丟 [Unsupported] 或 IOException（這時不知道有沒有位置）。
     */
    fun scan(file: File, patch: Boolean): Int {
        val extension = file.extension.lowercase()
        RandomAccessFile(file, if (patch) "rw" else "r").use { raf ->
            return when (extension) {
                in TIFF -> Tiff(raf, 0, raf.length(), patch).run()
                in HEIF -> heif(raf, patch)
                in VIDEO -> video(raf, patch)
                else -> throw Unsupported()
            }
        }
    }

    // ---- 共用：ISO 媒體檔的「區塊」（HEIC、AVIF、MP4、MOV 都是這種結構） ----

    private class Box(val type: String, val start: Long, val header: Int, val size: Long) {
        val dataStart get() = start + header
        val end get() = start + size
    }

    private fun boxes(raf: RandomAccessFile, from: Long, to: Long): List<Box> {
        val list = ArrayList<Box>()
        var pos = from
        val type = ByteArray(4)
        while (pos + 8 <= to) {
            raf.seek(pos)
            var size = raf.readInt().toLong() and 0xFFFFFFFFL
            raf.readFully(type)
            var header = 8
            if (size == 1L) {
                size = raf.readLong()
                header = 16
            } else if (size == 0L) {
                size = to - pos
            }
            if (size < header || pos + size > to) break
            list.add(Box(String(type, Charsets.ISO_8859_1), pos, header, size))
            pos += size
        }
        return list
    }

    private fun readBytes(raf: RandomAccessFile, at: Long, length: Long): ByteArray {
        if (length < 0 || length > 16L * 1024 * 1024) throw Unsupported()
        val bytes = ByteArray(length.toInt())
        raf.seek(at)
        raf.readFully(bytes)
        return bytes
    }

    /** 從 at 開始 length 個位元組全部寫成 value。長度是從檔案讀來的，所以分段寫，不一次配置一大塊記憶體 */
    private fun fill(raf: RandomAccessFile, at: Long, length: Long, value: Int) {
        if (length <= 0) return
        if (at < 0 || at + length > raf.length()) throw Unsupported()
        val chunk = ByteArray(minOf(length, 64L * 1024).toInt()) { value.toByte() }
        raf.seek(at)
        var left = length
        while (left > 0) {
            val n = minOf(left, chunk.size.toLong()).toInt()
            raf.write(chunk, 0, n)
            left -= n
        }
    }

    private fun readSized(raf: RandomAccessFile, bytes: Int): Long = when (bytes) {
        0 -> 0L
        4 -> raf.readInt().toLong() and 0xFFFFFFFFL
        8 -> raf.readLong()
        else -> throw Unsupported()
    }

    private fun hasGpsText(bytes: ByteArray): Boolean {
        val text = String(bytes, Charsets.ISO_8859_1)
        return GPS_WORDS.any { text.contains(it) }
    }

    // ---- HEIC／AVIF ----

    private fun heif(raf: RandomAccessFile, patch: Boolean): Int {
        val meta = boxes(raf, 0, raf.length()).firstOrNull { it.type == "meta" } ?: throw Unsupported()
        val children = boxes(raf, meta.dataStart + 4, meta.end)
        val iinf = children.firstOrNull { it.type == "iinf" } ?: return 0
        val iloc = children.firstOrNull { it.type == "iloc" } ?: return 0

        // 哪些項目是 Exif、哪些是 XMP
        val exifIds = HashSet<Long>()
        val xmpIds = HashSet<Long>()
        raf.seek(iinf.dataStart)
        val infVersion = raf.readUnsignedByte()
        raf.skipBytes(3)
        if (infVersion == 0) raf.readUnsignedShort() else raf.readInt()
        val type = ByteArray(4)
        for (infe in boxes(raf, raf.filePointer, iinf.end)) {
            if (infe.type != "infe") continue
            raf.seek(infe.dataStart)
            val version = raf.readUnsignedByte()
            raf.skipBytes(3)
            if (version < 2) continue
            val id = if (version == 2) raf.readUnsignedShort().toLong() else raf.readInt().toLong() and 0xFFFFFFFFL
            raf.skipBytes(2)
            raf.readFully(type)
            when (String(type, Charsets.ISO_8859_1)) {
                "Exif" -> exifIds.add(id)
                "mime" -> {
                    val rest = String(readBytes(raf, raf.filePointer, infe.end - raf.filePointer), Charsets.ISO_8859_1)
                    if (rest.contains("rdf+xml") || rest.contains("xmp", ignoreCase = true)) xmpIds.add(id)
                }
            }
        }
        if (exifIds.isEmpty() && xmpIds.isEmpty()) return 0

        // 每個項目放在檔案的哪裡
        raf.seek(iloc.dataStart)
        val version = raf.readUnsignedByte()
        raf.skipBytes(3)
        val sizes1 = raf.readUnsignedByte()
        val sizes2 = raf.readUnsignedByte()
        val offsetSize = sizes1 shr 4
        val lengthSize = sizes1 and 15
        val baseSize = sizes2 shr 4
        val indexSize = if (version == 1 || version == 2) sizes2 and 15 else 0
        val count = if (version < 2) raf.readUnsignedShort().toLong() else raf.readInt().toLong() and 0xFFFFFFFFL
        var found = 0
        for (i in 0 until count) {
            val id = if (version < 2) raf.readUnsignedShort().toLong() else raf.readInt().toLong() and 0xFFFFFFFFL
            val method = if (version == 1 || version == 2) raf.readUnsignedShort() and 15 else 0
            raf.readUnsignedShort()
            val base = readSized(raf, baseSize)
            val extentCount = raf.readUnsignedShort()
            var offset = 0L
            var length = 0L
            repeat(extentCount) { index ->
                readSized(raf, indexSize)
                val o = readSized(raf, offsetSize)
                val l = readSized(raf, lengthSize)
                if (index == 0) {
                    offset = o
                    length = l
                }
            }
            if (id !in exifIds && id !in xmpIds) continue
            // 分好幾段、或放在 idat 裡的不常見，看不懂就當作去不掉
            if (method != 0 || extentCount != 1) throw Unsupported()
            val resume = raf.filePointer
            val start = base + offset
            if (length == 0L) length = raf.length() - start
            if (start < 0 || start + length > raf.length()) throw Unsupported()
            found += if (id in exifIds) exifItem(raf, start, length, patch) else xmpItem(raf, start, length, patch)
            raf.seek(resume)
        }
        return found
    }

    private fun exifItem(raf: RandomAccessFile, start: Long, length: Long, patch: Boolean): Int {
        // 照規格前 4 個位元組是「TIFF 從第幾個位元組開始」，但不是每家都照寫，所以直接在開頭找 TIFF 的記號
        val head = readBytes(raf, start, minOf(length, 64))
        for (i in 0..head.size - 4) {
            val little = head[i] == 'I'.code.toByte() && head[i + 1] == 'I'.code.toByte() && head[i + 2] == 0x2A.toByte() && head[i + 3] == 0.toByte()
            val big = head[i] == 'M'.code.toByte() && head[i + 1] == 'M'.code.toByte() && head[i + 2] == 0.toByte() && head[i + 3] == 0x2A.toByte()
            if (little || big) return Tiff(raf, start + i, length - i, patch).run()
        }
        throw Unsupported()
    }

    private fun xmpItem(raf: RandomAccessFile, start: Long, length: Long, patch: Boolean): Int {
        if (!hasGpsText(readBytes(raf, start, length))) return 0
        if (patch) fill(raf, start, length, ' '.code)
        return 1
    }

    // ---- TIFF（DNG 本身、HEIC 裡的 Exif） ----

    private class Tiff(val raf: RandomAccessFile, val base: Long, val length: Long, val patch: Boolean) {
        private var little = false

        private fun u16(offset: Long): Int {
            check(offset + 2 <= length)
            raf.seek(base + offset)
            val a = raf.readUnsignedByte()
            val b = raf.readUnsignedByte()
            return if (little) a or (b shl 8) else (a shl 8) or b
        }

        private fun u32(offset: Long): Long {
            check(offset + 4 <= length)
            raf.seek(base + offset)
            val bytes = IntArray(4) { raf.readUnsignedByte() }
            val value = if (little) {
                bytes[0] or (bytes[1] shl 8) or (bytes[2] shl 16) or (bytes[3] shl 24)
            } else {
                (bytes[0] shl 24) or (bytes[1] shl 16) or (bytes[2] shl 8) or bytes[3]
            }
            return value.toLong() and 0xFFFFFFFFL
        }

        private fun check(ok: Boolean) {
            if (!ok) throw Unsupported()
        }

        private fun typeSize(type: Int) = when (type) {
            1, 2, 6, 7 -> 1
            3, 8 -> 2
            4, 9, 11, 13 -> 4
            5, 10, 12 -> 8
            else -> 0
        }

        /** 一個欄位的值放在哪裡、多長（4 個位元組以內的直接放在欄位裡） */
        private fun valueRange(entry: Long): Pair<Long, Long> {
            val size = typeSize(u16(entry + 2)).toLong() * u32(entry + 4)
            val at = if (size <= 4) entry + 8 else u32(entry + 8)
            check(at >= 0 && at + size <= length)
            return at to size
        }

        fun run(): Int {
            if (length < 8) throw Unsupported()
            raf.seek(base)
            val b0 = raf.readUnsignedByte()
            little = b0 == 'I'.code
            val ifd0 = u32(4)
            val n = u16(ifd0)
            var gps = 0L
            var found = 0
            for (i in 0 until n) {
                val entry = ifd0 + 2 + i * 12L
                when (u16(entry)) {
                    0x8825 -> gps = u32(entry + 8)
                    0x02BC -> { // XMP
                        val (at, size) = valueRange(entry)
                        if (size > 0 && hasGpsText(readBytes(raf, base + at, size))) {
                            found++
                            if (patch) fill(raf, base + at, size, ' '.code)
                        }
                    }
                }
            }
            if (gps == 0L) return found
            val count = u16(gps)
            if (count == 0) return found
            found++
            if (patch) {
                // 先把放在別處的值抹掉，再把欄位清單清空、數量改成 0（留下一組空的 GPS，其他軟體讀起來不會出錯）
                for (i in 0 until count) {
                    val entry = gps + 2 + i * 12L
                    val (at, size) = valueRange(entry)
                    if (size > 4) fill(raf, base + at, size, 0)
                }
                check(gps + 2 + count * 12L <= length)
                fill(raf, base + gps + 2, count * 12L, 0)
                fill(raf, base + gps, 2, 0)
            }
            return found
        }
    }

    // ---- MP4／MOV ----

    private fun video(raf: RandomAccessFile, patch: Boolean): Int {
        val top = boxes(raf, 0, raf.length())
        if (top.none { it.type == "moov" }) throw Unsupported()
        var found = 0

        fun walk(from: Long, to: Long, depth: Int) {
            if (depth > 6) return
            for (box in boxes(raf, from, to)) {
                when (box.type) {
                    "©xyz", "loci" -> {
                        found++
                        if (patch) {
                            // 改名成「free」播放器就會跳過；內容也清成 0，不然直接看檔案還讀得到座標
                            raf.seek(box.start + 4)
                            raf.write("free".toByteArray(Charsets.ISO_8859_1))
                            fill(raf, box.dataStart, box.end - box.dataStart, 0)
                        }
                    }

                    "XMP_" -> found += videoXmp(raf, box.dataStart, box.end, patch)
                    "uuid" -> if (box.end - box.dataStart > 16 && readBytes(raf, box.dataStart, 16).contentEquals(XMP_UUID)) {
                        found += videoXmp(raf, box.dataStart + 16, box.end, patch)
                    }

                    "trak" -> {
                        if (hasLocationTrack(raf, box)) throw Unsupported()
                        walk(box.dataStart, box.end, depth + 1)
                    }

                    // 行車紀錄器（Novatek 方案，Viofo、70mai 等）：moov 裡一個「gps 」索引，指到一段段以「GPS 」開頭的 free 區塊，
                    // 整條路線都在裡面，抹不乾淨，跟 GoPro 一樣當成去不掉（安全審查 12/13 抓到：原本整段照送）
                    "free", "skip" -> if (startsWithGps(raf, box)) throw Unsupported()
                    "moov", "udta", "ilst" -> walk(box.dataStart, box.end, depth + 1)
                    "meta" -> {
                        // MP4 的 meta 前面多 4 個位元組（版本），QuickTime 的沒有
                        raf.seek(box.dataStart)
                        val first = if (box.dataStart + 4 <= box.end) raf.readInt() else -1
                        val childStart = if (first == 0) box.dataStart + 4 else box.dataStart
                        found += keyedLocation(raf, childStart, box.end, patch)
                        walk(childStart, box.end, depth + 1)
                    }

                    else -> if (box.type.lowercase().startsWith("gps")) throw Unsupported()
                }
            }
        }
        walk(0, raf.length(), 0)
        return found
    }

    /** free／skip 區塊開頭附近有「GPS 」：行車紀錄器的座標段（一般影片的 free 是補空用的 0） */
    private fun startsWithGps(raf: RandomAccessFile, box: Box): Boolean {
        val n = minOf(64L, box.end - box.dataStart)
        if (n < 4) return false
        return String(readBytes(raf, box.dataStart, n), Charsets.ISO_8859_1).contains("GPS ")
    }

    /** 影片裡的 XMP：有位置就整段換成空白（跟照片一樣） */
    private fun videoXmp(raf: RandomAccessFile, from: Long, to: Long, patch: Boolean): Int {
        if (!hasGpsText(readBytes(raf, from, to - from))) return 0
        if (patch) fill(raf, from, to - from, ' '.code)
        return 1
    }

    /** 這條資料軌是不是一直在記位置（GPS 軌跡、iPhone 隨時間記的位置） */
    private fun hasLocationTrack(raf: RandomAccessFile, trak: Box): Boolean {
        fun child(parent: Box, type: String) = boxes(raf, parent.dataStart, parent.end).firstOrNull { it.type == type }
        val mdia = child(trak, "mdia") ?: return false
        val minf = child(mdia, "minf") ?: return false
        val stbl = child(minf, "stbl") ?: return false
        val stsd = child(stbl, "stsd") ?: return false
        // stsd：版本 4 個位元組、數量 4 個位元組，後面是每一種資料的說明
        for (entry in boxes(raf, stsd.dataStart + 8, stsd.end)) {
            if (entry.type in TELEMETRY) return true
            if (entry.type == "mebx" && String(readBytes(raf, entry.start, entry.size), Charsets.ISO_8859_1).contains("location", ignoreCase = true)) {
                return true
            }
            if (entry.type in TEXT_TRACK && subtitleHasLocation(raf, stbl)) return true
        }
        return false
    }

    /**
     * 字幕軌的前幾句裡有沒有座標（例如 DJI 的「GPS (121.5654, 25.0330, 18)」「[latitude: 25.0330]」）。
     * 字幕跟其他設定寫在同一句裡，沒辦法只抹位置，所以只用來提醒；表格壞掉也當成「看不懂」。
     * 沒有這三張表（分段錄的影片，字幕放在後面的片段裡）就不看，跟上面找不到 mdia／stbl 一樣當成沒有，
     * 不然一般有字幕的影片也會被說「去不掉」。
     */
    private fun subtitleHasLocation(raf: RandomAccessFile, stbl: Box): Boolean {
        val children = boxes(raf, stbl.dataStart, stbl.end)
        val stsc = children.firstOrNull { it.type == "stsc" } ?: return false
        val stsz = children.firstOrNull { it.type == "stsz" } ?: return false
        val chunks = children.firstOrNull { it.type == "stco" || it.type == "co64" } ?: return false
        fun count(box: Box): Long {
            if (box.dataStart + 8 > box.end) throw Unsupported()
            raf.seek(box.dataStart + 4)
            return raf.readInt().toLong() and 0xFFFFFFFFL
        }

        // 每一段（chunk）從檔案哪裡開始
        val wide = chunks.type == "co64"
        val chunkCount = count(chunks)
        if (chunks.dataStart + 8 + chunkCount * (if (wide) 8 else 4) > chunks.end) throw Unsupported()
        val offsets = LongArray(minOf(chunkCount, SUBTITLE_SAMPLES.toLong()).toInt()) {
            if (wide) raf.readLong() else raf.readInt().toLong() and 0xFFFFFFFFL
        }

        // 每一段有幾句：(從第幾段開始, 每段幾句)
        val runCount = count(stsc)
        if (stsc.dataStart + 8 + runCount * 12 > stsc.end) throw Unsupported()
        val runs = ArrayList<Pair<Long, Long>>()
        for (i in 0 until minOf(runCount, SUBTITLE_SAMPLES.toLong())) {
            val first = raf.readInt().toLong() and 0xFFFFFFFFL
            val perChunk = raf.readInt().toLong() and 0xFFFFFFFFL
            raf.readInt()
            runs.add(first to perChunk)
        }

        // 每一句多長：全部一樣長，或一句一個數字
        if (stsz.dataStart + 12 > stsz.end) throw Unsupported()
        raf.seek(stsz.dataStart + 4)
        val fixedSize = raf.readInt().toLong() and 0xFFFFFFFFL
        val sampleCount = raf.readInt().toLong() and 0xFFFFFFFFL
        if (fixedSize == 0L && stsz.dataStart + 12 + sampleCount * 4 > stsz.end) throw Unsupported()

        val text = StringBuilder()
        var sample = 0L
        for ((index, offset) in offsets.withIndex()) {
            val chunkNumber = index + 1L
            val perChunk = runs.lastOrNull { it.first <= chunkNumber }?.second ?: break
            var pos = offset
            for (k in 0 until perChunk) {
                if (sample >= sampleCount || sample >= SUBTITLE_SAMPLES) break
                val size = if (fixedSize != 0L) fixedSize else {
                    raf.seek(stsz.dataStart + 12 + sample * 4)
                    raf.readInt().toLong() and 0xFFFFFFFFL
                }
                if (pos < 0 || pos + size > raf.length()) throw Unsupported()
                // 去掉 0：UTF-16 的字幕每個英文字母中間夾一個 0，不去掉會找不到「gps」
                text.append(String(readBytes(raf, pos, minOf(size, 4096L)), Charsets.ISO_8859_1).replace("\u0000", "").lowercase())
                pos += size
                sample++
            }
        }
        return TEXT_GPS_WORDS.any { text.contains(it) }
    }

    /** iPhone 那種：keys 裡有「…location…」的名字，ilst 裡同一個編號放值 */
    private fun keyedLocation(raf: RandomAccessFile, from: Long, to: Long, patch: Boolean): Int {
        val children = boxes(raf, from, to)
        val keys = children.firstOrNull { it.type == "keys" } ?: return 0
        val hits = ArrayList<Int>()
        raf.seek(keys.dataStart + 4)
        val count = raf.readInt()
        var pos = keys.dataStart + 8
        for (index in 1..count) {
            if (pos + 8 > keys.end) break
            raf.seek(pos)
            val size = raf.readInt().toLong() and 0xFFFFFFFFL
            if (size < 8 || pos + size > keys.end) break
            val name = readBytes(raf, pos + 8, size - 8)
            if (String(name, Charsets.ISO_8859_1).contains("location", ignoreCase = true)) {
                hits.add(index)
                if (patch) fill(raf, pos + 8, size - 8, 'x'.code)
            }
            pos += size
        }
        if (hits.isEmpty()) return 0
        if (patch) {
            val ilst = children.firstOrNull { it.type == "ilst" }
            if (ilst != null) {
                for (item in boxes(raf, ilst.dataStart, ilst.end)) {
                    raf.seek(item.start + 4)
                    val index = raf.readInt()
                    if (index !in hits) continue
                    for (data in boxes(raf, item.dataStart, item.end)) {
                        if (data.type == "data" && data.dataStart + 8 <= data.end) {
                            fill(raf, data.dataStart + 8, data.end - data.dataStart - 8, ' '.code)
                        }
                    }
                }
            }
        }
        return hits.size
    }
}
