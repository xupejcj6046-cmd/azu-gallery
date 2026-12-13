package org.fossify.gallery.azu

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Azu 相簿 azu24：上傳到圖床前的準備（純 java.io，電腦上就能測）。
 * - 看檔案開頭判斷格式，跟圖床伺服器同一套規則（worker/filetype.js），副檔名騙不了；
 *   圖床只收 JPG、PNG、GIF、WebP、AVIF 和 MP4、WebM，HEIC、MOV、MKV、RAW 這些加入時就擋下。
 * - 大小上限（圖片 20 MB、影片 95 MB，圖床目前的設定）。
 * - 一律先拿掉拍攝地點（不看「分享時去掉位置」那個開關，也不靠伺服器）：
 *   JPG、PNG、WebP 在複本上重新組一份只有白名單資料的（[AzuImgbedClean]），還會拿掉序號、小縮圖、動態照片的影片；
 *   AVIF、MP4 有位置的話複製一份用 [AzuLocationStrip] 抹掉；GIF、WebM 找不到位置才直接送原檔。
 *   清完一定再讀一次確認；確認不了、位置去不掉（GoPro／DJI 整條軌跡、字幕寫座標）就不傳。
 * - 原檔只讀不寫：要改的都是 workDir 裡的複本，傳完由呼叫的人刪掉。
 */
object AzuImgbedPrepare {

    enum class Format(val ext: String, val mime: String, val video: Boolean) {
        JPG("jpg", "image/jpeg", false),
        PNG("png", "image/png", false),
        GIF("gif", "image/gif", false),
        WEBP("webp", "image/webp", false),
        AVIF("avif", "image/avif", false),
        MP4("mp4", "video/mp4", true),
        WEBM("webm", "video/webm", true),
    }

    /** 加入排隊或傳之前被擋下的原因（畫面上會換成白話說明） */
    object Reject {
        const val HEIC = "heic"
        const val MOV = "mov"
        const val MKV = "mkv"
        const val TYPE = "type"
        const val IMAGE_SIZE = "image_size"
        const val VIDEO_SIZE = "video_size"
        const val EMPTY = "empty"
        const val LOCATION = "location"
        const val BROKEN = "broken"
        const val SPACE = "space"
        const val UNREADABLE = "unreadable"
    }

    const val HEAD_BYTES = 64

    private val MP4_BRANDS = setOf("isom", "iso2", "iso3", "iso4", "iso5", "iso6", "iso8", "iso9", "mp41", "mp42", "mp71", "avc1", "M4V ", "M4VH", "M4VP", "dash", "cmfc", "mmp4", "MSNV", "f4v ")
    private val AVIF_BRANDS = setOf("avif", "avis")
    private val HEIF_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis")

    private fun ascii(b: ByteArray, at: Int, n: Int) = String(b, at, n, Charsets.ISO_8859_1)

    /** 清掉上傳暫存資料夾裡的東西（只在工作開始、確定沒有別的上傳在跑時呼叫）；裡面是去掉位置後的副本，不是原檔 */
    fun clearLeftovers(workDir: File) {
        workDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    /** 檔案開頭 → 格式；圖床不收的回傳 null（跟 worker/filetype.js 的 detectType 一樣） */
    fun sniff(b: ByteArray): Format? = sniffDetail(b).first

    /** 格式，以及不收時是哪一種（HEIC、MOV、MKV 給比較清楚的說明） */
    fun sniffDetail(b: ByteArray): Pair<Format?, String> {
        if (b.size < 4) return null to Reject.TYPE
        fun u(i: Int) = b[i].toInt() and 0xFF
        if (u(0) == 0xFF && u(1) == 0xD8 && u(2) == 0xFF) return Format.JPG to ""
        val png = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        if (b.size >= 8 && png.indices.all { u(it) == png[it] }) return Format.PNG to ""
        if (b.size >= 6 && (ascii(b, 0, 6) == "GIF87a" || ascii(b, 0, 6) == "GIF89a")) return Format.GIF to ""
        if (b.size >= 12 && ascii(b, 0, 4) == "RIFF" && ascii(b, 8, 4) == "WEBP") return Format.WEBP to ""
        if (u(0) == 0x1A && u(1) == 0x45 && u(2) == 0xDF && u(3) == 0xA3) {
            return if (ascii(b, 0, minOf(b.size, HEAD_BYTES)).contains("webm")) Format.WEBM to "" else null to Reject.MKV
        }
        if (b.size >= 16 && ascii(b, 4, 4) == "ftyp") {
            val size = ((u(0).toLong() shl 24) or (u(1).toLong() shl 16) or (u(2).toLong() shl 8) or u(3).toLong())
            val end = minOf(b.size.toLong(), if (size >= 16) size else 16).toInt()
            val major = ascii(b, 8, 4)
            val brands = linkedSetOf(major)
            var o = 16
            while (o + 4 <= end) {
                brands += ascii(b, o, 4)
                o += 4
            }
            if (major in AVIF_BRANDS || (AVIF_BRANDS.any { it in brands } && (major == "mif1" || major == "msf1"))) return Format.AVIF to ""
            if (HEIF_BRANDS.any { it in brands } || major == "mif1" || major == "msf1") return null to Reject.HEIC
            if (major == "qt  ") return null to Reject.MOV
            if (brands.any { it in MP4_BRANDS }) return Format.MP4 to ""
        }
        return null to Reject.TYPE
    }

    fun readHead(file: File): ByteArray = file.inputStream().use { inp ->
        val buf = ByteArray(HEAD_BYTES)
        var got = 0
        while (got < HEAD_BYTES) {
            val r = inp.read(buf, got, HEAD_BYTES - got)
            if (r < 0) break
            got += r
        }
        buf.copyOf(got)
    }

    sealed class Check {
        class Ok(val format: Format, val size: Long) : Check()
        class Bad(val reason: String) : Check()
    }

    /**
     * 加入排隊時的檢查（只讀）：格式、大小、位置去不去得掉。
     * JPG／PNG／WebP 一定去得掉（重新組一份），這裡只看結構讀不讀得懂；AVIF／MP4 看 AzuLocationStrip 認不認得；
     * GIF／WebM 沒辦法改，裡面看得到位置就擋下。
     */
    fun check(file: File): Check {
        if (!file.isFile) return Check.Bad(Reject.UNREADABLE)
        val size = file.length()
        if (size <= 0) return Check.Bad(Reject.EMPTY)
        val head = try {
            readHead(file)
        } catch (e: IOException) {
            return Check.Bad(Reject.UNREADABLE)
        } catch (e: SecurityException) {
            return Check.Bad(Reject.UNREADABLE)
        }
        val (format, why) = sniffDetail(head)
        if (format == null) return Check.Bad(why)
        if (format.video && size > AzuImgbedPolicy.VIDEO_MAX) return Check.Bad(Reject.VIDEO_SIZE)
        if (!format.video && size > AzuImgbedPolicy.IMAGE_MAX) return Check.Bad(Reject.IMAGE_SIZE)
        val located = try {
            when (format) {
                Format.JPG, Format.PNG, Format.WEBP -> false
                Format.GIF -> AzuImgbedClean.containsAny(file, XMP_GPS, ignoreCase = false)
                Format.WEBM -> AzuImgbedClean.containsAny(file, WEBM_GPS, ignoreCase = true)
                Format.AVIF, Format.MP4 -> {
                    // 用 AzuLocationStrip 看：它是照副檔名選讀法，所以複本名字要對；這裡只讀，不用複製。
                    // XMP 裡寫的位置（剪輯軟體存的 uuid 區塊）AzuLocationStrip 不處理：看到就不傳（沒位置時會直接送原檔）
                    strippable(file, format) == null || AzuImgbedClean.containsAny(file, XMP_GPS, ignoreCase = false)
                }
            }
        } catch (e: IOException) {
            return Check.Bad(Reject.UNREADABLE)
        }
        if (located) return Check.Bad(Reject.LOCATION)
        return Check.Ok(format, size)
    }

    private val XMP_GPS = listOf("GPSLatitude", "GPSLongitude")
    private val WEBM_GPS = listOf("gpslatitude", "gpslongitude", "location", "latitude")

    /**
     * AVIF／MP4 用 AzuLocationStrip 找位置（只讀）：回傳找到幾處；看不懂（整條 GPS 軌跡、字幕寫座標、結構不認得）回傳 null。
     * AzuLocationStrip 照副檔名決定怎麼讀，副檔名跟內容對不上的話（例如 .jpg 其實是 MP4）不去猜，當成看不懂。
     */
    private fun strippable(file: File, format: Format): Int? {
        val ext = file.extension.lowercase()
        val ok = if (format == Format.AVIF) ext == "avif" else ext in AzuLocationStrip.VIDEO
        return try {
            if (ok) AzuLocationStrip.scan(file, patch = false) else null // 這種檔很少，寧可不傳
        } catch (e: AzuLocationStrip.Unsupported) {
            null
        } catch (e: IOException) {
            null
        }
    }

    /** 準備好要送的檔：file 可能是原檔（只讀）或 workDir 裡的複本（temp＝true，傳完要刪） */
    class Prepared(
        val file: File,
        val temp: Boolean,
        val format: Format,
        val length: Long,
        val sha256: String,
        /** 截掉的檔尾（動態照片的影片）有幾個位元組 */
        val trimmed: Long,
    )

    sealed class Result {
        class Ok(val prepared: Prepared) : Result()
        class Bad(val reason: String) : Result()
    }

    /** 複製前手機至少要留這麼多空間（跟分享一樣） */
    const val SPARE_BYTES = 64L * 1024 * 1024

    /**
     * 做出要送的檔。source 只讀；複本放在 workDir（呼叫的人建好、傳完刪掉）。
     * usableSpace：可以換成假的（測試「手機空間不夠」）。
     */
    fun prepare(source: File, workDir: File, usableSpace: (File) -> Long = { it.usableSpace }): Result {
        val check = check(source)
        if (check is Check.Bad) return Result.Bad(check.reason)
        val format = (check as Check.Ok).format
        workDir.mkdirs()
        val needsCopy = when (format) {
            Format.JPG, Format.PNG, Format.WEBP -> true
            Format.GIF, Format.WEBM -> false
            Format.AVIF, Format.MP4 -> (strippable(source, format) ?: return Result.Bad(Reject.LOCATION)) > 0
        }
        if (!needsCopy) {
            return Result.Ok(Prepared(source, temp = false, format = format, length = source.length(), sha256 = sha256(source), trimmed = 0))
        }
        if (usableSpace(workDir) < source.length() + SPARE_BYTES) return Result.Bad(Reject.SPACE)

        val copy = File(workDir, "upload.${format.ext}")
        copy.delete()
        try {
            val trimmed = when (format) {
                Format.JPG -> AzuImgbedClean.jpeg(source, copy).trimmed
                Format.PNG -> AzuImgbedClean.png(source, copy).trimmed
                Format.WEBP -> AzuImgbedClean.webp(source, copy).trimmed
                else -> {
                    source.copyTo(copy, overwrite = true)
                    AzuLocationStrip.scan(copy, patch = true)
                    0L
                }
            }
            // 清完再讀一次：確認不了就不傳
            val clean = when (format) {
                Format.JPG -> AzuImgbedClean.jpegIsClean(copy)
                Format.PNG -> AzuImgbedClean.pngIsClean(copy)
                Format.WEBP -> AzuImgbedClean.webpIsClean(copy)
                else -> AzuLocationStrip.scan(copy, patch = false) == 0
            } && !AzuImgbedClean.containsAny(copy, XMP_GPS, ignoreCase = false)
            if (!clean) {
                copy.delete()
                return Result.Bad(Reject.LOCATION)
            }
            // 清過的檔頭還要是同一種格式（伺服器看檔頭判斷）
            if (sniff(readHead(copy)) != format) {
                copy.delete()
                return Result.Bad(Reject.BROKEN)
            }
            return Result.Ok(Prepared(copy, temp = true, format = format, length = copy.length(), sha256 = sha256(copy), trimmed = trimmed))
        } catch (e: AzuImgbedClean.Broken) {
            copy.delete()
            return Result.Bad(Reject.BROKEN)
        } catch (e: java.io.EOFException) {
            copy.delete()
            return Result.Bad(Reject.BROKEN) // 檔案比結構寫的短
        } catch (e: AzuLocationStrip.Unsupported) {
            copy.delete()
            return Result.Bad(Reject.LOCATION)
        } catch (e: IOException) {
            copy.delete()
            return Result.Bad(if (usableSpace(workDir) < SPARE_BYTES) Reject.SPACE else Reject.UNREADABLE)
        }
    }

    /** 邊讀邊算 SHA-256（不整個讀進記憶體），回傳 64 個小寫十六進位字 */
    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { inp ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val r = inp.read(buf)
                if (r < 0) break
                md.update(buf, 0, r)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
