package org.fossify.gallery.azu

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.fossify.commons.extensions.AZU_REFUSED_PATH
import org.fossify.commons.extensions.azuLockedFolderFor
import org.fossify.commons.extensions.getRealPathFromURI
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
        // Codex 複審 12/25 第 3 項：0@、10@ 這種帶使用者編號的寫法一樣是相簿自己的網址
        if (authority == null || bareAuthority(authority) != ownAuthority || decodedPath.isNullOrEmpty()) return emptyList()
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
        // Codex 複審 12/25 第 3 項：帶使用者編號的（10@media、0@相簿自己的提供者）比對不到下面的名單，一律不寫
        if ('@' in authority) return false
        if (authority == ownPackage || authority.startsWith("$ownPackage.")) return false
        if (authority in SYSTEM_STORAGE_AUTHORITIES) return grantedByCaller
        return true
    }

    /** 網址 authority 去掉前面的使用者編號（10@media → media），跟 Android 自己找提供者的算法一樣（取最後一個 @ 後面） */
    fun bareAuthority(authority: String?): String? = authority?.substringAfterLast('@')

    /**
     * 是不是叫相簿裁切（Codex 複審 12/25 第 2 項）：用 com.android.camera.action.CROP 叫的一律算，
     * 沒用這個 action 的看 crop 額外資料，字串 "true" 和布林 true 都算。原本只認字串，用裁切 action 卻沒帶的會被當一般編輯。
     */
    fun isCropRequest(action: String?, cropExtra: Any?): Boolean =
        action == CROP_ACTION || cropExtra == true || (cropExtra as? String)?.equals("true", ignoreCase = true) == true

    const val CROP_ACTION = "com.android.camera.action.CROP"

    /** 檔案身分：同一個儲存裝置上的同一個 inode 就是同一個檔（不管網址、路徑怎麼寫） */
    class FileIdentity(val device: Long, val inode: Long, val regular: Boolean)

    /** 比對用的網址寫法：scheme、authority 不分大小寫，authority 去掉使用者編號，路徑用解碼後的 */
    fun uriKey(scheme: String?, authority: String?, decodedPath: String?): String? {
        if (scheme.isNullOrEmpty() || decodedPath.isNullOrEmpty()) return null
        return "${scheme.lowercase()}://${bareAuthority(authority).orEmpty().lowercase()}$decodedPath"
    }

    /**
     * 別的 App 指定的輸出位置會不會就是來源那張（Codex 複審 12/25 第 1 項）：會、或判斷不出來，都回傳 true（不寫）。
     * - 網址一樣（換大小寫、加使用者編號也算）、或解析得出的實際路徑一樣：同一張
     * - 輸出位置打不開、或不是一般檔案（看不出背後是哪個檔）：判斷不出來
     * - 兩邊都是一般檔案，而且裝置和 inode 一樣：同一張（網址寫法不同也抓得到）
     * 來源本身不是一般檔案（提供者用管線傳）時，只能靠網址和路徑判斷。
     */
    fun mayBeSameFile(
        sourceKey: String?, outputKey: String?,
        sourcePath: String?, outputPath: String?,
        source: FileIdentity?, output: FileIdentity?
    ): Boolean {
        if (sourceKey != null && sourceKey == outputKey) return true
        if (org.fossify.commons.helpers.AzuInternalPass.samePath(sourcePath, outputPath)) return true
        if (output == null || !output.regular) return true
        return source != null && source.regular && source.device == output.device && source.inode == output.inode
    }

    /**
     * 打開網址看它背後是哪個檔；打不開回傳 null。先唯讀；[mayOpenForAppend]（只用在輸出位置，對方本來就要相簿寫）
     * 時唯讀打不開再用附加模式（對方只給寫入權限的情況，附加模式不會清空內容，也沒寫任何東西）。
     */
    private fun identityOf(context: Context, uri: Uri, mayOpenForAppend: Boolean): FileIdentity? {
        for (mode in if (mayOpenForAppend) arrayOf("r", "wa") else arrayOf("r")) {
            try {
                context.contentResolver.openFileDescriptor(uri, mode)?.use { pfd ->
                    val st = android.system.Os.fstat(pfd.fileDescriptor)
                    return FileIdentity(st.st_dev, st.st_ino, android.system.OsConstants.S_ISREG(st.st_mode))
                }
            } catch (ignored: Exception) {
            }
        }
        return null
    }

    /** 輸出位置 [output] 會不會就是來源 [source]（實際路徑 [sourcePath] 知道的話一起比）；判斷不出來也算會 */
    fun outputIsSource(context: Context, source: Uri, sourcePath: String?, output: Uri): Boolean {
        val outputPath = try {
            context.getRealPathFromURI(output)
        } catch (ignored: Exception) {
            null
        }
        val sourceFilePath = sourcePath ?: source.path.takeIf { source.scheme == "file" }
        return mayBeSameFile(
            uriKey(source.scheme, source.authority, source.path), uriKey(output.scheme, output.authority, output.path),
            sourceFilePath, outputPath, identityOf(context, source, false), identityOf(context, output, true)
        )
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
     * 存檔能不能寫進目標（Codex 審查 12/25 第 5 項）：原圖 EXIF 讀的時候出錯、或拍攝日期（含時區、次秒）抄過去讀回來對不上，就不寫。
     * azu27 審查（Codex 第 6 項）：另存新檔也一樣（副本的拍攝日期也不能不見）；[mustKeepDates] 只有「裁切給別的 App」是 false。
     * 原圖本來就沒有 EXIF 日期的（讀得到、只是沒有）不算出錯，照常存。
     */
    fun mayWrite(mustKeepDates: Boolean, exifReadFailed: Boolean, datesVerified: Boolean): Boolean =
        !mustKeepDates || (!exifReadFailed && datesVerified)

    /**
     * azu27 第七輪（Codex 第 15 項）：輸出網址讀的時候說「檔案不存在」之後，再照查到的資料列判斷它現在有沒有內容。
     * 只有「查得到這一筆、而且大小是 0」才算沒有內容（可以當新檔寫）。查不到資料列（[rowFound] = false；原本當成沒有內容：
     * 提供者暫時查不到、藏起來、權限不夠都會這樣，不代表真的不存在）、沒有大小欄位（[size] = null）、大小大於 0、
     * 查詢失敗（[rowFound] = null），一律是看不出來——不寫
     */
    fun presenceWhenMissing(rowFound: Boolean?, size: Long?): AzuSafeWrite.Presence =
        if (rowFound == true && size == 0L) AzuSafeWrite.Presence.NONE else AzuSafeWrite.Presence.UNKNOWN

    /**
     * 寫之前看過一次（[first]）、進了寫入鎖再看一次（[now]）：當初看到沒有內容、現在卻有了，EXIF 和時間的規則是照
     * 「新檔」準備的，不能拿來蓋既有的內容——當成看不出來（不寫）
     */
    fun presenceInLock(first: AzuSafeWrite.Presence, now: AzuSafeWrite.Presence): AzuSafeWrite.Presence =
        if (now == AzuSafeWrite.Presence.HAS && first != AzuSafeWrite.Presence.HAS) AzuSafeWrite.Presence.UNKNOWN else now

    /**
     * 存回網址時要守的規則（azu27 第七輪，Codex 第 15 項）。[isCropCommit]：這次是裁切給別的 App；
     * [toSource]：存回正在編輯的那一張；[hasContent]：輸出位置現在已經有內容。
     * 原本別的 App 指定的裁切輸出一律不管（EXIF 日期抄不進去照寫、修改時間不照規則）；輸出位置已經有內容的不能再排除在外：
     * - [mustKeepDates]：EXIF 的拍攝日期抄不進去就不寫。
     * - [timeRule]：寫完修改時間 = 寫入前的 + 1 秒。
     * - [mustKnowTime]：讀不到寫入前的修改時間就不寫（存回正在編輯的那一張照舊：讀不到也寫，只是套不上時間規則）。
     */
    data class OutputRules(val mustKeepDates: Boolean, val timeRule: Boolean, val mustKnowTime: Boolean)

    fun outputRules(isCropCommit: Boolean, toSource: Boolean, hasContent: Boolean): OutputRules =
        OutputRules(mustKeepDates = !isCropCommit || hasContent, timeRule = toSource || hasContent, mustKnowTime = hasContent && !toSource)

    /**
     * 存回網址時，寫進去的內容是從哪一張來的（實際路徑；不知道是 null）。azu27 第十一輪（Codex 抽查 A-3）。
     * - 正在編輯的那張是檔案網址（[sourceScheme] 是 file）：就是它的路徑 [sourcePath]；
     * - 是內容網址、對得回實際路徑（[sourceResolved]，媒體庫的網址）：用對回來的；
     * - 都沒有：只有「存回的就是正在編輯的那張」（[outputIsSource]）才用輸出網址對回來的路徑 [outputPath]。
     * 輸出位置是別的地方時絕對不能拿 [outputPath]：那是被蓋掉那一張，不是來源
     */
    fun sourcePathFor(sourceScheme: String?, sourcePath: String?, sourceResolved: String?, outputIsSource: Boolean, outputPath: String?): String? =
        sourcePath?.takeIf { sourceScheme == "file" && it.isNotEmpty() }
            ?: sourceResolved?.takeIf { sourceScheme == "content" && it.isNotEmpty() }
            ?: outputPath.takeIf { outputIsSource }

    /**
     * 從 [sourcePath] 那張來的內容該有的拍攝時間，寫進處理中紀錄用的字（azu27 第十一輪，Codex 抽查 A-3）。
     * 知道來源的實際路徑就照媒體庫查到的（[probe]；沒有那一筆、查詢失敗也照實記）；不知道路徑（不查）、查的時候出錯：記成「不知道」。
     * 一定回傳一個值：不回傳 null——紀錄裡沒有這一欄的意思是「跟被蓋掉那一張一樣」（[AzuDirectJournal.Entry.takenForEdited]），
     * 輸出位置原本有別張照片時，那是別張的拍攝時間。記成不知道的，救回時不寫任何值，也不把輸出位置原本那一筆的值放回去
     * （[AzuDirectRecover.planFor]）；也不記成「空的」（那會被當成知道的值寫進媒體庫）
     */
    fun editedTakenCode(sourcePath: String?, probe: (String) -> org.fossify.commons.helpers.AzuTakenKeep.Taken): String {
        val taken = try {
            sourcePath?.let(probe)
        } catch (e: Exception) {
            null
        }
        return AzuDirectJournal.takenCode(taken ?: org.fossify.commons.helpers.AzuTakenKeep.Taken.Failed)
    }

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
