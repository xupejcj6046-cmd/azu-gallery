package org.fossify.gallery.azu

import android.net.Uri
import androidx.core.content.FileProvider
import java.util.Locale

/**
 * Azu 相簿 12/31 回測：平板（Android 9）開 HEIC 按編輯，跳到 WPS 把圖當文字顯示（realme Android 16 正常）。
 * 原因（平板 logcat 實測）：檔案還沒進系統媒體庫時，編輯用的是相簿自己的 FileProvider 網址，類型由 FileProvider 照系統的
 * 副檔名對照表（MimeTypeMap）決定；Android 9 的對照表沒有 heic → 給 application/octet-stream，
 * 自家編輯器只接 image/ 開頭的類型，系統就交給認 octet-stream 的 App（WPS）。已經在媒體庫裡的 HEIC 會走 content://media，類型是對的。
 * 這裡只在系統不認得（給 octet-stream 或沒給）時補 heic／heif，其他照舊用 FileProvider 的判斷；commons 不動。
 */
class AzuFileProvider : FileProvider() {
    override fun getType(uri: Uri): String? = AzuProviderType.typeFor(uri.path, super.getType(uri))
}

object AzuProviderType {
    /** 舊版 Android 的副檔名對照表沒有、但相簿編輯器打得開的圖片格式（Android 10 以上系統自己認得，結果一樣） */
    private val MISSING_ON_OLD_ANDROID = mapOf("heic" to "image/heic", "heif" to "image/heif")

    private const val UNKNOWN = "application/octet-stream"

    fun typeFor(path: String?, systemType: String?): String? {
        if (systemType != null && systemType != UNKNOWN) return systemType
        val name = path?.substringAfterLast('/') ?: return systemType
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return MISSING_ON_OLD_ANDROID[extension] ?: systemType
    }
}
