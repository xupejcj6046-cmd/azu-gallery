package org.fossify.gallery.extensions

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Bitmap.CompressFormat
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Point
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.Files
import android.provider.MediaStore.Images
import android.provider.Settings
import android.util.DisplayMetrics
import androidx.appcompat.app.AppCompatActivity
import androidx.exifinterface.media.ExifInterface
import org.fossify.gallery.azu.AzuKeepDates
import org.fossify.gallery.azu.AzuMediaDates
import org.fossify.gallery.azu.AzuDateTakenKeep
import org.fossify.gallery.azu.AzuOriginals
import org.fossify.gallery.azu.AzuPhotoOp
import org.fossify.gallery.azu.AzuSafeWrite
import org.fossify.gallery.azu.AzuWriteAsk
import org.fossify.gallery.azu.azuDirectTarget
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.RequestOptions
import com.squareup.picasso.Picasso
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.dialogs.SecurityDialog
import org.fossify.commons.extensions.*
import org.fossify.commons.extensions.getCurrentFormattedDateTime
import org.fossify.commons.extensions.internalStoragePath
import org.fossify.commons.helpers.*
import org.fossify.commons.models.FAQItem
import org.fossify.commons.models.FileDirItem
import org.fossify.gallery.BuildConfig
import org.fossify.gallery.R
import org.fossify.gallery.activities.MediaActivity
import org.fossify.gallery.activities.SettingsActivity
import org.fossify.gallery.activities.SimpleActivity
import org.fossify.gallery.activities.VideoPlayerActivity
import org.fossify.gallery.dialogs.AllFilesPermissionDialog
import org.fossify.gallery.dialogs.PickDirectoryDialog
import org.fossify.gallery.dialogs.ResizeMultipleImagesDialog
import org.fossify.gallery.dialogs.ResizeWithPathDialog
import org.fossify.gallery.helpers.DIRECTORY
import org.fossify.gallery.helpers.RECYCLE_BIN
import org.fossify.gallery.helpers.TEMP_FOLDER_NAME
import org.fossify.gallery.models.DateTaken
import java.io.*
import androidx.core.net.toUri

fun Activity.sharePath(path: String) {
    sharePathIntent(path, BuildConfig.APPLICATION_ID)
}

fun Activity.sharePaths(paths: ArrayList<String>) {
    sharePathsIntent(paths, BuildConfig.APPLICATION_ID)
}

fun Activity.shareMediumPath(path: String) {
    // Azu 相簿：分享照片時去掉位置資訊（設定可以關）
    org.fossify.gallery.azu.AzuShareClean.prepare(this, arrayListOf(path)) { sharePath(it.first()) }
}

fun Activity.shareMediaPaths(paths: ArrayList<String>) {
    org.fossify.gallery.azu.AzuShareClean.prepare(this, paths) { sharePaths(it) } // Azu 相簿
}

fun Activity.setAs(path: String) {
    setAsIntent(path, BuildConfig.APPLICATION_ID)
}

fun Activity.openPath(path: String, forceChooser: Boolean, extras: HashMap<String, Boolean> = HashMap()) {
    openPathIntent(path, forceChooser, BuildConfig.APPLICATION_ID, extras = extras)
}

fun Activity.launchGesturePlayer(path: String, extras: HashMap<String, Boolean> = HashMap()) {
    ensureBackgroundThread {
        val newUri = getFinalUriFromPath(path, BuildConfig.APPLICATION_ID)
        if (newUri == null) {
            toast(org.fossify.commons.R.string.unknown_error_occurred)
            return@ensureBackgroundThread
        }

        val mimeType = getUriMimeType(path, newUri)
        runOnUiThread {
            Intent(applicationContext, VideoPlayerActivity::class.java).apply {
                setDataAndType(newUri, mimeType)
                for ((key, value) in extras) putExtra(key, value)
                startActivity(this)
            }
        }
    }
}

fun Activity.openEditor(path: String, forceChooser: Boolean = false) {
    val newPath = path.removePrefix("file://")
    // Azu 相簿：「編輯」直接開阿梓相簿自己的編輯器，不跳系統的「打開方式」（forceChooser＝用其他 App 編輯，照舊跳）
    openEditorIntent(newPath, forceChooser, BuildConfig.APPLICATION_ID, azuPreferOwnEditor = true)
}

fun Activity.launchCamera() {
    val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
    launchActivityIntent(intent)
}

fun SimpleActivity.launchSettings() {
    hideKeyboard()
    startActivity(Intent(applicationContext, SettingsActivity::class.java))
}

fun SimpleActivity.launchAbout() {
    val licenses = LICENSE_GLIDE or LICENSE_CROPPER or LICENSE_RTL or LICENSE_SUBSAMPLING or LICENSE_PATTERN or LICENSE_REPRINT or LICENSE_GIF_DRAWABLE or
        LICENSE_PICASSO or LICENSE_EXOPLAYER or LICENSE_SANSELAN or LICENSE_FILTERS or LICENSE_GESTURE_VIEWS or LICENSE_APNG

    val faqItems = arrayListOf(
        FAQItem(R.string.faq_3_title, R.string.faq_3_text),
        FAQItem(R.string.faq_12_title, R.string.faq_12_text),
        FAQItem(R.string.faq_7_title, R.string.faq_7_text),
        FAQItem(R.string.faq_14_title, R.string.faq_14_text),
        FAQItem(R.string.faq_1_title, R.string.faq_1_text),
        FAQItem(org.fossify.commons.R.string.faq_5_title_commons, org.fossify.commons.R.string.faq_5_text_commons),
        FAQItem(R.string.faq_5_title, R.string.faq_5_text),
        FAQItem(R.string.faq_4_title, R.string.faq_4_text),
        FAQItem(R.string.faq_6_title, R.string.faq_6_text),
        FAQItem(R.string.faq_8_title, R.string.faq_8_text),
        FAQItem(R.string.faq_10_title, R.string.faq_10_text),
        FAQItem(R.string.faq_11_title, R.string.faq_11_text),
        FAQItem(R.string.faq_13_title, R.string.faq_13_text),
        FAQItem(R.string.faq_15_title, R.string.faq_15_text),
        FAQItem(R.string.faq_2_title, R.string.faq_2_text),
        FAQItem(R.string.faq_18_title, R.string.faq_18_text),
        FAQItem(org.fossify.commons.R.string.faq_9_title_commons, org.fossify.commons.R.string.faq_9_text_commons),
    )

    if (resources.getBoolean(org.fossify.commons.R.bool.is_google_play_build)) {
        faqItems.add(FAQItem(org.fossify.commons.R.string.faq_2_title_commons, org.fossify.commons.R.string.faq_2_text_commons))
        faqItems.add(FAQItem(org.fossify.commons.R.string.faq_6_title_commons, org.fossify.commons.R.string.faq_6_text_commons))
        faqItems.add(FAQItem(org.fossify.commons.R.string.faq_7_title_commons, org.fossify.commons.R.string.faq_7_text_commons))
        faqItems.add(FAQItem(org.fossify.commons.R.string.faq_10_title_commons, org.fossify.commons.R.string.faq_10_text_commons))
    }

    if (isRPlus() && !isExternalStorageManager()) {
        faqItems.add(0, FAQItem(R.string.faq_16_title, "${getString(R.string.faq_16_text)} ${getString(R.string.faq_16_text_extra)}"))
        faqItems.add(1, FAQItem(R.string.faq_17_title, R.string.faq_17_text))
        faqItems.removeIf { it.text == R.string.faq_7_text }
        faqItems.removeIf { it.text == R.string.faq_14_text }
        faqItems.removeIf { it.text == R.string.faq_8_text }
    }

    startAboutActivity(R.string.app_name, licenses, BuildConfig.VERSION_NAME, faqItems, true)
}

fun BaseSimpleActivity.handleMediaManagementPrompt(callback: () -> Unit) {
    if (canManageMedia() || isExternalStorageManager()) {
        callback()
    } else if (isRPlus() && resources.getBoolean(R.bool.require_all_files_access) && !config.avoidShowingAllFilesPrompt) {
        if (Environment.isExternalStorageManager()) {
            callback()
        } else {
            var messagePrompt = getString(org.fossify.commons.R.string.access_storage_prompt)
            messagePrompt += if (isSPlus()) {
                "\n\n${getString(R.string.media_management_alternative)}"
            } else {
                "\n\n${getString(R.string.alternative_media_access)}"
            }

            AllFilesPermissionDialog(this, messagePrompt, callback = { success ->
                if (success) {
                    launchGrantAllFilesIntent()
                }
            }, neutralPressed = {
                config.avoidShowingAllFilesPrompt = true // Azu 相簿：選了「只給媒體」就記住，不要每次都問
                if (isSPlus()) {
                    launchMediaManagementIntent(callback)
                }
            })
        }
    } else {
        callback()
    }
}

fun BaseSimpleActivity.launchGrantAllFilesIntent() {
    try {
        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
        intent.addCategory("android.intent.category.DEFAULT")
        intent.data = "package:$packageName".toUri()
        startActivity(intent)
    } catch (e: Exception) {
        val intent = Intent()
        intent.action = Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION
        try {
            startActivity(intent)
        } catch (e: Exception) {
            showErrorToast(e)
        }
    }
}

fun AppCompatActivity.showSystemUI() {
    window.showBars()
}

fun AppCompatActivity.hideSystemUI() {
    window.hideBars(transient = false)
}

fun BaseSimpleActivity.addNoMedia(path: String, callback: () -> Unit) {
    val file = File(path, NOMEDIA)
    if (getDoesFilePathExist(file.absolutePath)) {
        callback()
        return
    }

    if (needsStupidWritePermissions(path)) {
        handleSAFDialog(file.absolutePath) {
            if (!it) {
                return@handleSAFDialog
            }

            val fileDocument = getDocumentFile(path)
            if (fileDocument?.exists() == true && fileDocument.isDirectory) {
                fileDocument.createFile("", NOMEDIA)
                addNoMediaIntoMediaStore(file.absolutePath)
                callback()
            } else {
                toast(org.fossify.commons.R.string.unknown_error_occurred)
                callback()
            }
        }
    } else {
        try {
            if (file.createNewFile()) {
                ensureBackgroundThread {
                    addNoMediaIntoMediaStore(file.absolutePath)
                }
            } else {
                toast(org.fossify.commons.R.string.unknown_error_occurred)
            }
        } catch (e: Exception) {
            showErrorToast(e)
        }
        callback()
    }
}

fun BaseSimpleActivity.addNoMediaIntoMediaStore(path: String) {
    try {
        val content = ContentValues().apply {
            put(Files.FileColumns.TITLE, NOMEDIA)
            put(Files.FileColumns.DATA, path)
            put(Files.FileColumns.MEDIA_TYPE, Files.FileColumns.MEDIA_TYPE_NONE)
        }
        contentResolver.insert(Files.getContentUri("external"), content)
    } catch (e: Exception) {
        showErrorToast(e)
    }
}

fun BaseSimpleActivity.removeNoMedia(path: String, callback: (() -> Unit)? = null) {
    val file = File(path, NOMEDIA)
    if (!getDoesFilePathExist(file.absolutePath)) {
        callback?.invoke()
        return
    }

    tryDeleteFileDirItem(file.toFileDirItem(applicationContext), false, false) {
        callback?.invoke()
        deleteFromMediaStore(file.absolutePath) { needsRescan ->
            if (needsRescan) {
                rescanAndDeletePath(path) {
                    rescanFolderMedia(path)
                }
            } else {
                rescanFolderMedia(path)
            }
        }
    }
}

fun BaseSimpleActivity.toggleFileVisibility(oldPath: String, hide: Boolean, callback: ((newPath: String) -> Unit)? = null) {
    val path = oldPath.getParentPath()
    var filename = oldPath.getFilenameFromPath()
    if ((hide && filename.startsWith('.')) || (!hide && !filename.startsWith('.'))) {
        callback?.invoke(oldPath)
        return
    }

    filename = if (hide) {
        ".${filename.trimStart('.')}"
    } else {
        filename.substring(1, filename.length)
    }

    val newPath = "$path/$filename"
    renameFile(oldPath, newPath, false) { success, useAndroid30Way ->
        // Azu 相簿：改名失敗時維持原路徑，不要讓資料庫指向不存在的檔案（照片會像是不見了）
        runOnUiThread {
            callback?.invoke(if (success) newPath else oldPath)
        }

        if (success) {
            ensureBackgroundThread {
                updateDBMediaPath(oldPath, newPath)
            }
        }
    }
}

/**
 * Azu 相簿（12/25，azu27 審查第 5 項）：用「來源 → 實際目的路徑」（保留兩者改過名的是新名字，跳過和失敗的不在裡面）
 * 搬拍攝日期、收藏、標籤、掃描（交給 [AzuDateTakenKeep.afterCopyMove]），不要再用「目的資料夾/原檔名」猜；
 * 來源 App 日期表紀錄動作前在背景讀好（azu27 審查 Claude 第 1 項，見 AzuDateTakenKeep.readAppDates）。
 * azu27 第五輪（Codex 第 19 項）：這些都在這裡做，畫面關掉了也照做；[afterData] 等這些都搬好才叫（重新整理資料夾的快取）；
 * [callback]（畫面的重新整理）只在畫面還在時叫，拿到真的搬走的（原檔沒刪掉的算複製，不在裡面）
 */
fun BaseSimpleActivity.tryCopyMoveFilesTo(
    fileDirItems: ArrayList<FileDirItem>, isCopyOperation: Boolean,
    afterData: ((destinationPath: String) -> Unit)? = null,
    callback: (destinationPath: String, results: List<Pair<String, String>>) -> Unit
) {
    if (fileDirItems.isEmpty()) {
        toast(org.fossify.commons.R.string.unknown_error_occurred)
        return
    }

    val source = fileDirItems[0].getParentPath()
    PickDirectoryDialog(this, source, true, false, true, false) {
        val destination = it
        handleSAFDialog(source) {
            if (it) {
                // 動作前先在背景把來源的 App 日期表紀錄讀進記憶體（搬的過程中別的重新整理可能先把來源那筆清掉）
                ensureBackgroundThread {
                    val sourceDates = AzuDateTakenKeep.readAppDates(applicationContext, fileDirItems.map { item -> item.path })
                    runOnUiThread {
                        copyMoveFilesTo(fileDirItems, source.trimEnd('/'), destination, isCopyOperation, true, config.shouldShowHidden) { dest, results, keptSources ->
                            // azu27 審查（Codex 第 12 項）：搬移時原檔最後沒刪掉的（系統刪除確認按取消等）只算複製：
                            // 收藏、標籤、日期留在原檔，目的檔抄一份日期；真的搬走的當搬移處理
                            val (moved, copied) = AzuDateTakenKeep.splitKept(results, keptSources)
                            if (copied.isNotEmpty()) AzuDateTakenKeep.afterCopyMove(applicationContext, copied, isCopy = true, sourceDates)
                            // azu27 第五輪（Codex 第 19 項）：真的搬走（或複製）的也在這裡搬日期表、收藏、標籤（用 applicationContext），
                            // 畫面關掉了也照做（原本由呼叫的地方在畫面的回呼裡做）；畫面的重新整理只在畫面還在時做
                            AzuDateTakenKeep.afterCopyMove(applicationContext, moved, isCopyOperation, sourceDates) { afterData?.invoke(dest) }
                            if (!isFinishing && !isDestroyed) callback(dest, moved)
                        }
                    }
                }
            }
        }
    }
}

fun BaseSimpleActivity.tryDeleteFileDirItem(
    fileDirItem: FileDirItem, allowDeleteFolder: Boolean = false, deleteFromDatabase: Boolean,
    callback: ((wasSuccess: Boolean) -> Unit)? = null
) {
    deleteFile(fileDirItem, allowDeleteFolder, isDeletingMultipleFiles = false) {
        if (deleteFromDatabase) {
            ensureBackgroundThread {
                // azu27 第六輪：檔案真的不在了才清資料庫紀錄（原本刪不掉也清，回收桶、最愛的紀錄跟檔案對不上）
                if (it || !getDoesFilePathExist(fileDirItem.path)) deleteDBPath(fileDirItem.path)
                runOnUiThread {
                    callback?.invoke(it)
                }
            }
        } else {
            callback?.invoke(it)
        }
    }
}

/**
 * azu27 第五輪（Codex 第 1、3、4、5 項，Claude 第 1 項）：丟進回收桶的整套流程，5 個入口（相簿、搜尋、主畫面資料夾、看圖、整理照片）共用。
 * 1. 逐張抄進回收桶（[movePathsInRecycleBin]）：只回報「這次真的抄好、驗證過」的那幾張；被擋下的（查不到拍攝時間、
 *    同名舊檔移不開、抄失敗）原檔不動。抄好的在回收桶裡標成「處理中」，清空、還原跳過它們。
 * 2. 刪原檔之前每張再核對一次（[AzuTrashBatch.stillSameBeforeDelete]）：原檔還是抄的那一份、回收桶那份還在。不對的不刪。
 * 3. 只刪核對過的原檔，刪完逐張結算（[AzuTrashBatch.after]）。
 * 4. 合成一句提示（丟了幾張、幾張留在原處、為什麼），不再跳「發生未知錯誤」。
 * [onDone] 在主執行緒叫：gone 原檔確定刪掉的（畫面拿掉、可以「復原」），kept 留在原處的（畫面要放回去）。
 *
 * azu27 第七輪（原則 1、3、7；Codex 第 1、21、22、23 項，Claude 建議 1、5）：
 * - 核對改比內容雜湊（抄的時候邊抄邊算、記在處理中紀錄裡），不再兩份整份讀出來逐位元組比。
 * - 要送系統刪除確認的：送出前先把「這個系統請求（編號）管哪幾張」寫到檔案（[AzuTrashJournal.openRequest]），寫不進去就不送。
 *   那個請求確定結束（有結果、或根本沒送出）才收掉；結果收不到的，請求檔留著，那幾張一直受保護，
 *   由 [AzuTrashReconcile] 等到有證據（晚到的結果、重新開機、確認系統畫面已經不在）才結算。
 * - 結算分清楚「原檔確定不在／確定還在／看不出來」；原檔不在還要回收桶那份的雜湊對得上才算丟進去了。
 */
fun BaseSimpleActivity.azuTrashPaths(paths: List<String>, onDone: (gone: List<String>, kept: List<String>) -> Unit) {
    ensureBackgroundThread {
        val app = applicationContext
        val OTGPath = config.OTGPath
        // azu27 第八輪（Codex 第 6 項、Claude 小 6）：紀錄資料夾先前讀不到的，丟之前再試一次（讀得進來了就照常做）
        org.fossify.gallery.azu.AzuTrashJournal.retry()
        // azu27 第七輪（Codex 第 21 項）：有讀不懂的處理中紀錄＝不知道回收桶裡哪一份還受保護：整個回收桶先暫停，原檔都不動
        if (org.fossify.gallery.azu.AzuTrashJournal.brokenCount() > 0) {
            // azu27 第八輪（Codex 第 28 項）：照實際原因講（三種暫停不是都「重新開機後會恢復」），用對話框
            org.fossify.gallery.azu.AzuNotice.postDialog(org.fossify.gallery.azu.AzuTrashWhy.pausedText(app))
            runOnUiThread { onDone(emptyList(), paths) }
            return@ensureBackgroundThread
        }
        // 抄好、記了「處理中」的都放進這份清單（抄到一半出錯也拿得到：漏掉的話那一張會一直卡在處理中，Codex 第 23 項）
        val copiedList = java.util.Collections.synchronizedList(ArrayList<org.fossify.gallery.azu.AzuTrashBatch.Copied>())
        var copyBroke = false
        val result = try {
            movePathsInRecycleBin(paths, copiedList)
        } catch (e: Exception) {
            showErrorToast(e)
            copyBroke = true
            org.fossify.gallery.azu.AzuTrashBatch.Result(ArrayList(copiedList), 0, 0, paths.size - copiedList.size)
        }
        val sourceStat: (String) -> org.fossify.gallery.azu.AzuTrashBatch.Stat? = { org.fossify.gallery.azu.AzuTrashWorld.statOf(app, it, OTGPath) }
        val trashStat: (String) -> org.fossify.gallery.azu.AzuTrashBatch.Stat? = { org.fossify.gallery.azu.AzuTrashWorld.statOf(app, it, "") }
        // 抄的那一步中途出錯：這一批一張原檔都不刪（抄好的那幾張照原檔還在結算＝撤回）
        val ready = if (copyBroke) emptyList() else org.fossify.gallery.azu.AzuTrashBatch.toDelete(result, sourceStat, trashStat)
        val readyBySource = ready.associateBy { it.source }
        val sourceSha: (org.fossify.gallery.azu.AzuTrashBatch.Copied) -> String? = { org.fossify.gallery.azu.AzuTrashWorld.sourceSha(app, it.source) }
        // azu27 第八輪（Claude 小 7）：回收桶那份剛抄好時整份讀回來驗過；之後大小、修改時間沒變就用驗過的雜湊，不再整份重讀
        val trashSha: (org.fossify.gallery.azu.AzuTrashBatch.Copied) -> String? = { org.fossify.gallery.azu.AzuTrashWorld.trashShaOf(it.op, it.trash) }
        val boot = org.fossify.gallery.azu.AzuTrashWorld.bootCount(app)
        val task = org.fossify.gallery.azu.AzuTaskWatch.ownTaskOf(this)
        // 確定結束了的系統請求（有結果、或根本沒送出）：結算前把它們的請求檔收掉
        val overIds = java.util.Collections.synchronizedSet(HashSet<Int>())
        // azu27 第六輪（原則 3；Codex 第 4 項）：刪每一張之前最後一刻再核對（直接刪的核對完馬上刪；要等系統確認的，輪到它、送出前一刻）。
        // azu27 第七輪：原檔還是抄的那一份（大小、修改時間）、回收桶那份還在而且還歸這一次管、兩份的內容雜湊都等於抄的時候記下的。不過就不刪
        val watch = org.fossify.commons.helpers.AzuDeleteWatch(
            check = check@{ path ->
                val c = readyBySource[path] ?: return@check false
                org.fossify.gallery.azu.AzuTrashBatch.stillSameBeforeDelete(c, sourceStat, trashStat, sourceSha, trashSha)
            },
            beforeRequest = { requestId, sending ->
                val ops = sending.mapNotNull { readyBySource[it]?.op }
                val recorded = org.fossify.gallery.azu.AzuTrashLock.withLock {
                    if (org.fossify.gallery.azu.AzuTrashJournal.openRequest(requestId, boot, task, ops)) {
                        org.fossify.gallery.azu.AzuTrashJournal.requestOps(requestId).toHashSet()
                    } else {
                        HashSet()
                    }
                }
                sending.filter { readyBySource[it]?.op in recorded }
            },
            afterRequest = { requestId, over -> if (over) overIds.add(requestId) },
            // azu27 第七輪（原則 3；Codex 第 4 項）：整批核對完、送系統確認之前的最後一眼（不讀內容）：
            // 原檔還是抄的那一份（大小、修改時間）、回收桶那份還在、一樣大、還歸這一次管
            glance = glance@{ path ->
                val c = readyBySource[path] ?: return@glance false
                org.fossify.gallery.azu.AzuTrashBatch.readyToDelete(c, sourceStat(c.source), trashStat(c.trash)) &&
                    org.fossify.gallery.azu.AzuTrashLock.owns(c.op, c.trash)
            },
        )
        // 刪除的回呼只結算一次（萬一被叫兩次，第二次不重算、不重複提示）
        val once = java.util.concurrent.atomic.AtomicBoolean(false)
        val settle: (Boolean) -> Unit = { _ ->
            if (once.compareAndSet(false, true)) ensureBackgroundThread {
                var gone: List<String> = emptyList()
                var outcomes: List<org.fossify.gallery.azu.AzuTrashBatch.After> = emptyList()
                try {
                    synchronized(overIds) { ArrayList(overIds) }.forEach { org.fossify.gallery.azu.AzuTrashJournal.closeRequest(it) }
                    // azu27 第六輪（原則 2）：系統刪除確認結果收不到的，原檔還在也不撤回（兩份都留、繼續受保護）。
                    // azu27 第七輪（原則 1）：原檔現在看起來不在也一樣——它的請求可能還沒結束，等有證據才結算
                    val settled = org.fossify.gallery.azu.AzuTrashBatch.settleAfterDelete(
                        result.copied,
                        unknown = HashSet(watch.unknown),
                        inLock = { org.fossify.gallery.azu.AzuTrashLock.withLock(it) },
                        source = { c -> org.fossify.gallery.azu.AzuTrashWorld.presence(app, c.source, OTGPath) },
                        sourceStat = sourceStat,
                        trashExists = { File(it).exists() },
                        sourceSha = sourceSha,
                        trashSha = trashSha,
                        undo = { c -> azuUndoTrash(c) },
                        // 系統確認回了「允許」的、這個 App 自己刪成功的：看不出原檔在不在的時候（只允許存取部分相片…）照「不在了」算
                        deleted = HashSet(watch.allowed).apply { addAll(watch.deleted) },
                    )
                    gone = settled.first
                    outcomes = settled.second
                } catch (e: Exception) {
                    // 結算自己出錯：沒結算到的那幾張紀錄都還在（繼續受保護），交給下面的 AzuTrashReconcile
                    e.printStackTrace()
                } finally {
                    // 這一批的流程到這裡結束：還留著紀錄的（結果不明、對不上、結算出錯）交給 AzuTrashReconcile
                    org.fossify.gallery.azu.AzuTrashLock.flowEnded(result.copied.map { it.op })
                }
                // azu27 審查（Claude 第 2 項）：原檔確定刪掉了才清 App 日期表那筆（按取消、刪不掉的不清）
                azuForgetAppDatesOfGone(gone)
                val summary = org.fossify.gallery.azu.AzuTrashBatch.summary(result, outcomes)
                val goneSet = gone.toHashSet()
                val kept = paths.filter { it !in goneSet }
                runOnUiThread {
                    if (summary.kept > 0) toast(azuTrashKeptMessage(summary), android.widget.Toast.LENGTH_LONG)
                    if (summary.damaged > 0) toast(getString(R.string.azu_bin_copy_damaged, summary.damaged), android.widget.Toast.LENGTH_LONG)
                    onDone(gone, kept)
                }
                org.fossify.gallery.azu.AzuTrashReconcile.kick(app)
            }
        }
        if (ready.isEmpty()) {
            settle(false)
        } else {
            try {
                deleteFiles(ready.map { FileDirItem(it.source, it.source.getFilenameFromPath()) }, false, watch, settle)
            } catch (e: Exception) {
                showErrorToast(e)
                settle(false)
            }
        }
    }
}

/** 丟回收桶沒丟成的那一句提示（原因分開講，數字都對得上） */
private fun android.content.Context.azuTrashKeptMessage(s: org.fossify.gallery.azu.AzuTrashBatch.Summary): String {
    val reasons = ArrayList<String>()
    if (s.unknownTaken > 0) reasons.add(getString(R.string.azu_bin_reason_taken, s.unknownTaken))
    if (s.keepFailed > 0) reasons.add(getString(R.string.azu_bin_reason_old, s.keepFailed))
    if (s.busy > 0) reasons.add(getString(R.string.azu_bin_reason_busy, s.busy))
    if (s.failed > 0) reasons.add(getString(R.string.azu_bin_reason_copy, s.failed))
    if (s.undone > 0) reasons.add(getString(R.string.azu_bin_reason_kept, s.undone))
    // azu27 第六輪（Codex 第 16 項、Claude 小問題 5）：兩份都留著的另外講（原本也算成「原檔沒刪掉」，使用者會以為回收桶裡沒有）
    if (s.bothKept > 0) reasons.add(getString(R.string.azu_bin_reason_both, s.bothKept))
    if (s.unsure > 0) reasons.add(getString(R.string.azu_bin_reason_unsure, s.unsure))
    return getString(R.string.azu_bin_partial, s.kept, reasons.joinToString("、"))
}

/**
 * 撤回一張（原檔還在、回收桶那份是多出來的一模一樣的副本或已經不見了；在回收桶的鎖裡呼叫）：
 * 回收桶那份刪掉（空掉的資料夾一起拿掉）、資料庫紀錄改回原處、這次記的拍攝時間清掉（只清自己這一次的）。
 * 回收桶那份刪不掉就不動紀錄（照樣是回收桶裡一張正常的照片，不會少）。
 */
private fun BaseSimpleActivity.azuUndoTrash(c: org.fossify.gallery.azu.AzuTrashBatch.Copied) {
    val trash = File(c.trash)
    // azu27 第六輪（Codex 第 16 項）：回收桶那份刪不掉＝兩份都留著（紀錄不動，那份照樣是回收桶裡一張正常的照片）；
    // 丟例外讓結算算成「兩份都留」，提示才不會說成「只剩原處那張」
    if (trash.exists()) {
        // azu27 第八輪（Codex 第 26 項）：刪回收桶那份之前的最後一眼——原檔現在還是抄的那一份（大小、修改時間都沒變）才刪；
        // 大小拿抄的時候記下的去比（原本拿回收桶那份現在的大小，等於只比了「兩份現在一樣大」）
        val sourceNow = org.fossify.gallery.azu.AzuTrashWorld.statOf(applicationContext, c.source, config.OTGPath)
        if (!org.fossify.gallery.azu.AzuTrashBatch.mayDropCopy(c, sourceNow) ||
            !org.fossify.gallery.azu.AzuRestore.removeTrashCopy(trash, File(recycleBinPath), c.size, File(c.source))
        ) {
            throw java.io.IOException("回收桶那份刪不掉")
        }
    }
    try {
        mediaDB.updateDeleted(c.source, 0, "$RECYCLE_BIN${c.source}")
    } catch (ignored: Exception) {
    }
    org.fossify.gallery.azu.AzuTrashTaken.removeIf(this, c.trash, c.op)
}

/**
 * 丟進回收桶的「抄」那一步（背景執行緒；azu27 第五輪改成只抄、不刪原檔，原檔由 [azuTrashPaths] 核對後才刪）。
 * 只回報這次真的抄好、驗證過的（[org.fossify.gallery.azu.AzuTrashBatch.Result]）；一張出錯不會中斷整批（原本出錯就整批停、整批算失敗）。
 *
 * azu27 第七輪（原則 1、5、7；Codex 第 13、23 項，Claude 建議 5）：每一張怎麼抄、怎麼驗、出錯怎麼撤回，
 * 都在 [org.fossify.gallery.azu.AzuTrashCopy.one]（一般路徑和 USB 同一套；行為測試見 AzuTrashCopyTest）。這裡只管：
 * 查拍攝時間、先把回收桶那個位置空出來、把外面的動作（媒體庫、資料庫、處理中紀錄）接上去、照原因計數。
 * [copiedList] 由呼叫的地方給：這裡中途丟例外，已經記了處理中的那幾張也不會漏掉。
 */
private fun BaseSimpleActivity.movePathsInRecycleBin(
    paths: List<String>,
    copiedList: MutableList<org.fossify.gallery.azu.AzuTrashBatch.Copied>,
): org.fossify.gallery.azu.AzuTrashBatch.Result {
    val OTGPath = config.OTGPath
    // Azu 相簿（12/25）：先記下拍攝時間（丟進去之後原檔那筆會被刪），還原時放回同一個值，見 AzuTrashTaken。
    // 媒體庫原本是 NULL 也記（還原後維持 NULL）；App 日期表的值一起記。
    // azu27 審查（Claude 第 2 項）：App 日期表原路徑那筆不在這裡刪（原檔還沒刪，系統刪除確認按取消的話照片還在、日期卻沒了）；
    // 原檔確定刪掉了才清（見 azuForgetAppDatesOfGone）
    // azu27 第八輪（Codex 第 30 項）：整批查之前先記每一張的大小、修改時間；輪到某一張時它已經不是那個版本
    // （別的 App 在這段時間換過），就只重查那一張（見 AzuTrashTaken.Batch）
    val seenBefore = paths.associateWith { org.fossify.gallery.azu.AzuTrashWorld.statOf(applicationContext, it, OTGPath) }
    val takenBefore = org.fossify.gallery.azu.AzuTrashTaken.Batch(org.fossify.commons.helpers.AzuTakenKeep.queryRows(applicationContext, paths), seenBefore)
    var keepFailed = 0
    var busy = 0
    var unknownTaken = 0
    var failed = 0
    fun room(trashFile: File): Boolean = when (azuKeepOlderRecycleBinCopy(trashFile)) {
        org.fossify.gallery.azu.AzuTrashLock.Room.Blocked -> {
            keepFailed++
            false
        }

        org.fossify.gallery.azu.AzuTrashLock.Room.Busy -> {
            busy++
            false
        }

        else -> true
    }
    var firstError: Exception? = null
    // 這一批每一張記下的拍攝時間（操作編號 → 值）：補建資料庫紀錄時要用
    val savedByOp = HashMap<String, org.fossify.gallery.azu.AzuTrashTaken.Saved>()
    val io = org.fossify.gallery.azu.AzuTrashCopy.Io(
        stat = { org.fossify.gallery.azu.AzuTrashWorld.statOf(applicationContext, it, OTGPath) },
        open = { getFileInputStreamSync(it) },
        putTaken = { source, trash, op ->
            // azu27 第七輪（Codex 第 13 項）：媒體庫原本是 0、沒有這一筆也照實記（還原時要放回什麼見 AzuTrashTaken.toPutBack）；
            // 查詢失敗不記。確實寫進去了才往下（寫不進去＝這一張不丟）
            val s = org.fossify.gallery.azu.AzuTrashTaken.Saved(
                org.fossify.gallery.azu.AzuTrashTaken.storeToSave(takenBefore.taken(source)),
                try {
                    dateTakensDB.getDateTakenOf(source)?.taken
                } catch (e: Exception) {
                    null
                },
                op
            )
            savedByOp[op] = s
            // azu27 第八輪（Codex 第 30 項）：抄好的這一份還是查拍攝時間時的那個版本才記；不是就不丟這一張（原檔不動）
            takenBefore.about(source, org.fossify.gallery.azu.AzuTrashWorld.statOf(applicationContext, source, OTGPath)) &&
                org.fossify.gallery.azu.AzuTrashTaken.put(this, trash.path, s)
        },
        removeTaken = { trash, op -> org.fossify.gallery.azu.AzuTrashTaken.removeIf(this, trash.path, op) },
        // azu27 第六輪（原則 2）：抄好、驗證好就記一筆「處理中」到檔案（AzuTrashJournal），記不進去就不動原檔
        journal = { c ->
            val recorded = org.fossify.gallery.azu.AzuTrashLock.markPending(
                org.fossify.gallery.azu.AzuTrashJournal.Entry(
                    c.op, c.source, c.trash, c.size, c.modified, org.fossify.gallery.azu.AzuTrashJournal.State.WAITING,
                    org.fossify.gallery.azu.AzuSafeWrite.processToken, System.currentTimeMillis(), c.sha
                )
            )
            // azu27 第八輪（Claude 小 7）：這一份剛整份讀回來驗過（AzuTrashCopy.one）：記下它現在的大小、修改時間，
            // 之後沒變就不用再整份重讀
            if (recorded) org.fossify.gallery.azu.AzuTrashWorld.verified.note(c.op, c.trash, c.sha)
            recorded
        },
        unjournal = { op -> org.fossify.gallery.azu.AzuTrashLock.clearPending(op) },
        moveRow = { source, trash, op ->
            val deletedTs = System.currentTimeMillis()
            mediaDB.updateDeleted("$RECYCLE_BIN$source", deletedTs, source)
            // 修改時間設好之後再補建（補建的紀錄從檔案讀修改時間、大小）
            azuEnsureTrashRow(trash, source, deletedTs, savedByOp[op])
        },
        restoreRow = { source -> mediaDB.updateDeleted(source, 0, "$RECYCLE_BIN$source") },
    )

    for (source in paths) {
        // azu27 審查（Codex 第 7 項）：Android 8～10 重試過還是查不到原本的拍攝時間，還原時就放不回去：這一張不丟（原檔不動）
        if (org.fossify.commons.helpers.AzuTakenKeep.mustStop(takenBefore.taken(source))) {
            unknownTaken++
            continue
        }
        val op = org.fossify.gallery.azu.AzuTrashBatch.newOp()
        val trashFile = File("$recycleBinPath/$source")
        // azu27 審查（Codex 第 9、10 項，Claude 第 5 項）：每一張在回收桶的鎖裡做完，跟自動清理、補建、還原錯開
        val error: Exception? = org.fossify.gallery.azu.AzuTrashLock.withLock {
            // azu27 第八輪（Codex 第 30 項）：這一張已經不是整批查拍攝時間時的那個檔（大小或修改時間變了）：只重查這一張；
            // 重查還是查不到原本的拍攝時間的（Android 8～10）一樣不丟
            val requeried = takenBefore.refresh(source, org.fossify.gallery.azu.AzuTrashWorld.statOf(applicationContext, source, OTGPath)) { p ->
                org.fossify.commons.helpers.AzuTakenKeep.queryRows(applicationContext, listOf(p)).original(p)
            }
            if (requeried && org.fossify.commons.helpers.AzuTakenKeep.mustStop(takenBefore.taken(source))) {
                unknownTaken++
                return@withLock null
            }
            // 回收桶裡同一路徑的舊檔移不開、上一份還在處理中，就不放這一張（不准蓋掉、移走舊檔）
            if (!room(trashFile)) return@withLock null
            when (val one = org.fossify.gallery.azu.AzuTrashCopy.one(source, trashFile, op, io)) {
                is org.fossify.gallery.azu.AzuTrashCopy.One.Done -> {
                    copiedList.add(one.copied)
                    null
                }

                // 自己擋下的（原檔中途被改、紀錄寫不進去）算在「抄不進回收桶」裡就好
                is org.fossify.gallery.azu.AzuTrashCopy.One.Stopped -> {
                    failed++
                    android.util.Log.w("AzuTrash", "沒丟進回收桶：${one.why}")
                    null
                }

                // 其他的（空間不夠、讀寫錯誤）另外回報第一個
                is org.fossify.gallery.azu.AzuTrashCopy.One.Broke -> {
                    failed++
                    one.error
                }
            }
        }
        savedByOp.remove(op)
        if (error != null && firstError == null) firstError = error
    }
    firstError?.let { showErrorToast(it) }
    return org.fossify.gallery.azu.AzuTrashBatch.Result(ArrayList(copiedList), unknownTaken, keepFailed, failed, busy)
}

/**
 * azu27 審查（Claude 第 2 項）：丟進回收桶的照片，原檔確定刪掉了才清 App 日期表原路徑那筆
 * （值丟進去時已經記在 AzuTrashTaken，還原時放回）。系統刪除確認框按取消、刪除失敗的（原檔還在）不清。背景執行緒呼叫。
 */
fun android.content.Context.azuForgetAppDatesOfGone(paths: Collection<String>) {
    val bin = recycleBinPath
    paths.forEach { p ->
        if (org.fossify.gallery.azu.AzuTrashLock.shouldForgetAppDate(p, bin)) {
            try {
                dateTakensDB.deletePath(p)
            } catch (ignored: Exception) {
            }
        }
    }
}

/** Azu 相簿（12/25）：丟進回收桶後資料庫沒有那一筆（資料夾沒在相簿打開過）就補建，回收桶畫面才看得到 */
private fun BaseSimpleActivity.azuEnsureTrashRow(trashFile: File, source: String, deletedTs: Long, saved: org.fossify.gallery.azu.AzuTrashTaken.Saved?) {
    val taken = (saved?.store as? org.fossify.commons.helpers.AzuTakenKeep.Taken.Value)?.millis ?: saved?.app
    org.fossify.gallery.azu.AzuTrashAdopt.ensureRow(this, trashFile, source, deletedTs, taken)
}

/**
 * Azu 相簿：回收桶裡已經有同一個路徑的舊檔時（例如刪掉一張照片後，又刪了同名的新照片），
 * 原本會直接蓋掉舊檔。改成先把舊檔改名成「名稱(1).jpg」保留下來，資料庫紀錄跟著改，還原時會用新名字放回原資料夾。
 * azu27 審查（Codex 第 9 項）：回傳這個路徑現在空不空得出來；舊檔改名失敗（例如檔名太長）回傳 Blocked，
 * 上一份還在處理中回傳 Busy（azu27 第六輪 Codex 第 2 項），呼叫的地方就不放這一張（原本照樣用覆蓋模式抄進去，舊的那張就沒了）。
 * 要在 [org.fossify.gallery.azu.AzuTrashLock] 裡呼叫。
 */
private fun BaseSimpleActivity.azuKeepOlderRecycleBinCopy(trashFile: File): org.fossify.gallery.azu.AzuTrashLock.Room {
    // azu27 第八輪（Codex 第 30 項）：舊的那份記的拍攝時間跟著改名一起搬——先寫到新名字上、確實寫進去了才改名
    // （寫不進去就不改名＝Blocked，新的這一張不放進來）。原本是改完名才排到背景慢慢寫，這中間 App 被砍掉那筆就沒了
    val room = org.fossify.gallery.azu.AzuTrashLock.makeRoom(
        trashFile, { getAlternativeFile(it) },
        rename = { from, to -> org.fossify.gallery.azu.AzuTrashTaken.move(this, from.path, to.path) { from.renameTo(to) } },
    )
    if (room is org.fossify.gallery.azu.AzuTrashLock.Room.Moved) {
        val renamed = room.to
        try {
            val oldDbPath = RECYCLE_BIN + trashFile.absolutePath.removePrefix(recycleBinPath)
            val newDbPath = RECYCLE_BIN + renamed.absolutePath.removePrefix(recycleBinPath)
            mediaDB.azuRenameDeleted(oldDbPath, renamed.name, newDbPath)
        } catch (_: Exception) {
        }
    }
    return room
}

fun BaseSimpleActivity.restoreRecycleBinPath(path: String, callback: () -> Unit) {
    restoreRecycleBinPaths(arrayListOf(path), callback)
}

/** 還原（不需要知道結果的畫面）：有沒放回去的會跳「有幾個沒放回去」，回呼照樣叫 */
fun BaseSimpleActivity.restoreRecycleBinPaths(paths: ArrayList<String>, callback: () -> Unit) {
    azuRestoreRecycleBinPaths(paths) { failed ->
        if (failed > 0) toast(getString(R.string.azu_restore_partial, failed))
        callback()
    }
}

/**
 * azu27 審查（Codex 第 21 項）：還原完回報有幾個沒放回去（[callback] 在主執行緒叫，0 = 全部放回去了），
 * 「復原」提示、全部還原不能不管結果就說成功。
 * 每一張在回收桶的鎖裡做完（Codex 第 10 項、Claude 第 5 項）；沒抄完整的半份不留在原資料夾。
 */
fun BaseSimpleActivity.azuRestoreRecycleBinPaths(paths: ArrayList<String>, callback: (failed: Int) -> Unit) {
    ensureBackgroundThread {
        val newPaths = ArrayList<String>()
        val azuOriginalTimes = HashMap<String, Long>()
        // Azu 相簿：還原完整、登記了拍攝時間的（回收桶路徑 → 實際放回的路徑, 記的值），掃描完讀回確認了才刪記錄
        val azuToVerify = ArrayList<Triple<String, String, org.fossify.gallery.azu.AzuTrashTaken.Saved>>()
        var shownRestoringToPictures = false
        var failed = 0
        var busy = 0
        // azu27 第八輪：因為還在處理中（或整個回收桶暫停）沒放回去的那幾份，最後照每一張實際的原因講
        val azuBusyPaths = ArrayList<String>()
        var needPermission = 0
        var trashLeft = 0
        // azu27 第八輪（Codex 第 6 項、Claude 小 6）：紀錄資料夾先前讀不到的，先再試一次
        org.fossify.gallery.azu.AzuTrashJournal.retry()
        // azu27 第七輪（Codex 第 5 項同一類）：沒放好、要清掉的那一份證明不了還是這次寫的（可能被別的程式換過）：不刪，最後告訴使用者
        val unsure = ArrayList<String>()
        for ((index, source) in paths.withIndex()) {
            var destination = source.removePrefix(recycleBinPath)

            val destinationParent = destination.getParentPath()
            if (isRestrictedWithSAFSdk30(destinationParent) && !isInDownloadDir(destinationParent)) {
                // if the file is not writeable on SDK30+, change it to Pictures
                val picturesDirectory = getPicturesDirectoryPath(destination)
                destination = File(picturesDirectory, destination.getFilenameFromPath()).path
                if (!shownRestoringToPictures) {
                    toast(getString(R.string.restore_to_path, humanizePath(picturesDirectory)))
                    shownRestoringToPictures = true
                }
            }

            val lastModified = File(source).lastModified()

            // azu27 第五輪（Codex 第 15 項、Claude 第 4 項）：要先授權記憶卡（或資料夾）才能放回去：停在這裡，
            // 前面已經放回去的照樣掃描、驗證，這張和後面的算「還沒放回去」（回呼照樣叫），提示授權後再按一次還原。
            // 原本直接結束：回呼不叫（畫面卡住）、前面放回去的也不掃描
            val isShowingSAF = handleSAFDialog(destination) {}
            val isShowingSAFSdk30 = !isShowingSAF && handleSAFDialogSdk30(destination) {}
            if (isShowingSAF || isShowingSAFSdk30) {
                needPermission = paths.size - index
                break
            }

            val error: Exception? = org.fossify.gallery.azu.AzuTrashLock.withLock {
                if (!File(source).isFile) {
                    // 已經被別的動作還原、清掉了
                    failed++
                    return@withLock null
                }
                // 剛抄進來、原檔還在等刪或還不確定刪了沒（azu27 第五輪 Codex 第 3 項）：先不能還原（還原會把回收桶這份刪掉）。
                // azu27 第七輪：原檔確定不在了、但這份跟丟進去時對不上的（DAMAGED）可以還原——它是唯一剩下的一份
                if (org.fossify.gallery.azu.AzuTrashLock.blocksRestore(source)) {
                    busy++
                    azuBusyPaths.add(source)
                    return@withLock null
                }
                if (getDoesFilePathExist(destination)) {
                    val newFile = getAlternativeFile(File(destination))
                    destination = newFile.path
                }

                // azu27 第七輪（原則 3；Codex 第 5 項同一類）：放回去跟搬移用同一套（AzuTransfer）——
                // 只建新的（排他建立：原本先看「不存在」再開輸出，兩步中間冒出來的同名檔會被清空）、邊抄邊算雜湊、
                // 關好之後整份讀回來比；沒放好要清掉的時候，只清證明得了「現在還是這次寫的那一份」的
                val trace = org.fossify.commons.helpers.AzuTransfer.Trace()
                try {
                    val copiedSize = File(source).length()
                    // azu27 第五輪（Codex 第 6 項）：重新打開放回去的那份，整份讀回來比對（原本只看讀了多少，
                    // 記憶卡、文件提供者寫入不完整或回報成功但檔案不在都抓不到）。不一樣就當沒放回去：回收桶那份和紀錄不動
                    val azuComplete = try {
                        org.fossify.commons.helpers.AzuTransfer.copy(
                            expected = copiedSize,
                            source = { getFileInputStreamSync(source) },
                            create = { azuCreateNewFileOutputStreamSync(destination, source.getMimeType()) },
                            readBack = { getFileInputStreamSync(destination) },
                            trace = trace,
                        ) {}
                        true
                    } catch (e: org.fossify.commons.helpers.AzuTransfer.Broken) {
                        false
                    } catch (e: org.fossify.commons.helpers.AzuTransfer.TargetExists) {
                        // 剛剛才看過沒有、現在冒出同名的檔：不動它，這一張算還沒放回去（再按一次還原會另取名字）
                        false
                    }
                    if (!azuComplete) {
                        // 沒放完整的半份不能留在原資料夾（看起來像一張壞掉的照片）；回收桶那份不動
                        if (azuDeletePartialRestore(source, destination, trace)) unsure.add(destination.getFilenameFromPath())
                        failed++
                        return@withLock null
                    }
                    mediaDB.updateDeleted(destination.removePrefix(recycleBinPath), 0, "$RECYCLE_BIN${source.removePrefix(recycleBinPath)}")
                    newPaths.add(destination)

                    if (config.keepLastModified && lastModified != 0L) {
                        File(destination).setLastModified(lastModified)
                        // Android 8～10 改不了檔案時間：記下來，掃描完改媒體庫的日期
                        azuOriginalTimes[destination] = lastModified
                    }
                    // Azu 相簿（12/25，azu27 審查第 9 項）：丟進來時記的拍攝時間先讀不刪；整份放回去（內容一樣）才登記到實際放回的路徑，
                    // 掃描完放回同一個值、讀回確認了才刪記錄（沒記過就照系統掃描）
                    val azuSaved = org.fossify.gallery.azu.AzuTrashTaken.peek(this, source)
                    // Azu 相簿：確定整份放回去了才刪回收桶那份（原本留著不刪，回收桶畫面看不到、也不會被自動清掉，越積越多）。
                    // azu27 第五輪（Codex 第 6 項）：刪不掉就記著（另外提示），記的拍攝時間也不清（那份之後還原還要用）
                    val trashRemoved = org.fossify.gallery.azu.AzuRestore.removeTrashCopy(File(source), File(recycleBinPath), copiedSize, File(destination))
                    if (!trashRemoved) trashLeft++
                    // 「對不上」的那份還原出來、回收桶那份也刪掉了：它的處理中紀錄可以拿掉了
                    if (trashRemoved) org.fossify.gallery.azu.AzuTrashLock.clearDamaged(source)
                    if (azuSaved != null) {
                        // azu27 第七輪（Codex 第 13 項）：原本是 0 放回 NULL、原本沒有這一筆就照系統掃描（AzuTrashTaken.toPutBack）。
                        // azu27 第十輪（Codex 抽查 (c)）：給整筆紀錄——舊紀錄的 NULL 來源不明，不強制寫空
                        org.fossify.gallery.azu.AzuTrashTaken.toPutBack(azuSaved)?.let { org.fossify.commons.helpers.AzuTakenKeep.keepCommitted(destination, it) }
                        org.fossify.gallery.azu.AzuDateTakenKeep.applyAppEntry(
                            this, destination,
                            azuSaved.app?.let { org.fossify.gallery.azu.AzuDateTakenKeep.AppEntry.Put(it) } ?: org.fossify.gallery.azu.AzuDateTakenKeep.AppEntry.Delete
                        )
                        if (trashRemoved) azuToVerify.add(Triple(source, destination, azuSaved))
                    }
                    null
                } catch (e: Exception) {
                    if (destination !in newPaths && azuDeletePartialRestore(source, destination, trace)) unsure.add(destination.getFilenameFromPath())
                    failed++
                    e
                }
            }
            if (error != null) showErrorToast(error)
        }

        val failedCount = failed + busy + needPermission
        if (needPermission > 0) toast(getString(R.string.azu_restore_need_permission, needPermission), android.widget.Toast.LENGTH_LONG)
        // azu27 第七輪（Claude 小問題 5）：還在處理中的講清楚為什麼沒放回去（原本只說「有幾個沒放回去」）
        // azu27 第八輪（Codex 第 28 項、Claude 建議修 1）：照每一張實際的原因講（要等、要重新開機、要給權限、整個暫停），用對話框
        if (azuBusyPaths.isNotEmpty()) org.fossify.gallery.azu.AzuTrashWhy.tell(this, azuBusyPaths)
        if (trashLeft > 0) toast(getString(R.string.azu_restore_trash_left, trashLeft), android.widget.Toast.LENGTH_LONG)
        if (unsure.isNotEmpty()) toast(getString(org.fossify.commons.R.string.azu_copy_target_unsure, unsure.size, unsure.first()), android.widget.Toast.LENGTH_LONG)
        runOnUiThread {
            callback(failedCount)
        }

        // Azu 相簿（12/25）：不再跑 fixDateTaken（照手機時區重算，Android 9 會差 8 小時）；拍攝時間由 rescanPaths 放回丟進來前的值
        rescanPaths(newPaths) {
            ensureBackgroundThread {
                azuOriginalTimes.forEach { (path, time) -> AzuKeepDates.afterRestoreRescan(this, path, time) }
                azuToVerify.forEach { (trashPath, destination, saved) ->
                    val store = org.fossify.gallery.azu.AzuTrashTaken.toPutBack(saved)
                    if (store == null || org.fossify.commons.helpers.AzuTakenKeep.settled(this, destination, store)) {
                        // azu27 第五輪（Codex 第 4 項）：掃描回呼可能很晚才到，這時同一路徑可能又丟進了另一張：
                        // 在鎖裡、只刪「還是這一次記的那筆」，另一張的紀錄不碰
                        org.fossify.gallery.azu.AzuTrashLock.withLock {
                            if (!File(trashPath).exists()) org.fossify.gallery.azu.AzuTrashTaken.removeIf(this, trashPath, saved.op)
                        }
                    } else {
                        android.util.Log.w("AzuTakenKeep", "回收桶還原：$destination 的拍攝時間讀回跟記的（$store）不一樣，記錄先留著")
                    }
                }
            }
        }
    }
}

/**
 * 還原沒放好的那一份（這次剛建的新檔）清掉；記憶卡這類不能直接刪的走系統文件介面。
 * azu27 第七輪（原則 3；Codex 第 5 項同一類）：只清證明得了「現在還是這次寫的那一份」的
 * （[org.fossify.commons.helpers.AzuTransfer.partialIsOurs]：大小、雜湊等於這次寫進去的，或是回收桶那份的前面那一段）。
 * 原本只憑「這次開過那個路徑的輸出」就刪：中間被別的程式換成另一張照片的話，會把那張照片刪掉。
 * 回傳 true = 留下了一份證明不了的（沒有動它），要告訴使用者。
 */
private fun BaseSimpleActivity.azuDeletePartialRestore(source: String, path: String, trace: org.fossify.commons.helpers.AzuTransfer.Trace): Boolean {
    if (!trace.created) return false
    val result = org.fossify.commons.helpers.AzuTransfer.cleanup(
        trace,
        exists = { getDoesFilePathExist(path) },
        stat = {
            var size = -1L
            val now = org.fossify.commons.helpers.AzuHash.sha256({ getFileInputStreamSync(path) }) { size = it }
            if (now == null) null else size to now
        },
        isSourcePrefix = { n ->
            org.fossify.commons.helpers.AzuTransfer.samePrefix({ File(source).inputStream() }, { getFileInputStreamSync(path) }, n)
        },
        delete = {
            val f = File(path)
            if (f.exists() && !f.delete() && f.exists()) tryFastDocumentDelete(path, false)
            !getDoesFilePathExist(path)
        },
    )
    return result == org.fossify.commons.helpers.AzuTransfer.Cleanup.NOT_OURS
}

/**
 * 清空回收桶。azu27 第五輪（Codex 第 16 項、Claude 第 10 項）：[callback]（背景執行緒）帶刪不掉的數量
 * （0 = 全部清掉了；-1 = 出錯、不知道清了多少），畫面照這個數字決定要不要關掉、重算大小。原本設定頁不等結果就顯示 0 B。
 */
fun BaseSimpleActivity.emptyTheRecycleBin(callback: ((left: Int) -> Unit)? = null) {
    azuEmptyTheRecycleBin(disabling = false) { callback?.invoke(it) }
}

/**
 * azu27 審查（Codex 第 11 項）：清空回收桶逐檔確認，只清掉真的刪掉的那些的紀錄（資料庫那一筆、記的拍攝時間）；
 * 有刪不掉的：那些的紀錄都留著（下次還看得到、還原得回來），跳「有幾個刪不掉」。[callback]（背景執行緒）帶刪不掉的數量。
 * azu27 第五輪：
 * - Codex 第 17 項：列不出內容的資料夾也算刪不掉；清全部紀錄前再確認每一列的檔都不在了（[AzuTrashAdopt.canClearAll]），
 *   不然逐列清（只清檔案不在的），回收桶資料夾那筆等一列都不剩才拿掉。
 * - Codex 第 3 項：剛抄進來、原檔還在等刪的那幾份不碰（[AzuTrashLock.isPending]）。
 * - Codex 第 16 項：出錯也叫回呼（-1），畫面才不會一直等。
 */
private fun BaseSimpleActivity.azuEmptyTheRecycleBin(disabling: Boolean, callback: (left: Int) -> Unit) {
    ensureBackgroundThread {
        // azu27 第八輪（Codex 第 6 項、Claude 小 6）：紀錄資料夾先前讀不到的，先再試一次
        org.fossify.gallery.azu.AzuTrashJournal.retry()
        // azu27 第七輪（Codex 第 21 項）：有讀不懂的處理中紀錄＝不知道哪一份還受保護：整個回收桶先暫停，一份都不刪
        val paused = org.fossify.gallery.azu.AzuTrashJournal.brokenCount() > 0
        // azu27 第八輪：因為還在處理中而跳過的那幾份，最後照每一張實際的原因講
        val azuSkipped = ArrayList<String>()
        val left = if (paused) {
            // 還留著幾個：照資料庫裡回收桶有幾筆算（至少 1：不能讓畫面以為清空了、把回收桶關掉）
            try {
                maxOf(1, mediaDB.getDeletedMediaCount().toInt())
            } catch (e: Exception) {
                1
            }
        } else {
            try {
                org.fossify.gallery.azu.AzuTrashLock.withLock {
                    val rows = mediaDB.getDeletedMedia()
                    val bin = recycleBinPath
                    // Azu 相簿（12/25）：回收桶資料夾就是 filesDir，原本整個刪掉會連原圖備份（復原成原始照片用的）一起刪；只刪回收桶根
                    // azu27 第六輪（Codex 第 17 項）：正在處理的照樣不碰，但算在「還留著」裡（原本不算：只剩處理中的時候會說清空了、還把回收桶關掉）
                    val skipped = ArrayList<File>()
                    val left = org.fossify.gallery.azu.AzuTrashAdopt.emptyBin(
                        recycleBin, org.fossify.gallery.azu.AzuTrashAdopt.roots(rows.map { it.path }),
                        skip = { org.fossify.gallery.azu.AzuTrashLock.isPending(it.path) },
                        skipped = skipped,
                    )
                    azuSkipped.addAll(skipped.map { it.path })
                    val rowFiles = rows.map { File(it.path.replaceFirst(RECYCLE_BIN, bin)) }
                    val cleared = org.fossify.gallery.azu.AzuTrashAdopt.canClearAll(left, org.fossify.gallery.azu.AzuTrashLock.pendingCount(), rowFiles)
                    if (cleared) {
                        mediaDB.clearRecycleBin()
                        directoryDB.deleteRecycleBin()
                        org.fossify.gallery.azu.AzuTrashTaken.clear(this)
                    } else {
                        rows.forEachIndexed { i, row ->
                            if (!rowFiles[i].exists()) mediaDB.deleteMediumPath(row.path)
                        }
                        org.fossify.gallery.azu.AzuTrashTaken.removeMissing(this)
                        if (mediaDB.getDeletedMediaCount() == 0L) directoryDB.deleteRecycleBin()
                    }
                    // azu27 第七輪（Codex 第 27 項）：回報的數字跟上面「能不能整個清掉紀錄」用同一個判斷——
                    // 沒辦法整個清掉（還有處理中的紀錄、資料庫裡還有檔案在的那幾筆）就一定不是 0，畫面不會說「清空了」、也不會把回收桶關掉
                    org.fossify.gallery.azu.AzuTrashAdopt.leftAfterEmpty(cleared, left.size + skipped.size)
                }
            } catch (e: Exception) {
                -1
            }
        }
        when {
            // azu27 第八輪（Codex 第 28 項）：照實際原因講，用對話框
            paused -> org.fossify.gallery.azu.AzuNotice.postDialog(org.fossify.gallery.azu.AzuTrashWhy.pausedText(this))
            left == 0 -> toast(org.fossify.commons.R.string.recycle_bin_emptied)
            left < 0 -> toast(org.fossify.commons.R.string.unknown_error_occurred)
            // 「清空並停用」有刪不掉的：回收桶先不關（關了那些照片就看不到、救不回來），要講清楚
            disabling -> toast(getString(R.string.azu_empty_bin_partial_not_disabled, left), android.widget.Toast.LENGTH_LONG)
            else -> toast(getString(R.string.azu_empty_bin_partial, left))
        }
        if (!paused && azuSkipped.isNotEmpty()) org.fossify.gallery.azu.AzuTrashWhy.tell(this, azuSkipped)
        callback(left)
    }
}

fun BaseSimpleActivity.emptyAndDisableTheRecycleBin(callback: (left: Int) -> Unit) {
    ensureBackgroundThread {
        azuEmptyTheRecycleBin(disabling = true) { left ->
            // 有刪不掉的就先不關回收桶（關了那些照片就看不到、救不回來）
            if (left == 0) config.useRecycleBin = false
            callback(left)
        }
    }
}

fun BaseSimpleActivity.showRecycleBinEmptyingDialog(callback: () -> Unit) {
    ConfirmationDialog(
        this,
        "",
        org.fossify.commons.R.string.empty_recycle_bin_confirmation,
        org.fossify.commons.R.string.yes,
        org.fossify.commons.R.string.no
    ) {
        callback()
    }
}

fun BaseSimpleActivity.showRestoreConfirmationDialog(count: Int, callback: () -> Unit) {
    ConfirmationDialog(
        activity = this,
        message = resources.getQuantityString(R.plurals.restore_confirmation, count, count),
        positive = org.fossify.commons.R.string.yes,
        negative = org.fossify.commons.R.string.no
    ) {
        callback()
    }
}

fun Activity.hasNavBar(): Boolean {
    val display = windowManager.defaultDisplay

    val realDisplayMetrics = DisplayMetrics()
    display.getRealMetrics(realDisplayMetrics)

    val displayMetrics = DisplayMetrics()
    display.getMetrics(displayMetrics)

    return (realDisplayMetrics.widthPixels - displayMetrics.widthPixels > 0) || (realDisplayMetrics.heightPixels - displayMetrics.heightPixels > 0)
}

/**
 * Azu 相簿（12/25）：只給使用者手動按「修正拍攝日期」用（MediaAdapter 的 cab_fix_date_taken）。
 * 它照 EXIF 重算拍攝時間（沒寫時區就用手機時區），會改掉媒體庫原本的值，所以其他流程（存檔、旋轉、縮小、複製、搬移、
 * 從回收桶還原）一律不准呼叫：那些流程的拍攝時間由 rescanPaths 放回動作前的值（見 commons 的 AzuTakenKeep）。
 * 單元測試 AzuDateTakenFlowsTest 會檢查只有 MediaAdapter 在用。
 */
fun AppCompatActivity.fixDateTakenByUser(
    paths: ArrayList<String>,
    showToasts: Boolean,
    hasRescanned: Boolean = false,
    callback: (() -> Unit)? = null
) {
    if (showToasts && !hasRescanned) {
        toast(R.string.fixing)
    }

    val pathsToRescan = ArrayList<String>()
    try {
        var didUpdateFile = false

        ensureBackgroundThread {
            // azu27 審查（Codex 第 2 項）：Android 11 以上不送出改媒體庫拍攝時間的請求（使用者規定；系統本來也會忽略），
            // 只改 App 自己的日期表（相簿顯示、排序用的）
            val writeStore = org.fossify.commons.helpers.AzuTakenKeep.mayWriteTaken()
            val dateTakens = ArrayList<DateTaken>()

            for (path in paths) {
                try {
                    // 把媒體庫那一筆的拍攝時間改成 taken；回傳真的改到了沒有（沒有那一筆是 false）
                    val store: (Long) -> Boolean = { taken ->
                        val values = ContentValues().apply { put(Images.Media.DATE_TAKEN, taken) }
                        contentResolver.update(getFileUri(path), values, "${Images.Media.DATA} = ?", arrayOf(path)) > 0
                    }
                    // azu27 第十二輪（Codex 抽查 A4）：一張一張做，整張在這張照片的操作鎖裡——跟編輯存檔、旋轉、開 App 的救回
                    // 排同一隊：救回正在放回內容、登記拍攝時間的時候，不會同時在這裡讀 EXIF、改日期。
                    // 之前動作登記的拍攝時間（AzuTakenKeep）也改成這一張真的改成了才動（順序見 AzuDateTaken.fixOne）。
                    // 原本一開始就把選到的全部作廢（那時候一張都還沒改成）：沒有 EXIF 日期、算不出來、寫不進去的那幾張，
                    // 之後的掃描也放不回原本的拍攝時間
                    val fixed = AzuPhotoOp.run(path) {
                        org.fossify.gallery.azu.AzuDateTaken.fixOne(
                            stamp = {
                                // Azu 相簿：EXIF 有寫時區就照那個時區算（原本一律用手機時區，跨時區拍的照片拍攝時間會被改掉），見 AzuDateTaken
                                val exif = ExifInterface(path)
                                val original = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                                val dateTime = original ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                                val offset = exif.getAttribute(if (original != null) ExifInterface.TAG_OFFSET_TIME_ORIGINAL else ExifInterface.TAG_OFFSET_TIME)
                                // sample dates: 2015-07-26T14:55:23, 2018:09:05 15:09:05
                                dateTime?.let { org.fossify.gallery.azu.AzuDateTaken.parse(it, offset) }
                            },
                            missing = { !hasRescanned && getFileDateTaken(path) == 0L },
                            writeStore = store.takeIf { writeStore },
                            writeApp = { taken -> mediaDB.updateFavoriteDateTaken(path, taken) },
                            replace = { taken ->
                                org.fossify.commons.helpers.AzuTakenKeep.keepCommitted(path, org.fossify.commons.helpers.AzuTakenKeep.Taken.Value(taken))
                            },
                            forget = { org.fossify.commons.helpers.AzuTakenKeep.forget(listOf(path)) },
                        )
                    } ?: continue

                    didUpdateFile = true

                    val dateTaken = DateTaken(
                        null,
                        path,
                        path.getFilenameFromPath(),
                        path.getParentPath(),
                        fixed.taken,
                        (System.currentTimeMillis() / 1000).toInt(),
                        File(path).lastModified()
                    )
                    dateTakens.add(dateTaken)
                    if (fixed.missing) {
                        pathsToRescan.add(path)
                    }
                } catch (e: Exception) {
                    continue
                }
            }

            if (!didUpdateFile) {
                if (showToasts) {
                    toast(R.string.no_date_takens_found)
                }

                runOnUiThread {
                    callback?.invoke()
                }
                return@ensureBackgroundThread
            }

            if (hasRescanned || pathsToRescan.isEmpty()) {
                if (dateTakens.isNotEmpty()) {
                    dateTakensDB.insertAll(dateTakens)
                    // azu27 審查（Codex 第 3 項）：原圖備份時記的日期作廢（之後「復原成原始照片」不會把修好的日期改回去）。
                    // azu27 第六輪（Codex 第 12 項）：只對真的修好的那幾張、寫好之後才作廢（原本一開始就對全部選到的作廢）
                    org.fossify.gallery.azu.AzuOriginals.forgetDates(this, dateTakens.map { it.fullPath })
                }

                runOnUiThread {
                    if (showToasts) {
                        // azu27 第五輪（Claude 第 6 項）：Android 11 以上只改了阿梓相簿自己的日期表，說清楚其他 App 看到的不變
                        when {
                            !didUpdateFile -> toast(org.fossify.commons.R.string.unknown_error_occurred)
                            writeStore -> toast(R.string.dates_fixed_successfully)
                            else -> toast(R.string.azu_dates_fixed_app_only, android.widget.Toast.LENGTH_LONG)
                        }
                    }

                    callback?.invoke()
                }
            } else {
                rescanPaths(pathsToRescan) {
                    fixDateTakenByUser(paths, showToasts, true, callback)
                }
            }
        }
    } catch (e: Exception) {
        if (showToasts) {
            showErrorToast(e)
        }
    }
}

/** Azu 相簿：[onFailure] 是沒存成功時呼叫（批次旋轉要靠它把計數減下來，不然整批卡在選取模式） */
fun BaseSimpleActivity.saveRotatedImageToFile(
    oldPath: String,
    newPath: String,
    degrees: Int,
    showToasts: Boolean,
    onFailure: () -> Unit = {},
    savedToast: Boolean = false,
    callback: () -> Unit
) {
    // azu27 第七輪（Codex 第 16 項）：整個操作（讀來源、記拍攝時間、備份原圖、寫、提交、收尾）在這兩張照片的操作鎖裡做，
    // 同一張照片的編輯、旋轉、縮小、復原一個接一個；還沒拿鎖就拿了再進來一次（見 AzuPhotoOp）
    val photos = listOf(oldPath, newPath)
    if (!AzuPhotoOp.holds(photos)) {
        AzuPhotoOp.run(photos) { saveRotatedImageToFile(oldPath, newPath, degrees, showToasts, onFailure, savedToast, callback) }
        return
    }
    var newDegrees = degrees
    if (newDegrees < 0) {
        newDegrees += 360
    }

    if (oldPath == newPath && oldPath.isJpg()) {
        when (tryRotateByExif(oldPath, newDegrees, showToasts, callback)) {
            true -> return
            // azu27 第十六輪：待確認（已經說過了）——不可以接著用下面的寫法再寫一次
            null -> {
                onFailure()
                return
            }
            false -> Unit
        }
    }

    // Azu 相簿：不能用 EXIF 方向標記轉的（PNG、WebP，或存成另一個檔），要重新存一次圖。
    // 要寫的檔存不回它的格式（HEIC、AVIF、BMP、會動的 PNG／WebP…）不做：寫回去會變成 JPG 內容配錯的副檔名、動畫只剩一格。
    // （另存成新的 .jpg／.png 不受影響：原檔不動，會動的圖另存就是存第一格）
    if (!AzuSafeWrite.canRewriteInPlace(newPath)) {
        if (showToasts) toast(R.string.azu_rotate_unsupported)
        onFailure()
        return
    }

    // JPG 存成 JPG 才直接複製位元組、只改方向標記；JPG 另存成 .png／.webp 要重新存圖，不然會變成 JPG 內容配 .png 檔名
    val copyJpg = oldPath.isJpg() && newPath.isJpg()
    val oldLastModified = File(oldPath).lastModified()
    // 存好的檔要用的修改時間：新檔照原圖的（oldLastModified）；蓋掉已經存在的檔（原地旋轉、另存蓋掉別張）是那個檔寫入前的時間再加 1 秒，
    // Google 相簿才會換新圖。azu27 第五輪（Codex 第 10 項）：由 AzuSafeWrite 在寫入鎖裡讀、算、改，[stamp] 記下實際用的
    // （原本在這裡先算，連按兩次旋轉時兩次都讀到同一個舊時間，第二次又把第一次的時間寫回去）
    val stamp = AzuSafeWrite.Stamp()
    // 要重新存圖的，原本的 EXIF（拍攝日期、時區）先讀起來，存完再寫回去。
    // azu27 審查（Codex 第 5 項）：讀的時候出錯不能當成「本來就沒有 EXIF」（存回去拍攝日期就不見了），停手、原檔不動
    val oldExif: ExifInterface? = if (copyJpg) null else when (val read = AzuKeepDates.readExif(this, oldPath)) {
        is AzuKeepDates.ExifRead.Ok -> read.exif
        AzuKeepDates.ExifRead.Failed -> {
            if (showToasts) toast(R.string.azu_edit_keep_date_failed)
            onFailure()
            return
        }
    }
    // JPG 只改方向標記：改完確認 EXIF 的拍攝日期沒被動到（整份 EXIF 會重寫一次）
    val rotateTmp: (String) -> Boolean = { p -> AzuKeepDates.rotateKeepingDates(p) { saveExifRotation(ExifInterface(it), newDegrees); true } }
    // azu27 第九輪（實測發現的舊問題①）：這次才新建的原圖備份記在這裡。之後沒存成、照片確定沒被動到，
    // 就把備份和「編輯過」的標記一起撤掉（AzuOriginals.dropFresh）——原本寫不進去的每一張都留下備份、標成編輯過
    val freshBackup = AzuOriginals.Fresh()
    try {
        // Azu 相簿（12/25）：寫檔前記下拍攝時間，寫好了才 commit，掃描完放回同一個值；
        // 只有原地旋轉記它自己的，另存（新檔、或蓋掉別張已經存在的檔）內容是原圖的，記原圖的值。
        // azu27 審查（Codex 第 7 項）：Android 8～10 重試過還是查不到原本的值就不轉（掃描後放不回去），原檔不動
        val takenOp = org.fossify.commons.helpers.AzuTakenKeep.startOrNull(this, newPath, from = if (newPath == oldPath) newPath else oldPath)
        if (takenOp == null) {
            if (showToasts) toast(getString(org.fossify.commons.R.string.azu_taken_unknown_skipped, 1))
            onFailure()
            return
        }
        // azu27 審查（Codex 第 15 項）：另存的，App 日期表要跟著原圖（寫檔前先讀原圖的紀錄）
        val sourceApp = if (newPath == oldPath) null else AzuDateTakenKeep.appTakenOf(this, oldPath)
        // 要蓋掉已經存在的檔案（原地旋轉，或另存時選了已有的檔名）：先把它備份到 App 裡，之後可以「復原成原始照片」
        // azu27 第五輪（Codex 第 7 項）：Android 8～10 查不到要蓋掉的那張現在的拍攝時間也不轉（日後復原放不回去）
        val backup = if (File(newPath).exists()) AzuOriginals.backupOrWhy(this, newPath, fresh = freshBackup) else AzuOriginals.Backup.DONE
        if (backup != AzuOriginals.Backup.DONE) {
            // azu27 第七輪（Codex 第 16 項）：只拿掉這次操作自己登記的（原本不看是誰登記的，會清掉別的操作剛登記的）
            org.fossify.commons.helpers.AzuTakenKeep.forget(newPath, takenOp)
            if (showToasts) {
                if (backup == AzuOriginals.Backup.DATE_UNKNOWN) toast(getString(org.fossify.commons.R.string.azu_taken_unknown_skipped, 1))
                else toast(R.string.azu_backup_failed)
            }
            onFailure()
            return
        }

        val write: (OutputStream) -> Boolean = if (copyJpg) {
            { out -> getFileInputStreamSync(oldPath)!!.use { it.copyTo(out) }; true }
        } else {
            { out ->
                val bitmap = getFileInputStreamSync(oldPath).use { BitmapFactory.decodeStream(it) }
                if (bitmap == null) false else {
                    val matrix = Matrix().apply { postRotate(newDegrees.toFloat()) }
                    val bmp = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                    val (format, quality) = AzuSafeWrite.formatFor(newPath, File(oldPath))
                    bmp.compress(format, quality, out)
                }
            }
        }

        // 方向標記、原本的 EXIF 都在暫存檔上改好，才換上去（不在原檔上原地改）
        var result = AzuSafeWrite.replace(File(newPath), prepare = { tmp ->
            if (copyJpg) rotateTmp(tmp.path) else AzuKeepDates.writeExif(this, oldExif, tmp.path)
        }, newFileTime = oldLastModified, stamp = stamp) { write(it) }
        if (result == AzuSafeWrite.Result.NO_DIRECT_ACCESS) {
            // 記憶卡這類只能走系統文件介面的位置：一樣先寫暫存檔再用 renameDocument 換上
            result = AzuSafeWrite.replaceViaSaf(this, File(newPath), prepare = { tmp ->
                if (copyJpg) {
                    AzuKeepDates.rotateKeepingDates(tmp) { saveImageRotation(it, newDegrees) }
                } else {
                    AzuKeepDates.writeExif(this, oldExif, tmp)
                }
            }, newFileTime = oldLastModified, stamp = stamp) { write(it) }
        }
        var directFail: AzuSafeWrite.DirectResult? = null
        if (result == AzuSafeWrite.Result.NO_DIRECT_ACCESS) {
            // 換不上（檔案系統不支援改名），只能直接打開目標檔寫（要蓋掉的檔上面已經備份）。
            // azu27 審查（Codex 第 4 項）：打開目標檔就會清空它；原地旋轉時來源就是目標檔，原本先打開再讀來源，讀到 0 位元組、照片就毀了。
            // 改成先在 App 的暫存區讀好來源、轉好、抄好 EXIF 並確認解得開，才打開目標檔整份抄過去。
            // azu27 第六輪（原則 4、5）：跟編輯、縮小、復原走同一個入口（AzuSafeWrite.direct）：在這張的寫入鎖裡查在不在、
            // 存寫入前版本、記處理中紀錄（App 被砍掉下次開 App 放回或匯出）、打開、寫、讀回比對、改時間
            val direct = AzuSafeWrite.direct(
                azuDirectTarget(newPath),
                File(cacheDir, AzuSafeWrite.DIRECT_STAGE_DIR), File(filesDir, AzuSafeWrite.RESCUE_DIR),
                newFileTime = oldLastModified, stamp = stamp,
                prepare = { tmp -> if (copyJpg) rotateTmp(tmp.path) else AzuKeepDates.writeExif(this, oldExif, tmp.path) },
                write = { write(it) },
            )
            if (!direct.ok) directFail = direct
            azuRescanAfterPutBack(newPath, direct)
            result = if (direct.ok) AzuSafeWrite.Result.OK else AzuSafeWrite.Result.FAILED
        }
        if (result == AzuSafeWrite.Result.PENDING) {
            // azu27 第十六輪（Codex 抽查第十五輪 A1）：記憶卡上換到一半、或換上了卻核對不了。不照成功收尾（不提交拍攝時間、
            // 不補修改時間、不重掃），這次新建的原圖備份也不撤；下次開 App 救回核對過內容再收尾
            org.fossify.commons.helpers.AzuTakenKeep.forget(newPath, takenOp)
            if (showToasts) toast(R.string.azu_save_pending, android.widget.Toast.LENGTH_LONG)
            onFailure()
            return
        }
        if (result != AzuSafeWrite.Result.OK) {
            org.fossify.commons.helpers.AzuTakenKeep.forget(newPath, takenOp)
            AzuOriginals.dropFresh(this, newPath, freshBackup)
            // azu27 第七輪（Codex 第 17 項）：寫進既有檔那條（AzuSafeWrite.replace）現在走同一套交易，沒寫成的原因記在 stamp.direct：
            // 內容放回去的補掃一次，提示照原因說（原本一律只說「編輯失敗」）
            val r = directFail ?: stamp.direct?.also { azuRescanAfterPutBack(newPath, it) }
            if (showToasts) {
                if (r != null) toast(azuDirectFailMessage(r), android.widget.Toast.LENGTH_LONG) else toast(R.string.image_editing_failed)
            }
            onFailure()
            return
        }
        org.fossify.commons.helpers.AzuTakenKeep.commit(newPath, takenOp)
        // 另存的：目的路徑以前那張的 App 日期紀錄換成原圖的（原圖沒有就刪掉），在重新整理之前做
        if (newPath != oldPath) AzuDateTakenKeep.afterSaveAs(this, oldPath, newPath, sourceApp)
        fileRotatedSuccessfully(newPath, stamp, oldLastModified)
        // 掃描會照檔案時間重寫媒體庫日期；記憶卡上檔案時間改不了時，掃完再改媒體庫的（這張之後又被寫過就不改，見 AzuSafeWrite.restamp）
        rescanPaths(arrayListOf(newPath)) { AzuSafeWrite.restamp(newPath, stamp) { t -> AzuKeepDates.afterRescan(this, newPath, t) } }
        // azu27 第六輪（Codex 第 9 項）：存好的提示由這裡說（修改時間沒改成要照實說，不說「已儲存」了事）
        if (showToasts && (savedToast || (stamp.time > 0L && !stamp.applied))) toast(azuSavedMessage(stamp), android.widget.Toast.LENGTH_LONG)
        callback.invoke()
    } catch (e: OutOfMemoryError) {
        AzuOriginals.dropFresh(this, newPath, freshBackup)
        if (showToasts) {
            toast(org.fossify.commons.R.string.out_of_memory_error)
        }
        onFailure()
    } catch (e: Exception) {
        AzuOriginals.dropFresh(this, newPath, freshBackup)
        if (showToasts) {
            showErrorToast(e)
        }
        onFailure()
    }
}

/**
 * 回傳 true＝轉好了；false＝這條路走不通、照片沒動，呼叫的人改走一般流程；
 * null（azu27 第十六輪）＝待確認（[AzuSafeWrite.Result.PENDING]，已經告訴使用者）：照片可能已經換上轉好的內容，
 * 呼叫的人不可以再用別的寫法寫一次（原本只要不是成功就回 false，會接著再轉一次）
 */
fun Activity.tryRotateByExif(path: String, degrees: Int, showToasts: Boolean, callback: () -> Unit): Boolean? {
    return try {
        val file = File(path)
        val oldLastModified = file.lastModified()
        // Azu 相簿（12/25）：寫檔前記下拍攝時間，寫好了才 commit，掃描完放回同一個值（Android 11 以上換檔時媒體庫那筆會被刪掉重建）。
        // azu27 審查（Codex 第 7 項）：Android 8～10 查不到原本的值就不在這裡轉（回傳 false，一般流程會再查一次、還是不行就停手）
        val takenOp = org.fossify.commons.helpers.AzuTakenKeep.startOrNull(this, path) ?: return false
        // Azu 相簿：原本是直接在原檔上改方向標記（改到一半閃退，原檔就壞了）。
        // 改成複製一份到同資料夾的暫存檔、在暫存檔上改、確認打得開再換上；記憶卡這類不能直接寫的才照原本的方式
        // 這裡沒有先備份原檔，所以換不上去時不准用「複製蓋過去」：回傳 false，改走下面會先備份的重新寫檔路徑
        // 改方向標記會整份 EXIF 重寫：改完確認拍攝日期沒被動到（azu27 審查 Codex 第 5 項）
        // azu27 第五輪（Codex 第 10 項）：修改時間（寫入前的 + 1 秒）由 AzuSafeWrite 在寫入鎖裡算、改，記到 [stamp]
        val stamp = AzuSafeWrite.Stamp()
        var safe = AzuSafeWrite.replace(file, prepare = { tmp ->
            AzuKeepDates.rotateKeepingDates(tmp.path) { saveExifRotation(ExifInterface(it), degrees); true }
        }, allowCopyFallback = false, stamp = stamp) { out -> file.inputStream().use { it.copyTo(out) }; true }
        if (safe == AzuSafeWrite.Result.NO_DIRECT_ACCESS) {
            // 記憶卡（Android 8～10 走 SAF）：一樣複製一份到暫存檔、改好方向標記，再用 renameDocument 換上
            safe = AzuSafeWrite.replaceViaSaf(this, file, prepare = { tmp ->
                AzuKeepDates.rotateKeepingDates(tmp) { saveImageRotation(it, degrees) }
            }, stamp = stamp) { out ->
                getFileInputStreamSync(path)?.use { it.copyTo(out); true } ?: false
            }
        }
        // azu27 審查（Codex 第 4 項）：兩種「先寫暫存檔再換上」都不行時，原本直接在原檔上改方向標記（沒先備份，改到一半出事原檔就壞了）。
        // 改成回傳 false，交給 saveRotatedImageToFile 的一般流程：先備份原圖，在 App 的暫存區改好、確認，才整份抄回去
        if (safe == AzuSafeWrite.Result.PENDING) {
            org.fossify.commons.helpers.AzuTakenKeep.forget(path, takenOp)
            if (showToasts) toast(R.string.azu_save_pending, android.widget.Toast.LENGTH_LONG)
            return null
        }
        if (safe != AzuSafeWrite.Result.OK) return false
        org.fossify.commons.helpers.AzuTakenKeep.commit(path, takenOp)
        // 原地改方向：內容換過，修改時間是寫入前的再加 1 秒，AzuSafeWrite 在寫入鎖裡已經改好（見 AzuMediaDates.afterContentChange）
        fileRotatedSuccessfully(path, stamp, oldLastModified)
        // 暫存檔改名蓋過原檔時，Android 11 以上的媒體庫會把原檔那一筆刪掉，不重新掃描的話
        // Google 相簿這類別的 App 就看不到這張照片了（2026-12-22 realme 實測）；跟其他存檔路徑一樣掃一次
        rescanPaths(arrayListOf(path)) { AzuSafeWrite.restamp(path, stamp) { t -> AzuKeepDates.afterRescan(this, path, t) } }
        callback.invoke()
        if (showToasts) {
            // azu27 第六輪（Codex 第 9 項）：修改時間沒改成（記憶卡這類不讓改）照實說
            toast(azuSavedMessage(stamp))
        }
        true
    } catch (e: Exception) {
        // lets not show IOExceptions, rotating is saved just fine even with them
        if (showToasts && e !is IOException) {
            showErrorToast(e)
        }
        false
    }
}

/** [lastModified]：存好的檔要用的修改時間；[oldLastModified]：旋轉前的（清 Picasso 舊快取用） */
/**
 * 旋轉存好之後。修改時間 AzuSafeWrite 在寫入鎖裡已經改好（[stamp] 記下實際用的，azu27 第五輪 Codex 第 10 項），
 * 這裡把媒體庫的也改成一樣（記憶卡上檔案時間改不了時靠這個）；這張之後又被寫過就不改，不會把舊的時間蓋回去
 */
fun Activity.fileRotatedSuccessfully(path: String, stamp: AzuSafeWrite.Stamp, oldLastModified: Long) {
    if (config.keepLastModified) AzuSafeWrite.restamp(path, stamp) { t -> updateLastModified(path, t) }

    // Azu 相簿：修改時間只差 1 秒，縮圖鍵「路徑-修改時間-大小」可能幾乎沒變，清快取擋不住同一格重用舊圖，要換鍵
    org.fossify.gallery.azu.AzuThumbKeys.contentChanged(path)
    Picasso.get().invalidate(path.getFileKey(oldLastModified))
    // we cannot refresh a specific image in Glide Cache, so just clear it all
    val glide = Glide.get(applicationContext)
    glide.clearDiskCache()
    runOnUiThread {
        glide.clearMemory()
    }
}

fun BaseSimpleActivity.copyFile(source: String, destination: String) {
    var inputStream: InputStream? = null
    var out: OutputStream? = null
    try {
        out = getFileOutputStreamSync(destination, source.getMimeType())
        inputStream = getFileInputStreamSync(source)
        inputStream!!.copyTo(out!!)
    } catch (e: Exception) {
        showErrorToast(e)
    } finally {
        inputStream?.close()
        out?.close()
    }
}

/**
 * azu27 第九輪（實測發現的舊問題①）：原地改寫 [paths]（多選旋轉）之前先拿授權。Android 11 以上，現在寫不進去的那幾張
 * （別的 App 建的、所在資料夾沒給過資料夾授權、這次開機也還沒允許過；見 AzuWriteAsk.plan）一次跟系統要，
 * 只有一個系統確認框（跟其他系統確認一樣排隊送，見 updateSDK30Uris）。
 *
 * azu27 第十輪（Codex 抽查 A3）：
 * 1. 記憶卡、OTG 這類要資料夾授權的磁碟先一顆一顆問完（原本在呼叫的地方只問第一張那一顆，而且問完就直接開始，
 *    其餘照片下面這一段整個跳過）；有一顆沒給就整批不做。
 * 2. Android 11 以上（沒有「所有檔案」權限）每一張分成已可寫、需要授權、無法確認三種（AzuWriteAsk.stateOf）。
 *    原本媒體庫查不到的當成不用問、照樣動手；整個查不出來也當成不用問。現在無法確認的動手前就略過，用對話框說是哪幾張；
 *    整個查不出來＝全部無法確認。
 * [callback]（主執行緒）拿到這次可以動手的那幾張（照 [paths] 的順序）。空的＝一張都不動：沒給授權、框跳不出來、全部無法確認——
 * 這時什麼都還沒動（沒有備份、沒有標記）。
 */
fun BaseSimpleActivity.azuAskWriteFirst(paths: List<String>, callback: (go: List<String>) -> Unit) {
    // 順序和判斷都在 AzuWriteAsk.flow（單元測試拿假的系統照情境跑）；這裡只把真的系統接上去
    AzuWriteAsk.flow(
        paths,
        AzuWriteAsk.Io<Uri>(
            rootOf = { AzuWriteAsk.treeRoot(needsStupidWritePermissions(it), isPathOnOTG(it)) },
            askRoot = { sample, answer -> handleSAFDialog(sample) { answer(it) } },
            sdk = android.os.Build.VERSION.SDK_INT,
            allFiles = { isExternalStorageManager() },
            // 查媒體庫、查授權（整批分幾次查，不是一張查一次）；flow 會丟到背景做
            look = { AzuWriteAsk.look(this, it) },
            askWrite = { uris, answer -> updateSDK30Uris(uris) { answer(it) } },
            background = { block -> ensureBackgroundThread { block() } },
            main = { block -> runOnUiThread { block() } },
        ),
    ) { outcome -> azuWriteAskDone(outcome, callback) }
}

/**
 * [azuAskWriteFirst] 問完之後（主執行緒）：沒拿到授權說一聲；有無法確認、略過的，用對話框說幾張、舉一個檔名
 * （不用一閃而過的提示：緊接著就會跳「儲存中」，而且字多）；然後把可以動手的交給 [callback]。
 * 說哪一種話在 AzuWriteAsk.sayOf
 */
private fun BaseSimpleActivity.azuWriteAskDone(o: AzuWriteAsk.Outcome, callback: (go: List<String>) -> Unit) {
    val example = o.skipped.firstOrNull()?.getFilenameFromPath().orEmpty()
    when (AzuWriteAsk.sayOf(o)) {
        AzuWriteAsk.Say.NOTHING -> {}
        AzuWriteAsk.Say.DENIED -> toast(R.string.azu_write_ask_denied, android.widget.Toast.LENGTH_LONG)
        AzuWriteAsk.Say.UNSURE_SOME ->
            org.fossify.gallery.azu.AzuNotice.postDialog(getString(R.string.azu_write_unsure_skipped, o.skipped.size, example, o.go.size))
        AzuWriteAsk.Say.UNSURE_ALL ->
            org.fossify.gallery.azu.AzuNotice.postDialog(getString(R.string.azu_write_unsure_all, o.skipped.size, example))
    }
    callback(o.go)
}

/**
 * 寫 [path] 之前確定有寫入授權（要問的話排隊問，見 BaseSimpleActivity 的 AzuSystemAsk）。
 * azu27 第六輪（Codex 第 14、15 項）：按取消、跳不出來、畫面關掉都叫 [onDenied]（原本直接 return，等結果的地方永遠等不到）
 */
fun BaseSimpleActivity.ensureWriteAccess(path: String, onDenied: () -> Unit = {}, callback: () -> Unit) {
    when {
        isRestrictedSAFOnlyRoot(path) -> {
            handleAndroidSAFDialog(path) {
                if (!it) {
                    onDenied()
                    return@handleAndroidSAFDialog
                }
                callback.invoke()
            }
        }

        needsStupidWritePermissions(path) -> {
            handleSAFDialog(path) {
                if (!it) {
                    onDenied()
                    return@handleSAFDialog
                }
                callback()
            }
        }

        isAccessibleWithSAFSdk30(path) -> {
            handleSAFDialogSdk30(path) {
                if (!it) {
                    onDenied()
                    return@handleSAFDialogSdk30
                }
                callback()
            }
        }

        else -> {
            callback()
        }
    }
}

/**
 * azu27 第六輪（原則 4、5；Codex 第 8、14 項，Claude 建議 2）：直接寫進 [path]（打開就清空）的入口。
 * 先在主執行緒排隊問寫入授權（拒絕、取消、跳不出來也一定回來，[staged] 這時刪掉）；拿到了才到背景，
 * 在這張的寫入鎖裡從頭做到尾（查在不在、讀寫入前的時間、存寫入前版本、記紀錄、打開、寫、比對、改時間，見 AzuSafeWrite.direct）。
 * 原本先存寫入前版本才問授權，按取消那份就一直留在 App 裡；打開輸出也在鎖外面。[done] 在背景執行緒叫。
 *
 * azu27 第七輪（Codex 第 16 項）：等授權的時候不佔著這張的操作鎖（不知道要等多久，回來時也是另一個執行緒）。
 * 回來之後重新拿操作鎖，在鎖裡核對：這張還是等之前看到的那一份（[seen]，見 AzuPhotoOp.versionOf）、這次登記的拍攝時間
 * 還在（[takenOp]，順便重新起算保留時間）——對不上就不寫（[AzuSafeWrite.Why.CHANGED]：手上要寫的內容是照舊的那一份做的）。
 * 寫完的收尾（[done]：提交拍攝時間、清原圖備份）也在同一把操作鎖裡。結果另外記到 [stamp] 的 direct。
 * [expect]（Codex 第 11 項）：要蓋掉的應該是哪一份（復原原圖：證明過的那一份），不是就不寫。
 */
fun BaseSimpleActivity.azuDirectWrite(
    path: String,
    newFileTime: Long,
    stamp: AzuSafeWrite.Stamp?,
    staged: File? = null,
    keepStage: Boolean = false,
    seen: AzuPhotoOp.Version? = null,
    takenOp: Long = 0L,
    expect: org.fossify.commons.helpers.AzuHash.Copied? = null,
    prepare: (File) -> Boolean = { true },
    write: ((OutputStream) -> Boolean)? = null,
    done: (AzuSafeWrite.DirectResult) -> Unit,
) {
    runOnUiThread {
        ensureWriteAccess(path, onDenied = {
            if (!keepStage) staged?.delete()
            ensureBackgroundThread {
                done(AzuSafeWrite.DirectResult(AzuSafeWrite.Direct.FAILED, AzuSafeWrite.Why.DENIED).also { stamp?.direct = it })
            }
        }) {
            ensureBackgroundThread {
                AzuPhotoOp.run(path) {
                    val unchanged = AzuPhotoOp.mayWriteAfterWait(
                        seen, AzuPhotoOp.versionOf(path), takenOp,
                        takenHeld = { org.fossify.commons.helpers.AzuTakenKeep.renew(path, takenOp) },
                        writesTaken = org.fossify.commons.helpers.AzuTakenKeep.mayWriteTaken(),
                    )
                    val r = if (!unchanged) {
                        if (!keepStage) staged?.delete()
                        AzuSafeWrite.DirectResult(AzuSafeWrite.Direct.FAILED, AzuSafeWrite.Why.CHANGED)
                    } else try {
                        AzuSafeWrite.direct(
                            azuDirectTarget(path, expect),
                            File(cacheDir, AzuSafeWrite.DIRECT_STAGE_DIR), File(filesDir, AzuSafeWrite.RESCUE_DIR),
                            newFileTime, stamp, staged, keepStage, prepare = prepare, write = write,
                        )
                    } catch (e: OutOfMemoryError) {
                        if (!keepStage) staged?.delete()
                        AzuSafeWrite.DirectResult(AzuSafeWrite.Direct.FAILED, AzuSafeWrite.Why.NO_STAGE)
                    }
                    stamp?.direct = r
                    azuRescanAfterPutBack(path, r)
                    done(r)
                }
            }
        }
    }
}

/**
 * azu27 第六輪（Codex 第 13 項，Claude 建議修 3）：直接寫沒寫成、內容和修改時間已經放回原樣之後，Android 11 以上
 * 系統在關檔時已經照「當下」的修改時間重新整理過媒體庫（修改時間、沒寫時區的照片推算拍攝時間都會用到它）：再掃一次，
 * 讓媒體庫照放回的修改時間重算回原本的值。Android 8～10 直接寫檔不會觸發系統掃描，媒體庫沒動過，不掃
 * （掃了反而可能重算拍攝時間）。
 */
fun android.content.Context.azuRescanAfterPutBack(path: String, r: AzuSafeWrite.DirectResult) {
    if (r.putBack && org.fossify.commons.helpers.isRPlus()) rescanPaths(arrayListOf(path))
}

/** 直接寫沒寫成的提示（照原因說；寫壞了放不回去要說寫入前的版本在哪） */
fun android.content.Context.azuDirectFailMessage(r: AzuSafeWrite.DirectResult): String = when {
    r.direct == AzuSafeWrite.Direct.RESCUED -> {
        // azu27 第七輪：這次編輯的結果也存了一份、匯出那份的修改時間／拍攝日期沒保住，都要說
        val lines = ArrayList<String>()
        lines.add(r.exportedTo?.let { getString(R.string.azu_direct_rescued_to, it) } ?: getString(R.string.azu_direct_rescued))
        if (r.editedExported) lines.add(getString(R.string.azu_direct_rescued_edited_too))
        if (!r.exportTimeKept) lines.add(getString(R.string.azu_direct_export_time_lost, r.exportTimeLost.coerceAtLeast(1)))
        if (!r.exportTakenKept) lines.add(getString(R.string.azu_direct_export_taken_differs, r.exportTakenDiffers.coerceAtLeast(1)))
        lines.joinToString("\n")
    }
    // azu27 第七輪（Codex 第 9 項）：沒存成、內容放回去了，但修改時間放不回去：照實說（已經留紀錄，下次開 App 再試）
    r.putBack && !r.timeKept -> getString(R.string.azu_direct_put_back_time_not_kept)
    r.why == AzuSafeWrite.Why.TARGET_UNKNOWN -> getString(R.string.azu_direct_unknown_target)
    r.why == AzuSafeWrite.Why.TIME_UNKNOWN -> getString(R.string.azu_direct_time_unknown)
    r.why == AzuSafeWrite.Why.RESCUE_FULL -> getString(R.string.azu_direct_rescue_full)
    r.why == AzuSafeWrite.Why.BLOCKED -> getString(R.string.azu_direct_blocked)
    r.why == AzuSafeWrite.Why.DENIED -> getString(R.string.azu_direct_denied)
    // azu27 第七輪：App 裡存不下這張現在的樣子（寫入前版本、處理中紀錄）就不寫；等授權／準備的期間照片變了也不寫
    r.why == AzuSafeWrite.Why.NO_BEFORE || r.why == AzuSafeWrite.Why.NO_JOURNAL -> getString(R.string.azu_direct_no_room)
    r.why == AzuSafeWrite.Why.CHANGED -> getString(R.string.azu_direct_changed)
    else -> getString(R.string.image_editing_failed)
}

/**
 * AzuSafeWrite.replace／replaceViaSaf 回傳 FAILED 之後的提示（azu27 第七輪，Codex 第 17 項）：寫進既有檔那條走的是
 * 直接寫的同一套交易，沒寫成的原因記在 [stamp] 的 direct（內容放回去的這裡補掃一次）；沒記就是一般的失敗
 */
fun android.content.Context.azuReplaceFailMessage(path: String, stamp: AzuSafeWrite.Stamp?): String {
    val r = stamp?.direct ?: return getString(R.string.image_editing_failed)
    azuRescanAfterPutBack(path, r)
    return azuDirectFailMessage(r)
}

/**
 * azu27 第六輪（Codex 第 9 項，原則 5）：存好之後的提示。內容換過、該照「原本 + 1 秒」改修改時間卻沒改成（記憶卡這類不讓改），
 * 照實說，不說「已儲存」了事
 */
fun android.content.Context.azuSavedMessage(stamp: AzuSafeWrite.Stamp?, saved: Int = org.fossify.commons.R.string.file_saved): String =
    if (stamp != null && stamp.time > 0L && !stamp.applied) getString(R.string.azu_saved_time_not_kept) else getString(saved)

fun BaseSimpleActivity.launchResizeMultipleImagesDialog(paths: List<String>, callback: (() -> Unit)? = null) {
    ensureBackgroundThread {
        val imagePaths = mutableListOf<String>()
        val imageSizes = mutableListOf<Point>()
        for (path in paths) {
            val size = path.getImageResolution(this)
            if (size != null) {
                imagePaths.add(path)
                imageSizes.add(size)
            }
        }

        runOnUiThread {
            ResizeMultipleImagesDialog(this, imagePaths, imageSizes) {
                callback?.invoke()
            }
        }
    }
}

fun BaseSimpleActivity.launchResizeImageDialog(path: String, callback: (() -> Unit)? = null) {
    val originalSize = path.getImageResolution(this) ?: return
    ResizeWithPathDialog(this, originalSize, path) { newSize, newPath ->
        ensureBackgroundThread {
            val file = File(newPath)
            // Azu 相簿：新檔沿用原圖的時間；蓋掉已經存在的檔（同檔名縮小）是那個檔寫入前的時間再加 1 秒，Google 相簿才會換新圖。
            // azu27 第五輪（Codex 第 10 項）：由 AzuSafeWrite 在寫入鎖裡讀、算、改，[stamp] 記下實際用的（原本在這裡先算）
            val stamp = AzuSafeWrite.Stamp()
            val stamps = mapOf(file.absolutePath to stamp)
            try {
                resizeImage(path, newPath, newSize, stamp = stamp) { success ->
                    if (success) {
                        // azu27 第六輪（Codex 第 9 項）：修改時間沒改成要照實說
                        toast(azuSavedMessage(stamp))

                        val paths = arrayListOf(file.absolutePath)
                        rescanPathsAndUpdateLastModified(paths, stamps) {
                            runOnUiThread {
                                callback?.invoke()
                            }
                        }
                    } else if (stamp.direct == null && !stamp.pending) {
                        // 有記原因的（stamp.direct）、待確認的（stamp.pending，azu27 第十七輪）resizeImage 已經說過了
                        toast(R.string.image_editing_failed)
                    }
                }
            } catch (e: OutOfMemoryError) {
                toast(org.fossify.commons.R.string.out_of_memory_error)
            } catch (e: Exception) {
                showErrorToast(e)
            }
        }
    }
}

/**
 * [quiet]：批次縮圖時不要每張不支援的都跳提示（最後會統一說幾張失敗）。
 * [stamp]：存好之後實際用的修改時間（azu27 第五輪 Codex 第 10 項，見 AzuSafeWrite.Stamp），之後補時間用 AzuSafeWrite.restamp
 */
fun BaseSimpleActivity.resizeImage(
    oldPath: String, newPath: String, size: Point, quiet: Boolean = false, stamp: AzuSafeWrite.Stamp? = null, callback: (success: Boolean) -> Unit
) {
    // azu27 第七輪（Codex 第 16 項）：整個操作在這兩張照片的操作鎖裡做（見 saveRotatedImageToFile、AzuPhotoOp）；
    // 還沒拿鎖就拿了再進來一次。要等授權的那條（azuDirectWrite）等的時候不佔鎖，回來再核對 [seen]
    val photos = listOf(oldPath, newPath)
    if (!AzuPhotoOp.holds(photos)) {
        AzuPhotoOp.run(photos) { resizeImage(oldPath, newPath, size, quiet, stamp, callback) }
        return
    }
    // azu27 第十二輪：記版本之前先補上一次欠的修改時間（跟編輯頁同一個根因，見 AzuPhotoOp.baselineForSave）
    val seen = AzuPhotoOp.versionForWrite(newPath)
    // Azu 相簿：要寫的檔存不回它的格式（HEIC、AVIF、GIF、會動的圖…）不縮：寫回去會變成 JPG 內容配錯的副檔名、動畫只剩一格
    // （縮成另一個新的 .jpg／.png 檔不受影響，原檔不動）
    if (!AzuSafeWrite.canRewriteInPlace(newPath)) {
        if (!quiet) toast(R.string.azu_resize_unsupported)
        callback(false)
        return
    }
    // azu27 審查（Codex 第 5 項）：原圖的 EXIF 讀不到（出錯，不是本來就沒有）就不縮，原檔不動
    val oldExif = when (val read = AzuKeepDates.readExif(this, oldPath)) {
        is AzuKeepDates.ExifRead.Ok -> read.exif
        AzuKeepDates.ExifRead.Failed -> {
            if (!quiet) toast(R.string.azu_edit_keep_date_failed)
            callback(false)
            return
        }
    }

    val newBitmap = Glide.with(applicationContext).asBitmap().load(oldPath).submit(size.x, size.y).get()

    val newFile = File(newPath)
    // Azu 相簿（12/25）：寫檔前記下拍攝時間，寫好了才 commit，掃描完放回同一個值；
    // 只有同檔名縮小記它自己的，另存（新檔、或蓋掉別張已經存在的檔）內容是原圖的，記原圖的值
    // azu27 審查（Codex 第 7 項）：Android 8～10 重試過還是查不到原本的值就不縮（掃描後放不回去），原檔不動
    val takenOp = org.fossify.commons.helpers.AzuTakenKeep.startOrNull(this, newPath, from = if (newPath == oldPath) newPath else oldPath)
    if (takenOp == null) {
        if (!quiet) toast(getString(org.fossify.commons.R.string.azu_taken_unknown_skipped, 1))
        callback(false)
        return
    }
    // azu27 審查（Codex 第 15 項）：縮成另一個檔的，App 日期表要跟著原圖（寫檔前先讀原圖的紀錄）
    val sourceApp = if (newPath == oldPath) null else AzuDateTakenKeep.appTakenOf(this, oldPath)
    // azu27 第九輪（實測發現的舊問題①）：這次才新建的原圖備份；沒縮成、照片確定沒被動到就撤掉（見 saveRotatedImageToFile）
    val freshBackup = AzuOriginals.Fresh()
    // azu27 第十六輪（Codex 抽查第十五輪 A1）：待確認——不照成功收尾，這次新建的原圖備份也不撤（不走 done），批次也要說
    val pending: () -> Unit = {
        org.fossify.commons.helpers.AzuTakenKeep.forget(newPath, takenOp)
        // azu27 第十七輪（Codex 抽查第十六輪 B1、B2）：記在 stamp 上，上層才分得出「待確認」和「失敗」——原本單張縮圖說完待確認
        // 又跳一次「編輯失敗」、批次算進失敗張數。批次（quiet）不一張一張跳，最後統一說一次
        stamp?.pending = true
        if (!quiet) toast(R.string.azu_save_pending, android.widget.Toast.LENGTH_LONG)
        callback(false)
    }
    val done: (Boolean) -> Unit = { ok ->
        // azu27 第九輪（實測發現的舊問題①）：沒縮成——這次才新建的原圖備份，照片確定沒被動到就撤掉
        if (!ok) AzuOriginals.dropFresh(this, newPath, freshBackup)
        if (ok) {
            org.fossify.commons.helpers.AzuTakenKeep.commit(newPath, takenOp)
            if (newPath != oldPath) ensureBackgroundThread { AzuDateTakenKeep.afterSaveAs(this, oldPath, newPath, sourceApp) }
        } else {
            // azu27 第七輪（Codex 第 16 項）：只拿掉這次操作自己登記的
            org.fossify.commons.helpers.AzuTakenKeep.forget(newPath, takenOp)
        }
        callback(ok)
    }
    // azu27 第七輪（Codex 第 17 項）：寫進既有檔那條（AzuSafeWrite.replace）沒寫成，原因記在 stamp.direct：內容放回去的補掃一次、
    // 照原因說（批次只說寫壞了放不回去的，其他最後統一說幾張失敗）
    val replaceFailed: () -> Unit = {
        val r = stamp?.direct
        if (r != null) {
            azuRescanAfterPutBack(newPath, r)
            if (!quiet || r.direct == AzuSafeWrite.Direct.RESCUED) toast(azuDirectFailMessage(r), android.widget.Toast.LENGTH_LONG)
        }
        done(false)
    }
    // Azu 相簿：要蓋掉已經存在的檔案（同檔名縮小、多張一起縮）先備份到 App 裡，之後可以「復原成原始照片」；備份失敗就不縮
    // azu27 第五輪（Codex 第 7 項）：Android 8～10 查不到要蓋掉的那張現在的拍攝時間也不縮（日後復原放不回去）
    val backup = if (newFile.exists()) AzuOriginals.backupOrWhy(this, newPath, fresh = freshBackup) else AzuOriginals.Backup.DONE
    if (backup != AzuOriginals.Backup.DONE) {
        if (backup == AzuOriginals.Backup.DATE_UNKNOWN) toast(getString(org.fossify.commons.R.string.azu_taken_unknown_skipped, 1))
        else toast(R.string.azu_backup_failed)
        done(false)
        return
    }
    val (format, quality) = AzuSafeWrite.formatFor(newPath, File(oldPath))
    // 新檔沿用原圖的時間；蓋掉已經存在的檔是那個檔寫入前的 + 1 秒，由 AzuSafeWrite 在寫入鎖裡算、改，記到 [stamp]
    val sourceTime = File(oldPath).lastModified()
    // 先寫暫存檔、抄好 EXIF、確認打得開才換上；中途閃退或沒電原檔還是完整的
    when (AzuSafeWrite.replace(newFile, prepare = { tmp -> AzuKeepDates.writeExif(this, oldExif, tmp.path) }, newFileTime = sourceTime, stamp = stamp) {
        newBitmap.compress(format, quality, it)
    }) {
        AzuSafeWrite.Result.OK -> done(true)
        AzuSafeWrite.Result.FAILED -> replaceFailed()
        AzuSafeWrite.Result.PENDING -> pending()
        AzuSafeWrite.Result.NO_DIRECT_ACCESS -> when (
            // 記憶卡：一樣先寫暫存檔再用 renameDocument 換上；換不上才照原本的方式寫（已先備份）
            AzuSafeWrite.replaceViaSaf(this, newFile, prepare = { tmp -> AzuKeepDates.writeExif(this, oldExif, tmp) }, newFileTime = sourceTime, stamp = stamp) {
                newBitmap.compress(format, quality, it)
            }
        ) {
            AzuSafeWrite.Result.OK -> done(true)
            AzuSafeWrite.Result.FAILED -> replaceFailed()
            AzuSafeWrite.Result.PENDING -> pending()
            AzuSafeWrite.Result.NO_DIRECT_ACCESS -> {
                // 只能直接打開目標檔寫（已先備份）。azu27 審查（Codex 第 4、5 項）：先在 App 的暫存區壓好、抄好 EXIF（失敗就停）、
                // 確認解得開，才整份抄過去。azu27 第六輪（原則 4、5）：先問寫入授權（拒絕也會回來），拿到了才在這張的寫入鎖裡
                // 存寫入前版本、記紀錄、打開、寫、讀回比對、改時間（見 azuDirectWrite）
                azuDirectWrite(
                    newPath, sourceTime, stamp,
                    seen = seen, takenOp = takenOp,
                    prepare = { tmp -> AzuKeepDates.writeExif(this, oldExif, tmp.path) },
                    write = { newBitmap.compress(format, quality, it) },
                ) { r ->
                    // 寫壞了放不回去：批次（quiet）也要說（寫入前的版本在哪）
                    if (!r.ok && (!quiet || r.direct == AzuSafeWrite.Direct.RESCUED)) toast(azuDirectFailMessage(r), android.widget.Toast.LENGTH_LONG)
                    done(r.ok)
                }
            }
        }
    }
}

/**
 * 縮小存好之後：修改時間 AzuSafeWrite 在寫入鎖裡已經改好（[stamps] 記下每張實際用的），這裡把媒體庫的也改成一樣，
 * 掃完再補一次（記憶卡上檔案時間改不了時，掃描會照檔案時間把媒體庫寫成今天）。
 * azu27 第五輪（Codex 第 10 項）：那張之後又被寫過就不改（見 AzuSafeWrite.restamp），不會把舊的時間蓋回去
 */
fun BaseSimpleActivity.rescanPathsAndUpdateLastModified(paths: ArrayList<String>, stamps: Map<String, AzuSafeWrite.Stamp>, callback: () -> Unit) {
    // Azu 相簿（12/25）：不再跑 fixDateTaken；拍攝時間在 resizeImage 寫檔前記好，rescanPaths 掃完放回去
    val keep = config.keepLastModified
    if (keep) paths.forEach { path -> AzuSafeWrite.restamp(path, stamps[path]) { t -> updateLastModified(path, t) } }
    rescanPaths(paths) {
        if (keep) paths.forEach { path -> AzuSafeWrite.restamp(path, stamps[path]) { t -> AzuKeepDates.afterRescan(this, path, t) } }
        callback()
    }
}

fun saveFile(path: String, bitmap: Bitmap, out: FileOutputStream, degrees: Int) {
    val matrix = Matrix()
    matrix.postRotate(degrees.toFloat())
    val bmp = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    bmp.compress(path.getCompressionFormat(), 90, out)
}

fun Activity.getShortcutImage(tmb: String, drawable: Drawable, callback: () -> Unit) {
    ensureBackgroundThread {
        val options = RequestOptions()
            .format(DecodeFormat.PREFER_ARGB_8888)
            .skipMemoryCache(true)
            .diskCacheStrategy(DiskCacheStrategy.NONE)
            .fitCenter()

        val size = resources.getDimension(org.fossify.commons.R.dimen.shortcut_size).toInt()
        val builder = Glide.with(this)
            .asDrawable()
            .load(tmb)
            .apply(options)
            .centerCrop()
            .into(size, size)

        try {
            (drawable as LayerDrawable).setDrawableByLayerId(R.id.shortcut_image, builder.get())
        } catch (e: Exception) {
        }

        runOnUiThread {
            callback()
        }
    }
}

fun Activity.showFileOnMap(path: String) {
    val exif = try {
        if (path.startsWith("content://")) {
            ExifInterface(contentResolver.openInputStream(path.toUri())!!)
        } else {
            ExifInterface(path)
        }
    } catch (e: Exception) {
        showErrorToast(e)
        return
    }

    val latLon = FloatArray(2)
    if (exif.getLatLong(latLon)) {
        showLocationOnMap("${latLon[0]}, ${latLon[1]}")
    } else {
        toast(R.string.unknown_location)
    }
}

fun Activity.handleExcludedFolderPasswordProtection(callback: () -> Unit) {
    if (config.isExcludedPasswordProtectionOn) {
        SecurityDialog(this, config.excludedPasswordHash, config.excludedProtectionType) { _, _, success ->
            if (success) {
                callback()
            }
        }
    } else {
        callback()
    }
}

fun Activity.openRecycleBin() {
    Intent(this, MediaActivity::class.java).apply {
        putExtra(DIRECTORY, RECYCLE_BIN)
        startActivity(this)
    }
}

fun BaseSimpleActivity.writeBitmapToCache(
    source: Uri,
    bitmap: Bitmap,
    callback: (path: String?) -> Unit
) {
    val bytes = ByteArrayOutputStream()
    bitmap.compress(CompressFormat.PNG, 0, bytes)

    val folder = File(cacheDir, TEMP_FOLDER_NAME)
    if (!folder.exists()) {
        if (!folder.mkdir()) {
            callback(null)
            return
        }
    }

    val filename = applicationContext.getFilenameFromContentUri(source)
        ?: "tmp-${System.currentTimeMillis()}.jpg"
    val newPath = "$folder/$filename"
    val fileDirItem = FileDirItem(newPath, filename)
    getFileOutputStream(fileDirItem, true) {
        if (it != null) {
            try {
                it.write(bytes.toByteArray())
                callback(newPath)
            } catch (_: Exception) {
                callback(null)
            } finally {
                it.close()
            }
        } else {
            callback(null)
        }
    }
}

fun BaseSimpleActivity.ensureWritablePath(
    targetPath: String,
    confirmOverwrite: Boolean = true,
    onCancel: (() -> Unit)? = null,
    callback: (String) -> Unit,
) {
    fun proceedAfterGrants() {
        handleSAFDialogSdk30(targetPath) { granted ->
            if (!granted) {
                onCancel?.invoke()
                return@handleSAFDialogSdk30
            }
            callback(targetPath)
        }
    }

    fun requestGrantsThenProceed() {
        if (isRPlus() && !isExternalStorageManager()) {
            // azu27 第九輪（實測發現的舊問題③）：原本不管目標在不在都送系統寫入請求，媒體庫查不到就拿編號 0 的網址去問——
            // 另存成新檔名時，系統確認框問的是一筆不存在的東西（框裡沒有縮圖、沒有檔名）。建立新檔和覆寫舊檔分開：
            // 目標不在（建立新檔）不問；在，只問媒體庫裡真的查得到的那一筆，查不到也不問（AzuWriteAsk.beforeSaveTo）
            val exists = getDoesFilePathExist(targetPath)
            val found = if (exists) AzuWriteAsk.look(this, listOf(targetPath)).firstOrNull()?.uri else null
            val ask = AzuWriteAsk.beforeSaveTo(android.os.Build.VERSION.SDK_INT, isExternalStorageManager(), exists, found)
            if (ask.isEmpty()) {
                proceedAfterGrants()
            } else {
                updateSDK30Uris(ask) { success ->
                    if (success) proceedAfterGrants() else onCancel?.invoke()
                }
            }
        } else {
            proceedAfterGrants()
        }
    }

    if (confirmOverwrite && getDoesFilePathExist(targetPath)) {
        val title = String.format(
            getString(org.fossify.commons.R.string.file_already_exists_overwrite),
            targetPath.getFilenameFromPath()
        )
        ConfirmationDialog(this, title) {
            requestGrantsThenProceed()
        }
    } else {
        requestGrantsThenProceed()
    }
}

fun Activity.proposeNewFilePath(uri: Uri): Pair<String, Boolean> {
    var newPath = applicationContext.getRealPathFromURI(uri) ?: ""
    if (newPath.startsWith("/mnt/")) {
        newPath = ""
    }

    var shouldAppendFilename = true
    if (newPath.isEmpty()) {
        val filename = applicationContext.getFilenameFromContentUri(uri) ?: ""
        if (filename.isNotEmpty()) {
            val path = if (intent.extras?.containsKey(REAL_FILE_PATH) == true) {
                intent.getStringExtra(REAL_FILE_PATH)?.getParentPath()
            } else {
                internalStoragePath
            }
            newPath = "$path/$filename"
            shouldAppendFilename = false
        }
    }

    if (newPath.isEmpty()) {
        newPath = "$internalStoragePath/${getCurrentFormattedDateTime()}.${
            uri.toString().getFilenameExtension()
        }"
        shouldAppendFilename = false
    }

    return Pair(newPath, shouldAppendFilename)
}
