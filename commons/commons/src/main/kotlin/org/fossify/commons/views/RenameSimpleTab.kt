package org.fossify.commons.views

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import android.util.AttributeSet
import android.widget.RelativeLayout
import org.fossify.commons.R
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.databinding.TabRenameSimpleBinding
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.AzuRenameCopy
import org.fossify.commons.helpers.AzuRenameHooks
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.interfaces.AzuRenamePreview
import org.fossify.commons.interfaces.RenameTab
import org.fossify.commons.models.Android30RenameFormat
import org.fossify.commons.models.FileDirItem
import java.io.File

class RenameSimpleTab(context: Context, attrs: AttributeSet) : RelativeLayout(context, attrs), RenameTab {
    var ignoreClicks = false
    var stopLooping = false     // we should request the permission on Android 30+ for all uris at once, not one by one
    var activity: BaseSimpleActivity? = null
    var paths = ArrayList<String>()

    private lateinit var binding: TabRenameSimpleBinding

    override fun onFinishInflate() {
        super.onFinishInflate()
        binding = TabRenameSimpleBinding.bind(this)
        context.updateTextColors(binding.renameSimpleHolder)
    }

    override fun initTab(activity: BaseSimpleActivity, paths: ArrayList<String>) {
        this.activity = activity
        this.paths = paths
    }

    override fun azuWatch(onChanged: () -> Unit) {
        binding.renameSimpleValue.onTextChangeListener { onChanged() }
        binding.renameSimpleRadioGroup.setOnCheckedChangeListener { _, _ -> onChanged() }
    }

    // Azu 相簿：跟下面真的改名同一套規則（新名字已經有檔案、或是同一批別張原本的名字 → 這張不改）
    override fun azuPreviewTask(useMediaFileExtension: Boolean, limit: Int): (() -> AzuRenamePreview)? {
        val valueToAdd = binding.renameSimpleValue.text.toString()
        val append = binding.renameSimpleRadioGroup.checkedRadioButtonId == binding.renameSimpleRadioAppend.id
        val all = ArrayList(paths)
        return task@{
            if (valueToAdd.isEmpty()) return@task AzuRenamePreview(emptyList(), all.size, R.string.azu_rename_need_text)
            if (!valueToAdd.isAValidFilename()) return@task AzuRenamePreview(emptyList(), all.size, R.string.azu_rename_bad_chars)
            val oldPaths = all.mapTo(HashSet()) { it.lowercase() }
            val rows = all.take(limit).map { path ->
                val fullName = path.getFilenameFromPath()
                val newName = azuSimpleName(fullName, append, valueToAdd)
                val newPath = "${path.getParentPath()}/$newName"
                when {
                    context.getDoesFilePathExist(newPath) || newPath.lowercase() in oldPaths ->
                        AzuRenamePreview.Row(fullName, null, R.string.azu_rename_skip_taken)
                    newName.toByteArray().size > 255 -> AzuRenamePreview.Row(fullName, null, R.string.azu_rename_too_long)
                    else -> AzuRenamePreview.Row(fullName, newName)
                }
            }
            AzuRenamePreview(rows, all.size)
        }
    }

    private fun azuSimpleName(fullName: String, append: Boolean, valueToAdd: String): String {
        val dotAt = fullName.lastIndexOf(".").let { if (it == -1) fullName.length else it }
        val name = fullName.substring(0, dotAt)
        val extension = if (fullName.contains(".")) ".${fullName.getFilenameExtension()}" else ""
        return if (append) "$name$valueToAdd$extension" else "$valueToAdd$fullName"
    }

    override fun dialogConfirmed(useMediaFileExtension: Boolean, callback: (success: Boolean) -> Unit) {
        stopLooping = false
        val valueToAdd = binding.renameSimpleValue.text.toString()
        val append = binding.renameSimpleRadioGroup.checkedRadioButtonId == binding.renameSimpleRadioAppend.id

        if (valueToAdd.isEmpty()) {
            callback(false)
            return
        }

        if (!valueToAdd.isAValidFilename()) {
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
                val azuBatchOldPaths = validPaths.map { it.lowercase() }.toHashSet() // Azu 相簿
                for (path in validPaths) {
                    if (stopLooping) {
                        return@checkManageMediaOrHandleSAFDialogSdk30
                    }

                    val fullName = path.getFilenameFromPath()
                    var dotAt = fullName.lastIndexOf(".")
                    if (dotAt == -1) {
                        dotAt = fullName.length
                    }

                    val name = fullName.substring(0, dotAt)
                    val extension = if (fullName.contains(".")) ".${fullName.getFilenameExtension()}" else ""

                    val newName = if (append) {
                        "$name$valueToAdd$extension"
                    } else {
                        "$valueToAdd$fullName"
                    }

                    val newPath = "${path.getParentPath()}/$newName"

                    // Azu 相簿：新名字已經有檔案，或是同一批裡別張原本的名字（剛空出來的不能馬上用，見 azuDeleteStaleFromMediaStore）→ 這張不改
                    if (activity?.getDoesFilePathExist(newPath) == true || newPath.lowercase() in azuBatchOldPaths) {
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
                                renameAllFiles(validPaths, append, valueToAdd, android30Format, callback)
                            }
                        }
                    }
                }
                stopLooping = false
            }
        }
    }

    private fun renameAllFiles(
        paths: List<String>,
        appendString: Boolean,
        stringToAdd: String,
        android30Format: Android30RenameFormat,
        callback: (success: Boolean) -> Unit
    ) {
        val fileDirItems = paths.map { File(it).toFileDirItem(context) }
        val uriPairs = context.getUrisPathsFromFileDirItems(fileDirItems)
        val validPaths = uriPairs.first
        val uris = uriPairs.second
        val activity = activity
        activity?.updateSDK30Uris(uris) { success ->
            // azu27 第七輪（原則 7）：抄檔、整份讀回比對在背景做（原本在主執行緒，大影片會把畫面卡住）
            if (success) ensureBackgroundThread {
                // azu27 第八輪（Codex 第 3 項）：改用複製的每一張的結果；沒改成的最後照實際情況合成一句提示
                val copyResults = ArrayList<AzuRenameCopy.Result>()
                try {
                    uris.forEachIndexed { index, uri ->
                        val path = validPaths[index]

                        val fullName = path.getFilenameFromPath()
                        var dotAt = fullName.lastIndexOf(".")
                        if (dotAt == -1) {
                            dotAt = fullName.length
                        }

                        val name = fullName.substring(0, dotAt)
                        val extension = if (fullName.contains(".")) ".${fullName.getFilenameExtension()}" else ""

                        val newName = if (appendString) {
                            "$name$stringToAdd$extension"
                        } else {
                            "$stringToAdd$fullName"
                        }

                        when (android30Format) {
                            Android30RenameFormat.SAF -> {
                                val sourceFile = File(path).toFileDirItem(activity)
                                val newPath = "${path.getParentPath()}/$newName"
                                val destinationFile = FileDirItem(
                                    newPath,
                                    newName,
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
                                    put(MediaStore.Images.Media.DISPLAY_NAME, newName)
                                }
                                if (context.contentResolver.update(uri, values, null, null) > 0) {
                                    AzuRenameHooks.renamed(context, path, "${path.getParentPath()}/$newName")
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
}
