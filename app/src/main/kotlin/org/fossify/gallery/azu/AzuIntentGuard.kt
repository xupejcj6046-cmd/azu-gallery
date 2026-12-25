package org.fossify.gallery.azu

import android.app.Activity
import android.content.Intent
import android.net.Uri
import org.fossify.commons.extensions.AZU_REFUSED_PATH
import org.fossify.commons.extensions.azuLockedFolderFor
import org.fossify.commons.extensions.handleLockedFolderOpening

/**
 * 阿梓相簿：別的 App 送進來的 Intent 不能跳過上鎖、不能指定寫到哪裡（紅隊 12/25 第 1、3、4、5 項）。
 * 判斷「是不是相簿自己開的」見 commons 的 AzuInternalPass；這裡放共用的檢查。
 * 純邏輯的部分（[ownProviderPaths]、[outputAllowed]）不碰 Android，見 test/AzuIntentGuardTest。
 */
object AzuIntentGuard {
    /** 系統的媒體庫、檔案、下載提供者：相簿自己有權限讀寫，別的 App 給這種網址要它自己也有權限（有授權給相簿）才算 */
    private val SYSTEM_STORAGE_AUTHORITIES = setOf(
        "media",
        "com.android.externalstorage.documents",
        "com.android.providers.media.documents",
        "com.android.providers.downloads.documents",
        "com.android.providers.downloads",
        "downloads",
    )

    /**
     * 相簿自己的分享網址（FileProvider，provider_paths.xml 有 root-path，等於整台手機）對到的檔案路徑。
     * 網址第一段是根目錄的名字，後面是路徑；兩種根都可能（「/」或「/storage/emulated/0」），兩個都列出來給上鎖檢查。
     */
    fun ownProviderPaths(authority: String?, decodedPath: String?, ownAuthority: String): List<String> {
        if (authority == null || authority != ownAuthority || decodedPath.isNullOrEmpty()) return emptyList()
        val rest = decodedPath.trimStart('/').substringAfter('/', "")
        if (rest.isEmpty()) return emptyList()
        return listOf("/$rest", "/storage/emulated/0/$rest")
    }

    /**
     * 別的 App 指定的輸出位置（MediaStore.EXTRA_OUTPUT）能不能寫：
     * - file:// 或沒有網址：不寫（相簿有「所有檔案」權限，等於讓對方指定蓋掉手機上任何一個檔）
     * - 相簿自己的分享網址：不寫（同上，root-path 是整台手機）
     * - 系統媒體庫、檔案、下載：對方要真的授權了寫入權限給相簿（系統會先確認對方自己有權限）才寫
     * - 其他（通常是對方自己的 FileProvider）：寫，這是裁切、換大頭照的正常用法
     */
    fun outputAllowed(scheme: String?, authority: String?, ownPackage: String, grantedByCaller: Boolean): Boolean {
        if (scheme != "content" || authority.isNullOrEmpty()) return false
        if (authority == ownPackage || authority.startsWith("$ownPackage.")) return false
        if (authority in SYSTEM_STORAGE_AUTHORITIES) return grantedByCaller
        return true
    }

    enum class CropOutcome { CONTINUE, REFUSE_UNSAFE, REFUSE_MISSING }

    /**
     * 別的 App 叫相簿裁切：輸出位置不能寫就不裁（REFUSE_UNSAFE）；沒指定輸出位置也不裁（REFUSE_MISSING）——
     * 原本會退回去蓋掉來源圖，修改時間也變成今天（Codex 審查 12/25 第 4 項）。不是裁切照舊。
     */
    fun cropOutcome(isCrop: Boolean, hasOutput: Boolean, outputUsable: Boolean): CropOutcome = when {
        !isCrop -> CropOutcome.CONTINUE
        !hasOutput -> CropOutcome.REFUSE_MISSING
        !outputUsable -> CropOutcome.REFUSE_UNSAFE
        else -> CropOutcome.CONTINUE
    }

    /**
     * 存檔能不能寫進目標（Codex 審查 12/25 第 5 項）：要蓋掉已經存在的檔（[overwriting]）時，
     * 原圖 EXIF 讀的時候出錯、或拍攝日期（含時區、次秒）抄過去讀回來對不上，就不寫，原檔保留。另存新檔不受影響。
     */
    fun mayWrite(overwriting: Boolean, exifReadFailed: Boolean, datesVerified: Boolean): Boolean =
        !overwriting || (!exifReadFailed && datesVerified)

    /**
     * 別的 App 給的網址，能不能照提供者說的「實際檔案路徑」（_data）直接開檔（Codex 審查 12/25 第 3 項）：
     * 只信 file:// 和系統的媒體庫、檔案、下載提供者；別人的提供者可以亂報路徑（指到上鎖資料夾或相簿自己的私人檔），改成透過網址讀。
     */
    fun trustsReportedPath(scheme: String?, authority: String?): Boolean =
        scheme == "file" || (scheme == "content" && authority in SYSTEM_STORAGE_AUTHORITIES)

    /** 外來的實際檔案路徑只收共用儲存空間（/storage/…）裡的，不收相簿自己的私人資料夾、/proc 這類 */
    fun inSharedStorage(path: String?): Boolean {
        if (path.isNullOrEmpty()) return false
        val key = org.fossify.commons.helpers.AzuPathKey.of(path)
        return key.startsWith("/storage/") && key.count { it == '/' } >= 3
    }

    /** 對方有沒有把這個網址的寫入權限交給相簿（帶授權旗標、網址放在 data 或 ClipData 裡；系統只讓真的有權限的 App 這樣交） */
    fun callerGrantedWrite(intent: Intent, uri: Uri): Boolean {
        if (intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0) return false
        if (intent.data == uri) return true
        val clip = intent.clipData ?: return false
        for (i in 0 until clip.itemCount) {
            if (clip.getItemAt(i).uri == uri) return true
        }
        return false
    }

    /** 這些路徑裡有任何一個落在上鎖資料夾（含上層、換寫法）就先問那個資料夾的密碼；都沒上鎖直接過 */
    fun checkLocked(activity: Activity, candidates: Collection<String>, callback: (Boolean) -> Unit) {
        val locked = activity.azuLockedFolderFor(candidates)
        if (locked == AZU_REFUSED_PATH) {
            callback(false)
        } else if (locked == null) {
            callback(true)
        } else {
            activity.handleLockedFolderOpening(locked, callback)
        }
    }
}
