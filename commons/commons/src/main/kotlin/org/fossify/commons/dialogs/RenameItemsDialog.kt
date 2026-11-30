package org.fossify.commons.dialogs

import androidx.appcompat.app.AlertDialog
import org.fossify.commons.R
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.databinding.DialogRenameItemsBinding
import org.fossify.commons.extensions.*

// used at renaming folders
// Azu 相簿：多了 onRenamed（每個改成功的項目回報舊路徑、新路徑），並修掉兩個原本的問題：
// 1. 有一個新名字已經存在（或改名失敗）時，對話框會卡住、按確定沒反應，已經改好的也不會重新整理。
// 2. 資料夾名字裡有「.」時，加在後面的字會被插到「.」前面（把資料夾當成有副檔名的檔案）。
class RenameItemsDialog(
    val activity: BaseSimpleActivity,
    val paths: ArrayList<String>,
    val onRenamed: ((oldPath: String, newPath: String) -> Unit)? = null,
    val callback: () -> Unit,
) {
    init {
        var ignoreClicks = false
        val view = DialogRenameItemsBinding.inflate(activity.layoutInflater, null, false)

        activity.getAlertDialogBuilder()
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(view.root, this, R.string.rename) { alertDialog ->
                    alertDialog.showKeyboard(view.renameItemsValue)
                    alertDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        if (ignoreClicks) {
                            return@setOnClickListener
                        }

                        val valueToAdd = view.renameItemsValue.text.toString()
                        val append = view.renameItemsRadioGroup.checkedRadioButtonId == view.renameItemsRadioAppend.id

                        if (valueToAdd.isEmpty()) {
                            callback()
                            alertDialog.dismiss()
                            return@setOnClickListener
                        }

                        if (!valueToAdd.isAValidFilename()) {
                            activity.toast(R.string.invalid_name)
                            return@setOnClickListener
                        }

                        val validPaths = paths.filter { activity.getDoesFilePathExist(it) }
                        val sdFilePath = validPaths.firstOrNull { activity.isPathOnSD(it) } ?: validPaths.firstOrNull()
                        if (sdFilePath == null) {
                            activity.toast(R.string.unknown_error_occurred)
                            alertDialog.dismiss()
                            return@setOnClickListener
                        }

                        activity.handleSAFDialog(sdFilePath) {
                            if (!it) {
                                return@handleSAFDialog
                            }

                            ignoreClicks = true
                            var pathsCnt = validPaths.size
                            val oneDone = {
                                activity.runOnUiThread {
                                    pathsCnt--
                                    if (pathsCnt == 0) {
                                        callback()
                                        alertDialog.dismiss()
                                    }
                                }
                            }
                            for (path in validPaths) {
                                val fullName = path.getFilenameFromPath()
                                var dotAt = fullName.lastIndexOf(".")
                                if (dotAt == -1 || activity.getIsPathDirectory(path)) {
                                    dotAt = fullName.length
                                }

                                val name = fullName.substring(0, dotAt)
                                val extension = fullName.substring(dotAt)

                                val newName = if (append) {
                                    "$name$valueToAdd$extension"
                                } else {
                                    "$valueToAdd$fullName"
                                }

                                val newPath = "${path.getParentPath()}/$newName"

                                if (activity.getDoesFilePathExist(newPath)) {
                                    oneDone()
                                    continue
                                }

                                activity.renameFile(path, newPath, true) { success, _ ->
                                    if (success) {
                                        onRenamed?.invoke(path, newPath)
                                    }
                                    oneDone()
                                }
                            }
                        }
                    }
                }
            }
    }
}
