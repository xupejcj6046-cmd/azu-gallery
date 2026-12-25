package org.fossify.gallery.azu

import java.io.File

/**
 * 分享去位置前，照「檔頭」判斷檔案是什麼格式（Codex 審查 12/25 第 6 項）。
 * 別的 App 給的檔名可能是 photo.jfif、photo.bin，內容其實是 JPG：只看副檔名會當成「不用處理」，位置就跟著送出去。
 * 純 java.io，見 test/AzuShareFormatTest。
 */
object AzuShareFormat {
    enum class Kind {
        JPG, PNG, WEBP,
        /** 這種格式不放位置資訊（GIF） */
        NO_LOCATION,
        /** 可能有位置、但只能照副檔名處理的格式（HEIC、AVIF、MP4、MOV），副檔名又對不上：去不掉 */
        UNSUPPORTED_WITH_LOCATION,
        /** 檔頭看不出來，照副檔名決定 */
        UNKNOWN,
    }

    enum class ExtensionVerdict { READ, PASS, UNKNOWN }

    fun sniff(file: File): Kind {
        val head = try {
            AzuImgbedPrepare.readHead(file)
        } catch (e: Exception) {
            return Kind.UNKNOWN
        }
        return kindOf(head)
    }

    fun kindOf(head: ByteArray): Kind {
        val (format, reason) = AzuImgbedPrepare.sniffDetail(head)
        return when (format) {
            AzuImgbedPrepare.Format.JPG -> Kind.JPG
            AzuImgbedPrepare.Format.PNG -> Kind.PNG
            AzuImgbedPrepare.Format.WEBP -> Kind.WEBP
            AzuImgbedPrepare.Format.GIF -> Kind.NO_LOCATION
            AzuImgbedPrepare.Format.AVIF, AzuImgbedPrepare.Format.MP4 -> Kind.UNSUPPORTED_WITH_LOCATION
            AzuImgbedPrepare.Format.WEBM -> Kind.UNKNOWN
            null -> if (reason == AzuImgbedPrepare.Reject.HEIC || reason == AzuImgbedPrepare.Reject.MOV) Kind.UNSUPPORTED_WITH_LOCATION else Kind.UNKNOWN
        }
    }

    /** 檔頭看不出格式時照副檔名：讀得到位置的（READ）、照原本不處理的（PASS）、不認得的（UNKNOWN，先問使用者） */
    fun byExtension(extension: String, readable: Set<String>, passThrough: Set<String>): ExtensionVerdict = when (extension.lowercase()) {
        in readable -> ExtensionVerdict.READ
        in passThrough -> ExtensionVerdict.PASS
        else -> ExtensionVerdict.UNKNOWN
    }
}
