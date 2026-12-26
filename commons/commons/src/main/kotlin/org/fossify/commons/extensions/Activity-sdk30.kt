package org.fossify.commons.extensions

import android.content.ContentValues
import android.provider.MediaStore
import org.fossify.commons.R
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuTransfer
import org.fossify.commons.models.FileDirItem
import java.io.File

/**
 * Android 11 以上改名改不動時的做法：把檔案抄到新名字，呼叫的地方接著刪掉原檔。
 * azu27 第七輪（原則 3；跟 Codex 第 5 項同一類，審查沒列到這一條路）：回傳 true 之後原檔馬上會被刪，所以改成跟搬移同一套——
 * - 只建新的（排他建立）。原本先看「不存在」再開輸出：等系統授權框的期間冒出同名的檔，會被清空再蓋掉。
 *   已經在那裡的檔只有一種可以寫：長度是 0 的（只改大小寫時，呼叫端自己剛建的空白暫存檔）；有內容的一律不碰、回傳 false。
 * - 邊抄邊算雜湊，關好之後整份讀回來比（原本只看抄了幾個位元組、檔案在不在）。
 * - 抄完再看一次原檔的大小、修改時間跟抄之前一樣（抄的時候被改過就不算）。
 * - 沒抄好：這次建的那一份只在證明得了還是這次寫的那一份時才清掉（[AzuTransfer.cleanup]）。
 */
fun BaseSimpleActivity.copySingleFileSdk30(source: FileDirItem, destination: FileDirItem): Boolean {
    val directory = destination.getParentPath()
    if (!createDirectorySync(directory)) {
        val error = String.format(getString(R.string.could_not_create_folder), directory)
        showErrorToast(error)
        return false
    }

    val original = File(source.path)
    val before = original.length() to original.lastModified()
    val target = File(destination.path)
    // 呼叫端自己剛建的空白暫存檔（只改大小寫的時候）：可以寫進去
    val emptyTemp = target.isFile && target.length() == 0L
    if (!emptyTemp && getDoesFilePathExist(destination.path)) return false
    val trace = AzuTransfer.Trace()
    // 沒抄好：這次寫過的那一份，證明得了還是這次寫的才清掉；呼叫端給的空白暫存檔沒寫過、還是空的也收掉（空檔沒有內容可以丟）
    fun cleanUp() {
        if (trace.created) {
            azuRemoveOwnPartial(source.path, destination.path, trace)
        } else if (emptyTemp && target.isFile && target.length() == 0L) {
            target.delete()
        }
    }
    val copied = try {
        AzuTransfer.copy(
            expected = source.size,
            source = { getFileInputStreamSync(source.path) },
            create = {
                if (emptyTemp) {
                    azuNewFileOutputStreamSync(destination.path, source.path.getMimeType())
                } else {
                    azuCreateNewFileOutputStreamSync(destination.path, source.path.getMimeType())
                }
            },
            readBack = { getFileInputStreamSync(destination.path) },
            trace = trace,
        ) {}
        getDoesFilePathExist(destination.path) && (original.length() to original.lastModified()) == before
    } catch (e: AzuTransfer.TargetExists) {
        return false
    } catch (e: AzuTransfer.Broken) {
        false
    } catch (e: Exception) {
        // 其他錯誤照舊往外丟（呼叫的地方會顯示）；這次寫過的那一份先照規則清掉
        cleanUp()
        throw e
    }
    if (!copied) {
        cleanUp()
        return false
    }
    // Azu 相簿：先關檔再把日期改回原本的（不然關檔時日期又會變成「現在」）
    if (baseConfig.keepLastModified) {
        copyOldLastModified(source.path, destination.path)
        val lastModified = File(source.path).lastModified()
        if (lastModified != 0L) {
            File(destination.path).setLastModified(lastModified)
        }
    }
    return true
}

/** 這次建的、沒抄好的那一份：證明得了現在還是這次寫的那一份才清掉（見 [AzuTransfer.partialIsOurs]）；證明不了就不碰 */
internal fun BaseSimpleActivity.azuRemoveOwnPartial(source: String, path: String, trace: AzuTransfer.Trace): AzuTransfer.Cleanup {
    val result = AzuTransfer.cleanup(
        trace,
        exists = { getDoesFilePathExist(path) },
        stat = {
            var size = -1L
            val now = AzuHash.sha256({ getFileInputStreamSync(path) }) { size = it }
            if (now == null) null else size to now
        },
        isSourcePrefix = { n -> AzuTransfer.samePrefix({ getFileInputStreamSync(source) }, { getFileInputStreamSync(path) }, n) },
        delete = {
            val f = File(path)
            val direct = f.exists() && f.delete()
            // 直接刪不掉的（記憶卡）、直接看不到的（隨身碟）改走系統文件介面
            if (!direct && (f.exists() || isPathOnOTG(path))) tryFastDocumentDelete(path, false)
            !getDoesFilePathExist(path)
        },
    )
    if (result == AzuTransfer.Cleanup.GONE || result == AzuTransfer.Cleanup.REMOVED) {
        try {
            deleteFromMediaStore(path)
        } catch (ignored: Exception) {
        }
    }
    return result
}

fun BaseSimpleActivity.copyOldLastModified(sourcePath: String, destinationPath: String) {
    val projection = arrayOf(MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_MODIFIED)
    val uri = MediaStore.Files.getContentUri("external")
    val selection = "${MediaStore.MediaColumns.DATA} = ?"
    var selectionArgs = arrayOf(sourcePath)
    val cursor = applicationContext.contentResolver.query(uri, projection, selection, selectionArgs, null)

    cursor?.use {
        if (cursor.moveToFirst()) {
            val dateTaken = cursor.getLongValue(MediaStore.Images.Media.DATE_TAKEN)
            val dateModified = cursor.getIntValue(MediaStore.Images.Media.DATE_MODIFIED)

            selectionArgs = arrayOf(destinationPath)
            // azu27 審查（Codex 第 2 項）：修改時間、拍攝時間分開寫（拍攝時間被拒絕不影響修改時間）
            if (dateModified > 0) {
                val modified = ContentValues().apply { put(MediaStore.Images.Media.DATE_MODIFIED, dateModified) }
                applicationContext.contentResolver.update(uri, modified, selection, selectionArgs)
            }
            // 拍攝時間只有 Android 8～10 寫、而且只寫來源原本的有效值（NULL 讀出來是 0，不寫成 1970 年）；
            // Android 11 以上連請求都不送（使用者規定）
            if (org.fossify.commons.helpers.AzuTakenKeep.mayWriteTaken() && dateTaken > 0L) {
                try {
                    val taken = ContentValues().apply { put(MediaStore.Images.Media.DATE_TAKEN, dateTaken) }
                    applicationContext.contentResolver.update(uri, taken, selection, selectionArgs)
                } catch (ignored: Exception) {
                }
            }
        }
    }
}
