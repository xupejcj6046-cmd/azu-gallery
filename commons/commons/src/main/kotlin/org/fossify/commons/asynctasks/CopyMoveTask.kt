package org.fossify.commons.asynctasks

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentUris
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
import android.util.Log
import android.widget.Toast
import org.fossify.commons.helpers.AzuDeletePlan
import org.fossify.commons.helpers.AzuDeleteWatch
import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuSourceDelete
import org.fossify.commons.helpers.AzuSystemAsk
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTransfer
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isRPlus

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
    // confirm the deletion of files on Android 11 from Downloads and Android at once
    // azu27 第六輪（Codex 第 5 項）：連同複製當時的原檔大小、時間和目的檔一起記，送系統確認之前再核對一次
    private var mFileDirItemsToDelete = ArrayList<kotlin.Pair<FileDirItem, AzuSourceDelete.Copied>>()
    // azu27 第六輪（Codex 第 18 項）：這次建了目的檔、沒抄完又刪不掉的（留在目的資料夾的半份），最後告訴使用者
    private val mPartialLeft = ArrayList<String>()
    // azu27 第七輪（Codex 第 5 項）：這次建了目的檔、沒抄好，但證明不了那個檔現在還是這次寫的那一份（可能被別的程式換過）：不刪，最後告訴使用者
    private val mTargetUnsure = ArrayList<String>()
    // azu27 第五輪（Claude 第 11 項）：沒做成的張數和第一個原因，最後合成一句提示（原本一張跳一個寫死的中文提示）
    private var mUnknownTaken = 0
    private var mFailedCount = 0
    private var mFirstFailure: String? = null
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
        finishTask(success)
    }

    // azu27 第五輪（Codex 第 19 項）：進度跑滿不再取消工作，平常不會走到這裡；萬一被取消，doInBackground 已經做完的照樣結算
    override fun onCancelled(result: Boolean?) {
        finishTask(result == true)
    }

    /**
     * azu27 審查（Codex 第 12 項）：Android 11 以上受保護的原檔要等系統刪除確認的結果，再決定哪些算搬走。
     * azu27 第五輪（Codex 第 19 項）：畫面已經關掉也要結算（原本直接 return：搬過去的照片收藏、標籤、App 日期表都不會跟過去）；
     * 只是沒有畫面可以跳系統刪除確認，那些原檔留著、當複製處理
     */
    private fun finishTask(success: Boolean) {
        mProgressHandler.removeCallbacksAndMessages(null)
        mIsTaskOver = true
        activity.notificationManager.cancel(mNotifId)
        if (activity.isFinishing || activity.isDestroyed) {
            report(success)
        } else {
            deleteProtectedFiles { report(success) }
        }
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
        val unknownTaken = mUnknownTaken
        val failedCount = mFailedCount
        val firstFailure = mFirstFailure.orEmpty()
        val partialLeft = mPartialLeft.toList()
        val targetUnsure = mTargetUnsure.toList()
        ensureBackgroundThread {
            val kept = keptSourcesOf(copyOnly, results) { activity.getDoesFilePathExist(it) }
            activity.runOnUiThread {
                // azu27 第五輪（Claude 第 11 項）：沒做成的合成一句提示（畫面關掉了 toast 自己不顯示）
                if (unknownTaken > 0) activity.toast(activity.getString(R.string.azu_taken_unknown_skipped, unknownTaken), Toast.LENGTH_LONG)
                if (failedCount > 0) {
                    val text = if (copyOnly) R.string.azu_copy_some_failed else R.string.azu_move_some_failed
                    activity.toast(activity.getString(text, failedCount, firstFailure), Toast.LENGTH_LONG)
                }
                if (partialLeft.isNotEmpty()) {
                    activity.toast(activity.getString(R.string.azu_copy_partial_left, partialLeft.size, partialLeft.first()), Toast.LENGTH_LONG)
                }
                if (targetUnsure.isNotEmpty()) {
                    activity.toast(activity.getString(R.string.azu_copy_target_unsure, targetUnsure.size, targetUnsure.first()), Toast.LENGTH_LONG)
                }
                // azu27 第五輪（Codex 第 19 項）：畫面關掉了也交回去（收藏、標籤、日期要跟過去；畫面的重新整理由呼叫的地方看畫面還在不在）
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
            // azu27 第五輪（Codex 第 19 項）：進度跑滿只收掉通知，不取消工作。原本會把整個工作取消：位元組抄完的時候可能還在讀回比對、
            // 改時間、刪原檔，被取消就不走 onPostExecute，搬過去的收藏、標籤、日期都不會跟過去，也不會有任何提示
            activity.notificationManager.cancel(mNotifId)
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
            // azu27 第五輪（Claude 第 11 項）：不再一張跳一個提示，最後合成一句（見 report）
            failed(String.format(activity.getString(R.string.could_not_create_folder), directory), null)
            mCurrentProgress += source.size
            return
        }

        mCurrFilename = source.name
        // azu27 第七輪（Codex 第 5 項）：這次到底寫了什麼進目的檔（出錯要清掉之前，拿它證明那個檔還是這次寫的那一份）
        val trace = AzuTransfer.Trace()
        var copied = false
        var before = 0L
        // 抄過去的內容的雜湊（邊抄邊算；搬移時目的檔讀回來比對過）：刪來源前都拿它比（原則 3、7）
        var sha = ""
        try {
            if (!mDocuments.containsKey(directory) && activity.needsStupidWritePermissions(destination.path)) {
                mDocuments[directory] = activity.getDocumentFile(directory)
            }
            val original = File(source.path)
            before = original.lastModified()
            // Azu 相簿（12/25）：先記下來源在媒體庫的拍攝時間，新檔掃描完放回同一個值（搬移時來源那筆之後會被刪掉，要先記）
            val takenBefore = AzuTakenKeep.before(activity.applicationContext, source.path)
            // azu27 審查（Codex 第 7 項）：Android 8～10 重試過還是查不到原本的拍攝時間，新檔掃描完就放不回去（可能差 8 小時），
            // 這一張不複製、不搬（原檔不動），最後合成一句提示（azu27 第五輪 Claude 第 11 項：原本一張跳一個寫死的中文提示）
            if (AzuTakenKeep.mustStop(takenBefore)) {
                transferFailed = true
                mUnknownTaken++
                mCurrentProgress += source.size
                return
            }
            sha = AzuTransfer.copy(
                expected = source.size,
                source = { activity.getFileInputStreamSync(source.path) },
                // azu27 第七輪（Codex 第 5 項）：只建新的（排他建立），絕不打開已經在那裡的檔。
                // 原本先看「不存在」再開輸出，兩步中間冒出來的同名檔會被清空
                create = {
                    try {
                        activity.azuCreateNewFileOutputStreamSync(destination.path, source.path.getMimeType(), mDocuments[directory])
                    } catch (e: AzuTransfer.TargetExists) {
                        throw Failure(R.string.azu_copy_target_exists)
                    }
                },
                readBack = if (copyOnly) null else ({ activity.getFileInputStreamSync(destination.path) }),
                trace = trace,
                progress = { mCurrentProgress += it },
            )
            if (!activity.getDoesFilePathExist(destination.path)) throw Failure(R.string.azu_copy_target_missing)
            // 目的檔整份抄好、核對過了（搬移有讀回比對）：之後就算出錯也是一份完整的照片
            copied = true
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
                    throw Failure(R.string.azu_move_source_changed)
                }
            }
            // azu27 第五輪（Codex 第 11 項）：抄好、核對好就記下來；搬移的原檔刪不刪得掉，結算時逐張看原檔還在不在（見 report）
            mTransferredFiles.add(source)
            mResults.add(source.path to destination.path)
        } catch (e: Exception) {
            // azu27 第六輪（Codex 第 18 項）：原本這裡直接說「原檔都沒動」，目的資料夾卻可能多了一份完整或不完整的照片
            val reason = when (e) {
                is Failure -> activity.getString(e.reason)
                is AzuTransfer.Broken -> activity.getString(problemText(e.problem))
                else -> e.message ?: e.javaClass.simpleName
            }
            if (copied && !copyOnly && azuSameNow(source.path, destination.path)) {
                // 整份抄好、現在跟原檔逐位元組一樣，只是搬不成（例如修改時間保留不了）：兩份都留、原檔不刪，
                // 交回去當複製（結算時會說「兩邊都留著」），沒搬成的原因照樣說
                mTransferredFiles.add(source)
                mResults.add(source.path to destination.path)
                failed(reason, e)
            } else {
                // 沒抄完、或原檔途中被改過（目的檔可能是新舊混在一起的一份）：這次建的目的檔清掉，刪不掉的告訴使用者；原檔不動。
                // azu27 第七輪（Codex 第 5 項）：只清證明得了「現在還是這次寫的那一份」的；證明不了（可能被別的程式換成別張照片）就不碰，告訴使用者
                if (trace.created) {
                    when (azuRemovePartial(source.path, destination.path, trace)) {
                        AzuTransfer.Cleanup.CANT_DELETE -> mPartialLeft.add(destination.name)
                        AzuTransfer.Cleanup.NOT_OURS -> mTargetUnsure.add(destination.name)
                        else -> Unit
                    }
                }
                failed(reason, e)
            }
            return
        }
        if (!copyOnly) {
            try {
                val copiedInfo = AzuSourceDelete.Copied(source.path, destination.path, source.size, before, sha, File(destination.path).lastModified())
                deleteSourceFile(source, copiedInfo)
            } catch (e: Exception) {
                // 刪不掉的原檔留著，結算時當複製處理
                Log.w(TAG, "source not deleted", e)
            }
        }
    }

    /**
     * 這次建的、沒抄好的目的檔清掉（掃描過的話媒體庫那筆也清掉）。
     * azu27 第七輪（原則 3；Codex 第 5 項）：只清「證明得了現在還是這次寫的那一份」的（[AzuTransfer.partialIsOurs]：
     * 大小、雜湊等於這次寫進去的，或是來源的前面那一段）。原本只憑「這次開過那個路徑的輸出」就刪：
     * 中間被別的程式換成另一張照片的話，會把那張照片刪掉。
     */
    private fun azuRemovePartial(source: String, path: String, trace: AzuTransfer.Trace): AzuTransfer.Cleanup =
        activity.azuRemoveOwnPartial(source, path, trace)

    /** 複製出錯的原因換成字串資源（azu27 第六輪 Codex 第 21 項） */
    private fun problemText(p: AzuTransfer.Problem): Int = when (p) {
        AzuTransfer.Problem.CANT_READ_SOURCE -> R.string.azu_copy_cant_read_source
        AzuTransfer.Problem.CANT_CREATE_TARGET -> R.string.azu_copy_cant_create_target
        AzuTransfer.Problem.READ_STOPPED -> R.string.azu_copy_read_stopped
        AzuTransfer.Problem.SOURCE_SIZE_CHANGED -> R.string.azu_copy_source_size_changed
        AzuTransfer.Problem.CANT_READ_BACK -> R.string.azu_copy_cant_read_back
        AzuTransfer.Problem.TARGET_SIZE_WRONG -> R.string.azu_copy_target_size_wrong
        AzuTransfer.Problem.TARGET_MISMATCH -> R.string.azu_copy_target_mismatch
    }

    /** 兩個檔案現在逐位元組一樣（讀不到算不一樣） */
    private fun azuSameNow(a: String, b: String): Boolean =
        AzuTransfer.sameContent({ activity.getFileInputStreamSync(a) }, { activity.getFileInputStreamSync(b) })

    /**
     * 刪原檔前的最後一刻：原檔沒被換掉、目的檔還在、兩邊現在的內容雜湊都等於抄的時候記下的（見 [AzuSourceDelete.stillSame]）。
     * azu27 第七輪（原則 3、7）：改比雜湊（原本兩邊整份讀出來互相比）
     */
    private fun stillSame(c: AzuSourceDelete.Copied): Boolean = AzuSourceDelete.stillSame(
        c,
        sourceStat = { p -> File(p).let { it.length() to it.lastModified() } },
        exists = { activity.getDoesFilePathExist(it) },
        shaOf = { p -> AzuHash.sha256({ activity.getFileInputStreamSync(p) }) },
    )

    /** 送系統確認之前的最後一眼：兩邊的大小、修改時間都還是抄的時候的樣子（見 [AzuSourceDelete.looksSame]） */
    private fun looksSame(c: AzuSourceDelete.Copied): Boolean = AzuSourceDelete.looksSame(
        c,
        stat = { p -> File(p).let { f -> if (f.exists()) f.length() to f.lastModified() else null } },
        exists = { activity.getDoesFilePathExist(it) },
    )

    /** 這一張沒做成（原檔沒動）：記下來，最後合成一句提示 */
    private fun failed(reason: String, e: Exception?) {
        transferFailed = true
        mFailedCount++
        if (mFirstFailure == null) mFirstFailure = reason
        Log.w(TAG, "skipped: $reason", e)
    }

    private fun updateLastModifiedValues(source: FileDirItem, destination: FileDirItem) {
        copyOldLastModified(source.path, destination.path)
        val lastModified = File(source.path).lastModified()
        if (lastModified != 0L) {
            val file = File(destination.path)
            val restored = file.setLastModified(lastModified)
            if (!copyOnly && !restored && file.lastModified() != lastModified) {
                throw Failure(R.string.azu_move_date_not_kept)
            }
        }
    }

    /**
     * 搬移時刪原檔（azu27 第五輪 Codex 第 11 項，Claude 第 2 項）：每一條路都要等到結果，才結算哪些算搬走（見 [AzuSourceDelete]）。
     * 原本交給 deleteFileBg 不等結果：Android 11 以上沒有所有檔案存取權時一張跳一個授權框，還沒按就結算、原檔還在就當複製，
     * 之後按允許原檔才刪掉，收藏、標籤留在不存在的原檔上，提示也說錯。
     */
    private fun deleteSourceFile(source: FileDirItem, copied: AzuSourceDelete.Copied) {
        val path = source.path
        // azu27 第六輪（原則 3；Codex 第 5 項）：刪之前的最後一刻再核對一次（原檔沒被換掉、目的檔還在、內容一樣），
        // 不符就不刪（兩份都留，結算時當複製）。要問系統的那些在送出確認框之前還會再核對一次（見 deleteProtectedFiles）
        // azu27 第七輪（原則 3、7）：核對交給 AzuSourceDelete.first（verify），放在第一個真的會刪的動作前面；
        // 要等授權的（WAIT）帶著核對交出去，授權回來之後、真的刪之前才核對
        val rPlus = isRPlus()
        val plain = !activity.isPathOnOTG(path) && !activity.isRestrictedSAFOnlyRoot(path)
        val folderAccess = rPlus && plain && activity.isAccessibleWithSAFSdk30(path) && activity.hasProperStoredFirstParentUri(path)
        val way = AzuSourceDelete.first(
            path, rPlus, plain,
            deleteNow = { p ->
                try {
                    File(p).delete()
                } catch (e: Exception) {
                    false
                }
            },
            // 已經給過這個資料夾的權限：用它刪（同步、不跳框）
            folderDelete = if (!folderAccess) null else { _ ->
                var deleted = false
                activity.deleteDocumentWithSAFSdk30(source, false) { deleted = it }
                deleted
            },
            exists = { activity.getDoesFilePathExist(it) },
            verify = { stillSame(copied) },
        )
        when (way) {
            AzuSourceDelete.Way.DELETED -> activity.deleteFromMediaStore(path)
            AzuSourceDelete.Way.KEEP -> Log.w(TAG, "source or copy changed before delete, keeping both")
            // 等全部抄完一次問系統（一個確認框），按了才結算（見 deleteProtectedFiles）
            AzuSourceDelete.Way.ASK_SYSTEM -> mFileDirItemsToDelete.add(source to copied)
            AzuSourceDelete.Way.WAIT -> {
                // azu27 第七輪（原則 3；Codex 第 3 項）：帶著核對一起交出去——授權框回來之後（可能過了很久）、真的刪之前會再核對一次
                // （原本沒帶：等授權的期間原檔被改過、目的檔被刪掉，回來照刪）。等太久就把這次刪除作廢：
                // 之後才按下去的授權不會再刪（原本只是不等了，授權和刪除照樣繼續，工作都回報完了原檔才被刪掉）
                val watch = AzuDeleteWatch(check = { stillSame(copied) }, directTried = true)
                val reported = AzuSourceDelete.waitFor(watch, DELETE_WAIT_SECONDS * 1000L, DELETE_CLOSE_WAIT_MS) { done ->
                    activity.deleteFileBg(source, isDeletingMultipleFiles = false, watch = watch) { done() }
                }
                if (!reported) Log.w(TAG, "source delete did not report back in time, cancelled")
                // azu27 審查（Codex 第 12 項）：原檔真的刪掉了才清媒體庫紀錄（刪失敗的原檔要留在相簿裡）
                if (!activity.getDoesFilePathExist(path)) activity.deleteFromMediaStore(path)
            }
        }
    }

    // if we delete multiple files from Downloads folder on Android 11 or 12 without being a Media Management app, show the confirmation dialog just once
    // azu27 審查（Codex 第 12、18 項）：網址在背景查（原本在主執行緒）；等系統確認的結果才往下走（[done]），
    // 只清真的刪掉的媒體庫紀錄。按取消、跳不出確認框也會往下走
    // azu27 第五輪（Codex 第 11 項）：Android 11 以上直接刪不掉的原檔都排到這裡一次問（原本只有 Download、Android 資料夾）。
    // 只送媒體庫裡路徑對得上的網址（原本找不到時改用沒填的編號）；一個都沒有、畫面關掉了就不問，照樣往下結算（原檔留著、當複製處理）
    // azu27 第六輪（原則 1、2、3；Codex 第 1、5 項）：排進系統確認的佇列（同一時間只有一個確認框）；輪到它、送出之前的最後一刻
    // 在背景逐張再核對（原檔沒被換掉、目的檔還在、內容逐位元組一樣），網址照現在的路徑查，對不上的不送（兩份都留）。
    // 結果不管是允許、取消、還是收不到（畫面被關掉），都照原檔現在還在不在結算：還在的當複製，目的檔是完整的一份，不會少
    private fun deleteProtectedFiles(done: () -> Unit) {
        if (mFileDirItemsToDelete.isEmpty() || activity.isFinishing || activity.isDestroyed) {
            done()
            return
        }
        val items = ArrayList(mFileDirItemsToDelete)
        activity.azuDeleteSDK30Uris(emptyList(), beforeSend = {
            // azu27 第七輪（原則 3；Codex 第 4 項）：輪到（或畫面不在前面、讓位後重新輪到）才做，每一次都從頭來，不拿上一次的結果送。
            // 只認媒體庫裡路徑完全一樣、只有一筆的（原本查不到會改用不分大小寫比對，還可能一次加進好幾筆）；
            // 逐張核對；整批核對完、送出前每一張再很快看一眼大小和修改時間（一批很多大檔時，第一張核對完到這裡可能隔了好幾分鐘）
            AzuDeletePlan.plan(
                items,
                pathOf = { it.first.path },
                ids = { paths -> queryExactMediaStoreIds(activity, paths) },
                verify = {
                    AzuSystemAsk.beat()
                    stillSame(it.second)
                },
                glance = { looksSame(it.second) },
            ).map { (item, id) -> ContentUris.withAppendedId(activity.getFileUri(item.first.path), id) }
        }) { _ ->
            ensureBackgroundThread {
                items.forEach {
                    if (!activity.getDoesFilePathExist(it.first.path)) activity.deleteFromMediaStore(it.first.path)
                }
                activity.runOnUiThread { done() }
            }
        }
    }

    companion object {
        private const val TAG = "CopyMoveTask"

        /** 等 deleteFileBg 回報最多幾秒（這些位置開始搬之前已經問過權限，通常馬上就有結果） */
        private const val DELETE_WAIT_SECONDS = 60L

        /** 等太久、把這次刪除作廢的時候：正好在刪的那一下最多再等多久（刪除本身很快；等不到也不會再有新的刪除） */
        private const val DELETE_CLOSE_WAIT_MS = 30_000L

        /** azu27 審查（Codex 第 12 項）：搬移結果裡原檔還在的來源（複製不算）；[exists] 在背景執行 */
        fun keptSourcesOf(copyOnly: Boolean, results: List<kotlin.Pair<String, String>>, exists: (String) -> Boolean): Set<String> =
            if (copyOnly) emptySet() else results.map { it.first }.filter(exists).toSet()
    }

    /** azu27 第五輪（Claude 第 11 項）：這一張沒做成的原因（字串資源，最後合成一句提示） */
    private class Failure(val reason: Int) : IOException()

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
