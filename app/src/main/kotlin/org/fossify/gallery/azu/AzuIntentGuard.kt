package org.fossify.gallery.azu

import android.app.Activity
import android.content.Intent
import android.net.Uri
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.handleLockedFolderOpening
import org.fossify.commons.helpers.AzuLockedPath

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
        val protectedFolders = activity.baseConfig.azuProtectedFolders()
        val locked = candidates.firstNotNullOfOrNull { AzuLockedPath.lockedFolderFor(it, protectedFolders) }
        if (locked == null) {
            callback(true)
        } else {
            activity.handleLockedFolderOpening(locked, callback)
        }
    }
}
