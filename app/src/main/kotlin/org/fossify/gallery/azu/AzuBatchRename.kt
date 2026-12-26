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
import org.fossify.commons.extensions.updateInMediaStoreSync
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isRPlus
import org.fossify.commons.views.MyTextView
import org.fossify.gallery.R
import org.fossify.gallery.extensions.config
import org.fossify.gallery.extensions.updateDBMediaPath
import org.fossify.gallery.models.AlbumCover
import java.io.File

/**
 * Azu 相簿 azu23：照 [AzuRenamePlan] 算好的結果一個一個改名。
 * - 只改名字：檔案內容不動；修改時間改完後核對一次，跟原本不一樣就改回原本的（拍攝日期本來就不會動）。
 * - 每改好一個：照片的我的最愛、拍攝日期紀錄、標籤、資料庫路徑跟著走（updateDBMediaPath，照檔案搬的每一步依序在同一條背景執行緒搬），
 *   主畫面設的資料夾封面如果是這張也跟著改；資料夾用 azuFolderRenamed（裡面照片的最愛、標籤、看本頁數、自訂封面）。
 * - 互換名字的先改成暫時的名字（看得到、副檔名不變，萬一中途停掉也找得到）。
 * - 中途失敗就停下來：已經改好的不改回去；停在暫時名字的盡量改回原名，改不回的在結果裡列出來。
 */
object AzuBatchRename {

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
        if (!AzuRenamePlan.canRun(rows)) return
        // 互換名字的兩張圖大小、修改時間一模一樣：縮圖鍵不會變，做完替這幾個換縮圖鍵（很少見，平常是空的）
        // （在背景量，見最下面：5000 張在主執行緒量檔案會超過 5 秒，系統當成沒回應）
        var staleThumbs: Set<String> = emptySet()
        val stamp = System.currentTimeMillis() % 1_000_000
        val tempNames = HashSet<String>()
        val steps = AzuRenamePlan.steps(rows) { index ->
            val row = moving[index]
            val extension = AzuRenamePlan.split(row.oldName, row.item.isDir).second
            ("azu_rename_${stamp}_$index" + if (extension.isEmpty()) "" else ".$extension").also { tempNames.add("${row.item.parent}/$it") }
        }
        // 暫時名字 → 最後的名字；搬到暫時名字前先記進改名紀錄（AzuRenameJournal），中途被砍掉下次開 App 會修好
        val finalOfTemp = steps.filter { it.first in tempNames }.associate { it.first to it.second }
        val journals = HashMap<String, File?>()
        val tracker = AzuRenamePlan.Tracker(rows, steps)
        // 紀錄（最愛、標籤、資料庫路徑、封面）全部排在同一條背景執行緒，照檔案搬的順序一步一步跟著搬
        val records = java.util.concurrent.Executors.newSingleThreadExecutor()
        var mtimes: Map<String, Long> = emptyMap()
        val app = activity.applicationContext
        val main = Handler(Looper.getMainLooper())

        val progressText = MyTextView(activity).apply {
            val pad = (24 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            textSize = 15f
        }
        var progress: AlertDialog? = null
        activity.getAlertDialogBuilder().setCancelable(false).apply {
            activity.setupDialogStuff(progressText, this, titleText = activity.getString(R.string.azu_brn_running)) { progress = it }
        }

        // 這一步搬好了：紀錄照同樣的 (舊, 新) 搬；最後一步完成時把修改時間核對回原本的
        fun afterStep(from: String, to: String, finishedOriginal: String?) {
            records.execute {
                try {
                    if (isFolders) {
                        azuFolderRenamed(app, from, to)
                    } else {
                        // 直接在這條執行緒做（AzuRenameHooks.renamed 會另開執行緒，互換時兩步的先後就亂了）
                        app.updateDBMediaPath(from, to)
                        val config = app.config
                        val covers = config.parseAlbumCovers()
                        if (covers.any { it.tmb == from }) {
                            config.albumCovers = Gson().toJson(covers.map { if (it.tmb == from) AlbumCover(it.path, to) else it })
                        }
                        if (finishedOriginal != null) {
                            val before = mtimes[finishedOriginal] ?: 0L
                            val file = File(to)
                            if (before > 0 && file.lastModified() != before) file.setLastModified(before)
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("AzuBatchRename", "records not moved: $from -> $to", e)
                }
            }
        }

        // 紀錄都搬完才通知畫面重新整理（不然會讀到還沒搬好的最愛、標籤）
        fun close() {
            records.execute {
                // 只換真的改好的（失敗退回原名的不用換）
                val done = tracker.finished.map { it.second }.filter { it in staleThumbs }
                AzuThumbKeys.bump(app, done)
                AzuRenamePause.end()
                main.post { onDone() }
            }
            records.shutdown()
        }

        fun finish(failedAt: Int?) {
            progress?.dismiss()
            val doneCount = tracker.finished.size
            if (failedAt == null) {
                activity.toast(activity.getString(R.string.azu_brn_done, doneCount))
                close()
                return
            }
            // 停在暫時名字的：盡量改回原本的名字（紀錄也跟著搬回去）
            val stuck = ArrayList<String>()
            tracker.stuck().forEach { (temp, original) ->
                val tempFile = File(temp)
                if (!tempFile.exists()) return@forEach
                if (!File(original).exists() && tempFile.renameTo(File(original))) {
                    org.fossify.commons.helpers.AzuRenameJournal.end(journals.remove(temp))
                    // azu27 第五輪（Claude 第 8 項）：Android 8～10 媒體庫那筆也改回原名（直接改路徑，拍攝時間不動）。原本只改檔名，
                    // 媒體庫還指向暫時名字、原路徑沒有紀錄，之後系統掃描會重算拍攝時間（可能差 8 小時）。Android 11 以上系統改名時自己會更新
                    records.execute { if (!isRPlus()) app.updateInMediaStoreSync(temp, original) }
                    afterStep(temp, original, original)
                    return@forEach
                }
                stuck.add("${temp.substringAfterLast('/')} ← ${original.substringAfterLast('/')}")
            }
            val (from, to) = steps[failedAt]
            val failedName = tracker.originalOf(from).substringAfterLast('/')
            val message = StringBuilder(activity.getString(R.string.azu_brn_failed, doneCount, moving.size - doneCount, failedName, to.substringAfterLast('/')))
            if (stuck.isNotEmpty()) message.append("\n\n").append(activity.getString(R.string.azu_brn_stuck)).append('\n').append(stuck.joinToString("\n"))
            activity.getAlertDialogBuilder()
                .setPositiveButton(org.fossify.commons.R.string.ok, null)
                .apply { activity.setupDialogStuff(messageView(activity, message.toString()), this) }
            close()
        }

        fun step(index: Int) {
            if (activity.isDestroyed) {
                records.execute { AzuRenamePause.end() }
                records.shutdown() // 畫面已經關掉：排好的紀錄照樣搬完，只是不用再通知畫面
                return
            }
            if (index >= steps.size) {
                finish(null)
                return
            }
            AzuRenamePause.beat()
            val (from, to) = steps[index]
            progressText.text = activity.getString(R.string.azu_brn_progress, (tracker.finished.size + 1).coerceAtMost(moving.size), moving.size)
            // 目標已經有東西了（預覽之後才出現的）：停手，不蓋掉別人的檔案
            if (!from.equals(to, ignoreCase = true) && File(to).exists()) {
                finish(index)
                return
            }
            if (to in tempNames) {
                // azu27 第九輪（Codex 抽查第 7 項）：互換名字要先搬到暫時名。紀錄建不起來（例如手機儲存空間滿了）就不搬，停在這一步
                // ——原本照樣搬，搬到暫時名之後被砍掉，照片就停在暫時名上，沒有紀錄可以把名字補完
                val record = org.fossify.commons.helpers.AzuRenameJournal.begin(from, to, finalOfTemp[to] ?: from, swap = true)
                if (record == null) {
                    finish(index)
                    return
                }
                journals[to] = record
            }
            activity.renameFile(from, to, !isFolders) { success, _ ->
                main.post {
                    if (!success) {
                        if (to in tempNames && !File(to).exists()) org.fossify.commons.helpers.AzuRenameJournal.end(journals.remove(to))
                        finish(index)
                        return@post
                    }
                    if (from in tempNames) org.fossify.commons.helpers.AzuRenameJournal.end(journals.remove(from))
                    val before = tracker.finished.size
                    tracker.stepDone(index)
                    val finishedOriginal = if (tracker.finished.size > before) tracker.finished.last().first else null
                    afterStep(from, to, finishedOriginal)
                    step(index + 1)
                }
            }
        }

        // 媒體庫變動的監聽先暫停（不然通知會塞爆），量好檔案再開始搬
        AzuRenamePause.begin()
        ensureBackgroundThread {
            if (!isFolders) {
                staleThumbs = AzuRenamePlan.staleThumbs(rows) { path ->
                    File(path).let { if (it.exists()) it.length() to it.lastModified() else null }
                }
                mtimes = moving.associate { it.item.path to File(it.item.path).lastModified() }
            }
            main.post { step(0) }
        }
    }
}
