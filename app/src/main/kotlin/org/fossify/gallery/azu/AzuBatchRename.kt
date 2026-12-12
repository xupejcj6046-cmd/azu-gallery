package org.fossify.gallery.azu

import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import com.google.gson.Gson
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.isExternalStorageManager
import org.fossify.commons.extensions.renameFile
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.AzuRenameHooks
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isRPlus
import org.fossify.commons.views.MyTextView
import org.fossify.gallery.R
import org.fossify.gallery.extensions.config
import org.fossify.gallery.models.AlbumCover
import java.io.File

/**
 * Azu 相簿 azu23：照 [AzuRenamePlan] 算好的結果一個一個改名。
 * - 只改名字：檔案內容不動；修改時間改完後核對一次，跟原本不一樣就改回原本的（拍攝日期本來就不會動）。
 * - 每改好一個：照片的我的最愛、拍攝日期紀錄、標籤、資料庫路徑跟著走（AzuRenameHooks → updateDBMediaPath），
 *   主畫面設的資料夾封面如果是這張也跟著改；資料夾用 azuFolderRenamed（裡面照片的最愛、標籤、看本頁數、自訂封面）。
 * - 互換名字的先改成暫時的名字（看得到、副檔名不變，萬一中途停掉也找得到）。
 * - 中途失敗就停下來：已經改好的不改回去；停在暫時名字的盡量改回原名，改不回的在結果裡列出來。
 */
object AzuBatchRename {

    private class Done(val from: String, val to: String)

    private fun messageView(activity: BaseSimpleActivity, text: String) = MyTextView(activity).apply {
        val pad = (24 * activity.resources.displayMetrics.density).toInt()
        setPadding(pad, pad / 2, pad, 0)
        textSize = 15f
        this.text = text
    }

    fun run(activity: BaseSimpleActivity, rows: List<AzuRenamePlan.Row>, isFolders: Boolean, onDone: () -> Unit) {
        // Android 11 以上沒有全部檔案存取權時，系統要一張一張問，不適合批次改名
        if (isRPlus() && !isExternalStorageManager()) {
            activity.getAlertDialogBuilder()
                .setPositiveButton(R.string.azu_comics_grant) { _, _ -> AzuComics.openAccessSettings(activity) }
                .setNegativeButton(org.fossify.commons.R.string.cancel, null)
                .apply { activity.setupDialogStuff(messageView(activity, activity.getString(R.string.azu_brn_need_access)), this) }
            return
        }
        val moving = rows.filter { it.changed && it.problem == null }
        if (moving.isEmpty()) return
        val stamp = System.currentTimeMillis() % 1_000_000
        val steps = AzuRenamePlan.steps(rows) { index ->
            val row = moving[index]
            val extension = AzuRenamePlan.split(row.oldName, row.item.isDir).second
            "azu_rename_${stamp}_$index" + if (extension.isEmpty()) "" else ".$extension"
        }
        val finalTargets = moving.associate { it.newPath to it.item.path }
        val tempOrigin = HashMap<String, String>()
        val mtimes = if (isFolders) emptyMap() else moving.associate { it.item.path to File(it.item.path).lastModified() }
        val app = activity.applicationContext
        val main = Handler(Looper.getMainLooper())
        val done = ArrayList<Done>()

        val progressText = MyTextView(activity).apply {
            val pad = (24 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            textSize = 15f
        }
        var progress: AlertDialog? = null
        activity.getAlertDialogBuilder().setCancelable(false).apply {
            activity.setupDialogStuff(progressText, this, titleText = activity.getString(R.string.azu_brn_running)) { progress = it }
        }

        fun afterRename(original: String, target: String) {
            ensureBackgroundThread {
                try {
                    if (isFolders) {
                        azuFolderRenamed(app, original, target)
                    } else {
                        val before = mtimes[original] ?: 0L
                        val file = File(target)
                        if (before > 0 && file.lastModified() != before) file.setLastModified(before)
                        AzuRenameHooks.renamed(app, original, target)
                        val config = app.config
                        val covers = config.parseAlbumCovers()
                        if (covers.any { it.tmb == original }) {
                            config.albumCovers = Gson().toJson(covers.map { if (it.tmb == original) AlbumCover(it.path, target) else it })
                        }
                    }
                } catch (ignored: Exception) {
                }
            }
        }

        fun finish(failedAt: Int?) {
            progress?.dismiss()
            if (failedAt == null) {
                activity.toast(activity.getString(R.string.azu_brn_done, done.size))
                onDone()
                return
            }
            // 停在暫時名字的：盡量改回原本的名字
            val stuck = ArrayList<String>()
            tempOrigin.forEach { (temp, original) ->
                val tempFile = File(temp)
                if (!tempFile.exists()) return@forEach
                if (!File(original).exists() && tempFile.renameTo(File(original))) return@forEach
                stuck.add("${temp.substringAfterLast('/')} ← ${original.substringAfterLast('/')}")
            }
            val (from, to) = steps[failedAt]
            val failedName = (tempOrigin[from] ?: from).substringAfterLast('/')
            val message = StringBuilder(activity.getString(R.string.azu_brn_failed, done.size, moving.size - done.size, failedName, to.substringAfterLast('/')))
            if (stuck.isNotEmpty()) message.append("\n\n").append(activity.getString(R.string.azu_brn_stuck)).append('\n').append(stuck.joinToString("\n"))
            activity.getAlertDialogBuilder()
                .setPositiveButton(org.fossify.commons.R.string.ok, null)
                .apply { activity.setupDialogStuff(messageView(activity, message.toString()), this) }
            onDone()
        }

        fun step(index: Int) {
            if (activity.isDestroyed) return
            if (index >= steps.size) {
                finish(null)
                return
            }
            val (from, to) = steps[index]
            progressText.text = activity.getString(R.string.azu_brn_progress, (done.size + 1).coerceAtMost(moving.size), moving.size)
            // 目標已經有東西了（預覽之後才出現的）：停手，不蓋掉別人的檔案
            if (!from.equals(to, ignoreCase = true) && File(to).exists()) {
                finish(index)
                return
            }
            activity.renameFile(from, to, !isFolders) { success, _ ->
                main.post {
                    if (!success) {
                        finish(index)
                        return@post
                    }
                    val original = tempOrigin.remove(from) ?: from
                    if (finalTargets[to] != null && finalTargets[to] == original) {
                        done.add(Done(original, to))
                        afterRename(original, to)
                    } else {
                        tempOrigin[to] = original // 先搬到暫時的名字
                    }
                    step(index + 1)
                }
            }
        }

        step(0)
    }
}
