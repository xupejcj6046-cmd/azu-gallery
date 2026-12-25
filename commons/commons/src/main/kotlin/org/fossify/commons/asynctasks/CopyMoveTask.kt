package org.fossify.commons.asynctasks

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.os.AsyncTask
import android.os.Handler
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.util.Pair
import androidx.documentfile.provider.DocumentFile
import org.fossify.commons.R
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.CONFLICT_KEEP_BOTH
import org.fossify.commons.helpers.CONFLICT_SKIP
import org.fossify.commons.helpers.getConflictResolution
import org.fossify.commons.helpers.isOreoPlus
import org.fossify.commons.interfaces.CopyMoveListener
import org.fossify.commons.models.FileDirItem
import java.io.File
import java.io.IOException
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTransfer
import org.fossify.commons.helpers.ensureBackgroundThread

class CopyMoveTask(
    val activity: BaseSimpleActivity, val copyOnly: Boolean, val copyMediaOnly: Boolean, val conflictResolutions: LinkedHashMap<String, Int>,
    listener: CopyMoveListener, val copyHidden: Boolean
) : AsyncTask<Pair<ArrayList<FileDirItem>, String>, Void, Boolean>() {
    private val INITIAL_PROGRESS_DELAY = 3000L
    private val PROGRESS_RECHECK_INTERVAL = 500L

    // azu27 審查（Codex 第 13 項）：每次操作有自己的 listener（只有這個工作拿著），不能用弱參照，不然會被回收、回呼就不見了。
    // activity 本來就是強參照，不會多佔記憶體
    private val mListener: CopyMoveListener = listener
    private var transferFailed = false
    private var mTransferredFiles = ArrayList<FileDirItem>()
    // Azu 相簿（12/25）：真的搬過去的「來源 → 實際目的路徑」（保留兩者改過名的是新名字），完成時交給呼叫的地方
    private val mResults = ArrayList<kotlin.Pair<String, String>>()
    private var mFileDirItemsToDelete = ArrayList<FileDirItem>()        // confirm the deletion of files on Android 11 from Downloads and Android at once
    private var mDocuments = LinkedHashMap<String, DocumentFile?>()
    private var mFiles = ArrayList<FileDirItem>()
    private var mFileCountToCopy = 0
    private var mDestinationPath = ""

    // progress indication
    private var mNotificationBuilder: NotificationCompat.Builder
    private var mCurrFilename = ""
    private var mCurrentProgress = 0L
    private var mMaxSize = 0
    private var mNotifId = 0
    private var mIsTaskOver = false
    private var mProgressHandler = Handler()

    init {
        mNotificationBuilder = NotificationCompat.Builder(activity)
    }

    override fun doInBackground(vararg params: Pair<ArrayList<FileDirItem>, String>): Boolean {
        if (params.isEmpty()) {
            return false
        }

        val pair = params[0]
        mFiles = pair.first!!
        mDestinationPath = pair.second!!
        mFileCountToCopy = mFiles.size
        mNotifId = (System.currentTimeMillis() / 1000).toInt()
        mMaxSize = 0
        for (file in mFiles) {
            if (file.size == 0L) {
                file.size = file.getProperSize(activity, copyHidden)
            }

            val newPath = "$mDestinationPath/${file.name}"
            val fileExists = activity.getDoesFilePathExist(newPath)
            if (getConflictResolution(conflictResolutions, newPath) != CONFLICT_SKIP || !fileExists) {
                mMaxSize += (file.size / 1000).toInt()
            }
        }

        mProgressHandler.postDelayed({
            initProgressNotification()
            updateProgress()
        }, INITIAL_PROGRESS_DELAY)

        for (file in mFiles) {
            try {
                val newPath = "$mDestinationPath/${file.name}"
                var newFileDirItem = FileDirItem(newPath, newPath.getFilenameFromPath(), file.isDirectory)
                if (activity.getDoesFilePathExist(newPath)) {
                    val resolution = getConflictResolution(conflictResolutions, newPath)
                    // Azu 相簿：目的地已經有同名「檔案」時絕不覆蓋（覆蓋會把那張別的照片直接蓋掉、不進回收桶）；
                    // 只有「保留兩者」才另取名字，其他一律跳過。資料夾的「合併」照舊（合併時同名檔本來就跳過）
                    if (resolution == CONFLICT_SKIP || (resolution != CONFLICT_KEEP_BOTH && !file.isDirectory)) {
                        mFileCountToCopy--
                        continue
                    } else if (resolution == CONFLICT_KEEP_BOTH) {
                        val newFile = activity.getAlternativeFile(File(newFileDirItem.path))
                        newFileDirItem = FileDirItem(newFile.path, newFile.name, newFile.isDirectory)
                    }
                }

                copy(file, newFileDirItem)
            } catch (e: Exception) {
                activity.showErrorToast(e)
                return false
            }
        }

        return true
    }

    override fun onPostExecute(success: Boolean) {
        if (activity.isFinishing || activity.isDestroyed) {
            return
        }

        mProgressHandler.removeCallbacksAndMessages(null)
        activity.notificationManager.cancel(mNotifId)
        // azu27 審查（Codex 第 12 項）：Android 11 以上受保護的原檔要等系統刪除確認的結果，再決定哪些算搬走
        deleteProtectedFiles { report(success) }
    }

    /**
     * azu27 審查（Codex 第 12 項）：搬移完逐一確認原檔真的不在了才算搬走；原檔還在的（系統刪除確認按取消、刪除失敗）
     * 放進 keptSources，呼叫的地方當複製處理（收藏、標籤、日期留在原檔）。
     * 中途出錯的：已經搬好的照樣交回去（不然那些照片的收藏、標籤、日期不會跟過去）。
     */
    private fun report(success: Boolean) {
        val results = mResults.toList()
        val copiedAll = success && !transferFailed && mTransferredFiles.size >= mFileCountToCopy
        val oneFile = mTransferredFiles.size == 1
        ensureBackgroundThread {
            val kept = keptSourcesOf(copyOnly, results) { activity.getDoesFilePathExist(it) }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (success || results.isNotEmpty()) {
                    mListener.copySucceededWithResults(copyOnly, copiedAll, mDestinationPath, oneFile, results, kept)
                } else {
                    mListener.copyFailed()
                }
            }
        }
    }

    private fun initProgressNotification() {
        val channelId = "Copy/Move"
        val title = activity.getString(if (copyOnly) R.string.copying else R.string.moving)
        if (isOreoPlus()) {
            val importance = NotificationManager.IMPORTANCE_LOW
            NotificationChannel(channelId, title, importance).apply {
                enableLights(false)
                enableVibration(false)
                activity.notificationManager.createNotificationChannel(this)
            }
        }

        mNotificationBuilder.setContentTitle(title)
            .setSmallIcon(R.drawable.ic_copy_vector)
            .setChannelId(channelId)
    }

    private fun updateProgress() {
        if (mIsTaskOver) {
            activity.notificationManager.cancel(mNotifId)
            cancel(true)
            return
        }

        mNotificationBuilder.apply {
            setContentText(mCurrFilename)
            setProgress(mMaxSize, (mCurrentProgress / 1000).toInt(), false)
            activity.notificationManager.notify(mNotifId, build())
        }

        mProgressHandler.removeCallbacksAndMessages(null)
        mProgressHandler.postDelayed({
            updateProgress()

            if (mCurrentProgress / 1000 >= mMaxSize) {
                mIsTaskOver = true
            }
        }, PROGRESS_RECHECK_INTERVAL)
    }

    private fun copy(source: FileDirItem, destination: FileDirItem) {
        if (source.isDirectory) {
            copyDirectory(source, destination.path)
        } else {
            copyFile(source, destination)
        }
    }

    private fun copyDirectory(source: FileDirItem, destinationPath: String) {
        if (!activity.createDirectorySync(destinationPath)) {
            val error = String.format(activity.getString(R.string.could_not_create_folder), destinationPath)
            activity.showErrorToast(error)
            return
        }

        if (activity.isPathOnOTG(source.path)) {
            val children = activity.getDocumentFile(source.path)?.listFiles() ?: return
            for (child in children) {
                val newPath = "$destinationPath/${child.name}"
                if (File(newPath).exists()) {
                    continue
                }

                val oldPath = "${source.path}/${child.name}"
                val oldFileDirItem = FileDirItem(oldPath, child.name!!, child.isDirectory, 0, child.length())
                val newFileDirItem = FileDirItem(newPath, child.name!!, child.isDirectory)
                copy(oldFileDirItem, newFileDirItem)
            }
            mTransferredFiles.add(source)
        } else if (activity.isRestrictedSAFOnlyRoot(source.path)) {
            activity.getAndroidSAFFileItems(source.path, true) { files ->
                for (child in files) {
                    val newPath = "$destinationPath/${child.name}"
                    if (activity.getDoesFilePathExist(newPath)) {
                        continue
                    }

                    val oldPath = "${source.path}/${child.name}"
                    val oldFileDirItem = FileDirItem(oldPath, child.name, child.isDirectory, 0, child.size)
                    val newFileDirItem = FileDirItem(newPath, child.name, child.isDirectory)
                    copy(oldFileDirItem, newFileDirItem)
                }
                mTransferredFiles.add(source)
            }
        } else if (activity.isAccessibleWithSAFSdk30(source.path)) {
            val children = activity.getDocumentSdk30(source.path)?.listFiles() ?: return
            for (child in children) {
                val newPath = "$destinationPath/${child.name}"
                if (File(newPath).exists()) {
                    continue
                }

                val oldPath = "${source.path}/${child.name}"
                val oldFileDirItem = FileDirItem(oldPath, child.name!!, child.isDirectory, 0, child.length())
                val newFileDirItem = FileDirItem(newPath, child.name!!, child.isDirectory)
                copy(oldFileDirItem, newFileDirItem)
            }
            mTransferredFiles.add(source)
        } else {
            val children = File(source.path).list()
            for (child in children) {
                val newPath = "$destinationPath/$child"
                if (activity.getDoesFilePathExist(newPath)) {
                    continue
                }

                val oldFile = File(source.path, child)
                val oldFileDirItem = oldFile.toFileDirItem(activity)
                val newFileDirItem = FileDirItem(newPath, newPath.getFilenameFromPath(), oldFile.isDirectory)
                copy(oldFileDirItem, newFileDirItem)
            }
            mTransferredFiles.add(source)
        }
    }

    private fun copyFile(source: FileDirItem, destination: FileDirItem) {
        if (copyMediaOnly && !source.path.isMediaFile()) {
            mCurrentProgress += source.size
            return
        }

        val directory = destination.getParentPath()
        if (!activity.createDirectorySync(directory)) {
            val error = String.format(activity.getString(R.string.could_not_create_folder), directory)
            activity.showErrorToast(error)
            mCurrentProgress += source.size
            return
        }

        mCurrFilename = source.name
        try {
            if (!mDocuments.containsKey(directory) && activity.needsStupidWritePermissions(destination.path)) {
                mDocuments[directory] = activity.getDocumentFile(directory)
            }
            val original = File(source.path)
            val before = original.lastModified()
            // Azu 相簿（12/25）：先記下來源在媒體庫的拍攝時間，新檔掃描完放回同一個值（搬移時來源那筆之後會被刪掉，要先記）
            val takenBefore = AzuTakenKeep.before(activity.applicationContext, source.path)
            // azu27 審查（Codex 第 7 項）：Android 8～10 重試過還是查不到原本的拍攝時間，新檔掃描完就放不回去（可能差 8 小時），
            // 這一張不複製、不搬（原檔不動），算失敗回報
            if (AzuTakenKeep.mustStop(takenBefore)) throw IOException("查不到這張照片原本的拍攝日期，沒有${if (copyOnly) "複製" else "搬移"}，已保留原檔")
            AzuTransfer.copy(
                expected = source.size,
                source = { activity.getFileInputStreamSync(source.path) },
                create = {
                    if (activity.getDoesFilePathExist(destination.path)) throw IOException("目的檔案已存在，未覆蓋")
                    activity.azuNewFileOutputStreamSync(destination.path, source.path.getMimeType(), mDocuments[directory])
                },
                readBack = if (copyOnly) null else ({ activity.getFileInputStreamSync(destination.path) }),
                progress = { mCurrentProgress += it },
            )
            if (!activity.getDoesFilePathExist(destination.path)) throw IOException("找不到目的檔案，已保留原檔")
            // 寫完才登記（綁這次操作和新檔的身分），新檔掃描完放回來源原本的值
            AzuTakenKeep.keepCommitted(destination.path, takenBefore, source = source.path)
            if (copyOnly) {
                // Azu 相簿（12/25）：先把修改時間改好再掃一次（原本掃描、改時間、再掃一次，兩次掃描各自算拍攝時間）
                if (activity.baseConfig.keepLastModified) {
                    updateLastModifiedValues(source, destination)
                }
                activity.rescanPath(destination.path)
            } else {
                if (activity.baseConfig.keepLastModified) {
                    updateLastModifiedValues(source, destination)
                    activity.rescanPath(destination.path)
                }
                if (before > 0L && (original.lastModified() != before || original.length() != source.size)) {
                    throw IOException("搬移期間來源檔案已變更，已保留原檔")
                }
                deleteSourceFile(source)
            }
            mTransferredFiles.add(source)
            mResults.add(source.path to destination.path)
        } catch (e: Exception) {
            transferFailed = true
            activity.showErrorToast(e)
        }
    }

    private fun updateLastModifiedValues(source: FileDirItem, destination: FileDirItem) {
        copyOldLastModified(source.path, destination.path)
        val lastModified = File(source.path).lastModified()
        if (lastModified != 0L) {
            val file = File(destination.path)
            val restored = file.setLastModified(lastModified)
            if (!copyOnly && !restored && file.lastModified() != lastModified) {
                throw IOException("目的檔案無法保留日期，已保留原檔")
            }
        }
    }

    private fun deleteSourceFile(source: FileDirItem) {
        if (activity.isRestrictedWithSAFSdk30(source.path) && !activity.canManageMedia()) {
            mFileDirItemsToDelete.add(source)
        } else {
            activity.deleteFileBg(source, isDeletingMultipleFiles = false)
            // azu27 審查（Codex 第 12 項）：原檔真的刪掉了才清媒體庫紀錄（刪失敗的原檔要留在相簿裡）
            if (!activity.getDoesFilePathExist(source.path)) activity.deleteFromMediaStore(source.path)
        }
    }

    // if we delete multiple files from Downloads folder on Android 11 or 12 without being a Media Management app, show the confirmation dialog just once
    // azu27 審查（Codex 第 12、18 項）：網址在背景查（原本在主執行緒）；等系統確認的結果才往下走（[done]），
    // 只清真的刪掉的媒體庫紀錄。按取消、跳不出確認框也會往下走（deleteSDK30Uris 例外時回傳 false）
    private fun deleteProtectedFiles(done: () -> Unit) {
        if (mFileDirItemsToDelete.isEmpty()) {
            done()
            return
        }
        val items = ArrayList(mFileDirItemsToDelete)
        ensureBackgroundThread {
            val fileUris = activity.getFileUrisFromFileDirItems(items)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                activity.deleteSDK30Uris(fileUris) { _ ->
                    ensureBackgroundThread {
                        items.forEach {
                            if (!activity.getDoesFilePathExist(it.path)) activity.deleteFromMediaStore(it.path)
                        }
                        activity.runOnUiThread { done() }
                    }
                }
            }
        }
    }

    companion object {
        /** azu27 審查（Codex 第 12 項）：搬移結果裡原檔還在的來源（複製不算）；[exists] 在背景執行 */
        fun keptSourcesOf(copyOnly: Boolean, results: List<kotlin.Pair<String, String>>, exists: (String) -> Boolean): Set<String> =
            if (copyOnly) emptySet() else results.map { it.first }.filter(exists).toSet()
    }

    private fun copyOldLastModified(sourcePath: String, destinationPath: String) {
        val projection = arrayOf(
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_MODIFIED
        )

        val uri = MediaStore.Files.getContentUri("external")
        val selection = "${MediaStore.MediaColumns.DATA} = ?"
        var selectionArgs = arrayOf(sourcePath)
        val cursor = activity.applicationContext.contentResolver.query(uri, projection, selection, selectionArgs, null)

        cursor?.use {
            if (cursor.moveToFirst()) {
                val dateTaken = cursor.getLongValue(MediaStore.Images.Media.DATE_TAKEN)
                val dateModified = cursor.getIntValue(MediaStore.Images.Media.DATE_MODIFIED)

                selectionArgs = arrayOf(destinationPath)
                // azu27 審查（Codex 第 2 項）：修改時間、拍攝時間分開寫（拍攝時間被拒絕不影響修改時間）
                if (dateModified > 0) {
                    val modified = ContentValues().apply { put(MediaStore.Images.Media.DATE_MODIFIED, dateModified) }
                    activity.applicationContext.contentResolver.update(uri, modified, selection, selectionArgs)
                }
                // 拍攝時間只有 Android 8～10 寫、而且只寫來源原本的有效值（NULL 讀出來是 0，不寫成 1970 年）；
                // Android 11 以上連請求都不送（使用者規定），掃描後的值由 AzuTakenKeep 讀回比對、記 log
                if (AzuTakenKeep.mayWriteTaken() && dateTaken > 0L) {
                    try {
                        val taken = ContentValues().apply { put(MediaStore.Images.Media.DATE_TAKEN, dateTaken) }
                        activity.applicationContext.contentResolver.update(uri, taken, selection, selectionArgs)
                    } catch (ignored: Exception) {
                    }
                }
            }
        }
    }
}
