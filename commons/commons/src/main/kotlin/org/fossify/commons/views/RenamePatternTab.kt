package org.fossify.commons.views

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import android.util.AttributeSet
import android.widget.RelativeLayout
import androidx.exifinterface.media.ExifInterface
import org.fossify.commons.R
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.databinding.DialogRenameItemsPatternBinding
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.AzuRenameCopy
import org.fossify.commons.helpers.AzuRenameHooks
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isNougatPlus
import org.fossify.commons.interfaces.AzuRenamePreview
import org.fossify.commons.interfaces.RenameTab
import org.fossify.commons.models.Android30RenameFormat
import org.fossify.commons.models.FileDirItem
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class RenamePatternTab(context: Context, attrs: AttributeSet) : RelativeLayout(context, attrs), RenameTab {
    var ignoreClicks = false
    var stopLooping = false     // we should request the permission on Android 30+ for all uris at once, not one by one

    /**
     * Azu 相簿：一批改名的狀態。
     * 這一批原本的檔名（改名後空出來也不給同一批的別張用）和已經分配出去的新檔名，都用小寫記。
     * 改名是背景收尾的，剛空出來的檔名馬上給別張用，系統收尾時會把那張刪掉。
     * 預覽用自己的一份，不會動到真的改名。
     */
    private class AzuBatch(paths: List<String>) {
        val oldPaths = paths.mapTo(HashSet()) { it.lowercase() }
        val reserved = HashSet<String>()
        var number = 1
        val digits = paths.size.coerceAtLeast(1).toString().length
    }

    private var azuBatch = AzuBatch(emptyList())

    var activity: BaseSimpleActivity? = null
    var paths = ArrayList<String>()

    private lateinit var binding: DialogRenameItemsPatternBinding

    override fun onFinishInflate() {
        super.onFinishInflate()
        binding = DialogRenameItemsPatternBinding.bind(this)
        binding.renameItemsLabel.setText(R.string.azu_rename_pattern_help)
        context.updateTextColors(binding.renameItemsHolder)
    }

    override fun initTab(activity: BaseSimpleActivity, paths: ArrayList<String>) {
        this.activity = activity
        this.paths = paths
        binding.renameItemsValue.setText(activity.baseConfig.lastRenamePatternUsed)
    }

    override fun azuWatch(onChanged: () -> Unit) {
        binding.renameItemsValue.onTextChangeListener { onChanged() }
    }

    override fun azuInsert(token: String) {
        val edit = binding.renameItemsValue
        val text = edit.text ?: return
        // 還沒點過輸入框（沒有焦點、游標停在預設的 0）就接在最後面
        val noCursor = !edit.hasFocus() || edit.selectionStart < 0 || edit.selectionEnd < 0
        val start = if (noCursor) text.length else edit.selectionStart
        val end = if (noCursor) text.length else edit.selectionEnd
        // 前面緊貼著文字就自動補「_」（AzuRenameText.insert）；直接改原本的文字，不用 setText（保留輸入法狀態）
        val (newText, cursor) = org.fossify.commons.helpers.AzuRenameText.insert(text.toString(), start, end, token)
        val a = minOf(start, end).coerceIn(0, text.length)
        val b = maxOf(start, end).coerceIn(0, text.length)
        text.replace(a, b, newText.substring(a, newText.length - (text.length - b)))
        edit.setSelection(cursor.coerceIn(0, text.length))
        edit.requestFocus()
    }

    override fun azuPreviewTask(useMediaFileExtension: Boolean, limit: Int): (() -> AzuRenamePreview)? {
        val pattern = binding.renameItemsValue.value
        val all = ArrayList(paths)
        return task@{
            if (pattern.isEmpty()) return@task AzuRenamePreview(emptyList(), all.size, R.string.azu_rename_need_name)
            if (!pattern.isAValidFilename()) return@task AzuRenamePreview(emptyList(), all.size, R.string.azu_rename_bad_chars)
            val batch = AzuBatch(all)
            val rows = all.take(limit).map { path ->
                val oldName = path.getFilenameFromPath()
                val newPath = azuNewPath(path, pattern, useMediaFileExtension, batch)
                when {
                    newPath == null -> AzuRenamePreview.Row(oldName, null, R.string.azu_rename_skip_unreadable)
                    newPath == path -> AzuRenamePreview.Row(oldName, null, R.string.azu_rename_same)
                    newPath.getFilenameFromPath().toByteArray().size > 255 -> AzuRenamePreview.Row(oldName, null, R.string.azu_rename_too_long)
                    else -> AzuRenamePreview.Row(oldName, newPath.getFilenameFromPath())
                }
            }
            AzuRenamePreview(rows, all.size, unknownCodes = org.fossify.commons.helpers.AzuRenameText.unknownCodes(pattern))
        }
    }

    override fun dialogConfirmed(useMediaFileExtension: Boolean, callback: (success: Boolean) -> Unit) {
        stopLooping = false
        if (ignoreClicks) {
            return
        }

        val newNameRaw = binding.renameItemsValue.value
        if (newNameRaw.isEmpty()) {
            callback(false)
            return
        }

        if (!newNameRaw.isAValidFilename()) {
            activity?.toast(R.string.invalid_name)
            return
        }

        val validPaths = paths.filter { activity?.getDoesFilePathExist(it) == true }
        val firstPath = validPaths.firstOrNull()
        val sdFilePath = validPaths.firstOrNull { activity?.isPathOnSD(it) == true } ?: firstPath
        if (firstPath == null || sdFilePath == null) {
            activity?.toast(R.string.unknown_error_occurred)
            return
        }

        activity?.baseConfig?.lastRenamePatternUsed = binding.renameItemsValue.value
        activity?.handleSAFDialog(sdFilePath) {
            if (!it) {
                return@handleSAFDialog
            }

            activity?.checkManageMediaOrHandleSAFDialogSdk30(firstPath) {
                if (!it) {
                    return@checkManageMediaOrHandleSAFDialogSdk30
                }

                ignoreClicks = true
                var pathsCnt = validPaths.size
                azuBatch = AzuBatch(validPaths)
                for (path in validPaths) {
                    if (stopLooping) {
                        return@checkManageMediaOrHandleSAFDialogSdk30
                    }

                    try {
                        val newPath = getNewPath(path, useMediaFileExtension)
                        // Azu 相簿：檔名已經符合格式就不用動；算不出新名字（太長、讀不到）就跳過這張。
                        // 以前算不出來是直接 continue，張數永遠數不到 0，對話框就一直關不掉。
                        if (newPath == null || newPath == path) {
                            pathsCnt--
                            if (pathsCnt == 0) {
                                callback(true)
                            }
                            continue
                        }
                        activity?.renameFile(path, newPath, true) { success, android30Format ->
                            if (success) {
                                AzuRenameHooks.renamed(context, path, newPath)
                                pathsCnt--
                                if (pathsCnt == 0) {
                                    callback(true)
                                }
                            } else {
                                ignoreClicks = false
                                if (android30Format != Android30RenameFormat.NONE) {
                                    stopLooping = true
                                    renameAllFiles(validPaths, useMediaFileExtension, android30Format, callback)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        activity?.showErrorToast(e)
                    }
                }
                stopLooping = false
            }
        }
    }

    private fun getNewPath(path: String, useMediaFileExtension: Boolean, pattern: String = binding.renameItemsValue.value): String? {
        val newPath = azuNewPath(path, pattern, useMediaFileExtension, azuBatch) ?: return null
        return if (newPath.getFilenameFromPath().toByteArray().size > 255) null else newPath
    }

    /**
     * Azu 相簿：照格式算出新路徑。
     * 代號一次換完（以前一個一個 replace，原檔名裡剛好有 %Y 之類的字會被再換一次）。
     * 只動檔名，不碰檔案內容和時間。
     */
    private fun azuNewPath(path: String, pattern: String, useMediaFileExtension: Boolean, batch: AzuBatch): String? {
        try {
            val fileName = path.getFilenameFromPath()
            var exifObj: ExifInterface? = null
            var exifRead = false
            fun exif(): ExifInterface? {
                if (!exifRead) {
                    exifRead = true
                    exifObj = try {
                        ExifInterface(path)
                    } catch (e: Exception) {
                        null
                    }
                }
                return exifObj
            }

            var cal: Calendar? = null
            fun cal(): Calendar = cal ?: azuDateOf(path, exif()).also { cal = it }

            val number = String.format(Locale.ENGLISH, "%0${batch.digits}d", batch.number)
            var newName = AZU_TOKEN.replace(pattern) { m ->
                when (m.value) {
                    "%Y" -> cal().get(Calendar.YEAR).toString()
                    "%M" -> (cal().get(Calendar.MONTH) + 1).ensureTwoDigits()
                    "%D" -> cal().get(Calendar.DAY_OF_MONTH).ensureTwoDigits()
                    "%h" -> cal().get(Calendar.HOUR_OF_DAY).ensureTwoDigits()
                    "%m" -> cal().get(Calendar.MINUTE).ensureTwoDigits()
                    "%s" -> cal().get(Calendar.SECOND).ensureTwoDigits()
                    "%i" -> number
                    "%n" -> if (fileName.contains(".")) fileName.substringBeforeLast(".") else fileName
                    "%f" -> azuSafe(path.getParentPath().getFilenameFromPath())
                    "%x" -> azuSizeOf(path, exif())
                    "%t" -> azuSafe(AzuRenameHooks.tagsOf?.invoke(context, path).orEmpty().joinToString("_"))
                    else -> m.value
                }
            }

            if (newName.isEmpty()) {
                return null
            }

            batch.number++
            // 格式本身沒寫副檔名才補原本的（以前看換完的檔名有沒有「.」，原檔名有「.」就會漏補）
            if ((!pattern.contains(".") && fileName.contains(".")) || (useMediaFileExtension && !".${newName.substringAfterLast(".")}".isMediaFile())) {
                val extension = fileName.substringAfterLast(".")
                newName += ".$extension"
            }

            var newPath = "${path.getParentPath()}/$newName"

            // Azu 相簿：本來就是這個名字 → 不用改；名字被用掉（包含同一批剛空出來、剛分配出去的）→ 往後找
            var currentIndex = 0
            while (newPath != path && azuIsTaken(newPath, batch)) {
                currentIndex++
                var extension = ""
                val name = if (newName.contains(".")) {
                    extension = ".${newName.substringAfterLast(".")}"
                    newName.substringBeforeLast(".")
                } else {
                    newName
                }

                newPath = "${path.getParentPath()}/$name~$currentIndex$extension"
            }

            if (newPath != path) batch.reserved.add(newPath.lowercase())
            return newPath
        } catch (e: Exception) {
            return null
        }
    }

    private fun azuIsTaken(candidate: String, batch: AzuBatch): Boolean {
        val key = candidate.lowercase()
        return key in batch.reserved || key in batch.oldPaths || context.getDoesFilePathExist(candidate)
    }

    /** 拍攝時間；沒有或讀不懂就用檔案修改時間 */
    private fun azuDateOf(path: String, exif: ExifInterface?): Calendar {
        val raw = exif?.let {
            if (isNougatPlus()) {
                it.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: it.getAttribute(ExifInterface.TAG_DATETIME)
            } else {
                it.getAttribute(ExifInterface.TAG_DATETIME)
            }
        }
        val parsed = try {
            if (raw != null && raw.length >= 19) {
                val pattern = if (raw.substring(4, 5) == "-") "yyyy-MM-dd kk:mm:ss" else "yyyy:MM:dd kk:mm:ss"
                SimpleDateFormat(pattern, Locale.ENGLISH).parse(raw.replace("T", " "))
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }

        return Calendar.getInstance().apply {
            if (parsed != null) {
                time = parsed
            } else {
                timeInMillis = File(path).lastModified()
            }
        }
    }

    /** 寬x高（照片轉 90 度的照「看起來」的方向）；讀不到就空白 */
    private fun azuSizeOf(path: String, exif: ExifInterface?): String {
        val size = context.getResolution(path) ?: return ""
        val rotated = exif?.rotationDegrees == 90 || exif?.rotationDegrees == 270
        return if (rotated) "${size.y}x${size.x}" else "${size.x}x${size.y}"
    }

    private fun azuSafe(value: String) = value.map { if (it in AZU_BAD_CHARS || it.code < 32) '_' else it }.joinToString("")

    private fun renameAllFiles(
        paths: List<String>,
        useMediaFileExtension: Boolean,
        android30Format: Android30RenameFormat,
        callback: (success: Boolean) -> Unit,
    ) {
        val fileDirItems = paths.map { File(it).toFileDirItem(context) }
        val uriPairs = context.getUrisPathsFromFileDirItems(fileDirItems)
        val validPaths = uriPairs.first
        val uris = uriPairs.second
        val activity = activity
        azuBatch = AzuBatch(paths)
        // 格式在主執行緒先讀好（下面的迴圈在背景跑，不從背景去讀輸入框）
        val pattern = binding.renameItemsValue.value
        activity?.updateSDK30Uris(uris) { success ->
            // azu27 第七輪（原則 7）：抄檔、整份讀回比對在背景做（原本在主執行緒，大影片會把畫面卡住）
            if (success) ensureBackgroundThread {
                // azu27 第八輪（Codex 第 3 項）：改用複製的每一張的結果；沒改成的最後照實際情況合成一句提示
                val copyResults = ArrayList<AzuRenameCopy.Result>()
                try {
                    uris.forEachIndexed { index, uri ->
                        val path = validPaths[index]
                        val azuNewPath = getNewPath(path, useMediaFileExtension, pattern) ?: return@forEachIndexed
                        // Azu 相簿：檔名已經符合格式就跳過（下面「複製過去再刪原檔」的做法，複製到自己身上會把檔案刪掉）
                        if (azuNewPath == path) return@forEachIndexed
                        val newFileName = azuNewPath.getFilenameFromPath()
                        when (android30Format) {
                            Android30RenameFormat.SAF -> {
                                val sourceFile = File(path).toFileDirItem(context)
                                val newPath = "${path.getParentPath()}/$newFileName"
                                val destinationFile = FileDirItem(
                                    newPath,
                                    newFileName,
                                    sourceFile.isDirectory,
                                    sourceFile.children,
                                    sourceFile.size,
                                    sourceFile.modified
                                )
                                // azu27 第八輪（Codex 第 3、4 項）：抄好、刪原檔，每一步都看結果（AzuRenameCopy.run）；
                                // 原檔真的不在了才算改名成功（原本刪除不看結果，沒刪掉也當成改好了）
                                val result = activity.azuRenameCopyThenDelete(sourceFile, destinationFile, uri)
                                copyResults.add(result)
                                if (result == AzuRenameCopy.Result.DONE) {
                                    if (!activity.baseConfig.keepLastModified) {
                                        File(newPath).setLastModified(System.currentTimeMillis())
                                    }
                                    activity.updateInMediaStore(path, newPath)
                                    activity.scanPathsRecursively(arrayListOf(newPath))
                                    AzuRenameHooks.renamed(context, path, newPath)
                                }
                            }

                            Android30RenameFormat.CONTENT_RESOLVER -> {
                                val values = ContentValues().apply {
                                    put(MediaStore.Images.Media.DISPLAY_NAME, newFileName)
                                }
                                if (context.contentResolver.update(uri, values, null, null) > 0) {
                                    AzuRenameHooks.renamed(context, path, azuNewPath)
                                }
                            }

                            Android30RenameFormat.NONE -> {
                                activity.runOnUiThread {
                                    callback(true)
                                }
                                return@forEachIndexed
                            }
                        }
                    }
                    activity.azuTellRenameCopy(copyResults)
                    activity.runOnUiThread {
                        callback(true)
                    }
                } catch (e: Exception) {
                    activity.azuTellRenameCopy(copyResults)
                    activity.runOnUiThread {
                        activity.showErrorToast(e)
                        callback(false)
                    }
                }
            }
        }
    }

    private companion object {
        val AZU_TOKEN = Regex("%[YMDhmsinfxt]")
        val AZU_BAD_CHARS = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|', '`')
    }
}
