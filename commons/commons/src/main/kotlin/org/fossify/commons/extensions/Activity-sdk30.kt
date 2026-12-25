package org.fossify.commons.extensions

import android.content.ContentValues
import android.provider.MediaStore
import org.fossify.commons.R
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.models.FileDirItem
import java.io.File
import java.io.InputStream
import java.io.OutputStream

fun BaseSimpleActivity.copySingleFileSdk30(source: FileDirItem, destination: FileDirItem): Boolean {
    val directory = destination.getParentPath()
    if (!createDirectorySync(directory)) {
        val error = String.format(getString(R.string.could_not_create_folder), directory)
        showErrorToast(error)
        return false
    }

    var inputStream: InputStream? = null
    var out: OutputStream? = null
    try {

        out = azuNewFileOutputStreamSync(destination.path, source.path.getMimeType())
        inputStream = getFileInputStreamSync(source.path)!!

        var copiedSize = 0L
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var bytes = inputStream.read(buffer)
        while (bytes >= 0) {
            out!!.write(buffer, 0, bytes)
            copiedSize += bytes
            bytes = inputStream.read(buffer)
        }

        out?.flush()

        return if (source.size == copiedSize && getDoesFilePathExist(destination.path)) {
            // Azu 相簿：先關檔再把日期改回原本的（不然關檔時日期又會變成「現在」）
            inputStream.close()
            out?.close()
            if (baseConfig.keepLastModified) {
                copyOldLastModified(source.path, destination.path)
                val lastModified = File(source.path).lastModified()
                if (lastModified != 0L) {
                    File(destination.path).setLastModified(lastModified)
                }
            }
            true
        } else {
            false
        }
    } finally {
        inputStream?.close()
        out?.close()
    }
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
