package org.fossify.gallery.azu

import android.view.View
import com.google.android.material.snackbar.Snackbar
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.extensions.recycleBinPath
import org.fossify.commons.extensions.toast
import org.fossify.gallery.R
import org.fossify.gallery.extensions.azuRestoreRecycleBinPaths

/**
 * 丟進回收桶之後，畫面下方出現幾秒「已移到回收桶　復原」，按了就把剛丟的那一批還原（點子 12/25 B3）。
 * 還原用現有的回收桶還原（日期照舊保留、原位置有同名檔會改名放），不另外寫一套。
 */
object AzuUndoBin {
    private const val SHOW_MS = 5000

    /** 原本的路徑 → 回收桶裡的那一份（丟進去時是放在「回收桶資料夾 + 原本的完整路徑」） */
    fun binPathsFor(recycleBin: String, originals: Collection<String>): ArrayList<String> =
        originals.filter { it.startsWith("/") && !it.startsWith(recycleBin) }.mapTo(ArrayList()) { recycleBin + it }

    fun offer(activity: BaseSimpleActivity, anchor: View, originals: Collection<String>, onRestored: () -> Unit) {
        if (originals.isEmpty() || activity.isFinishing || activity.isDestroyed) return
        val binPaths = binPathsFor(activity.recycleBinPath, originals)
        if (binPaths.isEmpty()) return
        try {
            Snackbar.make(anchor, activity.getString(R.string.azu_moved_to_bin, binPaths.size), SHOW_MS)
                .setAction(R.string.azu_undo_delete) {
                    // azu27 審查（Codex 第 21 項）：有沒放回去的不能說「已放回原處」
                    activity.azuRestoreRecycleBinPaths(binPaths) { failed ->
                        activity.runOnUiThread {
                            if (activity.isDestroyed) return@runOnUiThread
                            if (failed == 0) activity.toast(R.string.azu_undo_delete_done)
                            else activity.toast(activity.getString(R.string.azu_restore_partial, failed))
                            onRestored()
                        }
                    }
                }
                .show()
        } catch (_: Exception) {
            // 找不到能放提示列的畫面就算了，回收桶裡照樣找得回來
        }
    }
}
