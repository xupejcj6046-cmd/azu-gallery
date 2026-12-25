package org.fossify.gallery.extensions

import android.app.Activity
import android.content.ContentProviderOperation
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
import org.fossify.gallery.azu.AzuSafeWrite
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
 * Azu 相簿（12/25，azu27 審查第 5 項）：callback 多帶「來源 → 實際目的路徑」（保留兩者改過名的是新名字，跳過和失敗的不在裡面），
 * 拍攝日期、收藏、標籤、掃描都用這份（交給 AzuDateTakenKeep.afterCopyMove），不要再用「目的資料夾/原檔名」猜。
 * azu27 審查（Claude 第 1 項）：再多帶 [sourceDates]：動作前在背景讀好的來源 App 日期表紀錄（見 AzuDateTakenKeep.readAppDates）。
 */
fun BaseSimpleActivity.tryCopyMoveFilesTo(
    fileDirItems: ArrayList<FileDirItem>, isCopyOperation: Boolean,
    callback: (destinationPath: String, results: List<Pair<String, String>>, sourceDates: Map<String, Long?>?) -> Unit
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
                            // 收藏、標籤、日期留在原檔，目的檔抄一份日期；真的搬走的才交給呼叫的地方當搬移處理
                            val (moved, copied) = AzuDateTakenKeep.splitKept(results, keptSources)
                            if (copied.isNotEmpty()) AzuDateTakenKeep.afterCopyMove(applicationContext, copied, isCopy = true, sourceDates)
                            callback(dest, moved, sourceDates)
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
                deleteDBPath(fileDirItem.path)
                runOnUiThread {
                    callback?.invoke(it)
                }
            }
        } else {
            callback?.invoke(it)
        }
    }
}

fun BaseSimpleActivity.movePathsInRecycleBin(paths: ArrayList<String>, callback: ((wasSuccess: Boolean) -> Unit)?) {
    ensureBackgroundThread {
        var pathsCnt = paths.size
        val OTGPath = config.OTGPath
        // Azu 相簿（12/25）：先記下拍攝時間（丟進去之後原檔那筆會被刪），還原時放回同一個值，見 AzuTrashTaken。
        // 媒體庫原本是 NULL 也記（還原後維持 NULL）；App 日期表的值一起記。
        // azu27 審查（Claude 第 2 項）：App 日期表原路徑那筆不在這裡刪（原檔還沒刪，系統刪除確認按取消的話照片還在、日期卻沒了）；
        // 原檔確定刪掉了才由呼叫的畫面清（見 azuForgetAppDatesOfGone）
        val takenBefore = org.fossify.commons.helpers.AzuTakenKeep.queryRows(applicationContext, paths)
        val takenToSave = HashMap<String, org.fossify.gallery.azu.AzuTrashTaken.Saved>()
        var keepFailed = 0
        var unknownTaken = 0
        fun saved(source: String) = org.fossify.gallery.azu.AzuTrashTaken.Saved(
            takenBefore.taken(source).takeIf { it is org.fossify.commons.helpers.AzuTakenKeep.Taken.Value || it == org.fossify.commons.helpers.AzuTakenKeep.Taken.Null },
            try {
                dateTakensDB.getDateTakenOf(source)?.taken
            } catch (e: Exception) {
                null
            }
        )

        for (source in paths) {
            // azu27 審查（Codex 第 7 項）：Android 8～10 重試過還是查不到原本的拍攝時間，還原時就放不回去：這一張不丟（原檔不動）
            if (org.fossify.commons.helpers.AzuTakenKeep.mustStop(takenBefore.taken(source))) {
                unknownTaken++
                continue
            }
            if (OTGPath.isNotEmpty() && source.startsWith(OTGPath)) {
                val destination = "$recycleBinPath/$source"
                // azu27 審查（Codex 第 9、10 項，Claude 第 5 項）：每一張在回收桶的鎖裡做完，跟自動清理、補建、還原錯開
                val error: Exception? = org.fossify.gallery.azu.AzuTrashLock.withLock {
                    var inputStream: InputStream? = null
                    var out: OutputStream? = null
                    var created = false
                    var recorded = false
                    try {
                        // 回收桶裡同一路徑的舊檔移不開，就不放這一張（不准蓋掉舊檔）
                        if (!azuKeepOlderRecycleBinCopy(File(destination))) {
                            keepFailed++
                            return@withLock null
                        }
                        val fileDocument = getSomeDocumentFile(source)
                        inputStream = applicationContext.contentResolver.openInputStream(fileDocument?.uri!!)
                        out = getFileOutputStreamSync(destination, source.getMimeType())
                        created = out != null

                        var copiedSize = 0L
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var bytes = inputStream!!.read(buffer)
                        while (bytes >= 0) {
                            out!!.write(buffer, 0, bytes)
                            copiedSize += bytes
                            bytes = inputStream.read(buffer)
                        }

                        out?.flush()
                        // Azu 相簿：回收桶那份改成原檔的修改時間，還原時才會回到原本的日期
                        out?.close()
                        out = null
                        val sourceTime = fileDocument.lastModified()
                        if (sourceTime > 0L) File(destination).setLastModified(sourceTime)

                        if (fileDocument.getItemSize(true) == copiedSize && getDoesFilePathExist(destination)) {
                            val deletedTs = System.currentTimeMillis()
                            mediaDB.updateDeleted("$RECYCLE_BIN$source", deletedTs, source)
                            recorded = true
                            takenToSave[destination] = saved(source)
                            azuEnsureTrashRow(File(destination), source, deletedTs, takenToSave[destination])
                            pathsCnt--
                        } else if (created) {
                            // 沒抄完整的半份不能留在回收桶（之後會被補建紀錄，還原出一張壞圖）
                            File(destination).delete()
                        }
                        null
                    } catch (e: Exception) {
                        try { out?.close() } catch (_: Exception) {}
                        out = null
                        if (created && !recorded) File(destination).delete()
                        e
                    } finally {
                        inputStream?.close()
                        out?.close()
                    }
                }
                if (error != null) {
                    showErrorToast(error)
                    org.fossify.gallery.azu.AzuTrashTaken.saveAll(this, takenToSave)
                    // Azu 相簿：出錯也要回呼，不然呼叫的畫面會一直等（「整理」的按鈕會卡住）
                    callback?.invoke(false)
                    return@ensureBackgroundThread
                }
            } else {
                val file = File(source)
                val internalFile = File(recycleBinPath, source)
                val lastModified = file.lastModified()
                val error: Exception? = org.fossify.gallery.azu.AzuTrashLock.withLock {
                    // 回收桶裡同一路徑的舊檔移不開，就不放這一張（不准蓋掉舊檔）
                    if (!azuKeepOlderRecycleBinCopy(internalFile)) {
                        keepFailed++
                        return@withLock null
                    }
                    try {
                        // 不准蓋掉（上面已經把舊檔移開；還在就是有別的東西，寧可失敗）
                        val copied = try {
                            file.copyRecursively(internalFile, false)
                        } catch (e: Exception) {
                            // 抄到一半失敗（空間不夠…）：半份刪掉，不然之後會被補建紀錄
                            if (e !is FileAlreadyExistsException) internalFile.takeIf { it.isFile }?.delete()
                            throw e
                        }
                        if (copied) {
                            val deletedTs = System.currentTimeMillis()
                            mediaDB.updateDeleted("$RECYCLE_BIN$source", deletedTs, source)
                            takenToSave[internalFile.path] = saved(source)
                            pathsCnt--

                            if (config.keepLastModified && lastModified != 0L) {
                                internalFile.setLastModified(lastModified)
                            }
                            // 修改時間設好之後再補建（補建的紀錄從檔案讀修改時間、大小）
                            if (internalFile.isFile) azuEnsureTrashRow(internalFile, source, deletedTs, takenToSave[internalFile.path])
                        }
                        null
                    } catch (e: Exception) {
                        e
                    }
                }
                if (error != null) {
                    showErrorToast(error)
                    org.fossify.gallery.azu.AzuTrashTaken.saveAll(this, takenToSave)
                    callback?.invoke(false)
                    return@ensureBackgroundThread
                }
            }
        }
        org.fossify.gallery.azu.AzuTrashTaken.saveAll(this, takenToSave)
        if (keepFailed > 0) toast(getString(R.string.azu_bin_keep_old_failed, keepFailed))
        if (unknownTaken > 0) toast(getString(org.fossify.commons.R.string.azu_taken_unknown_skipped, unknownTaken))
        callback?.invoke(pathsCnt == 0)
    }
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
 * azu27 審查（Codex 第 9 項）：回傳這個路徑現在空不空得出來；舊檔改名失敗（例如檔名太長）回傳 false，
 * 呼叫的地方就不放這一張（原本照樣用覆蓋模式抄進去，舊的那張就沒了）。要在 [org.fossify.gallery.azu.AzuTrashLock] 裡呼叫。
 */
private fun BaseSimpleActivity.azuKeepOlderRecycleBinCopy(trashFile: File): Boolean {
    return when (val room = org.fossify.gallery.azu.AzuTrashLock.makeRoom(trashFile, { getAlternativeFile(it) })) {
        org.fossify.gallery.azu.AzuTrashLock.Room.Free -> true
        org.fossify.gallery.azu.AzuTrashLock.Room.Blocked -> false
        is org.fossify.gallery.azu.AzuTrashLock.Room.Moved -> {
            val renamed = room.to
            try {
                org.fossify.gallery.azu.AzuTrashTaken.move(this, trashFile.path, renamed.path)
                val oldDbPath = RECYCLE_BIN + trashFile.absolutePath.removePrefix(recycleBinPath)
                val newDbPath = RECYCLE_BIN + renamed.absolutePath.removePrefix(recycleBinPath)
                mediaDB.azuRenameDeleted(oldDbPath, renamed.name, newDbPath)
            } catch (_: Exception) {
            }
            true
        }
    }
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
        for (source in paths) {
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

            val isShowingSAF = handleSAFDialog(destination) {}
            if (isShowingSAF) {
                return@ensureBackgroundThread
            }

            val isShowingSAFSdk30 = handleSAFDialogSdk30(destination) {}
            if (isShowingSAFSdk30) {
                return@ensureBackgroundThread
            }

            val error: Exception? = org.fossify.gallery.azu.AzuTrashLock.withLock {
                if (!File(source).isFile) {
                    // 已經被別的動作還原、清掉了
                    failed++
                    return@withLock null
                }
                if (getDoesFilePathExist(destination)) {
                    val newFile = getAlternativeFile(File(destination))
                    destination = newFile.path
                }

                var inputStream: InputStream? = null
                var out: OutputStream? = null
                var created = false
                try {
                    out = azuNewFileOutputStreamSync(destination, source.getMimeType())
                    created = out != null
                    inputStream = getFileInputStreamSync(source)

                    var copiedSize = 0L
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var bytes = inputStream!!.read(buffer)
                    while (bytes >= 0) {
                        out!!.write(buffer, 0, bytes)
                        copiedSize += bytes
                        bytes = inputStream.read(buffer)
                    }

                    out?.flush()

                    // Azu 相簿：先關檔再把日期改回原本的（不然關檔時日期又會變成「現在」，還原後的照片會排到最新）
                    inputStream.close()
                    out?.close()
                    out = null
                    val azuComplete = File(source).length() == copiedSize
                    if (!azuComplete) {
                        // 沒放完整的半份不能留在原資料夾（看起來像一張壞掉的照片）；回收桶那份不動
                        azuDeletePartialRestore(destination)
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
                    // Azu 相簿（12/25，azu27 審查第 9 項）：丟進來時記的拍攝時間先讀不刪；整份放回去（長度一樣）才登記到實際放回的路徑，
                    // 掃描完放回同一個值、讀回確認了才刪記錄（沒記過就照系統掃描）
                    val azuSaved = org.fossify.gallery.azu.AzuTrashTaken.peek(this, source)
                    if (azuSaved != null) {
                        azuSaved.store?.let { org.fossify.commons.helpers.AzuTakenKeep.keepCommitted(destination, it) }
                        org.fossify.gallery.azu.AzuDateTakenKeep.applyAppEntry(
                            this, destination,
                            azuSaved.app?.let { org.fossify.gallery.azu.AzuDateTakenKeep.AppEntry.Put(it) } ?: org.fossify.gallery.azu.AzuDateTakenKeep.AppEntry.Delete
                        )
                        azuToVerify.add(Triple(source, destination, azuSaved))
                    }
                    // Azu 相簿：確定整份放回去了（大小一樣、讀得到）才刪回收桶那份；
                    // 原本留著不刪，回收桶畫面看不到、也不會被自動清掉，越積越多
                    org.fossify.gallery.azu.AzuRestore.removeTrashCopy(File(source), File(recycleBinPath), copiedSize, File(destination))
                    null
                } catch (e: Exception) {
                    try { out?.close() } catch (_: Exception) {}
                    out = null
                    if (created && destination !in newPaths) azuDeletePartialRestore(destination)
                    failed++
                    e
                } finally {
                    inputStream?.close()
                    out?.close()
                }
            }
            if (error != null) showErrorToast(error)
        }

        val failedCount = failed
        runOnUiThread {
            callback(failedCount)
        }

        // Azu 相簿（12/25）：不再跑 fixDateTaken（照手機時區重算，Android 9 會差 8 小時）；拍攝時間由 rescanPaths 放回丟進來前的值
        rescanPaths(newPaths) {
            ensureBackgroundThread {
                azuOriginalTimes.forEach { (path, time) -> AzuKeepDates.afterRestoreRescan(this, path, time) }
                azuToVerify.forEach { (trashPath, destination, saved) ->
                    val store = saved.store
                    if (store == null || org.fossify.commons.helpers.AzuTakenKeep.settled(this, destination, store)) {
                        org.fossify.gallery.azu.AzuTrashTaken.remove(this, trashPath)
                    } else {
                        android.util.Log.w("AzuTakenKeep", "回收桶還原：$destination 的拍攝時間讀回跟記的（$store）不一樣，記錄先留著")
                    }
                }
            }
        }
    }
}

/** 還原沒放完整的半份（我們自己剛建的新檔）刪掉；記憶卡這類不能直接刪的走系統文件介面 */
private fun BaseSimpleActivity.azuDeletePartialRestore(path: String) {
    try {
        val f = File(path)
        if (f.exists() && !f.delete() && f.exists()) tryFastDocumentDelete(path, false)
    } catch (ignored: Exception) {
    }
}

fun BaseSimpleActivity.emptyTheRecycleBin(callback: (() -> Unit)? = null) {
    azuEmptyTheRecycleBin { callback?.invoke() }
}

/**
 * azu27 審查（Codex 第 11 項）：清空回收桶逐檔確認，只清掉真的刪掉的那些的紀錄（資料庫那一筆、記的拍攝時間）；
 * 有刪不掉的：那些的紀錄都留著（下次還看得到、還原得回來），跳「有幾個刪不掉」。[callback]（背景執行緒）帶刪不掉的數量。
 */
private fun BaseSimpleActivity.azuEmptyTheRecycleBin(callback: (left: Int) -> Unit) {
    ensureBackgroundThread {
        try {
            val left = org.fossify.gallery.azu.AzuTrashLock.withLock {
                val rows = mediaDB.getDeletedMedia()
                // Azu 相簿（12/25）：回收桶資料夾就是 filesDir，原本整個刪掉會連原圖備份（復原成原始照片用的）一起刪；只刪回收桶根
                val left = org.fossify.gallery.azu.AzuTrashAdopt.emptyBin(recycleBin, org.fossify.gallery.azu.AzuTrashAdopt.roots(rows.map { it.path }))
                if (left.isEmpty()) {
                    mediaDB.clearRecycleBin()
                    directoryDB.deleteRecycleBin()
                    org.fossify.gallery.azu.AzuTrashTaken.clear(this)
                } else {
                    val bin = recycleBinPath
                    rows.forEach { row ->
                        if (!File(row.path.replaceFirst(RECYCLE_BIN, bin)).exists()) mediaDB.deleteMediumPath(row.path)
                    }
                    org.fossify.gallery.azu.AzuTrashTaken.removeMissing(this)
                }
                left.size
            }
            if (left == 0) toast(org.fossify.commons.R.string.recycle_bin_emptied)
            else toast(getString(R.string.azu_empty_bin_partial, left))
            callback(left)
        } catch (e: Exception) {
            toast(org.fossify.commons.R.string.unknown_error_occurred)
        }
    }
}

fun BaseSimpleActivity.emptyAndDisableTheRecycleBin(callback: () -> Unit) {
    ensureBackgroundThread {
        azuEmptyTheRecycleBin { left ->
            // 有刪不掉的就先不關回收桶（關了那些照片就看不到、救不回來）
            if (left == 0) config.useRecycleBin = false
            callback()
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
    val BATCH_SIZE = 50
    if (showToasts && !hasRescanned) {
        toast(R.string.fixing)
    }

    val pathsToRescan = ArrayList<String>()
    try {
        var didUpdateFile = false
        val operations = ArrayList<ContentProviderOperation>()

        ensureBackgroundThread {
            // Azu 相簿（12/25）：使用者要照 EXIF 重算，之前動作記下的拍攝時間不准在之後的掃描又放回去
            org.fossify.commons.helpers.AzuTakenKeep.forget(paths)
            // azu27 審查（Codex 第 3 項）：原圖備份時記的日期也作廢（之後「復原成原始照片」不會把修好的日期改回去）
            org.fossify.gallery.azu.AzuOriginals.forgetDates(this, paths)
            // azu27 審查（Codex 第 2 項）：Android 11 以上不送出改媒體庫拍攝時間的請求（使用者規定；系統本來也會忽略），
            // 只改 App 自己的日期表（相簿顯示、排序用的）
            val writeStore = org.fossify.commons.helpers.AzuTakenKeep.mayWriteTaken()
            val dateTakens = ArrayList<DateTaken>()

            for (path in paths) {
                try {
                    // Azu 相簿：EXIF 有寫時區就照那個時區算（原本一律用手機時區，跨時區拍的照片拍攝時間會被改掉），見 AzuDateTaken
                    val exif = ExifInterface(path)
                    val original = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                    val dateTime: String = original ?: exif.getAttribute(ExifInterface.TAG_DATETIME) ?: continue
                    val offset = exif.getAttribute(if (original != null) ExifInterface.TAG_OFFSET_TIME_ORIGINAL else ExifInterface.TAG_OFFSET_TIME)

                    // sample dates: 2015-07-26T14:55:23, 2018:09:05 15:09:05
                    val timestamp = org.fossify.gallery.azu.AzuDateTaken.parse(dateTime, offset) ?: continue

                    if (writeStore) {
                        val uri = getFileUri(path)
                        ContentProviderOperation.newUpdate(uri).apply {
                            val selection = "${Images.Media.DATA} = ?"
                            val selectionArgs = arrayOf(path)
                            withSelection(selection, selectionArgs)
                            withValue(Images.Media.DATE_TAKEN, timestamp)
                            operations.add(build())
                        }

                        if (operations.size % BATCH_SIZE == 0) {
                            contentResolver.applyBatch(MediaStore.AUTHORITY, operations)
                            operations.clear()
                        }
                    }

                    mediaDB.updateFavoriteDateTaken(path, timestamp)
                    didUpdateFile = true

                    val dateTaken = DateTaken(
                        null,
                        path,
                        path.getFilenameFromPath(),
                        path.getParentPath(),
                        timestamp,
                        (System.currentTimeMillis() / 1000).toInt(),
                        File(path).lastModified()
                    )
                    dateTakens.add(dateTaken)
                    if (!hasRescanned && getFileDateTaken(path) == 0L) {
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

            if (writeStore && operations.isNotEmpty()) {
                contentResolver.applyBatch(MediaStore.AUTHORITY, operations)
            }

            if (hasRescanned || pathsToRescan.isEmpty()) {
                if (dateTakens.isNotEmpty()) {
                    dateTakensDB.insertAll(dateTakens)
                }

                runOnUiThread {
                    if (showToasts) {
                        toast(if (didUpdateFile) R.string.dates_fixed_successfully else org.fossify.commons.R.string.unknown_error_occurred)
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
    callback: () -> Unit
) {
    var newDegrees = degrees
    if (newDegrees < 0) {
        newDegrees += 360
    }

    if (oldPath == newPath && oldPath.isJpg()) {
        if (tryRotateByExif(oldPath, newDegrees, showToasts, callback)) {
            return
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
    // 存好的檔要用的修改時間：新檔照原圖的；蓋掉已經存在的檔（原地旋轉）是再加 1 秒，Google 相簿才會換新圖
    // azu27 審查（Codex 第 16 項）：蓋掉的是別張已經存在的檔時，用那個檔自己的時間 + 1 秒（不是原圖的），跟 AzuSafeWrite 同一個算法
    val savedTime = AzuMediaDates.afterSave(File(newPath).exists(), File(newPath).lastModified(), oldLastModified)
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
        if (File(newPath).exists() && !AzuOriginals.backup(this, newPath)) {
            org.fossify.commons.helpers.AzuTakenKeep.forget(listOf(newPath))
            if (showToasts) toast(R.string.azu_backup_failed)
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
        }) { write(it) }
        if (result == AzuSafeWrite.Result.NO_DIRECT_ACCESS) {
            // 記憶卡這類只能走系統文件介面的位置：一樣先寫暫存檔再用 renameDocument 換上
            result = AzuSafeWrite.replaceViaSaf(this, File(newPath), prepare = { tmp ->
                if (copyJpg) {
                    AzuKeepDates.rotateKeepingDates(tmp) { saveImageRotation(it, newDegrees) }
                } else {
                    AzuKeepDates.writeExif(this, oldExif, tmp)
                }
            }) { write(it) }
        }
        if (result == AzuSafeWrite.Result.NO_DIRECT_ACCESS) {
            // 換不上（檔案系統不支援改名），只能直接打開目標檔寫（要蓋掉的檔上面已經備份）。
            // azu27 審查（Codex 第 4 項）：打開目標檔就會清空它；原地旋轉時來源就是目標檔，原本先打開再讀來源，讀到 0 位元組、照片就毀了。
            // 改成先在 App 的暫存區讀好來源、轉好、抄好 EXIF 並確認解得開，才打開目標檔整份抄過去，抄完對長度（見 AzuSafeWrite.writeDirect）
            result = AzuSafeWrite.writeDirect(
                File(cacheDir, AzuSafeWrite.DIRECT_STAGE_DIR), newPath.getFilenameFromPath(),
                open = { getFileOutputStreamSync(newPath, newPath.getMimeType()) },
                readBack = { File(newPath).takeIf { it.isFile }?.length() },
                prepare = { tmp -> if (copyJpg) rotateTmp(tmp.path) else AzuKeepDates.writeExif(this, oldExif, tmp.path) },
            ) { write(it) }
        }
        if (result != AzuSafeWrite.Result.OK) {
            org.fossify.commons.helpers.AzuTakenKeep.forget(listOf(newPath))
            if (showToasts) toast(R.string.image_editing_failed)
            onFailure()
            return
        }
        org.fossify.commons.helpers.AzuTakenKeep.commit(newPath, takenOp)
        // 另存的：目的路徑以前那張的 App 日期紀錄換成原圖的（原圖沒有就刪掉），在重新整理之前做
        if (newPath != oldPath) AzuDateTakenKeep.afterSaveAs(this, oldPath, newPath, sourceApp)
        fileRotatedSuccessfully(newPath, savedTime, oldLastModified)
        // 掃描會照檔案時間重寫媒體庫日期；記憶卡上檔案時間改不了時，掃完再改媒體庫的
        rescanPaths(arrayListOf(newPath)) { AzuKeepDates.afterRescan(this, newPath, savedTime) }
        callback.invoke()
    } catch (e: OutOfMemoryError) {
        if (showToasts) {
            toast(org.fossify.commons.R.string.out_of_memory_error)
        }
        onFailure()
    } catch (e: Exception) {
        if (showToasts) {
            showErrorToast(e)
        }
        onFailure()
    }
}

fun Activity.tryRotateByExif(path: String, degrees: Int, showToasts: Boolean, callback: () -> Unit): Boolean {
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
        var safe = AzuSafeWrite.replace(file, prepare = { tmp ->
            AzuKeepDates.rotateKeepingDates(tmp.path) { saveExifRotation(ExifInterface(it), degrees); true }
        }, allowCopyFallback = false) { out -> file.inputStream().use { it.copyTo(out) }; true }
        if (safe == AzuSafeWrite.Result.NO_DIRECT_ACCESS) {
            // 記憶卡（Android 8～10 走 SAF）：一樣複製一份到暫存檔、改好方向標記，再用 renameDocument 換上
            safe = AzuSafeWrite.replaceViaSaf(this, file, prepare = { tmp ->
                AzuKeepDates.rotateKeepingDates(tmp) { saveImageRotation(it, degrees) }
            }) { out ->
                getFileInputStreamSync(path)?.use { it.copyTo(out); true } ?: false
            }
        }
        // azu27 審查（Codex 第 4 項）：兩種「先寫暫存檔再換上」都不行時，原本直接在原檔上改方向標記（沒先備份，改到一半出事原檔就壞了）。
        // 改成回傳 false，交給 saveRotatedImageToFile 的一般流程：先備份原圖，在 App 的暫存區改好、確認，才整份抄回去
        if (safe != AzuSafeWrite.Result.OK) return false
        org.fossify.commons.helpers.AzuTakenKeep.commit(path, takenOp)
        // 原地改方向：內容換過，修改時間是原本的再加 1 秒（見 AzuMediaDates.afterContentChange）
        val savedTime = AzuMediaDates.afterContentChange(oldLastModified)
        fileRotatedSuccessfully(path, savedTime, oldLastModified)
        // 暫存檔改名蓋過原檔時，Android 11 以上的媒體庫會把原檔那一筆刪掉，不重新掃描的話
        // Google 相簿這類別的 App 就看不到這張照片了（2026-12-22 realme 實測）；跟其他存檔路徑一樣掃一次
        rescanPaths(arrayListOf(path)) { AzuKeepDates.afterRescan(this, path, savedTime) }
        callback.invoke()
        if (showToasts) {
            toast(org.fossify.commons.R.string.file_saved)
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
fun Activity.fileRotatedSuccessfully(path: String, lastModified: Long, oldLastModified: Long = lastModified) {
    if (config.keepLastModified && lastModified != 0L) {
        File(path).setLastModified(lastModified)
        updateLastModified(path, lastModified)
    }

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

fun BaseSimpleActivity.ensureWriteAccess(path: String, callback: () -> Unit) {
    when {
        isRestrictedSAFOnlyRoot(path) -> {
            handleAndroidSAFDialog(path) {
                if (!it) {
                    return@handleAndroidSAFDialog
                }
                callback.invoke()
            }
        }

        needsStupidWritePermissions(path) -> {
            handleSAFDialog(path) {
                if (!it) {
                    return@handleSAFDialog
                }
                callback()
            }
        }

        isAccessibleWithSAFSdk30(path) -> {
            handleSAFDialogSdk30(path) {
                if (!it) {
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
            // Azu 相簿：記原檔的時間。另存新檔名時新檔還不存在，讀新路徑會拿到 0，修改時間就變今天
            // 蓋掉已經存在的檔（同檔名縮小）是原本的再加 1 秒，Google 相簿才會換新圖（見 AzuMediaDates.afterContentChange）
            val sourceTime = File(path).lastModified()
            // azu27 審查（Codex 第 16 項）：蓋掉已經存在的檔用那個檔寫入前的時間 + 1 秒，新檔沿用原圖的時間
            val savedTime = AzuMediaDates.afterSave(file.exists(), file.lastModified(), sourceTime)
            val pathLastModifiedMap = mapOf(file.absolutePath to savedTime)
            try {
                resizeImage(path, newPath, newSize) { success ->
                    if (success) {
                        toast(org.fossify.commons.R.string.file_saved)

                        val paths = arrayListOf(file.absolutePath)
                        rescanPathsAndUpdateLastModified(paths, pathLastModifiedMap) {
                            runOnUiThread {
                                callback?.invoke()
                            }
                        }
                    } else {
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

/** [quiet]：批次縮圖時不要每張不支援的都跳提示（最後會統一說幾張失敗） */
fun BaseSimpleActivity.resizeImage(oldPath: String, newPath: String, size: Point, quiet: Boolean = false, callback: (success: Boolean) -> Unit) {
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
    val done: (Boolean) -> Unit = { ok ->
        if (ok) {
            org.fossify.commons.helpers.AzuTakenKeep.commit(newPath, takenOp)
            if (newPath != oldPath) ensureBackgroundThread { AzuDateTakenKeep.afterSaveAs(this, oldPath, newPath, sourceApp) }
        } else {
            org.fossify.commons.helpers.AzuTakenKeep.forget(listOf(newPath))
        }
        callback(ok)
    }
    // Azu 相簿：要蓋掉已經存在的檔案（同檔名縮小、多張一起縮）先備份到 App 裡，之後可以「復原成原始照片」；備份失敗就不縮
    if (newFile.exists() && !AzuOriginals.backup(this, newPath)) {
        toast(R.string.azu_backup_failed)
        done(false)
        return
    }
    val (format, quality) = AzuSafeWrite.formatFor(newPath, File(oldPath))
    // 先寫暫存檔、抄好 EXIF、確認打得開才換上；中途閃退或沒電原檔還是完整的
    when (AzuSafeWrite.replace(newFile, prepare = { tmp -> AzuKeepDates.writeExif(this, oldExif, tmp.path) }) { newBitmap.compress(format, quality, it) }) {
        AzuSafeWrite.Result.OK -> done(true)
        AzuSafeWrite.Result.FAILED -> done(false)
        AzuSafeWrite.Result.NO_DIRECT_ACCESS -> when (
            // 記憶卡：一樣先寫暫存檔再用 renameDocument 換上；換不上才照原本的方式寫（已先備份）
            AzuSafeWrite.replaceViaSaf(this, newFile, prepare = { tmp -> AzuKeepDates.writeExif(this, oldExif, tmp) }) { newBitmap.compress(format, quality, it) }
        ) {
            AzuSafeWrite.Result.OK -> done(true)
            AzuSafeWrite.Result.FAILED -> done(false)
            AzuSafeWrite.Result.NO_DIRECT_ACCESS -> {
                // 只能直接打開目標檔寫（已先備份）。azu27 審查（Codex 第 4、5 項）：原本先打開（清空）目標檔才壓縮，
                // 關檔後才抄 EXIF 而且不看結果。改成先在 App 的暫存區壓好、抄好 EXIF（失敗就停）、確認解得開，才整份抄過去
                val stage = AzuSafeWrite.stageDirect(
                    File(cacheDir, AzuSafeWrite.DIRECT_STAGE_DIR), newPath.getFilenameFromPath(),
                    prepare = { tmp -> AzuKeepDates.writeExif(this, oldExif, tmp.path) },
                ) { newBitmap.compress(format, quality, it) }
                if (stage == null) {
                    done(false)
                } else {
                    val newFileDirItem = FileDirItem(newPath, newPath.getFilenameFromPath())
                    getFileOutputStream(newFileDirItem, true) { out ->
                        val ok = AzuSafeWrite.commitDirect(stage, out) { newFile.takeIf { it.isFile }?.length() }
                        if (ok) org.fossify.gallery.azu.AzuThumbKeys.contentChanged(newFile.absolutePath)
                        done(ok)
                    }
                }
            }
        }
    }
}

fun BaseSimpleActivity.rescanPathsAndUpdateLastModified(paths: ArrayList<String>, pathLastModifiedMap: Map<String, Long>, callback: () -> Unit) {
    // Azu 相簿（12/25）：不再跑 fixDateTaken；拍攝時間在 resizeImage 寫檔前記好，rescanPaths 掃完放回去
    for (path in paths) {
        val file = File(path)
        val lastModified = pathLastModifiedMap[path]
        if (config.keepLastModified && lastModified != null && lastModified != 0L) {
            File(file.absolutePath).setLastModified(lastModified)
            updateLastModified(file.absolutePath, lastModified)
        }
    }
    rescanPaths(paths, callback)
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
            val fileDirItem = arrayListOf(File(targetPath).toFileDirItem(this))
            val fileUris = getFileUrisFromFileDirItems(fileDirItem)
            updateSDK30Uris(fileUris) { success ->
                if (success) proceedAfterGrants() else onCancel?.invoke()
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
